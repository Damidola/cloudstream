package com.lagradost.cloudstream3.ui.library

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.ContextWrapper
import android.view.View
import androidx.lifecycle.ViewModelProvider
import coil3.SingletonImageLoader
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.safeAsync
import com.lagradost.cloudstream3.ui.AutofitRecyclerView
import com.lagradost.cloudstream3.ui.home.HomeStart
import com.lagradost.cloudstream3.ui.search.CoverFinder
import com.lagradost.cloudstream3.ui.settings.Globals.PHONE
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.utils.Covers
import com.lagradost.cloudstream3.utils.PlusSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

/** The library and the covers of its first screen are ready before the user opens it */
internal object LibraryPreload {
    private const val MAX_COVERS = 48
    private const val MAX_BYTES = 12L * 1024 * 1024

    private fun activityOf(context: Context): Activity? {
        var current = context
        while (current is ContextWrapper) {
            if (current is Activity) return current
            current = current.baseContext
        }
        return null
    }

    /** Known before the first layout, so the cards do not change their size afterwards */
    fun width(context: Context): Int {
        val host = activityOf(context)?.findViewById<View>(R.id.nav_host_fragment)
        val width = host?.let { it.measuredWidth.takeIf { w -> w > 0 }?.minus(it.paddingLeft + it.paddingRight) } ?: 0
        return if (width > 0) width else context.resources.displayMetrics.widthPixels
    }

    fun widthOf(list: AutofitRecyclerView): Int {
        if (list.measuredWidth > 0) return list.measuredWidth
        if (!isLayout(PHONE)) return 0
        var parent = list.parent
        while (parent is View) {
            if (parent.measuredWidth > 0)
                return (parent.measuredWidth - parent.paddingLeft - parent.paddingRight).coerceAtLeast(0)
            parent = parent.parent
        }
        return width(list.context)
    }

    fun coverSize(context: Context, width: Int, columns: Int): Pair<Int, Int> {
        var coverWidth = width / columns.coerceAtLeast(1)
        if (isLayout(PHONE) && columns == 1 && PlusSettings.libraryColumns == 1 && coverWidth > 0) {
            val screenHeight = context.resources.displayMetrics.heightPixels
            // One card becomes a row: a big cover and the whole title beside it
            val wanted = (coverWidth * 0.58f).roundToInt()
            val highest = (screenHeight * 0.62f * 0.68f).roundToInt()
            coverWidth = minOf(wanted, highest).coerceAtLeast(1)
        }
        return coverWidth to (coverWidth / 0.68).roundToInt()
    }

    suspend fun start(activity: MainActivity) {
        if (!isLayout(PHONE)) return
        withTimeoutOrNull(1_500) { while (!HomeStart.isShown) delay(50) }
        if (activity.isDestroyed || activity.isFinishing) return
        safeAsync {
            val model = ViewModelProvider(activity)[LibraryViewModel::class.java]
            model.reloadPages(false)
            val loaded = withTimeoutOrNull(10_000) {
                while (model.isLoading) delay(30)
                true
            } == true
            if (!loaded || activity.isDestroyed) return@safeAsync
            val pages = (model.pages.value as? Resource.Success)?.value ?: return@safeAsync
            val activeIndex = model.currentPage.value ?: 0
            val favTop = pages.firstOrNull()?.items?.take(12).orEmpty()
            val activeItems = pages.getOrNull(activeIndex)?.items?.toList().orEmpty()
            val otherFolderTop = pages.indices
                .filter { it != 0 && it != activeIndex }
                .flatMap { pages[it].items.take(12) }
            // Always prioritize the 12 Favorites covers first so opening Favorites never flickers
            val items = (favTop + activeItems.take(12) + otherFolderTop + activeItems.drop(12)).distinctBy { it.url }
            if (items.isEmpty()) return@safeAsync
            val columns = activity.libraryColumns().coerceAtLeast(1)
            val size = coverSize(activity, width(activity), columns)
            if (size.first <= 0 || size.second <= 0) return@safeAsync
            val app = activity.applicationContext
            val height = activity.findViewById<View>(R.id.nav_host_fragment)?.height
                ?.takeIf { it > 0 } ?: activity.resources.displayMetrics.heightPixels
            val rows = ((height + size.second - 1) / size.second).coerceAtLeast(1)

            withContext(Dispatchers.IO) {
                val cache = SingletonImageLoader.get(app).memoryCache?.maxSize ?: MAX_BYTES
                val low = (app.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)
                    ?.isLowRamDevice == true
                val budget = minOf(MAX_BYTES, cache / 8) / (if (low) 2 else 1)
                // The covers are kept in a compact format
                val each = size.first.toLong() * size.second.toLong() * 2L
                val affordable = (budget / each.coerceAtLeast(1L)).toInt().coerceAtLeast(1)
                val count = minOf(maxOf(12, rows * columns), MAX_COVERS, maxOf(12, affordable))
                val covers = items.take(count).mapNotNull { item ->
                    val found = CoverFinder.peek(item)
                    if (found != null) Covers.Cover(found.url, found.headers, size.first, size.second)
                    else Covers.of(item, size)
                }.distinctBy { it.key }

                // Warm the first 12 Favorites covers in parallel right away, then pin them on disk
                val firstBatch = covers.take(12)
                val rest = covers.drop(12)
                withTimeoutOrNull(10_000) {
                    if (firstBatch.isNotEmpty()) Covers.prepareAll(app, firstBatch, 5_000)
                    for (batch in rest.chunked(4)) Covers.prepareAll(app, batch, 5_000)
                }
                if (firstBatch.isNotEmpty()) {
                    com.lagradost.cloudstream3.utils.KeptPictures.keep(
                        app, "library", firstBatch.map { it.url }, isOnly = true
                    )
                }
            }
        }
    }

    /** Immediately warms the first 12 covers of Favorites (page 0) and the active Library tab into Coil RAM cache */
    fun warmFavoritesAndActive(
        context: Context,
        pages: List<com.lagradost.cloudstream3.syncproviders.SyncAPI.Page>,
        activeIndex: Int
    ) {
        if (!isLayout(PHONE) || pages.isEmpty()) return
        val columns = context.libraryColumns().coerceAtLeast(1)
        val size = coverSize(context, width(context), columns)
        if (size.first <= 0 || size.second <= 0) return
        val app = context.applicationContext ?: context
        val targets = ArrayList<com.lagradost.cloudstream3.syncproviders.SyncAPI.LibraryItem>(24)
        pages.firstOrNull()?.items?.take(12)?.let { targets.addAll(it) }
        if (activeIndex != 0) {
            pages.getOrNull(activeIndex)?.items?.take(12)?.let { targets.addAll(it) }
        }
        val seen = HashSet<String>(targets.size)
        for (item in targets) {
            if (!seen.add(item.url)) continue
            val found = CoverFinder.peek(item)
            val cover = if (found != null) Covers.Cover(found.url, found.headers, size.first, size.second)
            else Covers.of(item, size)
            if (cover != null) Covers.prepare(app, cover)
        }
    }
}
