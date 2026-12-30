
package com.lagradost.cloudstream3.ui.stats

import com.lagradost.cloudstream3.ui.history.HistoryEntry
import com.lagradost.cloudstream3.ui.result.getLoadResponseIdFromUrl
import com.lagradost.cloudstream3.ui.search.SearchFilterEngine
import com.lagradost.cloudstream3.ui.shorts.LikedVideos
import com.lagradost.cloudstream3.utils.DataStoreHelper
import java.util.Calendar

data class ActivityDay(val time: Long, val count: Int)

data class StatisticsInsights(
    val tags: List<SourceCount> = emptyList(),
    val likedTags: List<SourceCount> = emptyList(),
    val authors: List<SourceCount> = emptyList(),
    val averageLengthMs: Long? = null,
    val medianLengthMs: Long? = null,
    val knownLengths: Int = 0,
    val lengths: List<Int> = List(5) { 0 },
    val unknownLengths: Int = 0,
    /** 0 morning, 1 afternoon, 2 evening, 3 night */
    val busiestPeriod: Int? = null,
    val busiestWeekday: Int? = null,
    val days: List<ActivityDay> = emptyList(),
    val streak: Int = 0,
    val longestStreak: Int = 0,
    val activeDays: Int = 0,
    val busiestDayCount: Int = 0,
    val shorts: Int = 0,
    val longs: Int = 0,
    val liked: Int = 0,
)

internal object StatisticsInsightsLoader {
    private class Rank {
        private val counts = HashMap<String, Int>()
        private val labels = LinkedHashMap<String, String>()

        fun add(values: List<String>, normalize: (String) -> String = { it.trim().lowercase(java.util.Locale.ROOT) }) {
            val seen = HashSet<String>()
            for (value in values) {
                val clean = value.trim()
                if (clean.isEmpty()) continue
                val key = normalize(clean)
                if (key.isEmpty() || !seen.add(key)) continue
                counts[key] = (counts[key] ?: 0) + 1
                if (key !in labels) labels[key] = clean
            }
        }

        fun top(limit: Int): List<SourceCount> = counts.entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .take(limit)
            .map { SourceCount(labels.getValue(it.key), it.value) }
    }

    private fun day(time: Long): Calendar = Calendar.getInstance().apply {
        timeInMillis = time
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }

    private fun dayKey(calendar: Calendar): Int =
        calendar.get(Calendar.YEAR) * 1000 + calendar.get(Calendar.DAY_OF_YEAR)

    private fun dayKey(time: Long) = dayKey(day(time))

