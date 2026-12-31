package com.lagradost.cloudstream3.ui.clips

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.util.LruCache
import android.view.TextureView
import android.view.View
import android.widget.ImageView
import com.lagradost.cloudstream3.CloudStreamApp.Companion.context
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import java.io.File

/** Where a clip was stopped or left, so that its page opens with this picture and not with the cover.
 * Only used on the main thread. */
object ClipStills {
    private const val MAX_FILES = 200
    private const val QUALITY = 85
    private val memory = LruCache<String, Bitmap>(4)

    private fun folder() = context?.let { File(it.cacheDir, "clip_stills").apply { mkdirs() } }
    private fun file(url: String) = folder()?.let { File(it, "${url.hashCode()}.jpg") }

    fun inMemory(url: String): Bitmap? = memory[url]

    fun of(url: String): Bitmap? = memory[url] ?: safe {
        file(url)?.takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path, com.lagradost.cloudstream3.utils.CoverMemory.savedFrameOptions()) }
            ?.also { memory.put(url, it) }
    }

    /** @param ratio Width by height of the video, a texture itself is stretched */
    fun remember(url: String, view: View?, ratio: Float) {
        val picture = safe { view?.let { pictureOf(it, ratio) } } ?: return
        memory.put(url, picture)
        val target = safe { file(url) } ?: return
        ioSafe {
            // Never half of a picture
            val part = File(target.path + ".part")
            part.outputStream().use { picture.compress(Bitmap.CompressFormat.JPEG, QUALITY, it) }
            part.renameTo(target)
            target.parentFile?.listFiles()?.sortedByDescending { it.lastModified() }
                ?.drop(MAX_FILES)?.forEach { it.delete() }
        }
    }

    fun forget(url: String) {
        memory.remove(url)
        safe { file(url)?.delete() }
    }

    private fun pictureOf(view: View, ratio: Float): Bitmap? {
        val width = view.width
        val height = view.height
        if (width == 0 || height == 0) return null
        if (view is TextureView) {
            if (ratio <= 0f) return null
            val isWide = ratio > width.toFloat() / height
            return view.getBitmap(
                if (isWide) (height * ratio).toInt() else width,
                if (isWide) height else (width / ratio).toInt()
            )
        }
        val drawable = (view as? ImageView)?.drawable ?: return null
        // The ones of the graphics memory can not be drawn here
        (drawable as? BitmapDrawable)?.bitmap?.let { return it.copy(Bitmap.Config.RGB_565, false) }
        if (drawable.intrinsicWidth <= 0 || drawable.intrinsicHeight <= 0) return null
        return Bitmap.createBitmap(
            drawable.intrinsicWidth, drawable.intrinsicHeight, Bitmap.Config.ARGB_8888
        ).also { drawable.draw(Canvas(it)) }
    }
}
