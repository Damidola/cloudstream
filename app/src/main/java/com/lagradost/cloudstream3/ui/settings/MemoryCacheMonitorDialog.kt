package com.lagradost.cloudstream3.ui.settings

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Debug
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.graphics.ColorUtils
import coil3.SingletonImageLoader
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.ui.search.CompactSortDialog
import com.lagradost.cloudstream3.ui.search.SearchViewModel
import com.lagradost.cloudstream3.utils.AppCache
import com.lagradost.cloudstream3.utils.PlusSettings
import com.lagradost.cloudstream3.utils.UIHelper.colorFromAttribute
import com.lagradost.cloudstream3.utils.UIHelper.toPx
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/** Live Memory (RAM) & Disk Cache monitor + auto-limit & one-tap cleanup in Settings -> Other */
object MemoryCacheMonitorDialog {
    private val LIMIT_OPTIONS_MB = listOf(100, 250, 500, 1024, 0)

    private fun formatMb(bytes: Long): String {
        val mb = bytes.coerceAtLeast(0L) / (1024.0 * 1024.0)
        return if (mb >= 1024.0) String.format(Locale.US, "%.2f GB", mb / 1024.0)
        else String.format(Locale.US, "%.1f MB", mb)
    }

    private fun limitLabel(context: Context, mb: Int): String = when {
        mb <= 0 -> context.getString(R.string.memory_cache_unlimited)
        mb >= 1024 -> "${mb / 1024} GB"
        else -> "$mb MB"
    }

    private data class Snapshot(
        val appPssBytes: Long,
        val sysAvailBytes: Long,
        val sysTotalBytes: Long,
        val jvmUsedBytes: Long,
        val jvmMaxBytes: Long,
        val nativeBytes: Long,
        val coilRamUsed: Long,
        val coilRamMax: Long,
        val cachedTabs: Int,
        val searchCacheCount: Int,
        val coilDiskBytes: Long,
        val videoDiskBytes: Long,
        val otherDiskBytes: Long,
        val freeStorageBytes: Long,
    ) {
        val totalDiskBytes: Long get() = coilDiskBytes + videoDiskBytes + otherDiskBytes
    }

    private fun measure(activity: Activity): Snapshot {
        val appCtx = activity.applicationContext
        val memInfo = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
        val appPssBytes = memInfo.totalPss.toLong() * 1024L

        val am = appCtx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val sysInfo = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(sysInfo)

        val rt = Runtime.getRuntime()
        val jvmUsed = (rt.totalMemory() - rt.freeMemory()).coerceAtLeast(0L)
        val jvmMax = rt.maxMemory()
        val nativeBytes = Debug.getNativeHeapAllocatedSize()

        val coilMem = SingletonImageLoader.get(appCtx).memoryCache
        val coilRamUsed = coilMem?.size ?: 0L
        val coilRamMax = coilMem?.maxSize ?: 0L

        val cachedTabs = (activity as? MainActivity)?.pages?.keptCount() ?: 0
        val searchCacheCount = SearchViewModel.cacheCount()

        val coilDisk = AppCache.coilDiskBytes(appCtx)
        val videoDisk = AppCache.videoDiskBytes(appCtx)
        val otherDisk = AppCache.otherDiskBytes(appCtx)

        return Snapshot(
            appPssBytes = appPssBytes,
            sysAvailBytes = sysInfo.availMem,
            sysTotalBytes = sysInfo.totalMem,
            jvmUsedBytes = jvmUsed,
            jvmMaxBytes = jvmMax,
            nativeBytes = nativeBytes,
            coilRamUsed = coilRamUsed,
            coilRamMax = coilRamMax,
            cachedTabs = cachedTabs,
            searchCacheCount = searchCacheCount,
            coilDiskBytes = coilDisk,
            videoDiskBytes = videoDisk,
            otherDiskBytes = otherDisk,
            freeStorageBytes = try {
                android.os.StatFs(android.os.Environment.getDataDirectory().path).availableBytes
            } catch (_: Throwable) { 0L },
        )
    }

