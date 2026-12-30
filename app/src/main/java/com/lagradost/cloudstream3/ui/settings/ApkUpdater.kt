package com.lagradost.cloudstream3.ui.settings

import android.annotation.SuppressLint
import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import androidx.core.content.FileProvider
import com.lagradost.cloudstream3.BuildConfig
import com.lagradost.cloudstream3.CommonActivity
import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.MainActivity.Companion.deleteFileOnExit
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.mvvm.safeAsync
import com.lagradost.cloudstream3.receivers.PackageInstallerStatusReceiver
import com.lagradost.cloudstream3.utils.PlusSettings
import com.lagradost.cloudstream4.AppSettings
import com.lagradost.cloudstream4.viewmodels.AppUpdater
import com.lagradost.cloudstream4.viewmodels.DigestPair
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.DigestException
import java.security.MessageDigest
import java.util.zip.ZipInputStream

object ApkUpdater : AppUpdater {
    private const val APP_UPDATE_NAME = "CloudStream"
    private const val APP_UPDATE_SUFFIX = "apk"
    private const val TRANSFER_BUFFER_SIZE = 256 * 1024
    const val PROFILE_SUFFIX = ".dm"
    private const val PROFILE_TIMEOUT_MS = 10_000L
    private const val INSTALL_MS = 60 * 60 * 1000L
    const val EXTRA_FILE = "installed_file"

    @Throws
    override suspend fun update(
        settings: AppSettings,
        url: String,
        digest: DigestPair?,
        downloadProgress: (Long, Long?) -> Unit
    ) {
        val activity = CommonActivity.activity ?: throw ErrorLoadingException("No activity found")
        clearOldFiles(activity)
        CommonActivity.showToast(R.string.update_notification_downloading)

        val file = downloadFast(activity, url, digest, downloadProgress)
        if (file != null) {
            if (settings.updates.apkInstaller.get() == 0) {
                // Installing without a wildcard .dm profile lets PackageInstaller finish in a few
                // seconds instead of blocking on full-APK dex2oat compilation.
                install(activity, file, profile = null)
            } else openApk(activity, file)
            return
        }

        val request = app.get(url)
        val length = request.size
        val body = request.body
        body.use { body ->
            val length = length ?: body.contentLength()
            val readStream = body.byteStream()

            when (settings.updates.apkInstaller.get()) {
                0 -> {
                    packageInstallerDownloader(
                        activity,
                        readStream,
                        length,
                        digest,
                        downloadProgress = downloadProgress
                    )
                }

                else -> {
                    legacyDownloader(activity, readStream, length, digest, downloadProgress)
                }
            }
        }
    }

    /** No longer forces a profile reinstall; Android compiles hot paths in the background. */
    fun needsProfile(settings: AppSettings) = false

