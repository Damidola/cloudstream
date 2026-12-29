package com.lagradost.cloudstream3.services

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.PendingIntentCompat
import androidx.core.app.ServiceCompat
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.mvvm.safe

/** Android closes an app soon after another one was opened, and then it has to start again. With
 * this it stays in the memory for a while, exactly as it was. It does nothing else. */
class KeepAliveService : Service() {
    companion object {
        private const val CHANNEL = "cloudstream3.keep.alive"
        private const val NOTIFICATION = 917194233
        private const val KEEP_MS = 30 * 60_000L

        /** Call this when the app is no longer on screen */
        fun start(context: Context) {
            // Not as a foreground service yet, as coming back at once must be able to stop it
            safe { context.startService(Intent(context, KeepAliveService::class.java)) }
        }

        fun stop(context: Context) {
            safe { context.stopService(Intent(context, KeepAliveService::class.java)) }
        }
    }

    private val handler = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            NotificationManagerCompat.from(this).createNotificationChannel(
                NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_LOW)
                    .setName(getString(R.string.keep_alive)).setShowBadge(false).build()
            )
            val open = PendingIntentCompat.getActivity(
                this, 0, Intent(this, MainActivity::class.java), 0, false
            )
            val notification = NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_baseline_play_arrow_24)
                .setContentTitle(getString(R.string.keep_alive_text))
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setVisibility(NotificationCompat.VISIBILITY_SECRET)
                .setSilent(true).setShowWhen(false).setOngoing(true)
                .setContentIntent(open).build()
            ServiceCompat.startForeground(
                this, NOTIFICATION, notification,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
            )
            handler.removeCallbacksAndMessages(null)
            handler.postDelayed({ stopSelf() }, KEEP_MS)
        } catch (t: Throwable) {
            // Not allowed on this phone, then it is like before
            logError(t)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    /** It was closed on purpose */
    override fun onTaskRemoved(rootIntent: Intent?) {
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
