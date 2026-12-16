package com.shilapi.xcertplay

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Pure parser for Amap Auto (高德地图车机版) standard day/night broadcasts:
 * - Outbound state broadcast: action `AUTONAVI_STANDARD_BROADCAST_SEND`,
 *   `KEY_TYPE = 10019`, `EXTRA_STATE = 37` (day) / `38` (night).
 * - Inbound control broadcast (often sent by head-unit MCU on headlight toggle):
 *   action `AUTONAVI_STANDARD_BROADCAST_RECV`, `KEY_TYPE = 10048`,
 *   `EXTRA_DAY_NIGHT_MODE = 1` (day) / `2` (night). `0` (auto) leaves state unchanged.
 */
internal object AmapDayNightProtocol {
    const val ACTION_AMAP_SEND = "AUTONAVI_STANDARD_BROADCAST_SEND"
    const val ACTION_AMAP_RECV = "AUTONAVI_STANDARD_BROADCAST_RECV"
    const val EXTRA_KEY_TYPE = "KEY_TYPE"
    const val EXTRA_STATE = "EXTRA_STATE"
    const val EXTRA_DAY_NIGHT_MODE = "EXTRA_DAY_NIGHT_MODE"

    const val KEY_TYPE_STATE = 10019
    const val STATE_DAY_MODE = 37
    const val STATE_NIGHT_MODE = 38

    const val KEY_TYPE_SET_DAY_NIGHT = 10048
    const val MODE_DAY = 1
    const val MODE_NIGHT = 2

    fun parseNightMode(
        action: String?,
        keyType: Int,
        extraState: Int = -1,
        extraDayNightMode: Int = -1,
    ): Boolean? = when (action) {
        ACTION_AMAP_SEND -> if (keyType == KEY_TYPE_STATE) {
            when (extraState) {
                STATE_DAY_MODE -> false
                STATE_NIGHT_MODE -> true
                else -> null
            }
        } else {
            null
        }
        ACTION_AMAP_RECV -> if (keyType == KEY_TYPE_SET_DAY_NIGHT) {
            when (extraDayNightMode) {
                MODE_DAY -> false
                MODE_NIGHT -> true
                else -> null
            }
        } else {
            null
        }
        else -> null
    }

    fun parseNightMode(intent: Intent?): Boolean? {
        if (intent == null) return null
        return parseNightMode(
            action = intent.action,
            keyType = intent.getIntExtra(EXTRA_KEY_TYPE, -1),
            extraState = intent.getIntExtra(EXTRA_STATE, -1),
            extraDayNightMode = intent.getIntExtra(EXTRA_DAY_NIGHT_MODE, -1),
        )
    }
}

/**
 * Process-wide reference-counted observer for Amap Auto day/night broadcasts.
 * Keeps [lastKnownNight] cached across Activity switches so CarPlay and DiPlay UI
 * stay synchronized immediately when returning from another screen.
 */
internal object AmapDayNightObserver {
    @Volatile
    var lastKnownNight: Boolean? = null
        private set

    private val lock = Any()
    private val listeners = CopyOnWriteArraySet<(Boolean) -> Unit>()
    private var appContext: Context? = null
    private var registered = false
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val night = AmapDayNightProtocol.parseNightMode(intent) ?: return
            dispatch(night)
        }
    }

    fun acquire(context: Context, listener: (Boolean) -> Unit): Boolean = synchronized(lock) {
        listeners.add(listener)
        if (!registered) {
            val app = context.applicationContext
            val filter = IntentFilter().apply {
                addAction(AmapDayNightProtocol.ACTION_AMAP_SEND)
                addAction(AmapDayNightProtocol.ACTION_AMAP_RECV)
            }
            val ok = runCatching {
                ContextCompat.registerReceiver(app, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
                true
            }.getOrDefault(false)
            if (ok) {
                appContext = app
                registered = true
            } else {
                listeners.remove(listener)
                return false
            }
        }
        true
    }

    fun release(listener: (Boolean) -> Unit) = synchronized(lock) {
        listeners.remove(listener)
        if (listeners.isEmpty() && registered) {
            runCatching { appContext?.unregisterReceiver(receiver) }
            registered = false
            appContext = null
        }
    }

    internal fun dispatch(night: Boolean) {
        lastKnownNight = night
        val notify = Runnable {
            for (listener in listeners) {
                listener(night)
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            notify.run()
        } else {
            mainHandler.post(notify)
        }
    }

    internal fun resetForTest() = synchronized(lock) {
        if (registered) {
            runCatching { appContext?.unregisterReceiver(receiver) }
        }
        registered = false
        appContext = null
        listeners.clear()
        lastKnownNight = null
    }
}

/** Activity-owned adapter connecting [AmapDayNightObserver] to [CarPlayNightModeController]. */
internal class AndroidAmapDayNightSource(context: Context) : CarPlayNightModeController.ExternalNightSource {
    private val appContext = context.applicationContext
    private var activeListener: ((Boolean) -> Unit)? = null

    override val lastKnownNight: Boolean?
        get() = AmapDayNightObserver.lastKnownNight

    override fun start(onNight: (Boolean) -> Unit): Boolean {
        stop()
        val listener: (Boolean) -> Unit = { night -> onNight(night) }
        if (!AmapDayNightObserver.acquire(appContext, listener)) return false
        activeListener = listener
        return true
    }

    override fun stop() {
        val listener = activeListener ?: return
        activeListener = null
        AmapDayNightObserver.release(listener)
    }
}
