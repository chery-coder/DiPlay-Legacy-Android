package com.shilapi.xcertplay

import android.content.Intent
import android.os.Handler
import android.os.SystemClock
import com.shilapi.xcertplay.airplay.AirPlaySession
import com.shilapi.xcertplay.airplay.AirPlaySessionListener
import com.shilapi.xcertplay.airplay.ChainStageEvent
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.network.WirelessStartupPolicy
import com.shilapi.xcertplay.orchestration.CarPlayController
import java.util.concurrent.atomic.AtomicBoolean

/** One listener per controller. Stale callbacks must never replace a newer owner's UI or session. */
internal class CarPlayHostSessionListener(
    private val activity: CarPlayHostActivity,
    private val controllerGeneration: Int,
    private val diagnosticLog: SessionLogFile?,
    private val mainHandler: Handler,
    private val shuttingDown: AtomicBoolean,
    private val startupRetryBudget: WirelessStartupRetryBudget,
    private val connection: CarPlayHostConnectionPanel,
    private val ui: Events,
    private val appendLog: (String) -> Unit,
) : AirPlaySessionListener {
    interface Events {
        val generation: Int
        val activeSession: AirPlaySession?
        val menuOpen: Boolean
        val startupRetryStopped: Boolean
        val wirelessEnabled: Boolean
        val waitingForIphone: Boolean
        fun changeSession(session: AirPlaySession?)
        fun markMainVideoActive()
        fun resetPairingPrompt()
        fun deferRecovery()
        fun clearStreams()
        fun reconnect(reason: String)
        fun onDiagnostic(message: String)
    }

    private val current: Boolean get() = controllerGeneration == ui.generation

    override fun onSessionActive(session: AirPlaySession) {
        activity.runOnUiThread {
            if (!current) {
                return@runOnUiThread
            }
            ui.changeSession(session)
            if (ui.menuOpen) return@runOnUiThread
            appendLog("AirPlay session active")
            // With the Bluetooth-music switch on, open the car's
            // Bluetooth music app so its audio source switches to
            // Bluetooth, then bring the CarPlay screen back. Route
            // the return through the launcher activity with
            // NEW_TASK, exactly like the dock-bar re-front: this
            // host is singleTask in its own task, and
            // REORDER_TO_FRONT aimed at the host itself is a
            // no-op (only onNewIntent fires, the window never
            // moves — proven by the v0.3.15 retest, see
            // maybeRefrontForDockBar). The launcher activity's
            // onNewIntent routes back to the host when a session
            // is active. Fire from the application context so a
            // host the system reclaimed while backgrounded still
            // returns; only a user-finished or shutting-down host
            // skips.
            BluetoothMusicOpener.openIfConfigured(
                activity,
                { line -> appendLog(line) },
            ) {
                if (activity.isFinishing || shuttingDown.get()) {
                    appendLog("bluetooth music auto-open: re-front skipped, host finishing or shutting down")
                } else {
                    appendLog("bluetooth music auto-open: bringing DiPlay back to the front")
                    runCatching {
                        activity.applicationContext.startActivity(
                            Intent(activity.applicationContext, DiPlayActivity::class.java)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }.onFailure { error ->
                        appendLog("bluetooth music auto-open: re-front failed: ${error.message}")
                    }
                }
            }
        }
    }

    override fun onVideoFrameRendered(session: AirPlaySession) {
        activity.runOnUiThread {
            if (!current || ui.activeSession !== session || shuttingDown.get()) return@runOnUiThread
            ui.markMainVideoActive()
            if (!startupRetryBudget.firstFrame(session, android.os.SystemClock.elapsedRealtime(), ui.wirelessEnabled)) return@runOnUiThread
            // Issue #290: a session showing its first frame breaks
            // the failure streak — the phone did connect in between,
            // so any later failures start a new streak and the prompt
            // can show again. (A mid-session loss is not itself a
            // counted failure; only FIRST_TCP_TIMEOUT counts.)
            ui.resetPairingPrompt()
            AirPlayPersistence.saveWirelessLinkFailures(activity, 0)
            AirPlayPersistence.saveWirelessRepairPromptShown(activity, false)
            mainHandler.postDelayed({
                if (current && ui.activeSession === session &&
                    !shuttingDown.get() && CarPlayBackgroundSession.isOwner(activity) &&
                    startupRetryBudget.resetIfStable(session, android.os.SystemClock.elapsedRealtime())) {
                    appendLog("wireless startup retry budget reset after stable video session")
                }
            }, WirelessStartupPolicy.STABLE_SESSION_MILLIS)
        }
    }

    override fun onSessionEnded(session: AirPlaySession) {
        activity.runOnUiThread {
            val active = ui.activeSession
            if (active != null && active !== session) {
                // 探针或非活动握手结束时，保留当前播放会话。
                appendLog("Non-active AirPlay connection ended; keeping the live session")
                return@runOnUiThread
            }
            if (!current || ui.startupRetryStopped) return@runOnUiThread
            if (startupRetryBudget.disconnected(android.os.SystemClock.elapsedRealtime())) {
                appendLog("wireless startup retry budget reset: the ended session had been stable")
            }
            ui.changeSession(null)
            if (ui.menuOpen) {
                ui.deferRecovery()
                return@runOnUiThread
            }
            ui.clearStreams()
            if (ui.waitingForIphone) {
                appendLog("Wired AirPlay session ended (USB detached); keeping controller waiting for iPhone")
                connection.setConnectionStage(activity.getString(R.string.waiting_for_iphone_over_usb))
                return@runOnUiThread
            }
            connection.setConnectionStage(activity.getString(R.string.carplay_session_ended_reconnecting))
            val closeSummary = session.lastCloseSummary?.let { " ($it)" } ?: ""
            appendLog("AirPlay session ended$closeSummary; reconnecting from scratch")
            ui.reconnect("AirPlay session ended")
        }
    }

    override fun onPreActiveControlClosed(summary: String) {
        activity.runOnUiThread {
            if (!current) return@runOnUiThread
            appendLog("AirPlay control closed before session active ($summary)")
        }
    }

    override fun onTransportError(message: String) {
        activity.runOnUiThread {
            if (!current || ui.startupRetryStopped) return@runOnUiThread
            startupRetryBudget.disconnected(android.os.SystemClock.elapsedRealtime())
            if (ui.menuOpen) {
                ui.deferRecovery()
                return@runOnUiThread
            }
            ui.clearStreams()
            if (ui.waitingForIphone) {
                appendLog("Wired transport error after USB detach ($message); keeping controller waiting for iPhone")
                connection.setConnectionStage(activity.getString(R.string.waiting_for_iphone_over_usb))
                return@runOnUiThread
            }
            connection.setConnectionStage(activity.getString(R.string.transport_error_reconnecting))
            appendLog("CarPlay transport error: $message; reconnecting from scratch")
            ui.reconnect("CarPlay transport error: $message")
        }
    }

    override fun onChainStage(event: ChainStageEvent) {
        activity.runOnUiThread {
            if (!current) return@runOnUiThread
            connection.onChainStage(event)
        }
    }

    override fun onDebugLog(message: String) {
        // Session log output switch (issue #186): drop everything before formatting,
        // redaction or file IO to spare old head units the collection cost.
        if (!LoggingGate.enabled) return
        if (DiagnosticRedactor.redact(message) == null) return
        if (message.startsWith(CarPlayController.CONNECTION_DIAGNOSTIC_PREFIX + " ")) {
            // Retain old-controller teardown evidence without accepting its UI/session state.
            AsyncDiagnosticLog.append(diagnosticLog, message)
            return
        }
        activity.runOnUiThread {
            if (!current) {
                return@runOnUiThread
            }
            ui.onDiagnostic(message)
        }
    }

    override fun onModesChanged(
        session: AirPlaySession,
        appStates: List<Map<String, Any?>>,
        resources: List<Map<String, Any?>>,
    ) {
        activity.runOnUiThread {
            if (!current || ui.activeSession !== session) return@runOnUiThread
            val naviState = appStates.find { (it["appStateID"] as? Number)?.toInt() == 3 }
            if (naviState != null) {
                val active = naviState["state"] == true
                appendLog("CarPlay navigation appState changed: active=$active")
            }
        }
    }

}
