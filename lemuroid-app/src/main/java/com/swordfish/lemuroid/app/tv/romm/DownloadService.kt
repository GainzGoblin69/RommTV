package com.swordfish.lemuroid.app.tv.romm

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.swordfish.lemuroid.R
import timber.log.Timber

/**
 * Keeps a game download going while you use another app or the screen is off: without it, Android closes the app
 * partway through a big one. It only holds the app open and shows the progress; GameDetailActivity downloads.
 */
class DownloadService : Service() {
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        runCatching {
            ServiceCompat.startForeground(this, ID, notification(this, 0, 0), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            if (wake == null) {
                wake =
                    (getSystemService(Context.POWER_SERVICE) as PowerManager)
                        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RommTV:download").apply { acquire(MAX_MILLIS) }
                @Suppress("DEPRECATION")
                wifi =
                    (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
                        .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "RommTV:download").apply { acquire() }
            }
        }.onFailure {
            Timber.w(it, "Couldn't keep the download going in the background")
            stopSelf()
        }
        return START_NOT_STICKY
    }

    /** Android 15 allows about six hours of this a day; the download itself carries on while the app is open. */
    override fun onTimeout(
        startId: Int,
        fgsType: Int,
    ) = stopSelf()

    override fun onDestroy() {
        runCatching { wake?.takeIf { it.isHeld }?.release() }
        runCatching { wifi?.takeIf { it.isHeld }?.release() }
        super.onDestroy()
    }

    companion object {
        private const val ID = 7301
        private const val READY_ID = 7302
        private const val CHANNEL = "game_downloads"
        private const val MAX_MILLIS = 6 * 60 * 60 * 1000L

        @Volatile
        private var title = ""

        @Volatile
        private var gameId = -1

        @Volatile
        private var running = false

        private var shownAt = 0L

        fun start(
            context: Context,
            game: String,
            id: Int,
        ) {
            title = game
            gameId = id
            runCatching {
                // Plain startService: the app is on screen here, and a download that ends at once may stop it right away
                context.startService(Intent(context, DownloadService::class.java))
                running = true
            }.onFailure { Timber.w(it, "Couldn't keep the download going in the background") }
        }

        fun stop(context: Context) {
            if (!running) return
            running = false
            context.stopService(Intent(context, DownloadService::class.java))
        }

        fun progress(
            context: Context,
            done: Long,
            total: Long,
        ) {
            val now = System.currentTimeMillis()
            if (!running || now - shownAt < 2_000) return
            shownAt = now
            runCatching {
                (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(ID, notification(context, done, total))
            }
        }

        /** The download finished while you were in another app. */
        fun ready(
            context: Context,
            game: String,
        ) {
            runCatching {
                val builder =
                    base(context).setContentTitle("$game is ready").setContentText("Tap to play").setAutoCancel(true)
                (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(READY_ID, builder.build())
            }
        }

        fun clearReady(context: Context) {
            runCatching { (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(READY_ID) }
        }

        /** Tapping it goes back to the game's page. */
        private fun base(context: Context): NotificationCompat.Builder {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                    .createNotificationChannel(NotificationChannel(CHANNEL, "Game downloads", NotificationManager.IMPORTANCE_LOW))
            }
            val builder = NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_lemuroid_tiny)
            return builder.setContentIntent(
                android.app.PendingIntent.getActivity(
                    context,
                    READY_ID,
                    GameDetailActivity.returnIntent(context, gameId),
                    android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
        }

        private fun notification(
            context: Context,
            done: Long,
            total: Long,
        ): android.app.Notification {
            val percent = if (total > 0) (done * 100 / total).toInt().coerceIn(0, 100) else 0
            return base(context)
                .setContentTitle("Downloading $title")
                .setContentText(if (total > 0) "$percent%" else "Starting…")
                .setProgress(100, percent, total <= 0)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .build()
        }
    }
}
