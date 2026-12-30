package com.lagradost.cloudstream3.ui.home

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.Chip
import com.google.android.material.tabs.TabLayout
import com.lagradost.cloudstream3.AllLanguagesName
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getActivity
import com.lagradost.cloudstream3.CommonActivity.showToast
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.databinding.HomeCustomBinding
import com.lagradost.cloudstream3.databinding.HomeCustomItemBinding
import com.lagradost.cloudstream3.databinding.HomeCustomSelectedBinding
import com.lagradost.cloudstream3.databinding.HomeSelectMainpageBinding
import com.lagradost.cloudstream3.databinding.HomeSiteItemBinding
import com.lagradost.cloudstream3.databinding.SearchFilterChipBinding
import com.lagradost.cloudstream3.mvvm.safeAsync
import com.lagradost.cloudstream3.ui.APIRepository.Companion.noneApi
import com.lagradost.cloudstream3.ui.APIRepository.Companion.randomApi
import com.lagradost.cloudstream3.ui.home.HomeFragment.Companion.bindChips
import com.lagradost.cloudstream3.ui.home.HomeFragment.Companion.getDisplayName
import com.lagradost.cloudstream3.ui.search.PluginSearchDialog
import com.lagradost.cloudstream3.ui.search.SearchFilterSheets
import com.lagradost.cloudstream3.ui.search.SourceOrder
import com.lagradost.cloudstream3.ui.search.siteTitle
import com.lagradost.cloudstream3.ui.settings.Globals.PHONE
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.utils.AppContextUtils.filterProviderByPreferredMedia
import com.lagradost.cloudstream3.utils.AppContextUtils.getApiProviderLangSettings
import com.lagradost.cloudstream3.utils.Coroutines.main
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.PlusSettings
import com.lagradost.cloudstream3.utils.SingleSelectionHelper.showBottomDialog
import com.lagradost.cloudstream3.utils.SingleSelectionHelper.showMultiDialog
import com.lagradost.cloudstream3.utils.SubtitleHelper.getFlagFromIso
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe
import com.lagradost.cloudstream3.utils.UIHelper.hideKeyboard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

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
        // Not below the other one, so that the back gesture leads to the homepage
        dialog.dismissSafe()
        CustomHomeDialog(
            context, sites,
            onSaved = { callback(CustomHome.NAME) }
        ).show()
    }

    /** Phones only have the own homepage */
    fun open() {
        if (isLayout(PHONE) && sites.isNotEmpty()) editCustom() else show()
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
        val all = SourceOrder.byPriority(sites.map { it.name }.sortedBy { siteTitle(it).lowercase() }, old)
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
            .sortedBy { siteTitle(it.name).lowercase() }.associateBy { it.name }
        val sorted = SourceOrder.byPriority(byName.keys.toList(), order())
            .mapNotNull { byName[it] }

        fun special(name: String) = Entry(name, context.getDisplayName(name) ?: name, null)

        val old = entries.toList()
        val updated = ArrayList<Entry>(sorted.size + 3)
        updated += special(CustomHome.NAME)
        sorted.mapTo(updated) { api ->
            val flag = if (isMultiLang) getFlagFromIso(api.lang)?.plus(" ").orEmpty() else ""
            Entry(api.name, flag + siteTitle(api.name), api)
        }
        updated += special(randomApi.name)
        updated += special(noneApi.name)
        entries.clear()
        entries += updated
        DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = old.size
            override fun getNewListSize() = updated.size
            override fun areItemsTheSame(a: Int, b: Int) = old[a].name == updated[b].name
            override fun areContentsTheSame(a: Int, b: Int) = old[a].label == updated[b].label
        }, false).dispatchUpdatesTo(adapter)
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
                if (adapter.itemCount > 0) adapter.notifyItemRangeChanged(0, adapter.itemCount)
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
internal fun View.fillSheet() {
    (parent as? View)?.updateLayoutParams { height = ViewGroup.LayoutParams.MATCH_PARENT }
}

/** Chooses the rows of [CustomHome] and their order, or only categories if [isHome] is false.
 * Everything is saved when it is closed. */