    fun show(activity: Activity) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val textColor = activity.colorFromAttribute(R.attr.textColor)
        val grayColor = activity.colorFromAttribute(R.attr.grayTextColor)
        val cardBgColor = activity.colorFromAttribute(R.attr.primaryGrayBackground)
        val accent = activity.colorFromAttribute(R.attr.colorPrimary)

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16.toPx, 10.toPx, 16.toPx, 12.toPx)
        }

        fun sectionHeader(resId: Int): TextView = TextView(activity).apply {
            setText(resId)
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(accent)
            setPadding(0, 8.toPx, 0, 4.toPx)
        }

        fun infoCard(): LinearLayout = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(12.toPx, 8.toPx, 12.toPx, 8.toPx)
            background = GradientDrawable().apply {
                cornerRadius = 10.toPx.toFloat()
                setColor(ColorUtils.setAlphaComponent(cardBgColor, 200))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 6.toPx }
        }

        fun statLine(bold: Boolean = false): TextView = TextView(activity).apply {
            text = activity.getString(R.string.memory_loading)
            textSize = 13f
            if (bold) setTypeface(null, Typeface.BOLD)
            setTextColor(if (bold) textColor else grayColor)
            setPadding(0, 2.toPx, 0, 2.toPx)
        }

        fun actionButton(label: String, onClick: (View) -> Unit): TextView = TextView(activity).apply {
            text = label
            textSize = 13f
            setTextColor(textColor)
            gravity = Gravity.CENTER
            setPadding(12.toPx, 8.toPx, 12.toPx, 8.toPx)
            background = GradientDrawable().apply {
                cornerRadius = 8.toPx.toFloat()
                setColor(ColorUtils.blendARGB(cardBgColor, accent, 0.14f))
                setStroke(1.toPx.coerceAtLeast(1), ColorUtils.setAlphaComponent(accent, 110))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 6.toPx }
            setOnClickListener(onClick)
        }

        // RAM section
        root.addView(sectionHeader(R.string.memory_section_ram))
        val ramCard = infoCard()
        val tvAppPss = statLine(bold = true)
        val tvSysRam = statLine()
        val tvJvm = statLine()
        val tvNative = statLine()
        val tvCoilRam = statLine()
        val tvTabsSearch = statLine()
        listOf(tvAppPss, tvSysRam, tvJvm, tvNative, tvCoilRam, tvTabsSearch).forEach { ramCard.addView(it) }
        root.addView(ramCard)

        // Disk section
        root.addView(sectionHeader(R.string.memory_section_disk))
        val diskCard = infoCard()
        val tvDiskTotal = statLine(bold = true)
        val tvDiskCoil = statLine()
        val tvDiskVideo = statLine()
        val tvDiskOther = statLine()
        val tvFreeStorage = statLine()
        listOf(tvDiskTotal, tvDiskCoil, tvDiskVideo, tvDiskOther, tvFreeStorage).forEach { diskCard.addView(it) }
        root.addView(diskCard)

        // Disk cache auto-limit selector row
        val limitRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(12.toPx, 9.toPx, 12.toPx, 9.toPx)
            background = GradientDrawable().apply {
                cornerRadius = 8.toPx.toFloat()
                setColor(ColorUtils.setAlphaComponent(cardBgColor, 200))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 4.toPx; bottomMargin = 4.toPx }
        }
        val limitTitle = TextView(activity).apply {
            setText(R.string.memory_cache_limit)
            textSize = 13f
            setTextColor(textColor)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val limitValue = TextView(activity).apply {
            text = limitLabel(activity, PlusSettings.diskCacheLimitMb)
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(accent)
        }
        limitRow.addView(limitTitle)
        limitRow.addView(limitValue)
        root.addView(limitRow)

        fun refresh() {
            scope.launch {
                val snap = withContext(Dispatchers.IO) { measure(activity) }
                tvAppPss.text = activity.getString(R.string.memory_app_total, formatMb(snap.appPssBytes))
                tvSysRam.text = activity.getString(
                    R.string.memory_system_ram, formatMb(snap.sysAvailBytes), formatMb(snap.sysTotalBytes)
                )
                tvJvm.text = activity.getString(
                    R.string.memory_jvm_heap, formatMb(snap.jvmUsedBytes), formatMb(snap.jvmMaxBytes)
                )
                tvNative.text = activity.getString(R.string.memory_native_heap, formatMb(snap.nativeBytes))
                tvCoilRam.text = activity.getString(
                    R.string.memory_coil_ram, formatMb(snap.coilRamUsed), formatMb(snap.coilRamMax)
                )
                tvTabsSearch.text = activity.getString(
                    R.string.memory_tabs_search, snap.cachedTabs, snap.searchCacheCount
                )
                tvDiskTotal.text = activity.getString(R.string.memory_disk_total, formatMb(snap.totalDiskBytes))
                tvDiskCoil.text = activity.getString(R.string.memory_disk_coil, formatMb(snap.coilDiskBytes))
                tvDiskVideo.text = activity.getString(R.string.memory_disk_video, formatMb(snap.videoDiskBytes))
                tvDiskOther.text = activity.getString(R.string.memory_disk_other, formatMb(snap.otherDiskBytes))
                tvFreeStorage.text = activity.getString(R.string.memory_free_storage, formatMb(snap.freeStorageBytes))
            }
        }

        limitRow.setOnClickListener {
            val labels = LIMIT_OPTIONS_MB.map { limitLabel(activity, it) }
            val currentIdx = LIMIT_OPTIONS_MB.indexOf(PlusSettings.diskCacheLimitMb).coerceAtLeast(0)
            CompactSortDialog.showOptions(
                activity,
                activity.getString(R.string.memory_cache_limit),
                labels,
                currentIdx,
                limitValue
            ) { idx ->
                val chosen = LIMIT_OPTIONS_MB[idx]
                PlusSettings.diskCacheLimitMb = chosen
                limitValue.text = limitLabel(activity, chosen)
                scope.launch {
                    withContext(Dispatchers.IO) { AppCache.enforceDiskLimit(activity.applicationContext) }
                    refresh()
                }
            }
        }

        root.addView(actionButton(activity.getString(R.string.memory_clear_images)) {
            scope.launch {
                withContext(Dispatchers.IO) { AppCache.clearImages(activity.applicationContext) }
                refresh()
            }
        })
        root.addView(actionButton(activity.getString(R.string.memory_clear_video)) {
            scope.launch {
                withContext(Dispatchers.IO) { AppCache.clearVideo(activity.applicationContext) }
                refresh()
            }
        })
        root.addView(actionButton(activity.getString(R.string.memory_clear_all)) {
            scope.launch {
                withContext(Dispatchers.IO) {
                    AppCache.clear(activity.applicationContext)
                    SearchViewModel.clearCache()
                }
                refresh()
            }
        })

        val scroll = ScrollView(activity).apply { addView(root) }
        val dialog = AlertDialog.Builder(activity, R.style.AlertDialogCustom)
            .setTitle(R.string.memory_cache_title)
            .setView(scroll)
            .setNeutralButton(R.string.memory_refresh, null)
            .setPositiveButton(R.string.ok, null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener { refresh() }
            refresh()
        }
        dialog.setOnDismissListener { scope.cancel() }
        dialog.show()
    }
}
