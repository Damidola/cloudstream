package com.cloudextensions.shorts

import com.lagradost.cloudstream3.app

class FYPTTProvider : WordPressShortsProvider() {
    override var name = "FYPTT"
    override var mainUrl = "https://fyptt.to"
    override fun shortsGenres(): Array<String> = GENRES

    override suspend fun extractVideosFromPage(url: String, html: String): List<Pair<String, Boolean>> {
        val fileId = FILE_ID_RE.find(html)?.groupValues?.get(1)
        if (fileId != null) {
            val playerHtml = runCatching {
                app.get("$mainUrl/fypttjwstrhls.php?fileid=$fileId", headers = mapOf("Referer" to url)).text
            }.getOrNull().orEmpty()
            val hls = HLS_RE.find(playerHtml.replace("\\/", "/"))?.value?.replace("&amp;", "&")
            if (hls != null) return listOf(hls to true)
        }
        return super.extractVideosFromPage(url, html)
    }

    companion object {
        private val FILE_ID_RE = Regex("fileid=([A-Za-z0-9_-]+)")
        private val HLS_RE = Regex("""https?://[^"'\s<>\\]+\.m3u8(?:\?[^"'\s<>\\]*)?""", RegexOption.IGNORE_CASE)
        private val GENRES = arrayOf(
            "all|All",
            "cat:6|Nudes",
            "cat:14|Boobs",
            "cat:35|NSFW",
            "cat:36|Thots",
            "cat:7|Sexy",
            "cat:8|Ass",
            "cat:37|XXX",
            "cat:318|Live",
            "cat:105|Pussy",
            "cat:1299|TikTok",
            "cat:499|Sex",
            "cat:851|Instagram",
            "cat:164|Fuck",
            "tag:101|nip & pussy slips",
            "tag:196|see through",
            "tag:174|buss it challenge",
            "tag:373|big bank",
            "tag:127|comic panel filter",
            "tag:226|bugs bunny",
            "tag:125|nude wap challenge",
            "tag:172|hai phut hon",
            "tag:102|wipe it down challenge",
            "tag:134|neon filter",
            "tag:123|naked my heart went oops",
        )
    }
}
