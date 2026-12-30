package com.lagradost.cloudstream3.ui.stats

import android.content.Context
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKeys
import com.lagradost.cloudstream3.ui.WatchType
import com.lagradost.cloudstream3.ui.history.WatchHistoryLog
import com.lagradost.cloudstream3.utils.DOWNLOAD_EPISODE_CACHE
import com.lagradost.cloudstream3.utils.DataStore.getKey as prefGetKey
import com.lagradost.cloudstream3.utils.DataStore.getKeys as prefKeys
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.VIDEO_POS_DUR
import com.lagradost.cloudstream3.utils.DataStoreHelper.PosDur
import com.lagradost.cloudstream3.utils.PlusSettings
import com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager.getDownloadFileInfo
import com.lagradost.cloudstream3.utils.downloader.DownloadObjects
import java.util.Calendar

data class SourceCount(val name: String, val count: Int)

data class Statistics(
    val library: List<Pair<WatchType, Int>>,
    val libraryTotal: Int,
    val downloadedFiles: Int,
    val downloadBytes: Long,
    val watchTimeMs: Long,
    val shortsWatched: Int,
    val longsWatched: Int,
    val watchedToday: Int,
    val watchedWeek: Int,
    val topSources: List<SourceCount>,
    val incognito: Boolean,
    val insights: StatisticsInsights = StatisticsInsights(),
)

/** Reads what the app already stored. Nothing is written. */
object StatisticsLoader {
    @Volatile
    var cached: Statistics? = null
        private set

    fun invalidateCache() {
        cached = null
    }

    private val libraryOrder = listOf(
        WatchType.WATCHING,
        WatchType.PLANTOWATCH,
        WatchType.COMPLETED,
        WatchType.ONHOLD,
        WatchType.DROPPED,
        WatchType.IMPORTED,
        WatchType.HIDDEN,
    )

    fun load(context: Context): Statistics {
        val libraryCounts = HashMap<WatchType, Int>()
        for (id in DataStoreHelper.getAllWatchStateIds().orEmpty()) {
            val type = DataStoreHelper.getResultWatchState(id)
            if (type == WatchType.NONE) continue
            libraryCounts[type] = (libraryCounts[type] ?: 0) + 1
        }
        val library = libraryOrder.mapNotNull { type ->
            val count = libraryCounts[type] ?: return@mapNotNull null
            if (count == 0) null else type to count
        }

        var downloaded = 0
        var bytes = 0L
        val episodes = context.prefKeys(DOWNLOAD_EPISODE_CACHE)
            .mapNotNull { context.prefGetKey<DownloadObjects.DownloadEpisodeCached>(it) }
            .distinctBy { it.id }
        for (episode in episodes) {
            val info = getDownloadFileInfo(context, episode.id) ?: continue
            if (info.fileLength <= 1L) continue
            downloaded++
            bytes += info.fileLength
        }

        val account = DataStoreHelper.currentAccount
        var positions = 0L
        for (key in getKeys("$account/${VIDEO_POS_DUR}").orEmpty()) {
            val pos = getKey<PosDur>(key) ?: continue
            if (pos.position > 0L) positions += pos.position
        }

        val shorts = WatchHistoryLog.shorts()
        val longs = WatchHistoryLog.longs()
        val shortsTime = shorts.sumOf { it.positionMs.coerceAtLeast(0L) }

        val startToday = startOfDay()
        val startWeek = startOfWeek()
        val timed = (shorts + longs).filter { it.time > 0L }
        val today = timed.count { it.time >= startToday }
        val week = timed.count { it.time >= startWeek }

        val sources = (shorts + longs)
            .groupingBy { it.card.apiName }
            .eachCount()
            .entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .take(20)
            .map { SourceCount(it.key, it.value) }

        return Statistics(
            library = library,
            libraryTotal = library.sumOf { it.second },
            downloadedFiles = downloaded,
            downloadBytes = bytes,
            watchTimeMs = positions + shortsTime,
            shortsWatched = shorts.size,
            longsWatched = longs.size,
            watchedToday = today,
            watchedWeek = week,
            topSources = sources,
            incognito = PlusSettings.incognito,
            insights = StatisticsInsightsLoader.load(shorts, longs),
        ).also { cached = it }
    }

    private fun startOfDay(): Long = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    private fun startOfWeek(): Long = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
        val first = firstDayOfWeek
        while (get(Calendar.DAY_OF_WEEK) != first) add(Calendar.DAY_OF_MONTH, -1)
    }.timeInMillis
}