    fun load(shorts: List<HistoryEntry>, longs: List<HistoryEntry>): StatisticsInsights {
        val watched = (shorts + longs).distinctBy { WatchMetadata.key(it.card) }
        val liked = LikedVideos.all().distinctBy { WatchMetadata.key(it.apiName, it.url) }
        val watchedMetadata = LinkedHashMap<String, List<String>>()
        val likedOnly = LinkedHashMap<String, List<String>>()
        val likedTags = Rank()
        val authors = Rank()
        val durations = ArrayList<Long>()
        val buckets = IntArray(5)
        var unknown = 0

        for (entry in watched) {
            val card = entry.card
            var data = WatchMetadata.available(card)
            if (data.durationMs <= 0L) {
                val id = getLoadResponseIdFromUrl(card.url, card.apiName)
                val resume = DataStoreHelper.getLastWatched(id)
                val pos = DataStoreHelper.getViewPos(resume?.episodeId ?: id)
                    ?: DataStoreHelper.getViewPos(id)
                if (pos != null && pos.duration > 0L) data = data.copy(durationMs = pos.duration)
            }
            watchedMetadata[WatchMetadata.key(card)] = data.tags
            data.author?.let { authors.add(listOf(it)) }
            val duration = data.durationMs
            if (duration <= 0L) {
                unknown++
            } else {
                durations += duration
                val seconds = duration / 1000L
                val bucket = when {
                    seconds < 60 -> 0
                    seconds < 300 -> 1
                    seconds < 1200 -> 2
                    seconds < 3600 -> 3
                    else -> 4
                }
                buckets[bucket]++
            }
        }
        val watchedTags = watchedMetadata
        for (item in liked) {
            val key = WatchMetadata.key(item.apiName, item.url)
            val data = WatchMetadata.available(item.apiName, item.url)
            likedTags.add(data.tags) { SearchFilterEngine.normalizeGenre(it) }
            likedOnly[key] = data.tags
        }
        // Each video counts once per tag, even if it was both watched and liked.
        val combinedTags = Rank()
        val allKeys = LinkedHashSet(watchedTags.keys + likedOnly.keys)
        for (key in allKeys) {
            combinedTags.add(watchedTags[key].orEmpty() + likedOnly[key].orEmpty()) {
                SearchFilterEngine.normalizeGenre(it)
            }
        }

        val periods = IntArray(4)
        val weekdays = IntArray(8)
        val perDay = HashMap<Int, Int>()
        val calendar = Calendar.getInstance()
        val now = System.currentTimeMillis()
        for (entry in shorts + longs) {
            if (entry.time <= 0L || entry.time > now) continue
            calendar.timeInMillis = entry.time
            val hour = calendar.get(Calendar.HOUR_OF_DAY)
            val period = when (hour) {
                in 6..11 -> 0
                in 12..17 -> 1
                in 18..23 -> 2
                else -> 3
            }
            periods[period]++
            weekdays[calendar.get(Calendar.DAY_OF_WEEK)]++
            val key = dayKey(calendar)
            perDay[key] = (perDay[key] ?: 0) + 1
        }

        val days = (6 downTo 0).map { ago ->
            val date = day(now)
            date.add(Calendar.DAY_OF_YEAR, -ago)
            ActivityDay(date.timeInMillis, perDay[dayKey(date)] ?: 0)
        }

        val cursor = day(now)
        // A streak continues through today even if nothing has been watched yet today.
        if ((perDay[dayKey(cursor)] ?: 0) == 0) cursor.add(Calendar.DAY_OF_YEAR, -1)
        var streak = 0
        while ((perDay[dayKey(cursor)] ?: 0) > 0) {
            streak++
            cursor.add(Calendar.DAY_OF_YEAR, -1)
        }

        var longest = 0
        val starts = (shorts + longs).map { it.time }.filter { it > 0L && it <= now }
        if (starts.isNotEmpty()) {
            val sortedDays = linkedMapOf<Int, Long>()
            for (time in starts.sorted()) sortedDays.putIfAbsent(dayKey(time), time)
            var run = 0
            for ((_, time) in sortedDays) {
                val previous = day(time).apply { add(Calendar.DAY_OF_YEAR, -1) }
                run = if ((perDay[dayKey(previous)] ?: 0) > 0) run + 1 else 1
                if (run > longest) longest = run
            }
        }

        durations.sort()
        val median = if (durations.isEmpty()) null else {
            val middle = durations.size / 2
            if (durations.size % 2 == 1) durations[middle]
            else (durations[middle - 1] + durations[middle]) / 2
        }
        val period = periods.indices.maxByOrNull { periods[it] }?.takeIf { periods[it] > 0 }
        val weekday = (1..7).maxByOrNull { weekdays[it] }?.takeIf { weekdays[it] > 0 }

        return StatisticsInsights(
            tags = combinedTags.top(12),
            likedTags = likedTags.top(12),
            authors = authors.top(5),
            averageLengthMs = if (durations.isEmpty()) null else durations.sum() / durations.size,
            medianLengthMs = median,
            knownLengths = durations.size,
            lengths = buckets.toList(),
            unknownLengths = unknown,
            busiestPeriod = period,
            busiestWeekday = weekday,
            days = days,
            streak = streak,
            longestStreak = longest,
            activeDays = perDay.size,
            busiestDayCount = perDay.values.maxOrNull() ?: 0,
            shorts = shorts.size,
            longs = longs.size,
            liked = liked.size,
        )
    }
}
