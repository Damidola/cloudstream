
package com.lagradost.cloudstream3.ui.stats

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lagradost.cloudstream3.R
import androidx.compose.ui.res.stringResource
import java.text.DateFormatSymbols
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@Composable
internal fun StatisticsHabits(data: StatisticsInsights) {
    val foreground = MaterialTheme.colorScheme.onBackground
    Section(stringResource(R.string.statistics_last_seven)) {
        val max = (data.days.maxOfOrNull { it.count } ?: 0).coerceAtLeast(1)
        val locale = LocalLocale()
        val format = SimpleDateFormat("EEE", locale)
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.Bottom
        ) {
            data.days.forEachIndexed { index, day ->
                Column(
                    modifier = Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        day.count.toString(),
                        color = foreground.copy(alpha = 0.75f),
                        fontSize = 11.sp,
                        maxLines = 1
                    )
                    Box(
                        modifier = Modifier.fillMaxWidth().height(76.dp),
                        contentAlignment = Alignment.BottomCenter
                    ) {
                        Box(
                            Modifier.fillMaxWidth(0.65f)
                                .height(if (day.count == 0) 3.dp else (76f * day.count / max).coerceAtLeast(4f).dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(
                                    if (day.count == 0) foreground.copy(alpha = 0.1f)
                                    else MaterialTheme.colorScheme.primary.copy(
                                        alpha = if (index == data.days.lastIndex) 1f else 0.7f
                                    )
                                )
                        )
                    }
                    Text(
                        format.format(Date(day.time)),
                        color = foreground.copy(alpha = 0.7f),
                        fontSize = 11.sp,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        modifier = Modifier.padding(top = 5.dp)
                    )
                }
            }
        }
        StatRow(stringResource(R.string.statistics_streak), data.streak.toString())
        StatRow(stringResource(R.string.statistics_longest_streak), data.longestStreak.toString())
        if (data.activeDays > 0) {
            data.busiestPeriod?.let { period ->
                val labels = listOf(
                    R.string.statistics_morning, R.string.statistics_afternoon,
                    R.string.statistics_evening, R.string.statistics_night
                )
                StatRow(stringResource(R.string.statistics_busiest_time), stringResource(labels[period]))
            }
            data.busiestWeekday?.let { weekday ->
                val name = DateFormatSymbols(locale).weekdays.getOrNull(weekday).orEmpty()
                    .replaceFirstChar { if (it.isLowerCase()) it.titlecase(locale) else it.toString() }
                StatRow(stringResource(R.string.statistics_busiest_weekday), name)
            }
            StatRow(stringResource(R.string.statistics_active_days), data.activeDays.toString())
            StatRow(stringResource(R.string.statistics_best_day), data.busiestDayCount.toString())
        } else {
            Note(stringResource(R.string.statistics_clock_unknown))
        }
    }

    val total = data.shorts + data.longs
    if (total > 0) {
        Section(stringResource(R.string.statistics_mix)) {
            val shortPercent = (data.shorts * 100f / total).roundToInt()
            val longPercent = 100 - shortPercent
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)
                    .height(10.dp).clip(RoundedCornerShape(5.dp))
                    .background(MaterialTheme.colorScheme.tertiary)
            ) {
                if (data.shorts > 0) {
                    Box(
                        Modifier.fillMaxWidth(data.shorts.toFloat() / total).height(10.dp)
                            .background(MaterialTheme.colorScheme.primary)
                    )
                }
            }
            ShareRow(
                stringResource(R.string.history_shorts), data.shorts, shortPercent,
                MaterialTheme.colorScheme.primary
            )
            ShareRow(
                stringResource(R.string.history_longs), data.longs, longPercent,
                MaterialTheme.colorScheme.tertiary
            )
        }
    }
}

@Composable
private fun LocalLocale(): Locale =
    androidx.compose.ui.platform.LocalConfiguration.current.locales[0] ?: Locale.getDefault()

