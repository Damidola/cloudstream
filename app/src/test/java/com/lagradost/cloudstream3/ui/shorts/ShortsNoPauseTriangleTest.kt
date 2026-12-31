package com.lagradost.cloudstream3.ui.shorts

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShortsNoPauseTriangleTest {
    private fun source(path: String): File =
        listOf(File("src/main/$path"), File("app/src/main/$path")).first { it.exists() }

    private fun adapter() = source("java/com/lagradost/cloudstream3/ui/shorts/ShortsAdapter.kt").readText()

    @Test
    fun shortsNeverShowTheCenterPlayTriangle() {
        val layout = source("res/layout/item_short.xml").readText()
        val icon = layout.substringAfter("android:id=\"@+id/short_paused\"").substringBefore("/>")
        assertTrue(layout.contains("short_paused"))
        assertTrue(icon.contains("android:visibility=\"gone\""))
        assertFalse(layout.contains("ic_baseline_play_arrow_24"))
        for (name in listOf("ShortsAdapter.kt", "ShortsFragment.kt")) {
            val code = source("java/com/lagradost/cloudstream3/ui/shorts/$name").readText()
            assertFalse(code.contains("shortPaused"))
            assertFalse(code.contains("flashPaused"))
        }
    }

    @Test
    fun singleTapStillPausesAndUnpausesTheVideo() {
        val code = adapter()
        val tap = code.substringAfter("shortVideo.setOnClickListener {").substringBefore("shortVideo.setOnTouchListener(videoSeek)")
        assertTrue(tap.contains("if (isWaiting)"))
        assertTrue(tap.contains("onPlay()"))
        assertTrue(tap.contains("isStopped = !isStopped"))
        assertTrue(tap.contains("update()"))
        assertTrue(tap.contains("if (!isStopped) revealAfterUnpause()"))
        assertTrue(code.contains("shortSeek.setOnTouchListener(barSeek)"))
    }
}
