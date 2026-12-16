/*
 * Copyright (C) 2026 DiPlay Contributors
 *
 * Licensed under the GNU General Public License v3.0 (GPL-3.0).
 */
package com.shilapi.xcertplay.hicar

import android.content.Context
import com.shilapi.xcertplay.AapDiagnostics
import com.shilapi.xcertplay.DiPlaySessionService
import com.shilapi.xcertplay.MirroringSessionCoordinator

/**
 * Coordinates Huawei HiCar (OpenHC) with DiPlay's exclusive session coordinator
 * ([MirroringSessionCoordinator.Protocol.HICAR]) and foreground keep-alive service
 * ([DiPlaySessionService.MODE_HICAR]).
 */
object HiCarSessionBridge {

    fun startSession(context: Context, onExternalStop: () -> Unit): MirroringSessionCoordinator.Registration {
        val registration = MirroringSessionCoordinator.acquire(MirroringSessionCoordinator.Protocol.HICAR) {
            AapDiagnostics.log("hicar", "stopped by MirroringSessionCoordinator (protocol switch)")
            onExternalStop()
        }
        DiPlaySessionService.startForMode(context, DiPlaySessionService.MODE_HICAR, registration) {
            AapDiagnostics.log("hicar", "stopped by DiPlaySessionService notification action")
            registration.release()
            onExternalStop()
        }
        return registration
    }

    fun updateReturnMode(activity: HiCarActivity, registration: MirroringSessionCoordinator.Registration?, wireless: Boolean) {
        val mode = if (wireless) HiCarActivity.MODE_WIRELESS else HiCarActivity.MODE_USB
        if (activity.intent.getStringExtra(HiCarActivity.EXTRA_MODE) == mode) return
        activity.intent.putExtra(HiCarActivity.EXTRA_MODE, mode)
        DiPlaySessionService.refreshReturnMode(activity, registration)
    }

    fun stopSession(context: Context, registration: MirroringSessionCoordinator.Registration?) {
        registration?.release()
        DiPlaySessionService.stopAndroidSession(context, registration)
    }
}
