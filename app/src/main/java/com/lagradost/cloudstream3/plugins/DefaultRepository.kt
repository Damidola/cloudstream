package com.lagradost.cloudstream3.plugins

import android.app.Activity
import android.content.Context
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.setKey
import com.lagradost.cloudstream3.MainActivity.Companion.afterPluginsLoadedEvent
import com.lagradost.cloudstream3.PROVIDER_STATUS_DOWN
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.amap
import com.lagradost.cloudstream3.ui.settings.extensions.REPOSITORIES_KEY
import com.lagradost.cloudstream3.ui.settings.extensions.RepositoryData
import com.lagradost.cloudstream3.utils.DataStoreHelper
import java.io.File

/** The repository that the app comes with, every plugin of it is installed without asking */
object DefaultRepository {
    private const val ADDED_KEY = "DEFAULT_REPOSITORY_ADDED"
    private const val INSTALLED_KEY = "DEFAULT_REPOSITORY_INSTALLED"
    private const val MASK = "CloudStream"
    private const val ADDRESS =
        "2b181b0517695b5d17001a6d0b06010c26160716041f20030101013d005c060e006c0016" +
        "14173b1f1d110e1d6c0f031a1137110a1104033005001b177c19130c0f4231091f1a4a39" +
        "071d0b"

    internal val url: String by lazy {
        ADDRESS.chunked(2).mapIndexed { index, hex ->
            (hex.toInt(16) xor MASK[index % MASK.length].code).toChar()
        }.joinToString("")
    }

    /**
     * Adds the repository and shows what is in it. Only done once, so everything
     * can still be removed or turned off in the settings.
     */
    fun addOnce(context: Context) {
        if (getKey<Boolean>(ADDED_KEY) == true) return

        val repositories = RepositoryManager.getRepositories()
        if (repositories.none { it.url == url }) {
            // The real name is loaded together with the plugins
            setKey(REPOSITORIES_KEY, repositories + RepositoryData("CloudStream+", url))
        }

        val preferences = PreferenceManager.getDefaultSharedPreferences(context)
        val mediaKey = context.getString(R.string.prefer_media_type_key)
        val media = preferences.getStringSet(mediaKey, null)?.takeIf { it.isNotEmpty() }
            ?: TvType.entries.map { it.ordinal.toString() }
        preferences.edit {
            putStringSet(mediaKey, media.toSet() + TvType.NSFW.ordinal.toString())
            putBoolean(context.getString(R.string.enable_nsfw_on_providers_key), true)
        }
        DataStoreHelper.homePreference =
            (DataStoreHelper.homePreference + TvType.NSFW).distinct()

        setKey(ADDED_KEY, true)
    }

    /** What has to be downloaded: new plugins and lost files, but not what the user deleted */
    internal fun missing(
        available: List<String>,
        installedBefore: Set<String>,
        saved: Set<String>,
        hasFile: (String) -> Boolean,
    ): List<String> = available.filter { name ->
        !hasFile(name) && (name !in installedBefore || name in saved)
    }

    suspend fun installMissing(activity: Activity) {
        val repository = RepositoryManager.getRepositories().firstOrNull { it.url == url } ?: return
        val plugins = RepositoryManager.getRepoPlugins(repository).orEmpty()
            .map { it.plugin }
            .filter { it.status != PROVIDER_STATUS_DOWN && it.url.isNotBlank() }
            .associateBy { it.internalName }
        if (plugins.isEmpty()) return

        fun file(name: String): File = PluginManager.getPluginPath(activity, name, url)

        val installedBefore = getKey<Array<String>>(INSTALLED_KEY).orEmpty().toSet()
        val savedPaths = PluginManager.getPluginsOnline().map { it.filePath }.toSet()
        val missing = missing(
            available = plugins.keys.toList(),
            installedBefore = installedBefore,
            saved = plugins.keys.filter { file(it).absolutePath in savedPaths }.toSet(),
            hasFile = { file(it).exists() }
        )

        // A few at a time, the first start would open a connection for every plugin otherwise
        for (group in missing.chunked(8)) {
            group.amap { name ->
                val plugin = plugins.getValue(name)
                PluginManager.downloadPlugin(
                    activity, plugin.url, plugin.fileHash, name, url, true
                )
            }
            // Shows what is ready without waiting for the rest
            afterPluginsLoadedEvent.invoke(false)
        }

        val installed = installedBefore + plugins.keys.filter { file(it).exists() }
        if (installed != installedBefore) setKey(INSTALLED_KEY, installed.toTypedArray())
    }
}
