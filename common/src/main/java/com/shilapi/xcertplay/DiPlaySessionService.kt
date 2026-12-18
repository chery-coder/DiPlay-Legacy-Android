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
import com.shilapi.xcertplay.compat.isRealSdkAtLeast
import com.shilapi.xcertplay.hicar.HiCarActivity
import com.shilapi.xcertplay.host.R

/**
 * Keeps an explicitly started CarPlay, Android Auto, or Baidu CarLife session alive
 * when another car app is in the foreground.
 */
class DiPlaySessionService : Service() {

    private var activeMode: String = MODE_CARPLAY
    private var activeId = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = intent?.getLongExtra(EXTRA_GENERATION, 0L) ?: 0L
        // A queued intent from a replaced notification must not control a newer session.
        if (id != 0L && id != generation) return START_NOT_STICKY
        if (intent?.action == ACTION_STOP) {
            if (id != activeId) return START_NOT_STICKY
            when (activeMode) {
                MODE_CARPLAY -> CarPlayBackgroundSession.stop()
                else -> onAndroidSessionStop?.invoke()
            }
            stopSelf()
            return START_NOT_STICKY
        }

        val mode = intent?.getStringExtra(EXTRA_MODE) ?: MODE_CARPLAY
        activeMode = mode
        activeId = id

        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (isRealSdkAtLeast(Build.VERSION_CODES.O)) {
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
        if (mode != MODE_CARPLAY) {
            openIntent.action = ACTION_RETURN
            openIntent.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            intent?.getBundleExtra(EXTRA_RETURN_ARGS)?.let { openIntent.putExtras(it) }
        }
        val open = PendingIntent.getActivity(this, 0, openIntent, pendingFlags)
        val stop = PendingIntent.getService(
            this,
            id.toInt(),
            Intent(this, DiPlaySessionService::class.java).setAction(ACTION_STOP)
                .putExtra(EXTRA_GENERATION, id),
            pendingFlags,
        )
        val builder = if (isRealSdkAtLeast(Build.VERSION_CODES.O)) {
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
        if (isRealSdkAtLeast(Build.VERSION_CODES.M)) {
            builder.addAction(Notification.Action.Builder(null, "Disconnect", stop).build())
        } else {
            @Suppress("DEPRECATION")
            builder.addAction(0, "Disconnect", stop)
        }
        val notification = builder.build()
        if (isRealSdkAtLeast(29)) {
            var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            if (isRealSdkAtLeast(30) && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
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
        if (activeId != generation) return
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
        const val ACTION_RETURN = "com.shihab.diplay.RETURN_TO_PROJECTION"
        private const val EXTRA_GENERATION = "diplay_session_generation"
        private const val EXTRA_RETURN_ARGS = "diplay_return_args"
        const val ACTION_STOP = "com.shihab.diplay.DISCONNECT"
        const val EXTRA_MODE = "diplay_session_mode"
        const val MODE_CARPLAY = "carplay"
        const val MODE_ANDROID_AUTO = "android_auto"
        const val MODE_CARLIFE = "carlife"
        const val MODE_SAMSUNG_CARLINK = "samsung_carlink"
        const val MODE_CARLINK = "carlink"
        const val MODE_HICAR = "hicar"
        private const val CHANNEL = "diplay_connection"

        @Volatile private var generation = 0L
        private var owner: Any? = null
        @Volatile private var onAndroidSessionStop: (() -> Unit)? = null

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

        /** CarPlay keeps the same controller when its activity is recreated. */
        internal fun startCarPlay(context: Context, serviceToken: Any) {
            startOwned(context, serviceToken, MODE_CARPLAY, null, null)
        }

        fun startForMode(
            context: Context,
            mode: String,
            registration: MirroringSessionCoordinator.Registration,
            onStop: () -> Unit,
        ) {
            if (!registration.current) return
            val args = (context as? android.app.Activity)?.intent?.extras
            runCatching { startOwned(context, registration, mode, args, onStop) }
        }

        /** Rebuild a cold-return intent after the user changes transport inside a running session. */
        @Synchronized
        internal fun refreshReturnMode(
            context: android.app.Activity,
            registration: MirroringSessionCoordinator.Registration?,
        ) {
            if (registration == null || owner !== registration || !registration.current) return
            val callback = onAndroidSessionStop ?: return
            startForMode(context, registration.protocol.id, registration, callback)
        }

        /** Publish the new callback and owner together and serialize with delayed cleanup. */
        @Synchronized
        private fun startOwned(
            context: Context,
            nextOwner: Any,
            mode: String,
            returnArgs: android.os.Bundle?,
            onStop: (() -> Unit)?,
        ) {
            val next = generation + 1L
            val app = context.applicationContext
            val intent = Intent(app, DiPlaySessionService::class.java)
                .putExtra(EXTRA_MODE, mode)
                .putExtra(EXTRA_GENERATION, next)
            if (returnArgs != null) intent.putExtra(EXTRA_RETURN_ARGS, returnArgs)
            val component = if (isRealSdkAtLeast(Build.VERSION_CODES.O)) {
                app.startForegroundService(intent)
            } else {
                app.startService(intent)
            }
            if (component == null) return
            owner = nextOwner
            onAndroidSessionStop = onStop
            generation = next
        }

        /** If no session was acquired (a permission or availability screen), there is nothing to stop. */
        @JvmOverloads
        fun stopAndroidSession(context: Context, registration: MirroringSessionCoordinator.Registration? = null) {
            stopIfOwner(context, registration)
        }

        @Synchronized
        internal fun stopIfOwner(context: Context, expected: Any?) {
            if (expected == null || owner !== expected) return
            owner = null
            onAndroidSessionStop = null
            generation++
            runCatching {
                context.applicationContext.stopService(
                    Intent(context.applicationContext, DiPlaySessionService::class.java),
                )
            }
        }
    }
}
