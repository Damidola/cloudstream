package com.lagradost.cloudstream3.ui.player

import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerQualityLabelsTest {
    private fun entry(quality: Int?, source: String = "Source", auto: Boolean = false) =
        PlayerQualityEntry(
            key = "$quality:$source:$auto",
            quality = quality,
            source = source,
            selected = false,
            auto = auto,
            select = {}
        )

    @Test
    fun uniqueQualitiesUseShortLabels() {
        assertEquals(
            listOf("1080p", "720p", "480p"),
            PlayerQualityLabels.build(listOf(entry(1080), entry(720), entry(480)))
        )
    }

    @Test
    fun duplicateQualitiesIncludeSource() {
        assertEquals(
            listOf("1080p · Alpha", "1080p · Beta", "720p"),
            PlayerQualityLabels.build(
                listOf(entry(1080, "Alpha 1080p"), entry(1080, "Beta"), entry(720, "Alpha"))
            )
        )
    }

    @Test
    fun unknownAndRepeatedSourcesRemainDistinguishable() {
        assertEquals(
            listOf("Auto", "Local file", "720p · Alpha", "720p · Alpha (2)"),
            PlayerQualityLabels.build(
                listOf(
                    entry(0, "Alpha", auto = true),
                    entry(null, "Local file"),
                    entry(720, "Alpha"),
                    entry(720, "Alpha")
                )
            )
        )
    }

    @Test
    fun verticalVideoUsesShorterDimension() {
        assertEquals(1080, PlayerQualityLabels.fromDimensions(1080, 1920))
        assertEquals(480, PlayerQualityLabels.fromDimensions(854, 480))
        assertEquals(720, PlayerQualityLabels.parse("Mirror 720p HLS"))
    }
}
