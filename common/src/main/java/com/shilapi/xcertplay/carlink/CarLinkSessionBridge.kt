package com.shilapi.xcertplay.carlink

import android.content.Context
import com.shilapi.xcertplay.DiPlaySessionService
import com.shilapi.xcertplay.MirroringSessionCoordinator

/**
 * Coordination seam between [CarLinkActivity], [DiPlaySessionService], and
 * [MirroringSessionCoordinator] for exclusive wireless radio (BLE / Wi-Fi P2P) ownership
 * and foreground keep-alive.
 */
object CarLinkSessionBridge {

    /**
     * Session mode constant passed to [DiPlaySessionService.startForMode].
     * Aligned with `DiPlaySessionService.MODE_CARLINK`.
     */
    const val MODE_CARLINK = "carlink"

    fun acquireRadio(onStopRequested: () -> Unit) {
        MirroringSessionCoordinator.acquire(
            protocol = MirroringSessionCoordinator.Protocol.CARLINK,
            stopHandler = onStopRequested,
        )
    }

    fun releaseRadio() {
        MirroringSessionCoordinator.release(MirroringSessionCoordinator.Protocol.CARLINK)
    }

    fun startForegroundKeepAlive(context: Context, onStopRequested: () -> Unit) {
        DiPlaySessionService.startForMode(
            context = context.applicationContext,
            mode = MODE_CARLINK,
            onStop = onStopRequested,
        )
    }

    fun stopForegroundKeepAlive(context: Context) {
        DiPlaySessionService.stopAndroidSession(context.applicationContext)
    }
}
