package com.lagradost.cloudstream3.ui

import com.lagradost.cloudstream3.utils.Covers
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.DataStoreHelper
import android.os.Handler
import android.os.Looper
import androidx.recyclerview.widget.DiffUtil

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
    companion object {
        private var cached: List<DataStoreHelper.BookmarkedData>? = null
        private var cachedAccount: String? = null
        private var revision = 0L
        private var cachedListRevision = -1

        fun invalidateCache() {
            cached = null
            cachedAccount = null
            revision++
        }

        private fun remember(account: String, list: List<DataStoreHelper.BookmarkedData>) {
            cached = list.map { it.copy() }
            cachedAccount = account
            cachedListRevision = HiddenVideos.listRevision
            revision++
        }
    }

    private val binding = HiddenVideosBinding.inflate(LayoutInflater.from(activity))
    private val account = DataStoreHelper.currentAccount
    private val videos = ArrayList(initialVideos())
    private var closed = false

    private fun initialVideos(): List<DataStoreHelper.BookmarkedData> {
        val old = cached
        if (old != null && cachedAccount == DataStoreHelper.currentAccount &&
            cachedListRevision == HiddenVideos.listRevision) return old.map { it.copy() }
        val current = HiddenVideos.all()
        remember(DataStoreHelper.currentAccount, current)
        return current
    }

    private class Holder(val item: HiddenVideoItemBinding) : RecyclerView.ViewHolder(item.root)

    private val adapter: RecyclerView.Adapter<Holder> = object : RecyclerView.Adapter<Holder>() {
        init {
            setHasStableIds(true)
        }

        override fun getItemId(position: Int): Long = (videos[position].id ?: videos[position].url.hashCode()).toLong()
        override fun getItemCount() = videos.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(
            HiddenVideoItemBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        )

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val video = videos[position]
            holder.item.apply {
                hiddenTitle.text = video.name
                hiddenSite.text = siteTitle(video.apiName)
                val cover = Covers.of(video, hiddenCoverSize())
                if (cover != null) Covers.showInstantly(hiddenImage, cover) { hiddenImage.setImageDrawable(null) }
                else {
                    hiddenImage.loadImage(null as String?)
                    Covers.reset(hiddenImage)
                    hiddenImage.setImageDrawable(null)
                }
                root.setOnClickListener {
                    if (!com.lagradost.cloudstream3.ui.search.SearchHelper.playOnTap(video, com.lagradost.cloudstream3.utils.PlusSettings.PlayOnTapPlace.HOME, activity)) activity.loadSearchResult(video)
                    binding.root.postDelayed({ if (!closed) onClose() }, 220)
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
                    revision++
                    if (account == DataStoreHelper.currentAccount) remember(account, videos)
                    update()
                }
            }
        }
    }

    private fun hiddenCoverSize(): Pair<Int, Int> {
        val density = activity.resources.displayMetrics.density
        return (96 * density + 0.5f).toInt().coerceAtLeast(1) to
            (60 * density + 0.5f).toInt().coerceAtLeast(1)
    }

    private fun refresh() {
        val start = revision
        ioSafe {
            val next = HiddenVideos.all()
            Handler(Looper.getMainLooper()).post {
                if (closed || start != revision || account != DataStoreHelper.currentAccount) return@post
                val old = videos.toList()
                if (old == next) return@post
                val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
                    override fun getOldListSize() = old.size
                    override fun getNewListSize() = next.size
                    override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                        val a = old[oldItemPosition]
                        val b = next[newItemPosition]
                        return a.id == b.id && a.apiName == b.apiName && a.url == b.url
                    }
                    override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int) =
                        old[oldItemPosition] == next[newItemPosition]
                    override fun getChangePayload(oldItemPosition: Int, newItemPosition: Int): Any = Unit
                })
                videos.clear()
                videos.addAll(next)
                diff.dispatchUpdatesTo(adapter)
                remember(account, next)
                update()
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
        revision++
        if (account == DataStoreHelper.currentAccount) remember(account, videos)
        update()
    }

    fun show() {
        val dialog = fullScreenDialog(activity, binding.root)
        onClose = { dialog.dismissSafe() }
        binding.screenBack.setOnClickListener { dialog.dismissSafe() }
        binding.hiddenList.layoutManager = LinearLayoutManager(activity)
        binding.hiddenList.itemAnimator = null
        binding.hiddenList.setItemViewCacheSize(16)
        binding.hiddenList.adapter = adapter
        dialog.setOnDismissListener { closed = true }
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
        refresh()
    }
}
