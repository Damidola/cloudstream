package com.lagradost.cloudstream3.ui.search

import android.graphics.Bitmap
import androidx.core.graphics.scale
import coil3.size.Size
import coil3.transform.Transformation
import kotlin.math.abs

/** Some sites press the picture of a vertical video into a wide one. Everything in it is about three
 * times as wide as it is high then, which can be seen without knowing what it shows. */
object Squeezed {
    const val WIDTH = 160
    private const val MIN_STRETCH = 1.9f

    /** @param light How bright every pixel is, row by row
     * @return How much wider than high the things in the picture are, about 1 in a normal one */
    fun stretch(light: FloatArray, width: Int, height: Int): Float {
        if (width < 32 || height < 32) return 1f
        fun across(step: Int): Float {
            var sum = 0f
            for (y in 0 until height) for (x in 0 until width - step)
                sum += abs(light[y * width + x + step] - light[y * width + x])
            return sum / (height * (width - step))
        }

        fun down(step: Int): Float {
            var sum = 0f
            for (y in 0 until height - step) for (x in 0 until width)
                sum += abs(light[(y + step) * width + x] - light[y * width + x])
            return sum / (width * (height - step))
        }

        val most = width / 3
        val changes = FloatArray(most + 1) { if (it == 0) 0f else across(it) }
        // How far to go to the side until as much has changed as this far down
        val found = (2..5).map { step ->
            val wanted = down(step)
            // Nothing to see
            if (wanted < 1f) return 1f
            val end = (1..most).firstOrNull { changes[it] >= wanted }
            if (end == null) most.toFloat() / step
            else (end - 1 + (wanted - changes[end - 1]) /
                    (changes[end] - changes[end - 1]).coerceAtLeast(0.001f)) / step
        }.sorted()
        return (found[1] + found[2]) / 2
    }

    fun isSqueezed(light: FloatArray, width: Int, height: Int) =
        width > height && stretch(light, width, height) > MIN_STRETCH

    private fun isSqueezed(picture: Bitmap): Boolean {
        if (picture.width <= picture.height) return false
        val height = WIDTH * picture.height / picture.width
        if (height < 1) return false
        val small = picture.scale(WIDTH, height)
        val colors = IntArray(WIDTH * height)
        small.getPixels(colors, 0, WIDTH, 0, 0, WIDTH, height)
        if (small !== picture) small.recycle()
        val light = FloatArray(colors.size) {
            val color = colors[it]
            0.3f * (color shr 16 and 0xFF) + 0.59f * (color shr 8 and 0xFF) + 0.11f * (color and 0xFF)
        }
        return isSqueezed(light, WIDTH, height)
    }

    /** Vertical again, the card shows the middle of it */
    fun fix(picture: Bitmap): Bitmap =
        if (isSqueezed(picture)) picture.scale(picture.width * 9 / 16, picture.width) else picture

    fun isPossible(url: String?) = url?.contains("xrares.com/") == true

    /** What the cover with this address needs */
    fun transformationFor(url: String?): Transformation =
        if (isPossible(url)) TrimSqueezed else TrimBars
}

object TrimSqueezed : Transformation() {
    override val cacheKey = "TrimSqueezed"

    override suspend fun transform(input: Bitmap, size: Size): Bitmap =
        Squeezed.fix(TrimBars.transform(input, size))
}
