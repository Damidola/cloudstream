package com.lagradost.cloudstream3.plugins

import org.junit.Assert.assertEquals
import org.junit.Test

class RepositoryUrlTest {
    private val raw = "https://raw.githubusercontent.com/user/repo/main/repo.json"

    @Test
    fun findsTheLinkInCopiedText() {
        for (text in listOf(
            raw, " $raw\n", "\u200B$raw", "\"$raw\"", "My plugins: $raw",
            "raw.githubusercontent.com/user/repo/main/repo.json",
            "https://github.com/user/repo/blob/main/repo.json",
            "github.com/user/repo/raw/main/repo.json",
        )) assertEquals(raw, RepositoryManager.cleanRepoUrl(text))
    }

    @Test
    fun keepsEverythingElse() {
        for (text in listOf("shortcode", "!code", "cloudstreamrepo://example.com/repo.json"))
            assertEquals(text, RepositoryManager.cleanRepoUrl(text))
    }
}
