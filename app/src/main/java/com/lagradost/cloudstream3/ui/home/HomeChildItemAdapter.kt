package com.lagradost.cloudstream3.ui.home

import android.content.Context
import android.graphics.Color
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.preference.PreferenceManager
import androidx.viewbinding.ViewBinding
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.databinding.HomeRemoveGridBinding
import com.lagradost.cloudstream3.databinding.HomeRemoveGridExpandedBinding
import com.lagradost.cloudstream3.databinding.HomeResultGridBinding
import com.lagradost.cloudstream3.databinding.HomeResultGridExpandedBinding
import com.lagradost.cloudstream3.ui.BaseAdapter
import com.lagradost.cloudstream3.ui.BaseDiffCallback
import com.lagradost.cloudstream3.ui.ViewHolderState
import com.lagradost.cloudstream3.ui.newSharedPool
import com.lagradost.cloudstream3.ui.search.SEARCH_ACTION_LOAD
import com.lagradost.cloudstream3.ui.search.SearchClickCallback
import com.lagradost.cloudstream3.ui.search.SearchResultBuilder
import com.lagradost.cloudstream3.ui.search.cardTitle
import com.lagradost.cloudstream3.ui.search.titleLocale
import com.lagradost.cloudstream3.ui.settings.Globals.EMULATOR
import com.lagradost.cloudstream3.ui.settings.Globals.PHONE
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.utils.PlusSettings
import com.lagradost.cloudstream3.utils.UIHelper.isBottomLayout
import com.lagradost.cloudstream3.utils.UIHelper.toPx

class HomeScrollViewHolderState(view: ViewBinding) : ViewHolderState<Boolean>(view) {
    // very shitty that we cant store the state when the view clears,
    // but this is because the focus clears before the view is removed
    // so we have to manually store it
    var wasFocused: Boolean = false
    override fun save(): Boolean = wasFocused
    override fun restore(state: Boolean) {
        if (state) {
            wasFocused = false
            // only refocus if tv
            if (isLayout(TV)) {
                itemView.requestFocus()
            }
        }
    }
}

class ResumeItemAdapter(
    nextFocusUp: Int? = null,
    nextFocusDown: Int? = null,
    clickCallback: (SearchClickCallback) -> Unit,
    private val removeCallback: (View) -> Unit,
) : HomeChildItemAdapter(
    id = "resumeAdapter".hashCode(),
    nextFocusUp = nextFocusUp,
    nextFocusDown = nextFocusDown,
    clickCallback = clickCallback
) {
    // As there is no popup on TV we instead use the footer to clear
    override val footers = if (isLayout(TV or EMULATOR)) 1 else 0

    override fun onCreateFooter(parent: ViewGroup): ViewHolderState<Boolean> {
        val expanded = parent.context.isBottomLayout()
        val inflater = LayoutInflater.from(parent.context)
        val binding = if (expanded) HomeRemoveGridExpandedBinding.inflate(
            inflater,
            parent,
            false
        ) else HomeRemoveGridBinding.inflate(inflater, parent, false)
        return HomeScrollViewHolderState(binding)
    }

    override fun onClearView(holder: ViewHolderState<Boolean>) {
        // Clear the image, idk if this saves ram or not, but I guess?
        clearImage(holder.view.root.findViewById(R.id.imageView))
    }

    override fun onBindFooter(holder: ViewHolderState<Boolean>) {
        this.applyBinding(holder, false)
        when (val binding = holder.view) {
            is HomeRemoveGridBinding -> {
                updateLayoutParms(binding.backgroundCard, setWidth, setHeight)
            }

            is HomeRemoveGridExpandedBinding -> {
                updateLayoutParms(binding.backgroundCard, setWidth, setHeight)
            }
        }
        holder.itemView.apply {
            if (isLayout(TV)) {
                isFocusableInTouchMode = true
                isFocusable = true
            }
            nextFocusUp?.let {
                nextFocusUpId = it
            }
            nextFocusDown?.let {
                nextFocusDownId = it
            }

            setOnClickListener { v ->
                removeCallback.invoke(v ?: return@setOnClickListener)
            }
        }
    }
}