@Composable
private fun ShareRow(label: String, count: Int, percent: Int, color: androidx.compose.ui.graphics.Color) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.width(9.dp).height(9.dp).clip(RoundedCornerShape(5.dp)).background(color))
        Text(
            label,
            color = MaterialTheme.colorScheme.onBackground,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(start = 8.dp).weight(1f)
        )
        Text(
            stringResource(R.string.statistics_share, count.toString(), percent),
            color = MaterialTheme.colorScheme.onBackground,
            style = MaterialTheme.typography.titleMedium
        )
    }
}

@Composable
internal fun StatisticsPreferences(data: StatisticsInsights) {
    if (data.shorts + data.longs == 0 && data.liked == 0) return
    Section(stringResource(R.string.statistics_favorite_tags)) {
        if (data.tags.isEmpty()) {
            Note(stringResource(R.string.statistics_no_tags))
        } else {
            Note(stringResource(R.string.statistics_tags_note))
            TagChips(data.tags)
        }
    }
    if (data.likedTags.isNotEmpty()) {
        Section(stringResource(R.string.statistics_liked_tags)) {
            TagChips(data.likedTags)
        }
    }

    if (data.shorts + data.longs > 0) {
        Section(stringResource(R.string.statistics_video_length)) {
            if (data.knownLengths == 0) {
                Note(stringResource(R.string.statistics_length_unknown))
            } else {
                StatRow(stringResource(R.string.statistics_average), lengthText(data.averageLengthMs ?: 0L))
                StatRow(stringResource(R.string.statistics_median), lengthText(data.medianLengthMs ?: 0L))
                val labels = listOf(
                    R.string.statistics_under_minute, R.string.statistics_1_5,
                    R.string.statistics_5_20, R.string.statistics_20_60,
                    R.string.statistics_over_hour
                )
                val max = data.lengths.maxOrNull()?.coerceAtLeast(1) ?: 1
                data.lengths.forEachIndexed { index, count ->
                    InsightBar(stringResource(labels[index]), count, max)
                }
            }
            Note(
                stringResource(
                    R.string.statistics_length_coverage,
                    data.knownLengths, data.knownLengths + data.unknownLengths
                )
            )
        }
    }

    if (data.authors.isNotEmpty()) {
        Section(stringResource(R.string.statistics_authors)) {
            val max = data.authors.maxOf { it.count }.coerceAtLeast(1)
            data.authors.forEach { InsightBar(it.name, it.count, max) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TagChips(tags: List<SourceCount>) {
    val foreground = MaterialTheme.colorScheme.onBackground
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        tags.forEach { tag ->
            Text(
                text = buildAnnotatedString {
                    append(tag.name)
                    withStyle(SpanStyle(color = foreground.copy(alpha = 0.55f), fontSize = 11.sp)) {
                        append("  " + tag.count)
                    }
                },
                color = foreground,
                fontSize = 13.sp,
                modifier = Modifier.clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.2f))
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            )
        }
    }
}

@Composable
private fun InsightBar(label: String, count: Int, max: Int) {
    val foreground = MaterialTheme.colorScheme.onBackground
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                label, color = foreground, style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f)
            )
            Text(
                count.toString(), color = foreground, style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(start = 8.dp)
            )
        }
        Box(
            Modifier.padding(top = 4.dp).fillMaxWidth().height(5.dp)
                .clip(RoundedCornerShape(3.dp)).background(foreground.copy(alpha = 0.08f))
        ) {
            Box(
                Modifier.fillMaxWidth(count.toFloat() / max).height(5.dp)
                    .clip(RoundedCornerShape(3.dp)).background(MaterialTheme.colorScheme.primary)
            )
        }
    }
}

@Composable
private fun Note(text: String) {
    Text(
        text,
        color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.65f),
        style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
    )
}

private fun lengthText(ms: Long): String {
    val seconds = (ms / 1000L).coerceAtLeast(0L)
    val h = seconds / 3600
    val m = (seconds % 3600) / 60
    val s = seconds % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    else String.format(Locale.US, "%d:%02d", m, s)
}
