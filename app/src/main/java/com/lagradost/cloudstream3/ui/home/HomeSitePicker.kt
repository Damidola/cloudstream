package com.lagradost.cloudstream3.ui.home

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.Chip
import com.lagradost.cloudstream3.AllLanguagesName
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getActivity
import com.lagradost.cloudstream3.CommonActivity.showToast
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.databinding.HomeCustomBinding
import com.lagradost.cloudstream3.databinding.HomeCustomItemBinding
import com.lagradost.cloudstream3.databinding.HomeSelectMainpageBinding
import com.lagradost.cloudstream3.databinding.HomeSiteItemBinding
import com.lagradost.cloudstream3.databinding.SearchFilterChipBinding
import com.lagradost.cloudstream3.ui.APIRepository.Companion.noneApi
import com.lagradost.cloudstream3.ui.APIRepository.Companion.randomApi
import com.lagradost.cloudstream3.ui.home.HomeFragment.Companion.bindChips
import com.lagradost.cloudstream3.ui.home.HomeFragment.Companion.getDisplayName
import com.lagradost.cloudstream3.ui.search.PluginSearchDialog
import com.lagradost.cloudstream3.ui.search.SourceOrder
import com.lagradost.cloudstream3.utils.AppContextUtils.filterProviderByPreferredMedia
import com.lagradost.cloudstream3.utils.AppContextUtils.getApiProviderLangSettings
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.PlusSettings
import com.lagradost.cloudstream3.utils.SingleSelectionHelper.showBottomDialog
import com.lagradost.cloudstream3.utils.SubtitleHelper.getFlagFromIso
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe

