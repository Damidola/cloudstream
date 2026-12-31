package com.lagradost.cloudstream3.ui.search

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Canvas
import android.graphics.Paint
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.content.Context
import android.view.LayoutInflater
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.PopupMenu
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.content.edit
import androidx.core.widget.doAfterTextChanged
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.lifecycle.LiveData
import androidx.preference.PreferenceManager
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.GridLayoutManager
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
import com.lagradost.cloudstream3.plugins.PluginExtras
import com.lagradost.cloudstream3.utils.PlusSettings
import com.lagradost.cloudstream3.ui.home.HomeFragment.Companion.bindChips
import com.lagradost.cloudstream3.utils.AppContextUtils.filterProviderByPreferredMedia
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.Coroutines.main
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe
import com.lagradost.cloudstream3.utils.UIHelper.toPx
import kotlinx.coroutines.delay

/** Which plugin comes first in the search results */
enum class SourceSort(@StringRes val label: Int) {
    /** In the order set by the user */
    MANUAL(R.string.source_sort_manual),

    /** The one with the most videos first */
    MOST(R.string.source_sort_most),

    /** The one that answered first */
    FASTEST(R.string.source_sort_fastest),
}

/** The numbers of the sites are not changed more often */
private const val REFRESH_MS = 700L

/** The list may only be sorted again if nobody has touched it for this long */
private const val CALM_MS = 3_000L

/** The same format for every count in this dialog. Times and unknown values stay as they are. */
internal fun sourceCountText(note: String?): String? {
    if (note == null) return null
    val value = note.removePrefix("~").removeSuffix("+")
    val isCount = value.isNotEmpty() && value[0] in '0'..'9' &&
            value.all { it in '0'..'9' || it == ' ' || it == ',' || it == '.' || it == '\u00A0' }
    return if (isCount) "~" + value else note
}

private val number = Regex("""^\d+[.·]\s+""")

/** Some plugins have a number in front of their name to sort them */
fun siteTitle(name: String): String = name.replace(number, "").ifBlank { name }

object SourceOrder {
    /** Russian sites first and English ones after them, others are last */
    fun rankOf(name: String): Int = when (
        safe { getApiFromNameNull(name)?.lang } ?: KnownSites.languageOf(name)
    ) {
        "ru", "uk" -> 0
        "en" -> 1
        else -> 2
    }

    private const val SORT_KEY = "plus_source_sort"
    private const val ORDER_KEY = "plus_source_order"
    private const val COLUMNS_KEY = "plus_search_source_columns_v2"

    private val preferences
        get() = context?.let { PreferenceManager.getDefaultSharedPreferences(it) }

    var sort: SourceSort
        get() = preferences?.getString(SORT_KEY, null).let { name ->
            SourceSort.entries.firstOrNull { it.name == name }
        } ?: SourceSort.MANUAL
        set(value) {
            preferences?.edit { putString(SORT_KEY, value.name) }
        }

    /** Columns of the search sources dialog, the feed dialog has its own layout */
    var columns: Int
        get() = (preferences?.getInt(COLUMNS_KEY, 4) ?: 4).takeIf { it in 1..9 } ?: 4
        set(value) {
            preferences?.edit { putInt(COLUMNS_KEY, value) }
        }

    /** Columns of the feed sources dialog */
    var feedColumns: Int
        get() = (preferences?.getInt("plus_feed_source_columns_v2", 4) ?: 4).takeIf { it in 1..9 } ?: 4
        set(value) {
            preferences?.edit { putInt("plus_feed_source_columns_v2", value) }
        }

    /** Separate column counts for the Shorts and Sites tabs. Falls back to the old shared count. */
    fun feedColumnsFor(shorts: Boolean): Int {
        val key = if (shorts) "plus_feed_shorts_source_columns" else "plus_feed_sites_source_columns"
        val saved = preferences?.takeIf { it.contains(key) }?.getInt(key, feedColumns)
        return (saved ?: feedColumns).takeIf { it in 1..9 } ?: 4
    }

    fun setFeedColumnsFor(shorts: Boolean, value: Int) {
        val key = if (shorts) "plus_feed_shorts_source_columns" else "plus_feed_sites_source_columns"
        preferences?.edit { putInt(key, value) }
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

    private val FEW = SearchTotals.Count(2).rank

    /** Nothing more is there, so it does not only have to load
     * @param rank Null or below 0 if it is not known */
    fun isFew(rank: Long?) = rank != null && rank in 0..FEW

    /** @param counts videos of every plugin that can be found there and not only those that are
     * loaded, see [SearchTotals.Count.rank]. In the order they answered. */
    fun sorted(
        counts: Map<String, Long>,
        isLoading: Boolean,
        sort: SourceSort = this.sort,
        order: List<String> = this.order
    ): List<String> {
        val names = counts.keys.toList()
        return when (sort) {
            // Respect explicit manual drag-reorder when customized; otherwise gently rank by engagement + speed
            SourceSort.MANUAL -> if (order.isNotEmpty()) {
                byPriority(names, order)
            } else {
                names.sortedWith(
                    compareBy<String> { isFew(counts[it]) }
                        .thenByDescending { PlusSettings.pluginSmartScore(it) }
                )
            }
            // One or two videos are not worth the first place, however fast they were
            SourceSort.FASTEST -> names.sortedWith(
                compareBy<String> { isFew(counts[it]) }
                    .thenByDescending { PlusSettings.pluginSmartScore(it) }
            )
            // Wait until all have answered, so nothing jumps away below the finger
            SourceSort.MOST -> if (isLoading) names else names.sortedByDescending { counts[it] ?: 0L }
        }
    }

    /** Only plugins with exactly one video move to the end. Empty ones are not moved by this,
     * and both groups keep the order they already had. */
    fun <T> withSinglesLast(items: List<T>, enabled: Boolean, count: (T) -> Int): List<T> =
        if (!enabled || items.size < 2) items else items.sortedBy { count(it) == 1 }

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
    /** Those with the most are at the top, if [isSortable] only while that is selected */
    private val score: ((String) -> Long)? = null,
    /** Pinned to the very top of the list (e.g. source of the currently playing video) */
    private val topSite: String? = null,
    /** When true and some sites are selected, unused (unselected) sites go to the bottom */
    private val selectedFirst: Boolean = false,
    /** Called when the genres of a shorts plugin were changed */
    private val onGenresChanged: () -> Unit = {},
    /** Called when length, quality or vertical only of the feed were changed */
    private val onFeedFiltersChanged: () -> Unit = {},
    /** Called once when it is closed */
    private val onDone: (selected: Set<String>, types: List<TvType>) -> Unit,
) {
    private val apis: List<MainAPI> =
        activity.filterProviderByPreferredMedia(hasHomePageIsRequired = false, includeShorts = !isSortable)
            .distinctBy { it.name }.sortedBy { siteTitle(it.name).lowercase() }
    /** Only the feed dialog has no manual sorting; it shows estimated vertical video counts */
    private val isFeed = !isSortable

    /** The plugins of the shorts group, which have their own tab in the feed dialog */
    private val shortsNames: Set<String> =
        if (isFeed) apis.filter { PluginExtras.isShortsSource(it) }.map { it.name }.toSet() else emptySet()

    private fun dp(value: Float): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, value, activity.resources.displayMetrics
    ).toInt()