/** Remember to set `updatePosterSize` to cache the poster size,
 * otherwise the width and height is unset */
open class HomeChildItemAdapter(
    id: Int,
    var nextFocusUp: Int? = null,
    var nextFocusDown: Int? = null,
    var clickCallback: (SearchClickCallback) -> Unit,
) :
    BaseAdapter<SearchResponse, Boolean>(
        id, diffCallback = BaseDiffCallback(
            itemSame = { a, b ->
                a.url == b.url && a.name == b.name
            },
            contentSame = { a, b ->
                com.lagradost.cloudstream3.ui.search.SearchCardDiff.sameContent(a, b)
            })
    ) {
    var hasNext: Boolean = false
    var isHorizontal: Boolean = false
        set(value) {
            field = value
            updateCachedPosterSize()
        }

    /** Width and height of all cards, the usual size without it */
    var cardSize: Pair<Int, Int>? = null
        set(value) {
            field = value
            updateCachedPosterSize()
        }

    private fun updateCachedPosterSize() {
        cardSize?.let { (width, height) ->
            setWidth = width
            setHeight = height
            return
        }
        setWidth = if (!isHorizontal) {
            minPosterSize
        } else {
            maxPosterSize
        }
        setHeight = if (!isHorizontal) {
            maxPosterSize
        } else {
            minPosterSize
        }
    }

    init {
        updateCachedPosterSize()
    }

    private var measuredList: List<SearchResponse>? = null
    private var measuredWidth = 0
    private var maxTitleLines = 1

    /** The row does not grow while it is scrolled, so all titles need the space of the longest */
    private fun titleLines(view: TextView): Int {
        val list = immutableCurrentList
        if (list === measuredList && setWidth == measuredWidth) return maxTitleLines
        val old = maxTitleLines
        val isSameRow = measuredList?.firstOrNull()?.url == list.firstOrNull()?.url
        measuredList = list
        measuredWidth = setWidth
        val space = (setWidth - view.paddingLeft - view.paddingRight).coerceAtLeast(1)
        // Measuring all of them would make scrolling lag
        val longest = list.map { cardTitle(it.name) }.sortedByDescending { it.length }.take(3)
        maxTitleLines = longest.maxOfOrNull { title ->
            // The same as in setTitle
            val paint = TextPaint(view.paint).apply { textLocale = titleLocale(title) }
            StaticLayout.Builder.obtain(title, 0, title.length, paint, space)
                .setBreakStrategy(Layout.BREAK_STRATEGY_HIGH_QUALITY)
                .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
                .build().lineCount
        } ?: 1
        // Those that are already there are too short now
        if (isSameRow && maxTitleLines > old)
            view.post { notifyItemRangeChanged(0, immutableCurrentList.size, Any()) }
        return maxTitleLines
    }

    override fun onUpdateContent(
        holder: ViewHolderState<Boolean>, item: SearchResponse, position: Int
    ) = onBindContent(holder, item, position)

    protected var setWidth = 0
    protected var setHeight = 0
    val coverSize get() = setWidth to setHeight

    override fun onCreateContent(parent: ViewGroup): ViewHolderState<Boolean> {
        val expanded = parent.context.isBottomLayout()
        val inflater = LayoutInflater.from(parent.context)
        val binding = if (expanded) HomeResultGridExpandedBinding.inflate(
            inflater,
            parent,
            false
        ) else HomeResultGridBinding.inflate(inflater, parent, false)
        return HomeScrollViewHolderState(binding)
    }

    companion object {
        // The vast majority of the lag comes from creating the view
        // This simply shares the views between all HomeChildItemAdapter
        val sharedPool =
            newSharedPool { setMaxRecycledViews(CONTENT, 96) }

        private var rowKey: List<Any>? = null
        private var rowHeight = 0

        /** The height of a row that does not have any videos yet */
        fun rowHeight(context: Context): Int {
            val lines = PlusSettings.titleLines
            val isExpanded = context.isBottomLayout()
            val key = listOf(
                minPosterSize, maxPosterSize, lines, isExpanded,
                context.resources.configuration.fontScale
            )
            if (key == rowKey) return rowHeight
            var height = maxPosterSize + 4.toPx
            if (isExpanded && lines > 0) {
                val text = HomeResultGridExpandedBinding.inflate(LayoutInflater.from(context)).imageText
                text.minLines = lines
                text.measure(
                    View.MeasureSpec.makeMeasureSpec(minPosterSize, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
                )
                height += text.measuredHeight
            }
            rowKey = key
            rowHeight = height
            return height
        }

        var minPosterSize: Int = 0
        var maxPosterSize: Int = 0

        fun updatePosterSize(context: Context, value: Int? = null) {
            val scale = value ?: PreferenceManager.getDefaultSharedPreferences(context)
                ?.getInt(context.getString(R.string.poster_size_key), 0) ?: 0
            // Scale by +10% per step
            val mul = (1.0f + scale * 0.1f).coerceAtLeast(0.5f)
            minPosterSize = (114.toPx.toFloat() * mul).toInt()
            maxPosterSize = (180.toPx.toFloat() * mul).toInt()
        }

        fun updateLayoutParms(layout: FrameLayout, width: Int, height: Int) {
            val params = layout.layoutParams
            if (params.height == height && params.width == width) return

            params.width = width
            params.height = height

            layout.layoutParams = params
        }
    }

    protected fun applyBinding(holder: ViewHolderState<Boolean>, isFirstItem: Boolean) {
        when (val binding = holder.view) {
            is HomeResultGridBinding -> {
                updateLayoutParms(binding.backgroundCard, setWidth, setHeight)
            }

            is HomeResultGridExpandedBinding -> {
                updateLayoutParms(binding.backgroundCard, setWidth, setHeight)
                // Nothing grey while the picture is loading
                if (isLayout(PHONE) && binding.backgroundCard.cardBackgroundColor.defaultColor != Color.TRANSPARENT) {
                    binding.backgroundCard.setCardBackgroundColor(Color.TRANSPARENT)
                }
                binding.imageText.apply {
                    // Without a width the height is measured as if everything was on one line
                    if (layoutParams.width != setWidth) {
                        layoutParams = layoutParams.apply { width = setWidth }
                    }
                    if (isLayout(PHONE)) {
                        // All rows are equally high, so nothing moves when other videos come
                        val limit = SearchResultBuilder.titleLinesCached(context)
                        if (limit > 0 && minLines != limit) minLines = limit
                        val targetMax = limit.coerceAtLeast(1)
                        if (maxLines != targetMax) maxLines = targetMax
                        if (ellipsize != TextUtils.TruncateAt.END) ellipsize = TextUtils.TruncateAt.END
                    } else {
                        val lines = titleLines(this)
                        if (minLines != lines) minLines = lines
                    }
                }

                if (isFirstItem) { // to fix tv
                    binding.backgroundCard.nextFocusLeftId = R.id.nav_rail_view
                }
            }
        }
    }

    override fun onBindContent(
        holder: ViewHolderState<Boolean>,
        item: SearchResponse,
        position: Int
    ) {
        applyBinding(holder, position == 0)

        SearchResultBuilder.bind(
            clickCallback = { click ->
                // ok, so here we hijack the callback to fix the focus
                when (click.action) {
                    SEARCH_ACTION_LOAD -> (holder as? HomeScrollViewHolderState)?.wasFocused = true
                }
                clickCallback(click)
            },
            item,
            position,
            holder.itemView,
            nextFocusUp,
            nextFocusDown,
            coverSize = coverSize,
            instantCover = isLayout(PHONE),
            highQualityCover = false
        )

        holder.itemView.tag = position
        if (this !is ResumeItemAdapter) SeenVideos.add(item.url)
    }
}
