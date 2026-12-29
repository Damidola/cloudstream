package com.lagradost.cloudstream3.utils

import com.lagradost.cloudstream3.utils.OldBackup.SavedList
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The keys and values are the ones that the normal CloudStream writes */
class OldBackupTest {
    private fun video(name: String, url: String) = JSONObject()
        .put("bookmarkedTime", 5L).put("id", 1).put("latestUpdatedTime", 5L).put("name", name)
        .put("url", url).put("apiName", "Site").put("type", "NSFW")

    private fun backup(vararg values: Pair<String, String>) = JSONObject().put(
        "datastore", JSONObject().put("_String", JSONObject(mapOf(*values)))
            .put("_Int", JSONObject()).put("_Bool", JSONObject())
    ).put("settings", JSONObject()).toString()

    @Test
    fun findsTheVideosOfEveryProfile() {
        val lists = OldBackup.read(
            OldBackup.valuesOf(
                backup(
                    "data_store_helper/account_key_index" to "0",
                    "0/result_watch_state/11" to "0",
                    "0/result_watch_state_data/11" to video("a", "https://a.com/1").toString(),
                    "1/result_watch_state/12" to "0",
                    "1/result_watch_state_data/12" to video("b", "https://a.com/2").toString(),
                    "0/result_watch_state/13" to "3",
                    "0/result_watch_state_data/13" to video("c", "https://a.com/3").toString(),
                    // Its video is gone
                    "0/result_watch_state/14" to "0",
                )
            )
        )
        assertEquals(setOf("11", "12"), lists.getValue(SavedList.WATCHING).keys)
        assertEquals(1, lists.filterKeys { it != SavedList.WATCHING }.size)
    }

    @Test
    fun findsFavoritesAndWhatWasStarted() {
        val lists = OldBackup.read(
            OldBackup.valuesOf(
                backup(
                    "0/result_favorites_state_data/21" to
                            video("a", "https://a.com/1").put("favoritesTime", 7L).toString(),
                    "0/result_resume_watching_2/-22" to
                            JSONObject().put("parentId", -22).put("updateTime", 9L).toString(),
                    "download_header_cache/-22" to JSONObject().put("name", "b").put("id", -22)
                        .put("url", "https://a.com/2").put("apiName", "Site").put("type", "NSFW").toString(),
                )
            )
        )
        assertEquals(7L, lists.getValue(SavedList.FAVORITES).getValue("21").getLong("bookmarkedTime"))
        val started = lists.getValue(SavedList.CONTINUE).getValue("-22")
        assertEquals("b", started.getString("name"))
        assertEquals(9L, started.getLong("latestUpdatedTime"))
        assertTrue(OldBackup.read(OldBackup.valuesOf(backup("0/other/1" to "0"))).isEmpty())
    }

    @Test
    fun readsOurOwnCopies() {
        val saved = OldBackup.valuesOf(
            backup(
                "0/result_watch_state/31" to "6",
                "0/result_watch_state_data/31" to video("a", "https://a.com/1").toString(),
                "0/plus_liked_videos/-32" to video("b", "https://a.com/2").toString(),
            )
        )
        val lists = OldBackup.read(saved)
        assertEquals(setOf("31"), lists.getValue(SavedList.HIDDEN).keys)
        assertEquals(setOf("-32"), lists.getValue(SavedList.LIKED).keys)
    }

    @Test
    fun everyVideoIsOnlyInOneList() {
        fun header(url: String) = JSONObject().put("name", "n").put("url", url)
            .put("apiName", "Site").put("type", "NSFW").put("cacheTime", 4L).toString()

        val lists = OldBackup.read(
            OldBackup.valuesOf(
                backup(
                    "0/result_watch_state/1" to "0",
                    "0/result_watch_state_data/1" to video("a", "https://a.com/1").toString(),
                    "0/result_favorites_state_data/1" to video("a", "https://a.com/1").toString(),
                    "0/result_subscribed_state_data/2" to video("b", "https://a.com/2").toString(),
                    "download_header_cache/1" to header("https://a.com/1"),
                    "BACKUP_download_header_cache/3" to header("https://a.com/3"),
                    "download_header_cache/3" to header("https://a.com/3"),
                )
            )
        )
        assertEquals(
            mapOf(SavedList.WATCHING to 1, SavedList.SUBSCRIBED to 1, SavedList.HISTORY to 1),
            lists.mapValues { it.value.size }
        )
    }

    @Test
    fun keepsVideosThatMissSomething() {
        val video = OldBackup.bookmarkOf(
            JSONObject().put("name", "a").put("url", "https://a.com/1").put("apiName", "Site"), 7
        )
        assertEquals(7, video.id)
        assertEquals(null, video.posterUrl)
        assertEquals(null, video.year)
    }

    @Test
    fun usesTheNameThatTheSiteHasHere() {
        val sites = listOf(
            "1. Site" to "https://www.a.com", "Other" to "https://b.com",
            "1. Mover.live" to "https://mover9.site/"
        )
        val video = video("a", "https://a.com/1")
        assertTrue(OldBackup.useNamesOf(sites, video))
        assertEquals("1. Site", video.getString("apiName"))
        // The site has moved since then
        val moved = video("a", "https://mover7.net/video/1").put("apiName", "Mover")
        assertTrue(OldBackup.useNamesOf(sites, moved))
        assertEquals("1. Mover.live", moved.getString("apiName"))
        assertEquals("https://mover9.site/video/1", moved.getString("url"))
        // Not installed here
        val unknown = video("a", "https://c.com/1").put("apiName", "Unknown")
        assertFalse(OldBackup.useNamesOf(sites, unknown))
        assertEquals("Unknown", unknown.getString("apiName"))
    }
}
