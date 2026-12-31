package com.lagradost.cloudstream3.ui.shorts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShortsTitleTagsTest {
    @Test
    fun deduplicatesCaseInsensitivelyIgnoringHashes() {
        assertEquals(
            listOf("Threesome", "Lesbian", "Lolla Babe"),
            ShortsTitleTags.deduplicate(
                listOf("#Threesome", "threesome", " ##Lesbian ", "", "#", "#THREESOME", "Lolla Babe", "#lolla_babe")
            )
        )
    }

    @Test
    fun hashtagOnlyTitleIsHiddenAndMergedIntoTags() {
        val result = ShortsTitleTags.display(
            "#threesome #Lesbian #Shaved",
            listOf("THREESOME", "#Lesbian", "Shaved", "Lolla Babe", "Foxy Callista", "lesbian")
        )
        assertTrue(result.hideTitle)
        assertEquals(
            listOf("#threesome", "#Lesbian", "#Shaved", "#Lolla_Babe", "#Foxy_Callista"),
            result.tags
        )
        assertEquals(result.originalTags.size, result.tags.size)
    }

    @Test
    fun hashtagOnlyTitleMovesToTagsWhenTagsAreEmpty() {
        val result = ShortsTitleTags.display("#One #one #Two", emptyList())
        assertTrue(result.hideTitle)
        assertEquals(listOf("#One", "#Two"), result.tags)
    }

    @Test
    fun mixedTitleKeepsTextAndRemovesRepeatedTags() {
        val result = ShortsTitleTags.display(
            "Summer day #Beach #SUN",
            listOf("beach", "#sun", "Ocean", "ocean", "#Friends")
        )
        assertFalse(result.hideTitle)
        assertEquals(listOf("#Ocean", "#Friends"), result.tags)
    }

    @Test
    fun plainTitleAndEmptyTitleKeepTags() {
        val plain = ShortsTitleTags.display("A normal video", listOf("one", "two"))
        assertFalse(plain.hideTitle)
        assertEquals(listOf("#one", "#two"), plain.tags)

        val empty = ShortsTitleTags.display("", emptyList())
        assertFalse(empty.hideTitle)
        assertTrue(empty.tags.isEmpty())
    }

    @Test
    fun plainDuplicateTitleIsHidden() {
        val result = ShortsTitleTags.display("Lesbian, shaved", listOf("lesbian", "Shaved", "Other"))
        assertTrue(result.hideTitle)
        assertEquals(listOf("#Lesbian", "#shaved", "#Other"), result.tags)
    }

    @Test
    fun extractsUnicodeAdjacentAndPunctuatedHashtags() {
        assertEquals(
            listOf("Lolla_Babe", "Море", "dance", "été"),
            ShortsTitleTags.extractHashtags("Clip #Lolla_Babe,#Море #dance! #lolla_babe # #été…")
        )
        assertTrue(ShortsTitleTags.extractHashtags(null).isEmpty())
        assertTrue(ShortsTitleTags.extractHashtags("no tags here").isEmpty())
    }

    @Test
    fun cardSeedAddsTitleHashtagsToPartialTags() {
        assertEquals(
            listOf("threesome", "Lesbian", "Shaved", "Lolla_Babe"),
            ShortsTitleTags.seedTags(
                listOf("#threesome", "Lesbian"),
                "#Threesome #Shaved #Lolla_Babe"
            )
        )
        assertEquals(
            listOf("one", "two"),
            ShortsTitleTags.seedTags(emptyList(), "#one #Two".replace("Two", "two"))
        )
    }
}
