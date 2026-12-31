package com.lagradost.cloudstream3.ui.settings

import android.os.Build
import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.BuildConfig
import com.lagradost.cloudstream3.CloudStreamApp.Companion.context
import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream4.AppSettings
import com.lagradost.cloudstream4.viewmodels.GithubFile
import com.lagradost.cloudstream4.viewmodels.GithubRepository
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Updates of this fork, from the releases of its own public repository */
object PlusReleases : GithubRepository {
    const val USERNAME = "Damidola"
    const val REPOSITORY = "cloudstream"

    private const val API = "https://api.github.com/"
    private const val TAG_PREFIX = "plus-"

    @Serializable
    private data class Asset(
        @JsonProperty("name") @SerialName("name") val name: String,
        @JsonProperty("browser_download_url") @SerialName("browser_download_url") val url: String,
        @JsonProperty("digest") @SerialName("digest") val digest: String? = null,
    )

    @Serializable
    private data class Release(
        @JsonProperty("tag_name") @SerialName("tag_name") val tagName: String,
        @JsonProperty("body") @SerialName("body") val body: String? = null,
        @JsonProperty("node_id") @SerialName("node_id") val nodeId: String,
        @JsonProperty("assets") @SerialName("assets") val assets: List<Asset>,
    )

    override suspend fun getRelease(
        userName: String,
        repository: String,
        prerelease: Boolean,
        prereleaseTag: String,
        contentType: String,
    ): GithubFile {
        val response = app.get(
            "${API}repos/$userName/$repository/releases/latest",
            headers = mapOf("Accept" to "application/vnd.github+json")
        )
        if (!response.isSuccessful) throw ErrorLoadingException("GitHub: HTTP ${response.code}")

        val latest = response.parsed<Release>()
        val build = latest.tagName.removePrefix(TAG_PREFIX).toIntOrNull()
            ?: throw ErrorLoadingException("Unknown release ${latest.tagName}")
        val apks = latest.assets.filter { it.name.endsWith(".apk") }
        val apk = apks.firstOrNull { it.name.contains(Build.SUPPORTED_ABIS.first()) }
            ?: apks.firstOrNull { it.name.contains("universal") }
            ?: throw ErrorLoadingException("No APK in ${latest.tagName}")

        val isNew = build > BuildConfig.PLUS_BUILD || build == BuildConfig.PLUS_BUILD &&
                latest.assets.any { it.name.endsWith(ApkUpdater.PROFILE_SUFFIX) } &&
                context?.let { ApkUpdater.needsProfile(AppSettings(it)) } == true

        return GithubFile(
            digest = apk.digest?.replace("sha256:", "SHA-256:"),
            downloadUrl = apk.url,
            // The same name as the installed version means that there is no update
            displayName = if (isNew) "+v" + (build - 238).coerceAtLeast(1)
            else BuildConfig.VERSION_NAME,
            changeLog = latest.body.orEmpty(),
            tagName = latest.tagName,
            nodeId = latest.nodeId
        )
    }

    // Only used for pre-releases, which this fork does not have
    override suspend fun getSha(userName: String, repository: String, tag: String): String =
        throw UnsupportedOperationException()
}
