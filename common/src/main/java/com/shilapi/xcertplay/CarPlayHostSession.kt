package com.shilapi.xcertplay

import android.content.Intent
import android.os.Handler
import android.os.Process
import android.util.Log
import com.shilapi.xcertplay.airplay.AirPlayConfig
import com.shilapi.xcertplay.airplay.AirPlayIdentity
import com.shilapi.xcertplay.airplay.AirPlaySessionListener
import com.shilapi.xcertplay.airplay.CarPlayMediaEngine
import com.shilapi.xcertplay.location.AndroidCarPlayLocationProvider
import com.shilapi.xcertplay.media.AndroidMediaSink
import com.shilapi.xcertplay.network.CarPlayVpnService
import com.shilapi.xcertplay.orchestration.CarPlayController
import com.shilapi.xcertplay.orchestration.CarPlayRuntimeConfig
import com.shilapi.xcertplay.orchestration.CarPlayStatus
import com.shilapi.xcertplay.transport.Iap2LocationProvider
import com.shilapi.xcertplay.transport.VehicleSpeedLocationProvider
import java.util.concurrent.ExecutorService

/**
 * Owns controller adoption, the foreground-service lease and asynchronous retirement. Generation
 * and UI gates stay with the activity. A retired decoder remains visible to surface destruction
 * until the video worker actually reports completion.
 */
internal class CarPlayHostSession(
    private val activity: CarPlayHostActivity,
    private val mainHandler: Handler,
    private val teardownExecutor: () -> ExecutorService,
    private val airPlayCommandExecutor: () -> ExecutorService,
    private val retiringSinks: MutableSet<AndroidMediaSink>,
    private val appendLog: (String) -> Unit,
    private val disconnect: (() -> Unit) -> Unit,
) {
    fun adoptable(smoothVideo: Boolean, tryAgain: () -> Unit): CarPlayBackgroundSession.Snapshot? {
        val snapshot = CarPlayBackgroundSession.snapshot() ?: return null
        if (snapshot.controller.isClosed()) {
            CarPlayBackgroundSession.clear(snapshot.controller)
            return null
        }
        // The sink's pacing is fixed when it is built; a session from before a Smooth video change (for
        // example one whose reconnect stopped at a prerequisite) is stopped instead of adopted. Callers
        // retry, and the next start matches this view.
        if (!backgroundSessionMatchesView(snapshot.sink.videoPacingEnabled, smoothVideo)) {
            appendLog("Background session smooth video=${snapshot.sink.videoPacingEnabled} differs from this view; " +
                "stopping it instead of adopting it")
            CarPlayBackgroundSession.stop { mainHandler.post { if (!activity.isDestroyed) tryAgain() } }
            return null
        }
        return snapshot
    }

    fun claim(
        controller: CarPlayController,
        renderer: AndroidMediaSink,
        width: Int,
        height: Int,
        display: CarPlaySessionDisplay,
    ): Any = CarPlayBackgroundSession.store(controller, renderer, width, height, activity, display) { completion ->
        activity.runOnUiThread {
            disconnect(completion)
            activity.finish()
        }
    }

    fun createController(
        config: CarPlayRuntimeConfig,
        airPlayConfig: AirPlayConfig,
        airPlayIdentity: AirPlayIdentity,
        media: CarPlayMediaEngine,
        listener: AirPlaySessionListener,
        statusReporter: (CarPlayStatus) -> Unit,
        locationProvider: Iap2LocationProvider?,
    ): CarPlayController = with(activity) {
        val pairings = AirPlayPersistence.loadPairings(this) { id, key ->
            AirPlayPersistence.savePairing(this, id, key)
        }
        CarPlayController(
            context = this,
            config = config,
            airPlayConfig = airPlayConfig,
            identity = airPlayIdentity,
            pairings = pairings,
            listener = listener,
            media = media,
            reportStatus = statusReporter,
            loadPairRecord = { AirPlayPersistence.loadLockdownRecord(this) },
            savePairRecord = { record -> AirPlayPersistence.saveLockdownRecord(this, record) },
            clearPairRecord = { AirPlayPersistence.clearLockdownRecord(this) },
            locationProvider = locationProvider,
            vehicleStatusProvider = if (com.shilapi.xcertplay.hud.BydOutputSettings.batteryToIphoneActive(this)) {
                com.shilapi.xcertplay.hud.BydNavigationOutputs.batteryStatus(applicationContext)
            } else {
                null
            },
        )
    }

    fun locationProvider(config: CarPlayRuntimeConfig): Iap2LocationProvider? = with(activity) {
        when {
            !config.locationReportingEnabled -> null
            config.identification.vehicleSpeedEnabled -> VehicleSpeedLocationProvider(
                AndroidCarPlayLocationProvider(this),
                com.shilapi.xcertplay.hud.BydNavigationOutputs.wheelSpeed(applicationContext),
            )
            else -> AndroidCarPlayLocationProvider(this)
        }
    }

    fun retireForRestart(
        oldController: CarPlayController?,
        oldSink: AndroidMediaSink?,
        generation: Int,
        diagnosticLog: SessionLogFile?,
        afterRelease: () -> Unit,
    ) {
        teardownExecutor().execute {
            val started = System.nanoTime()
            oldController?.close()
            val completed = oldController?.awaitClosed(CONTROLLER_CLOSE_TIMEOUT_MILLIS) ?: true
            AsyncDiagnosticLog.append(
                diagnosticLog,
                "${CarPlayController.CONNECTION_DIAGNOSTIC_PREFIX} generation=$generation " +
                    "restart teardownWaitCompleted=$completed " +
                    "elapsedMs=${((System.nanoTime() - started) / 1_000_000L).coerceAtLeast(0)}",
            )
            oldSink?.let(::closeRetiringSink)
            activity.runOnUiThread { afterRelease() }
        }
    }

    fun shutdown(
        oldController: CarPlayController?,
        oldSink: AndroidMediaSink?,
        serviceToken: Any?,
        terminateProcess: Boolean,
        completion: () -> Unit,
    ) {
        teardownExecutor().execute {
            oldController?.close()
            val clean = oldController?.awaitClosed(CONTROLLER_CLOSE_TIMEOUT_MILLIS) ?: true
            oldSink?.let(::closeRetiringSink)
            airPlayCommandExecutor().shutdown()
            if (terminateProcess) {
                activity.applicationContext.stopService(Intent(activity.applicationContext, CarPlayVpnService::class.java))
            }
            Log.i(TAG, "shutdown complete clean=$clean")
            DiPlaySessionService.stopIfOwner(activity.applicationContext, serviceToken)
            teardownExecutor().shutdown()
            mainHandler.post { completion() }
            if (terminateProcess) Process.killProcess(Process.myPid())
        }
    }

    /** Keep a timed-out sink visible to surface teardown until its codecs have actually been released. */
    private fun closeRetiringSink(owner: AndroidMediaSink) {
        owner.close()
        val owners = retiringSinks
        owner.whenVideoReleased { owners.remove(owner) }
        // Preserve bounded teardown sequencing without blocking the UI or forgetting a live worker.
        owner.awaitVideoReleased(activity.sinkReleaseWaitMillis)
    }

    private companion object {
        const val TAG = "xcertplay-usb"
        const val CONTROLLER_CLOSE_TIMEOUT_MILLIS = 4_000L
    }
}