class CustomHomeDialog(
    private val context: Context,
    private val sites: List<MainAPI>,
    private val isHome: Boolean = true,
    private val initial: List<CustomHomeRow> = CustomHome.rows,
    private val onSaved: (List<CustomHomeRow>) -> Unit,
) {
    private companion object {
        const val OPEN_MS = 450L
    }

    private enum class Type { SITE, ROW, OTHERS, REMOVED, SELECTED }

    private class Item(
        val type: Type, val site: String, val row: CustomHomeRow? = null,
        val rows: List<CustomHomeRow> = emptyList()
    )

    private var flatAddItems: List<Item> = emptyList()
    private var packedWidth = 0
    private val chipWidths = HashMap<Pair<String, String>, Int>()
    private val measuringChip by lazy { CategoryChip(binding.root.context) }
    private var draggingSelected = false
    private var isSwipeCommit = false

    private val binding = HomeCustomBinding.inflate(LayoutInflater.from(context))

    /** In the order they are shown */
    private val selected = ArrayList(initial)
    private val opened = HashSet<String>()
    private val selectedItems = ArrayList<Item>()
    private val addItems = ArrayList<Item>()
    /** 0 as the sites have them, 1 by name, 2 by the number of videos */
    private var sortMode = 0

    /** All categories that the plugin of a site does not have, not there while they are loading */
    private val others = HashMap<String, List<CustomHomeRow>>()

    /** Sites that show these too */
    private val withOthers = HashSet<String>()
    private val removed = HashMap<String, Set<String>>()
    private val counts = HashMap<CustomHomeRow, Int>()

    private val lengths = HashMap(CustomHome.lengths)
    private val countScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val countLimit = Semaphore(3)
    private val othersLimit = Semaphore(4)
    private val counting = HashSet<String>()

    /** The number of videos, looks for it if it is not known */
    private fun countOf(row: CustomHomeRow): String {
        val known = counts[row]?.let { SiteCategories.format(it) } ?: CustomHome.totalOf(row.label)
        if (known != null) return " · $known"
        // There are thousands of the others
        if (row.link.isNotEmpty() && !isSelected(row)) return ""
        val api = sites.firstOrNull { it.name == row.site } ?: return ""
        if (counting.add(row.label)) countScope.launch {
            countLimit.withPermit { safeAsync { CustomHome.findTotal(api, row) } }
        }
        return ""
    }

    private fun pickLength(label: String) {
        val old = lengths[label] ?: lengths[CustomHome.ALL_ROWS]
        SearchFilterSheets.pickLength(context, old?.min, old?.max) { min, max ->
            val limit = CustomHome.LengthLimit(min, max)
            if (limit.isEmpty) lengths.remove(label) else lengths[label] = limit
            updateList()
        }
    }

    private fun lengthName(limit: CustomHome.LengthLimit?): String =
        SearchFilterSheets.lengthName(context, limit?.min, limit?.max)

    /** The first tab, with what is selected */
    private var isOrdering = selected.isNotEmpty()

    /** What is looked for in the second tab */
    private var query = ""

    private val rowsOfSite = HashMap<String, List<CustomHomeRow>>()
    private val names: List<String>

    init {
        for (api in sites)
            rowsOfSite[api.name] = CustomHome.rowsOf(api.name, api.mainPage.map { it.name })
        // Without this it would be impossible to remove rows the site no longer has
        val old = selected.groupBy { it.site }
        for ((site, rows) in old)
            rowsOfSite[site] = (rowsOfSite[site].orEmpty() + rows).distinctBy { it.label }
        names = rowsOfSite.keys.sortedWith(compareBy(
            { it !in old }, { SourceOrder.rankOf(it) }, { siteTitle(it).lowercase() }
        ))
        // Everything can be seen at once, a touch on the site or the button closes it
        opened += names
        for (name in names) removed[name] = RemovedCategories.of(name).toSet()
    }

    private fun isSelected(row: CustomHomeRow) = selected.any { it.label == row.label }

    private class ItemHolder(val item: HomeCustomItemBinding) : RecyclerView.ViewHolder(item.root)
    private class ChipsHolder(val flow: CategoryFlow) : RecyclerView.ViewHolder(flow)

    private class SelectedHolder(val item: HomeCustomSelectedBinding) :
        RecyclerView.ViewHolder(item.root)

    private val touchHelper: ItemTouchHelper = ItemTouchHelper(object :
        ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {
        override fun getMovementFlags(
            recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder
        ): Int = if (isOrdering) super.getMovementFlags(recyclerView, viewHolder) else 0

        override fun onMove(
            recyclerView: RecyclerView,
            viewHolder: RecyclerView.ViewHolder,
            target: RecyclerView.ViewHolder
        ): Boolean {
            val from = viewHolder.bindingAdapterPosition
            val to = target.bindingAdapterPosition
            if (from !in selected.indices || to !in selected.indices) return false
            selected.add(to, selected.removeAt(from))
            selectedItems.add(to, selectedItems.removeAt(from))
            selectedAdapter.notifyItemMoved(from, to)
            return true
        }

        override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit

        override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
            super.onSelectedChanged(viewHolder, actionState)
            if (actionState == ItemTouchHelper.ACTION_STATE_DRAG) draggingSelected = true
            else if (actionState == ItemTouchHelper.ACTION_STATE_IDLE) draggingSelected = false
            if (actionState == ItemTouchHelper.ACTION_STATE_DRAG) viewHolder?.itemView?.apply {
                alpha = 0.8f
                scaleX = 1.03f
                scaleY = 1.03f
            }
        }

        override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
            super.clearView(recyclerView, viewHolder)
            viewHolder.itemView.apply {
                alpha = 1f
                scaleX = 1f
                scaleY = 1f
            }
        }
    })


    private val selectedAdapter: RecyclerView.Adapter<RecyclerView.ViewHolder> =
        object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = selectedItems.size

            override fun onCreateViewHolder(
                parent: ViewGroup, viewType: Int
            ): RecyclerView.ViewHolder = SelectedHolder(
                HomeCustomSelectedBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            )

            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                bindSelected(holder as SelectedHolder)
            }
        }

    private val addAdapter: RecyclerView.Adapter<RecyclerView.ViewHolder> =
        object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = addItems.size

            override fun getItemViewType(position: Int): Int =
                if (addItems[position].type == Type.ROW) 1 else 0

            override fun onCreateViewHolder(
                parent: ViewGroup, viewType: Int
            ): RecyclerView.ViewHolder {
                if (viewType == 1) {
                    val flow = CategoryFlow(parent.context)
                    flow.layoutParams = RecyclerView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                    val side = parent.context.chipDp(12)
                    flow.setPadding(side, 0, side, parent.context.chipDp(6))
                    return ChipsHolder(flow)
                }
                return ItemHolder(
                    HomeCustomItemBinding.inflate(LayoutInflater.from(parent.context), parent, false)
                )
            }

            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                val data = addItems[position]
                if (holder is ChipsHolder) bindChips(holder.flow, data)
                else bindItem((holder as ItemHolder).item, data)
            }
        }

    private fun categoryName(row: CustomHomeRow) = row.category.ifBlank { siteTitle(row.site) }

    private fun availableChipWidth(): Int {
        val width = binding.customAddList.width.takeIf { it > 0 }
            ?: context.resources.displayMetrics.widthPixels
        return (width - context.chipDp(12) * 2).coerceAtLeast(1)
    }

    private fun packCategories(items: List<Item>): List<Item> {
        val available = availableChipWidth()
        packedWidth = available
        val gap = context.chipDp(6)
        val result = ArrayList<Item>()
        var line = ArrayList<CustomHomeRow>()
        var used = 0
        var site = ""

        fun flush() {
            if (line.isNotEmpty()) {
                result += Item(Type.ROW, site, line.first(), line)
                line = ArrayList()
                used = 0
            }
        }

        for (item in items) {
            val row = item.row
            if (item.type != Type.ROW || row == null) {
                flush()
                result += item
                continue
            }
            if (site != item.site) flush()
            site = item.site
            val name = categoryName(row)
            // Counts are still loaded only for categories that are on screen
            val count = counts[row]?.let { SiteCategories.format(it) } ?: CustomHome.totalOf(row.label).orEmpty()
            val key = name to count
            val width = chipWidths.getOrPut(key) {
                measuringChip.preferredWidth(name, count)
            }.coerceAtMost(available)
            if (line.isNotEmpty() && used + gap + width > available) flush()
            used += (if (line.isEmpty()) 0 else gap) + width
            line += row
        }
        flush()
        return result
    }

    private fun bindChips(flow: CategoryFlow, data: Item) {
        while (flow.childCount > data.rows.size) flow.removeViewAt(flow.childCount - 1)
        data.rows.forEachIndexed { index, row ->
            val chip = if (index < flow.childCount) flow.getChildAt(index) as CategoryChip
            else CategoryChip(flow.context).also { flow.addView(it) }
            val name = categoryName(row)
            val count = countOf(row).removePrefix(" · ")
            chip.bind(name, count, isSelected(row))
            chip.setOnClickListener {
                if (isSelected(row)) selected.removeAll { it.label == row.label }
                else {
                    selected += row
                    val api = sites.firstOrNull { it.name == row.site }
                    if (isHome && api != null) CustomHome.preload(api, row)
                }
                chip.bind(name, countOf(row).removePrefix(" · "), isSelected(row))
                syncSelected()
                updateTitle(data.site)
                updateTexts()
            }
            chip.setOnLongClickListener {
                showMenu(row)
                true
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun bindSelected(holder: SelectedHolder) = holder.item.apply {
        val row = selectedItems.getOrNull(holder.bindingAdapterPosition)?.row ?: return@apply
        selectedTitle.text = row.category.ifBlank { siteTitle(row.site) }
        val length = lengths[row.label]?.let { " · " + lengthName(it) }.orEmpty()
        selectedSite.text = siteTitle(row.site) + countOf(row) + length
        selectedLength.isVisible = isHome
        selectedLength.alpha = if (row.label in lengths) 1f else 0.5f
        selectedLength.setOnClickListener { pickLength(row.label) }
        selectedDrag.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) touchHelper.startDrag(holder)
            false
        }
        selectedRemove.setOnClickListener {
            val index = holder.bindingAdapterPosition
            if (index !in selected.indices) return@setOnClickListener
            selected.removeAt(index)
            selectedItems.removeAt(index)
            selectedAdapter.notifyItemRemoved(index)
            refreshAddChecks()
            updateTexts()
        }
    }


    private fun bindItem(item: HomeCustomItemBinding, data: Item) = item.apply {
        val isRow = data.type == Type.ROW
        customTitle.isVisible = !isRow
        val activity = context.getActivity()
        customSettings.isVisible = !isRow && activity != null &&
                data.type == Type.SITE && sites.any { it.name == data.site }
        customSettings.setImageResource(R.drawable.ic_outline_settings_24)
        customSettings.contentDescription = context.getString(R.string.title_settings)
        customSettings.setOnClickListener {
            activity?.let { PluginSearchDialog.open(it, data.site) }
        }
        customTitle.setOnClickListener(null)
        customTitle.isClickable = false
        when (data.type) {
            Type.ROW -> Unit

            Type.SITE -> {
                val count = selected.count { it.site == data.site }
                val arrow = if (data.site in opened || query.isNotEmpty()) "▾" else "▸"
                customTitle.text = "$arrow ${siteTitle(data.site)}" + if (count > 0) "  ✓ $count" else ""
                customTitle.setOnClickListener {
                    if (!opened.add(data.site)) opened.remove(data.site)
                    updateList()
                }
            }

            Type.OTHERS -> {
                val rows = others[data.site]
                customTitle.text = when {
                    data.site in withOthers && rows == null ->
                        context.getString(R.string.categories_searching)

                    data.site in withOthers -> context.getString(R.string.categories_less)
                    rows == null -> context.getString(R.string.categories_more)
                    else -> context.getString(R.string.categories_more) + " · " +
                            visible(data.site, rows).size
                }
                customTitle.setOnClickListener { toggleOthers(data.site) }
            }

            Type.REMOVED -> {
                customTitle.text = context.getString(
                    R.string.categories_removed, removed[data.site].orEmpty().size
                )
                customTitle.setOnClickListener { restore(data.site) }
            }

            Type.SELECTED -> Unit
        }
    }

    /** Without what was removed, but nothing that is selected may be impossible to find */
    private fun visible(site: String, rows: List<CustomHomeRow>): List<CustomHomeRow> {
        val gone = removed[site].orEmpty()
        return if (gone.isEmpty()) rows else rows.filter { it.category !in gone || isSelected(it) }
    }

    private fun loadOthers(api: MainAPI) {
        // Those that are selected are already above these
        val shown = rowsOfSite[api.name].orEmpty()
        countScope.launch {
            val all = othersLimit.withPermit { safeAsync { SiteCategories.othersOf(api) } }.orEmpty()
            // There are thousands of them, so nothing of this may stop the page
            val known = shown.mapTo(HashSet()) { it.label.lowercase() }
            val found = HashMap<CustomHomeRow, Int>()
            val rows = all.map { category ->
                CustomHomeRow(api.name, category.name, category.url).also { row ->
                    category.count?.let { found[row] = it }
                }
            }.filter { it.label.lowercase() !in known }
            main {
                counts += found
                if (rows.isEmpty()) {
                    if (withOthers.remove(api.name)) {
                        showToast(R.string.categories_none)
                        updateList()
                    }
                    return@main
                }
                others[api.name] = rows
                if (isOrdering) return@main
                if (api.name in withOthers || query.isNotEmpty()) updateList()
                else updateItem(api.name, Type.OTHERS)
            }
        }
    }

    private fun toggleOthers(site: String) {
        if (!withOthers.add(site)) {
            // It is on its way
            if (others[site] == null) return
            withOthers.remove(site)
        } else if (others[site] == null)
            sites.firstOrNull { it.name == site }?.let { loadOthers(it) }
        updateList()
    }

    private fun showMenu(row: CustomHomeRow) {
        val options = listOf(context.getString(R.string.categories_remove))
        context.getActivity().showBottomDialog(options, -1, row.category, false, {}) {
            RemovedCategories.add(row.site, row.category)
            removed[row.site] = RemovedCategories.of(row.site).toSet()
            selected.removeAll { it.label == row.label }
            updateList()
        }
    }

    private fun restore(site: String) {
        val names = removed[site].orEmpty().sortedBy { it.lowercase() }
        context.getActivity().showMultiDialog(
            names, emptyList(), context.getString(R.string.categories_restore), {}
        ) { picked ->
            RemovedCategories.restore(site, picked.map { names[it] })
            removed[site] = RemovedCategories.of(site).toSet()
            updateList()
        }
    }

    private fun updateTitle(site: String) = updateItem(site, Type.SITE)

    private fun updateItem(site: String, type: Type) {
        val index = addItems.indexOfFirst { it.site == site && it.type == type }
        if (index >= 0) binding.customAddList.post { addAdapter.notifyItemChanged(index) }
    }

    private fun updateTexts() {
        binding.customTabs.getTabAt(0)?.text =
            context.getString(R.string.home_custom_selected, selected.size)
        val empty = isOrdering && selected.isEmpty()
        binding.customHint.isVisible = empty
        if (empty) binding.customHint.setText(R.string.home_custom_empty)
        binding.customHomeOptions.isVisible = isOrdering
        binding.customLength.isVisible = isOrdering && isHome
        binding.customFindHolder.isVisible = !isOrdering
        // Everything that is found is open anyway
        binding.customFold.isVisible = query.isEmpty()
        binding.customFold.setText(
            if (opened.isEmpty()) R.string.home_custom_open_all else R.string.home_custom_close_all
        )
        binding.customLength.text =
            context.getString(R.string.search_length) + ": " + lengthName(lengths[CustomHome.ALL_ROWS])
    }


    private fun syncSelected() {
        val old = selectedItems.toList()
        selectedItems.clear()
        selected.mapTo(selectedItems) { Item(Type.SELECTED, it.site, it) }
        DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = old.size
            override fun getNewListSize() = selectedItems.size
            override fun areItemsTheSame(a: Int, b: Int) =
                old[a].row?.label == selectedItems[b].row?.label
            override fun areContentsTheSame(a: Int, b: Int) =
                old[a].row == selectedItems[b].row
        }, false).dispatchUpdatesTo(selectedAdapter)
    }

    private fun refreshAddChecks() {
        if (addItems.isEmpty()) return
        addAdapter.notifyItemRangeChanged(0, addItems.size)
    }

    private fun countValue(row: CustomHomeRow): Int {
        counts[row]?.let { return it }
        val text = CustomHome.totalOf(row.label) ?: return -1
        return text.filter { it.isDigit() }.toIntOrNull() ?: -1
    }

    private fun sortedRows(rows: List<CustomHomeRow>): List<CustomHomeRow> = when (sortMode) {
        1 -> rows.sortedBy { it.category.ifBlank { siteTitle(it.site) }.lowercase() }
        2 -> rows.sortedWith(compareByDescending<CustomHomeRow> { countValue(it) }.thenBy {
            it.category.lowercase()
        })
        else -> rows
    }

    private fun updateList() {
        syncSelected()
        val oldItems = addItems.toList()
        addItems.clear()
        for (name in names) {
            val known = visible(name, rowsOfSite[name].orEmpty())
            val more = visible(name, others[name].orEmpty())
            val isSite = name.contains(query, ignoreCase = true)
            val rows = if (isSite) known + if (name in withOthers) more else emptyList()
            else (known + more).filter { it.category.contains(query, ignoreCase = true) }
            if (!isSite && rows.isEmpty()) continue
            addItems += Item(Type.SITE, name)
            if (query.isEmpty() && name !in opened) continue
            sortedRows(rows).mapTo(addItems) { Item(Type.ROW, name, it) }
            if (!isSite) continue
            if (sites.any { it.name == name }) addItems += Item(Type.OTHERS, name)
            if (!removed[name].isNullOrEmpty()) addItems += Item(Type.REMOVED, name)
        }
        updateTexts()
        flatAddItems = addItems.toList()
        val packed = packCategories(flatAddItems)
        addItems.clear()
        addItems.addAll(packed)
        showAddChanges(oldItems)
    }

    private fun showAddChanges(oldItems: List<Item>) {
        DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = oldItems.size
            override fun getNewListSize() = addItems.size
            override fun areItemsTheSame(a: Int, b: Int) =
                oldItems[a].type == addItems[b].type && oldItems[a].site == addItems[b].site &&
                        oldItems[a].row == addItems[b].row
            override fun areContentsTheSame(a: Int, b: Int) = false
        }, false).dispatchUpdatesTo(addAdapter)
    }

    private fun showTab() {
        binding.customList.translationX = 0f
        binding.customAddList.translationX = 0f
        binding.customList.isVisible = isOrdering
        binding.customAddList.isVisible = !isOrdering
        updateTexts()
    }

    private fun repackCategories(force: Boolean = false) {
        val list = binding.customAddList
        if (list.isComputingLayout) {
            list.post { repackCategories(force) }
            return
        }
        val width = availableChipWidth()
        if (width != packedWidth) chipWidths.clear()
        val packed = packCategories(flatAddItems)
        val changed = packed.size != addItems.size || packed.indices.any {
            val a = packed[it]
            val b = addItems[it]
            a.type != b.type || a.site != b.site || a.rows != b.rows
        }
        if (changed) {
            val old = addItems.toList()
            addItems.clear()
            addItems.addAll(packed)
            showAddChanges(old)
        } else if (force && addItems.isNotEmpty()) {
            addAdapter.notifyItemRangeChanged(0, addItems.size, Any())
        }
    }

    private fun save() {
        val rows = selected.toList()
        val isRandom = binding.customRandom.isChecked
        if (rows == initial && (!isHome || isRandom == CustomHome.isRandom && lengths == CustomHome.lengths)) return
        if (isHome) {
            // There is no homepage without anything
            if (rows.isEmpty()) return
            CustomHome.rows = rows
            CustomHome.isRandom = isRandom
            CustomHome.lengths = lengths
        }
        onSaved(rows)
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
        // Otherwise it closes instead of moving a row
        dialog.behavior.isDraggable = false

        binding.customList.layoutManager = androidx.recyclerview.widget.LinearLayoutManager(context)
        binding.customAddList.layoutManager = androidx.recyclerview.widget.LinearLayoutManager(context)
        // No animation, so switching tabs or ticking a category does not blink
        binding.customList.itemAnimator = null
        binding.customAddList.itemAnimator = null
        binding.customList.setItemViewCacheSize(12)
        binding.customAddList.setItemViewCacheSize(16)
        binding.customList.adapter = selectedAdapter
        binding.customAddList.adapter = addAdapter
        touchHelper.attachToRecyclerView(binding.customList)
        binding.customPages.apply {
            first = binding.customList
            second = binding.customAddList
            isFirst = { isOrdering }
            isDragging = { draggingSelected }
            startsOnHandle = { x, y ->
                val list = binding.customList
                val child = if (isOrdering) list.findChildViewUnder(x, y) else null
                val handle = child?.findViewById<View>(R.id.selected_drag)
                if (child == null || handle == null) false else {
                    val localX = x - child.left - child.translationX
                    val localY = y - child.top - child.translationY
                    localX >= handle.left && localX < handle.right &&
                        localY >= handle.top && localY < handle.bottom
                }
            }
            onSwitched = { firstSelected ->
                isSwipeCommit = true
                binding.customTabs.getTabAt(if (firstSelected) 0 else 1)?.select()
                isSwipeCommit = false
            }
        }
        binding.customAddList.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left > 0 && right - left != oldRight - oldLeft &&
                availableChipWidth() != packedWidth
            ) {
                binding.customAddList.post { repackCategories() }
            }
        }
        showTab()

        binding.customTabs.apply {
            addTab(newTab(), isOrdering)
            addTab(newTab().setText(R.string.home_custom_add), !isOrdering)
            addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
                override fun onTabSelected(tab: TabLayout.Tab) {
                    if (!isSwipeCommit) binding.customPages.cancelSettling()
                    isOrdering = tab.position == 0
                    binding.customFind.clearFocus()
                    hideKeyboard(binding.customFind)
                    showTab()
                }

                override fun onTabUnselected(tab: TabLayout.Tab) = Unit
                override fun onTabReselected(tab: TabLayout.Tab) = Unit
            })
        }
        binding.customFind.doAfterTextChanged {
            query = it?.toString().orEmpty().trim()
            updateList()
        }
        binding.customFold.setOnClickListener {
            if (opened.isEmpty()) opened += names else opened.clear()
            updateList()
            binding.customAddList.scrollToPosition(0)
        }
        updateList()
        val order = names.withIndex().associate { it.value to it.index }
        // First the page itself has to be there
        binding.root.postDelayed({
            if (countScope.isActive)
                for (api in sites.sortedBy { order[it.name] }) if (others[api.name] == null) loadOthers(api)
        }, OPEN_MS)

        binding.customRandom.isVisible = isHome
        binding.customRandom.isChecked = CustomHome.isRandom
        if (!isHome) binding.customHeading.setText(R.string.shorts_categories)
        binding.customBack.setOnClickListener { dialog.dismissSafe() }
        binding.customSave.setOnClickListener { dialog.dismissSafe() }
        binding.customClear.setOnClickListener {
            selected.clear()
            updateList()
        }
        binding.customLength.setOnClickListener { pickLength(CustomHome.ALL_ROWS) }
        binding.customSort.setOnClickListener {
            sortMode = (sortMode + 1) % 3
            binding.customSort.setText(
                when (sortMode) {
                    1 -> R.string.home_custom_sort_name
                    2 -> R.string.home_custom_sort_count
                    else -> R.string.home_custom_sort
                }
            )
            updateList()
        }
        binding.customSort.setText(R.string.home_custom_sort)
        CustomHome.totalsVersion.observe(dialog) {
            if (selectedItems.isNotEmpty())
                selectedAdapter.notifyItemRangeChanged(0, selectedItems.size, Any())
            if (addItems.isNotEmpty()) repackCategories(force = true)
        }
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val bars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            view.setPadding(view.paddingLeft, bars.top, view.paddingRight, bars.bottom)
            insets
        }
        dialog.setOnDismissListener {
            countScope.cancel()
            save()
        }
        dialog.show()
        binding.root.fillSheet()
    }
}
