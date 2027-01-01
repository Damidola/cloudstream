package com.lagradost.cloudstream3.ui.history

import android.os.Bundle
import android.text.format.DateFormat
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.ImageView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.getSystemService
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.navigation.fragment.findNavController
import android.os.Handler
import android.os.Looper
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.tabs.TabLayoutMediator
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.databinding.FragmentHistoryBinding
import com.lagradost.cloudstream3.databinding.HistoryHeaderBinding
import com.lagradost.cloudstream3.databinding.HistoryItemBinding
import com.lagradost.cloudstream3.databinding.HistoryPageBinding
import com.lagradost.cloudstream3.ui.BaseFragment
import com.lagradost.cloudstream3.ui.NavTabs
import com.lagradost.cloudstream3.utils.AppContextUtils.loadSearchResult
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.Covers
import com.lagradost.cloudstream3.utils.HtmlTextCleaner
import com.lagradost.cloudstream3.utils.ImageLoader.loadImage
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe
import com.lagradost.cloudstream3.utils.UIHelper.fixSystemBarsPadding
import com.lagradost.cloudstream3.ui.settings.Globals.isLandscape
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.ui.settings.Globals.EMULATOR
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.Calendar
import java.util.Date

class HistoryFragment : BaseFragment<FragmentHistoryBinding>(
    BaseFragment.BindingCreator.Inflate(FragmentHistoryBinding::inflate)
) {
    private class Snapshot(val shorts: List<HistoryEntry>, val longs: List<HistoryEntry>)

    companion object {
        // Only list metadata; pictures stay in the shared Coil cache.
        private val cacheLock = Any()
        private var cached: Snapshot? = null
        private var generation = 0L

        fun invalidateCache() = synchronized(cacheLock) {
            cached = null
            generation++
        }

        private val loadLock = Any()
    }

    private var query = ""
    private var shorts = emptyList<HistoryEntry>()
    private var longs = emptyList<HistoryEntry>()
    private var loaded = false
    private var reloadId = 0
    private val pages = arrayOfNulls<HistoryAdapter>(2)

    override fun fixLayout(view: View) {
        fixSystemBarsPadding(
            view,
            padBottom = isLandscape(),
            padLeft = isLayout(TV or EMULATOR),
        )
    }

    override fun onBindingCreated(binding: FragmentHistoryBinding, savedInstanceState: Bundle?) {
        val asTab = NavTabs.HISTORY in NavTabs.shown() &&
            findNavController().previousBackStackEntry?.destination?.id == null
        binding.historyBack.isVisible = !asTab
        binding.historyBack.setOnClickListener { findNavController().popBackStack() }

        binding.historyPager.adapter = Pages()
        binding.historyPager.offscreenPageLimit = 1
        (binding.historyPager.getChildAt(0) as? RecyclerView)?.itemAnimator = null
        if (binding.historyTabs.tabCount == 0) {
            binding.historyTabs.addTab(binding.historyTabs.newTab().setText(R.string.history_longs))
            binding.historyTabs.addTab(binding.historyTabs.newTab().setText(R.string.history_shorts))
        }
        // Final font is applied before the first draw so Shorts/Longs never change style afterwards
        for (i in 0 until binding.historyTabs.tabCount) {
            val tabView = (binding.historyTabs.getChildAt(0) as? android.view.ViewGroup)?.getChildAt(i) as? android.view.ViewGroup
                ?: continue
            for (j in 0 until tabView.childCount) {
                (tabView.getChildAt(j) as? android.widget.TextView)?.let { label ->
                    val face = androidx.core.content.res.ResourcesCompat.getFont(label.context, R.font.google_sans)
                    if (face != null && label.typeface != face) label.typeface = face
                }
            }
        }
        binding.historyTabs.addOnTabSelectedListener(object : com.google.android.material.tabs.TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: com.google.android.material.tabs.TabLayout.Tab?) {
                val pos = tab?.position ?: return
                if (binding.historyPager.currentItem != pos) {
                    binding.historyPager.setCurrentItem(pos, false)
                }
            }
            override fun onTabUnselected(tab: com.google.android.material.tabs.TabLayout.Tab?) = Unit
            override fun onTabReselected(tab: com.google.android.material.tabs.TabLayout.Tab?) = Unit
        })
        binding.historyPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                val tab = binding.historyTabs.getTabAt(position)
                if (tab != null && !tab.isSelected) tab.select()
            }
        })

        binding.historySearchButton.setOnClickListener { toggleSearch() }
        binding.historySearch.doAfterTextChanged {
            query = it?.toString().orEmpty().trim()
            showLists()
        }
        binding.historySearch.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEARCH) {
                hideKeyboard()
                true
            } else false
        }
        binding.historyClear.setOnClickListener { confirmClear() }
        synchronized(cacheLock) { cached }?.let {
            shorts = it.shorts
            longs = it.longs
            loaded = true
            showLists()
        }
        reload()
    }

    override fun onResume() {
        super.onResume()
        reload()
    }

    override fun onPause() {
        ioSafe { WatchHistoryLog.save() }
        super.onPause()
    }

    private fun reload() {
        val id = ++reloadId
        val context = requireContext().applicationContext
        ioSafe {
            synchronized(loadLock) {
                val start = synchronized(cacheLock) { generation }
                val nextShorts = WatchHistoryLog.shorts()
                val nextLongs = WatchHistoryLog.longs()
                synchronized(cacheLock) {
                    if (start == generation) {
                        val old = cached
                        cached = Snapshot(
                            if (old != null && old.shorts == nextShorts) old.shorts else nextShorts,
                            if (old != null && old.longs == nextLongs) old.longs else nextLongs,
                        )
                    }
                }
                val order = compareByDescending<HistoryEntry> { it.time > 0L }.thenByDescending { it.time }
                val size = coverSize(context)
                // Only the first visible covers, through the existing shared cache
                for (entry in nextLongs.sortedWith(order).take(12) + nextShorts.sortedWith(order).take(12)) {
                    Covers.of(entry.card, size)?.let { Covers.prepare(context, it) }
                }
                Handler(Looper.getMainLooper()).post {
                    if (binding == null || id != reloadId) return@post
                    val now = synchronized(cacheLock) { cached }
                    shorts = now?.shorts ?: nextShorts
                    longs = now?.longs ?: nextLongs
                    loaded = true
                    showLists()
                    if (now == null) reload()
                }
            }
        }
    }

    private fun showLists() {
        pages[0]?.submit(rows(longs))
        pages[1]?.submit(rows(shorts))
    }

    private fun coverSize(context: android.content.Context): Pair<Int, Int> {
        val density = context.resources.displayMetrics.density
        return (64 * density + 0.5f).toInt().coerceAtLeast(1) to
            (90 * density + 0.5f).toInt().coerceAtLeast(1)
    }

    private fun rows(entries: List<HistoryEntry>): List<Row> {
        val filtered = if (query.isEmpty()) entries else entries.filter {
            HistoryTitles.of(it.card).contains(query, ignoreCase = true) ||
                HtmlTextCleaner.clean(it.card.name).contains(query, ignoreCase = true) ||
                it.card.apiName.contains(query, ignoreCase = true)
        }
        val ordered = filtered.sortedWith(
            compareByDescending<HistoryEntry> { it.time > 0L }.thenByDescending { it.time }
        )
        val out = ArrayList<Row>()
        var last: String? = null
        val today = dayKey(System.currentTimeMillis())
        val yesterday = dayKey(System.currentTimeMillis() - 86_400_000L)
        for (entry in ordered) {
            val label = when {
                entry.time <= 0L -> getString(R.string.history_earlier)
                dayKey(entry.time) == today -> getString(R.string.history_today)
                dayKey(entry.time) == yesterday -> getString(R.string.history_yesterday)
                else -> SimpleDateFormat("M/d/yy", Locale.US).format(Date(entry.time))
            }
            if (label != last) {
                out += Row.Header(label)
                last = label
            }
            out += Row.Item(entry)
        }
        return out
    }

    private fun dayKey(time: Long): String {
        val calendar = Calendar.getInstance().apply { timeInMillis = time }
        return "${calendar.get(Calendar.YEAR)}-${calendar.get(Calendar.DAY_OF_YEAR)}"
    }

    private fun toggleSearch() {
        val binding = binding ?: return
        val open = !binding.historySearch.isVisible
        binding.historySearch.isVisible = open
        binding.historyTitle.isVisible = !open
        if (open) {
            binding.historySearch.requestFocus()
            binding.historySearch.context.getSystemService<InputMethodManager>()
                ?.showSoftInput(binding.historySearch, InputMethodManager.SHOW_IMPLICIT)
        } else {
            binding.historySearch.setText("")
            query = ""
            hideKeyboard()
            showLists()
        }
    }

    private fun hideKeyboard() {
        val view = binding?.historySearch ?: return
        view.context.getSystemService<InputMethodManager>()
            ?.hideSoftInputFromWindow(view.windowToken, 0)
    }

    private fun confirmClear() {
        val shortsTab = binding?.historyPager?.currentItem == 1
        AlertDialog.Builder(requireContext(), R.style.AlertDialogCustom)
            .setTitle(if (shortsTab) R.string.history_clear_shorts else R.string.history_clear_longs)
            .setPositiveButton(R.string.ok) { dialog, _ ->
                
                ioSafe {
                    if (shortsTab) WatchHistoryLog.clearShorts() else WatchHistoryLog.clearLongs()
                    activity?.runOnUiThread { reload() }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private inner class Pages : RecyclerView.Adapter<PageHolder>() {
        override fun getItemCount() = 2
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = PageHolder(
            HistoryPageBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        )
        override fun onBindViewHolder(holder: PageHolder, position: Int) {
            val shortsTab = position == 1
            val adapter = pages[position] ?: HistoryAdapter(shortsTab).also { pages[position] = it }
            holder.page.historyList.layoutManager = LinearLayoutManager(holder.page.root.context)
            holder.page.historyList.adapter = adapter
            holder.page.historyList.itemAnimator = null
            holder.page.historyList.setItemViewCacheSize(16)
            adapter.onChanged = { empty ->
                holder.page.historyEmpty.isVisible = loaded && empty
            }
            adapter.submit(rows(if (shortsTab) shorts else longs))
        }
    }

    private class PageHolder(val page: HistoryPageBinding) : RecyclerView.ViewHolder(page.root)

    private sealed class Row {
        class Header(val text: String) : Row()
        class Item(val entry: HistoryEntry) : Row() {
            val title = HistoryTitles.of(entry.card)
        }
    }

    private inner class HistoryAdapter(private val shortsTab: Boolean) :
        RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private var items: List<Row> = emptyList()
        var onChanged: ((Boolean) -> Unit)? = null

        init {
            setHasStableIds(true)
        }

        override fun getItemId(position: Int): Long = when (val row = items[position]) {
            is Row.Header -> ("h:" + row.text).hashCode().toLong()
            is Row.Item -> ("i:" + row.entry.card.url + ":" + row.entry.time).hashCode().toLong()
        }

        fun submit(next: List<Row>) {
            val old = items
            val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
                override fun getOldListSize() = old.size
                override fun getNewListSize() = next.size

                override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                    val a = old[oldItemPosition]
                    val b = next[newItemPosition]
                    return when {
                        a is Row.Header && b is Row.Header -> a.text == b.text
                        a is Row.Item && b is Row.Item ->
                            a.entry.card.apiName == b.entry.card.apiName &&
                                a.entry.card.url == b.entry.card.url
                        else -> false
                    }
                }

                override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                    val a = old[oldItemPosition]
                    val b = next[newItemPosition]
                    return when {
                        a is Row.Header && b is Row.Header -> a.text == b.text
                        a is Row.Item && b is Row.Item ->
                            a.entry == b.entry && a.title == b.title &&
                                a.entry.card.posterUrl == b.entry.card.posterUrl &&
                                a.entry.card.posterHeaders == b.entry.card.posterHeaders
                        else -> false
                    }
                }

                override fun getChangePayload(oldItemPosition: Int, newItemPosition: Int): Any = Unit
            })
            items = next
            diff.dispatchUpdatesTo(this)
            onChanged?.invoke(next.isEmpty())
        }

        override fun getItemCount() = items.size
        override fun getItemViewType(position: Int) = if (items[position] is Row.Header) 0 else 1

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return if (viewType == 0) HeaderHolder(HistoryHeaderBinding.inflate(inflater, parent, false))
            else ItemHolder(HistoryItemBinding.inflate(inflater, parent, false))
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val row = items[position]) {
                is Row.Header -> (holder as HeaderHolder).binding.historyDate.text = row.text
                is Row.Item -> bindItem(holder as ItemHolder, row.entry)
            }
        }

        private fun bindItem(holder: ItemHolder, entry: HistoryEntry) {
            val card = entry.card
            holder.binding.historyName.text = HistoryTitles.of(card)
            holder.binding.historyName.maxLines = Int.MAX_VALUE
            val watched = if (entry.time > 0L) DateFormat.getTimeFormat(requireContext()).format(Date(entry.time)) else null
            val lengthSec = com.lagradost.cloudstream3.ui.search.LengthStore[card.url]?.seconds
            val durationMin = lengthSec?.takeIf { it > 0 }?.let { sec ->
                val mins = ((sec + 30) / 60).coerceAtLeast(1)
                getString(R.string.search_minutes, mins.toString())
            }
            val position = if (entry.positionMs > 0L) clock(entry.positionMs) else null
            val subtitle = listOfNotNull(watched, durationMin, position).joinToString(" · ")
            holder.binding.historyPosition.text = subtitle
            holder.binding.historyPosition.isVisible = subtitle.isNotEmpty()
            val image = holder.binding.historyImage
            val cover = Covers.of(card, coverSize(image.context))
            if (cover != null) {
                Covers.showInstantly(image, cover) { image.setImageDrawable(null) }
            } else {
                image.loadImage(null as String?)
                Covers.reset(image)
                image.setImageDrawable(null)
            }
            holder.binding.root.setOnClickListener {
                if (com.lagradost.cloudstream3.utils.PlusSettings.shouldPlayAtOnce(
                        com.lagradost.cloudstream3.utils.PlusSettings.PlayOnTapPlace.HISTORY
                    ) && com.lagradost.cloudstream3.ui.settings.Globals.isLayout(
                        com.lagradost.cloudstream3.ui.settings.Globals.PHONE
                    )
                ) {
                    if (!com.lagradost.cloudstream3.ui.search.SearchHelper.openDirect(card, activity)) activity?.loadSearchResult(
                        card,
                        com.lagradost.cloudstream3.ui.result.START_ACTION_PLAY
                    )
                } else if (!(shortsTab &&
                        com.lagradost.cloudstream3.ui.search.SearchHelper.openShortsCard(card, activity))
                ) {
                    activity?.loadSearchResult(card)
                }
            }
            holder.binding.historyDelete.setOnClickListener {
                ioSafe {
                    if (shortsTab) WatchHistoryLog.removeShort(card) else WatchHistoryLog.removeLong(card)
                    activity?.runOnUiThread { reload() }
                }
            }
        }
    }

    private class HeaderHolder(val binding: HistoryHeaderBinding) : RecyclerView.ViewHolder(binding.root)
    private class ItemHolder(val binding: HistoryItemBinding) : RecyclerView.ViewHolder(binding.root)

    private fun clock(ms: Long): String {
        val total = (ms / 1000L).coerceAtLeast(0L)
        val hours = total / 3600
        val minutes = (total % 3600) / 60
        val seconds = total % 60
        return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, seconds)
        else "%02d:%02d".format(minutes, seconds)
    }
}
