package com.lagradost.cloudstream3.ui.player

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class V51FavoritesSwipeTest {
    private fun match(title: Int?, phone: Boolean = true, local: Boolean = true) =
        FavoritesPageMatch.matches(
            titleRes = title,
            legacyFavoritesRes = 1,
            phoneFavoritesRes = 2,
            phone = phone,
            local = local,
        )

    @Test
    fun phoneLocalFavoritesAreRecognized() {
        assertTrue(match(2))
        assertTrue(match(1))
        assertFalse(match(3)) // Liked Shorts or another library folder
        assertFalse(match(null))
        assertFalse(match(2, local = false))
        assertFalse(match(2, phone = false))
    }

    @Test
    fun predominantlyVerticalSwipesNeverSeek() {
        for ((dx, dy) in listOf(0f to -200f, 150f to -200f, 200f to -200f, 0f to 200f, -160f to 200f)) {
            assertFalse(PlayerGestureHelper.isHorizontalSeekDirection(dx, dy))
            assertEquals(
                if (dy < 0f) -1 else 1,
                PlayerGestureHelper.classifyFavoritesVerticalSwipe(dx, dy, 48f)
            )
        }
        assertTrue(PlayerGestureHelper.isHorizontalSeekDirection(200f, 30f))
        assertEquals(0, PlayerGestureHelper.classifyFavoritesVerticalSwipe(200f, 30f, 48f))
        assertEquals(0, PlayerGestureHelper.classifyFavoritesVerticalSwipe(0f, -20f, 48f))
    }

    @Test
    fun swipingPlaysOtherFavoritesAndSupportsGoingBack() {
        val q = FavoritesSwipeQueue(listOf("a", "b", "c", "d", "b"), "a", { it }, Random(1))
        assertEquals(4, q.size)
        val seen = mutableSetOf("a")
        var previous = "a"
        repeat(3) {
            val next = q.nextRandom()!!
            assertNotEquals(previous, next)
            seen.add(next)
            previous = next
        }
        assertEquals(setOf("a", "b", "c", "d"), seen)
        assertNotEquals(previous, q.prevOrRandom())
        val reverse = FavoritesSwipeQueue(listOf("a", "b"), "a", { it }, Random(2))
        assertEquals("b", reverse.prevOrRandom())
    }
}
