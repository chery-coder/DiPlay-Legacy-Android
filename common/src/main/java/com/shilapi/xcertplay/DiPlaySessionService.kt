package com.shilapi.xcertplay

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.shilapi.xcertplay.carlife.CarLifeActivity
import com.shilapi.xcertplay.carlink.CarLinkActivity
import com.shilapi.xcertplay.compat.realSdkInt
import com.shilapi.xcertplay.hicar.HiCarActivity
import com.shilapi.xcertplay.host.R

/**
 * Keeps an explicitly started CarPlay, Android Auto, or Baidu CarLife session alive
 * when another car app is in the foreground.
 */
class DiPlaySessionService : Service() {

    private var activeMode: String = MODE_CARPLAY

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            when (activeMode) {
                MODE_CARPLAY -> CarPlayBackgroundSession.stop()
                else -> onAndroidSessionStop?.invoke()
            }
            stopSelf()
            return START_NOT_STICKY
        }

        val mode = intent?.getStringExtra(EXTRA_MODE) ?: MODE_CARPLAY
        activeMode = mode

        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (realSdkInt() >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "DiPlay connection", NotificationManager.IMPORTANCE_LOW),
            )
        }
        val pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)

        val targetActivity = when (mode) {
            MODE_ANDROID_AUTO -> AndroidAutoActivity::class.java
            MODE_CARLIFE, MODE_SAMSUNG_CARLINK -> CarLifeActivity::class.java
            MODE_CARLINK -> CarLinkActivity::class.java
            MODE_HICAR -> HiCarActivity::class.java
            else -> CarPlayHostActivity::class.java
        }
        val openIntent = Intent(this, targetActivity).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val open = PendingIntent.getActivity(this, 0, openIntent, pendingFlags)
        val stop = PendingIntent.getService(
            this,
            1,
            Intent(this, DiPlaySessionService::class.java).setAction(ACTION_STOP),
            pendingFlags,
        )
        val builder = if (realSdkInt() >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        builder
            .setSmallIcon(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) R.drawable.ic_diplay_notification else R.drawable.ic_carplay)
            .setContentTitle(notificationTitle(mode))
            .setContentText(notificationText(mode))
            .setContentIntent(open)
            .setOngoing(true)
        if (realSdkInt() >= Build.VERSION_CODES.M) {
            builder.addAction(Notification.Action.Builder(null, "Disconnect", stop).build())
        } else {
            @Suppress("DEPRECATION")
            builder.addAction(0, "Disconnect", stop)
        }
        val notification = builder.build()
        if (realSdkInt() >= 29) {
            var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            if (realSdkInt() >= 30 && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            if (mode == MODE_CARPLAY &&
                AirPlayPersistence.loadLocationReportingEnabled(this) &&
                checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            ) {
                types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            }
            startForeground(1, notification, types)
        } else {
            startForeground(1, notification)
        }
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // BYD's recents force-stops the package ~10 ms after removing the task: end guidance first.
        com.shilapi.xcertplay.hud.BydNavigationOutputs.endNow()
        if (activeMode == MODE_CARPLAY) {
            CarPlayBackgroundSession.stop()
        } else {
            onAndroidSessionStop?.invoke()
        }
        stopSelf()
    }

    companion object {
        const val ACTION_STOP = "com.shihab.diplay.DISCONNECT"
        const val EXTRA_MODE = "diplay_session_mode"
        const val MODE_CARPLAY = "carplay"
        const val MODE_ANDROID_AUTO = "android_auto"
        const val MODE_CARLIFE = "carlife"
        const val MODE_SAMSUNG_CARLINK = "samsung_carlink"
        const val MODE_CARLINK = "carlink"
        const val MODE_HICAR = "hicar"
        private const val CHANNEL = "diplay_connection"

        @Volatile
        var onAndroidSessionStop: (() -> Unit)? = null

        fun notificationTitle(mode: String): String = when (mode) {
            MODE_ANDROID_AUTO -> "DiPlay · Android Auto"
            MODE_CARLIFE -> "DiPlay · CarLife"
            MODE_SAMSUNG_CARLINK -> "DiPlay · 三星车联"
            MODE_CARLINK -> "DiPlay · ICCOA CarLink"
            MODE_HICAR -> "DiPlay · Huawei HiCar"
            else -> "DiPlay"
        }

        fun notificationText(mode: String): String = when (mode) {
            MODE_ANDROID_AUTO -> "Android Auto connection running"
            MODE_CARLIFE -> "Baidu CarLife connection running"
            MODE_SAMSUNG_CARLINK -> "Samsung CarLink connection running"
            MODE_CARLINK -> "ICCOA CarLink connection running"
            MODE_HICAR -> "Huawei HiCar connection running"
            else -> "CarPlay connection running"
        }

        fun startForMode(context: Context, mode: String, onStop: (() -> Unit)? = null) {
            if (mode != MODE_CARPLAY) {
                onAndroidSessionStop = onStop
            }
            val intent = Intent(context.applicationContext, DiPlaySessionService::class.java)
                .putExtra(EXTRA_MODE, mode)
            runCatching {
                if (realSdkInt() >= Build.VERSION_CODES.O) {
                    context.applicationContext.startForegroundService(intent)
                } else {
                    context.applicationContext.startService(intent)
                }
            }
        }

        fun stopAndroidSession(context: Context) {
            onAndroidSessionStop = null
            runCatching {
                context.applicationContext.stopService(
                    Intent(context.applicationContext, DiPlaySessionService::class.java),
                )
            }
        }
    }
}
