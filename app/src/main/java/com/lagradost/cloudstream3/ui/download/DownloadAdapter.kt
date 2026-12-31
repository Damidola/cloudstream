package com.lagradost.cloudstream3.ui.download

import android.annotation.SuppressLint
import android.text.format.Formatter.formatShortFileSize
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.viewbinding.ViewBinding
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.databinding.DownloadChildEpisodeBinding
import android.util.TypedValue
import com.lagradost.cloudstream3.databinding.DownloadHeaderEpisodeBinding
import com.lagradost.cloudstream3.databinding.DownloadHeaderGridBinding
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.ui.NoStateAdapter
import com.lagradost.cloudstream3.ui.ViewHolderState
import com.lagradost.cloudstream3.ui.download.button.DownloadStatusTell
import com.lagradost.cloudstream3.utils.AppContextUtils.getNameFull
import com.lagradost.cloudstream3.utils.DataStoreHelper.getViewPos
import com.lagradost.cloudstream3.utils.ImageLoader.loadImage
import com.lagradost.cloudstream3.utils.downloader.DownloadObjects

const val DOWNLOAD_ACTION_PLAY_FILE = 0
const val DOWNLOAD_ACTION_DELETE_FILE = 1
const val DOWNLOAD_ACTION_RESUME_DOWNLOAD = 2
const val DOWNLOAD_ACTION_PAUSE_DOWNLOAD = 3
const val DOWNLOAD_ACTION_DOWNLOAD = 4
const val DOWNLOAD_ACTION_LONG_CLICK = 5
const val DOWNLOAD_ACTION_CANCEL_PENDING = 6

const val DOWNLOAD_ACTION_GO_TO_CHILD = 0
const val DOWNLOAD_ACTION_LOAD_RESULT = 1

sealed class VisualDownloadCached {
    abstract val currentBytes: Long
    abstract val totalBytes: Long
    abstract val data: DownloadObjects.DownloadCached
    abstract var isSelected: Boolean

    data class Child(
        override val currentBytes: Long,
        override val totalBytes: Long,
        override val data: DownloadObjects.DownloadEpisodeCached,
        override var isSelected: Boolean,
    ) : VisualDownloadCached()

    data class Header(
        override val currentBytes: Long,
        override val totalBytes: Long,
        override val data: DownloadObjects.DownloadHeaderCached,
        override var isSelected: Boolean,
        val child: DownloadObjects.DownloadEpisodeCached?,
        val currentOngoingDownloads: Int,
        val totalDownloads: Int,
    ) : VisualDownloadCached()
}

data class DownloadClickEvent(
    val action: Int,
    val data: DownloadObjects.DownloadEpisodeCached
)

data class DownloadHeaderClickEvent(
    val action: Int,
    val data: DownloadObjects.DownloadHeaderCached
)

