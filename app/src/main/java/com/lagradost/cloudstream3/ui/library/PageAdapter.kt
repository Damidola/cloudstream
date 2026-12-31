package com.lagradost.cloudstream3.ui.library

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ProgressBar
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.databinding.SearchResultGridBinding
import com.lagradost.cloudstream3.databinding.SearchResultGridExpandedBinding
import com.lagradost.cloudstream3.syncproviders.SyncAPI
import com.lagradost.cloudstream3.ui.AutofitRecyclerView
import com.lagradost.cloudstream3.ui.BaseDiffCallback
import com.lagradost.cloudstream3.ui.NoStateAdapter
import com.lagradost.cloudstream3.ui.ViewHolderState
import com.lagradost.cloudstream3.ui.search.SearchClickCallback
import com.lagradost.cloudstream3.ui.search.SearchResultBuilder
import androidx.recyclerview.widget.GridLayoutManager
import com.lagradost.cloudstream3.ui.settings.Globals.PHONE
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.utils.Covers
import com.lagradost.cloudstream3.utils.PlusSettings
import com.lagradost.cloudstream3.utils.UIHelper.isBottomLayout
import java.util.WeakHashMap
import kotlin.math.roundToInt

class PageAdapter(
    private val resView: AutofitRecyclerView,
    private val selection: LibrarySelection,
    val clickCallback: (SearchClickCallback) -> Unit
) :
    NoStateAdapter<SyncAPI.LibraryItem>(diffCallback = BaseDiffCallback(itemSame = { a, b ->
        if (a.id != null || b.id != null) {
            a.id == b.id
        } else {
            a.name == b.name && a.url == b.url
        }
    })) {
    /** The covers around the screen are there before they are scrolled to */
    fun prepareCovers() = Covers.prepareAround(
        resView, immutableCurrentList, maxOf(COVERS_AHEAD, resView.spanCount * 5)
    ) {
        cards.coverWidth to coverHeight
    }

    private val cards = LibraryCards(resView)

    /** Also those that are only kept for scrolling back */
    private val shown = WeakHashMap<View, SyncAPI.LibraryItem>()

    /** Nothing but the marks is drawn again */
    fun updateSelection() = shown.forEach { (view, item) -> mark(view, item) }

    private fun mark(view: View, item: SyncAPI.LibraryItem) {
        val card = view.findViewById<FrameLayout>(R.id.background_card) ?: return
        val isChosen = item in selection
        if (isChosen == (card.foreground != null)) return
        card.foreground =
            if (isChosen) ContextCompat.getDrawable(view.context, R.drawable.library_chosen) else null
    }

    private companion object {
        const val COVERS_AHEAD = 15
    }

    private val coverHeight: Int get() = cards.coverHeight

    private var appliedWidth = resView.width.takeIf { it > 0 } ?: cards.listWidth
    private var resizePending = false

    init {
        // The outer page may be bound again before the screen has its new size after turning
        resView.addOnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
            if (!isLayout(PHONE)) return@addOnLayoutChangeListener
            val width = right - left
            if (width <= 0) return@addOnLayoutChangeListener
            val changed = kotlin.math.abs(width - appliedWidth) > 2
            if (changed) appliedWidth = width
            if (changed && !resizePending) {
                resizePending = true
                // Cancel the single mis-sized frame and draw only the properly sized frame (zero 1-frame flash).
                val observer = resView.viewTreeObserver
                observer.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
                    override fun onPreDraw(): Boolean {
                        (if (observer.isAlive) observer else resView.viewTreeObserver)
                            .removeOnPreDrawListener(this)
                        resizePending = false
                        resizeCards()
                        prepareCovers()
                        return false
                    }
                })
            }
        }
    }

    /** Changes the grid at once, without binding the cards again or clearing their pictures */
    fun updateColumns(columns: Int) {
        if (resView.spanCount == columns) return
        val manager = resView.layoutManager as? GridLayoutManager
        val first = manager?.findFirstVisibleItemPosition() ?: -1

        resView.stopScroll()
        resView.spanCount = columns
        if (manager != null && first >= 0) manager.scrollToPositionWithOffset(first, 0)
        resizeCards()

        // Cards that become visible with more columns begin loading before they are laid out
        val items = immutableCurrentList
        val start = first.coerceAtLeast(0)
        val size = cards.coverWidth to coverHeight
        val end = minOf(items.size, start + maxOf(COVERS_AHEAD * 2, columns * 8))
        for (index in start until end) {
            val cover = Covers.of(items[index], size) ?: continue
            Covers.prepare(resView.context, cover)
        }
        resView.post { prepareCovers() }
    }

    private fun resizeCards() {
        for ((view, item) in shown.entries.toList()) {
            cards.apply(view, item)
            if (isLayout(PHONE) && PlusSettings.libraryColumns in 1..6) {
                view.findViewById<ImageView>(R.id.imageView)?.let {
                    Covers.resize(it, cards.coverWidth, coverHeight)
                }
            }
        }
        resView.requestLayout()
    }

    override fun onViewAttachedToWindow(holder: ViewHolderState<Any>) {
        super.onViewAttachedToWindow(holder)
        if (isLayout(PHONE)) {
            val item = shown[holder.itemView]
            val image = holder.itemView.findViewById<ImageView>(R.id.imageView)
            val position = holder.bindingAdapterPosition
            if (item != null && image != null && position != androidx.recyclerview.widget.RecyclerView.NO_POSITION &&
                !com.lagradost.cloudstream3.utils.LibraryThumbCache.hasDrawable(image)
            ) {
                holder.itemView.post {
                    val current = holder.bindingAdapterPosition
                    if (current != androidx.recyclerview.widget.RecyclerView.NO_POSITION &&
                        shown[holder.itemView] === item && holder.itemView.isAttachedToWindow &&
                        !com.lagradost.cloudstream3.utils.LibraryThumbCache.hasDrawable(image) &&
                        image.getTag(R.id.wanted_cover) == null
                    ) {
                        onBindContent(holder, item, current)
                    }
                }
            }
        }
        if (!isLayout(PHONE) || PlusSettings.libraryColumns !in 1..6) return
        val item = shown[holder.itemView] ?: return
        cards.apply(holder.itemView, item)
        holder.itemView.findViewById<ImageView>(R.id.imageView)?.let {
            Covers.resize(it, cards.coverWidth, coverHeight)
        }
    }

    override fun onCreateContent(parent: ViewGroup): ViewHolderState<Any> {
        val inflater = LayoutInflater.from(parent.context)
        return ViewHolderState(
            if (parent.context.isBottomLayout())
                SearchResultGridExpandedBinding.inflate(inflater, parent, false)
            else SearchResultGridBinding.inflate(inflater, parent, false)
        )
    }

    override fun onClearView(holder: ViewHolderState<Any>) {
        if (!isLayout(PHONE)) clearImage(holder.itemView.findViewById(R.id.imageView))
    }

    override fun onBindContent(
        holder: ViewHolderState<Any>,
        item: SyncAPI.LibraryItem,
        position: Int
    ) {
        val imageView = holder.itemView.findViewById<ImageView>(R.id.imageView)

        // See searchAdaptor for this, it basically fixes the height
        if (isLayout(PHONE)) {
            holder.itemView.clearAnimation()
            holder.itemView.animate().cancel()
            holder.itemView.alpha = 1f
            cards.apply(holder.itemView, item)
        }
        /** https://stackoverflow.com/questions/8817522/how-to-get-color-code-of-image-view */
        // The tiny saved picture is on the card before it is bound, so Coil never clears or reloads it
        val thumbApplied = if (isLayout(PHONE)) {
            com.lagradost.cloudstream3.utils.LibraryThumbCache.apply(
                imageView, item, cards.coverWidth to coverHeight
            )
        } else false
        SearchResultBuilder.bind(
            this@PageAdapter.clickCallback,
            item,
            position,
            holder.itemView,
            coverSize = cards.coverWidth to coverHeight,
            instantCover = isLayout(PHONE),
            skipCoverLoad = thumbApplied,
            libraryCover = isLayout(PHONE)
        )

        shown[holder.itemView] = item
        mark(holder.itemView, item)

        if (!isLayout(PHONE)) cards.apply(holder.itemView, item)

        val showProgress = item.episodesCompleted?.let{ it>0 } ?: false && item.episodesTotal != null
        holder.itemView.findViewById<ProgressBar>(R.id.watchProgress).apply {
            isVisible = showProgress
            if (showProgress) {
                max = item.episodesTotal
                progress = item.episodesCompleted
            }
        }
    }
}