/** Chooses what the homepage shows, in as many columns as wanted */
class HomeSitePicker(
    private val context: Context,
    private val selectedApiName: String?,
    private val callback: (String) -> Unit,
) {
    /** @param api null for everything that is not a site */
    private class Entry(val name: String, val label: String, val api: MainAPI?)

    private val activity: Activity? = context.getActivity()
    private val dialog = BottomSheetDialog(context)
    private val binding = HomeSelectMainpageBinding.inflate(LayoutInflater.from(context))
    private val sites = context.filterProviderByPreferredMedia().distinctBy { it.name }
    private val types = DataStoreHelper.homePreference.toMutableList()
    private val entries = ArrayList<Entry>()

    private inner class Holder(val item: HomeSiteItemBinding) : RecyclerView.ViewHolder(item.root)

    private val adapter: RecyclerView.Adapter<Holder> = object : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = entries.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(
            HomeSiteItemBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        )

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val entry = entries[position]
            val columns = PlusSettings.homeColumns
            holder.item.apply {
                siteName.text = entry.label
                siteName.maxLines = if (columns == 1) 1 else 2
                siteName.setTextSize(
                    TypedValue.COMPLEX_UNIT_SP,
                    when (columns) {
                        1 -> 16f
                        2 -> 14f
                        3 -> 12f
                        else -> 11f
                    }
                )
                root.isActivated = entry.name == selectedApiName
                val isCustom = entry.name == CustomHome.NAME
                // No space for it in the others, there a long press does the same
                siteSettings.isVisible = isCustom || (entry.api != null && columns <= 2)
                siteSettings.setOnClickListener { openSettings(entry) }
                root.setOnClickListener { select(entry) }
            }
        }
    }

    private fun select(entry: Entry) {
        if (entry.name == CustomHome.NAME && CustomHome.rows.isEmpty()) {
            editCustom()
            return
        }
        dialog.dismissSafe()
        callback(entry.name)
    }

    private fun editCustom() {
        CustomHomeDialog(context, sites) {
            dialog.dismissSafe()
            callback(CustomHome.NAME)
        }.show()
    }

    private fun openSettings(entry: Entry) {
        if (entry.name == CustomHome.NAME) editCustom()
        else activity?.let { PluginSearchDialog.open(it, entry.name) }
    }

    /** Held without moving it */
    private fun showMenu(entry: Entry) {
        if (entry.name == CustomHome.NAME) editCustom()
        if (entry.api == null) return
        val options = listOf(
            context.getString(R.string.home_to_top), context.getString(R.string.title_settings)
        )
        activity.showBottomDialog(options, -1, entry.label, false, {}) { index ->
            if (index == 0) {
                val names = visibleNames()
                saveOrder(listOf(entry.name) + (names - entry.name))
                updateList()
            } else openSettings(entry)
        }
    }

    private fun visibleNames() = entries.filter { it.api != null }.map { it.name }

    private fun order() = PlusSettings.homeOrder ?: DataStoreHelper.pinnedProviders.reversed()

    /** @param visible The new order of what is in the list, everything else keeps its place */
    private fun saveOrder(visible: List<String>) {
        val old = order()
        val all = SourceOrder.byPriority(sites.map { it.name }.sortedBy { it.lowercase() }, old)
        val new = SourceOrder.merge(all, visible)
        // Plugins that are not loaded right now
        PlusSettings.homeOrder = new + (old - new.toSet())
    }

    private val touchHelper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
        ItemTouchHelper.UP or ItemTouchHelper.DOWN or ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT,
        0
    ) {
        private var held: Entry? = null
        private var isMoved = false

        private fun entryOf(holder: RecyclerView.ViewHolder) =
            entries.getOrNull(holder.bindingAdapterPosition)

        override fun canDropOver(
            recyclerView: RecyclerView,
            current: RecyclerView.ViewHolder,
            target: RecyclerView.ViewHolder
        ) = entryOf(current)?.api != null && entryOf(target)?.api != null

        override fun onMove(
            recyclerView: RecyclerView,
            viewHolder: RecyclerView.ViewHolder,
            target: RecyclerView.ViewHolder
        ): Boolean {
            val from = viewHolder.bindingAdapterPosition
            val to = target.bindingAdapterPosition
            if (from !in entries.indices || to !in entries.indices) return false
            isMoved = true
            entries.add(to, entries.removeAt(from))
            adapter.notifyItemMoved(from, to)
            return true
        }

        override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit

        override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
            super.onSelectedChanged(viewHolder, actionState)
            if (viewHolder == null || actionState != ItemTouchHelper.ACTION_STATE_DRAG) return
            held = entryOf(viewHolder)
            isMoved = false
            viewHolder.itemView.alpha = 0.7f
            // Otherwise it moves together with the site
            dialog.behavior.isDraggable = false
        }

        override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
            super.clearView(recyclerView, viewHolder)
            viewHolder.itemView.alpha = 1f
            dialog.behavior.isDraggable = true
            val entry = held ?: return
            held = null
            if (isMoved) saveOrder(visibleNames()) else recyclerView.post { showMenu(entry) }
        }
    })

    @SuppressLint("NotifyDataSetChanged")
    private fun updateList() {
        DataStoreHelper.homePreference = types
        val langs = context.getApiProviderLangSettings()
        val isMultiLang = langs.size > 1 || langs.contains(AllLanguagesName)
        val byName = sites.filter { api -> api.supportedTypes.any { it in types } }
            .sortedBy { it.name.lowercase() }.associateBy { it.name }
        val sorted = SourceOrder.byPriority(byName.keys.toList(), order())
            .mapNotNull { byName[it] }

        fun special(name: String) = Entry(name, context.getDisplayName(name) ?: name, null)

        entries.clear()
        entries += special(CustomHome.NAME)
        sorted.mapTo(entries) { api ->
            val flag = if (isMultiLang) getFlagFromIso(api.lang)?.plus(" ").orEmpty() else ""
            Entry(api.name, flag + api.name, api)
        }
        entries += special(randomApi.name)
        entries += special(noneApi.name)
        adapter.notifyDataSetChanged()
    }

    private fun addChip(text: String, isActive: Boolean, onClick: () -> Unit) {
        val group = binding.homeSiteOptions
        val chip: Chip =
            SearchFilterChipBinding.inflate(LayoutInflater.from(context), group, false).root
        chip.text = text
        chip.isChecked = isActive
        chip.setOnClickListener { onClick() }
        group.addView(chip)
    }

    @SuppressLint("NotifyDataSetChanged")
    private fun bindOptions() {
        binding.homeSiteOptions.removeAllViews()
        for (columns in 1..4) {
            addChip("▦ $columns", columns == PlusSettings.homeColumns) {
                PlusSettings.homeColumns = columns
                (binding.homeSites.layoutManager as? GridLayoutManager)?.spanCount = columns
                adapter.notifyDataSetChanged()
                bindOptions()
            }
        }
        addChip(context.getString(R.string.plugin_search_random), PlusSettings.randomOnHome) {
            PlusSettings.randomOnHome = !PlusSettings.randomOnHome
            bindOptions()
            MainActivity.reloadHomeEvent.invoke(true)
        }
    }

    fun show() {
        dialog.setContentView(binding.root)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true

        val available = sites.flatMap { it.supportedTypes }.distinct()
        // The list would be empty if no site has any of the selected types
        if (available.none { it in types }) types.addAll(available)

        binding.homeSites.layoutManager = GridLayoutManager(context, PlusSettings.homeColumns)
        binding.homeSites.adapter = adapter
        touchHelper.attachToRecyclerView(binding.homeSites)
        bindOptions()
        binding.tvtypesChipsScroll.root.isVisible = available.size > 1
        bindChips(binding.tvtypesChipsScroll.tvtypesChips, types, available) { list ->
            types.clear()
            types.addAll(list)
            updateList()
        }
        updateList()
        dialog.show()
        binding.root.fillSheet()
    }
}

