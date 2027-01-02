package com.lagradost.cloudstream3.ui.shorts

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import android.widget.Toast
import androidx.core.content.FileProvider
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.BuildConfig
import com.lagradost.cloudstream3.plugins.PluginExtras
import com.lagradost.cloudstream3.plugins.PluginManager
import com.lagradost.cloudstream3.utils.PlusSettings
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * In-app diagnostic ring buffer and per-site stats for the Shorts feed.
 * Lets the user copy or share a compact troubleshooting log without adb/logcat.
 */
object ShortsDiagnostics {
    private const val TAG = "ShortsPerf"
    internal const val MAX_LINES = 1000
    private const val LOG_FILE = "shorts_diag_log.txt"

    private val lock = Any()
    private val lines = ArrayDeque<String>(MAX_LINES)
    private val timeFmt = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue() = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    }

    @Volatile
    var fallbackActive: Boolean = false

    @Volatile
    var fallbackReason: String? = null

    @Volatile
    private var headerSnapshot: String = ""

    class SiteStats(val site: String, val isNative: Boolean) {
        val attempts = AtomicInteger(0)
        val found = AtomicInteger(0)
        val nothing = AtomicInteger(0)
        val broken = AtomicInteger(0)
        val done = AtomicInteger(0)
        val cardsLoaded = AtomicInteger(0)
        val filteredDuration = AtomicInteger(0)
        val filteredVertical = AtomicInteger(0)
        val filteredBad = AtomicInteger(0)
        val filteredDisabled = AtomicInteger(0)
        val filteredDedupe = AtomicInteger(0)
        val filteredStopWords = AtomicInteger(0)
        val filteredNoLinks = AtomicInteger(0)
        val filteredProbeFail = AtomicInteger(0)

        @Volatile
        var lastError: String? = null

        fun compactLine(): String {
            val parts = ArrayList<String>(6)
            parts += "ok=" + found.get()
            parts += "cards=" + cardsLoaded.get()
            val reasons = ArrayList<String>(6)
            if (filteredDuration.get() > 0) reasons += "dur:" + filteredDuration.get()
            if (filteredVertical.get() > 0) reasons += "vert:" + filteredVertical.get()
            if (filteredBad.get() > 0) reasons += "bad:" + filteredBad.get()
            if (filteredDisabled.get() > 0) reasons += "dis:" + filteredDisabled.get()
            if (filteredDedupe.get() > 0) reasons += "dup:" + filteredDedupe.get()
            if (filteredStopWords.get() > 0) reasons += "flt:" + filteredStopWords.get()
            if (filteredNoLinks.get() > 0) reasons += "nolink:" + filteredNoLinks.get()
            if (filteredProbeFail.get() > 0) reasons += "probe:" + filteredProbeFail.get()
            if (reasons.isNotEmpty()) parts += "drop(" + reasons.joinToString(",") + ")"
            if (broken.get() > 0) parts += "brk=" + broken.get()
            lastError?.let { parts += "err=" + it }
            val tag = if (isNative) "[S]" else ""
            return "$site$tag: " + parts.joinToString(" ")
        }
    }

    private val perSite = ConcurrentHashMap<String, SiteStats>()

    fun resetRunStats() {
        perSite.clear()
        fallbackActive = false
        fallbackReason = null
    }

    internal fun clearAllForTest() {
        synchronized(lock) { lines.clear() }
        perSite.clear()
        fallbackActive = false
        fallbackReason = null
        headerSnapshot = ""
    }

    fun log(message: String) {
        val ts = timeFmt.get()?.format(Date()) ?: ""
        val trimmed = if (message.length > 180) message.substring(0, 180) else message
        val entry = "$ts $trimmed"
        synchronized(lock) {
            if (lines.size >= MAX_LINES) lines.removeFirst()
            lines.addLast(entry)
        }
        try {
            Log.d(TAG, message)
        } catch (_: Throwable) {
            // Unit tests without Android Log mock
        }
    }

    fun stats(site: String): SiteStats = perSite.computeIfAbsent(site) {
        val native = try {
            PluginExtras.isShortsSource(site)
        } catch (_: Throwable) {
            false
        }
        SiteStats(site, native)
    }

    fun recordError(site: String, error: Throwable?) {
        if (error == null) return
        val msg = (error.javaClass.simpleName + (error.message?.let { ": $it" } ?: ""))
            .replace('\n', ' ')
            .take(90)
        stats(site).lastError = msg
    }

    fun recordErrorText(site: String, text: String?) {
        if (text.isNullOrBlank()) return
        stats(site).lastError = text.replace('\n', ' ').take(90)
    }

    fun captureStartSnapshot(context: Context?, activeSites: List<String>) {
        val sb = StringBuilder()
        sb.append("App: ").append(BuildConfig.VERSION_NAME)
            .append(" (").append(BuildConfig.VERSION_CODE).append(")")
            .append(" Android ").append(Build.VERSION.RELEASE)
            .append('\n')
        val online = try {
            PluginManager.getPluginsOnline().map {
                "${it.internalName}@${it.version}"
            }.sorted()
        } catch (_: Throwable) {
            emptyList()
        }
        val apis = try {
            APIHolder.apis.map { it.name }.distinct().sorted()
        } catch (_: Throwable) {
            emptyList()
        }
        sb.append("PluginsLoaded=").append(PluginManager.loadedOnlinePlugins)
            .append(" online=").append(online.size)
            .append(" apis=").append(apis.size).append('\n')
        if (online.isNotEmpty()) {
            sb.append("Online: ").append(online.joinToString(", ")).append('\n')
        }
        sb.append("ActiveSites(").append(activeSites.size).append("): ")
            .append(activeSites.joinToString(", ")).append('\n')
        sb.append("SelectedPrefs(").append(PlusSettings.shortsSites.size).append("): ")
            .append(PlusSettings.shortsSites.joinToString(", ")).append('\n')
        sb.append("Archived(").append(PlusSettings.archivedFeedSites.size).append("): ")
            .append(PlusSettings.archivedFeedSites.joinToString(", ")).append('\n')
        sb.append("Filters: maxSec=").append(PlusSettings.shortsSeconds)
            .append(" minSec=").append(PlusSettings.shortsMinSeconds)
            .append(" vertical=").append(PlusSettings.shortsVertical)
            .append(" q=").append(PlusSettings.shortsMinQuality)
            .append("..").append(PlusSettings.shortsMaxQuality)
            .append(" cats=").append(PlusSettings.shortsCategories.size)
            .append(" fallback=").append(fallbackActive)
            .append(fallbackReason?.let { " ($it)" } ?: "")
        headerSnapshot = sb.toString()
        log("snapshot active=${activeSites.size} apis=${apis.size} selected=${PlusSettings.shortsSites.size} maxSec=${PlusSettings.shortsSeconds} vert=${PlusSettings.shortsVertical}")
    }

    /** Short per-site summary for the empty-state screen. */
    fun formatUiSummary(maxSites: Int = 8): String {
        val list = perSite.values
            .sortedWith(compareByDescending<SiteStats> { it.attempts.get() }.thenBy { it.site })
            .take(maxSites)
        val sb = StringBuilder()
        if (fallbackActive && !fallbackReason.isNullOrBlank()) {
            sb.append("Автопереключение: ").append(fallbackReason).append('\n')
        }
        if (list.isEmpty()) {
            sb.append("Источники ещё не ответили (pluginsLoaded=")
                .append(try { PluginManager.loadedOnlinePlugins } catch (_: Throwable) { false })
                .append(")")
        } else {
            list.forEachIndexed { idx, s ->
                if (idx > 0) sb.append('\n')
                sb.append(s.compactLine())
            }
        }
        return sb.toString()
    }

    fun buildReport(context: Context?): String {
        val sb = StringBuilder(4096)
        sb.append("=== CloudStream+ Shorts Diagnostics ===\n")
        if (headerSnapshot.isNotBlank()) {
            sb.append(headerSnapshot).append('\n')
        }
        sb.append("\n--- Per-site summary (").append(perSite.size).append(") ---\n")
        perSite.values.sortedBy { it.site }.forEach { s ->
            sb.append(s.compactLine()).append('\n')
        }
        sb.append("\n--- Events (")
        val copy = synchronized(lock) { lines.toList() }
        sb.append(copy.size).append(") ---\n")
        for (line in copy) {
            sb.append(line).append('\n')
        }
        val text = sb.toString()
        if (context != null) {
            writeCacheFile(context, text)
        }
        return text
    }

    fun writeCacheFile(context: Context, text: String = buildReport(null)): File? = try {
        File(context.cacheDir, LOG_FILE).apply { writeText(text) }
    } catch (_: Throwable) {
        null
    }

    fun copyToClipboard(context: Context) {
        val text = buildReport(context)
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("Shorts diagnostic log", text))
        Toast.makeText(context, "Лог Shorts скопирован", Toast.LENGTH_SHORT).show()
    }

    fun shareLogFile(context: Context) {
        val text = buildReport(context)
        val file = writeCacheFile(context, text)
        val intent = if (file != null) {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.provider", file)
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "CloudStream+ Shorts diagnostic log")
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } else {
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "CloudStream+ Shorts diagnostic log")
                putExtra(Intent.EXTRA_TEXT, text)
            }
        }
        context.startActivity(Intent.createChooser(intent, "Поделиться логом Shorts"))
    }
}
