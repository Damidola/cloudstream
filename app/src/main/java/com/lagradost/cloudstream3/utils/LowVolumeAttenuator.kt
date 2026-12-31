package com.lagradost.cloudstream3.utils

import android.content.Context
import android.database.ContentObserver
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings

/**
 * Makes Android's lowest hardware volume step (~2x) quieter by attenuating ExoPlayer's
 * software gain when STREAM_MUSIC is at step 1 or 2, while leaving step >= 3 at full 1.0f.
 */
object LowVolumeAttenuator {
    fun scaleFor(context: Context?): Float {
        if (context == null) return 1.0f
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return 1.0f
        return when (am.getStreamVolume(AudioManager.STREAM_MUSIC)) {
            0 -> 0f
            1 -> 0.45f
            2 -> 0.72f
            else -> 1.0f
        }
    }

    class Watcher(context: Context, private val onChanged: (Float) -> Unit) {
        private val appContext = context.applicationContext
        private var lastScale = scaleFor(appContext)
        private var registered = false

        private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                val scale = scaleFor(appContext)
                if (scale != lastScale) {
                    lastScale = scale
                    onChanged(scale)
                }
            }
        }

        init {
            try {
                appContext.contentResolver.registerContentObserver(
                    Settings.System.CONTENT_URI,
                    true,
                    observer
                )
                registered = true
            } catch (_: Throwable) {
            }
        }

        fun stop() {
            if (!registered) return
            registered = false
            try {
                appContext.contentResolver.unregisterContentObserver(observer)
            } catch (_: Throwable) {
            }
        }
    }
}
