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
import com.lagradost.cloudstream3.utils.Covers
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
    fun prepareCovers() = Covers.prepareAround(resView, immutableCurrentList, COVERS_AHEAD) {
        resView.itemWidth to coverHeight
    }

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

    private val coverHeight: Int get() = (resView.itemWidth / 0.68).roundToInt()

    override fun onCreateContent(parent: ViewGroup): ViewHolderState<Any> {
        val inflater = LayoutInflater.from(parent.context)
        return ViewHolderState(
            if (parent.context.isBottomLayout())
                SearchResultGridExpandedBinding.inflate(inflater, parent, false)
            else SearchResultGridBinding.inflate(inflater, parent, false)
        )
    }

    override fun onClearView(holder: ViewHolderState<Any>) {
        clearImage(holder.itemView.findViewById(R.id.imageView))
    }

    override fun onBindContent(
        holder: ViewHolderState<Any>,
        item: SyncAPI.LibraryItem,
        position: Int
    ) {
        val imageView = holder.itemView.findViewById<ImageView>(R.id.imageView)

        /** https://stackoverflow.com/questions/8817522/how-to-get-color-code-of-image-view */
        SearchResultBuilder.bind(
            this@PageAdapter.clickCallback,
            item,
            position,
            holder.itemView,
            coverSize = resView.itemWidth to coverHeight
        )

        shown[holder.itemView] = item
        mark(holder.itemView, item)

        // See searchAdaptor for this, it basically fixes the height
        val params = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            coverHeight
        )
        if (params.height != imageView.layoutParams.height || params.width != imageView.layoutParams.width) {
            imageView.layoutParams = params
        }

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