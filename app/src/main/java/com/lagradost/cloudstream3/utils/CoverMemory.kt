package com.lagradost.cloudstream3.utils

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Build.VERSION.SDK_INT
import android.widget.ImageView
import coil3.BitmapImage
import coil3.Extras
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.BitmapFactoryDecoder
import coil3.decode.DecodeResult
import coil3.decode.Decoder
import coil3.decode.StaticImageDecoder
import coil3.fetch.SourceFetchResult
import coil3.getExtra
import coil3.request.ImageRequest
import coil3.request.Options
import coil3.request.allowRgb565
import coil3.request.bitmapConfig
import coil3.size.Dimension
import coil3.size.Precision
import coil3.size.Scale
import coil3.size.Size
import coil3.size.SizeResolver
import coil3.size.ViewSizeResolver
import coil3.transform.Transformation
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlin.coroutines.coroutineContext

/** Covers without transparency need only two bytes per pixel instead of four.
 * Coil itself turns this off when a request has transformations, and Android does not use it
 * when decoding hardware bitmaps. The covers are therefore decoded in software and get their
 * transformations here, before Coil stores them in the memory cache. */
internal object CoverMemory {
    private class Spec(val transformation: Transformation?)

    private val key = Extras.Key<Spec?>(default = null)

    fun ImageRequest.Builder.compactCover(transformation: Transformation? = null) = apply {
        extras[key] = Spec(transformation)
        allowRgb565(true)
    }

    /** The size of the view that shows the cover, also for views that Coil would load in full size */
    fun ImageRequest.Builder.compactCover(view: ImageView, transformation: Transformation? = null) =
        apply {
            compactCover(transformation)
            val resolver = ViewSizeResolver(view)
            size(SizeResolver {
                val size = resolver.size()
                // A view with two undefined dimensions would decode the whole source picture
                if (size.width !is Dimension.Pixels && size.height !is Dimension.Pixels) {
                    val metrics = view.resources.displayMetrics
                    Size(metrics.widthPixels.coerceAtLeast(1), metrics.heightPixels.coerceAtLeast(1))
                } else size
            })
            scale(
                when (view.scaleType) {
                    ImageView.ScaleType.FIT_START,
                    ImageView.ScaleType.FIT_CENTER,
                    ImageView.ScaleType.FIT_END,
                    ImageView.ScaleType.CENTER_INSIDE -> Scale.FIT
                    else -> Scale.FILL
                }
            )
            // Never make a small picture bigger, that only costs memory
            precision(Precision.INEXACT)
        }

    /** Covers are kept a little smaller than the view that shows them, which saves about a fifth
     * of their memory. The size of the request and its memory key stay the same, so a cover that
     * was loaded ahead is still the one its card finds. */
    private const val COVER_SCALE = 0.9f

    fun compact(bitmap: Bitmap): Bitmap {
        if (SDK_INT >= 26 && bitmap.config == Bitmap.Config.HARDWARE) return bitmap
        return try {
            if (bitmap.hasAlpha() && hasTransparency(bitmap)) return bitmap
            val width = (bitmap.width * COVER_SCALE).toInt().coerceAtLeast(1)
            val height = (bitmap.height * COVER_SCALE).toInt().coerceAtLeast(1)
            if (bitmap.config == Bitmap.Config.RGB_565 && width == bitmap.width &&
                height == bitmap.height
            ) return bitmap
            val output = Bitmap.createBitmap(width, height, Bitmap.Config.RGB_565)
            output.density = bitmap.density
            val paint = Paint(Paint.DITHER_FLAG)
            Canvas(output).drawBitmap(
                bitmap, null, android.graphics.Rect(0, 0, width, height),
                paint.apply { isFilterBitmap = true }
            )
            output
        } catch (_: OutOfMemoryError) {
            bitmap
        }
    }

    private fun hasTransparency(bitmap: Bitmap): Boolean {
        val row = IntArray(bitmap.width)
        for (y in 0 until bitmap.height) {
            bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
            for (pixel in row) if (pixel ushr 24 != 255) return true
        }
        return false
    }

    fun savedFrameOptions() = android.graphics.BitmapFactory.Options().apply {
        inPreferredConfig = Bitmap.Config.RGB_565
    }

    class Factory(private val useBitmapFactory: Boolean = false) : Decoder.Factory {
        private val parallelism = Semaphore(4)
        private val fallback = BitmapFactoryDecoder.Factory(parallelismLock = parallelism)

        override fun create(
            result: SourceFetchResult,
            options: Options,
            imageLoader: ImageLoader,
        ): Decoder? {
            val spec = options.getExtra(key) ?: return null
            val originalHardware = SDK_INT >= 26 && options.bitmapConfig == Bitmap.Config.HARDWARE
            val extras = options.extras.newBuilder()
                .set(Extras.Key.bitmapConfig, Bitmap.Config.ARGB_8888)
                .set(Extras.Key.allowRgb565, true)
                .build()
            val compactOptions = options.copy(extras = extras)
            val delegate = (
                if (SDK_INT >= 29 && !useBitmapFactory)
                    StaticImageDecoder.Factory(parallelismLock = parallelism)
                        .create(result, compactOptions, imageLoader)
                else null
                ) ?: fallback.create(result, compactOptions, imageLoader)

            return Decoder {
                val decoded = delegate.decode() ?: return@Decoder null
                val image = decoded.image
                if (image !is BitmapImage) return@Decoder decoded
                var bitmap = image.bitmap
                spec.transformation?.let {
                    bitmap = it.transform(bitmap, options.size)
                    coroutineContext.ensureActive()
                }
                bitmap = compact(bitmap)
                // Keep transparent pictures in the graphics memory if they were there before
                if (originalHardware && bitmap.config != Bitmap.Config.RGB_565 &&
                    SDK_INT >= 28 && bitmap.config != Bitmap.Config.HARDWARE
                ) {
                    try {
                        bitmap.copy(Bitmap.Config.HARDWARE, false)?.let { bitmap = it }
                    } catch (_: OutOfMemoryError) {
                    }
                }
                if (bitmap === image.bitmap) decoded
                else DecodeResult(bitmap.asImage(), decoded.isSampled)
            }
        }
    }
}
