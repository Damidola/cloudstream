package com.lagradost.cloudstream3.plugins

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DefaultRepositoryTest {
    @Test
    fun addressIsReadable() {
        val url = DefaultRepository.url
        assertTrue(url.startsWith("https://") && url.endsWith("/repo.json"))
        assertEquals(url, RepositoryManager.cleanRepoUrl(url))
    }

    @Test
    fun installsNewAndLostPluginsButNotDeletedOnes() {
        val missing = DefaultRepository.missing(
            available = listOf("new", "lost", "deleted", "present"),
            installedBefore = setOf("lost", "deleted", "present"),
            saved = setOf("lost", "present"),
            hasFile = { it == "present" }
        )
        assertEquals(listOf("new", "lost"), missing)
    }
}
