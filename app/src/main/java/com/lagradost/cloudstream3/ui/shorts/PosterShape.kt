package com.lagradost.cloudstream3.ui.shorts

import kotlin.math.abs

/** Guesses from the picture of a card if its video is vertical. Sites fill the sides of the wide
 * picture with black or with a blurred copy, so there is hardly any detail left and right. */
object PosterShape {
    private const val COLUMNS = 24

    /** Titles of videos from a phone often say it */
    private val phoneTitle = Regex(
        "(?iu)vertical|tik[ -]?tok|snapchat|\\b(?:selfie|reels?|shorts|iphone|periscope)\\b|" +
                "вертикал|тик[ -]?ток|селфи|снапчат|на телефон|сторис"
    )

    /** @param shape What [guess] says
     * @return Above 0 if something says that the video is vertical */
    fun mark(shape: Int, title: String) =
        2 * shape + if (phoneTitle.containsMatchIn(title)) 1 else 0

    /** So many of [all] are worth a look: those with a mark, but at least [wanted] */
    fun <T> best(all: List<Pair<T, Int>>, wanted: Int): List<T> =
        all.sortedByDescending { it.second }
            .take(maxOf(wanted, all.count { it.second > 0 })).map { it.first }

    /** @param light Brightness of a pixel from 0 to 255
     * @return 1 most likely, 0 unknown, -1 most likely not */
    fun guess(width: Int, height: Int, light: (Int, Int) -> Int): Int {
        if (width < COLUMNS || height < COLUMNS) return 0
        if (height > width) return 1
        // How much every part changes from one pixel to the next
        val details = DoubleArray(COLUMNS) { column ->
            val from = column * width / COLUMNS
            val to = ((column + 1) * width / COLUMNS).coerceAtMost(width - 1)
            var sum = 0L
            var count = 0
            for (y in 0 until height - 1 step 2) for (x in from until to) {
                val here = light(x, y)
                sum += abs(light(x + 1, y) - here) + abs(light(x, y + 1) - here)
                count++
            }
            if (count == 0) 0.0 else sum.toDouble() / count
        }
        val side = COLUMNS / 5
        val left = details.take(side).average()
        val right = details.takeLast(side).average()
        val middle = details.toList().subList(COLUMNS / 2 - 3, COLUMNS / 2 + 3).average()
        if (middle < 2) return 0
        return when {
            maxOf(left, right) < middle * 0.28 -> 1
            // A normal picture has something everywhere
            minOf(left, right) > middle * 0.5 -> -1
            else -> 0
        }
    }
}
