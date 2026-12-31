package com.lagradost.cloudstream3.utils

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.widget.ImageView
import java.util.Collections
import java.util.WeakHashMap

internal object ThumbValidity {
    private val checked = Collections.synchronizedMap(WeakHashMap<Bitmap, Boolean>())

    fun usable(bitmap: Bitmap?): Boolean {
        if (bitmap == null || bitmap.isRecycled) return false
        if (bitmap.width < 32 || bitmap.height < 32) return false
        checked[bitmap]?.let { return it }
        val result = try {
            val source = if (android.os.Build.VERSION.SDK_INT >= 26 &&
                bitmap.config == Bitmap.Config.HARDWARE
            ) bitmap.copy(Bitmap.Config.ARGB_8888, false) else bitmap
            if (source == null) false else {
                var visible = false
                val stepX = maxOf(1, source.width / 32)
                val stepY = maxOf(1, source.height / 32)
                loop@ for (y in 0 until source.height step stepY) {
                    for (x in 0 until source.width step stepX) {
                        val c = source.getPixel(x, y)
                        if ((c ushr 24) > 8 &&
                            (((c shr 16) and 255) > 8 || ((c shr 8) and 255) > 8 || (c and 255) > 8)
                        ) {
                            visible = true
                            break@loop
                        }
                    }
                }
                if (source !== bitmap) source.recycle()
                visible
            }
        } catch (_: Throwable) {
            false
        }
        checked[bitmap] = result
        return result
    }

    fun displayed(view: ImageView): Boolean {
        val d = view.drawable ?: return false
        if (d.alpha == 0) return false
        if (d is BitmapDrawable) {
            val b = d.bitmap ?: return false
            return !b.isRecycled && b.width > 0 && b.height > 0
        }
        return true
    }
}
