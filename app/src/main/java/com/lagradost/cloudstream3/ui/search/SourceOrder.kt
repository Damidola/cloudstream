package com.lagradost.cloudstream3.ui.search

import android.annotation.SuppressLint
import android.app.Activity
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.ViewGroup
import androidx.annotation.StringRes
import androidx.core.content.edit
import androidx.core.view.isVisible
import androidx.lifecycle.LiveData
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.CloudStreamApp.Companion.context
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.databinding.SearchFilterChipBinding
import com.lagradost.cloudstream3.databinding.SearchSourceItemBinding
import com.lagradost.cloudstream3.databinding.SearchSourcesBinding
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.ui.home.HomeFragment.Companion.bindChips
import com.lagradost.cloudstream3.utils.AppContextUtils.filterProviderByPreferredMedia
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe

/** Which plugin comes first in the search results */
enum class SourceSort(@StringRes val label: Int) {
    /** In the order set by the user */
    MANUAL(R.string.source_sort_manual),

    /** The one with the most videos first */
    MOST(R.string.source_sort_most),

    /** The one that answered first */
    FASTEST(R.string.source_sort_fastest),
}

private val number = Regex("^\\d+\\s*[.·]\\s*")

/** Some plugins have a number in front of their name to sort them */
fun siteTitle(name: String): String = name.replace(number, "").ifBlank { name }

object SourceOrder {
    /** Russian sites first and English ones after them, others are last */
    fun rankOf(name: String): Int = when (safe { getApiFromNameNull(name)?.lang }) {
        "ru", "uk" -> 0
        "en" -> 1
        else -> 2
    }

    private const val SORT_KEY = "plus_source_sort"
    private const val ORDER_KEY = "plus_source_order"

    private val preferences
        get() = context?.let { PreferenceManager.getDefaultSharedPreferences(it) }

    var sort: SourceSort
        get() = preferences?.getString(SORT_KEY, null).let { name ->
            SourceSort.entries.firstOrNull { it.name == name }
        } ?: SourceSort.MANUAL
        set(value) {
            preferences?.edit { putString(SORT_KEY, value.name) }
        }

    /** Names of the plugins, highest priority first. Starts with the pinned ones. */
    var order: List<String>
        get() = preferences?.getString(ORDER_KEY, null)?.split("\n")?.filter { it.isNotBlank() }
            ?: DataStoreHelper.pinnedProviders.reversed()
        set(value) {
            preferences?.edit { putString(ORDER_KEY, value.joinToString("\n")) }
        }

    /** Those without a priority are last and sorted by their language */
    fun byPriority(names: List<String>, order: List<String> = this.order): List<String> {
        val index = order.withIndex().associate { (index, name) -> name to index }
        val ranks = names.filter { it !in index }.associateWith { rankOf(it) }
        return names.sortedWith(compareBy({ index[it] ?: Int.MAX_VALUE }, { ranks[it] ?: 0 }))
    }

    /** @param counts videos of every plugin, in the order they answered */
    fun sorted(
        counts: Map<String, Int>,
        isLoading: Boolean,
        sort: SourceSort = this.sort,
        order: List<String> = this.order
    ): List<String> {
        val names = counts.keys.toList()
        return when (sort) {
            SourceSort.MANUAL -> byPriority(names, order)
            SourceSort.FASTEST -> names
            // Wait until all have answered, so nothing jumps away below the finger
            SourceSort.MOST -> if (isLoading) names else names.sortedByDescending { counts[it] ?: 0 }
        }
    }

    /** Moves the [visible] plugins into their new order without losing the place of all others */
    fun merge(all: List<String>, visible: List<String>): List<String> {
        val moved = visible.toSet()
        val next = visible.iterator()
        return all.map { if (it in moved) next.next() else it }
    }
}