    /** Which parts of the app are used all the time. With it the phone compiles them while it
     * installs the app, otherwise everything lags after every update until it has done that on its
     * own at night. */
    private suspend fun loadProfile(url: String): ByteArray? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || !url.endsWith(".apk")) return null
        return withTimeoutOrNull(PROFILE_TIMEOUT_MS) {
            safeAsync {
                val response = app.get(url.removeSuffix(".apk") + PROFILE_SUFFIX)
                if (!response.isSuccessful) return@safeAsync null
                withContext(Dispatchers.IO) { response.body.bytes() }.takeIf { isProfile(it) }
            }
        }
    }

    private fun isProfile(bytes: ByteArray): Boolean = safe {
        ZipInputStream(bytes.inputStream()).use { zip ->
            generateSequence { zip.nextEntry }.any { it.name == "primary.prof" }
        }
    } ?: false

    /** @param profile Without it the app is installed in the normal way */
    suspend fun install(context: Context, file: File, profile: ByteArray?) {
        if (profile != null) try {
            file.inputStream().use {
                packageInstallerDownloader(
                    context, it, file.length(), null, profile, file
                ) { _, _ -> }
            }
            // It is needed again if the phone does not like the profile
            return
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            logError(t)
        }
        file.inputStream().use {
            // Everything is already here
            packageInstallerDownloader(context, it, file.length(), null) { _, _ -> }
        }
        file.delete()
    }

    /** Files that an installation has left behind */
    fun clearInstalled(context: Context) {
        val limit = System.currentTimeMillis() - INSTALL_MS
        context.cacheDir.listFiles()?.filter {
            it.name.startsWith(APP_UPDATE_NAME) && it.extension == APP_UPDATE_SUFFIX &&
                    it.lastModified() < limit
        }?.forEach { it.delete() }
    }

    /** @return null if it has to be downloaded in the normal way */
    private suspend fun downloadFast(
        activity: Activity,
        url: String,
        digest: DigestPair?,
        downloadProgress: (Long, Long?) -> Unit
    ): File? = withContext(Dispatchers.IO) {
        val file = File.createTempFile(APP_UPDATE_NAME, ".$APP_UPDATE_SUFFIX")
        try {
            // Parts of the installed version are only safe to use if the result can be verified
            val installed = digest?.let { File(activity.applicationInfo.sourceDir) }
            FastDownload(app.baseClient, url).download(file, installed, downloadProgress)
            if (digest == null || isFileDigest(file, digest)) return@withContext file
            Log.w("ApkUpdater", "The file put together from parts is not the same")
        } catch (e: CancellationException) {
            file.delete()
            throw e
        } catch (t: Throwable) {
            logError(t)
        }
        file.delete()
        null
    }

    fun clearOldFiles(activity: Activity) {
        // Delete old files
        activity.cacheDir.listFiles()?.filter {
            it.name.startsWith(APP_UPDATE_NAME) && it.extension == APP_UPDATE_SUFFIX
        }?.forEach {
            deleteFileOnExit(it)
        }
    }

    /** https://medium.com/@solrudev/painless-building-of-an-android-package-installer-app-d5a09b5df432 */
    @SuppressLint("RequestInstallPackagesPolicy")
    @Throws
    suspend fun packageInstallerDownloader(
        activity: Context,
        readStream: InputStream,
        length: Long?,
        digest: DigestPair?,
        profile: ByteArray? = null,
        /** Installed again without the [profile] if that does not work */
        file: File? = null,
        downloadProgress: (Long, Long?) -> Unit,
    ) = withContext(Dispatchers.IO) {
        var sessionId: Int? = null
        val packageInstaller = activity.packageManager.packageInstaller
        try {
            val installParams =
                PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                installParams.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
            if (length != null) {
                installParams.setSize(length)
            }

            sessionId = packageInstaller.createSession(installParams)
            val session = packageInstaller.openSession(sessionId)

            // We do not need to buffer this because transfer has large writes
            // The profile belongs to the file with the same name
            val name = if (profile == null) activity.packageName else "base.apk"
            session.openWrite(name, 0, length ?: -1L)
                .use { writeStream ->
                    transfer(writeStream, readStream, length, downloadProgress, digest)
                    session.fsync(writeStream)
                }
            if (profile != null) session.openWrite("base.dm", 0, profile.size.toLong()).use {
                it.write(profile)
                session.fsync(it)
            }

            val receiverIntent = Intent(activity, PackageInstallerStatusReceiver::class.java)
            if (profile != null && file != null) receiverIntent.putExtra(EXTRA_FILE, file.path)
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val receiverPendingIntent =
                PendingIntent.getBroadcast(activity, 0, receiverIntent, flags)

            // The app is closed by the installation, so this has to be saved before
            if (profile != null) PlusSettings.isProfiled = true
            // Avoid delayed updates, and just commit instantly
            session.commit(receiverPendingIntent.intentSender)
            session.close()
        } catch (t: Throwable) {
            sessionId?.let { sessionId ->
                packageInstaller.abandonSession(sessionId)
            }
            throw t
        }
    }

    /**
     * Write the "readStream" to the "writeStream", while notifying the "downloadProgress" and
     * calculating the digest
     *
     * ------------------------------------------------------------------------------------------
     *
     * throws a DigestException if the Digest can be calculated (non-null + correct algorithm),
     * and is mismatched
     *
     * throws a CancellationException if canceled, but may not be "instant" if the read is blocking
     *
     * throws IOException and similar for reading
     *
     * ------------------------------------------------------------------------------------------
     *
     * In case of crashes from the digest, we ignore it as we do not want to "block" someone from
     * updating if they got a broken OS without the desired algorithm or implementation.
     *
     * This is because a malicious CDN should not be able to "crash" the algorithm, but a broken
     * OS will. And recovering from a broken OS by ignoring it is better than refusing it.
     * */
    @Throws
    suspend fun transfer(
        writeStream: OutputStream,
        readStream: InputStream,
        length: Long?,
        downloadProgress: (Long, Long?) -> Unit,
        digest: DigestPair?,
    ) = withContext(Dispatchers.IO) {
        val md = digest?.algorithm?.let { digestAlgorithm ->
            safe {
                MessageDigest.getInstance(digestAlgorithm)
            }
        }

        val context = currentCoroutineContext()
        val buffer = ByteArray(TRANSFER_BUFFER_SIZE)
        var read: Int
        var transferred: Long = 0
        var lastProgress = 0L
        while ((readStream.read(buffer, 0, TRANSFER_BUFFER_SIZE)
                .also { read = it }) >= 0
        ) {
            writeStream.write(buffer, 0, read)

            safe {
                md?.update(buffer, 0, read)
            }

            transferred += read.toLong()
            // Drawing the progress after every read is slower than the download itself
            val now = System.nanoTime()
            if (now - lastProgress > 100_000_000L || transferred == length) {
                lastProgress = now
                downloadProgress(transferred, length)
            }
            context.ensureActive()
        }
        writeStream.flush()

        val check = safe { md?.digest() }
        if (check != null && !check.contentEquals(digest?.digest)) {
            throw DigestException("Mismatched digest on transfer ${digest?.algorithm} : ${check.toHexString()} / ${digest?.digest?.toHexString()}")
        }
    }

    /**
     * Returns true if we have a non-null digest that matches a digest on the specified existing file
     * */
    suspend fun isFileDigest(file: File, digest: DigestPair?): Boolean {
        if (digest == null) {
            return false
        }
        try {
            val fileDigest = calculateDigest(
                digestAlgorithm = digest.algorithm,
                readStream = file.inputStream()
            )
            return fileDigest != null && digest.digest.contentEquals(fileDigest)
        } catch (_: Throwable) {
            // File not found/security/read issues, not very useful errors
        }
        return false
    }

    /**
     * Calculates the digest of a stream with the specified algorithm, use transfer instead if
     * you already download something.
     *
     * Will throw read errors
     * Will return null if the algorithm is null or does not exist/has some error
     * */
    @Throws
    suspend fun calculateDigest(digestAlgorithm: String?, readStream: InputStream) =
        withContext(Dispatchers.IO) {
            if (digestAlgorithm == null) return@withContext null

            val md =
                safe {
                    MessageDigest.getInstance(digestAlgorithm)
                } ?: return@withContext null

            val context = currentCoroutineContext()
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            var read: Int
            while ((readStream.read(buffer, 0, DEFAULT_BUFFER_SIZE)
                    .also { read = it }) >= 0
            ) {
                try {
                    md.update(buffer, 0, read)
                } catch (_: Throwable) {
                    return@withContext null
                }
                context.ensureActive()
            }
            return@withContext safe { md.digest() }
        }

    @Throws
    suspend fun legacyDownloader(
        activity: Activity,
        readStream: InputStream,
        length: Long?,
        digest: DigestPair?,
        downloadProgress: (Long, Long?) -> Unit
    ) = withContext(Dispatchers.IO) {
        val downloadedFile = File.createTempFile(APP_UPDATE_NAME, ".$APP_UPDATE_SUFFIX")

        // We do not need to buffer this because transfer has large writes
        downloadedFile.outputStream().use { writeStream ->
            transfer(writeStream, readStream, length, downloadProgress, digest)
        }

        openApk(activity, downloadedFile)
    }

    fun openApk(context: Context, file: File) {
        val contentUri = FileProvider.getUriForFile(
            context, BuildConfig.APPLICATION_ID + ".provider", file
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true)
            data = contentUri
        }
        context.startActivity(installIntent)
    }
}