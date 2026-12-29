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
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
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
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.PlusSettings
import com.lagradost.cloudstream3.utils.SingleSelectionHelper.showBottomDialog
import com.lagradost.cloudstream3.utils.SubtitleHelper.getFlagFromIso
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe
import com.lagradost.cloudstream3.utils.UIHelper.hideKeyboard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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

        entries.clear()
        entries += special(CustomHome.NAME)
        sorted.mapTo(entries) { api ->
            val flag = if (isMultiLang) getFlagFromIso(api.lang)?.plus(" ").orEmpty() else ""
            Entry(api.name, flag + siteTitle(api.name), api)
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
    private enum class Type { SITE, ROW, ALL_CATEGORIES, SELECTED }

    private class Item(val type: Type, val site: String, val row: CustomHomeRow? = null)

    private val binding = HomeCustomBinding.inflate(LayoutInflater.from(context))

    /** In the order they are shown */
    private val selected = ArrayList(initial)
    private val opened = HashSet<String>()
    private val items = ArrayList<Item>()

    /** Sites whose categories are being loaded */
    private val loading = HashSet<String>()
    private val withAllCategories = HashSet<String>()
    private val counts = HashMap<CustomHomeRow, Int>()

    private val lengths = HashMap(CustomHome.lengths)
    private val countScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val countLimit = Semaphore(3)
    private val counting = HashSet<String>()

    /** The number of videos, looks for it if it is not known */
    private fun countOf(row: CustomHomeRow): String {
        val known = counts[row]?.let { SiteCategories.format(it) } ?: CustomHome.totalOf(row.label)
        if (known != null) return " · $known"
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
    }

    private fun isSelected(row: CustomHomeRow) = selected.any { it.label == row.label }

    private class ItemHolder(val item: HomeCustomItemBinding) : RecyclerView.ViewHolder(item.root)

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
            items.add(to, items.removeAt(from))
            adapter.notifyItemMoved(from, to)
            return true
        }

        override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit

        override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
            super.onSelectedChanged(viewHolder, actionState)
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

    private val adapter: RecyclerView.Adapter<RecyclerView.ViewHolder> =
        object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = items.size

            override fun getItemViewType(position: Int) =
                if (items[position].type == Type.SELECTED) 1 else 0

            override fun onCreateViewHolder(
                parent: ViewGroup, viewType: Int
            ): RecyclerView.ViewHolder {
                val inflater = LayoutInflater.from(parent.context)
                return if (viewType == 1)
                    SelectedHolder(HomeCustomSelectedBinding.inflate(inflater, parent, false))
                else ItemHolder(HomeCustomItemBinding.inflate(inflater, parent, false))
            }

            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                when (holder) {
                    is SelectedHolder -> bindSelected(holder)
                    is ItemHolder -> bindItem(holder.item, items[position])
                }
            }
        }

    @SuppressLint("ClickableViewAccessibility")
    private fun bindSelected(holder: SelectedHolder) = holder.item.apply {
        val row = items.getOrNull(holder.bindingAdapterPosition)?.row ?: return@apply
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
            items.removeAt(index)
            adapter.notifyItemRemoved(index)
            updateTexts()
        }
    }

    private fun bindItem(item: HomeCustomItemBinding, data: Item) = item.apply {
        val row = data.row
        customCheck.isVisible = data.type == Type.ROW
        customTitle.isVisible = data.type != Type.ROW
        val activity = context.getActivity()
        customSettings.isVisible = data.type == Type.SITE && activity != null &&
                sites.any { it.name == data.site }
        customSettings.setOnClickListener {
            activity?.let { PluginSearchDialog.open(it, data.site) }
        }
        customCheck.setOnCheckedChangeListener(null)
        customTitle.setOnClickListener(null)
        customTitle.isClickable = false
        when (data.type) {
            Type.ROW -> if (row != null) {
                customCheck.text = row.category.ifBlank { siteTitle(row.site) } + countOf(row)
                customCheck.isChecked = isSelected(row)
                customCheck.setOnCheckedChangeListener { _, isChecked ->
                    if (!isChecked) selected.removeAll { it.label == row.label }
                    else if (!isSelected(row)) {
                        selected += row
                        val api = sites.firstOrNull { it.name == row.site }
                        if (isHome && api != null) CustomHome.preload(api, row)
                    }
                    updateTitle(data.site)
                    updateTexts()
                }
            }

            Type.SITE -> {
                val count = selected.count { it.site == data.site }
                val arrow = if (data.site in opened || query.isNotEmpty()) "▾" else "▸"
                customTitle.text = "$arrow ${siteTitle(data.site)}" + if (count > 0) "  ✓ $count" else ""
                customTitle.setOnClickListener {
                    if (!opened.add(data.site)) opened.remove(data.site)
                    updateList()
                }
            }

            Type.ALL_CATEGORIES -> {
                customTitle.setText(
                    if (data.site in loading) R.string.categories_searching
                    else R.string.categories_all
                )
                customTitle.setOnClickListener { loadCategories(data.site) }
            }

            Type.SELECTED -> Unit
        }
    }

    private fun loadCategories(site: String) {
        val api = sites.firstOrNull { it.name == site } ?: return
        if (!loading.add(site)) return
        updateList()
        ioSafe {
            val categories = SiteCategories.of(api)
            main {
                loading.remove(site)
                if (categories.isEmpty()) {
                    showToast(R.string.categories_none)
                } else {
                    withAllCategories += site
                    val old = rowsOfSite[site].orEmpty()
                    val known = old.map { it.category.lowercase() }.toSet()
                    val new = categories.filter { it.name.lowercase() !in known }.map { category ->
                        CustomHomeRow(site, category.name, category.url).also { row ->
                            category.count?.let { counts[row] = it }
                        }
                    }
                    rowsOfSite[site] = old + new
                }
                updateList()
            }
        }
    }

    private fun updateTitle(site: String) {
        val index = items.indexOfFirst { it.site == site && it.type == Type.SITE }
        if (index >= 0) binding.customList.post { adapter.notifyItemChanged(index) }
    }

    private fun updateTexts() {
        binding.customTabs.getTabAt(0)?.text =
            context.getString(R.string.home_custom_selected, selected.size)
        binding.customHint.setText(
            when {
                isOrdering && selected.isEmpty() -> R.string.home_custom_empty
                isOrdering -> R.string.home_custom_order_hint
                !isHome -> R.string.shorts_categories_hint
                else -> R.string.home_custom_hint
            }
        )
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

    @SuppressLint("NotifyDataSetChanged")
    private fun updateList() {
        items.clear()
        if (isOrdering) {
            selected.mapTo(items) { Item(Type.SELECTED, it.site, it) }
        } else for (name in names) {
            val all = rowsOfSite[name].orEmpty()
            val isSite = name.contains(query, ignoreCase = true)
            val rows = if (isSite) all
            else all.filter { it.category.contains(query, ignoreCase = true) }
            if (!isSite && rows.isEmpty()) continue
            items += Item(Type.SITE, name)
            if (query.isEmpty() && name !in opened) continue
            rows.mapTo(items) { Item(Type.ROW, name, it) }
            if (name !in withAllCategories && sites.any { it.name == name })
                items += Item(Type.ALL_CATEGORIES, name)
        }
        updateTexts()
        adapter.notifyDataSetChanged()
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

        binding.customList.layoutManager = GridLayoutManager(context, 2).apply {
            spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                // Only the rows are next to each other
                override fun getSpanSize(position: Int): Int =
                    if (items.getOrNull(position)?.type == Type.ROW) 1 else 2
            }
        }
        binding.customList.adapter = adapter
        touchHelper.attachToRecyclerView(binding.customList)

        binding.customTabs.apply {
            addTab(newTab(), isOrdering)
            addTab(newTab().setText(R.string.home_custom_add), !isOrdering)
            addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
                override fun onTabSelected(tab: TabLayout.Tab) {
                    isOrdering = tab.position == 0
                    binding.customFind.clearFocus()
                    hideKeyboard(binding.customFind)
                    updateList()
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
            binding.customList.scrollToPosition(0)
        }
        updateList()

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
        CustomHome.totalsVersion.observe(dialog) {
            adapter.notifyItemRangeChanged(0, items.size, Any())
        }
        dialog.setOnDismissListener {
            countScope.cancel()
            save()
        }
        dialog.show()
        binding.root.fillSheet()
    }
}