/** Selects, sorts and opens the settings of the plugins that are used in the search */
class SourcesDialog(
    private val activity: Activity,
    initiallySelected: Set<String>,
    private var types: List<TvType>,
    private val onSettingsChanged: (String, PluginSearchSettings) -> Unit,
    /** Without it there is nothing to move, for where the order does not matter */
    private val isSortable: Boolean = true,
    /** Shown after the name of the site */
    private val note: (String) -> String? = { null },
    private val noteChanges: LiveData<Int>? = null,
    /** Those with the most are at the top, only if it is not [isSortable] */
    private val score: ((String) -> Int)? = null,
    /** Called once when it is closed */
    private val onDone: (selected: Set<String>, types: List<TvType>) -> Unit,
) {
    private val apis: List<MainAPI> =
        activity.filterProviderByPreferredMedia(hasHomePageIsRequired = false)
            .distinctBy { it.name }.sortedBy { siteTitle(it.name).lowercase() }
    private val selected: MutableSet<String> = initiallySelected.toMutableSet()
    private val binding = SearchSourcesBinding.inflate(LayoutInflater.from(activity))
    private val names = ArrayList<String>()

    private inner class Holder(val item: SearchSourceItemBinding) :
        RecyclerView.ViewHolder(item.root)

    private val touchHelper: ItemTouchHelper = ItemTouchHelper(object :
        ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {
        override fun onMove(
            recyclerView: RecyclerView,
            viewHolder: RecyclerView.ViewHolder,
            target: RecyclerView.ViewHolder
        ): Boolean {
            val from = viewHolder.bindingAdapterPosition
            val to = target.bindingAdapterPosition
            if (from !in names.indices || to !in names.indices) return false
            names.add(to, names.removeAt(from))
            adapter.notifyItemMoved(from, to)
            return true
        }

        override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit

        override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
            super.clearView(recyclerView, viewHolder)
            val all = SourceOrder.byPriority(apis.map { it.name })
            val new = SourceOrder.merge(all, names)
            if (new == all) return
            // Keep the place of plugins that are not installed or loaded right now
            SourceOrder.order = new + (SourceOrder.order - new.toSet())
            SourceOrder.sort = SourceSort.MANUAL
            bindSort()
        }
    })

    private val adapter: RecyclerView.Adapter<Holder> = object : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = names.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(
            SearchSourceItemBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        )

        @SuppressLint("ClickableViewAccessibility")
        override fun onBindViewHolder(holder: Holder, position: Int) {
            val name = names[position]
            holder.item.apply {
                sourceName.setOnCheckedChangeListener(null)
                sourceName.text =
                    listOfNotNull(siteTitle(name), note(name)?.let { "($it)" }).joinToString(" ")
                sourceName.isChecked = name in selected
                sourceName.setOnCheckedChangeListener { _, isChecked ->
                    if (isChecked) selected += name else selected -= name
                }
                sourceSettings.setOnClickListener {
                    PluginSearchDialog.open(activity, name, onSettingsChanged)
                }
                sourceDrag.isVisible = isSortable
                sourceDrag.setOnTouchListener { _, event ->
                    if (event.actionMasked == MotionEvent.ACTION_DOWN) touchHelper.startDrag(holder)
                    false
                }
            }
        }
    }

    private fun bindSort() {
        binding.sourceSortChips.removeAllViews()
        for (sort in SourceSort.entries) {
            val chip = SearchFilterChipBinding.inflate(
                LayoutInflater.from(activity), binding.sourceSortChips, false
            ).root
            chip.setText(sort.label)
            chip.isChecked = sort == SourceOrder.sort
            chip.setOnClickListener {
                SourceOrder.sort = sort
                bindSort()
            }
            binding.sourceSortChips.addView(chip)
        }
    }

    @SuppressLint("NotifyDataSetChanged")
    private fun updateList() {
        names.clear()
        val all = apis.filter { api -> api.supportedTypes.any { it in types } }.map { it.name }
        names += when {
            isSortable -> SourceOrder.byPriority(all)
            score != null -> all.sortedByDescending(score)
            else -> all
        }
        adapter.notifyDataSetChanged()
    }

    @SuppressLint("NotifyDataSetChanged")
    fun show() {
        val dialog = BottomSheetDialog(activity)
        dialog.setContentView(binding.root)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true
        // Otherwise it moves together with the plugin that is dragged
        dialog.behavior.isDraggable = false

        binding.sourceList.layoutManager = LinearLayoutManager(activity)
        binding.sourceList.adapter = adapter
        binding.sourceSort.isVisible = isSortable
        if (isSortable) {
            touchHelper.attachToRecyclerView(binding.sourceList)
            bindSort()
        }
        val available = apis.flatMap { it.supportedTypes }.distinct()
        // Nothing to choose from, or everything would be hidden
        if (available.size <= 1 || available.none { it in types }) types = types + (available - types.toSet())
        binding.tvtypesChipsScroll.root.isVisible = available.size > 1
        bindChips(
            binding.tvtypesChipsScroll.tvtypesChips, types, available
        ) { list ->
            types = list
            updateList()
        }
        updateList()

        binding.sourceAll.setOnClickListener {
            if (selected.containsAll(names)) selected -= names.toSet() else selected += names
            adapter.notifyDataSetChanged()
        }
        binding.sourceDone.setOnClickListener { dialog.dismissSafe(activity) }
        dialog.setOnDismissListener { onDone(selected, types) }
        // Nothing may move away below the finger, or while somebody looks further down
        var touched = 0L
        binding.sourceList.addOnItemTouchListener(object : RecyclerView.SimpleOnItemTouchListener() {
            override fun onInterceptTouchEvent(list: RecyclerView, event: MotionEvent): Boolean {
                touched = SystemClock.uptimeMillis()
                return false
            }
        })
        noteChanges?.observe(dialog) {
            val isCalm = SystemClock.uptimeMillis() - touched > 3_000 &&
                    !binding.sourceList.canScrollVertically(-1)
            if (score != null && isCalm && names != names.sortedByDescending(score)) updateList()
            else adapter.notifyItemRangeChanged(0, names.size, Any())
        }
        dialog.show()
    }
}
