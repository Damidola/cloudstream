package com.lagradost.cloudstream3.ui

import com.lagradost.cloudstream3.utils.CoverMemory.compactCover

import android.annotation.SuppressLint
import android.app.Activity
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.databinding.HiddenVideoItemBinding
import com.lagradost.cloudstream3.databinding.HiddenVideosBinding
import com.lagradost.cloudstream3.ui.search.siteTitle
import com.lagradost.cloudstream3.utils.AppContextUtils.loadSearchResult
import com.lagradost.cloudstream3.utils.ImageLoader.loadImage
import com.lagradost.cloudstream3.utils.UIHelper.clipboardHelper
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe
import com.lagradost.cloudstream3.utils.txt

/** The videos that are never shown, to get them back */
class HiddenVideosDialog(private val activity: Activity) {
    private val binding = HiddenVideosBinding.inflate(LayoutInflater.from(activity))
    private val videos = ArrayList(HiddenVideos.all())

    private class Holder(val item: HiddenVideoItemBinding) : RecyclerView.ViewHolder(item.root)

    private val adapter: RecyclerView.Adapter<Holder> = object : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = videos.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(
            HiddenVideoItemBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        )

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val video = videos[position]
            holder.item.apply {
                hiddenTitle.text = video.name
                hiddenSite.text = siteTitle(video.apiName)
                hiddenImage.loadImage(video.posterUrl, video.posterHeaders) { compactCover(hiddenImage) }
                root.setOnClickListener {
                    onClose()
                    activity.loadSearchResult(video)
                }
                root.setOnLongClickListener {
                    val url = video.url
                    if (url.isBlank()) return@setOnLongClickListener false
                    clipboardHelper(txt(R.string.result_copy_link), url)
                    true
                }
                hiddenRestore.setOnClickListener {
                    val index = holder.bindingAdapterPosition
                    val id = videos.getOrNull(index)?.id ?: return@setOnClickListener
                    videos.removeAt(index)
                    notifyItemRemoved(index)
                    HiddenVideos.restore(listOf(id))
                    update()
                }
            }
        }
    }

    private var onClose: () -> Unit = {}

    private fun update() {
        binding.hiddenEmpty.isVisible = videos.isEmpty()
        binding.hiddenAll.isVisible = videos.isNotEmpty()
    }

    private fun ask(message: String, @StringRes yes: Int, onYes: () -> Unit) {
        AlertDialog.Builder(activity, R.style.AlertDialogCustom)
            .setTitle(R.string.hidden_restore_all).setMessage(message)
            .setPositiveButton(yes) { _, _ -> onYes() }
            .setNegativeButton(R.string.cancel, null).show()
    }

    @SuppressLint("NotifyDataSetChanged")
    private fun restoreAll() {
        HiddenVideos.restore(videos.mapNotNull { it.id })
        videos.clear()
        adapter.notifyDataSetChanged()
        update()
    }

    fun show() {
        val dialog = fullScreenDialog(activity, binding.root)
        onClose = { dialog.dismissSafe() }
        binding.screenBack.setOnClickListener { dialog.dismissSafe() }
        binding.hiddenList.layoutManager = LinearLayoutManager(activity)
        binding.hiddenList.adapter = adapter
        binding.hiddenAll.setOnClickListener {
            ask(activity.getString(R.string.hidden_ask, videos.size), R.string.hidden_restore) {
                // Hiding all of them again would take very long
                ask(activity.getString(R.string.hidden_ask_again), R.string.hidden_restore_all) {
                    restoreAll()
                }
            }
        }
        update()
        dialog.show()
    }
}
