package com.lagradost.cloudstream3.ui.download.button

import android.annotation.SuppressLint
import android.content.Context
import android.os.Looper
import android.util.AttributeSet
import android.view.View
import android.widget.TextView
import androidx.core.view.isVisible
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.ui.download.DownloadClickEvent
import com.lagradost.cloudstream3.utils.downloader.DownloadObjects

class DownloadButton(context: Context, attributeSet: AttributeSet) :
    PieFetchButton(context, attributeSet) {

    private var mainText: TextView? = null

    // Only the compact icon in the top bar of the video page has this view
    private val compactPercentage: TextView? = findViewById(R.id.download_top_percentage)
    private var compactStatus: DownloadStatusTell? = null

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        progressText = findViewById(R.id.result_movie_download_text_precentage)
        mainText = findViewById(R.id.result_movie_download_text)
        // Showing the compact icon again (after it was hidden) keeps its current state
        setStatus(if (compactPercentage != null) compactStatus else null)
    }

    override fun setStatus(status: DownloadStatusTell?) {
        mainText?.post {
            val txt = when (status) {
                DownloadStatusTell.IsPaused -> R.string.download_paused
                DownloadStatusTell.IsDownloading -> R.string.downloading
                DownloadStatusTell.IsDone -> R.string.downloaded
                else -> R.string.download
            }
            mainText?.setText(txt)
        }
        super.setStatus(status)
        if (compactPercentage != null) {
            if (Looper.getMainLooper().isCurrentThread) {
                compactStatus = status
                refreshCompact()
            } else {
                compactPercentage.post {
                    compactStatus = status
                    refreshCompact()
                }
            }
        }
    }

    override fun setProgress(downloadedBytes: Long, totalBytes: Long) {
        super.setProgress(downloadedBytes, totalBytes)
        if (compactPercentage != null) {
            compactPercentage.post { refreshCompact() }
        }
    }

    override fun setDefaultClickListener(
        card: DownloadObjects.DownloadEpisodeCached,
        textView: TextView?,
        callback: (DownloadClickEvent) -> Unit
    ) {
        this.setDefaultClickListener(
            this.findViewById<View>(R.id.download_movie_button),
            textView,
            card,
            callback
        )
        if (compactPercentage != null) post { refreshCompact() }
    }

    override fun resetView() {
        super.resetView()
        if (compactPercentage != null) refreshCompact()
    }

    @SuppressLint("SetTextI18n")
    private fun refreshCompact() {
        val percentage = compactPercentage ?: return
        val total = currentMetaData.totalLength
        val done = currentMetaData.downloadedLength
        val value = if (total > 0 && done > 0) (done * 100L / (total + 1L)).coerceIn(0, 100).toInt() else 0
        val show = !isZeroBytes && done > 0 && value > 0 &&
                (compactStatus == null || compactStatus == DownloadStatusTell.IsDownloading ||
                        compactStatus == DownloadStatusTell.IsPaused)
        percentage.isVisible = show
        if (show) percentage.text = "$value%"

        val label = when (compactStatus) {
            DownloadStatusTell.IsPaused -> R.string.download_paused
            DownloadStatusTell.IsDownloading -> R.string.downloading
            DownloadStatusTell.IsDone -> R.string.downloaded
            else -> R.string.download
        }
        val description = context.getString(label) + if (show) " $value%" else ""
        findViewById<View>(R.id.download_movie_button)?.contentDescription = description
    }


    @SuppressLint("SetTextI18n")
    override fun updateViewOnDownload(metadata: DownloadMetadata) {
        super.updateViewOnDownload(metadata)

        val isVis = metadata.progressPercentage > 0
        progressText?.isVisible = isVis
        if (isVis)
            progressText?.text = "${metadata.progressPercentage}%"
    }
}