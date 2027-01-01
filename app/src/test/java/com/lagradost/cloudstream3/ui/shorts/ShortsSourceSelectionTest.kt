package com.lagradost.cloudstream3.ui.shorts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShortsSourceSelectionTest {
    @Test
    fun emptySelectionMeansAllAvailableNonArchivedSources() {
        assertEquals(
            listOf("source-a", "source-c"),
            ShortsSourceSelection.resolve(
                available = listOf("source-a", "source-b", "source-c"),
                selected = emptyList(),
                archived = setOf("source-b"),
            )
        )
    }

    @Test
    fun explicitSelectionLimitsTheFeedToChosenSources() {
        assertEquals(
            listOf("source-b"),
            ShortsSourceSelection.resolve(
                available = listOf("source-a", "source-b", "source-c"),
                selected = setOf("source-b"),
                archived = emptySet(),
            )
        )
    }

    @Test
    fun archivedSourcesAreExcludedEvenWhenSelected() {
        assertEquals(
            listOf("source-a"),
            ShortsSourceSelection.resolve(
                available = listOf("source-a", "source-b"),
                selected = setOf("source-a", "source-b"),
                archived = setOf("source-b"),
            )
        )
    }

    @Test
    fun savedVideosAreAllowedUnderTheSameDefaultSelectionRules() {
        assertTrue(ShortsSourceSelection.allows("source-a", emptyList(), emptySet()))
        assertFalse(ShortsSourceSelection.allows("source-b", emptyList(), setOf("source-b")))
        assertFalse(ShortsSourceSelection.allows("source-c", setOf("source-a"), emptySet()))
        assertTrue(ShortsSourceSelection.allows("source-a", setOf("source-a"), emptySet()))
    }
}
