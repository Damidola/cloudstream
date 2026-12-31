package com.lagradost.cloudstream3.utils

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.lagradost.cloudstream3.BuildConfig
import com.lagradost.cloudstream3.CloudStreamApp
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Lightweight foreground ANR watchdog + Android 11+ historical exit-reason collector.
 *
 * - Daemon thread pings the main Looper every 1000ms.
 * - If the main thread stays blocked for >= 3500ms while the app is in the foreground (and no debugger
 *   is attached), captures all thread stack traces (with `main` first) + device/memory/activity context
 *   to `filesDir/last_anr_log.txt`.
 * - On startup on API 30+, checks `ActivityManager.getHistoricalProcessExitReasons` for the newest
 *   `REASON_ANR` or `REASON_CRASH` and saves its system trace if newer than the existing file.
 */
object AnrWatchdog {
    const val LAST_ANR_LOG_FILE = "last_anr_log.txt"
    private const val PING_INTERVAL_MS = 1_000L
    private const val ANR_THRESHOLD_MS = 3_500L
    private const val COOLDOWN_MS = 15_000L

    private val installed = AtomicBoolean(false)
    private val startedActivities = AtomicInteger(0)
    private val lastPingAckMs = AtomicLong(0L)
    private val pingPending = AtomicBoolean(false)

    @Volatile
    private var topActivityName: String = "unknown"

    fun install(app: Application) {
        if (!installed.compareAndSet(false, true)) return
        val appCtx = app.applicationContext ?: app

        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                topActivityName = activity.javaClass.simpleName
            }

            override fun onActivityStarted(activity: Activity) {
                startedActivities.incrementAndGet()
                topActivityName = activity.javaClass.simpleName
            }

            override fun onActivityResumed(activity: Activity) {
                topActivityName = activity.javaClass.simpleName
            }

            override fun onActivityPaused(activity: Activity) = Unit

