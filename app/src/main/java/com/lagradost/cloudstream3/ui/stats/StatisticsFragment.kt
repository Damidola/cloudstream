package com.lagradost.cloudstream3.ui.stats

import com.lagradost.cloudstream3.ui.search.siteTitle
import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import android.os.Bundle
import android.view.View
import androidx.core.view.ViewCompat
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.utils.BaseComposeFragment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class StatisticsFragment : BaseComposeFragment() {
    override val applyInsetsImmediately: Boolean = true
    private val resumeTick = mutableIntStateOf(0)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        ViewCompat.requestApplyInsets(view)
    }

    override fun onResume() {
        super.onResume()
        resumeTick.intValue++
        view?.let { ViewCompat.requestApplyInsets(it) }
    }

    @Composable
    override fun Content() {
        StatisticsScreen(this, resumeTick.intValue)
    }
}

@Composable
private fun StatisticsScreen(fragment: Fragment, tick: Int) {
    val context = LocalContext.current
    var stats by remember {
        mutableStateOf(StatisticsLoader.cached)
    }
    LaunchedEffect(tick) {
        stats = withContext(Dispatchers.IO) { StatisticsLoader.load(context.applicationContext) }
    }
    val foreground = MaterialTheme.colorScheme.onBackground
    Column(Modifier.fillMaxSize()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp)
        ) {
            IconButton(onClick = { fragment.findNavController().popBackStack() }) {
                Icon(
                    painter = painterResource(R.drawable.ic_baseline_arrow_back_24),
                    contentDescription = stringResource(R.string.go_back),
                    tint = foreground
                )
            }
            Text(
                text = stringResource(R.string.statistics_title),
                style = MaterialTheme.typography.titleLarge,
                color = foreground
            )
        }
        val data = stats ?: Statistics(
            library = emptyList(),
            libraryTotal = 0,
            downloadedFiles = 0,
            downloadBytes = 0L,
            watchTimeMs = 0L,
            shortsWatched = 0,
            longsWatched = 0,
            watchedToday = 0,
            watchedWeek = 0,
            topSources = emptyList(),
            incognito = false,
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(start = 12.dp, end = 12.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (data.incognito) {
                Text(
                    text = stringResource(R.string.statistics_incognito),
                    style = MaterialTheme.typography.bodyMedium,
                    color = foreground.copy(alpha = 0.7f),
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                OverviewTile(stringResource(R.string.statistics_watch_time), formatDuration(data.watchTimeMs), Modifier.weight(1f))
                OverviewTile(stringResource(R.string.library), data.libraryTotal.toString(), Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                OverviewTile(stringResource(R.string.history_shorts), data.shortsWatched.toString(), Modifier.weight(1f))
                OverviewTile(stringResource(R.string.history_longs), data.longsWatched.toString(), Modifier.weight(1f))
            }

            StatisticsHabits(data.insights)
            StatisticsPreferences(data.insights)

            Section(stringResource(R.string.statistics_activity)) {
                StatRow(stringResource(R.string.statistics_today), data.watchedToday.toString())
                StatRow(stringResource(R.string.statistics_week), data.watchedWeek.toString())
                StatRow(stringResource(R.string.statistics_shorts_watched), data.shortsWatched.toString())
                StatRow(stringResource(R.string.statistics_longs_watched), data.longsWatched.toString())
            }

            if (data.library.isNotEmpty()) {
                Section(stringResource(R.string.library)) {
                    StatRow(stringResource(R.string.statistics_total), data.libraryTotal.toString())
                    data.library.forEach { (type, count) ->
                        StatRow(stringResource(type.stringRes), count.toString())
                    }
                }
            }

            Section(stringResource(R.string.title_downloads)) {
                StatRow(stringResource(R.string.statistics_downloaded_files), data.downloadedFiles.toString())
                if (data.downloadedFiles > 0) {
                    StatRow(
                        stringResource(R.string.statistics_download_size),
                        Formatter.formatFileSize(context, data.downloadBytes)
                    )
                }
            }

            if (data.topSources.isNotEmpty()) {
                Section(stringResource(R.string.statistics_top_sources)) {
                    val max = data.topSources.maxOf { it.count }.coerceAtLeast(1)
                    data.topSources.forEach { source ->
                        SourceRow(source, max)
                    }
                }
            }
        }
    }
}

@Composable
private fun OverviewTile(label: String, value: String, modifier: Modifier) {
    val foreground = MaterialTheme.colorScheme.onBackground
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier = modifier
            .clip(shape)
            .background(foreground.copy(alpha = 0.06f))
            .border(1.dp, foreground.copy(alpha = 0.06f), shape)
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        Text(
            text = value,
            style = MaterialTheme.typography.headlineSmall,
            color = foreground,
            maxLines = 2
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = foreground.copy(alpha = 0.65f),
            maxLines = 2
        )
    }
}

@Composable
internal fun Section(title: String, content: @Composable () -> Unit) {
    val foreground = MaterialTheme.colorScheme.onBackground
    val shape = RoundedCornerShape(18.dp)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = foreground.copy(alpha = 0.7f),
            modifier = Modifier.padding(start = 6.dp)
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(foreground.copy(alpha = 0.06f))
                .border(1.dp, foreground.copy(alpha = 0.06f), shape)
                .padding(vertical = 4.dp)
        ) {
            content()
        }
    }
}

@Composable
internal fun StatRow(label: String, value: String) {
    val foreground = MaterialTheme.colorScheme.onBackground
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = foreground,
            modifier = Modifier.weight(1f),
            maxLines = 2
        )
        Spacer(Modifier.width(12.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            color = foreground,
            maxLines = 2
        )
    }
}

@Composable
private fun SourceRow(source: SourceCount, max: Int) {
    val foreground = MaterialTheme.colorScheme.onBackground
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = siteTitle(source.name),
                style = MaterialTheme.typography.bodyLarge,
                color = foreground,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = source.count.toString(),
                style = MaterialTheme.typography.titleMedium,
                color = foreground
            )
        }
        Spacer(Modifier.height(6.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(foreground.copy(alpha = 0.08f))
        ) {
            Box(
                Modifier
                    .fillMaxWidth(source.count / max.toFloat())
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(MaterialTheme.colorScheme.primary)
            )
        }
    }
}

@Composable
private fun formatDuration(ms: Long): String {
    val totalMinutes = ms / 60_000L
    val hours = totalMinutes / 60L
    val minutes = totalMinutes % 60L
    return if (hours > 0L) {
        stringResource(R.string.statistics_hours_minutes, hours, minutes)
    } else {
        stringResource(R.string.statistics_minutes, minutes)
    }
}