class DownloadAdapter(
    private val onHeaderClickEvent: (DownloadHeaderClickEvent) -> Unit,
    private val onItemClickEvent: (DownloadClickEvent) -> Unit,
    private val onItemSelectionChanged: (Int, Boolean) -> Unit,
) : NoStateAdapter<VisualDownloadCached>(DiffCallback()) {

    private var isMultiDeleteState: Boolean = false
    private var gridColumns: Int = 1

    @SuppressLint("NotifyDataSetChanged")
    fun setGridColumns(columns: Int) {
        val clamped = columns.coerceIn(1, 4)
        if (gridColumns == clamped) return
        gridColumns = clamped
        notifyDataSetChanged()
    }

    companion object {
        private const val VIEW_TYPE_HEADER = 0
        private const val VIEW_TYPE_CHILD = 1
        private const val VIEW_TYPE_HEADER_GRID = 2
        private const val PAYLOAD_MULTI_DELETE = "multi_delete"
        private const val PAYLOAD_PROGRESS = "progress"
    }



    private fun durationLabel(id: Int, url: String?): String? {
        val watched = getViewPos(id)?.duration?.takeIf { it > 0L }?.let { (it / 1000L).toInt() }
        val seconds = watched
            ?: url?.let { com.lagradost.cloudstream3.ui.search.LengthStore[it]?.seconds }
            ?: return null
        if (seconds <= 0) return null
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        val sec = seconds % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
    }

    private fun bindDurationAndMenu(
        durationView: android.widget.TextView,
        menu: android.widget.ImageView,
        downloadButton: View,
        id: Int,
        url: String?,
        showMenu: Boolean,
    ) {
        val label = durationLabel(id, url)
        durationView.isVisible = label != null
        if (label != null && durationView.text?.toString() != label) durationView.text = label
        val menuVisible = showMenu && !isMultiDeleteState
        menu.isVisible = menuVisible
        if (menuVisible) {
            // Completed downloads show the three-dots menu in place of the download icon
            if (downloadButton.isVisible) downloadButton.visibility = View.INVISIBLE
            menu.setOnClickListener { downloadButton.performClick() }
        } else {
            menu.setOnClickListener(null)
        }
    }

    private fun bindHeader(binding: ViewBinding, card: VisualDownloadCached.Header?) {
        if (binding !is DownloadHeaderEpisodeBinding || card == null) return

        val data = card.data
        binding.apply {
            episodeHolder.apply {
                if (isMultiDeleteState) {
                    setOnClickListener {
                        toggleIsChecked(deleteCheckbox, data.id)
                    }
                    setOnLongClickListener {
                        toggleIsChecked(deleteCheckbox, data.id)
                        true
                    }
                } else {
                    setOnLongClickListener {
                        onItemSelectionChanged.invoke(data.id, true)
                        true
                    }
                }
            }

            downloadHeaderPoster.apply {
                loadImage(data.poster)
                if (isMultiDeleteState) {
                    setOnClickListener {
                        toggleIsChecked(deleteCheckbox, data.id)
                    }
                } else {
                    setOnClickListener {
                        onHeaderClickEvent.invoke(
                            DownloadHeaderClickEvent(
                                DOWNLOAD_ACTION_LOAD_RESULT,
                                data
                            )
                        )
                    }
                }

                setOnLongClickListener {
                    toggleIsChecked(deleteCheckbox, data.id)
                    true
                }
            }
            downloadHeaderTitle.text = data.name
            val formattedSize = formatShortFileSize(binding.root.context, card.totalBytes)

            if (card.child != null) {
                handleChildDownload(card, formattedSize)
            } else handleParentDownload(card, formattedSize)

            if (isMultiDeleteState) {
                deleteCheckbox.setOnCheckedChangeListener { _, isChecked ->
                    onItemSelectionChanged.invoke(data.id, isChecked)
                }
            } else deleteCheckbox.setOnCheckedChangeListener(null)

            deleteCheckbox.apply {
                isVisible = isMultiDeleteState
                isChecked = card.isSelected
            }
        }
    }

    private fun DownloadHeaderEpisodeBinding.handleChildDownload(
        card: VisualDownloadCached.Header,
        formattedSize: String
    ) {
        card.child ?: return
        downloadHeaderGotoChild.isVisible = false

        val posDur = getViewPos(card.data.id)
        watchProgressContainer.isVisible = true
        downloadHeaderEpisodeProgress.apply {
            isVisible = posDur != null
            posDur?.let {
                val max = (it.duration / 1000).toInt()
                val progress = (it.position / 1000).toInt()

                if (max > 0 && progress >= (0.95 * max).toInt()) {
                    playIcon.setImageResource(R.drawable.ic_baseline_check_24)
                    isVisible = false
                } else {
                    playIcon.setImageResource(R.drawable.netflix_play)
                    this.max = max
                    this.progress = progress
                    isVisible = true
                }
            }
        }

        downloadButton.resetView()
        val status = downloadButton.getStatus(card.child.id, card.currentBytes, card.totalBytes)
        if (status == DownloadStatusTell.IsDone) {
            // We do this here instead if we are finished downloading
            // so that we can use the value from the view model
            // rather than extra unneeded disk operations and to prevent a
            // delay in updating download icon state.
            downloadButton.setProgress(card.currentBytes, card.totalBytes)
            downloadButton.applyMetaData(card.child.id, card.currentBytes, card.totalBytes)
            // We will let the view model handle this
            downloadButton.doSetProgress = false
            downloadButton.progressBar.progressDrawable =
                downloadButton.getDrawableFromStatus(status)
                    ?.let { ContextCompat.getDrawable(downloadButton.context, it) }
            downloadHeaderInfo.text = formattedSize
        } else {
            // We need to make sure we restore the correct progress
            // when we refresh data in the adapter.
            val drawable = downloadButton.getDrawableFromStatus(status)?.let {
                ContextCompat.getDrawable(downloadButton.context, it)
            }
            downloadButton.statusView.setImageDrawable(drawable)
            downloadButton.progressBar.progressDrawable =
                ContextCompat.getDrawable(
                    downloadButton.context,
                    downloadButton.progressDrawable
                )
        }

        downloadHeaderInfo.isVisible = true
        downloadButton.setDefaultClickListener(card.child, downloadHeaderInfo, onItemClickEvent)
        downloadButton.isVisible = !isMultiDeleteState
        bindDurationAndMenu(
            downloadItemDuration, downloadItemMenu, downloadButton,
            card.child.id, card.data.url,
            showMenu = status == DownloadStatusTell.IsDone
        )

        if (!isMultiDeleteState) {
            episodeHolder.setOnClickListener {
                onItemClickEvent.invoke(
                    DownloadClickEvent(
                        DOWNLOAD_ACTION_PLAY_FILE,
                        card.child
                    )
                )
            }
        }
    }

    private fun DownloadHeaderEpisodeBinding.handleParentDownload(
        card: VisualDownloadCached.Header,
        formattedSize: String
    ) {
        downloadButton.resetViewData()
        watchProgressContainer.isVisible = false
        downloadButton.isVisible = false
        downloadItemMenu.isVisible = false
        downloadItemDuration.isVisible = false
        downloadHeaderEpisodeProgress.isVisible = false
        downloadHeaderGotoChild.isVisible = !isMultiDeleteState

        try {
            downloadHeaderInfo.isVisible = true
            downloadHeaderInfo.text =
                downloadHeaderInfo.context.getString(R.string.extra_info_format).format(
                    card.totalDownloads,
                    downloadHeaderInfo.context.resources.getQuantityString(
                        R.plurals.episodes,
                        card.totalDownloads
                    ),
                    formattedSize
                )
        } catch (e: Exception) {
            downloadHeaderInfo.text = null
            logError(e)
        }

        if (!isMultiDeleteState) {
            episodeHolder.setOnClickListener {
                onHeaderClickEvent.invoke(
                    DownloadHeaderClickEvent(
                        DOWNLOAD_ACTION_GO_TO_CHILD,
                        card.data
                    )
                )
            }
        }
    }

    private fun bindChild(binding: ViewBinding, card: VisualDownloadCached.Child?) {
        if (binding !is DownloadChildEpisodeBinding || card == null) return

        val data = card.data
        binding.apply {
            val posDur = getViewPos(data.id)
            downloadChildEpisodeProgress.apply {
                isVisible = posDur != null
                posDur?.let {
                    val max = (it.duration / 1000).toInt()
                    val progress = (it.position / 1000).toInt()

                    if (max > 0 && progress >= (0.95 * max).toInt()) {
                        downloadChildEpisodePlay.setImageResource(R.drawable.ic_baseline_check_24)
                        isVisible = false
                    } else {
                        downloadChildEpisodePlay.setImageResource(R.drawable.play_button_transparent)
                        this.max = max
                        this.progress = progress
                        isVisible = true
                    }
                }
            }

            downloadButton.resetView()
            val status = downloadButton.getStatus(data.id, card.currentBytes, card.totalBytes)
            if (status == DownloadStatusTell.IsDone) {
                // We do this here instead if we are finished downloading
                // so that we can use the value from the view model
                // rather than extra unneeded disk operations and to prevent a
                // delay in updating download icon state.
                downloadButton.setProgress(card.currentBytes, card.totalBytes)
                downloadButton.applyMetaData(data.id, card.currentBytes, card.totalBytes)
                // We will let the view model handle this
                downloadButton.doSetProgress = false
                downloadButton.progressBar.progressDrawable =
                    downloadButton.getDrawableFromStatus(status)
                        ?.let { ContextCompat.getDrawable(downloadButton.context, it) }
                downloadChildEpisodeTextExtra.text =
                    formatShortFileSize(downloadChildEpisodeTextExtra.context, card.totalBytes)
            } else {
                // We need to make sure we restore the correct progress
                // when we refresh data in the adapter.
                val drawable = downloadButton.getDrawableFromStatus(status)?.let {
                    ContextCompat.getDrawable(downloadButton.context, it)
                }
                downloadButton.statusView.setImageDrawable(drawable)
                downloadButton.progressBar.progressDrawable =
                    ContextCompat.getDrawable(
                        downloadButton.context,
                        downloadButton.progressDrawable
                    )
            }

            downloadButton.setDefaultClickListener(
                data,
                downloadChildEpisodeTextExtra,
                onItemClickEvent
            )
            downloadButton.isVisible = !isMultiDeleteState
            bindDurationAndMenu(
                downloadItemDuration, downloadItemMenu, downloadButton,
                data.id, null,
                showMenu = status == DownloadStatusTell.IsDone
            )

            downloadChildEpisodeText.apply {
                text = context.getNameFull(data.name, data.episode, data.season)
                isSelected = true // Needed for text repeating
            }

            downloadChildEpisodeHolder.setOnClickListener {
                onItemClickEvent.invoke(DownloadClickEvent(DOWNLOAD_ACTION_PLAY_FILE, data))
            }

            downloadChildEpisodeHolder.apply {
                when {
                    isMultiDeleteState -> {
                        setOnClickListener {
                            toggleIsChecked(deleteCheckbox, data.id)
                        }
                        setOnLongClickListener {
                            toggleIsChecked(deleteCheckbox, data.id)
                            true
                        }
                    }

                    else -> {
                        setOnClickListener {
                            onItemClickEvent.invoke(
                                DownloadClickEvent(
                                    DOWNLOAD_ACTION_PLAY_FILE,
                                    data
                                )
                            )
                        }

                        setOnLongClickListener {
                            onItemSelectionChanged.invoke(data.id, true)
                            true
                        }
                    }
                }
            }

            if (isMultiDeleteState) {
                deleteCheckbox.setOnCheckedChangeListener { _, isChecked ->
                    onItemSelectionChanged.invoke(data.id, isChecked)
                }
            } else deleteCheckbox.setOnCheckedChangeListener(null)

            deleteCheckbox.apply {
                isVisible = isMultiDeleteState
                isChecked = card.isSelected
            }
        }
    }

    private fun bindHeaderGrid(binding: DownloadHeaderGridBinding, card: VisualDownloadCached.Header?) {
        if (card == null) return
        val data = card.data
        val ctx = binding.root.context
        val cols = gridColumns.coerceIn(2, 4)

        // Scale poster height and typography cleanly for 2, 3, and 4 columns
        val screenWidth = ctx.resources.displayMetrics.widthPixels
        val tileWidth = (screenWidth / cols).coerceAtLeast(1)
        val posterHeight = (tileWidth * 1.15f).toInt().coerceAtLeast(1)
        if (binding.downloadGridCard.layoutParams.height != posterHeight) {
            binding.downloadGridCard.layoutParams = binding.downloadGridCard.layoutParams.apply {
                height = posterHeight
            }
        }
        binding.downloadHeaderTitle.setTextSize(
            TypedValue.COMPLEX_UNIT_SP,
            when (cols) {
                4 -> 10.5f
                3 -> 11.5f
                else -> 12.5f
            }
        )
        binding.downloadHeaderInfo.setTextSize(
            TypedValue.COMPLEX_UNIT_SP,
            if (cols >= 4) 9f else 10f
        )

        binding.apply {
            downloadHeaderPoster.loadImage(data.poster)
            downloadHeaderTitle.text = data.name
            val formattedSize = formatShortFileSize(ctx, card.totalBytes)

            episodeHolder.setOnLongClickListener {
                if (isMultiDeleteState) toggleIsChecked(deleteCheckbox, data.id)
                else onItemSelectionChanged.invoke(data.id, true)
                true
            }
            downloadHeaderPoster.setOnLongClickListener {
                if (isMultiDeleteState) toggleIsChecked(deleteCheckbox, data.id)
                else onItemSelectionChanged.invoke(data.id, true)
                true
            }

            if (card.child != null) {
                downloadHeaderGotoChild.isVisible = false
                val posDur = getViewPos(data.id)
                downloadHeaderEpisodeProgress.apply {
                    isVisible = posDur != null
                    posDur?.let {
                        val max = (it.duration / 1000).toInt()
                        val progress = (it.position / 1000).toInt()
                        if (max > 0 && progress < (0.95 * max).toInt()) {
                            this.max = max
                            this.progress = progress
                            isVisible = true
                        } else {
                            isVisible = false
                        }
                    }
                }
                downloadButton.resetView()
                val status = downloadButton.getStatus(card.child.id, card.currentBytes, card.totalBytes)
                if (status == DownloadStatusTell.IsDone) {
                    downloadButton.setProgress(card.currentBytes, card.totalBytes)
                    downloadButton.applyMetaData(card.child.id, card.currentBytes, card.totalBytes)
                    downloadButton.doSetProgress = false
                    downloadButton.progressBar.progressDrawable =
                        downloadButton.getDrawableFromStatus(status)
                            ?.let { ContextCompat.getDrawable(ctx, it) }
                    downloadHeaderInfo.text = formattedSize
                } else {
                    val drawable = downloadButton.getDrawableFromStatus(status)?.let {
                        ContextCompat.getDrawable(ctx, it)
                    }
                    downloadButton.statusView.setImageDrawable(drawable)
                    downloadButton.progressBar.progressDrawable =
                        ContextCompat.getDrawable(ctx, downloadButton.progressDrawable)
                    downloadHeaderInfo.text = formattedSize
                }
                downloadHeaderInfo.isVisible = true
                downloadButton.setDefaultClickListener(card.child, downloadHeaderInfo, onItemClickEvent)
                downloadButton.isVisible = !isMultiDeleteState
                bindDurationAndMenu(
                    downloadItemDuration, downloadItemMenu, downloadButton,
                    card.child.id, card.data.url,
                    showMenu = status == DownloadStatusTell.IsDone
                )

                val clickAction = {
                    if (isMultiDeleteState) {
                        toggleIsChecked(deleteCheckbox, data.id)
                    } else {
                        onItemClickEvent.invoke(DownloadClickEvent(DOWNLOAD_ACTION_PLAY_FILE, card.child))
                    }
                }
                episodeHolder.setOnClickListener { clickAction() }
                downloadHeaderPoster.setOnClickListener { clickAction() }
            } else {
                downloadButton.resetViewData()
                downloadButton.isVisible = false
                downloadItemMenu.isVisible = false
                downloadItemDuration.isVisible = false
                downloadHeaderEpisodeProgress.isVisible = false
                downloadHeaderGotoChild.isVisible = !isMultiDeleteState
                downloadHeaderInfo.isVisible = true
                downloadHeaderInfo.text = "${card.totalDownloads} · $formattedSize"

                val clickAction = {
                    if (isMultiDeleteState) {
                        toggleIsChecked(deleteCheckbox, data.id)
                    } else {
                        onHeaderClickEvent.invoke(DownloadHeaderClickEvent(DOWNLOAD_ACTION_GO_TO_CHILD, data))
                    }
                }
                episodeHolder.setOnClickListener { clickAction() }
                downloadHeaderPoster.setOnClickListener { clickAction() }
            }

            if (isMultiDeleteState) {
                deleteCheckbox.setOnCheckedChangeListener { _, isChecked ->
                    onItemSelectionChanged.invoke(data.id, isChecked)
                }
            } else deleteCheckbox.setOnCheckedChangeListener(null)

            deleteCheckbox.apply {
                isVisible = isMultiDeleteState
                isChecked = card.isSelected
            }
        }
    }

    override fun onCreateCustomContent(parent: ViewGroup, viewType: Int): ViewHolderState<Any> {
        val inflater = LayoutInflater.from(parent.context)
        val binding = when (viewType) {
            VIEW_TYPE_HEADER -> DownloadHeaderEpisodeBinding.inflate(inflater, parent, false)
            VIEW_TYPE_HEADER_GRID -> DownloadHeaderGridBinding.inflate(inflater, parent, false)
            VIEW_TYPE_CHILD -> DownloadChildEpisodeBinding.inflate(inflater, parent, false)
            else -> throw IllegalArgumentException("Invalid view type")
        }
        return ViewHolderState(binding)
    }

    override fun onBindContent(
        holder: ViewHolderState<Any>,
        item: VisualDownloadCached,
        position: Int
    ) {
        when (val binding = holder.view) {
            is DownloadHeaderEpisodeBinding -> bindHeader(
                binding,
                item as? VisualDownloadCached.Header
            )

            is DownloadHeaderGridBinding -> bindHeaderGrid(
                binding,
                item as? VisualDownloadCached.Header
            )

            is DownloadChildEpisodeBinding -> bindChild(
                binding,
                item as? VisualDownloadCached.Child
            )
        }
    }

    override fun customContentViewType(item: VisualDownloadCached): Int {
        return when (item) {
            is VisualDownloadCached.Child -> VIEW_TYPE_CHILD
            is VisualDownloadCached.Header -> if (gridColumns >= 2) VIEW_TYPE_HEADER_GRID else VIEW_TYPE_HEADER
        }
    }

    override fun onBindViewHolder(
        holder: ViewHolderState<Any>,
        position: Int,
        payloads: MutableList<Any>
    ) {
        if (payloads.isEmpty()) {
            super.onBindViewHolder(holder, position, payloads)
            return
        }
        val item = getItemOrNull(position) ?: return
        val binding = holder.view
        if (payloads.any { it == PAYLOAD_MULTI_DELETE }) {
            val cb = when (binding) {
                is DownloadHeaderEpisodeBinding -> binding.deleteCheckbox
                is DownloadHeaderGridBinding -> binding.deleteCheckbox
                is DownloadChildEpisodeBinding -> binding.deleteCheckbox
                else -> null
            }
            cb?.apply {
                setOnCheckedChangeListener(null)
                isVisible = isMultiDeleteState
                isChecked = item.isSelected
                if (isMultiDeleteState) {
                    setOnCheckedChangeListener { _, isChecked ->
                        onItemSelectionChanged.invoke(item.data.id, isChecked)
                    }
                }
            }
            if (payloads.all { it == PAYLOAD_MULTI_DELETE }) return
        }
        super.onBindViewHolder(holder, position, payloads)
    }

    fun setIsMultiDeleteState(value: Boolean) {
        if (isMultiDeleteState == value) return
        isMultiDeleteState = value
        if (itemCount > 0) {
            notifyItemRangeChanged(0, itemCount, PAYLOAD_MULTI_DELETE)
        }
    }

    private fun toggleIsChecked(checkbox: CheckBox, itemId: Int) {
        val isChecked = !checkbox.isChecked
        checkbox.isChecked = isChecked
        onItemSelectionChanged.invoke(itemId, isChecked)
    }

    class DiffCallback : DiffUtil.ItemCallback<VisualDownloadCached>() {
        override fun areItemsTheSame(
            oldItem: VisualDownloadCached,
            newItem: VisualDownloadCached
        ): Boolean {
            return oldItem.data.id == newItem.data.id
        }

        override fun areContentsTheSame(
            oldItem: VisualDownloadCached,
            newItem: VisualDownloadCached
        ): Boolean {
            return oldItem == newItem
        }

        override fun getChangePayload(
            oldItem: VisualDownloadCached,
            newItem: VisualDownloadCached
        ): Any? {
            if (oldItem.isSelected != newItem.isSelected) return PAYLOAD_MULTI_DELETE
            if (oldItem.currentBytes != newItem.currentBytes || oldItem.totalBytes != newItem.totalBytes) {
                return PAYLOAD_PROGRESS
            }
            return null
        }
    }
}