/** The same size no matter how much is in it */
private fun View.fillSheet() {
    (parent as? View)?.updateLayoutParams { height = ViewGroup.LayoutParams.MATCH_PARENT }
}

/** Chooses the rows of [CustomHome], in the order they are selected */
class CustomHomeDialog(
    private val context: Context,
    private val sites: List<MainAPI>,
    private val onSaved: () -> Unit,
) {
    /** @param row null for the title of a site that has more than one row */
    private class Item(val site: String, val row: CustomHomeRow?)

    private val binding = HomeCustomBinding.inflate(LayoutInflater.from(context))
    private val selected = LinkedHashSet(CustomHome.rows)
    private val opened = HashSet<String>()
    private val items = ArrayList<Item>()

    private val rowsOfSite: Map<String, List<CustomHomeRow>>
    private val names: List<String>

    init {
        val loaded = sites.associate { api -> api.name to CustomHome.rowsOf(api.name, api.mainPage.map { it.name }) }
        // Without this it would be impossible to remove rows the site no longer has
        val old = selected.groupBy { it.site }
        rowsOfSite = (loaded.keys + old.keys).associateWith { name ->
            (loaded[name].orEmpty() + old[name].orEmpty()).distinct()
        }
        names = rowsOfSite.keys.sortedWith(compareBy({ it !in old }, { it.lowercase() }))
    }

    private inner class Holder(val item: HomeCustomItemBinding) : RecyclerView.ViewHolder(item.root)

    private val adapter: RecyclerView.Adapter<Holder> = object : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(
            HomeCustomItemBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        )

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val data = items[position]
            val row = data.row
            holder.item.apply {
                customCheck.isVisible = row != null
                customTitle.isVisible = row == null
                customCheck.setOnCheckedChangeListener(null)
                if (row != null) {
                    customCheck.text =
                        if (rowsOfSite[row.site].orEmpty().size > 1) row.category.ifBlank { row.site }
                        else row.site
                    customCheck.isChecked = row in selected
                    customCheck.setOnCheckedChangeListener { _, isChecked ->
                        if (isChecked) selected += row else selected -= row
                        updateTitle(data.site)
                    }
                } else {
                    val count = rowsOfSite[data.site].orEmpty().count { it in selected }
                    val arrow = if (data.site in opened) "▾" else "▸"
                    customTitle.text = "$arrow ${data.site}" + if (count > 0) "  ✓ $count" else ""
                    customTitle.setOnClickListener {
                        if (!opened.add(data.site)) opened.remove(data.site)
                        updateList()
                    }
                }
            }
        }
    }

    private fun updateTitle(site: String) {
        val index = items.indexOfFirst { it.site == site && it.row == null }
        if (index >= 0) binding.customList.post { adapter.notifyItemChanged(index) }
    }

    @SuppressLint("NotifyDataSetChanged")
    private fun updateList() {
        items.clear()
        for (name in names) {
            val rows = rowsOfSite[name].orEmpty()
            if (rows.size == 1) {
                // The name of the site says more than the name of its only row
                items += Item(name, rows.first())
                continue
            }
            items += Item(name, null)
            if (name in opened) rows.mapTo(items) { Item(name, it) }
        }
        adapter.notifyDataSetChanged()
    }

    fun show() {
        if (names.isEmpty()) {
            showToast(R.string.plugin_search_none)
            return
        }
        val dialog = BottomSheetDialog(context)
        dialog.setContentView(binding.root)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true

        binding.customList.layoutManager = GridLayoutManager(context, 2).apply {
            spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int): Int {
                    val item = items.getOrNull(position) ?: return 2
                    // Sites always use the entire width, their rows are next to each other
                    return if (item.row != null && rowsOfSite[item.site].orEmpty().size > 1) 1 else 2
                }
            }
        }
        binding.customList.adapter = adapter
        updateList()

        binding.customClear.setOnClickListener {
            selected.clear()
            updateList()
        }
        binding.customSave.setOnClickListener {
            CustomHome.rows = selected.toList()
            dialog.dismissSafe()
            if (selected.isNotEmpty()) onSaved()
        }
        dialog.show()
        binding.root.fillSheet()
    }
}
