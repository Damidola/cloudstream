package com.lagradost.cloudstream3.utils

import android.content.Context
import coil3.SingletonImageLoader
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.ui.shorts.ShortsCache

/** Everything that can be loaded again */
object AppCache {
    const val PICTURES = "cs3_image_cache"

    /** Two folders are in use as long as the app runs. Without their files no picture would load
     * until the next start, so they are cleared by whoever uses them. */
    fun clear(context: Context) {
        safe { SingletonImageLoader.get(context).diskCache?.clear() }
        safe { ShortsCache.clear(context) }
        for (file in context.cacheDir.listFiles().orEmpty())
            if (file.name != PICTURES && file.name != ShortsCache.FOLDER) file.deleteRecursively()
    }
}