    private var feedRowHeight = dp(28f)

    private val initialSelected: Set<String> = initiallySelected
    private val selected: MutableSet<String> = initiallySelected.toMutableSet()
    private val binding = SearchSourcesBinding.inflate(LayoutInflater.from(activity))
    private val names = ArrayList<String>()
    private val visible = ArrayList<String>()
    private var query = ""
    private var onlySelected = false
    private var showingArchive = false
    private var archiveChanged = false
    private val archived = PlusSettings.archivedFeedSites.toMutableSet()
    private var showShortsTab = true
    private var columns = when {
        !isFeed -> SourceOrder.columns
        else -> SourceOrder.feedColumnsFor(shortsNames.isNotEmpty())
    }
    private val isGrid get() = columns > 1
    private val hasFeedTabs get() = isFeed && shortsNames.isNotEmpty()

    private fun inCurrentTab(name: String) =
        !hasFeedTabs || (name in shortsNames) == showShortsTab

    private fun sitesTab() = isFeed && (!hasFeedTabs || !showShortsTab)

    private fun archivedHere(name: String) = sitesTab() && name in archived

    private fun tabNames(): List<String> {
        val base = if (hasFeedTabs) names.filter { inCurrentTab(it) } else names
        if (!isFeed) return base
        return if (showingArchive && sitesTab()) base.filter { it in archived }
        else base.filter { it !in archived || !sitesTab() }
    }
    private var isDraggingGrid = false

    /** The other ways to sort do not leave anything to move */
    private val isMovable get() = isSortable && SourceOrder.sort == SourceSort.MANUAL
    private val isByScore
        get() = score != null && (!isSortable || SourceOrder.sort == SourceSort.MOST)

    private fun byScore(all: List<String>) = all.sortedByDescending { scores[it] ?: -1L }

    /** Applies [topSite] and [selectedFirst] stably on top of the base ordering */
    private fun groupOf(name: String): Int = when {
        name == topSite -> 0
        isFeed && name in shortsNames -> 3
        selectedFirst && initialSelected.isNotEmpty() && name !in initialSelected -> 2
        else -> 1
    }

    private fun prioritize(ordered: List<String>): List<String> {
        if (isFeed) return ordered.sortedBy {
            when (val group = groupOf(it)) {
                0 -> 0
                3 -> 1
                else -> group + 1
            }
        }
        if (topSite == null && (!selectedFirst || initialSelected.isEmpty())) return ordered
        return ordered.sortedBy { groupOf(it) }
    }

    /** How fast a site was is only of interest while they are sorted by it */
    private fun noteOf(name: String): String? =
        if (!isSortable || SourceOrder.sort != SourceSort.FASTEST) note(name)
        else SiteSpeed.textOf(name)

    private fun showSelected() {
        val listed = names.filter { !isFeed || it !in archived }
        val count = listed.count { it in selected }
        binding.sourceTitle.text =
            "${activity.getString(R.string.sources)} · ${count}/${listed.size}"
        val scope = tabNames()
        val allSelected = scope.isNotEmpty() && selected.containsAll(scope)
        if (isFeed) {
            binding.sourceStopWords.contentDescription = activity.getString(
                if (hasFeedTabs && showShortsTab) R.string.stop_words_shorts else R.string.stop_words_regular
            )
            binding.sourceStopWords.setText(R.string.title_settings)
            binding.sourceStopWords.isVisible = hasFeedTabs && showShortsTab
        }
        if (hasFeedTabs) {
            binding.sourceAll.isEnabled = scope.isNotEmpty()
            for ((tab, shorts, label) in listOf(
                Triple(binding.sourceTabShorts, true, R.string.source_tab_shorts),
                Triple(binding.sourceTabSites, false, R.string.source_tab_sites)
            )) {
                val group = names.filter { (it in shortsNames) == shorts }
                val active = shorts == showShortsTab
                tab.text = activity.getString(label) + " · " +
                    group.count { it in selected } + "/" + group.size
                tab.isSelected = active
                tab.setTextColor(themeColor(
                    if (active) R.attr.primaryBlackBackground else R.attr.grayTextColor
                ))
            }
        }
        binding.sourceAll.setText(
            if (allSelected) R.string.source_deselect_all else R.string.source_select_all
        )
        binding.sourceAll.isEnabled = names.isNotEmpty()
        binding.sourceAll.alpha = if (names.isEmpty()) 0.4f else 1f
    }

