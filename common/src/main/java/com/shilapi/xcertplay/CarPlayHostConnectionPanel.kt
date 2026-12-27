package com.shilapi.xcertplay

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.SystemClock
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.shilapi.xcertplay.airplay.ChainKind
import com.shilapi.xcertplay.airplay.ChainStageEvent
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.network.WirelessStartupFailure
import com.shilapi.xcertplay.orchestration.CarPlayStatus
import com.shilapi.xcertplay.orchestration.WirelessHotspotMode
import java.util.concurrent.atomic.AtomicBoolean

/** UI-thread connection progress. Timers follow an attempt, independent of the active transport. */
internal class CarPlayHostConnectionPanel(
    private val context: Context,
    private val mainHandler: Handler,
    private val shuttingDown: AtomicBoolean,
    private val dp: (Int) -> Int,
    private val updateDebugOverlays: () -> Unit,
) {
    private var connectionPanel: View? = null
    private var stageStatusView: TextView? = null
    private var stageDiagnosticView: TextView? = null
    private var stageStartedAtMillis = 0L
    private var stageWatchdogGeneration = 0
    private val chainStageTracker = ChainStageTracker()
    private var chainDotsRow: LinearLayout? = null
    private var chainDotViews: List<View> = emptyList()
    private var chainStepLineView: TextView? = null
    private var chainHintView: TextView? = null
    private var chainLightsGeneration = 0

    fun bind(
        viewport: View,
        stage: TextView,
        diagnostic: TextView,
        dots: LinearLayout,
        stepLine: TextView,
        hint: TextView,
    ) {
        connectionPanel = viewport
        stageStatusView = stage
        stageDiagnosticView = diagnostic
        chainDotsRow = dots
        chainStepLineView = stepLine
        chainHintView = hint
        chainDotViews = emptyList()
    }

    fun setVisible(visible: Boolean) {
        connectionPanel?.visibility = if (visible) View.VISIBLE else View.GONE
    }

    fun updateMaxWidth(windowWidth: Int) {
        stageStatusView?.maxWidth = (windowWidth * 0.78f).toInt()
    }

    fun onChainStage(event: ChainStageEvent) {
        chainStageTracker.onEvent(event)
        renderChainLights()
        scheduleChainLightsTick()
    }

    fun report(status: CarPlayStatus, wirelessEnabled: Boolean, wirelessHotspotMode: WirelessHotspotMode): String {
        val description = status.describe(wirelessEnabled, wirelessHotspotMode)
        if (status is CarPlayStatus.Failed) setFailedConnectionStage(status.message)
        else setConnectionStage(description, exact = true)
        return description
    }

    fun setConnectionStage(message: String, exact: Boolean = false) {
        stageStatusView?.text = if (exact) message else friendlyStage(message)
        // Monotonic, not wall clock: these units boot with unset RTCs
        // (2018) that jump years when time syncs, and a wall-clock age
        // turned that into a 278,984,999-second wait on issue #373.
        stageStartedAtMillis = SystemClock.elapsedRealtime()
        val generation = ++stageWatchdogGeneration
        stageDiagnosticView?.text = context.getString(R.string.chain_stage_entered, 0)
        fun tick() {
            if (generation != stageWatchdogGeneration || shuttingDown.get()) return
            val elapsed = ((SystemClock.elapsedRealtime() - stageStartedAtMillis) / 1000L).coerceAtLeast(0L)
            stageDiagnosticView?.text = if (elapsed >= 20L) {
                context.getString(R.string.chain_stage_waiting, elapsed)
            } else {
                context.getString(R.string.chain_stage_entered, elapsed)
            }
            mainHandler.postDelayed({ tick() }, 1000L)
        }
        mainHandler.postDelayed({ tick() }, 1000L)
        updateDebugOverlays()
    }

    private fun setFailedConnectionStage(message: String) {
        stageWatchdogGeneration++
        stageDiagnosticView?.text = DiagnosticRedactor.redact(message)?.take(240)
        val friendly = friendlyStage(message)
        val base = if (friendly == context.getString(R.string.getting_carplay_ready)) {
            context.getString(R.string.connection_interrupted_retrying)
        } else {
            friendly
        }
        stageStatusView?.text = withRetryDetail(base, message)
        chainStageTracker.markFailed()
        renderChainLights()
        updateDebugOverlays()
    }

    /** Connection self-check lights: phase 1 of the IKTCRS feedback-path
     * design. Dots mirror the chain log numbering ([n/16] wired, [n/12]
     * wireless): grey = not reached, green = passed, amber = current step,
     * red = the step the connection failed on. The step line shows the
     * current step name and how long it has been waiting; on failure it
     * freezes, and the three steps with a confirmed diagnosis get a
     * next-step hint. All rendering runs on the UI thread. */
    private fun renderChainLights(nowMillis: Long = SystemClock.elapsedRealtime()) {
        val row = chainDotsRow
        val stepLine = chainStepLineView
        val hintView = chainHintView
        if (row == null || stepLine == null || hintView == null) return
        val snapshot = chainStageTracker.snapshot()
        val kind = snapshot.kind
        if (!chainStageTracker.isActive || kind == null) {
            row.visibility = View.GONE
            stepLine.visibility = View.GONE
            hintView.visibility = View.GONE
            return
        }
        if (chainDotViews.size != snapshot.totalSteps) rebuildChainDots(snapshot.totalSteps)
        for ((index, dot) in chainDotViews.withIndex()) {
            val state = snapshot.dots.getOrNull(index) ?: ChainStageTracker.Dot.PENDING
            (dot.background as? GradientDrawable)?.setColor(chainDotColor(state))
        }
        row.visibility = View.VISIBLE
        val nameRes = ChainStageNames.nameRes(kind, snapshot.currentStep)
        val name = if (nameRes != null) context.getString(nameRes) else "step ${snapshot.currentStep}"
        val waitedMs = (nowMillis - snapshot.currentStepArrivedAt).coerceAtLeast(0L)
        val waited = "${waitedMs / 1000}.${(waitedMs % 1000) / 100}s"
        stepLine.text = if (snapshot.failedStep > 0) {
            context.getString(R.string.chain_step_failed, snapshot.currentStep, snapshot.totalSteps, name, waited)
        } else {
            context.getString(R.string.chain_step_current, snapshot.currentStep, snapshot.totalSteps, name, waited)
        }
        stepLine.visibility = View.VISIBLE
        // IKTCRS: at wireless step 11 the panel can sit for a long time when
        // the iPhone's Bluetooth is off, and the generic instruction line
        // does not say so. After 10s on this step, name the check directly.
        val hintRes = if (snapshot.failedStep > 0) {
            chainHintRes(kind, snapshot.failedStep)
        } else if (kind == ChainKind.WIRELESS && snapshot.currentStep == 11 && waitedMs >= 10_000L) {
            R.string.chain_hint_check_iphone_bluetooth
        } else {
            null
        }
        if (hintRes != null) {
            hintView.text = context.getString(hintRes)
            hintView.visibility = View.VISIBLE
        } else {
            hintView.visibility = View.GONE
        }
    }

    private fun chainDotColor(state: ChainStageTracker.Dot): Int = when (state) {
        ChainStageTracker.Dot.PENDING -> Color.rgb(138, 148, 166)
        ChainStageTracker.Dot.PASSED -> Color.rgb(47, 163, 107)
        ChainStageTracker.Dot.CURRENT -> Color.rgb(224, 168, 0)
        ChainStageTracker.Dot.FAILED -> Color.rgb(214, 69, 69)
    }

    private fun rebuildChainDots(totalSteps: Int) {
        val row = chainDotsRow ?: return
        row.removeAllViews()
        val dots = ArrayList<View>(totalSteps)
        repeat(totalSteps) {
            val dot = View(context).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL }
            }
            dot.layoutParams = LinearLayout.LayoutParams(dp(10), dp(10)).apply {
                leftMargin = dp(3)
                rightMargin = dp(3)
            }
            row.addView(dot)
            dots.add(dot)
        }
        chainDotViews = dots
    }

    /** Refreshes the step line's wait time once a second while an attempt
     * is in progress and the panel is visible; stops itself otherwise. */
    private fun scheduleChainLightsTick() {
        val generation = ++chainLightsGeneration
        fun tick() {
            if (generation != chainLightsGeneration || shuttingDown.get()) return
            if (!chainStageTracker.isActive || connectionPanel?.visibility != View.VISIBLE) return
            renderChainLights()
            mainHandler.postDelayed({ tick() }, 1000L)
        }
        mainHandler.postDelayed({ tick() }, 1000L)
    }

    fun resetChainLights() {
        chainStageTracker.reset()
        chainLightsGeneration++
        renderChainLights()
    }

    /** Next-step hints only for failures with a confirmed diagnosis; every
     * other failed step shows the failure text alone, never a guess. */
    private fun chainHintRes(kind: ChainKind, step: Int): Int? = when {
        kind == ChainKind.WIRELESS && step in 5..6 -> R.string.chain_hint_hotspot
        kind == ChainKind.WIRELESS && step in 1..4 -> R.string.chain_hint_bluetooth
        kind == ChainKind.WIRED && step == 2 -> R.string.chain_hint_usb_permission
        else -> null
    }

    private fun friendlyStage(message: String): String = when {
        message == context.getString(R.string.waiting_for_mfi_coprocessor) ||
            message == context.getString(R.string.requesting_mfi_usb_permission) -> message
        message.contains("Turn on Wi-Fi", true) -> context.getString(R.string.turn_on_wi_fi_in_the_head_unit_s_settings_to_connect)
        message.contains("Allow precise Location", true) -> context.getString(R.string.allow_precise_location_for_diplay_in_the_head_unit_s_app_p)
        message.contains("Allow Nearby devices", true) -> context.getString(R.string.allow_nearby_devices_for_diplay_in_the_head_unit_s_app_per)
        message.contains("createGroup failed", true) -> context.getString(R.string.the_head_unit_couldn_t_start_carplay_wi_fi_check_wi_fi_and)
        message.contains("needs a reset", true) -> context.getString(R.string.a_previous_wi_fi_direct_connection_is_still_running_reset)
        message.contains("socket", true) || message.contains("RFCOMM", true) ->
            context.getString(R.string.your_iphone_isn_t_available_unlock_it_and_check_bluetooth)
        message.contains("Bluetooth adapter is unavailable", true) -> context.getString(R.string.bluetooth_adapter_unavailable)
        message.contains("Bluetooth is turned off", true) -> context.getString(R.string.enable_the_car_s_bluetooth_and_pair_your_iphone_first)
        message.contains("busy", true) || message.contains("EBUSY", true) -> context.getString(R.string.usb_iphone_busy_or_occupied)
        message.contains("permission was not granted", true) -> context.getString(R.string.usb_iphone_permission_not_granted)
        message.contains("unsupported", true) || message.contains("not supported", true) -> context.getString(R.string.this_head_unit_may_not_support_wireless_carplay_try_a_usb)
        message.contains("denied", true) || message.contains("permission", true) -> context.getString(R.string.allow_the_connection_permission_to_continue)
        message.contains("Failed", true) ||
            message.contains("error", true) ||
            message.contains("timed out", true) ||
            message.contains("closed", true) ||
            message.contains("authentication", true) ||
            message.contains("Could not", true) ->
            context.getString(R.string.connection_interrupted_retrying)
        message.contains("Waiting for iPhone", true) || message.contains("Discovering iPhone", true) -> context.getString(R.string.connect_your_iphone_with_a_usb_cable)
        message.contains("paired", true) -> context.getString(R.string.looking_for_your_paired_iphone)
        message.contains("Bluetooth", true) -> context.getString(R.string.connecting_to_your_iphone)
        message.contains("reconnect", true) || message.contains("ended", true) -> context.getString(R.string.reconnecting_to_your_iphone)
        message.contains("active", true) || message.contains("running", true) -> context.getString(R.string.opening_carplay)
        else -> context.getString(R.string.getting_carplay_ready)
    }

    private fun withRetryDetail(base: String, message: String): String {
        val detail = DiagnosticRedactor.redact(message)
            ?.trim()
            ?.takeIf { it.isNotEmpty() && !it.equals(base, ignoreCase = true) }
            ?: return base
        return "$base\n$detail"
    }

    private fun CarPlayStatus.describe(wirelessEnabled: Boolean, wirelessHotspotMode: WirelessHotspotMode): String = when (this) {
        CarPlayStatus.DiscoveringMfi -> context.getString(R.string.preparing_mfi_authentication)
        CarPlayStatus.WaitingForMfi -> context.getString(R.string.waiting_for_mfi_coprocessor)
        CarPlayStatus.RequestingMfiPermission -> context.getString(R.string.requesting_mfi_usb_permission)
        CarPlayStatus.MfiReady -> context.getString(R.string.mfi_authentication_ready)
        CarPlayStatus.StartingHotspot -> context.getString(if (wirelessHotspotMode == WirelessHotspotMode.EXISTING_WIFI)
            R.string.existing_wifi_attaching else R.string.starting_wireless_hotspot)
        is CarPlayStatus.HotspotReady ->
            if (wirelessHotspotMode == WirelessHotspotMode.EXISTING_WIFI) {
                context.getString(R.string.existing_wifi_ready, ssid, band, channel, address)
            } else context.getString(R.string.status_hotspot_ready, backend, ssid, band, if (channel == 0) context.getString(R.string.auto_value) else channel.toString())
        CarPlayStatus.WaitingForPairedIphone -> context.getString(R.string.waiting_for_paired_iphone)
        CarPlayStatus.ConnectingBluetooth -> context.getString(R.string.connecting_bluetooth)
        CarPlayStatus.RunningWireless -> context.getString(R.string.wireless_carplay_control_running)
        CarPlayStatus.WirelessActive, CarPlayStatus.WirelessActiveFallback -> context.getString(R.string.wireless_carplay_active)
        CarPlayStatus.DiscoveringIphone -> context.getString(R.string.discovering_iphone)
        CarPlayStatus.WaitingForIphone -> context.getString(R.string.waiting_for_iphone_over_usb)
        CarPlayStatus.RequestingIphonePermission -> context.getString(R.string.requesting_iphone_usb_permission)
        CarPlayStatus.WaitingForReenumeration -> context.getString(R.string.status_waiting_reenumeration)
        CarPlayStatus.SelectingConfiguration -> context.getString(R.string.selecting_carplay_configuration)
        CarPlayStatus.OpeningDataPaths -> context.getString(R.string.opening_usb_data_paths)
        CarPlayStatus.Pairing -> context.getString(R.string.pairing_with_iphone)
        CarPlayStatus.ConnectingControl -> context.getString(R.string.connecting_iap2_control)
        CarPlayStatus.AttachingNetwork ->
            if (wirelessEnabled) context.getString(R.string.starting_airplay_service) else context.getString(R.string.status_attaching_ncm)
        CarPlayStatus.RunningControl -> context.getString(R.string.carplay_control_running)
        CarPlayStatus.ControlEnded -> context.getString(R.string.carplay_control_window_ended)
        is CarPlayStatus.Failed -> when (hotspotFailureCause) {
            com.shilapi.xcertplay.network.HotspotFailureCause.HOTSPOT_INTERFACE_REQUIRED ->
                "${context.getString(R.string.settings_hotspot_interface_needed)}\n${context.getString(R.string.settings_hotspot_interface_needed_help)}"
            com.shilapi.xcertplay.network.HotspotFailureCause.HOTSPOT_INTERFACE_NOT_FOUND ->
                "${context.getString(R.string.hotspot_interface_not_found)}\n${context.getString(R.string.connection_help_hotspot_interface_not_found)}"
            null -> when (startupFailure) {
                WirelessStartupFailure.HOTSPOT_NOT_READY -> context.getString(R.string.hotspot_network_not_ready)
                WirelessStartupFailure.FIRST_TCP_TIMEOUT -> context.getString(R.string.first_tcp_timeout)
                else -> context.getString(R.string.status_failed, message)
            }
        }
    }
}
