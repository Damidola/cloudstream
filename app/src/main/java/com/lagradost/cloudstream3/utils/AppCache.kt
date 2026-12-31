package com.lagradost.cloudstream3.utils

import android.content.Context
import coil3.SingletonImageLoader
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.ui.shorts.ShortsCache
import java.io.File

/** Everything that can be loaded again */
object AppCache {
    const val PICTURES = "cs3_image_cache"
    const val EXOPLAYER = "exoplayer"

    fun dirSize(file: File?): Long {
        if (file == null || !file.exists()) return 0L
        if (file.isFile) return file.length()
        var total = 0L
        val children = file.listFiles() ?: return 0L
        for (child in children) {
            total += dirSize(child)
        }
        return total
    }

    fun coilDiskBytes(context: Context): Long =
        dirSize(File(context.cacheDir, PICTURES))

    fun videoDiskBytes(context: Context): Long =
        dirSize(File(context.cacheDir, EXOPLAYER)) + dirSize(File(context.cacheDir, ShortsCache.FOLDER))

    fun otherDiskBytes(context: Context): Long {
        var total = 0L
        for (f in context.cacheDir.listFiles().orEmpty()) {
            if (f.name != PICTURES && f.name != EXOPLAYER && f.name != ShortsCache.FOLDER) {
                total += dirSize(f)
            }
        }
        context.externalCacheDir?.let { total += dirSize(it) }
        return total
    }

    fun totalDiskBytes(context: Context): Long =
        coilDiskBytes(context) + videoDiskBytes(context) + otherDiskBytes(context)

    fun clearImages(context: Context) {
        safe { SingletonImageLoader.get(context).memoryCache?.clear() }
        safe { SingletonImageLoader.get(context).diskCache?.clear() }
    }

    fun clearVideo(context: Context) {
        safe { ShortsCache.clear(context) }
        safe { File(context.cacheDir, EXOPLAYER).deleteRecursively() }
    }

    /** Two folders are in use as long as the app runs. Without their files no picture would load
     * until the next start, so they are cleared by whoever uses them. */
    fun clear(context: Context) {
        clearImages(context)
        clearVideo(context)
        for (file in context.cacheDir.listFiles().orEmpty()) {
            if (file.name != PICTURES && file.name != ShortsCache.FOLDER && file.name != EXOPLAYER) {
                safe { file.deleteRecursively() }
            }
        }
        context.externalCacheDir?.listFiles().orEmpty().forEach { safe { it.deleteRecursively() } }
    }

    /** Enforces [PlusSettings.diskCacheLimitMb] without blocking the main thread */
    fun enforceDiskLimit(context: Context) {
        val limitMb = PlusSettings.diskCacheLimitMb
        if (limitMb <= 0) return
        val limitBytes = limitMb.toLong() * 1024L * 1024L
        if (totalDiskBytes(context) <= limitBytes) return
        // 1) Trim other/temp cache files oldest-first
        val loose = ArrayList<File>()
        fun collect(dir: File?) {
            if (dir == null || !dir.exists()) return
            for (f in dir.listFiles().orEmpty()) {
                if (f.name == PICTURES || f.name == ShortsCache.FOLDER || f.name == EXOPLAYER) continue
                if (f.isFile) loose.add(f) else collect(f)
            }
        }
        collect(context.cacheDir)
        collect(context.externalCacheDir)
        loose.sortBy { it.lastModified() }
        var total = totalDiskBytes(context)
        for (f in loose) {
            if (total <= limitBytes) break
            val len = f.length()
            if (f.delete()) total -= len
        }
        // 2) If still over limit, clear video cache (ExoPlayer / Shorts)
        if (totalDiskBytes(context) > limitBytes) {
            clearVideo(context)
        }
        // 3) If still over limit, clear Coil disk cache
        if (totalDiskBytes(context) > limitBytes) {
            safe { SingletonImageLoader.get(context).diskCache?.clear() }
        }
    }
}