    private fun displayNote(raw: String?): String? {
        if (raw.isNullOrEmpty()) return raw
        val formatted = sourceCountText(raw) ?: return raw
        if (isFeed) {
            return when {
                raw == "…" -> activity.getString(R.string.source_vertical_counting)
                raw == "?" -> activity.getString(R.string.source_vertical_unknown)
                raw.startsWith("0/") -> activity.getString(
                    R.string.source_vertical_none, raw.substringAfter("/")
                )
                raw.endsWith("+") && formatted.startsWith("~") -> activity.getString(
                    R.string.source_vertical_at_least, raw.removeSuffix("+")
                )
                raw == "0" -> activity.getString(R.string.source_vertical_count, "0")
                formatted.startsWith("~") -> activity.getString(R.string.source_vertical_count, formatted)
                else -> raw
            }
        }
        if (isSortable && SourceOrder.sort == SourceSort.FASTEST) return formatted
        return if (formatted.startsWith("~"))
            activity.getString(R.string.source_search_count, formatted)
        else formatted
    }

    private fun themeColor(attr: Int): Int {
        val value = TypedValue()
        activity.theme.resolveAttribute(attr, value, true)
        return if (value.resourceId != 0) ContextCompat.getColor(activity, value.resourceId)
        else value.data
    }

    private fun hideKeyboard() {
        val keyboard = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        keyboard?.hideSoftInputFromWindow(binding.sourceSearch.windowToken, 0)
        binding.root.requestFocus()
    }

    private fun bindFilterTabs() {
        for ((tab, active) in listOf(
            binding.sourceFilterAll to !onlySelected,
            binding.sourceFilterSelected to onlySelected
        )) {
            tab.isSelected = active
            tab.setTextColor(themeColor(if (active) R.attr.primaryBlackBackground else R.attr.grayTextColor))
        }
        bindArchiveChip()
    }

    private fun bindArchiveChip() {
        val chip = binding.sourceArchive
        chip.isVisible = sitesTab()
        if (!sitesTab()) showingArchive = false
        val count = archived.count { it !in shortsNames }
        chip.text = if (count == 0) activity.getString(R.string.source_archive)
        else activity.getString(R.string.source_archive) + " · " + count
        chip.isSelected = showingArchive
        chip.setTextColor(themeColor(if (showingArchive) R.attr.primaryBlackBackground else R.attr.grayTextColor))
    }

    private fun showRowMenu(anchor: View, name: String): Boolean {
        touched = SystemClock.uptimeMillis()
        val api = if (isFeed) apis.firstOrNull { it.name == name && PluginExtras.isShortsSource(it) } else null
        val genres = api?.let { PluginExtras.shortsGenres(it) }.orEmpty()
        PopupMenu(anchor.context, anchor).apply {
            menu.add(0, 1, 0, R.string.source_only_this)
            if (genres.isNotEmpty()) menu.add(0, 2, 1, R.string.shorts_genres)
            if (columns >= 5) menu.add(0, 3, 2, R.string.plugin_search_settings)
            if (sitesTab() && name !in shortsNames) {
                menu.add(0, 4, 3, if (name in archived) R.string.source_restore else R.string.source_archive)
            }
            setOnMenuItemClickListener {
                if (it.itemId == 4) {
                    if (name in archived) archived -= name else archived += name
                    PlusSettings.archivedFeedSites = archived
                    archiveChanged = true
                    filterList(force = true)
                    return@setOnMenuItemClickListener true
                }
                if (it.itemId == 3) {
                    PluginSearchDialog.open(activity, name, onSettingsChanged, forFeed = isFeed, onGenresChanged = onGenresChanged)
                    return@setOnMenuItemClickListener true
                }
                if (it.itemId == 2 && api != null) {
                    pickGenres(name, api, genres)
                    return@setOnMenuItemClickListener true
                }
                selected.clear()
                selected += name
                filterList(force = true)
                true
            }
        }.show()
        return true
    }

    /** One or more genres of a shorts plugin, the first one if nothing was picked yet */
    private fun pickGenres(name: String, api: MainAPI, genres: List<Pair<String, String>>) =
        PluginSearchDialog.pickGenres(activity, name, api, genres, onGenresChanged)

    private inner class Holder(val item: SearchSourceItemBinding, val grid: Boolean = false) :
        RecyclerView.ViewHolder(item.root) {
        val gridCheck: TextView? = if (grid) item.root.findViewById(R.id.source_grid_check) else null
        var fullNote: String? = null
        var shortNote: String? = null

        fun fitNote() {
            if (!grid) return
            val view = item.sourceNote
            val full = fullNote
            val width = view.width - view.paddingLeft - view.paddingRight
            val text = if (full != null && width > 0 && view.paint.measureText(full) > width)
                shortNote else full
            if (view.text.toString() != text.orEmpty()) view.text = text
        }
    }

