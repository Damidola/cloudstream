package com.lagradost.cloudstream3.ui.search

import android.app.ActivityManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import com.lagradost.cloudstream3.CloudStreamApp
import com.lagradost.cloudstream3.mvvm.safe
import kotlin.math.roundToInt

/**
 * Picks how many sites are searched at the same time automatically based on
 * CPU cores, available RAM, current network type/speed, and observed search latency.
 */
object SearchConcurrency {
    /** Stored preference value meaning automatic selection */
    const val AUTO = 0

    private const val MIN_AUTO = 4
    private const val MAX_AUTO = 24
    private const val DEFAULT_FALLBACK = 12

    private const val FAST_WIFI_KBPS = 50_000
    private const val FAST_CELLULAR_KBPS = 20_000
    private const val SLOW_LINK_KBPS = 3_000

    private const val MIN_FEEDBACK_SAMPLES = 4
    private const val HIGH_TIMEOUT_RATIO = 0.40f
    private const val LOW_TIMEOUT_RATIO = 0.15f
    private const val SLOW_MEDIAN_MS = 3_500
    private const val FAST_MEDIAN_MS = 1_200

    data class DeviceProfile(
        val cores: Int,
        val totalRamMb: Long,
        val isLowRam: Boolean,
        val lowMemory: Boolean = false,
    )

    enum class NetworkTier {
        FAST_UNMETERED,
        UNMETERED,
        FAST_CELLULAR,
        CELLULAR,
        SLOW,
        OFFLINE,
    }

    data class SearchFeedback(
        val medianMs: Int?,
        val timeoutRatio: Float,
        val sampleCount: Int,
    )

    @Volatile
    private var lastFeedback: SearchFeedback? = null

    /** Records the outcome of a finished search so Auto can adapt to slow/congested links. */
    fun recordSearch(answeredMs: Collection<Long>, totalAsked: Int) {
        if (totalAsked < MIN_FEEDBACK_SAMPLES) return
        val sorted = answeredMs.map { it.coerceIn(0L, SiteSpeed.NO_ANSWER_MS.toLong()).toInt() }.sorted()
        val median = if (sorted.isEmpty()) null else sorted[sorted.size / 2]
        val unanswered = (totalAsked - sorted.size).coerceAtLeast(0)
        val timeoutRatio = unanswered.toFloat() / totalAsked.toFloat()
        lastFeedback = SearchFeedback(
            medianMs = median,
            timeoutRatio = timeoutRatio,
            sampleCount = totalAsked,
        )
    }

    /** Pure calculation, testable without Android framework dependencies. */
    fun compute(
        device: DeviceProfile,
        network: NetworkTier,
        feedback: SearchFeedback? = null,
    ): Int {
        val cores = device.cores.coerceAtLeast(1)
        val (base, ceiling) = when {
            device.isLowRam || device.lowMemory ||
                    (device.totalRamMb in 1L..3_071L) || cores <= 4 -> 6 to 10

            (device.totalRamMb in 3_072L..6_143L) || cores <= 7 -> 12 to 18

            else -> 16 to MAX_AUTO
        }

        val networkFactor = when (network) {
            NetworkTier.FAST_UNMETERED -> 1.25f
            NetworkTier.UNMETERED -> 1.0f
            NetworkTier.FAST_CELLULAR -> 0.85f
            NetworkTier.CELLULAR -> 0.65f
            NetworkTier.SLOW -> 0.45f
            NetworkTier.OFFLINE -> 0.5f
        }

        val feedbackFactor = if (feedback != null && feedback.sampleCount >= MIN_FEEDBACK_SAMPLES) {
            when {
                feedback.timeoutRatio >= HIGH_TIMEOUT_RATIO ||
                        (feedback.medianMs != null && feedback.medianMs >= SLOW_MEDIAN_MS) -> 0.75f

                feedback.timeoutRatio <= LOW_TIMEOUT_RATIO &&
                        feedback.medianMs != null && feedback.medianMs <= FAST_MEDIAN_MS -> 1.25f

                else -> 1.0f
            }
        } else 1.0f

        return (base * networkFactor * feedbackFactor)
            .roundToInt()
            .coerceIn(MIN_AUTO, ceiling.coerceAtMost(MAX_AUTO))
    }

    /** Returns the recommended concurrency right now for this device and network. */
    fun current(context: Context? = CloudStreamApp.context): Int {
        val ctx = context ?: return DEFAULT_FALLBACK
        val device = readDeviceProfile(ctx)
        val network = readNetworkTier(ctx)
        return compute(device, network, lastFeedback)
    }

    /** Resolves a stored preference value (0 = Auto, >= 1 = manual override). */
    fun effective(setting: Int, context: Context? = CloudStreamApp.context): Int =
        if (setting <= AUTO) current(context) else setting.coerceAtLeast(1)

    private fun readDeviceProfile(context: Context): DeviceProfile {
        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        var totalRamMb = 0L
        var isLowRam = false
        var lowMemory = false
        safe {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                ?: return@safe
            isLowRam = am.isLowRamDevice
            val info = ActivityManager.MemoryInfo()
            am.getMemoryInfo(info)
            totalRamMb = info.totalMem / (1024L * 1024L)
            lowMemory = info.lowMemory
        }
        return DeviceProfile(
            cores = cores,
            totalRamMb = totalRamMb,
            isLowRam = isLowRam,
            lowMemory = lowMemory,
        )
    }

    private fun readNetworkTier(context: Context): NetworkTier = safe {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return@safe NetworkTier.UNMETERED
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val active = cm.activeNetwork ?: return@safe NetworkTier.OFFLINE
            val caps = cm.getNetworkCapabilities(active) ?: return@safe NetworkTier.UNMETERED
            val downKbps = caps.linkDownstreamBandwidthKbps
            val isUnmetered = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
            when {
                isUnmetered ->
                    if (downKbps >= FAST_WIFI_KBPS) NetworkTier.FAST_UNMETERED else NetworkTier.UNMETERED

                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> when {
                    downKbps in 1 until SLOW_LINK_KBPS -> NetworkTier.SLOW
                    downKbps >= FAST_CELLULAR_KBPS -> NetworkTier.FAST_CELLULAR
                    else -> NetworkTier.CELLULAR
                }

                downKbps in 1 until SLOW_LINK_KBPS -> NetworkTier.SLOW
                else -> NetworkTier.CELLULAR
            }
        } else {
            if (cm.isActiveNetworkMetered) NetworkTier.CELLULAR else NetworkTier.UNMETERED
        }
    } ?: NetworkTier.UNMETERED
}
