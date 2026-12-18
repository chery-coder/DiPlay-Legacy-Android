package com.shilapi.xcertplay

import android.content.Context
import android.os.Build
import android.os.Handler
import android.util.Log
import android.view.Surface
import com.shilapi.xcertplay.airplay.CarPlayClusterDisplay
import com.shilapi.xcertplay.compat.isRealSdkAtLeast
import com.shilapi.xcertplay.media.AndroidMediaSink
import com.shilapi.xcertplay.orchestration.CarPlayController

/**
 * Owns the physical instrument-cluster presentation and its surface handoff. The Activity can
 * replace a whole CarPlay session while the display stays attached. Resolve the current controller,
 * renderer and route at each callback; never capture the old session in a display listener.
 */
internal class CarPlayHostCluster(
    private val host: CarPlayHostActivity,
    private val currentController: () -> CarPlayController?,
    private val currentSink: () -> AndroidMediaSink?,
    private val streamActive: () -> Boolean,
    private val physicalStream: () -> Boolean,
    private val adbConfigured: () -> Boolean,
    private val nightMode: () -> Boolean,
    private val appendLog: (String) -> Unit,
    private val reconnectAfterLoss: (String) -> Unit,
) {
    private val controller get() = currentController()
    private val sink get() = currentSink()
    private val darkMode get() = nightMode()

    private var clusterPresentation: ClusterMapPresentation? = null
    private var clusterSurface: Surface? = null
    private var clusterMonitor: DiLink51ClusterMonitor? = null
    private var detectedCluster = ClusterActivityState.Snapshot(null, false)
    // Keep one surface per layer alive, including while its map card is hidden.
    private val clusterLayers = mutableMapOf<Boolean, ClusterMapPresentation>()
    private var clusterTurnGuidance: com.shilapi.xcertplay.hud.ClusterTurnGuidance? = null
    private val clusterTurnOverlayListener: (com.shilapi.xcertplay.hud.ClusterTurnGuidance?) -> Unit = { guidance ->
        host.runOnUiThread {
            clusterTurnGuidance = guidance
            applyClusterTurnOverlay()
        }
    }

    fun register(mainHandler: Handler) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
            val displayManager = host.getSystemService(Context.DISPLAY_SERVICE) as? android.hardware.display.DisplayManager
            displayManager?.registerDisplayListener(clusterDisplayListener, mainHandler)
        }
    }

    fun syncMonitor() {
        if (!isRealSdkAtLeast(Build.VERSION_CODES.LOLLIPOP)) return
        if (DiLink51ClusterLayout.automatic(host)) {
            if (clusterMonitor == null) {
                clusterMonitor = DiLink51ClusterMonitor(host, ::onClusterActivityState).also { it.start() }
            }
        } else {
            clusterMonitor?.stop()
            clusterMonitor = null
        }
    }

    fun resume() {
        ensureClusterPresentation()
        AirPlayPersistence.overlaySettingsListener = { host.runOnUiThread { applyClusterTurnOverlay() } }
        com.shilapi.xcertplay.hud.BydNavigationOutputs.setTurnOverlayListener(clusterTurnOverlayListener)
    }

    fun stopListening() {
        AirPlayPersistence.overlaySettingsListener = null
        com.shilapi.xcertplay.hud.BydNavigationOutputs.setTurnOverlayListener(null)
        if (isRealSdkAtLeast(21)) clusterMonitor?.stop()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
            val displayManager = host.getSystemService(Context.DISPLAY_SERVICE) as? android.hardware.display.DisplayManager
            displayManager?.unregisterDisplayListener(clusterDisplayListener)
        }
    }

    fun attachTo(renderer: AndroidMediaSink?) {
        clusterSurface?.let { renderer?.setSurface(SCREEN_TYPE_ALT, it) }
    }

    fun setStreamActive(active: Boolean) {
        Log.i(ClusterMapPresentation.TAG, "cluster stream active=$active")
        appendLog("Cluster map: stream active=$active")
        clusterPresentation?.setStreamActive(active)
        ClusterActivityOutput.setStreamActive(active)
    }

    // Experimental: the CarPlay instrument-cluster stream on the BYD cluster projection display.
    fun effectiveClusterTheme(): DiLink51ClusterLayout.Theme =
        if (DiLink51ClusterLayout.automatic(host)) detectedCluster.theme ?: DiLink51ClusterLayout.theme(host)
        else DiLink51ClusterLayout.theme(host)

    private fun onClusterActivityState(state: ClusterActivityState.Snapshot) {
        if (state != detectedCluster) appendLog("Cluster map: detected theme=${state.theme} mapVisible=${state.mapVisible}")
        detectedCluster = state
        if (!AirPlayPersistence.loadClusterMapEnabled(host)) { dismissClusterPresentation(); return }
        ensureClusterPresentation()
    }

    private fun ensureClusterPresentation() {
        if (!AirPlayPersistence.loadClusterMapEnabled(host)) {
            dismissClusterPresentation()
            return
        }
        if (AdbClusterRouter.enabled(host)) {
            ClusterActivityOutput.bind(host, host.taskId) { onClusterSurface(it) }
            ClusterActivityOutput.setStreamActive(streamActive())
            applyClusterTurnOverlay()
            runCatching { ClusterActivityOutput.ensure(host) }.onFailure {
                appendLog("Cluster activity: launch failed ${it.javaClass.simpleName}: ${it.message}")
            }
            return
        }
        ClusterActivityOutput.stop(host)
        val theme = effectiveClusterTheme()
        if (DiLink51ClusterLayout.supported()) {
            ensureDiLink51ClusterPresentation(theme)
            return
        }
        if (clusterPresentation != null) return
        val display = ClusterMapPresentation.findDisplay(host, theme) ?: run {
            appendLog("Cluster map: no cluster projection display among ${ClusterMapPresentation.describeDisplays(host)}")
            return
        }
        val presentation = ClusterMapPresentation(host, display, theme) { surface -> host.runOnUiThread { onClusterSurface(surface) } }
        // The system dismisses a presentation when its display goes away; allow a new one on resume.
        presentation.setOnDismissListener {
            if (clusterPresentation === presentation) {
                clusterPresentation = null
                com.shilapi.xcertplay.hud.BydNavigationOutputs.setClusterMapShown(false)
                updateClusterMapShown()
            }
        }
        try {
            presentation.show()
            clusterPresentation = presentation
            updateClusterMapShown()
            presentation.setStreamActive(streamActive())
            applyClusterTurnOverlay()
            Log.i(ClusterMapPresentation.TAG, "cluster presentation shown display=${display.displayId} name=${display.name}")
            appendLog("Cluster map: presentation shown display=${display.displayId} name=${display.name}")
        } catch (error: RuntimeException) {
            Log.w(ClusterMapPresentation.TAG, "cluster presentation failed", error)
            appendLog("Cluster map: presentation failed ${error.javaClass.simpleName}: ${error.message}")
        }
    }

    private fun ensureDiLink51ClusterPresentation(theme: DiLink51ClusterLayout.Theme) {
        val fullMap = theme == DiLink51ClusterLayout.Theme.MAP
        val visible = !DiLink51ClusterLayout.automatic(host) || detectedCluster.mapVisible
        clusterLayers.filterKeys { it != fullMap }.values.forEach { it.setMapVisible(false) }
        var target = clusterLayers[fullMap]
        if (target == null) {
            val display = ClusterMapPresentation.findDisplay(host, theme) ?: return
            lateinit var presentation: ClusterMapPresentation
            presentation = ClusterMapPresentation(host, display, theme) { surface ->
                host.runOnUiThread {
                    if (clusterPresentation === presentation) onClusterSurface(surface)
                }
            }
            presentation.setOnDismissListener {
                if (clusterLayers[fullMap] === presentation) clusterLayers.remove(fullMap)
                if (clusterPresentation === presentation) clusterPresentation = null
                updateClusterMapShown()
            }
            try {
                presentation.setMapVisible(false)
                clusterPresentation = presentation
                clusterLayers[fullMap] = presentation
                presentation.show()
                appendLog("Cluster map: retained layer display=${display.displayId} fullMap=$fullMap")
                target = presentation
            } catch (error: RuntimeException) {
                clusterLayers.remove(fullMap)
                clusterPresentation = null
                appendLog("Cluster map: presentation failed ${error.javaClass.simpleName}: ${error.message}")
                return
            }
        }
        clusterPresentation = target
        target.outputSurface?.let(::onClusterSurface)
        target.setStreamActive(streamActive())
        target.setMapVisible(visible)
        updateClusterMapShown()
        applyClusterTurnOverlay()
    }

    fun applyClusterTurnOverlay() {
        val overlay = CarPlayClusterDisplay.usesCustomTurnCard(AirPlayPersistence.loadClusterContent(host))
        ClusterActivityOutput.setTurnCard(if (overlay) clusterTurnGuidance else null,
            AirPlayPersistence.loadClusterTurnCardOverlayXPercent(host),
            AirPlayPersistence.loadClusterTurnCardOverlayYPercent(host),
            AirPlayPersistence.loadClusterTurnCardOverlaySizePercent(host),
            AirPlayPersistence.loadClusterTurnCardOpacityPercent(host), darkMode)
        val presentations = (clusterLayers.values + listOfNotNull(clusterPresentation)).distinct()
        for (presentation in presentations) {
            presentation.setTurnCardOverlay(
                AirPlayPersistence.loadClusterTurnCardOverlayXPercent(host),
                AirPlayPersistence.loadClusterTurnCardOverlayYPercent(host),
                AirPlayPersistence.loadClusterTurnCardOverlaySizePercent(host),
            )
            presentation.setTurnCardOpacity(AirPlayPersistence.loadClusterTurnCardOpacityPercent(host))
            presentation.setTurnCardNightMode(darkMode)
            presentation.setTurnCardGuidance(if (overlay) clusterTurnGuidance else null)
        }
    }

    fun dismissClusterPresentation() {
        ClusterActivityOutput.stop(host)
        val presentations = (clusterLayers.values + listOfNotNull(clusterPresentation)).distinct()
        clusterLayers.clear()
        clusterPresentation = null
        clusterSurface?.let { sink?.clearSurface(SCREEN_TYPE_ALT, it) }
        clusterSurface = null
        presentations.forEach { runCatching { it.dismiss() } }
        com.shilapi.xcertplay.hud.BydNavigationOutputs.setClusterMapShown(false)
        controller?.setDashboardMapOutputVisible(false)
    }

    private fun onClusterSurface(surface: Surface?) {
        if (clusterSurface === surface) return
        // A direct handoff lets MediaCodec.setOutputSurface preserve its reference frames.
        // Clearing first would destroy the decoder and can leave stream 111 waiting for an IDR.
        if ((!DiLink51ClusterLayout.supported() && !AdbClusterRouter.enabled(host)) || surface == null) {
            clusterSurface?.let { old -> sink?.clearSurface(SCREEN_TYPE_ALT, old) }
        }
        clusterSurface = surface
        // Never fall back to the main surface: two decoders must not draw into one Surface.
        if (surface != null) {
            if (AdbClusterRouter.enabled(host) && ClusterActivityOutput.hasConfirmedRoute() &&
                !adbConfigured() && controller != null) {
                ClusterActivityOutput.setStreamActive(false)
                reconnectAfterLoss("DiLink 4 cluster confirmed; requesting its native stream")
            } else sink?.setSurface(SCREEN_TYPE_ALT, surface)
        }
        updateClusterMapShown()
    }

    // DiLink 3 creates its cluster display only after DiPlay first projects to the cluster, which can
    // finish after the session has already asked for the virtual fallback stream.
    private val clusterDisplayListener = object : android.hardware.display.DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {
            if (host.isDestroyed || !AirPlayPersistence.loadClusterMapEnabled(host)) return
            val display = ClusterMapPresentation.findDisplay(host, effectiveClusterTheme())
            if (display?.displayId != displayId) return
            appendLog("Cluster map: display ${display.name} appeared")
            ensureClusterPresentation()
            if (controller != null && !physicalStream()) {
                reconnectAfterLoss("Cluster display appeared; requesting its stream")
            }
        }
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) = Unit
    }

    // The dashboard map pause must not stop the stream while a copy of the map is on screen.
    fun updateClusterMapShown() {
        com.shilapi.xcertplay.hud.BydNavigationOutputs.setClusterMapShown((clusterPresentation != null ||
            (ClusterActivityOutput.hasConfirmedRoute() && clusterSurface != null)) && !MapMirrors.any)
        // Wheel zoom needs a physical map; centre-screen copies must not suppress that eligibility.
        val surface = clusterSurface?.takeIf { it.isValid }
        val presentation = clusterPresentation
        val presented = surface != null && presentation?.isShowing == true && presentation.mapVisible &&
            presentation.outputSurface === surface
        val direct = surface != null && adbConfigured() && ClusterActivityOutput.hasConfirmedRoute()
        controller?.setDashboardMapOutputVisible(presented || direct)
    }

    companion object {
        const val SCREEN_TYPE_ALT = 111
    }
}
