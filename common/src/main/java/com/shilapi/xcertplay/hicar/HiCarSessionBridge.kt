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

    fun startSession(context: Context, onExternalStop: () -> Unit) {
        val appContext = context.applicationContext
        MirroringSessionCoordinator.acquire(MirroringSessionCoordinator.Protocol.HICAR) {
            AapDiagnostics.log("hicar", "stopped by MirroringSessionCoordinator (protocol switch)")
            DiPlaySessionService.stopAndroidSession(appContext)
            onExternalStop()
        }
        DiPlaySessionService.startForMode(appContext, DiPlaySessionService.MODE_HICAR) {
            AapDiagnostics.log("hicar", "stopped by DiPlaySessionService notification action")
            MirroringSessionCoordinator.release(MirroringSessionCoordinator.Protocol.HICAR)
            onExternalStop()
        }
    }

    fun stopSession(context: Context) {
        val appContext = context.applicationContext
        MirroringSessionCoordinator.release(MirroringSessionCoordinator.Protocol.HICAR)
        DiPlaySessionService.stopAndroidSession(appContext)
    }
}
