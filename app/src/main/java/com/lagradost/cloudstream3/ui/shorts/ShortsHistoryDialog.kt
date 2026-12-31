package com.lagradost.cloudstream3.ui.shorts

import com.lagradost.cloudstream3.utils.CoverMemory.compactCover

import android.annotation.SuppressLint
import android.app.Activity
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.databinding.HiddenVideoItemBinding
import com.lagradost.cloudstream3.databinding.HiddenVideosBinding
import com.lagradost.cloudstream3.ui.HiddenVideos
import com.lagradost.cloudstream3.ui.fullScreenDialog
import com.lagradost.cloudstream3.ui.search.siteTitle
import com.lagradost.cloudstream3.utils.AppContextUtils.loadSearchResult
import com.lagradost.cloudstream3.utils.ImageLoader.loadImage
import com.lagradost.cloudstream3.utils.UIHelper.clipboardHelper
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe
import com.lagradost.cloudstream3.utils.txt

/** What was watched not long ago
 * @param onForget Offers to show the videos in the feed again */
class ShortsHistoryDialog(
    private val activity: Activity, private val history: VideoHistory,
    private val onForget: (() -> Unit)? = null
) {
    private val binding = HiddenVideosBinding.inflate(LayoutInflater.from(activity))
    private val cards = ArrayList(HiddenVideos.filter(history.all()))
    private val dialog = fullScreenDialog(activity, binding.root)

    private class Holder(val item: HiddenVideoItemBinding) : RecyclerView.ViewHolder(item.root)

    private val adapter: RecyclerView.Adapter<Holder> = object : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = cards.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(
            HiddenVideoItemBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        )

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val card = cards[position]
            holder.item.apply {
                hiddenTitle.text = card.name
                hiddenSite.text = siteTitle(card.apiName)
                hiddenImage.loadImage(card.posterUrl, card.posterHeaders) { compactCover(hiddenImage) }
                hiddenRestore.isVisible = false
                root.setOnClickListener {
                    dialog.dismissSafe()
                    if (!com.lagradost.cloudstream3.ui.search.SearchHelper.openShortsCard(card, activity) &&
                        !com.lagradost.cloudstream3.ui.search.SearchHelper.playOnTap(card, com.lagradost.cloudstream3.utils.PlusSettings.PlayOnTapPlace.HISTORY, activity)) activity.loadSearchResult(card)
                }
                root.setOnLongClickListener {
                    val url = card.url
                    if (url.isBlank()) return@setOnLongClickListener false
                    clipboardHelper(txt(R.string.result_copy_link), url)
                    true
                }
            }
        }
    }

    private fun update() {
        binding.hiddenEmpty.isVisible = cards.isEmpty()
    }

    @SuppressLint("NotifyDataSetChanged")
    fun show() {
        binding.screenTitle.setText(
            if (onForget == null) R.string.watch_history else R.string.shorts_history
        )
        binding.hiddenEmpty.setText(
            if (onForget == null) R.string.watch_history_empty else R.string.shorts_history_empty
        )
        binding.hiddenAll.setText(R.string.shorts_history_clear)
        binding.screenBack.setOnClickListener { dialog.dismissSafe() }
        binding.hiddenList.layoutManager = LinearLayoutManager(activity)
        binding.hiddenList.setHasFixedSize(true)
        binding.hiddenList.itemAnimator = null
        binding.hiddenList.adapter = adapter
        binding.hiddenAll.setOnClickListener {
            AlertDialog.Builder(activity, R.style.AlertDialogCustom)
                .setTitle(R.string.shorts_history_clear)
                .apply { if (onForget != null) setMessage(R.string.shorts_forget) }
                .setPositiveButton(R.string.ok) { _, _ ->
                    history.clear()
                    cards.clear()
                    adapter.notifyDataSetChanged()
                    update()
                    onForget?.invoke()
                }
                .setNegativeButton(R.string.cancel, null).show()
        }
        update()
        dialog.show()
    }
}