    private val touchHelper: ItemTouchHelper = ItemTouchHelper(object :
        ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {
        // Long press opens the actions of the row, the handle on the right still moves it
        override fun isLongPressDragEnabled() = false

        override fun getDragDirs(
            recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder
        ): Int = when {
            !isMovable -> 0
            isGrid -> ItemTouchHelper.UP or ItemTouchHelper.DOWN or
                    ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT
            else -> ItemTouchHelper.UP or ItemTouchHelper.DOWN
        }

        override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
            super.onSelectedChanged(viewHolder, actionState)
            if (isGrid && viewHolder != null && actionState == ItemTouchHelper.ACTION_STATE_DRAG) {
                isDraggingGrid = true
                viewHolder.itemView.alpha = 0.9f
            }
        }

        override fun onMove(
            recyclerView: RecyclerView,
            viewHolder: RecyclerView.ViewHolder,
            target: RecyclerView.ViewHolder
        ): Boolean {
            val from = viewHolder.bindingAdapterPosition
            val to = target.bindingAdapterPosition
            if (!isMovable || from !in visible.indices || to !in visible.indices) return false
            visible.add(to, visible.removeAt(from))
            val merged = SourceOrder.merge(names, visible)
            names.clear()
            names += merged
            adapter.notifyItemMoved(from, to)
            return true
        }

        override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit

        override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
            super.clearView(recyclerView, viewHolder)
            if (!isFeed) {
                isDraggingGrid = false
                viewHolder.itemView.alpha = 1f
            }
            val all = SourceOrder.byPriority(apis.map { it.name })
            val new = SourceOrder.merge(all, names)
            if (!isMovable || new == all) return
            // Keep the place of plugins that are not installed or loaded right now
            SourceOrder.order = new + (SourceOrder.order - new.toSet())
            SourceOrder.sort = SourceSort.MANUAL
            bindSort()
        }
    })

    private val adapter: RecyclerView.Adapter<Holder> = object : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = visible.size

        override fun getItemViewType(position: Int) = when {
            columns >= 5 -> columns - 2
            columns == 4 -> 2
            isGrid -> 1
            else -> 0
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val inflater = LayoutInflater.from(parent.context)
            val scale = activity.resources.configuration.fontScale.coerceAtLeast(1f)
            if (viewType >= 1) {
                val compact = viewType >= 2
                val dense = viewType >= 3
                val item = SearchSourceItemBinding.bind(
                    inflater.inflate(
                        if (dense) R.layout.search_source_dense_item
                        else if (compact) R.layout.search_source_compact_item
                        else R.layout.search_source_grid_item,
                        parent, false
                    )
                )
                if (!isFeed && (dense || compact)) {
                    (item.sourceNote.parent as? View)?.isVisible = false
                }
                val params = RecyclerView.LayoutParams(item.root.layoutParams)
                val tileHeight = if (!isFeed) {
                    if (dense) 46f else if (compact) 52f else 38f
                } else {
                    if (dense) 64f else if (compact) 70f else 46f
                }
                params.height = dp(tileHeight * scale)
                val margin = if (dense) dp(1f) else dp(2f)
                params.setMargins(margin, dp(2f), margin, dp(2f))
                item.root.layoutParams = params
                return Holder(item, grid = true).also { holder ->
                    item.sourceNote.addOnLayoutChangeListener { view, left, _, right, _, oldLeft, _, oldRight, _ ->
                        if (right - left != oldRight - oldLeft) view.post { holder.fitNote() }
                    }
                }
            }
            val item = SearchSourceItemBinding.inflate(inflater, parent, false)
            item.root.layoutParams.height = if (isFeed) feedRowHeight else dp(34f * scale)
            return Holder(item)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onBindViewHolder(holder: Holder, position: Int) {
            val name = visible[position]
            holder.item.apply {
                sourceCheck.setOnCheckedChangeListener(null)
                shownNotes[name] = notes[name]
                sourceName.text = siteTitle(name)
                sourceCheck.contentDescription = siteTitle(name)
                val isCurrent = name == topSite
                sourceCurrent.isVisible = isCurrent
                root.foreground = if (isCurrent) GradientDrawable().apply {
                    setColor(ColorUtils.setAlphaComponent(themeColor(R.attr.textColor), 20))
                    cornerRadius = dp(5f).toFloat()
                } else null
                if (isFeed && !holder.grid && root.layoutParams.height != feedRowHeight) {
                    root.layoutParams = root.layoutParams.apply { height = feedRowHeight }
                }

                fun showName() {
                    sourceName.alpha =
                        if (isFeed && initialSelected.isNotEmpty() &&
                            name !in selected && !isCurrent) 0.65f else 1f
                }
                showName()
                sourceNote.text = displayNote(notes[name])
                sourceNote.contentDescription = if (isFeed && !notes[name].isNullOrEmpty())
                    activity.getString(R.string.source_vertical_description, displayNote(notes[name]))
                else null
                val hasNote = !notes[name].isNullOrEmpty()
                sourceNote.visibility = if (hasNote) View.VISIBLE else View.GONE
                if (holder.grid) {
                    (sourceNote.parent as? View)?.isVisible = isCurrent || hasNote
                }
                val icon = SiteIcons.of(name)
                // The names stay below each other
                sourceIcon.isInvisible = icon == null
                if (icon != null) SiteIcons.show(sourceIcon, icon)
                fun showTile() {
                    if (!holder.grid) return
                    val checked = name in selected
                    val accent = themeColor(R.attr.colorPrimary)
                    val base = themeColor(R.attr.primaryGrayBackground)
                    val shape = GradientDrawable().apply {
                        cornerRadius = dp(7f).toFloat()
                        setColor(if (checked) ColorUtils.blendARGB(base, accent, 0.25f)
                                 else ColorUtils.setAlphaComponent(base, 150))
                        setStroke(
                            dp(1f).coerceAtLeast(1),
                            if (checked) accent else ColorUtils.setAlphaComponent(
                                themeColor(R.attr.grayTextColor), 60
                            )
                        )
                    }
                    root.background = RippleDrawable(
                        ColorStateList.valueOf(
                            ColorUtils.setAlphaComponent(themeColor(R.attr.textColor), 35)
                        ),
                        shape, null
                    )
                    root.isSelected = checked
                    holder.gridCheck?.apply {
                        isVisible = isFeed
                        if (isFeed) {
                            text = if (checked) "✓" else "○"
                            setTextColor(themeColor(if (checked) R.attr.textColor else R.attr.grayTextColor))
                        }
                    }
                    sourceName.alpha = if (checked) 1f else 0.7f
                    sourceIcon.alpha = if (checked) 1f else 0.7f
                    ViewCompat.setStateDescription(
                        root, activity.getString(
                            if (checked) R.string.source_grid_selected else R.string.source_grid_not_selected
                        )
                    )
                }

                if (holder.grid) {
                    sourceName.setTextSize(
                        TypedValue.COMPLEX_UNIT_SP,
                        when {
                            columns >= 9 -> 7.5f
                            columns == 8 -> 8f
                            columns == 7 -> 8.5f
                            columns == 6 -> 9f
                            columns == 5 -> 10f
                            columns == 4 -> 11f
                            columns == 3 -> 12f
                            else -> 13f
                        }
                    )
                    sourceNote.setTextSize(
                        TypedValue.COMPLEX_UNIT_SP, if (columns >= 5) 9f else if (columns >= 3) 10f else 11f
                    )
                    holder.fullNote = displayNote(notes[name])
                    val raw = notes[name]
                    holder.shortNote = when {
                        isFeed && raw != null && raw.endsWith("+") &&
                            sourceCountText(raw)?.startsWith("~") == true ->
                            "≥" + raw.removePrefix("~").removeSuffix("+")
                        isFeed && (raw == "…" || raw == "?") -> displayNote(raw)
                        else -> sourceCountText(raw)
                    }
                    if (columns >= 5) {
                        holder.fullNote = if (isFeed && (raw == "…" || raw == "?")) raw
                        else holder.shortNote
                    }
                    if (columns == 4 && isFeed && (raw == "…" || raw == "?")) {
                        holder.fullNote = raw
                        holder.shortNote = raw
                    }
                    sourceNote.contentDescription =
                        if (isFeed && !raw.isNullOrEmpty())
                            activity.getString(R.string.source_vertical_description, holder.fullNote)
                        else holder.fullNote
                    holder.fitNote()
                }
                showTile()

                sourceCheck.isChecked = name in selected
                sourceCheck.setOnCheckedChangeListener { _, isChecked ->
                    if (isChecked) selected += name else selected -= name
                    showName()
                    showTile()
                    showSelected()
                    if (onlySelected) binding.sourceList.post { filterList() }
                }
                root.setOnClickListener { sourceCheck.toggle() }
                root.setOnLongClickListener {
                    if (holder.grid && isMovable) {
                        touchHelper.startDrag(holder)
                        true
                    } else showRowMenu(it, name)
                }
                sourceCheck.setOnLongClickListener { showRowMenu(root, name) }
                sourceSettings.setOnClickListener {
                    PluginSearchDialog.open(activity, name, onSettingsChanged, forFeed = isFeed, onGenresChanged = onGenresChanged)
                }
                if (holder.grid) {
                    // Tiles use a long press to move, holding the gear keeps the previous menu
                    sourceSettings.setOnLongClickListener { showRowMenu(it, name) }
                    gridAccessibilityAction(holder, name)
                }
                sourceDrag.isVisible = !holder.grid && isMovable
                sourceDrag.setOnTouchListener { _, event ->
                    if (event.actionMasked == MotionEvent.ACTION_DOWN) touchHelper.startDrag(holder)
                    false
                }
            }
        }
    }

    private val gridActions = mutableMapOf<Holder, List<Int>>()

    private fun gridAccessibilityAction(holder: Holder, name: String) {
        val root = holder.item.root
        gridActions.remove(holder)?.forEach { ViewCompat.removeAccessibilityAction(root, it) }
        val actions = mutableListOf<Int>()
        actions += ViewCompat.addAccessibilityAction(
            root, activity.getString(R.string.source_only_this)
        ) { _, _ -> showRowMenu(root, name) }
        if (isMovable) {
            for ((label, delta) in listOf(
                R.string.source_grid_move_before to -1,
                R.string.source_grid_move_after to 1
            )) {
                actions += ViewCompat.addAccessibilityAction(root, activity.getString(label)) { _, _ ->
                    val from = holder.bindingAdapterPosition
                    val to = from + delta
                    if (!isMovable || from !in visible.indices || to !in visible.indices) false
                    else {
                        visible.add(to, visible.removeAt(from))
                        val merged = SourceOrder.merge(names, visible)
                        names.clear()
                        names += merged
                        val all = SourceOrder.byPriority(apis.map { it.name })
                        val new = SourceOrder.merge(all, names)
                        SourceOrder.order = new + (SourceOrder.order - new.toSet())
                        adapter.notifyItemMoved(from, to)
                        true
                    }
                }
            }
        }
        gridActions[holder] = actions
    }

    @SuppressLint("NotifyDataSetChanged")
    private fun applyColumns(change: Boolean = false) {
        val list = binding.sourceList
        val previous = list.layoutManager as? LinearLayoutManager
        val first = (previous?.findFirstVisibleItemPosition() ?: 0).coerceAtLeast(0)
        binding.sourceColumns.isVisible = true
        binding.sourceColumns.text = columns.toString()
        binding.sourceColumns.contentDescription =
            activity.getString(R.string.source_columns_description, columns)
        binding.sourceHint.setText(R.string.source_hint)
        binding.sourceHint.isVisible = isMovable && !isGrid

        fun gridManager() = GridLayoutManager(activity, columns).apply {
            if (isFeed) spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                // The current video's source gets a wider tile, so its marker and count both fit
                override fun getSpanSize(position: Int): Int =
                    if (topSite != null && visible.getOrNull(position) == topSite) {
                        if (columns == 4) 2 else if (columns >= 5) 3 else columns
                    } else 1
            }
        }
        val current = list.layoutManager
        if (change && isGrid && current is GridLayoutManager) {
            current.spanCount = columns
            current.spanSizeLookup.invalidateSpanIndexCache()
        } else {
            list.layoutManager = if (isGrid) gridManager() else LinearLayoutManager(activity)
        }
        val side = if (columns >= 5) dp(3f) else if (isGrid) dp(6f) else 0
        list.setPaddingRelative(side, list.paddingTop, side, list.paddingBottom)
        if (change) {
            adapter.notifyDataSetChanged()
            if (visible.isNotEmpty())
                (list.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(
                    first.coerceAtMost(visible.lastIndex), 0
                )
        }
    }

    private fun bindSort() {
        binding.sourceSortChips.removeAllViews()
        for (sort in SourceSort.entries) {
            val chip = SearchFilterChipBinding.inflate(
                LayoutInflater.from(activity), binding.sourceSortChips, false
            ).root
            // All of them fit next to each other
            chip.layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            ).apply { marginStart = 3.toPx; marginEnd = 3.toPx }
            chip.textAlignment = View.TEXT_ALIGNMENT_CENTER
            chip.chipStartPadding = 0f
            chip.chipEndPadding = 0f
            chip.ellipsize = TextUtils.TruncateAt.END
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            chip.setText(sort.label)
            chip.isChecked = sort == SourceOrder.sort
            chip.setOnClickListener {
                if (sort == SourceOrder.sort) return@setOnClickListener bindSort()
                SourceOrder.sort = sort
                bindSort()
                notes = apis.associate { it.name to noteOf(it.name) }
                updateList()
                binding.sourceList.scrollToPosition(0)
            }
            binding.sourceSortChips.addView(chip)
        }
        binding.sourceHint.isVisible = isMovable && !isGrid
    }

    /** Finding out about all sites takes too long for the main thread while many are asked */
    private var notes: Map<String, String?> = emptyMap()
    private var scores: Map<String, Long> = emptyMap()

    /** What the rows show right now */
    private val shownNotes = HashMap<String, String?>()
    private var isRefreshing = false
    private var isStale = false
    private var touched = 0L

    private fun refresh() {
        if (isRefreshing) {
            isStale = true
            return
        }
        isRefreshing = true
        isStale = false
        val all = apis.map { it.name }
        ioSafe {
            val newNotes = all.associateWith { noteOf(it) }
            val newScores = score?.let { score -> all.associateWith { score(it) } }.orEmpty()
            main {
                notes = newNotes
                scores = newScores
                showNotes()
            }
            delay(REFRESH_MS)
            main {
                isRefreshing = false
                if (isStale) refresh()
            }
        }
    }

    /** Nothing changes while the list moves, and no row moves away below the finger */
    private fun showNotes() {
        val list = binding.sourceList
        if (isDraggingGrid) return
        if (list.scrollState != RecyclerView.SCROLL_STATE_IDLE || list.isComputingLayout) return
        val isCalm = SystemClock.uptimeMillis() - touched > CALM_MS && !list.canScrollVertically(-1)
        if (isByScore && isCalm && names != prioritize(byScore(names)))
            return updateList()
        visible.forEachIndexed { index, name ->
            if (name in shownNotes && shownNotes[name] != notes[name])
                adapter.notifyItemChanged(index, name)
        }
    }

    @SuppressLint("NotifyDataSetChanged")
    private fun updateList() {
        names.clear()
        val all = apis.filter { api -> api.supportedTypes.any { it in types } }.map { it.name }
        val ordered = when {
            isByScore -> byScore(SourceOrder.byPriority(all))
            isSortable && SourceOrder.sort == SourceSort.FASTEST ->
                SourceOrder.byPriority(all).sortedWith(
                    compareBy(
                        { SourceOrder.isFew(scores[it]) }, { SiteSpeed.of(it) ?: Int.MAX_VALUE }
                    )
                )

            isSortable -> SourceOrder.byPriority(all)
            else -> all
        }
        names += prioritize(ordered)
        filterList(force = true)
        if (isFeed) binding.sourceList.post { adaptFeedRows() }
    }

    /** Use the available height to show as many feed sources as possible */
    @SuppressLint("NotifyDataSetChanged")
    private fun adaptFeedRows() {
        if (!isFeed) return
        val list = binding.sourceList
        if (list.isComputingLayout) {
            list.post { adaptFeedRows() }
            return
        }
        val available = list.height - list.paddingTop - list.paddingBottom
        if (available <= 0 || names.isEmpty()) return
        val scale = activity.resources.configuration.fontScale.coerceAtLeast(1f)
        val minimum = dp(26f * scale)
        val maximum = dp(30f * scale)
        val next = (available / names.size).coerceIn(minimum, maximum.coerceAtLeast(minimum))
        if (next == feedRowHeight) return
        feedRowHeight = next
        adapter.notifyDataSetChanged()
    }

    /** Only changes what is listed, the order and the selection stay as they are */
    @SuppressLint("NotifyDataSetChanged")
    private fun filterList(force: Boolean = false) {
        if (binding.sourceList.isComputingLayout) {
            binding.sourceList.post { filterList(force) }
            return
        }
        val words = query.trim().split(' ').filter { it.isNotBlank() }
        val next = names.filter { name ->
            inCurrentTab(name) &&
            (!isFeed || if (showingArchive && sitesTab()) name in archived else name !in archived || !sitesTab()) &&
            (!onlySelected || name in selected) && words.all { word ->
                name.contains(word, ignoreCase = true)
            }
        }
        val changed = next != visible
        val oldVisible = if (changed) visible.toList() else emptyList()
        if (changed) {
            visible.clear()
            visible += next
        }
        binding.sourceEmpty.isVisible = visible.isEmpty() && names.isNotEmpty()
        showSelected()
        if (isFeed) bindArchiveChip()
        if (changed) {
            val diff = androidx.recyclerview.widget.DiffUtil.calculateDiff(
                object : androidx.recyclerview.widget.DiffUtil.Callback() {
                    override fun getOldListSize() = oldVisible.size
                    override fun getNewListSize() = visible.size
                    override fun areItemsTheSame(o: Int, n: Int) = oldVisible[o] == visible[n]
                    override fun areContentsTheSame(o: Int, n: Int) = !force && oldVisible[o] == visible[n]
                }
            )
            diff.dispatchUpdatesTo(adapter)
        } else if (force && visible.isNotEmpty()) {
            adapter.notifyItemRangeChanged(0, visible.size, Unit)
        }
    }

    @SuppressLint("NotifyDataSetChanged")

    /** Length, quality and vertical only of the feed, folded under one compact row */
    private fun bindFeedFilters() {
        val filters = binding.sourceFeedFilters
        filters.isVisible = true
        val panel = binding.sourceFiltersPanel
        fun showToggle() {
            val length = PlusSettings.shortsSeconds
            val lengthText = if (length == 0) activity.getString(R.string.search_any)
            else activity.getString(
                R.string.search_length_up_to, SearchFilterSheets.timeName(activity, length)
            )
            val min = PlusSettings.shortsMinQuality
            val max = PlusSettings.shortsMaxQuality
            val qualityText = if (min == 0) "≤ ${max}p" else "${min}p – ${max}p"
            val vertical = if (PlusSettings.shortsVertical)
                " · " + activity.getString(R.string.shorts_vertical) else ""
            binding.sourceFiltersToggle.text =
                activity.getString(R.string.shorts_length) + ": " + lengthText + " · " +
                    activity.getString(R.string.shorts_quality) + ": " + qualityText + vertical
        }
        binding.sourceFiltersToggle.setOnClickListener {
            panel.isVisible = !panel.isVisible
        }

        binding.sourceLength.apply {
            val steps = com.lagradost.cloudstream3.ui.shorts.ShortsFilter.RANGE_LENGTHS
            valueFrom = 0f
            valueTo = steps.lastIndex.toFloat()
            stepSize = 1f
            fun minAt(idx: Int): Int? = steps[idx].takeIf { idx > 0 && idx < steps.lastIndex }
            fun maxAt(idx: Int): Int? = steps[idx].takeIf { idx > 0 && idx < steps.lastIndex }
            fun bindTitle() {
                val lo = values.first().toInt().coerceIn(steps.indices)
                val hi = values.last().toInt().coerceIn(lo, steps.lastIndex)
                binding.sourceLengthTitle.text = activity.getString(R.string.shorts_length) + ": " +
                    SearchFilterSheets.lengthName(activity, minAt(lo), maxAt(hi))
            }
            val curMin = PlusSettings.shortsMinSeconds
            val curMax = PlusSettings.shortsSeconds
            val loIdx = if (curMin <= 0) 0 else steps.dropLast(1).indexOfLast { it <= curMin }.coerceIn(0, steps.lastIndex - 1)
            val hiIdx = if (curMax <= 0) steps.lastIndex else steps.dropLast(1).indexOfLast { it in 1..curMax }.coerceIn(loIdx.coerceAtLeast(1), steps.lastIndex)
            setValues(loIdx.toFloat(), hiIdx.toFloat())
            setMinSeparationValue(1f)
            bindTitle()
            addOnChangeListener { _, _, isTouched ->
                bindTitle()
                if (!isTouched) return@addOnChangeListener
                val lo = values.first().toInt().coerceIn(steps.indices)
                val hi = values.last().toInt().coerceIn(lo, steps.lastIndex)
                PlusSettings.shortsMinSeconds = minAt(lo) ?: 0
                PlusSettings.shortsSeconds = maxAt(hi) ?: 0
                onFeedFiltersChanged()
                showToggle()
            }
        }

        val qualities = com.lagradost.cloudstream3.ui.shorts.ShortsFilter.QUALITIES
            .filter { PlusSettings.above1080 || it <= com.lagradost.cloudstream3.utils.QualityLimit.LIMIT }
        binding.sourceQuality.apply {
            valueFrom = 0f
            valueTo = qualities.lastIndex.toFloat()
            stepSize = 1f
            fun indexOf(quality: Int) =
                qualities.indexOfLast { it <= quality }.coerceAtLeast(0).toFloat()
            setValues(
                minOf(indexOf(PlusSettings.shortsMinQuality), indexOf(PlusSettings.shortsMaxQuality)),
                indexOf(PlusSettings.shortsMaxQuality)
            )
            fun min() = values.first().toInt()
            fun max() = qualities[values.last().toInt()]
            fun bindTitle() {
                binding.sourceQualityTitle.text = activity.getString(R.string.shorts_quality) + ": " +
                    if (min() == 0) "≤ ${max()}p" else "${qualities[min()]}p – ${max()}p"
            }
            bindTitle()
            addOnChangeListener { _, _, isTouched ->
                bindTitle()
                if (!isTouched) return@addOnChangeListener
                PlusSettings.shortsMinQuality = if (min() == 0) 0 else qualities[min()]
                PlusSettings.shortsMaxQuality = max()
                onFeedFiltersChanged()
                showToggle()
            }
        }

        binding.sourceVertical.isChecked = PlusSettings.shortsVertical
        binding.sourceMixed.isVisible = PlusSettings.shortsVertical
        binding.sourceVertical.setOnCheckedChangeListener { _, isChecked ->
            PlusSettings.shortsVertical = isChecked
            binding.sourceMixed.isVisible = isChecked
            onFeedFiltersChanged()
            showToggle()
        }
        binding.sourceMixed.isChecked = PlusSettings.shortsMixed
        binding.sourceMixed.setOnCheckedChangeListener { _, isChecked ->
            PlusSettings.shortsMixed = isChecked
        }
        showToggle()
    }

    fun show() {
        val dialog = BottomSheetDialog(activity)
        dialog.setContentView(binding.root)
        dialog.window?.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                    WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
        )
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true
        // Otherwise it moves together with the plugin that is dragged
        dialog.behavior.isDraggable = false

        applyColumns()
        binding.sourceNoFilters.apply {
            isVisible = !isFeed
            fun syncNoFilters() {
                val active = SearchFilters.isUnfiltered
                setTextColor(com.lagradost.cloudstream3.utils.UIHelper.run { activity.colorFromAttribute(if (active) R.attr.colorPrimary else R.attr.grayTextColor) })
                alpha = if (active) 1f else 0.85f
            }
            syncNoFilters()
            setOnClickListener {
                SearchFilters.isUnfiltered = !SearchFilters.isUnfiltered
                syncNoFilters()
            }
        }
        binding.sourceColumns.setOnClickListener {
            if (isDraggingGrid) return@setOnClickListener
            val labels = (1..9).map { n ->
                activity.resources.getQuantityString(R.plurals.source_columns, n, n)
            }
            CompactSortDialog.showOptions(
                activity,
                activity.getString(R.string.source_columns_description, columns),
                labels,
                (columns - 1).coerceIn(0, 8),
                binding.sourceColumns
            ) { idx ->
                touched = SystemClock.uptimeMillis()
                val picked = idx + 1
                if (!isDraggingGrid && picked != columns) {
                    columns = picked
                    if (isFeed) SourceOrder.setFeedColumnsFor(!sitesTab(), columns)
                    else SourceOrder.columns = columns
                    applyColumns(change = true)
                }
            }
        }
        binding.sourceFeedTabs.isVisible = hasFeedTabs
        fun setFeedTab(shorts: Boolean) {
            touched = SystemClock.uptimeMillis()
            if (showShortsTab == shorts) return
            showShortsTab = shorts
            if (shorts) showingArchive = false
            columns = SourceOrder.feedColumnsFor(shorts)
            applyColumns(change = true)
            filterList(force = true)
            binding.sourceList.scrollToPosition(0)
        }
        binding.sourceTabShorts.setOnClickListener { setFeedTab(true) }
        binding.sourceTabSites.setOnClickListener { setFeedTab(false) }
        binding.sourceList.adapter = adapter
        if (isFeed) {
            binding.sourceList.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
                if (bottom - top != oldBottom - oldTop)
                    binding.sourceList.post { adaptFeedRows() }
            }
            val divider = Paint().apply {
                color = ColorUtils.setAlphaComponent(themeColor(R.attr.grayTextColor), 70)
                strokeWidth = dp(1f).coerceAtLeast(1).toFloat()
            }
            binding.sourceList.addItemDecoration(object : RecyclerView.ItemDecoration() {
                override fun onDrawOver(c: Canvas, parent: RecyclerView, state: RecyclerView.State) {
                    for (i in 0 until parent.childCount) {
                        val child = parent.getChildAt(i)
                        val pos = parent.getChildAdapterPosition(child)
                        if (!isGrid && pos > 0 && pos < visible.size &&
                            groupOf(visible[pos - 1]) == 1 && groupOf(visible[pos]) == 2) {
                            val y = child.top + child.translationY
                            c.drawLine(
                                dp(6f).toFloat(), y,
                                (parent.width - dp(6f)).toFloat(), y, divider
                            )
                        }
                    }
                }
            })
        }
        binding.sourceSort.isVisible = isSortable
        if (isSortable) {
            touchHelper.attachToRecyclerView(binding.sourceList)
            bindSort()
        }
        // Nothing is counted yet, so this does not wait. Later it is done in the background.
        notes = apis.associate { it.name to noteOf(it.name) }
        scores = score?.let { score -> apis.associate { it.name to score(it.name) } }.orEmpty()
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

        binding.sourceStopWords.isVisible = isFeed && hasFeedTabs && showShortsTab
        if (isFeed) {
            fun shortsList() = hasFeedTabs && showShortsTab
            binding.sourceStopWords.setOnClickListener {
                hideKeyboard()
                if (shortsList()) com.lagradost.cloudstream3.ui.shorts.ShortsSharedDialog.show(activity) {
                    onFeedFiltersChanged()
                    onGenresChanged()
                } else CommonStopWordsDialog.show(activity, shorts = false)
            }
        }

        binding.sourceAll.setOnClickListener {
            val scope = tabNames()
            if (selected.containsAll(scope)) selected -= scope.toSet() else selected += scope
            filterList(force = true)
        }

        fun setFilter(selectedOnly: Boolean) {
            if (onlySelected == selectedOnly) return
            onlySelected = selectedOnly
            bindFilterTabs()
            filterList(force = true)
            binding.sourceList.scrollToPosition(0)
        }
        binding.sourceFilterAll.setOnClickListener { setFilter(false) }
        binding.sourceFilterSelected.setOnClickListener { setFilter(true) }
        binding.sourceArchive.setOnClickListener {
            showingArchive = !showingArchive
            bindFilterTabs()
            filterList(force = true)
            binding.sourceList.scrollToPosition(0)
        }
        bindFilterTabs()
        bindArchiveChip()

        binding.sourceSearch.doAfterTextChanged { text ->
            val new = text?.toString().orEmpty()
            binding.sourceSearchClear.isVisible = new.isNotEmpty()
            if (new == query) return@doAfterTextChanged
            query = new
            filterList()
            binding.sourceList.scrollToPosition(0)
        }
        binding.sourceSearch.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEARCH || action == EditorInfo.IME_ACTION_DONE) {
                hideKeyboard()
                true
            } else false
        }
        binding.sourceSearchClear.setOnClickListener { binding.sourceSearch.setText("") }

        // Every change is applied when the dialog is closed, however it is closed
        binding.sourceDone.setOnClickListener { dialog.dismissSafe(activity) }
        dialog.setOnDismissListener { onDone(selected, types) }
        binding.sourceList.addOnItemTouchListener(object : RecyclerView.SimpleOnItemTouchListener() {
            override fun onInterceptTouchEvent(list: RecyclerView, event: MotionEvent): Boolean {
                touched = SystemClock.uptimeMillis()
                return false
            }
        })
        binding.sourceList.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(list: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING && binding.sourceSearch.hasFocus())
                    hideKeyboard()
                showNotes()
            }
        })
        noteChanges?.observe(dialog) { refresh() }
        dialog.show()
    }
}
