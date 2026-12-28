package com.lagradost.cloudstream3.plugins

import com.lagradost.cloudstream3.ui.settings.extensions.RepositoryData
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
    fun movesToTheNewAddress() {
        val old = DefaultRepository.oldUrl
        val url = DefaultRepository.url
        assertTrue(old.startsWith("https://") && old.endsWith("/repo.json") && old != url)

        val other = RepositoryData("Other", "https://example.com/repo.json")
        val moved = DefaultRepository.moved(listOf(RepositoryData("Mine", old), other))
        assertEquals(listOf(url, other.url), moved.map { it.url })
        val both = listOf(RepositoryData("Mine", old), other, RepositoryData("New", url))
        assertEquals(2, DefaultRepository.moved(both).size)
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
