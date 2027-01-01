package com.lagradost.cloudstream3.utils

import android.app.ActivityManager
import android.content.Context
import com.lagradost.cloudstream3.ui.shorts.ShortsPositions

/**
 * Single memory budget for Coil and all custom in-memory bitmap caches,
 * derived from [ActivityManager.getMemoryClass] and [ActivityManager.isLowRamDevice].
 */
object MemoryBudget {
    private const val MB = 1024L * 1024L

    data class Spec(
        val coilMemoryBytes: Long,
        val siteThumbnailsBytes: Int,
        val homeThumbBytes: Int,
        val shortsFrameBytes: Int,
        val libraryPreloadBytes: Long,
        val libraryThumbMaxEntries: Int,
    ) {
        val totalCustomBytes: Long
            get() = siteThumbnailsBytes.toLong() + homeThumbBytes.toLong() + shortsFrameBytes.toLong()
    }

    @Volatile
    private var cached: Spec = compute(memoryClassMb = 256, isLowRam = false)

    fun current(): Spec = cached

    fun init(context: Context): Spec {
        val spec = forContext(context)
        cached = spec
        return spec
    }

    fun forContext(context: Context): Spec {
        val am = context.applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memoryClassMb = am?.memoryClass?.takeIf { it > 0 }
            ?: (Runtime.getRuntime().maxMemory() / MB).toInt().coerceAtLeast(64)
        val isLowRam = am?.isLowRamDevice == true
        return compute(memoryClassMb, isLowRam)
    }

    internal fun compute(memoryClassMb: Int, isLowRam: Boolean): Spec {
        val classBytes = memoryClassMb.coerceIn(64, 1024).toLong() * MB
        val divisor = if (isLowRam) 2L else 1L

        val coilBytes = (classBytes * 15L / 100L / divisor).coerceIn(
            if (isLowRam) 12L * MB else 16L * MB,
            if (isLowRam) 24L * MB else 64L * MB,
        )
        val siteBytes = (classBytes * 3L / 100L / divisor).coerceIn(
            2L * MB,
            if (isLowRam) 4L * MB else 12L * MB,
        ).toInt()
        val homeBytes = (classBytes * 25L / 1000L / divisor).coerceIn(
            2L * MB,
            if (isLowRam) 4L * MB else 8L * MB,
        ).toInt()
        val shortsBytes = (classBytes * 25L / 1000L / divisor).coerceIn(
            2L * MB,
            if (isLowRam) 4L * MB else 8L * MB,
        ).toInt()
        val libraryBytes = (classBytes * 25L / 1000L / divisor).coerceIn(
            2L * MB,
            if (isLowRam) 4L * MB else 8L * MB,
        )
        val libraryEntries = if (isLowRam) 40 else 80

        return Spec(
            coilMemoryBytes = coilBytes,
            siteThumbnailsBytes = siteBytes,
            homeThumbBytes = homeBytes,
            shortsFrameBytes = shortsBytes,
            libraryPreloadBytes = libraryBytes,
            libraryThumbMaxEntries = libraryEntries,
        )
    }

    /**
     * Trims all custom bitmap caches together on memory pressure.
     * @param part 0 evicts everything; > 0 trims each cache to 1/[part] of its max size.
     */
    fun trimCustomCaches(part: Int) {
        Covers.trimSiteThumbnails(part)
        HomeThumbCache.trimMemory(part)
        LibraryThumbCache.trimMemory(part)
        ShortsPositions.trimFrames(part)
    }
}
