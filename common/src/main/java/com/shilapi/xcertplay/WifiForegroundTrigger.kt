package com.shilapi.xcertplay

import android.content.Context
import android.content.Intent
import android.util.Log

object WifiForegroundTrigger {
    private const val TAG = "WifiForegroundTrigger"
    private const val DEBOUNCE_MILLIS = 20_000L
    @Volatile private var lastTriggerMillis = 0L

    fun onWifiConnected(context: Context, reason: String) {
        if (!AirPlayPersistence.loadWifiForegroundTrigger(context)) return
        val now = System.currentTimeMillis()
        if (now - lastTriggerMillis < DEBOUNCE_MILLIS) {
            Log.d(TAG, "Wi-Fi foreground trigger debounced ($reason)")
            return
        }
        lastTriggerMillis = now
        Log.i(TAG, "Wi-Fi connected trigger: bringing DiPlay to front ($reason)")
        bringToForeground(context)
    }

    fun bringToForeground(context: Context) {
        val targetClass = if (CarPlayBackgroundSession.hasSession()) {
            CarPlayHostActivity::class.java
        } else {
            DiPlayActivity::class.java
        }
        val intent = Intent(context, targetClass).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP,
            )
        }
        runCatching { context.startActivity(intent) }
            .onFailure { Log.w(TAG, "Could not bring DiPlay to front", it) }
    }
}
