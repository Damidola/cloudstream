package com.lagradost.cloudstream3.utils

import android.content.Context
import coil3.SingletonImageLoader
import com.lagradost.cloudstream3.CloudStreamApp.Companion.context
import com.lagradost.cloudstream3.mvvm.safe
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** Pictures that have to be there when the app is opened again. The phone may clear the folder of
 * all other pictures whenever it needs space, but not this one. */
object KeptPictures {
    private const val FOLDER = "plus_pictures"

    /** Name of the picture and its file */
    private val files: ConcurrentHashMap<String, File> by lazy {
        val all = ConcurrentHashMap<String, File>()
        safe {
            for (group in context?.let { File(it.filesDir, FOLDER) }?.listFiles().orEmpty())
                for (file in group.listFiles().orEmpty())
                    if (!file.name.endsWith(".tmp")) all[file.name] = file
        }
        all
    }

    private fun nameOf(url: String) = "${url.hashCode().toUInt().toString(16)}_${url.length}"

    fun fileOf(url: String): File? = files[nameOf(url)]

    /** Copies those that were already loaded
     * @param isOnly The others of this group are not needed any longer */
    @Synchronized
    fun keep(context: Context, group: String, urls: Collection<String>, isOnly: Boolean) {
        safe {
            val folder = File(File(context.filesDir, FOLDER), group).apply { mkdirs() }
            val cache = SingletonImageLoader.get(context).diskCache ?: return@safe
            for (url in urls) {
                val name = nameOf(url)
                val file = File(folder, name)
                if (file.exists()) continue
                val temp = File(folder, "$name.tmp")
                val other = files[name]?.takeIf { it.exists() }
                if (other != null) other.copyTo(temp, overwrite = true)
                else cache.openSnapshot(url)?.use {
                    it.data.toFile().copyTo(temp, overwrite = true)
                } ?: continue
                if (temp.renameTo(file)) files[name] = file
            }
            if (!isOnly) return@safe
            val wanted = urls.mapTo(HashSet()) { nameOf(it) }
            for (file in folder.listFiles().orEmpty()) if (file.name !in wanted) {
                files.remove(file.name, file)
                file.delete()
            }
        }
    }
}
