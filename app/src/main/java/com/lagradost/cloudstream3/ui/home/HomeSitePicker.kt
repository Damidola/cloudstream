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
    private val dialog by lazy { BottomSheetDialog(context) }
    private val binding by lazy { HomeSelectMainpageBinding.inflate(LayoutInflater.from(context)) }
    private val sites = context.filterProviderByPreferredMedia().distinctBy { it.name }
    private val types by lazy { DataStoreHelper.homePreference.toMutableList() }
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

    private var pickerShown = false

    private fun editCustom() {
        // Not below the other one, so that the back gesture leads to the homepage
        if (pickerShown) dialog.dismissSafe()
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
        activity?.let { act ->
            com.lagradost.cloudstream3.ui.search.CompactSortDialog.showOptions(act, entry.label, options, -1, null) { index ->
                if (index == 0) {
                    val names = visibleNames()
                    saveOrder(listOf(entry.name) + (names - entry.name))
                    updateList()
                } else openSettings(entry)
            }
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
            if (com.lagradost.cloudstream3.utils.PlusSettings.hapticsEnabled) {
                recyclerView.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            }
            return true
        }

        override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit

        override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
            super.onSelectedChanged(viewHolder, actionState)
            if (viewHolder == null || actionState != ItemTouchHelper.ACTION_STATE_DRAG) return
            held = entryOf(viewHolder)
            isMoved = false
            viewHolder.itemView.alpha = 0.7f
            if (com.lagradost.cloudstream3.utils.PlusSettings.hapticsEnabled) {
                viewHolder.itemView.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            }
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
        pickerShown = true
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

        /** Sorting and service rows that stay where the site puts them */
        val SERVICE_CATEGORIES = setOf(
            "новинки", "новое", "новые", "новые видео", "свежее", "свежие", "последние",
            "в тренде", "тренды", "популярное", "популярные", "самые популярные",
            "топ", "топ недели", "топ месяца", "топ года", "лучшие", "лучшее",
            "месяц", "неделя", "день", "год", "сегодня", "за неделю", "за месяц",
            "за все время", "все", "все категории", "все видео", "подборка", "подборки",
            "рекомендуемое", "рекомендации", "главная", "случайное", "случайные",
            "самые просматриваемые", "много просмотров", "лучшие по рейтингу",
            "самые длинные", "длинные", "новини", "новинки",
            "latest", "most recent", "recent", "new", "new videos", "trending",
            "popular", "popular videos", "popular last month", "most viewed",
            "top", "top rated", "top favorites", "best", "longest", "random",
            "home", "all", "all categories", "all videos", "recommended",
            "weekly", "monthly", "week", "month", "today", "hot", "featured"
        )
    }

    private enum class Type { SITE, ROW, OTHERS, REMOVED, SELECTED }

    private data class Item(
        val type: Type,
        val site: String,
        val row: CustomHomeRow? = null,
        val rows: List<CustomHomeRow> = emptyList(),
        val meta: String = ""
    )

    private var flatAddItems: List<Item> = emptyList()
    private var packedWidth = 0
    private val measuringChip by lazy { CategoryChip(binding.root.context) }
    private var draggingSelected = false

    private val binding = HomeCustomBinding.inflate(LayoutInflater.from(context))

    /** In the order they are shown */
    private val selected = ArrayList(initial)
    private val opened = HashSet<String>()
    private val selectedItems = ArrayList<Item>()
    private val addItems = ArrayList<Item>()
    /** 0 by the number of videos, 1 by name, 2 as the sites have them */
    private var sortMode = 0

    /** All categories that the plugin of a site does not have, not there while they are loading */
    private val others = HashMap<String, List<CustomHomeRow>>()

    /** Extra categories shown per site beyond the default 3 rows (+50 per tap) */
    private val expandedExtra = HashMap<String, Int>()
    private val loadingOthers = HashSet<String>()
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
        // Pre-populate already-cached SiteCategories from RAM so frame 0 has exact "Show more · N" counts with zero flicker
        for (api in sites) {
            val cached = SiteCategories.cachedOthersOf(api) ?: continue
            val known = rowsOfSite[api.name].orEmpty().mapTo(HashSet()) { it.label.lowercase() }
            val extraRows = ArrayList<CustomHomeRow>(cached.size)
            for (category in cached) {
                val row = CustomHomeRow(api.name, category.name, category.url)
                if (row.label.lowercase() !in known) {
                    category.count?.let { counts[row] = it }
                    extraRows += row
                }
            }
            others[api.name] = extraRows
        }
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
        ): Int = if (viewHolder is SelectedHolder)
            makeMovementFlags(ItemTouchHelper.UP or ItemTouchHelper.DOWN or
                ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT, 0)
        else makeMovementFlags(0, 0)

        override fun canDropOver(
            recyclerView: RecyclerView, current: RecyclerView.ViewHolder,
            target: RecyclerView.ViewHolder
        ): Boolean = current is SelectedHolder && target is SelectedHolder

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
                    val side = parent.context.chipDp(6)
                    flow.setPadding(side, 0, side, parent.context.chipDp(CHIP_GAP_DP))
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
        return (width - context.chipDp(6) * 2).coerceAtLeast(1)
    }

    private fun packCategories(items: List<Item>): List<Item> {
        val available = availableChipWidth()
        packedWidth = available
        val gap = context.chipDp(CHIP_GAP_DP)
        val result = ArrayList<Item>()
        var index = 0
        while (index < items.size) {
            val item = items[index]
            if (item.type != Type.ROW || item.row == null) {
                result += item
                index++
                continue
            }
            val site = item.site
            val group = ArrayList<CustomHomeRow>()
            while (index < items.size) {
                val next = items[index]
                val row = next.row
                if (next.type != Type.ROW || row == null || next.site != site) break
                group += row
                index++
            }
            val extraLimit = expandedExtra[site] ?: 0
            val visibleLines = if (query.isEmpty() && extraLimit <= 0) {
                // Only measure enough chips to fill 3 rows instead of all 100+ categories on open
                packChipRowsBounded(group.size, available, gap, 3) { idx ->
                    ChipWidthCache.getOrMeasure(measuringChip, categoryName(group[idx]), "").coerceAtMost(available)
                }
            } else {
                val widths = group.map { row ->
                    ChipWidthCache.getOrMeasure(measuringChip, categoryName(row), "").coerceAtMost(available)
                }
                val packedLines = packChipRows(widths, available, gap)
                if (query.isNotEmpty()) {
                    packedLines
                } else {
                    val baseCount = packedLines.take(3).sumOf { it.size }
                    val maxItems = baseCount + extraLimit
                    val kept = ArrayList<List<Int>>()
                    var taken = 0
                    for (line in packedLines) {
                        if (taken >= maxItems) break
                        if (taken + line.size <= maxItems) {
                            kept += line
                            taken += line.size
                        } else {
                            kept += line.take(maxItems - taken)
                            taken = maxItems
                        }
                    }
                    kept
                }
            }
            val shownCount = visibleLines.sumOf { it.size }
            hiddenInitialCounts[site] = (group.size - shownCount).coerceAtLeast(0)
            for (line in visibleLines) {
                val rows = line.map { group[it] }
                val meta = rows.joinToString(",") { if (isSelected(it)) "1" else "0" }
                result += Item(Type.ROW, site, rows.first(), rows, meta)
            }
        }
        return result
    }

    private fun bindChips(flow: CategoryFlow, data: Item) {
        while (flow.childCount > data.rows.size) flow.removeViewAt(flow.childCount - 1)
        data.rows.forEachIndexed { index, row ->
            val chip = if (index < flow.childCount) flow.getChildAt(index) as CategoryChip
            else CategoryChip(flow.context).also { flow.addView(it) }
            val name = categoryName(row)
            // The number is not shown, but it is still loaded for sorting by it
            countOf(row)
            chip.bind(name, "", isSelected(row))
            chip.setOnClickListener {
                keepScroll {
                    if (isSelected(row)) selected.removeAll { it.label == row.label }
                    else {
                        selected += row
                        val api = sites.firstOrNull { it.name == row.site }
                        if (isHome && api != null) CustomHome.preload(api, row)
                    }
                    countOf(row)
                    chip.bind(name, "", isSelected(row))
                    syncSelected()
                    updateTitle(data.site)
                    updateTexts()
                }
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
        selectedTitle.text = categoryName(row)
        val length = lengths[row.label]?.let { " · " + lengthName(it) }.orEmpty()
        countOf(row)
        selectedSite.text = siteTitle(row.site) + length
        root.background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = context.chipDp(11).toFloat()
            val primary = androidx.core.content.ContextCompat.getColor(context, android.R.color.transparent)
            setColor(primary)
            val value = android.util.TypedValue()
            context.theme.resolveAttribute(androidx.appcompat.R.attr.colorPrimary, value, true)
            val color = if (value.resourceId != 0)
                androidx.core.content.ContextCompat.getColor(context, value.resourceId) else value.data
            setColor(androidx.core.graphics.ColorUtils.setAlphaComponent(color, 45))
            setStroke(maxOf(1, context.chipDp(1)), androidx.core.graphics.ColorUtils.setAlphaComponent(color, 130))
        }
        val last = holder.bindingAdapterPosition == selectedItems.lastIndex
        (root.layoutParams as? android.view.ViewGroup.MarginLayoutParams)?.let { margins ->
            val right = context.chipDp(if (last && selectedItems.size % 2 == 1) 6 else 0)
            if (margins.rightMargin != right) {
                margins.rightMargin = right
                root.layoutParams = margins
            }
        }
        selectedLength.isVisible = isHome
        selectedLength.alpha = if (row.label in lengths) 1f else 0.5f
        selectedLength.setOnClickListener { pickLength(row.label) }
        selectedDrag.setOnTouchListener { _, event ->
            if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) touchHelper.startDrag(holder)
            false
        }
        selectedRemove.setOnClickListener {
            val index = holder.bindingAdapterPosition
            if (index !in selected.indices) return@setOnClickListener
            keepScroll {
                val removedRow = selected.removeAt(index)
                syncSelected()
                refreshAddChecks()
                updateTitle(removedRow.site)
                updateTexts()
            }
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
        val isSite = data.type == Type.SITE
        customTitle.setTextSize(
            android.util.TypedValue.COMPLEX_UNIT_SP, if (isSite) 12.5f else 11f
        )
        customTitle.minHeight = context.chipDp(if (isSite) 24 else 20)
        when (data.type) {
            Type.ROW -> Unit

            Type.SITE -> {
                customLess.isVisible = false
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
                val expanded = (expandedExtra[data.site] ?: 0) > 0
                val remaining = hiddenInitialCounts[data.site] ?: 0
                val unexpandedOthers = if (!expanded) rows?.let { visible(data.site, it).size } ?: 0 else 0
                val totalRemaining = remaining + unexpandedOthers
                val isLoading = data.site in loadingOthers && rows == null
                customLess.isVisible = expanded && totalRemaining > 0
                customLess.setOnClickListener { collapseOthers(data.site) }
                customTitle.text = when {
                    isLoading && remaining == 0 ->
                        context.getString(R.string.categories_searching)

                    totalRemaining > 0 ->
                        context.getString(R.string.categories_more) + " · " + totalRemaining

                    expanded ->
                        context.getString(R.string.categories_less)

                    else ->
                        context.getString(R.string.categories_more)
                }
                customTitle.setOnClickListener {
                    if (totalRemaining > 0 || !expanded) showMoreOthers(data.site)
                    else collapseOthers(data.site)
                }
            }

            Type.REMOVED -> {
                customLess.isVisible = false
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
                loadingOthers.remove(api.name)
                others[api.name] = rows
                if (rows.isEmpty()) {
                    if ((expandedExtra[api.name] ?: 0) > 0 && (hiddenInitialCounts[api.name] ?: 0) == 0) {
                        showToast(R.string.categories_none)
                        updateItem(api.name, Type.OTHERS)
                    }
                    return@main
                }
                if ((expandedExtra[api.name] ?: 0) > 0 || query.isNotEmpty()) updateList()
                else updateItem(api.name, Type.OTHERS)
            }
        }
    }

    private fun showMoreOthers(site: String) {
        val current = expandedExtra[site] ?: 0
        expandedExtra[site] = current + 50
        if (others[site] == null && loadingOthers.add(site)) {
            sites.firstOrNull { it.name == site }?.let { loadOthers(it) }
        }
        updateList()
    }

    private fun collapseOthers(site: String) {
        expandedExtra.remove(site)
        loadingOthers.remove(site)
        updateList()
    }

    private fun showMenu(row: CustomHomeRow) {
        val options = listOf(context.getString(R.string.categories_remove))
        context.getActivity()?.let { act ->
            com.lagradost.cloudstream3.ui.search.CompactSortDialog.showOptions(act, row.category, options, -1, null) {
                RemovedCategories.add(row.site, row.category)
                removed[row.site] = RemovedCategories.of(row.site).toSet()
                selected.removeAll { it.label == row.label }
                updateList()
            }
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
        binding.customHomeOptions.isVisible = true
        binding.customLength.isVisible = isHome
        binding.customFindHolder.isVisible = true
        selectedHeader?.text = headerText()
        // Everything that is found is open anyway
        binding.customFold.isVisible = query.isEmpty()
        binding.customFold.setText(
            if (opened.isEmpty()) R.string.home_custom_open_all else R.string.home_custom_close_all
        )
        binding.customLength.text =
            context.getString(R.string.search_length) + ": " + lengthName(lengths[CustomHome.ALL_ROWS])
    }


    private var selectedHeader: android.widget.TextView? = null
    private var selectedExpanded = false
    private val hiddenInitialCounts = HashMap<String, Int>()

    private fun headerText(): String {
        val base = context.getString(R.string.home_custom_selected, selected.size)
        return if (selected.isEmpty()) "$base · " + context.getString(R.string.home_custom_empty)
        else "$base " + if (selectedExpanded) "▴" else "▾"
    }

    private val selectedHeaderAdapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = 1
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val view = android.widget.TextView(parent.context).apply {
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = context.chipDp(6)
                    topMargin = context.chipDp(4)
                    bottomMargin = context.chipDp(4)
                }
                setBackgroundResource(R.drawable.source_control_background)
                setPadding(context.chipDp(10), context.chipDp(5), context.chipDp(10), context.chipDp(5))
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(binding.customFold.currentTextColor)
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    if (selected.isEmpty()) return@setOnClickListener
                    selectedExpanded = !selectedExpanded
                    syncSelected()
                    updateTexts()
                }
            }
            return object : RecyclerView.ViewHolder(view) {}
        }
        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            selectedHeader = holder.itemView as android.widget.TextView
            selectedHeader?.text = headerText()
        }
    }

    /** Keeps the category that is on screen where it is when the selection above it changes */
    private fun keepScroll(change: () -> Unit) {
        val manager = binding.customAddList.layoutManager as? androidx.recyclerview.widget.LinearLayoutManager
        var anchor: Item? = null
        var anchorTop = 0
        if (manager != null) {
            val first = manager.findFirstVisibleItemPosition()
            if (first > 0 || binding.customAddList.canScrollVertically(-1)) {
                for (position in first..manager.findLastVisibleItemPosition()) {
                    if (position < 0) continue
                    val holder = binding.customAddList.findViewHolderForAdapterPosition(position) ?: continue
                    if (holder.bindingAdapter !== addAdapter) continue
                    anchor = addItems.getOrNull(holder.bindingAdapterPosition)
                    anchorTop = manager.getDecoratedTop(holder.itemView) - binding.customAddList.paddingTop
                    break
                }
            }
        }
        change()
        val kept = anchor ?: return
        val index = addItems.indexOfFirst {
            it.type == kept.type && it.site == kept.site &&
                (it.row == kept.row || kept.rows.any { row -> row in it.rows })
        }
        if (index >= 0) manager?.scrollToPositionWithOffset(
            index + 1 + selectedItems.size, anchorTop)
    }

    private fun syncSelected() {
        val old = selectedItems.toList()
        selectedItems.clear()
        if (selectedExpanded) {
            selected.mapTo(selectedItems) { Item(Type.SELECTED, it.site, it) }
        }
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

    private fun isServiceCategory(row: CustomHomeRow): Boolean {
        val name = row.category.trim().lowercase().replace('ё', 'е')
        return name.isEmpty() || name in SERVICE_CATEGORIES
    }

    private fun byCount(rows: List<CustomHomeRow>): List<CustomHomeRow> {
        val movable = rows.filterNot(::isServiceCategory)
            .map { it to countValue(it) }
            .sortedByDescending { it.second }
            .iterator()
        return rows.map { if (isServiceCategory(it)) it else movable.next().first }
    }

    private fun sortedRows(rows: List<CustomHomeRow>): List<CustomHomeRow> {
        val base = when (sortMode) {
            1 -> rows.sortedBy { it.category.ifBlank { siteTitle(it.site) }.lowercase() }
            2 -> rows
            else -> byCount(rows)
        }
        val (picked, rest) = base.partition { isSelected(it) }
        return picked + rest
    }

    private fun updateList() {
        syncSelected()
        val oldItems = addItems.toList()
        addItems.clear()
        for (name in names) {
            val known = visible(name, rowsOfSite[name].orEmpty())
            val more = visible(name, others[name].orEmpty())
            val isSite = name.contains(query, ignoreCase = true)
            val rows = if (isSite) known + if ((expandedExtra[name] ?: 0) > 0) more else emptyList()
            else (known + more).filter { it.category.contains(query, ignoreCase = true) }
            if (!isSite && rows.isEmpty()) continue
            val selectedCount = selected.count { it.site == name }
            val isOpen = name in opened || query.isNotEmpty()
            addItems += Item(Type.SITE, name, meta = "$isOpen:$selectedCount")
            if (query.isEmpty() && name !in opened) continue
            sortedRows(rows).mapTo(addItems) { Item(Type.ROW, name, it) }
            if (!isSite) continue
            if (sites.any { it.name == name }) addItems += Item(Type.OTHERS, name)
            val removedCount = removed[name].orEmpty().size
            if (removedCount > 0) addItems += Item(Type.REMOVED, name, meta = removedCount.toString())
        }
        updateTexts()
        flatAddItems = addItems.toList()
        val packed = packCategories(flatAddItems).map { item ->
            if (item.type != Type.OTHERS) item
            else {
                val expanded = (expandedExtra[item.site] ?: 0) > 0
                val remaining = hiddenInitialCounts[item.site] ?: 0
                val unexpandedOthers = if (!expanded) others[item.site]?.let { visible(item.site, it).size } ?: 0 else 0
                val isLoading = item.site in loadingOthers && others[item.site] == null
                item.copy(meta = "${remaining + unexpandedOthers}:$expanded:$isLoading")
            }
        }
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
            override fun areContentsTheSame(a: Int, b: Int) =
                oldItems[a] == addItems[b]
        }, false).dispatchUpdatesTo(addAdapter)
    }

    private fun repackCategories(force: Boolean = false) {
        val list = binding.customAddList
        if (sortMode == 0 && flatAddItems.isNotEmpty() && !list.isComputingLayout) {
            val regrouped = ArrayList<Item>()
            var index = 0
            while (index < flatAddItems.size) {
                val item = flatAddItems[index]
                if (item.type != Type.ROW) {
                    regrouped += item
                    index++
                    continue
                }
                val group = ArrayList<CustomHomeRow>()
                while (index < flatAddItems.size && flatAddItems[index].type == Type.ROW &&
                    flatAddItems[index].site == item.site) {
                    flatAddItems[index].row?.let { group += it }
                    index++
                }
                sortedRows(group).mapTo(regrouped) { Item(Type.ROW, item.site, it) }
            }
            if (regrouped.map { it.row } != flatAddItems.map { it.row }) {
                flatAddItems = regrouped
                keepScroll { repackCategoriesNow(force) }
                return
            }
        }
        repackCategoriesNow(force)
    }

    private fun repackCategoriesNow(force: Boolean = false) {
        val list = binding.customAddList
        if (list.isComputingLayout) {
            list.post { repackCategories(force) }
            return
        }
        val packed = packCategories(flatAddItems).map { item ->
            if (item.type != Type.OTHERS) item
            else {
                val expanded = (expandedExtra[item.site] ?: 0) > 0
                val remaining = hiddenInitialCounts[item.site] ?: 0
                val unexpandedOthers = if (!expanded) others[item.site]?.let { visible(item.site, it).size } ?: 0 else 0
                val isLoading = item.site in loadingOthers && others[item.site] == null
                item.copy(meta = "${remaining + unexpandedOthers}:$expanded:$isLoading")
            }
        }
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

        val grid = androidx.recyclerview.widget.GridLayoutManager(context, 2)
        grid.spanSizeLookup = object : androidx.recyclerview.widget.GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int {
                if (position in 1..selectedItems.size) {
                    // The last chip of an odd number takes the whole row
                    if (selectedItems.size % 2 == 1 && position == selectedItems.size) return 2
                    return 1
                }
                return 2
            }
        }
        binding.customAddList.layoutManager = grid
        // No animation, so ticking a category does not blink
        binding.customAddList.itemAnimator = null
        binding.customAddList.setItemViewCacheSize(16)
        binding.customAddList.adapter = androidx.recyclerview.widget.ConcatAdapter(
            selectedHeaderAdapter, selectedAdapter, addAdapter)
        touchHelper.attachToRecyclerView(binding.customAddList)
        binding.customAddList.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            val newW = right - left
            if (newW > 0 && newW != oldRight - oldLeft &&
                kotlin.math.abs(availableChipWidth() - packedWidth) > 2
            ) {
                binding.customAddList.post { repackCategories() }
            }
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
                    2 -> R.string.home_custom_sort
                    else -> R.string.home_custom_sort_count
                }
            )
            updateList()
        }
        binding.customSort.setText(R.string.home_custom_sort_count)
        // Do not live-resort/repack chips while the user is viewing My homepage; newly discovered
        // totals are saved in CustomHome.totals and applied on next open or manual sort tap.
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
