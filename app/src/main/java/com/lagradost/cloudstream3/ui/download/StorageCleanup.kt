package com.lagradost.cloudstream3.ui.download

import android.content.Context
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKeys
import com.lagradost.cloudstream3.CloudStreamApp.Companion.removeKey
import com.lagradost.cloudstream3.ui.WatchType
import com.lagradost.cloudstream3.utils.DOWNLOAD_EPISODE_CACHE
import com.lagradost.cloudstream3.utils.DOWNLOAD_HEADER_CACHE
import com.lagradost.cloudstream3.utils.DataStore.getFolderName
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.downloader.DownloadObjects
import com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Scans and cleans broken (missing/0-byte) and duplicate entries across Downloads and Library */
object StorageCleanup {
    data class ScanResult(
        val brokenDownloadIds: List<Int>,
        val brokenDownloadHeaderIds: List<Int>,
        val duplicateDownloadIds: List<Int>,
        val brokenBookmarkIds: List<Int>,
        val duplicateBookmarkIds: List<Int>,
    ) {
        val brokenCount: Int
            get() = brokenDownloadIds.size + brokenDownloadHeaderIds.size + brokenBookmarkIds.size
        val duplicateCount: Int
            get() = duplicateDownloadIds.size + duplicateBookmarkIds.size
        val totalCount: Int
            get() = brokenCount + duplicateCount
    }

    private val WS_REGEX = Regex("\\s+")

    private fun normalizeUrl(raw: String): String = raw.trim().lowercase()
        .removePrefix("https://").removePrefix("http://")
        .removePrefix("www.").removePrefix("m.")
        .trimEnd('/')

    private fun normalizeTitle(raw: String): String = raw.trim().lowercase()
        .replace(WS_REGEX, " ")

    fun scan(context: Context): ScanResult {
        val brokenEpIds = ArrayList<Int>()
        val validParentBytes = HashMap<Int, Long>()
        val episodes = getKeys(DOWNLOAD_EPISODE_CACHE).orEmpty()
            .mapNotNull { getKey<DownloadObjects.DownloadEpisodeCached>(it) }
            .distinctBy { it.id }

        for (ep in episodes) {
            val info = VideoDownloadManager.getDownloadFileInfo(context, ep.id)
            if (info == null || info.fileLength <= 0L) {
                brokenEpIds.add(ep.id)
            } else {
                validParentBytes[ep.parentId] = (validParentBytes[ep.parentId] ?: 0L) + info.fileLength
            }
        }

        val headers = getKeys(DOWNLOAD_HEADER_CACHE).orEmpty()
            .mapNotNull { getKey<DownloadObjects.DownloadHeaderCached>(it) }
            .distinctBy { it.id }

        val brokenHeaderIds = ArrayList<Int>()
        val validHeaders = ArrayList<DownloadObjects.DownloadHeaderCached>()
        for (h in headers) {
            if ((validParentBytes[h.id] ?: 0L) <= 0L) {
                brokenHeaderIds.add(h.id)
            } else {
                validHeaders.add(h)
            }
        }

        val dupDownloadIds = ArrayList<Int>()
        validHeaders
            .groupBy { normalizeTitle(it.name) }
            .filter { (key, group) -> key.isNotEmpty() && group.size >= 2 }
            .values
            .forEach { group ->
                val sorted = group.sortedWith(
                    compareByDescending<DownloadObjects.DownloadHeaderCached> { validParentBytes[it.id] ?: 0L }
                        .thenByDescending { it.cacheTime }
                )
                for (dup in sorted.drop(1)) dupDownloadIds.add(dup.id)
            }

        val brokenBmIds = ArrayList<Int>()
        val dupBmIds = ArrayList<Int>()
        val validBookmarks = ArrayList<Pair<Int, DataStoreHelper.BookmarkedData>>()
        val watchIds = DataStoreHelper.getAllWatchStateIds().orEmpty()
        for (id in watchIds) {
            val bm = DataStoreHelper.getBookmarkedData(id)
            if (bm == null || bm.name.isBlank() || bm.url.isBlank()) {
                brokenBmIds.add(id)
            } else {
                validBookmarks.add(id to bm)
            }
        }
        validBookmarks
            .groupBy { normalizeUrl(it.second.url) }
            .filter { (key, group) -> key.isNotEmpty() && group.size >= 2 }
            .values
            .forEach { group ->
                val sorted = group.sortedByDescending { it.second.latestUpdatedTime }
                for ((dupId, _) in sorted.drop(1)) dupBmIds.add(dupId)
            }

        return ScanResult(
            brokenDownloadIds = brokenEpIds,
            brokenDownloadHeaderIds = brokenHeaderIds,
            duplicateDownloadIds = dupDownloadIds,
            brokenBookmarkIds = brokenBmIds,
            duplicateBookmarkIds = dupBmIds,
        )
    }

    fun clean(context: Context, scan: ScanResult): Int {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        var cleaned = 0
        if (scan.brokenDownloadIds.isNotEmpty()) {
            runCatching {
                VideoDownloadManager.deleteFilesAndUpdateSettings(context, scan.brokenDownloadIds.toSet(), scope)
                cleaned += scan.brokenDownloadIds.size
            }
        }
        for (headerId in scan.brokenDownloadHeaderIds) {
            runCatching {
                removeKey(DOWNLOAD_HEADER_CACHE, headerId.toString())
                cleaned++
            }
        }
        for (dupHeaderId in scan.duplicateDownloadIds) {
            runCatching {
                val epKeys = getKeys(getFolderName(DOWNLOAD_EPISODE_CACHE, dupHeaderId.toString())).orEmpty()
                val epIds = epKeys.mapNotNull { getKey<DownloadObjects.DownloadEpisodeCached>(it)?.id }
                if (epIds.isNotEmpty()) {
                    VideoDownloadManager.deleteFilesAndUpdateSettings(context, epIds.toSet(), scope)
                }
                removeKey(DOWNLOAD_HEADER_CACHE, dupHeaderId.toString())
                cleaned++
            }
        }
        for (bmId in scan.brokenBookmarkIds + scan.duplicateBookmarkIds) {
            runCatching {
                DataStoreHelper.setResultWatchState(bmId, WatchType.NONE.internalId)
                cleaned++
            }
        }
        return cleaned
    }
}