            override fun onActivityStopped(activity: Activity) {
                startedActivities.updateAndGet { (it - 1).coerceAtLeast(0) }
            }

            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })

        // Check Android 11+ system exit reasons in background so startup is never slowed
        Thread({
            runCatching { collectHistoricalExitReason(appCtx) }
        }, "CloudStream-ExitReason").apply {
            isDaemon = true
            start()
        }

        val mainHandler = Handler(Looper.getMainLooper())
        val pingRunnable = Runnable {
            lastPingAckMs.set(SystemClock.uptimeMillis())
            pingPending.set(false)
        }

        Thread({
            var lastCaptureMs = 0L
            while (true) {
                try {
                    Thread.sleep(PING_INTERVAL_MS)
                } catch (_: InterruptedException) {
                    return@Thread
                }
                if (startedActivities.get() <= 0 || Debug.isDebuggerConnected()) {
                    pingPending.set(false)
                    continue
                }
                val now = SystemClock.uptimeMillis()
                if (!pingPending.get()) {
                    pingPending.set(true)
                    lastPingAckMs.set(now)
                    mainHandler.post(pingRunnable)
                } else {
                    val blockedMs = now - lastPingAckMs.get()
                    if (blockedMs >= ANR_THRESHOLD_MS && now - lastCaptureMs >= COOLDOWN_MS) {
                        lastCaptureMs = now
                        runCatching {
                            val report = captureLiveReport(blockedMs)
                            writeAnrFile(appCtx.filesDir, report)
                        }
                    }
                }
            }
        }, "CloudStream-ANR-Watchdog").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY + 1
            start()
        }
    }

    private fun captureLiveReport(blockedMs: Long): String {
        val rt = Runtime.getRuntime()
        val usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L)
        val maxMb = rt.maxMemory() / (1024L * 1024L)
        val nativeMb = Debug.getNativeHeapAllocatedSize() / (1024L * 1024L)
        val allTraces = Thread.getAllStackTraces()
        return formatAnrReport(
            timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date()),
            blockedMs = blockedMs,
            versionName = BuildConfig.VERSION_NAME,
            versionCode = BuildConfig.VERSION_CODE,
            androidRelease = "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            topActivity = topActivityName,
            jvmUsedMb = usedMb,
            jvmMaxMb = maxMb,
            nativeHeapMb = nativeMb,
            threadTraces = allTraces,
        )
    }

    internal fun formatAnrReport(
        timestamp: String,
        blockedMs: Long,
        versionName: String,
        versionCode: Int,
        androidRelease: String,
        deviceModel: String,
        topActivity: String,
        jvmUsedMb: Long,
        jvmMaxMb: Long,
        nativeHeapMb: Long,
        threadTraces: Map<Thread, Array<StackTraceElement>>,
    ): String {
        val sb = StringBuilder(8192)
        sb.appendLine("=== CloudStream+ ANR Watchdog Report ===")
        sb.appendLine("Time: $timestamp")
        sb.appendLine("Main thread blocked: ~${blockedMs}ms")
        sb.appendLine("App: $versionName (code $versionCode)")
        sb.appendLine("Android: $androidRelease")
        sb.appendLine("Device: $deviceModel")
        sb.appendLine("Top Activity: $topActivity")
        sb.appendLine("Memory: JVM ${jvmUsedMb}MB / ${jvmMaxMb}MB · Native ${nativeHeapMb}MB")
        sb.appendLine()

        val sortedThreads = threadTraces.entries.sortedWith(
            compareBy<Map.Entry<Thread, Array<StackTraceElement>>> {
                if (it.key.name == "main") 0 else 1
            }.thenBy { it.key.name }
        )

        for ((thread, frames) in sortedThreads) {
            sb.appendLine("--- Thread: ${thread.name} (state=${thread.state}, id=${thread.id}) ---")
            for (frame in frames) {
                sb.append("    at ").appendLine(frame.toString())
            }
            sb.appendLine()
        }
        return sb.toString()
    }

    internal fun writeAnrFile(filesDir: File, content: String): File {
        val out = File(filesDir, LAST_ANR_LOG_FILE)
        val tmp = File(filesDir, "$LAST_ANR_LOG_FILE.tmp")
        tmp.writeText(content)
        if (!tmp.renameTo(out)) {
            out.writeText(content)
            tmp.delete()
        }
        return out
    }

    private fun collectHistoricalExitReason(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return
        val reasons = am.getHistoricalProcessExitReasons(context.packageName, 0, 5)
        val target = reasons.firstOrNull {
            it.reason == android.app.ApplicationExitInfo.REASON_ANR ||
                it.reason == android.app.ApplicationExitInfo.REASON_CRASH
        } ?: return

        val outFile = File(context.filesDir, LAST_ANR_LOG_FILE)
        if (outFile.exists() && outFile.lastModified() >= target.timestamp) return

        val kind = if (target.reason == android.app.ApplicationExitInfo.REASON_ANR) "REASON_ANR" else "REASON_CRASH"
        val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date(target.timestamp))
        val traceText = runCatching {
            target.traceInputStream?.bufferedReader()?.use { it.readText().take(250_000) }
        }.getOrNull()

        val sb = StringBuilder(4096)
        sb.appendLine("=== CloudStream+ System Exit Report ($kind) ===")
        sb.appendLine("Time: $ts")
        sb.appendLine("App: ${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE})")
        sb.appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        sb.appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}".trim())
        sb.appendLine("Process: ${target.processName} · Importance: ${target.importance}")
        sb.appendLine("Description: ${target.description ?: "none"}")
        sb.appendLine()
        if (!traceText.isNullOrBlank()) {
            sb.appendLine("=== System Trace ===")
            sb.appendLine(traceText)
        }
        writeAnrFile(context.filesDir, sb.toString())
        outFile.setLastModified(target.timestamp)
    }

    /** Returns the newest available diagnostic log (ANR or crash), or null if neither exists. */
    fun readLatestLog(filesDir: File): String? {
        val anrFile = File(filesDir, LAST_ANR_LOG_FILE).takeIf { it.exists() && it.length() > 0L }
        val crashFile = File(filesDir, CloudStreamApp.LAST_CRASH_LOG_FILE).takeIf { it.exists() && it.length() > 0L }
        val chosen = when {
            anrFile != null && crashFile != null ->
                if (anrFile.lastModified() >= crashFile.lastModified()) anrFile else crashFile
            anrFile != null -> anrFile
            crashFile != null -> crashFile
            else -> return null
        }
        return runCatching { chosen.readText().takeIf { it.isNotBlank() } }.getOrNull()
    }

    /** Writes a timestamped `.txt` file in cacheDir ready for FileProvider sharing. */
    fun createShareableTxt(context: Context, text: String): File {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val out = File(context.cacheDir, "cloudstream-log-$stamp.txt")
        out.writeText(text)
        return out
    }
}
