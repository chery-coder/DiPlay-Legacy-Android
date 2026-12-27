package com.shilapi.xcertplay

import android.Manifest
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaCodecList
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import android.view.ViewTreeObserver
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Switch
import android.widget.Toast
import androidx.core.content.ContextCompat
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.shilapi.xcertplay.airplay.CarPlayMediaButton
import com.shilapi.xcertplay.compat.isRealSdkAtLeast
import com.shilapi.xcertplay.compat.realSdkInt
import com.shilapi.xcertplay.airplay.AirPlayConfig
import com.shilapi.xcertplay.airplay.AirPlayDisplaySettings
import com.shilapi.xcertplay.airplay.AirPlayPhysicalSizeBasis
import com.shilapi.xcertplay.airplay.AirPlayPhysicalSizeMm
import com.shilapi.xcertplay.airplay.CarPlayDisplayScale
import com.shilapi.xcertplay.airplay.CarPlayUiScale
import com.shilapi.xcertplay.airplay.AirPlayDisplayConfig
import com.shilapi.xcertplay.airplay.AirPlayIdentity
import com.shilapi.xcertplay.airplay.AirPlayIcon
import com.shilapi.xcertplay.airplay.CarPlayClusterDisplay
import com.shilapi.xcertplay.airplay.AirPlaySafeArea
import com.shilapi.xcertplay.airplay.AirPlaySession
import com.shilapi.xcertplay.airplay.AirPlaySessionListener
import com.shilapi.xcertplay.airplay.CarPlayMediaEngine
import com.shilapi.xcertplay.airplay.MediaRouteArbiter
import com.shilapi.xcertplay.airplay.SafeAreaRect
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.media.AndroidMediaSink
import com.shilapi.xcertplay.media.CarPlayTouchMapper
import com.shilapi.xcertplay.media.CarPlayVideoLayout
import com.shilapi.xcertplay.network.CarPlayVpnService
import com.shilapi.xcertplay.orchestration.CarPlayController
import com.shilapi.xcertplay.orchestration.CarPlayRuntimeConfig
import com.shilapi.xcertplay.network.WirelessStartupFailure
import com.shilapi.xcertplay.orchestration.CarPlayStatus
import com.shilapi.xcertplay.orchestration.CarPlayTransport
import com.shilapi.xcertplay.orchestration.ManualHotspotBand
import com.shilapi.xcertplay.orchestration.ManualHotspotSecurity
import com.shilapi.xcertplay.orchestration.MfiTarget
import com.shilapi.xcertplay.orchestration.WirelessHotspotMode
import com.shilapi.xcertplay.orchestration.isManualHotspotChannelCompatible
import com.shilapi.xcertplay.settings.ConnectionSettingsSection
import com.shilapi.xcertplay.settings.DisplaySettingsSection
import com.shilapi.xcertplay.settings.SettingsTheme
import com.shilapi.xcertplay.settings.SettingsWidgets
import com.shilapi.xcertplay.transport.Iap2IdentificationConfig
import com.shilapi.xcertplay.util.safeStackTrace
import com.shilapi.xcertplay.mirroring.MirrorDecision
import com.shilapi.xcertplay.mirroring.PhoneTypePreference
import com.shilapi.xcertplay.transport.UsbDeviceId
import java.io.File
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

/**
 * Full-screen CarPlay host. It renders decoded video through a [TextureView], forwards touch to
 * the active AirPlay session, and drives the complete wired or wireless bring-up through
 * [CarPlayController].
 *
 * Apple devices are discovered by vendor ID; CH341 uses the configured VID/PID below.
 */
class CarPlayHostActivity : ComponentActivity() {
    internal data class SettingsBaseline(
        val safeAreaRects: MutableMap<DisplaySize, SafeAreaRect?>,
        val customIconBytes: ByteArray?,
    )

    internal var wifiRecoveryButton: View? = null
    internal var reconnectAttempts = 0
    private val siriKey = WheelSiriKey()
    private val siriKeyPresses = WheelKeyPresses()
    private val legacySiriPresses = mutableSetOf<Triple<Int, Int, Int>>()
    internal val startupRetryBudget = WirelessStartupRetryBudget()
    // Issue #290: persistent consecutive wireless link-failure streak, restored
    // from prefs so it survives process restarts (the budget above does not).
    private val wirelessLinkFailurePrompt: WirelessLinkFailurePrompt by lazy {
        WirelessLinkFailurePrompt(
            AirPlayPersistence.loadWirelessLinkFailures(this),
            AirPlayPersistence.loadWirelessRepairPromptShown(this),
        )
    }
    private val recovery = CarPlayHostRecovery(startupRetryBudget, ::appendLog) {
        val showPrompt = wirelessLinkFailurePrompt.onFailure()
        AirPlayPersistence.saveWirelessLinkFailures(this, wirelessLinkFailurePrompt.consecutiveFailures)
        AirPlayPersistence.saveWirelessRepairPromptShown(this, wirelessLinkFailurePrompt.promptShown)
        if (showPrompt) showWirelessRepairPrompt()
    }
    internal var startupRetryStopped = false
    internal var deferredSlowRetryGeneration: Int? = null

    /**
     * Releases the automatic-retry stop (issues #359/#275/#305): the wired
     * failure counters restart and the retry button hides. Only deliberate
     * or physical events call this — the Retry button, a fresh USB attach
     * (the replug the stop messages ask for), a transport switch, or a
     * session actually activating. Status reports and waiting states must
     * never release it implicitly: issue #359 showed the stop being walked
     * around because restarts reached the stack without ever consulting
     * the latch.
     */
    private fun clearStartupRetryStop() {
        deferredSlowRetryGeneration = null
        startupRetryStopped = false
        recovery.resetWiredFailures()
        startupRetryButton?.visibility = View.GONE
    }
    private var startupRetryButton: View? = null
    private var startupFailureGeneration = -1
    internal lateinit var airPlayIdentity: AirPlayIdentity
    private var languagePreferenceAtCreate = AppLocale.SYSTEM

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocale.wrap(newBase))
    }

    private fun createRuntimeConfig(): CarPlayRuntimeConfig = createRuntimeConfigInternal()

    private val vpnConsent =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            awaitingVpnConsent = false
            if (result.resultCode == RESULT_OK) {
                vpnConsentInstantDenyCount = 0
                vpnReady = true
                maybeStartCarPlay()
            } else {
                // Issue #188 follow-up: on stripped API-17 ROMs the system VPN consent
                // activity can finish with CANCELED instantly — no user interaction is
                // possible, so this is a broken system dialog, not a user denial. Two
                // instant denials in a row mean the ROM can never grant consent: stop
                // the deny/retry loop and take the direct wired attempt, same as the
                // missing-dialog fallback. A genuine user denial takes longer than
                // VPN_CONSENT_MIN_HUMAN_MILLIS and keeps the retry dialog.
                val elapsed = SystemClock.elapsedRealtime() - vpnConsentLaunchElapsed
                vpnConsentInstantDenyCount =
                    if (elapsed < VPN_CONSENT_MIN_HUMAN_MILLIS) vpnConsentInstantDenyCount + 1 else 0
                if (vpnConsentInstantDenyCount >= VPN_CONSENT_INSTANT_DENY_LIMIT) {
                    vpnConsentInstantDenyCount = 0
                    vpnDeniedDialog?.dismiss()
                    vpnDeniedDialog = null
                    Log.w(TAG, "VPN consent dialog closed instantly twice; treating as broken system dialog")
                    appendLog("VPN consent dialog keeps closing instantly; attempting direct wired connection")
                    vpnConsentUnavailable = true
                    vpnReady = true
                    runCatching { maybeStartCarPlay() }
                        .onFailure { startError ->
                            appendLog("Wired fallback start failed ${startError.javaClass.simpleName}: ${startError.message}")
                        }
                    setStatus(getString(R.string.vpn_consent_launch_failed))
                } else {
                    setStatus(getString(R.string.vpn_consent_was_denied))
                    showVpnDeniedRetryDialog()
                }
            }
        }
    private val wirelessPermissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            awaitingWirelessPermissions = false
            wirelessPermissionsReady = hasRequiredWirelessPermissions()
            val connectState = if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) "granted" else "denied"
            val scanState = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) "n/a" else if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED) "granted" else "denied"
            appendLog(
                if (wirelessPermissionsReady) {
                    "Wireless startup permissions granted (connect=$connectState scan=$scanState)"
                } else {
                    "Wireless startup permissions denied (connect=$connectState scan=$scanState)"
                },
            )
            updateHotspotStatusBlock()
            maybeStartCarPlay()
        }
    private val microphonePermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            microphoneAvailable = granted
            microphonePermissionResolved = true
            appendLog(if (granted) "Microphone permission granted" else "Microphone permission denied")
            requestStartupPrerequisites()
        }
    private val locationPermission =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
            awaitingLocationPermission = false
            locationPermissionAvailable = hasFineLocationPermission()
            if (locationPermissionAvailable) {
                appendLog("Location permission granted")
            } else if (locationReportingEnabled) {
                locationReportingEnabled = false
                if (!menuOpen) {
                    AirPlayPersistence.saveLocationReportingEnabled(
                        this@CarPlayHostActivity,
                        false,
                    )
                }
                locationReportingSwitch?.isChecked = false
                val approximateOnly =
                    grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true
                appendLog(
                    if (approximateOnly) {
                        "Precise location permission denied; location reporting disabled"
                    } else {
                        "Location permission denied; location reporting disabled"
                    },
                )
            }
            updateResolutionMenu()
            if (!menuOpen) requestStartupPrerequisites()
        }

    internal val imagePicker =
        registerForActivityResult(ActivityResultContracts.GetContent(), ::cropSelectedImage)
    internal val imageDocumentPicker = if (isRealSdkAtLeast(Build.VERSION_CODES.KITKAT)) {
        registerForActivityResult(ActivityResultContracts.OpenDocument(), ::cropSelectedImage)
    } else null
    private fun cropSelectedImage(uri: Uri?) {
        if (uri == null) {
            externalActivityInProgress = false
            return
        }
        imageCrop.launch(
            Intent(this, ImageCropActivity::class.java)
                .setData(uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
        )
    }
    private val imageCrop =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            externalActivityInProgress = false
            if (result.resultCode == RESULT_OK) {
                val bytes = AirPlayPersistence.loadCustomAirPlayIconBytes(this)
                settingsBaseline = settingsBaseline?.copy(customIconBytes = bytes)
                updateAirPlayIconPreview()
                appendLog("Custom AirPlay icon updated")
            }
        }

    /**
     * True from any reverse-enter broadcast until the post-exit restore has
     * run or stood down. Tracked independently of the #315 cold-start
     * setting: the camera owning the screen is a fact about the display,
     * not about which recovery strategy is enabled, and the focus-gain
     * side effects below key off it.
     */
    private var reverseCameraActive = false

    /** Increments on every focus loss; delayed fullscreen re-asserts capture
     * it so a loss-gain flap cannot leave flag churn running under an
     * overlay that has already taken the screen back. */
    private var windowFocusGeneration = 0L

    // The full-window viewport stays independent of the letterboxed SurfaceView dimensions.
    internal var videoView: View? = null
    internal var fallbackVideoView: SurfaceView? = null

    // Smooth video (a setting): SurfaceView output with frames released at the iPhone's frame time.
    internal var smoothVideo = false
    // Direct SurfaceView output: hardware overlay without TextureView composition overhead.
    private var directSurfaceView = false
    // Sinks whose sessions are being torn down; their decoders may still render to the current surface
    // until they have released their codecs, so a destroyed surface is detached from them too. A restart
    // and a shutdown can overlap, so this is a set.
    private val retiringSinks = java.util.concurrent.CopyOnWriteArraySet<AndroidMediaSink>()
    internal var sinkReleaseWaitMillis = SINK_RELEASE_WAIT_MILLIS
    private var videoSurfaceProbe: ViewTreeObserver.OnPreDrawListener? = null
    private var pictureBinding: CarPlayPicture.Binding? = null
    internal var picturePanel: View? = null
    internal var picturePanelGeneration = 0
    internal var gestureOverlay: View? = null
    internal var settingsMenu: View? = null
    internal var mfiTargetGroup: RadioGroup? = null
    internal var mfiI2cFields: View? = null
    internal var mfiRemoteFields: View? = null
    internal var mfiErrorView: TextView? = null
    internal var mfiI2cPathInput: EditText? = null
    internal var remoteMfiServerInput: EditText? = null
    internal var remoteMfiTokenInput: EditText? = null
    internal var settingsBaseline: SettingsBaseline? = null
    internal var locationReportingSwitch: Switch? = null
    private var statusView: TextView? = null
    private var statusScrollView: ScrollView? = null
    private var dualModeEntryRow: LinearLayout? = null
    private var wiredEntryCard: TextView? = null
    private var wirelessEntryCard: TextView? = null
    private var onboardingPrompted = false
    internal var resolutionValueView: TextView? = null
    internal var resolutionPreviewView: TextView? = null
    internal var hotspotStatusView: TextView? = null
    internal var manualHotspotFields: View? = null
    internal var hostapdHotspotFields: View? = null

    private fun updateDualModeEntrySelection() {
        val colors = WaitingScreenColors.of(hostAppNight)
        val wiredActive = !wirelessEnabled
        val pillBgColor = if (hostAppNight) Color.rgb(24, 30, 42) else Color.rgb(218, 224, 233)
        val pillStrokeColor = if (hostAppNight) Color.rgb(45, 55, 72) else Color.rgb(200, 208, 218)
        dualModeEntryRow?.background = GradientDrawable().apply {
            setColor(pillBgColor)
            setStroke(dp(1), pillStrokeColor)
            cornerRadius = dp(22).toFloat()
        }
        val activeBgColor = if (hostAppNight) Color.rgb(41, 121, 255) else Color.rgb(26, 115, 232)
        val inactiveTextColor = colors.secondary

        wiredEntryCard?.apply {
            if (wiredActive) {
                setTextColor(Color.WHITE)
                background = GradientDrawable().apply {
                    setColor(activeBgColor)
                    cornerRadius = dp(18).toFloat()
                }
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            } else {
                setTextColor(inactiveTextColor)
                background = null
                typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            }
        }
        wirelessEntryCard?.apply {
            if (!wiredActive) {
                setTextColor(Color.WHITE)
                background = GradientDrawable().apply {
                    setColor(activeBgColor)
                    cornerRadius = dp(18).toFloat()
                }
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            } else {
                setTextColor(inactiveTextColor)
                background = null
                typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            }
        }
    }
    internal var hostapdErrorView: TextView? = null
    internal var existingWifiFields: View? = null
    internal var existingWifiErrorView: TextView? = null
    internal var manualHotspotErrorView: TextView? = null
    internal var iconPreviewView: ImageView? = null
    internal var iconStatusView: TextView? = null
    internal var safeAreaSummaryView: TextView? = null
    internal var safeAreaEditor: View? = null
    internal var safeAreaEditorView: SafeAreaEditorView? = null
    internal var safeAreaEditSize: DisplaySize? = null
    internal var safeAreaEditorActive = false
    internal var externalActivityInProgress = false
    internal var sink: AndroidMediaSink? = null
    internal var controller: CarPlayController? = null
    private var foregroundToken: Any? = null
    /** Enforces the one-owner rule: CarPlay and the Android receiver never run the screen together. */
    // Lazy so it is also available in tests that build the Activity without running onCreate.
    private val mirrorRuntime: MirrorRuntime by lazy {
        MirrorRuntime(object : MirrorRuntime.Actions {
            override fun stopCarPlay() = stopCarPlaySession()
            override fun startAndroid(device: UsbDevice): Boolean =
                com.shilapi.xcertplay.autoreceiver.DiAutoReceiver.start(this@CarPlayHostActivity, device)
            override fun stopAndroid() =
                com.shilapi.xcertplay.autoreceiver.DiAutoReceiver.stop(this@CarPlayHostActivity)
        })
    }
    private val currentSurface: Surface? get() = videoSurfaces.currentSurface
    private val cluster = createClusterOutput()

    private fun createClusterOutput(): CarPlayHostCluster = CarPlayHostCluster(
        host = this,
        currentController = { controller },
        currentSink = { sink },
        streamActive = { SCREEN_TYPE_ALT in activeScreenStreamTypes },
        physicalStream = { clusterStreamOnDisplay },
        adbConfigured = { adbClusterConfigured },
        nightMode = { darkMode },
        appendLog = ::appendLog,
        reconnectAfterLoss = { reconnectAfterLoss(it) },
    )

    // Copies of stream 111 outside the dashboard (centre card, launcher maps) each get their own decoder.
    private val mirrorSink: (String, Surface?) -> Unit = { key, surface -> sink?.setMirrorSurface(SCREEN_TYPE_ALT, key, surface) }
    private val mirrorsChanged: () -> Unit = {
        cluster.updateClusterMapShown()
        if (MapMirrors.launcherShowsMap) CenterMapOverlay.hide()
    }
    // With Usage Access the card shows only over a home screen; null = not known (no monitor).
    private var homeMonitor: HomeScreenMonitor? = null
    private var homeScreenVisible: Boolean? = null
    private var isActivityStarted = false
    private val hideIdleCenterMap = Runnable {
        if (SCREEN_TYPE_ALT !in activeScreenStreamTypes) CenterMapOverlay.hide()
    }
    internal var activeDisplaySize: DisplaySize? = null
    private var pendingDisplaySize: DisplaySize? = null
    internal var sessionDisplay: CarPlaySessionDisplay? = null
    private val carPlayTouch = CarPlayTouchMapper.Gesture()
    private var touchOutsideContent = false
    internal var displayScalePercent = 100
    internal var displayScaleTenths = CarPlayDisplayScale.DEFAULT_TENTHS
    internal var uiScalePercent = CarPlayUiScale.DEFAULT
    internal var displayDiagnosticAttempt: String? = null
    internal var hevcEnabled = true
    internal var hevcSoftwareDecoderEnabled = false
    internal var advancedAudioChannelMappingSupported = false
    internal var advancedAudioChannelMapping = false
    internal var navigationStreamType = android.media.AudioManager.STREAM_MUSIC
    internal var debugLogsEnabled = false
    internal var autoStartOnBoot = false
    internal var manufacturer = AirPlayPersistence.DEFAULT_MANUFACTURER
    internal var model = AirPlayPersistence.DEFAULT_MODEL
    internal var oemLabel = AirPlayPersistence.DEFAULT_OEM_LABEL
    internal var oemLabelInputView: EditText? = null
    internal var fps = AirPlayDisplaySettings.DEFAULT_FPS
    internal var widthPhysicalMm = AirPlayDisplaySettings.DEFAULT_WIDTH_PHYSICAL_MM
    internal var physicalSizeBasis = AirPlayDisplaySettings.DEFAULT_PHYSICAL_SIZE_BASIS
    internal var maximumDetectedWidthPixels = 0
    internal var maximumDetectedHeightPixels = 0
    internal var rightHandDrive = false
    internal var carPlayDock = CarPlayDock.AUTOMATIC
    private var dockAutoHideEnabled = false
    private var dockRevealed = false
    private val hideDockRunnable = Runnable {
        if (dockRevealed) {
            dockRevealed = false
            videoView?.let { updateVideoLayout(it.width, it.height) }
        }
    }
    /** The view areas the next session declares (see createAirPlayConfig). */
    internal var pendingViewAreas: CarPlayViewAreas? = null
    /** The dock the running session declared; null before the first connection. */
    internal var sessionDock: CarPlayDock? = null
    internal var hideTopBar = true
    internal var hideBottomBar = true
    private var harmanFullscreenEnabled = false
    private var harmanFullscreenApplied = false
    internal var safeAreaDrawOutside = true
    internal var locationReportingEnabled = false
    internal var locationPermissionAvailable = false
    internal var microphoneAvailable = false
    private var microphonePermissionResolved = false
    internal var wirelessEnabled = false
    internal var mfiTarget = MfiTarget.LOCAL
    internal var mfiI2cPath = AirPlayPersistence.DEFAULT_MFI_I2C_PATH
    internal var remoteMfiServer = ""
    internal var remoteMfiToken = ""
    private var wirelessPermissionsReady = false
    internal var wirelessHotspotMode = WirelessHotspotMode.WIFI_P2P
    internal var manualHotspotSsid = ""
    internal var existingWifiSsid = ""
    internal var existingWifiPassphrase = ""
    internal var manualHotspotPassphrase = ""
    internal var manualHotspotBand = ManualHotspotBand.AUTO
    internal var manualHotspotChannel = 0
    internal var manualHotspotSecurity = ManualHotspotSecurity.OPEN
    internal var manualHotspotInterface = ""
    internal var hostapdSsid = "DiPlay"
    internal var hostapdPassphrase = ""
    internal var hostapdChannel = 1
    internal var hostapdAppleVendorIe = false
    internal var skipHostapdRadioReload = false
    internal var carplayAutoDisconnectBt = false
    internal var keepUsbBtStandbyAfterHandoff = false
    internal var telephonyDownlinkViaMusic = false
    internal var announcementDuckMedia = false
    private var dockBarRefrontEnabled = false
    private var awaitingVpnConsent = false
    private var vpnConsentLaunchElapsed = 0L
    private var vpnConsentInstantDenyCount = 0
    private var awaitingWirelessPermissions = false
    private var awaitingLocationPermission = false
    private var vpnReady = false
    /**
     * Issue #109: set when the system VPN consent dialog cannot be shown
     * (com.android.vpndialogs missing on stripped head-unit ROMs). Without consent,
     * VpnService.establish() always fails with "Cannot create interface" — proceeding
     * anyway only produces an infinite retry loop with a cryptic error.
     */
    private var vpnConsentUnavailable = false
    private var vpnDeniedDialog: android.app.AlertDialog? = null
    internal var hotspotStatus = HotspotStatus(state = "off")
    internal var menuOpen = false
    private var darkMode = false
    // DiPlay's own chrome theme (waiting screen), separate from the CarPlay night mode
    // above: darkMode is what is sent to the iPhone, hostAppNight is what DiPlay paints.
    private var hostAppNight: Boolean = true
    private var paintWaitingScreen: () -> Unit = {}
    private var carPlayNightMode = CarPlayNightMode.SYSTEM
    private var nightSchedule = CarPlayNightSchedule()
    private var ambientLightThreshold = AmbientLightThreshold()
    private var ambientDelaySeconds = 2
    private var nightModeDiagnosticSource = ThemeModeDiagnostics.Source.CARPLAY_MODE
    private val amapAppThemeListener: (Boolean) -> Unit = {
        if (!isDestroyed && !isFinishing) refreshAppTheme()
    }
    private var amapAppThemeListening = false
    private var trustedClockListening = false
    private val trustedClockListener: () -> Unit = {
        mainHandler.post {
            if (!isDestroyed && !isFinishing) {
                nightModeController.refreshSchedule()
                CarPlayNightState.update(nightModeController.night)
                refreshAppTheme()
            }
        }
    }
    private val nightModeController by lazy {
        CarPlayNightModeController(
            light = AndroidAmbientLight(this),
            scheduler = MainThreadNightModeScheduler(),
            initialNight = darkMode,
            onNightChanged = { night ->
                darkMode = night
                CarPlayNightState.update(night)
                refreshAppTheme()
                paintWaitingScreen()
                cluster.applyClusterTurnOverlay()
                appendLog("CarPlay switched to ${if (night) "night" else "day"} mode")
                logThemeState(nightModeDiagnosticSource, resources.configuration)
                syncAirPlayDarkMode(nightModeDiagnosticSource)
            },
            amap = AndroidAmapDayNightSource(this),
        )
    }
    private val themeDiagnostics = ThemeModeDiagnostics()
    private var lastConfiguration: Configuration? = null
    private var activeAirPlaySession: AirPlaySession? = null
    private val activeScreenStreamTypes = mutableSetOf<Int>()
    internal var handshakeResetInProgress = false
    internal var startAfterHandshakeReset = false
    internal var restartGeneration = 0
    private var reconnectScheduled = false
    internal var sessionLog: SessionLogFile? = null
    internal var gestureFingerCount = 3
    internal var settingsGestureHint: TextView? = null
    internal var recoveryPendingAfterMenu = false
    internal var failurePendingAfterMenu: CarPlayStatus.Failed? = null
    private val shuttingDown = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val reverseCamera = CarPlayReverseCamera(
        activity = this,
        mainHandler = mainHandler,
        sessionActive = { activeAirPlaySession != null },
        fallbackView = { fallbackVideoView },
        sink = { sink },
        isCameraActive = { reverseCameraActive },
        setCameraActive = { reverseCameraActive = it },
        reapplyVideoLayout = ::reapplyVideoLayout,
        appendLog = ::appendLog,
    )
    private val reverseCameraReceiver = reverseCamera.receiver
    private fun registerReverseCameraReceiver() = reverseCamera.register()
    private var sidePanel: LinearLayout? = null
    private var sidePanelClock: android.widget.TextClock? = null
    private var sidePanelBattery: TextView? = null
    internal var sidePanelShown = false
    private val sidePanelTick = object : Runnable {
        override fun run() {
            refreshSidePanel()
            if (sidePanelShown) mainHandler.postDelayed(this, SIDE_PANEL_REFRESH_MILLIS)
        }
    }
    private val teardownExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val airPlayCommandExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val hostGestures = CarPlayHostGestures(
        dp = ::dp,
        onSettingsStart = { count ->
            controller?.sendTouch(emptyList())
            appendLog("Settings swipe tracking started; fingers=$count")
        },
        openSettingsMenu = ::openSettingsMenu,
        extendDockTimeout = {
            mainHandler.removeCallbacks(hideDockRunnable)
            mainHandler.postDelayed(hideDockRunnable, 5000L)
        },
        revealDockTemporarily = ::revealDockTemporarily,
        hideDock = ::hideDock,
    )
    internal val logLines = ArrayDeque<LogEntry>()
    private val expireOldLogLines = Runnable { refreshLogView(System.currentTimeMillis()) }
    private val refreshTurnOverlay = object : Runnable {
        override fun run() {
            com.shilapi.xcertplay.hud.BydNavigationOutputs.refreshTurnOverlay()
            mainHandler.postDelayed(this, 1_000L)
        }
    }
    // Some head units (e.g. BYD DiLink) update resources.configuration for day/night
    // without delivering onConfigurationChanged, so poll while the activity is visible.
    private val pollConfiguration = object : Runnable {
        override fun run() {
            refreshConfiguration(source = ThemeModeDiagnostics.Source.POLL)
            mainHandler.postDelayed(this, CONFIGURATION_POLL_INTERVAL_MILLIS)
        }
    }
    private val applyDisplaySize = Runnable {
        val size = pendingDisplaySize ?: return@Runnable
        pendingDisplaySize = null
        applyDisplaySize(size)
    }

    private val videoSurfaces = CarPlayHostSurfaces(
        liveSink = { sink },
        retiringSinks = retiringSinks,
        isDestroyed = { isDestroyed },
        fallbackHolder = { fallbackVideoView?.holder },
        smoothVideo = { smoothVideo },
        attachSurface = ::attachSurface,
        reapplyVideoLayout = ::reapplyVideoLayout,
        scheduleDisplaySize = ::scheduleDisplaySize,
        appendLog = ::appendLog,
    )
    private val textureListener: TextureView.SurfaceTextureListener = videoSurfaces
    private val fallbackSurfaceCallback: SurfaceHolder.Callback = videoSurfaces

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installWindowKeys()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        NavigationWidgetUpdater.attach(applicationContext)
        CarPlayCallKeys.install(applicationContext)
        // USB-Bluetooth dongle: route Numeric Comparison pairing requests to
        // this Activity's dialog (no-op when no dongle stack is present).
        runCatching {
            UsbBtPairingUiRouter.installOn(
                com.shilapi.xcertplay.bluetooth.CarPlayBluetoothManager.get(this),
            )
        }
        CenterMapOverlay.requestShow = ::showCenterMap
        FloatingDotOverlay.restoreIfEnabled(applicationContext)
        MapMirrors.sink = mirrorSink
        MapMirrors.onChanged = mirrorsChanged
        languagePreferenceAtCreate = AppLocale.preference(this)
        if (isIphoneUsbAttachment(intent)) {
            AirPlayPersistence.saveWirelessEnabled(this, false)
        }
        if (runCatching { DiPlayBootstrap.ensure(this, AirPlayPersistence.loadMfiTarget(this)) }.isFailure) {
            startActivity(Intent(this, DiPlayActivity::class.java))
            finish(); return
        }
        DiPlayBootstrap.restoreUsbBluetooth(this)
        WheelKeyService.restoreIfNeeded(this)
        cluster.register(mainHandler)
        initializeSessionLog()
        installCrashDiagnostics()
        registerReverseCameraReceiver()
        lastConfiguration = Configuration(resources.configuration)
        darkMode = savedInstanceState?.getBoolean("carplay_night_active")
            ?: nightModeOrNull(resources.configuration.uiMode) ?: false
        logThemeState(ThemeModeDiagnostics.Source.CREATE, resources.configuration)
        advancedAudioChannelMappingSupported =
            resources.getBoolean(R.bool.config_advanced_audio_channel_mapping)
        airPlayIdentity = AirPlayPersistence.loadIdentity(this)
        loadPersistedSettings()
        locationPermissionAvailable = hasFineLocationPermission()
        setContentView(buildContentView())
        applyFullscreenMode()
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (picturePanel != null) {
                        closePicturePanel()
                    } else if (menuOpen) {
                        if (safeAreaEditorActive) closeSafeAreaEditor() else cancelSettingsEdits()
                    } else {
                        showDiPlayHome()
                    }
                }
            },
        )

        appendLog(
            "Host started; MFI target=${mfiTargetLabel(mfiTarget)}; " +
                "transport=${if (wirelessEnabled) "wireless" else "wired"}",
        )
        val reusedBackgroundSession = adoptBackgroundSession()
        microphoneAvailable =
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        microphonePermissionResolved = microphoneAvailable
        if (reusedBackgroundSession) {
            updateDebugOverlays()
        } else if (microphonePermissionResolved) {
            requestStartupPrerequisites()
        } else {
            microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    @JvmName("loadPersistedSettings")
    internal fun loadPersistedSettings() {
        carPlayDock = CarPlayDock.load(this)
        dockAutoHideEnabled = AirPlayPersistence.loadDockAutoHide(this)
        carPlayNightMode = AirPlayPersistence.loadCarPlayNightMode(this)
        ambientLightThreshold = AirPlayPersistence.loadAmbientLightThreshold(this)
        ambientDelaySeconds = AirPlayPersistence.loadAmbientDelaySeconds(this)
        nightSchedule = AirPlayPersistence.loadCarPlayNightSchedule(this)
        nightModeController.configure(
            carPlayNightMode,
            nightModeOrNull(resources.configuration.uiMode) ?: false,
            ambientLightThreshold,
            ambientDelaySeconds,
            nightSchedule,
        )
        darkMode = nightModeController.night
        gestureFingerCount = AirPlayPersistence.loadSettingsGestureFingers(this)
        displayScalePercent = AirPlayPersistence.loadDisplayScalePercent(this)
        displayScaleTenths = CarPlayDisplayScale.sanitize((displayScalePercent + 5) / 10)
        // Size is now chosen only through CarPlaySize; ignore the canvas scale older builds stored.
        uiScalePercent = CarPlayUiScale.DEFAULT
        hevcEnabled = AirPlayPersistence.loadHevcEnabled(this)
        hevcSoftwareDecoderEnabled =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                AirPlayPersistence.loadHevcSoftwareDecoderEnabled(this)
        advancedAudioChannelMapping =
            advancedAudioChannelMappingSupported &&
                AirPlayPersistence.loadAdvancedAudioChannelMapping(this)
        navigationStreamType = AirPlayPersistence.loadNavigationStreamType(this)
        debugLogsEnabled = AirPlayPersistence.loadDebugLogsEnabled(this)
        autoStartOnBoot = AirPlayPersistence.loadAutoStartOnBoot(this)
        manufacturer = AirPlayPersistence.loadManufacturer(this)
        model = AirPlayPersistence.loadModel(this)
        oemLabel = AirPlayPersistence.loadOemLabel(this)
        fps = AirPlayPersistence.loadFps(this)
        widthPhysicalMm = AirPlayPersistence.loadWidthPhysicalMm(this)
        physicalSizeBasis = AirPlayPersistence.loadPhysicalSizeBasis(this)
        AirPlayPersistence.loadMaximumDetectedDisplay(this).let { (width, height) ->
            maximumDetectedWidthPixels = width
            maximumDetectedHeightPixels = height
        }
        rightHandDrive = AirPlayPersistence.loadRightHandDrive(this)
        hideTopBar = AirPlayPersistence.loadHideTopBar(this)
        hideBottomBar = AirPlayPersistence.loadHideBottomBar(this)
        harmanFullscreenEnabled = AirPlayPersistence.loadHarmanFullscreen(this)
        safeAreaDrawOutside = AirPlayPersistence.loadSafeAreaDrawOutside(this)
        locationPermissionAvailable = hasFineLocationPermission()
        loadConnectionSettings()
        wirelessPermissionsReady = !wirelessEnabled || hasRequiredWirelessPermissions()
    }

    /**
     * Connection settings owned by the settings screen ([DiPlayActivity]). It saves them in this
     * process while this screen keeps running, so they are re-read on every resume instead of
     * relying on the snapshot [onCreate] took: otherwise the next handshake would keep using the
     * mode, hotspot and MFI settings that were current when this screen was first opened.
     */
    private fun loadConnectionSettings() {
        wirelessEnabled = AirPlayPersistence.loadWirelessEnabled(this)
        mfiTarget = AirPlayPersistence.loadMfiTarget(this)
        mfiI2cPath = AirPlayPersistence.loadMfiI2cPath(this)
        remoteMfiServer = AirPlayPersistence.loadRemoteMfiServer(this)
        remoteMfiToken = AirPlayPersistence.loadRemoteMfiToken(this)
        locationReportingEnabled = AirPlayPersistence.loadLocationReportingEnabled(this)
        wirelessHotspotMode = AirPlayPersistence.loadWirelessHotspotMode(this)
        existingWifiSsid = AirPlayPersistence.loadExistingWifiSsid(this)
        existingWifiPassphrase = AirPlayPersistence.loadExistingWifiPassphrase(this)
        manualHotspotSsid = AirPlayPersistence.loadManualHotspotSsid(this)
        manualHotspotPassphrase = AirPlayPersistence.loadManualHotspotPassphrase(this)
        manualHotspotBand = AirPlayPersistence.loadManualHotspotBand(this)
        manualHotspotChannel = AirPlayPersistence.loadManualHotspotChannel(this)
        manualHotspotSecurity = AirPlayPersistence.loadManualHotspotSecurity(this)
        manualHotspotInterface = AirPlayPersistence.loadManualHotspotInterface(this)
        hostapdSsid = AirPlayPersistence.loadHostapdSsid(this)
        hostapdPassphrase = AirPlayPersistence.loadHostapdPassphrase(this)
        hostapdChannel = AirPlayPersistence.loadHostapdChannel(this)
        hostapdAppleVendorIe = AirPlayPersistence.loadHostapdAppleVendorIe(this)
        skipHostapdRadioReload = AirPlayPersistence.loadSkipHostapdRadioReload(this)
        carplayAutoDisconnectBt = AirPlayPersistence.loadCarplayAutoDisconnectBt(this)
        keepUsbBtStandbyAfterHandoff = AirPlayPersistence.loadKeepUsbBtStandbyAfterHandoff(this)
        telephonyDownlinkViaMusic = AirPlayPersistence.loadTelephonyDownlinkViaMusic(this)
        announcementDuckMedia = AirPlayPersistence.loadAnnouncementDuckMedia(this)
        dockBarRefrontEnabled = AirPlayPersistence.loadDockBarRefront(this)
    }

    internal fun requestStartupPrerequisites() {
        if (locationReportingEnabled && !locationPermissionAvailable) {
            requestLocationPermission()
            return
        }
        if (wirelessEnabled) {
            requestWirelessPermissions()
        } else {
            requestVpnConsent()
        }
    }

    internal fun requestLocationPermission() {
        if (locationPermissionAvailable || awaitingLocationPermission) return
        awaitingLocationPermission = true
        locationPermission.launch(
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION,
            ),
        )
    }

    internal fun hasFineLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    private fun requestVpnConsent() {
        if (awaitingVpnConsent) return
        // The userspace NCM path creates no system VPN. Do not ask for an
        // unrelated, reboot-scoped KitKat VPN grant before starting it.
        if (createRuntimeConfig().userspaceNetworkEnabled) {
            vpnReady = true
            appendLog("Wired userspace network selected; system VPN consent is not required")
            maybeStartCarPlay()
            return
        }
        val consent = try {
            CarPlayVpnService.prepare(this)
        } catch (e: Exception) {
            Log.w(TAG, "CarPlayVpnService.prepare failed", e)
            null
        }
        if (consent == null) {
            vpnReady = true
            maybeStartCarPlay()
        } else {
            vpnReady = false
            awaitingVpnConsent = true
            vpnConsentLaunchElapsed = SystemClock.elapsedRealtime()
            try {
                vpnConsent.launch(consent)
            } catch (e: ActivityNotFoundException) {
                // Issue #109: the VPN consent dialog is missing on this ROM.
                // Ported from jiuyueji/diplay_changan@148eeb9: a ROM that drops the
                // dialog usually does not enforce consent either, so attempt the wired
                // path directly instead of giving up. Any rejection surfaces as
                // AttachResult.Failed, never a crash or infinite retry loop.
                Log.w(TAG, "VPN confirmation dialog not found on device (com.android.vpndialogs missing)", e)
                appendLog("VPN dialog unavailable (com.android.vpndialogs missing); attempting direct wired connection")
                awaitingVpnConsent = false
                vpnConsentUnavailable = true
                vpnReady = true
                runCatching { maybeStartCarPlay() }
                    .onFailure { startError ->
                        appendLog("Wired fallback start failed ${startError.javaClass.simpleName}: ${startError.message}")
                    }
                setStatus(getString(R.string.vpn_consent_launch_failed))
            } catch (e: SecurityException) {
                Log.w(TAG, "VPN confirmation dialog launch permission denied", e)
                appendLog("VPN dialog launch denied; VPN consent cannot be granted on this head unit")
                awaitingVpnConsent = false
                vpnConsentUnavailable = true
                setStatus(getString(R.string.vpn_consent_unavailable))
            }
        }
    }

    // Issue #188: denying VPN consent left the wired session dead with no way back
    // except killing the app. Offer a retry that re-runs the system consent dialog.
    private fun showVpnDeniedRetryDialog() {
        if (shuttingDown.get() || isFinishing || isDestroyed) return
        vpnDeniedDialog?.dismiss()
        vpnDeniedDialog = com.shilapi.xcertplay.settings.SettingsTheme.resolveForApp(this).alertDialogBuilder(this)
            .setTitle(getString(R.string.vpn_consent_was_denied))
            .setMessage(getString(R.string.vpn_consent_denied_retry_hint))
            .setPositiveButton(getString(R.string.vpn_consent_retry)) { _, _ -> requestVpnConsent() }
            .setNegativeButton(getString(R.string.cancel), null)
            .setOnDismissListener { vpnDeniedDialog = null }
            .show()
    }

    private fun requestWirelessPermissions() {
        val permissions = requiredWirelessPermissions()
        if (permissions.all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }) {
            wirelessPermissionsReady = true
            updateHotspotStatusBlock()
            maybeStartCarPlay()
            return
        }
        wirelessPermissionsReady = false
        updateHotspotStatusBlock()
        awaitingWirelessPermissions = true
        wirelessPermissions.launch(permissions.toTypedArray())
    }

    private fun hasRequiredWirelessPermissions(): Boolean =
        requiredWirelessPermissions().all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }

    private fun requiredWirelessPermissions(): List<String> {
        val needsWifiRuntimePermission = wirelessHotspotMode != WirelessHotspotMode.MANUAL &&
            wirelessHotspotMode != WirelessHotspotMode.EXISTING_WIFI
        return when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> buildList {
                add(Manifest.permission.BLUETOOTH_CONNECT)
                add(Manifest.permission.BLUETOOTH_SCAN)
                if (needsWifiRuntimePermission) add(Manifest.permission.NEARBY_WIFI_DEVICES)
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> buildList {
                add(Manifest.permission.BLUETOOTH_CONNECT)
                add(Manifest.permission.BLUETOOTH_SCAN)
                if (needsWifiRuntimePermission) {
                    add(Manifest.permission.ACCESS_COARSE_LOCATION)
                    add(Manifest.permission.ACCESS_FINE_LOCATION)
                }
            }
            isRealSdkAtLeast(Build.VERSION_CODES.M) && needsWifiRuntimePermission -> listOf(
                Manifest.permission.ACCESS_COARSE_LOCATION,
                Manifest.permission.ACCESS_FINE_LOCATION,
            )
            else -> emptyList()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        when (mirrorAttachment(intent)) {
            MirrorDecision.START_CARPLAY -> {
                // A fresh attach is the physical replug the stop messages ask
                // for (issue #359): the stopped episode is over.
                clearStartupRetryStop()
                // An Android session must release the screen before CarPlay can take it; the arbiter
                // would otherwise refuse the CarPlay claim while Android still owns the device.
                if (mirrorRuntime.androidActive) {
                    appendLog("Android session released to make room for CarPlay")
                    mirrorRuntime.stopAndroidOnly()
                }
                if (wirelessEnabled) {
                    if (menuOpen) cancelSettingsEdits()
                    AirPlayPersistence.saveWirelessEnabled(this, false)
                    wirelessEnabled = false
                    wirelessPermissionsReady = true
                    if (controller != null) {
                        restartCarPlay("switching to USB")
                    }
                    requestStartupPrerequisites()
                } else if (controller == null) {
                    requestStartupPrerequisites()
                }
            }
            // An Android phone is served over Android Auto: the merged receiver switches it into
            // AOA accessory mode and speaks AAP to it, so nothing is installed on the phone.
            MirrorDecision.START_ANDROID_AUTO -> onAndroidPhoneAttached(attachedPhone(intent), startReceiver = true)
            MirrorDecision.ANDROID_RECEIVER_MISSING -> onAndroidPhoneAttached(attachedPhone(intent), startReceiver = false)
            MirrorDecision.IGNORE_BY_SETTING -> appendLog("USB device ignored by the phone type setting")
            MirrorDecision.IGNORE_NOT_A_PHONE, null -> Unit
        }
    }

    /** What DiPlay should do with a USB attach broadcast; null when the intent is not an attach. */
    private fun mirrorAttachment(intent: Intent): MirrorDecision? {
        if (intent.action != UsbManager.ACTION_USB_DEVICE_ATTACHED) return null
        val device = androidx.core.content.IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            ?: return null
        return MirrorUsbAttach.decision(this, device)
    }

    private fun onAndroidPhoneAttached(device: UsbDevice?, startReceiver: Boolean) {
        if (!startReceiver) {
            // Android mode is off, which is the default: the receiver stays dormant and the phone
            // is ignored exactly as before it was merged in. Only a driver who picked "Android
            // phone" is told why nothing happened.
            appendLog("Android phone attached; Android mode is off, so the receiver stays dormant")
            if (DiPlayPreferences.phoneType(this) != PhoneTypePreference.ANDROID_ONLY) return
            Toast.makeText(this, getString(R.string.settings_phone_type_android_mode_off), Toast.LENGTH_LONG).show()
            return
        }
        if (device == null) return
        // An Android phone is served over Android Auto, not over its adbd. That means USB debugging
        // has to be *off* the critical path: the transport is AOA, which any phone speaks once it is
        // plugged into a host, so there is nothing here for the driver to enable first.
        appendLog("Android phone attached; starting the merged Android Auto receiver over USB")
        // The receiver from :autoreceiver owns the AOA switch and the session from here on. The
        // arbiter first yields the screen if CarPlay held it, so the two never run together.
        if (!mirrorRuntime.onAndroidPhoneAttached(device)) {
            appendLog("Android Auto receiver refused the start (a session is already running)")
        }
    }

    /** The attached USB device, when this intent is an attach broadcast for one. */
    private fun attachedPhone(intent: Intent): UsbDevice? =
        androidx.core.content.IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_DEVICE, UsbDevice::class.java)

    private fun isIphoneUsbAttachment(intent: Intent): Boolean =
        mirrorAttachment(intent) == MirrorDecision.START_CARPLAY

    override fun onStart() {
        super.onStart()
        isActivityStarted = true
        logThemeState(ThemeModeDiagnostics.Source.START, resources.configuration)
        mainHandler.removeCallbacks(pollConfiguration)
        mainHandler.post(pollConfiguration)
        CenterMapOverlay.onDiPlayScreenShown()
        homeMonitor?.stop()
        homeScreenVisible = null
    }

    override fun onResume() {
        super.onResume()
        if (!AirPlayPersistence.loadOnboardingCompleted(this) && !onboardingPrompted) {
            onboardingPrompted = true
            startActivity(Intent(this, DiPlayActivity::class.java).apply {
                putExtra("page", "onboarding")
            })
        }
        UsbBtPairingUiRouter.register(this)
        if (CarPlayBackgroundSession.hasSession()) {
            appendLog("Activity resumed while CarPlay controller is retained")
        }
        DiPlayBootstrap.restoreUsbBluetooth(this)
        oemLabel = AirPlayPersistence.loadOemLabel(this)
        val savedNightMode = AirPlayPersistence.loadCarPlayNightMode(this)
        val savedThreshold = AirPlayPersistence.loadAmbientLightThreshold(this)
        val savedDelay = AirPlayPersistence.loadAmbientDelaySeconds(this)
        val savedSchedule = AirPlayPersistence.loadCarPlayNightSchedule(this)
        val systemNight = nightModeOrNull(resources.configuration.uiMode) ?: false
        if (savedNightMode != carPlayNightMode || savedThreshold != ambientLightThreshold ||
            savedDelay != ambientDelaySeconds || savedSchedule != nightSchedule) {
            carPlayNightMode = savedNightMode
            ambientLightThreshold = savedThreshold
            ambientDelaySeconds = savedDelay
            nightSchedule = savedSchedule
            nightModeController.configure(carPlayNightMode, systemNight, ambientLightThreshold, ambientDelaySeconds,
                nightSchedule)
        }
        nightModeController.resume(systemNight)
        darkMode = nightModeController.night
        CarPlayNightState.update(darkMode)
        syncAmapAppThemeListener(resumed = true)
        refreshAppTheme()
        if (activeAirPlaySession != null) {
            syncAirPlayDarkMode(ThemeModeDiagnostics.Source.RESUME)
            val fallbackSurface = fallbackVideoView?.holder?.surface
            if (fallbackSurface != null && fallbackSurface.isValid) {
                videoSurfaces.restore(fallbackSurface)
                attachSurface(fallbackSurface)
            }
            sink?.refreshPicture(SCREEN_TYPE_MAIN)
            if (!AirPlayPersistence.loadCarBluetoothAudio(this)) {
                controller?.takeMainAudioAndScreen()
            }
        }
        if (!menuOpen) {
            displayScalePercent = AirPlayPersistence.loadDisplayScalePercent(this)
            displayScaleTenths = CarPlayDisplayScale.sanitize((displayScalePercent + 5) / 10)
            updateResolutionMenu()
        }
        if (intent.getBooleanExtra("picture_controls", false)) {
            intent.removeExtra("picture_controls")
            openPicturePanel()
        }
        val languagePreference = AppLocale.preference(this)
        if (Build.VERSION.SDK_INT < 33 && languagePreference != languagePreferenceAtCreate) {
            languagePreferenceAtCreate = languagePreference
            recreate()
            return
        }
        if (!menuOpen) {
            val previousWireless = wirelessEnabled
            loadConnectionSettings()
            if (previousWireless != wirelessEnabled) {
                if (!wirelessEnabled) {
                    runCatching {
                        com.shilapi.xcertplay.bluetooth.CarPlayBluetoothManager.get(this).disable()
                    }
                } else {
                    runCatching {
                        com.shilapi.xcertplay.bluetooth.CarPlayBluetoothManager.get(this).enable()
                    }
                }
                if (controller != null) {
                    clearStartupRetryStop()
                    restartCarPlay("switching to ${if (wirelessEnabled) "wireless" else "USB"}")
                }
                requestStartupPrerequisites()
            }
            val savedDockAutoHide = AirPlayPersistence.loadDockAutoHide(this)
            if (savedDockAutoHide != dockAutoHideEnabled) {
                dockAutoHideEnabled = savedDockAutoHide
                dockRevealed = false
                videoView?.let { updateVideoLayout(it.width, it.height) }
            }
        }
        locationPermissionAvailable = hasFineLocationPermission()
        if (locationReportingEnabled && !locationPermissionAvailable && !menuOpen) {
            requestLocationPermission()
        }
        wirelessPermissionsReady = !wirelessEnabled || hasRequiredWirelessPermissions()
        advancedAudioChannelMapping =
            advancedAudioChannelMappingSupported &&
                AirPlayPersistence.loadAdvancedAudioChannelMapping(this)
        cluster.syncMonitor()
        if (!menuOpen) gestureFingerCount = AirPlayPersistence.loadSettingsGestureFingers(this)
        settingsGestureHint?.text = getString(R.string.open_diplay_settings_hint, gestureFingerCount)
        cluster.resume()
        mainHandler.removeCallbacks(refreshTurnOverlay)
        mainHandler.post(refreshTurnOverlay)
        var systemBarsChanged = false
        if (!menuOpen) {
            val savedHideTopBar = AirPlayPersistence.loadHideTopBar(this)
            val savedHideBottomBar = AirPlayPersistence.loadHideBottomBar(this)
            val savedHarmanFullscreen = AirPlayPersistence.loadHarmanFullscreen(this)
            systemBarsChanged = hideTopBar != savedHideTopBar ||
                hideBottomBar != savedHideBottomBar ||
                harmanFullscreenEnabled != savedHarmanFullscreen
            hideTopBar = savedHideTopBar
            hideBottomBar = savedHideBottomBar
            harmanFullscreenEnabled = savedHarmanFullscreen
        }
        maybeStartCarPlay()
        applyFullscreenMode()
        if (systemBarsChanged) refreshDisplaySizeAfterLayout()
        videoView?.post {
            val view = videoView ?: return@post
            if (view.width > 0 && view.height > 0) {
                scheduleDisplaySize(view.width, view.height)
            }
        }
    }

    private var adbClusterConfigured = false
    // Whether the running session's cluster stream was sized for a physical cluster display.
    private var clusterStreamOnDisplay = false

    @JvmName("clusterDisplayConfig")
    internal fun clusterDisplayConfig(): AirPlayDisplayConfig? {
        adbClusterConfigured = false
        clusterStreamOnDisplay = false
        if (!AirPlayPersistence.loadClusterMapEnabled(this)) return null
        if (AdbClusterRouter.enabled(this) && ClusterActivityOutput.hasConfirmedRoute()) {
            adbClusterConfigured = true
            clusterStreamOnDisplay = true
            return DiLink4ClusterDisplay.streamConfig(AirPlayPersistence.loadClusterContent(this),
                AirPlayPersistence.loadClusterMarkerHorizontalStep(this),
                AirPlayPersistence.loadClusterMarkerVerticalStep(this),
                AirPlayPersistence.loadClusterSafeAreaRect(this)).also {
                MapMirrors.streamAspect = it.widthPixels.toDouble() / it.heightPixels
                appendLog("Cluster activity: requesting stream 111 at ${it.widthPixels}x${it.heightPixels}; safeArea=${it.safeArea} drawOutside=${it.safeAreaDrawOutside}; ADB task routing")
            }
        }
        val theme = cluster.effectiveClusterTheme()
        val display = ClusterMapPresentation.findDisplay(this, theme)
        if (display != null) {
            val size = ClusterMapPresentation.sizeOf(display)
            if (size.x > 0 && size.y > 0) {
                clusterStreamOnDisplay = true
                if (DiLink51ClusterLayout.supported()) {
                    val plan = DiLink51ClusterLayout.plan(size.x, size.y, theme) ?: return null
                    return DiLink51ClusterLayout.streamConfig().also {
                        MapMirrors.streamAspect = it.widthPixels.toDouble() / it.heightPixels
                        appendLog("Cluster map: fixed 1920x720 stream; layout=$theme viewport=$plan")
                    }
                }
                if (DiLink4ClusterDisplay.matches(display.name, size.x, size.y)) {
                    return DiLink4ClusterDisplay.streamConfig(
                        AirPlayPersistence.loadClusterContent(this),
                        AirPlayPersistence.loadClusterMarkerHorizontalStep(this),
                        AirPlayPersistence.loadClusterMarkerVerticalStep(this),
                        AirPlayPersistence.loadClusterSafeAreaRect(this),
                    ).also { MapMirrors.streamAspect = it.widthPixels.toDouble() / it.heightPixels }
                }
                val requestedScale = AirPlayPersistence.loadClusterMapScalePercent(this)
                fun streamAt(scale: Int) = CarPlayClusterDisplay.config(
                    size.x,
                    size.y,
                    scale,
                    AirPlayPersistence.loadClusterMarkerHorizontalStep(this),
                    AirPlayPersistence.loadClusterMarkerVerticalStep(this),
                    AirPlayPersistence.loadClusterContent(this),
                )
                val requested = streamAt(requestedScale)
                // The smaller-map preset enlarges the encoded canvas beyond this panel. Probe
                // the same selected hardware decoder as the main-screen enlargement guard.
                val effective = if (requestedScale > 100) {
                    val support = largerCanvasSupport(requested)
                    appendLog("Cluster map: ${support.details}")
                    if (support.supported) requested else {
                        val native = streamAt(100)
                        val fallback = if (largerCanvasSupport(native).supported) 100
                            else CarPlayClusterDisplay.STREAM_SCALE_PERCENT
                        AirPlayPersistence.saveClusterMapScalePercent(this, fallback)
                        appendLog("Cluster map: scale $requestedScale% refused (${support.reason}); using $fallback%")
                        streamAt(fallback)
                    }
                } else requested
                return effective.also {
                    MapMirrors.streamAspect = it.widthPixels.toDouble() / it.heightPixels
                    appendLog("Cluster map: requesting ${it.widthPixels}x${it.heightPixels} on ${size.x}x${size.y} safeArea=${it.safeArea} url=${it.initialUrl}")
                }
            }
        }
        // Fallback for head units without physical cluster projection (e.g. DiLink 3.0/3.5 without digital cluster):
        // Provide standard virtual cluster stream (1280x720, 16:9 aspect) for CenterMapOverlay and MapEmbedService.
        MapMirrors.streamAspect = MapMirrors.VIRTUAL_STREAM_ASPECT
        return CarPlayClusterDisplay.config(
            widthPixels = 1280,
            heightPixels = 720,
            scalePercent = 100,
            content = AirPlayPersistence.loadClusterContent(this),
            baseSafeArea = CarPlayClusterDisplay.VIRTUAL_SAFE_AREA_PERCENT,
        ).also {
            appendLog("Cluster map: requesting virtual ${it.widthPixels}x${it.heightPixels} (16:9) stream for launcher/center card")
        }
    }

    internal fun installWindowKeys() = window.interceptKeys(::handleWindowKey)

    // Hardware navigation belongs to the iPhone-rendered CarPlay UI, not Android View focus.
    private fun handleWindowKey(event: KeyEvent): Boolean {
        val physicalKey = Triple(event.deviceId, event.keyCode, event.scanCode)
        val downOrUp = event.action == KeyEvent.ACTION_DOWN || event.action == KeyEvent.ACTION_UP
        if (downOrUp && physicalKey in legacySiriPresses) {
            if (event.action == KeyEvent.ACTION_UP) {
                legacySiriPresses.remove(physicalKey)
                requestLegacySiri(event.keyCode)
            }
            return true
        }
        // A release/repeat belongs to its original press even if a call, session or setting changed.
        if (downOrUp && siriKeyPresses.hasConsumedPress(physicalKey)) {
            siriKeyPresses.filter(physicalKey, event.action == KeyEvent.ACTION_DOWN, event.repeatCount == 0) {
                WheelZoomKeys.Action.PASS
            }
            return true
        }
        if (!menuOpen && AndroidTvInputMode.shouldUseKnobAsPrimaryInput(this) &&
            CarPlayRemoteKeys.dispatch(event, controller)) {
            if (event.repeatCount == 0) {
                Log.d(
                    TAG,
                    "remote key ${KeyEvent.keyCodeToString(event.keyCode)} action=${event.action}",
                )
            }
            return true
        }

        // During a CarPlay call the wheel's call key answers on the iPhone instead of opening BYD's phone app.
        if (CarPlayCallKeys.onKey(this, event.keyCode, event.action == KeyEvent.ACTION_DOWN, controller)) return true

        // The wheel key service, when it runs, takes an assigned Siri key before this window sees it.
        val assignedKey = WheelZoomSettings.isSiriKey(this, WheelKey.of(event))
        val assignedAction = if (downOrUp) siriKeyPresses.filter(
            physicalKey, event.action == KeyEvent.ACTION_DOWN, event.repeatCount == 0,
        ) {
            if (activeAirPlaySession == null || !assignedKey || inCall(this)) {
                return@filter WheelZoomKeys.Action.PASS
            }
            if (siriKey.opens(event.eventTime)) {
                val message = "Siri: assigned key ${event.keyCode} sent=${controller?.requestSiri() == true}"
                Log.i(WheelKeyService.TAG, message)
                appendLog(message)
            }
            WheelZoomKeys.Action.CONSUME
        } else WheelZoomKeys.Action.PASS
        if (assignedAction != WheelZoomKeys.Action.PASS) return true
        if (downOrUp && assignedKey) return false

        // Media keys that reach this window (typical on aftermarket head units whose wheel
        // keys are not routed to the media session) go to the iPhone as CarPlay media HID
        // presses, mirroring the GKUI/ECARX broadcast path. Consuming them here keeps the
        // media session from seeing the same press a second time.
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 &&
            CarPlayMediaKeys.handleWheelMediaKey(event.keyCode)) {
            return true
        }

        // Keep DiPlay's existing steering-wheel/voice-key Siri handling intact.
        if (!CarPlayMediaButton.opensSiri(event.keyCode)) return false
        if (event.action == KeyEvent.ACTION_DOWN) legacySiriPresses.add(physicalKey)
        if (event.action == KeyEvent.ACTION_UP) {
            requestLegacySiri(event.keyCode)
        }
        return true
    }

    private fun requestLegacySiri(keyCode: Int) {
        val sent = controller?.requestSiri() == true
        appendLog("Siri: voice key $keyCode sent=$sent")
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // IKTCRS §1: the boot watchdog must not conclude "already in front"
        // from the task list alone — on some head units the OEM desktop covers
        // DiPlay while its task is still top. Window focus is the signal that
        // the user can actually see the window.
        BootFrontingPolicy.ownWindowFocused = hasFocus
        if (hasFocus) {
            hostGestures.resetSettings()
            touchOutsideContent = false
            reverseCamera.onWindowFocusGained()
            refreshConfiguration(source = ThemeModeDiagnostics.Source.WINDOW_FOCUS)
            // While a reverse camera is believed up, a focus gain is a flap
            // in its arrival, not its departure: applying fullscreen flags
            // and rebuilding the picture here disturbs the camera's tenure
            // and can displace it for the rest of the manoeuvre. The
            // post-exit restore runs the same work once the exit is real.
            // The age cap keeps a never-cleared flag (a missed exit
            // broadcast) from gating refreshes forever.
            if (reverseCamera.blocksFocusRefresh()) {
                appendLog("Display: focus gained while reverse camera is active; fullscreen and picture refresh deferred to reverse exit")
            } else {
                applyFullscreenMode()
                scheduleHarmanFullscreenReassert()

                // Issues #251/#252: a reverse-camera overlay usually takes window focus
                // without pausing the activity, so onResume's picture refresh never runs
                // when it closes — the (still decoding) picture stayed black for seconds
                // until the stream happened to refresh itself. Refresh on focus regain.
                // Issue #290: the same cycle can leave the fitted video bounds at the
                // shrunken camera size; focus regain is when the window size is final,
                // so recompute the fit there too.
                if (activeAirPlaySession != null) {
                    sink?.refreshPicture(SCREEN_TYPE_MAIN)
                    reapplyVideoLayout()
                    mainHandler.postDelayed({
                        if (activeAirPlaySession != null && !isDestroyed && !isFinishing && hasWindowFocus()) {
                            sink?.refreshPicture(SCREEN_TYPE_MAIN)
                        }
                    }, 300)
                }
            }
        } else {
            windowFocusGeneration++
            mainHandler.removeCallbacks(hideDockRunnable)
            hostGestures.resetDock()
            if (dockRevealed) {
                dockRevealed = false
                videoView?.let { updateVideoLayout(it.width, it.height) }
            }

        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("carplay_night_active", darkMode)
        super.onSaveInstanceState(outState)
    }

    override fun onPause() {
        mainHandler.removeCallbacks(hideDockRunnable)
        UsbBtPairingUiRouter.unregister(this)
        nightModeController.pause()
        syncAmapAppThemeListener(resumed = false)
        super.onPause()
    }

    override fun onStop() {
        closePicturePanel()
        // The controller, USB/iAP2 link, and VPN attachment intentionally outlive the UI.
        isActivityStarted = false
        if (CarPlayBackgroundSession.hasSession()) {
            appendLog("Activity stopped while CarPlay controller remains retained")
        }
        logThemeState(ThemeModeDiagnostics.Source.STOP, resources.configuration)
        mainHandler.removeCallbacks(pollConfiguration)
        super.onStop()
        if (!isFinishing && !isChangingConfigurations) CenterMapOverlay.scheduleShow()
    }

    /** Shows the dashboard map as a card on the centre screen while DiPlay is in the background. */
    private fun showCenterMap() {
        if (isDestroyed || shuttingDown.get() || sink == null || isActivityStarted) return
        if (!AirPlayPersistence.loadCenterMapOverlay(this) || !AirPlayPersistence.loadClusterMapEnabled(this)) return
        if (!AirPlayPersistence.loadCenterMapFollowsDashboard(this)) return
        if (MapMirrors.launcherShowsMap) return // the launcher has the map on its own screen
        // Without the stream the card would stay black; it follows once the stream starts.
        if (SCREEN_TYPE_ALT !in activeScreenStreamTypes) return
        if (!CenterMapOverlay.permitted(this)) {
            appendLog("Centre map: no permission to draw over other apps")
            return
        }
        // Without Usage Access or when auto-hide is disabled, the card shows over any app, as before.
        if (AirPlayPersistence.loadCenterMapAutoHide(this) && HomeScreenMonitor.hasAccess(this)) {
            val monitor = homeMonitor ?: HomeScreenMonitor(this, ::onHomeScreenVisible).also { homeMonitor = it }
            if (!monitor.running) {
                monitor.start() // its first answer shows the card
                return
            }
            if (homeScreenVisible != true) {
                CenterMapOverlay.hide()
                return
            }
        }
        if (CenterMapOverlay.shown) return
        val shown = CenterMapOverlay.show(applicationContext, MapMirrors.streamAspect, ::onCenterMapSurface) {
            startActivity(Intent(this, CarPlayHostActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        appendLog("Centre map: card ${if (shown) "shown" else "failed"} streamActive=${SCREEN_TYPE_ALT in activeScreenStreamTypes}")
    }

    private fun onHomeScreenVisible(visible: Boolean) {
        homeScreenVisible = visible
        appendLog("Centre map: home screen ${if (visible) "in front" else "not in front"}")
        if (!AirPlayPersistence.loadCenterMapAutoHide(this)) {
            homeMonitor?.stop()
            if (!isActivityStarted && !CenterMapOverlay.diPlayInFront()) showCenterMap()
        } else if (!visible) CenterMapOverlay.hide()
        else if (!isActivityStarted && !CenterMapOverlay.diPlayInFront()) showCenterMap()
    }

    private fun onCenterMapSurface(surface: Surface?) {
        MapMirrors.set(MapMirrors.CARD, surface)
        appendLog(if (surface != null) "Centre map: mirroring the dashboard stream" else "Centre map: mirror stopped")
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshConfiguration(newConfig, ThemeModeDiagnostics.Source.CALLBACK)
        applyFullscreenMode()
        connectionUi.updateMaxWidth(resources.displayMetrics.widthPixels)
        scrollLogsToBottom()
        videoView?.post {
            val view = videoView ?: return@post
            scheduleDisplaySize(view.width, view.height)
        }
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        applyFullscreenMode()
        videoView?.post {
            val view = videoView ?: return@post
            scheduleDisplaySize(view.width, view.height)
        }
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(reverseCameraReceiver) }
        resetSidePanel()
        nightModeController.pause()
        syncAmapAppThemeListener(resumed = false)
        pictureBinding?.close()
        pictureBinding = null
        removeVideoSurfaceProbe()
        fallbackVideoView?.holder?.removeCallback(fallbackSurfaceCallback)
        mainHandler.removeCallbacks(refreshTurnOverlay)
        mainHandler.removeCallbacks(hideDockRunnable)
        cluster.stopListening()
        mainHandler.removeCallbacks(hideIdleCenterMap)
        homeMonitor?.stop()
        CenterMapOverlay.hide()
        if (CenterMapOverlay.requestShow == (::showCenterMap)) CenterMapOverlay.requestShow = null
        if (MapMirrors.sink === mirrorSink) {
            MapMirrors.sink = null
            MapMirrors.setStreamActive(false)
        }
        if (MapMirrors.onChanged === mirrorsChanged) MapMirrors.onChanged = null
        cluster.dismissClusterPresentation()
        mainHandler.removeCallbacks(applyDisplaySize)
        mainHandler.removeCallbacks(expireOldLogLines)
        mainHandler.removeCallbacks(pollConfiguration)
        videoSurfaces.clear()
        fallbackVideoView = null
        videoLayout.clear()
        sessionLog?.append("Activity destroyed")
        sessionLog?.close()
        if (crashDiagnosticLog === sessionLog) crashDiagnosticLog = null
        sessionLog = null
        vpnDeniedDialog?.dismiss()
        vpnDeniedDialog = null
        super.onDestroy()
    }

    private fun buildContentView(): View {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val video = TextureView(this).apply {
            isOpaque = false
            surfaceTextureListener = textureListener
            // Issue #240: on rectangular head-unit screens the system or theme may apply
            // rounded-corner clipping that cuts off CarPlay edges. The toggle forces a
            // flat right-angle fill instead.
            if (AirPlayPersistence.loadForceSquareCorners(this@CarPlayHostActivity)) {
                if (isRealSdkAtLeast(21)) {
                    HostApi21.clearOutline(this)
                }
            }
        }
        pictureBinding = CarPlayPicture.Binding(video)
        val gestureLayer = View(this).apply {
            isClickable = true
            setOnTouchListener { view, event -> onHostTouch(view, event) }
        }
        root.addView(video, FrameLayout.LayoutParams(-1, -1))
        root.addView(gestureLayer, FrameLayout.LayoutParams(-1, -1))
        // Measure the preparation content naturally, then fit it inside the safe viewport.
        val viewport = object : FrameLayout(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                getChildAt(0)?.measure(
                    View.MeasureSpec.makeMeasureSpec((measuredWidth - paddingLeft - paddingRight).coerceAtLeast(0), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                )
            }
        }.apply {
            isClickable = true
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        val icon = ImageView(this).apply {
            setImageResource(R.drawable.ic_carplay)
            contentDescription = getString(R.string.carplay)
        }
        panel.addView(icon, LinearLayout.LayoutParams(dp(88), dp(88)))
        val title = TextView(this).apply {
            text = getString(R.string.diplay)
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        panel.addView(title)
        // IKTCRS §3: dual connection entries on home panel
        val modeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(3), dp(3), dp(3), dp(3))
        }
        val wiredBtn = TextView(this).apply {
            text = getString(R.string.settings_connect_wired)
            isSingleLine = true
            textSize = 14f
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            setOnClickListener {
                if (wirelessEnabled) {
                    wirelessEnabled = false
                    AirPlayPersistence.saveWirelessEnabled(this@CarPlayHostActivity, false)
                    updateDualModeEntrySelection()
                    restartCarPlay("switching to wired from home entry card")
                }
            }
        }
        val wirelessBtn = TextView(this).apply {
            text = getString(R.string.settings_connect_wireless)
            isSingleLine = true
            textSize = 14f
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            setOnClickListener {
                if (!wirelessEnabled) {
                    wirelessEnabled = true
                    AirPlayPersistence.saveWirelessEnabled(this@CarPlayHostActivity, true)
                    updateDualModeEntrySelection()
                    restartCarPlay("switching to wireless from home entry card")
                }
            }
        }
        wiredEntryCard = wiredBtn
        wirelessEntryCard = wirelessBtn
        modeRow.addView(wiredBtn, LinearLayout.LayoutParams(0, -1, 1f))
        modeRow.addView(wirelessBtn, LinearLayout.LayoutParams(0, -1, 1f))
        dualModeEntryRow = modeRow
        updateDualModeEntrySelection()
        panel.addView(modeRow, LinearLayout.LayoutParams(dp(300), dp(44)).apply {
            topMargin = dp(14)
            bottomMargin = dp(10)
        })
        val stage = TextView(this).apply {
            text = getString(R.string.getting_carplay_ready)
            gravity = Gravity.CENTER
        }
        panel.addView(stage)
        val diagnostic = TextView(this).apply {
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(168, 182, 202))
            setPadding(0, dp(8), 0, 0)
            maxLines = 4
        }
        panel.addView(diagnostic)
        val chainDots = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, 0)
            visibility = View.GONE
        }
        panel.addView(chainDots)
        val chainStepLine = TextView(this).apply {
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(168, 182, 202))
            setPadding(0, dp(6), 0, 0)
            visibility = View.GONE
        }
        panel.addView(chainStepLine)
        val chainHint = TextView(this).apply {
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(168, 182, 202))
            setPadding(dp(24), dp(6), dp(24), 0)
            visibility = View.GONE
        }
        panel.addView(chainHint)
        val instructions = TextView(this).apply {
            text = if (wirelessEnabled) getString(R.string.keep_your_iphone_nearby_with_bluetooth_and_wi_fi_on_allow)
                else getString(R.string.use_a_usb_data_cable_and_unlock_your_iphone_allow_trust_an)
            gravity = Gravity.CENTER
        }
        panel.addView(instructions)
        val recovery = Button(this).apply {
            text = getString(R.string.reset_carplay_wi_fi)
            isAllCaps = false
            visibility = View.GONE
            setOnClickListener { showDiPlayHome("wireless-recovery") }
            wifiRecoveryButton = this
        }
        panel.addView(recovery, LinearLayout.LayoutParams(dp(300), dp(64)).apply { bottomMargin = dp(12) })
        val retry = Button(this).apply {
            text = getString(R.string.retry_carplay_connection)
            isAllCaps = false
            visibility = View.GONE
            setOnClickListener {
                if (!CarPlayBackgroundSession.isOwner(this@CarPlayHostActivity) ||
                    shuttingDown.get() || menuOpen || handshakeResetInProgress) return@setOnClickListener
                startupRetryBudget.manualRetry()
                reconnectAttempts = 0
                clearStartupRetryStop()
                restartCarPlay(getString(R.string.connecting_to_your_iphone))
            }
            startupRetryButton = this
        }
        panel.addView(retry, LinearLayout.LayoutParams(dp(300), dp(64)).apply { bottomMargin = dp(12) })
        val back = Button(this).apply {
            text = getString(R.string.back_to_diplay)
            isAllCaps = false
            setTextColor(Color.rgb(12, 17, 27))
            background = GradientDrawable().apply {
                setColor(Color.rgb(166, 200, 255))
                cornerRadius = dp(20).toFloat()
            }
            setOnClickListener { showDiPlayHome() }
        }
        panel.addView(back, LinearLayout.LayoutParams(dp(300), dp(64)))
        val gestureHint = TextView(this).apply {
            text = getString(R.string.open_diplay_settings_hint, gestureFingerCount)
            gravity = Gravity.CENTER
        }
        panel.addView(gestureHint)
        paintWaitingScreen = {
            val colors = WaitingScreenColors.of(hostAppNight)
            viewport.setBackgroundColor(colors.background)
            title.setTextColor(colors.text)
            stage.setTextColor(colors.text)
            diagnostic.setTextColor(colors.secondary)
            chainStepLine.setTextColor(colors.secondary)
            chainHint.setTextColor(colors.secondary)
            instructions.setTextColor(colors.secondary)
            gestureHint.setTextColor(colors.secondary)
            updateDualModeEntrySelection()
        }
        hostAppNight = resolveAppNightForContext(this, fallbackNight = hostAppNight)
        paintWaitingScreen()
        viewport.addView(panel, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        root.addView(viewport, FrameLayout.LayoutParams(-1, -1))
        // Above the video and gesture layer, below the menus.
        sidePanel = buildSidePanel().also { root.addView(it, FrameLayout.LayoutParams(0, 0)) }
        var preparationHeight = -1
        fun updatePreparationLayout() {
            val height = viewport.height - viewport.paddingTop - viewport.paddingBottom
            if (height <= 0) return
            // Interpolate within the short viewport range; keep regular screens at their existing size.
            val fraction = ((height.toFloat() / resources.displayMetrics.density - 240f) / 240f).coerceIn(0f, 1f)
            fun size(short: Float, regular: Float) = short + (regular - short) * fraction
            fun spacing(short: Float, regular: Float) = dp(size(short, regular).toInt())
            val availableWidth = viewport.width - viewport.paddingLeft - viewport.paddingRight - dp(48)
            val buttonWidth = minOf(dp(300), availableWidth.coerceAtLeast(dp(48)))
            for (button in listOf(back, recovery, retry)) {
                if (button.layoutParams.width != buttonWidth) {
                    button.layoutParams = button.layoutParams.apply { width = buttonWidth }
                }
            }
            if (preparationHeight == height) return
            preparationHeight = height
            panel.setPadding(dp(24), spacing(16f, 32f), dp(24), spacing(16f, 32f))
            val iconSize = spacing(54f, 88f)
            icon.layoutParams = LinearLayout.LayoutParams(iconSize, iconSize)
            title.textSize = size(26f, 34f)
            title.setPadding(0, spacing(8f, 18f), 0, spacing(6f, 14f))
            stage.textSize = size(19f, 22f)
            instructions.textSize = size(15f, 17f)
            instructions.setPadding(0, spacing(8f, 14f), 0, spacing(12f, 24f))
            for (button in listOf(back, recovery, retry)) {
                button.textSize = size(17f, 18f)
                button.layoutParams = button.layoutParams.apply { this.height = spacing(50f, 64f) }
            }
            gestureHint.textSize = size(12.5f, 13f)
            gestureHint.setPadding(0, spacing(10f, 20f), 0, 0)
        }
        fun fitPreparationContent() {
            val availableHeight = viewport.height - viewport.paddingTop - viewport.paddingBottom
            if (panel.height <= 0 || availableHeight <= 0) return
            val landscape = viewport.width - viewport.paddingLeft - viewport.paddingRight > availableHeight
            val scale = if (landscape) minOf(1f, availableHeight.toFloat() / panel.height) else 1f
            panel.scaleX = scale
            panel.scaleY = scale
        }
        panel.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> fitPreparationContent() }
        viewport.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            updatePreparationLayout()
            fitPreparationContent()
        }
        ViewCompat.setOnApplyWindowInsetsListener(viewport) { _, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            viewport.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            viewport.post { updatePreparationLayout() }
            insets
        }
        ViewCompat.requestApplyInsets(viewport)
        settingsMenu = buildSettingsMenu().apply { visibility = View.GONE }
        root.addView(settingsMenu, FrameLayout.LayoutParams(-1, -1))
        safeAreaEditor = buildSafeAreaEditor().apply { visibility = View.GONE }
        root.addView(safeAreaEditor, FrameLayout.LayoutParams(-1, -1))
        videoView = video
        smoothVideo = AirPlayPersistence.loadSmoothVideo(this)
        directSurfaceView = AirPlayPersistence.loadDirectSurfaceView(this)
        observeVideoWindow(video)
        gestureOverlay = gestureLayer
        settingsGestureHint = gestureHint
        connectionUi.bind(viewport, stage, diagnostic, chainDots, chainStepLine, chainHint)
        updateDebugOverlays()
        return root
    }

    // DiPlay's side panel: placed over the part of the stream CarPlay leaves black (placeSidePanel), so it
    // follows the video when it is letterboxed; touches elsewhere still reach the gesture layer and CarPlay.
    private fun buildSidePanel(): LinearLayout {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isClickable = true
            visibility = View.GONE
            setBackgroundColor(MENU_BACKGROUND)
            setPadding(dp(24), dp(24), dp(24), dp(24))
        }
        val clock = android.widget.TextClock(this).apply {
            format24Hour = "HH:mm"
            format12Hour = "h:mm"
            textSize = 72f
            setTextColor(MENU_TEXT)
            gravity = Gravity.CENTER
        }
        sidePanelClock = clock
        panel.addView(clock)
        sidePanelBattery = TextView(this).apply {
            textSize = 30f
            setTextColor(MENU_SECONDARY)
            gravity = Gravity.CENTER
            setPadding(0, dp(24), 0, dp(32))
        }
        panel.addView(sidePanelBattery)
        panel.addView(Button(this).apply {
            text = getString(R.string.side_panel_full_screen)
            textSize = 22f
            setOnClickListener { showSidePanel(false) }
        })
        return panel
    }

    // Repaints the side panel for the current app theme without rebuilding it,
    // so a theme flip never disturbs its placement or visibility.
    private fun paintSidePanel() {
        sidePanel?.setBackgroundColor(MENU_BACKGROUND)
        sidePanelClock?.setTextColor(MENU_TEXT)
        sidePanelBattery?.setTextColor(MENU_SECONDARY)
    }

    // The panel's strip of the stream, mapped through the video's layout in the window.
    private fun placeSidePanel(viewWidth: Int, viewHeight: Int) {
        val panel = sidePanel ?: return
        val display = sessionDisplay ?: return
        val strip = display.viewAreas?.let { it.panelRect(it.current) } ?: return
        val content = contentRect(viewWidth, viewHeight)
        val scaleX = content.width / display.width
        val scaleY = content.height / display.height
        val left = Math.round(content.left + strip.originX * scaleX)
        val top = Math.round(content.top + strip.originY * scaleY)
        panel.layoutParams = FrameLayout.LayoutParams(
            Math.round(content.left + (strip.originX + strip.width) * scaleX) - left,
            Math.round(content.top + (strip.originY + strip.height) * scaleY) - top,
            // Stream coordinates are physical pixels, independent of the UI's reading direction.
            Gravity.TOP or Gravity.LEFT,
        ).apply { leftMargin = left; topMargin = top }
    }

    internal fun showSidePanel(show: Boolean) {
        val areas = sessionDisplay?.viewAreas ?: return
        val view = videoView ?: return
        val split = isMultiWindowActive()
        val portrait = if (split) screenPortrait() else view.height > view.width
        val target = if (show) areas.sidePanel(portrait) else areas.indexFor(view.width, view.height, split, portrait)
        val sent = target != null && controller?.showViewArea(target) == true
        appendLog("Side panel ${if (show) "shown" else "hidden"}: view area $target sent=$sent")
        if (!sent || target == null) return
        areas.use(target)
        sidePanelShown = show
        sidePanel?.visibility = if (show) View.VISIBLE else View.GONE
        mainHandler.removeCallbacks(sidePanelTick)
        if (show) sidePanelTick.run()
        updateVideoLayout(view.width, view.height)
    }

    private fun resetSidePanel() {
        sidePanelShown = false
        sidePanel?.visibility = View.GONE
        mainHandler.removeCallbacks(sidePanelTick)
    }

    // The battery shows only where DiPlay already reads it for the iPhone.
    private fun refreshSidePanel() {
        val battery = if (com.shilapi.xcertplay.hud.BydOutputSettings.batteryToIphoneActive(this)) {
            com.shilapi.xcertplay.hud.BydNavigationOutputs.batteryStatus(applicationContext).snapshot()
        } else null
        sidePanelBattery?.text = battery?.let { "🔋 ${Math.round(it.batteryPercent)} %  ·  ${it.rangeKm} km" }.orEmpty()
    }

    // The in-session menu and side panel follow the same app theme as the main
    // settings UI (DiPlayActivity.appTheme): hostAppNight selects the overlay
    // palette, so light mode repaints these surfaces instead of leaving them
    // dark. The menu is rebuilt on every open and therefore always uses the
    // current theme; a flip while it is open takes effect on the next open,
    // because rebuilding mid-edit would discard unsaved changes.
    internal fun menuTheme(isOverlay: Boolean): SettingsTheme =
        SettingsTheme.forSurface(isOverlay = isOverlay, night = hostAppNight)

    internal val MENU_BACKGROUND get() = menuTheme(isOverlay = true).background
    internal val MENU_BUTTON get() = menuTheme(isOverlay = true).button
    internal val MENU_TEXT get() = menuTheme(isOverlay = true).textPrimary
    internal val MENU_SECONDARY get() = menuTheme(isOverlay = true).textSecondary
    internal val MENU_ACCENT get() = menuTheme(isOverlay = true).accent
    internal val MENU_TRACK_OFF get() = menuTheme(isOverlay = true).trackOff
    internal val MENU_BUTTON_TEXT get() = menuTheme(isOverlay = true).buttonText

    internal val settingsOverlay = CarPlayHostSettingsOverlay(this, ::menuTheme, ::dp)

    @JvmName("buildSettingsMenu")
    internal fun buildSettingsMenu(): View = buildSettingsMenuInternal()
    @JvmName("persistMenuSettings")
    internal fun persistMenuSettings() = persistMenuSettingsInternal()
    @JvmName("captureSettingsBaseline")
    internal fun captureSettingsBaseline(): SettingsBaseline = captureSettingsBaselineInternal()
    @JvmName("restoreSettingsBaseline")
    internal fun restoreSettingsBaseline() = restoreSettingsBaselineInternal()
    @JvmName("buildAirPlayIconSection")
    internal fun buildAirPlayIconSection(): View = buildAirPlayIconSectionInternal()
    @JvmName("buildFullscreenSection")
    internal fun buildFullscreenSection(): View = buildFullscreenSectionInternal()
    @JvmName("buildSafeAreaEditor")
    internal fun buildSafeAreaEditor(): View = buildSafeAreaEditorInternal()
    @JvmName("openSafeAreaEditor")
    internal fun openSafeAreaEditor() = openSafeAreaEditorInternal()
    @JvmName("closeSafeAreaEditor")
    internal fun closeSafeAreaEditor() = closeSafeAreaEditorInternal()
    @JvmName("saveSafeAreaEditor")
    internal fun saveSafeAreaEditor() = saveSafeAreaEditorInternal()
    @JvmName("resetSafeAreaForCurrentSize")
    internal fun resetSafeAreaForCurrentSize() = resetSafeAreaForCurrentSizeInternal()

    internal fun refreshDisplaySizeAfterLayout() {
        videoView?.post {
            val view = videoView ?: return@post
            scheduleDisplaySize(view.width, view.height)
        }
    }

    @JvmName("createAirPlayConfig")
    internal fun createAirPlayConfig(size: DisplaySize): AirPlayConfig = createAirPlayConfigInternal(size)

    @JvmName("createMediaSink")
    internal fun createMediaSink(
        videoWidth: Int,
        videoHeight: Int,
        controllerGeneration: Int,
    ): AndroidMediaSink = createMediaSinkInternal(videoWidth, videoHeight, controllerGeneration)

    internal val browserCast = CarPlayBrowserCastBinding(
        controller = { controller },
        sink = { sink },
        displayWidth = { activeDisplaySize?.width ?: sessionDisplay?.width ?: 1280 },
        displayHeight = { activeDisplaySize?.height ?: sessionDisplay?.height ?: 720 },
    )

    @JvmName("createMediaEngine")
    internal fun createMediaEngine(sink: AndroidMediaSink): CarPlayMediaEngine = createMediaEngineInternal(sink)

    private val sessionEvents = object : CarPlayHostSessionListener.Events {
        override val generation get() = restartGeneration
        override val activeSession get() = activeAirPlaySession
        override val menuOpen get() = this@CarPlayHostActivity.menuOpen
        override val startupRetryStopped get() = this@CarPlayHostActivity.startupRetryStopped
        override val wirelessEnabled get() = this@CarPlayHostActivity.wirelessEnabled
        override val waitingForIphone get() = controller?.isWiredWaitingForIphone() == true

        override fun changeSession(session: AirPlaySession?) {
            activeAirPlaySession = session
            CarPlayBackgroundSession.active = session != null
            dualModeEntryRow?.visibility = if (session == null) View.VISIBLE else View.GONE
            if (session != null) {
                reconnectAttempts = 0
                clearStartupRetryStop()
                logThemeState(ThemeModeDiagnostics.Source.SESSION_ACTIVE, resources.configuration)
                syncAirPlayDarkMode(ThemeModeDiagnostics.Source.SESSION_ACTIVE)
            }
        }

        override fun markMainVideoActive() {
            if (activeScreenStreamTypes.add(SCREEN_TYPE_MAIN)) updateDebugOverlays()
        }

        override fun resetPairingPrompt() = wirelessLinkFailurePrompt.onSessionActivated()
        override fun deferRecovery() { recoveryPendingAfterMenu = true }

        override fun clearStreams() {
            activeScreenStreamTypes.clear()
            ClusterActivityOutput.setStreamActive(false)
        }

        override fun reconnect(reason: String) = reconnectAfterLoss(reason)

        override fun onDiagnostic(message: String) {
            DisplayDiagnosticSnapshot.record(this@CarPlayHostActivity, displayDiagnosticAttempt, message)
            if (message.startsWith(PROTOCOL_TRACE_PREFIX)) {
                appendFileLog(message)
            } else {
                appendLog(message)
            }
        }
    }

    private fun createSessionListener(controllerGeneration: Int): AirPlaySessionListener =
        CarPlayHostSessionListener(
            this, controllerGeneration, sessionLog, mainHandler, shuttingDown,
            startupRetryBudget, connectionUi, sessionEvents, ::appendLog,
        )

    @JvmName("createStatusReporter")
    internal fun createStatusReporter(
        controllerGeneration: Int,
    ): (CarPlayStatus) -> Unit = report@{ status ->
        if (controllerGeneration != restartGeneration) return@report
        if (menuOpen) {
            if (status is CarPlayStatus.Failed) failurePendingAfterMenu = status
            return@report
        }
        updateHotspotStatus(status)
        val description = connectionUi.report(status, wirelessEnabled, wirelessHotspotMode)
        when (status) {
            is CarPlayStatus.RunningWireless, is CarPlayStatus.WirelessActive -> {
                WifiForegroundTrigger.onWifiConnected(applicationContext, "CarPlay wireless active")
            }
            // The phone is gone (or was replugged): a fresh attach episode starts,
            // so the legacy wired no-TCP budget starts over (issues #275/#243).
            is CarPlayStatus.WaitingForIphone -> recovery.resetWiredFailures()
            is CarPlayStatus.Failed -> if (status.wifiResetRequired) {
                wifiRecoveryButton?.visibility = View.VISIBLE
            } else {
                wifiRecoveryButton?.visibility = View.GONE
                if (status.startupFailure != null) {
                    if (startupFailureGeneration == controllerGeneration) return@report
                    startupFailureGeneration = controllerGeneration
                }
                reconnectAfterLoss(description, status.startupFailure)
            }
            else -> Unit
        }
    }

    private val hostSession = CarPlayHostSession(
        activity = this,
        mainHandler = mainHandler,
        teardownExecutor = { teardownExecutor },
        airPlayCommandExecutor = { airPlayCommandExecutor },
        retiringSinks = retiringSinks,
        appendLog = ::appendLog,
        disconnect = { completion -> shutdown(false, "DiPlay disconnect", completion) },
    )

    private fun bindAudioFocus(renderer: AndroidMediaSink) {
        renderer.setOnAudioFocusGainListener {
            runOnUiThread {
                if (activeAirPlaySession != null && !AirPlayPersistence.loadCarBluetoothAudio(this)) {
                    controller?.takeMainAudio()
                }
            }
        }
    }

    private fun adoptBackgroundSession(): Boolean {
        val snapshot = hostSession.adoptable(smoothVideo, ::maybeStartCarPlay) ?: return false
        displayDiagnosticAttempt = DisplayDiagnosticSnapshot.currentAttempt(this)
        adbClusterConfigured = AdbClusterRouter.enabled(this) && snapshot.controller.configuredClusterSize() ==
            (DiLink4ClusterDisplay.STREAM_WIDTH to DiLink4ClusterDisplay.STREAM_HEIGHT)
        controller = snapshot.controller
        cluster.updateClusterMapShown()
        sink = snapshot.sink
        bindAudioFocus(snapshot.sink)
        sessionDisplay = snapshot.display
        resetSidePanel()
        if (snapshot.display.viewAreas?.let { it.kindOf(it.current) == CarPlayViewAreas.Kind.SIDE_PANEL } == true) {
            // The live stream can outlast its Activity. Restore the Android view covering its
            // unused strip instead of leaving a blank third when a new host adopts the session.
            sidePanelShown = true
            sidePanel?.visibility = View.VISIBLE
            sidePanelTick.run()
        }
        MapMirrors.reapply()
        foregroundToken = hostSession.claim(
            snapshot.controller, snapshot.sink, snapshot.width, snapshot.height, snapshot.display,
        )
        browserCast.attach(snapshot.sink)
        if (snapshot.width > 0 && snapshot.height > 0) {
            activeDisplaySize = DisplaySize(snapshot.width, snapshot.height)
        }
        videoView?.let { updateVideoLayout(it.width, it.height) }
        videoView?.post {
            val view = videoView ?: return@post
            if (view.width > 0 && view.height > 0) {
                scheduleDisplaySize(view.width, view.height)
            }
        }

        val generation = restartGeneration
        snapshot.controller.attachUi(
            createSessionListener(generation),
            createStatusReporter(generation),
        )
        snapshot.sink.setScreenStreamActiveChangedListener { type, active ->
            onScreenStreamStateChanged(restartGeneration, type, active)
        }
        currentSurface?.let(::attachSurface)
        sink?.refreshPicture(SCREEN_TYPE_MAIN)
        val serviceReused = snapshot.controller.hasActiveAirPlayAttachment()
        appendLog(
            if (serviceReused) {
                "Reusing existing background CarPlay service"
            } else {
                "Reusing existing background CarPlay session"
            },
        )
        setConnectionStage(
            if (serviceReused) {
                getString(R.string.carplay_service_already_running)
            } else {
                getString(R.string.carplay_session_already_running)
            },
        )
        updateDebugOverlays()
        return true
    }

    private fun startCarPlay(size: DisplaySize) {
        if (CarPlayBackgroundSession.hasSession() && !CarPlayBackgroundSession.isOwner(this)) return
        if (shuttingDown.get() || menuOpen || handshakeResetInProgress || controller != null) return
        if (wirelessEnabled) {
            val hotspotError = manualHotspotSettingsError()
            if (hotspotError != null) {
                appendLog("Wireless CarPlay configuration incomplete: $hotspotError")
                setConnectionStage(hotspotError)
                return
            }
        } else {
            runCatching {
                com.shilapi.xcertplay.bluetooth.CarPlayBluetoothManager.get(this).disable()
            }
        }
        val controllerGeneration = restartGeneration
        val config = createRuntimeConfig()
        val effectiveSize = if (isMultiWindowActive() && !AirPlayPersistence.loadAdaptPipResolution(this) &&
            maximumDetectedWidthPixels >= size.width && maximumDetectedHeightPixels >= size.height &&
            (maximumDetectedWidthPixels > size.width || maximumDetectedHeightPixels > size.height)) {
            DisplaySize(maximumDetectedWidthPixels, maximumDetectedHeightPixels)
        } else {
            size
        }
        val airPlayConfig = createAirPlayConfig(effectiveSize)
        val locationProvider = hostSession.locationProvider(config)
        appendLog(
            "Starting CarPlay controller at ${size.width}x${size.height} -> " +
                "${airPlayConfig.main.widthPixels}x${airPlayConfig.main.heightPixels} " +
                "(${displayScalePercent}%) " +
                "physical=${airPlayConfig.main.widthPhysicalMm}x" +
                "${airPlayConfig.main.heightPhysicalMm}mm " +
                "video=${if (airPlayConfig.hevc) "HEVC" else "H.264"} " +
                "decoder=${if (airPlayConfig.hevc && hevcSoftwareDecoderEnabled) "software" else "hardware"} " +
                "microphone=${airPlayConfig.microphone} " +
                "location=${if (config.locationReportingEnabled) "enabled" else "disabled"}" +
                "${if (config.identification.vehicleSpeedEnabled) "+wheel-speed" else ""} " +
                "mfi=${mfiTargetLabel(config.mfiTarget)}",
        )
        Log.i(
            TAG,
            "starting controller display=${size.width}x${size.height} " +
                "negotiated=${airPlayConfig.main.widthPixels}x${airPlayConfig.main.heightPixels} " +
                "scale=${displayScalePercent}% " +
                "hevc=${airPlayConfig.hevc} " +
                "softwareHevc=${airPlayConfig.hevc && hevcSoftwareDecoderEnabled} " +
                "microphone=${airPlayConfig.microphone} " +
                "location=${config.locationReportingEnabled} " +
                "mfi=${config.mfiTarget}",
        )
        val renderer = createMediaSink(
            videoWidth = airPlayConfig.main.widthPixels,
            videoHeight = airPlayConfig.main.heightPixels,
            controllerGeneration = controllerGeneration,
        )
        sink = renderer
        bindAudioFocus(renderer)
        currentSurface?.let(::attachSurface)
        cluster.attachTo(renderer)
        MapMirrors.reapply()
        val media = createMediaEngine(renderer)
        val next = hostSession.createController(
            config, airPlayConfig, airPlayIdentity, media,
            createSessionListener(controllerGeneration), createStatusReporter(controllerGeneration), locationProvider,
        )
        controller = next
        next.onPhoneConnected = { address, name ->
            runOnUiThread {
                DiPlayPreferences.recordPhoneConnected(applicationContext, address, name)
            }
        }
        // The CarPlay stack is live: record it with the arbiter so a later Android handoff knows to
        // yield. No-op while an Android session holds the screen (the arbiter refuses the claim).
        mirrorRuntime.onCarPlayStarted()
        // Issues #327/#350: on a video-only recovery attempt, re-ask the phone
        // for the screen (changeModes Take Screen); wireless sessions no-op
        // inside takeMainAudioAndScreen by design.
        media.videoRecoveryAction = { next.takeMainAudioAndScreen() }
        resetSidePanel() // a new session starts without the side panel
        cluster.updateClusterMapShown()
        CarPlayMediaKeys.attach(this, next)
        if (airPlayConfig.videoInCar) CarPlayVideo.attach(this, next)
        val display = CarPlaySessionDisplay(
            airPlayConfig.main.widthPixels, airPlayConfig.main.heightPixels,
            displayRotation(), hideTopBar, hideBottomBar, effectiveSize.width, effectiveSize.height,
            viewAreas = pendingViewAreas,
        )
        sessionDisplay = display
        videoView?.let { updateVideoLayout(it.width, it.height) }
        val serviceToken = hostSession.claim(next, renderer, size.width, size.height, display)
        try {
            foregroundToken = serviceToken
            DiPlaySessionService.startCarPlay(this, serviceToken)
            next.start()
        } catch (error: Throwable) {
            appendLog("Connection could not start: ${error.javaClass.simpleName}")
            shutdown(false, "foreground service could not start")
            setConnectionStage(getString(R.string.could_not_start_carplay_return_to_diplay_and_check_app_per))
        }
    }

    private fun refreshConfiguration(
        newConfig: Configuration = resources.configuration,
        source: ThemeModeDiagnostics.Source,
    ) {
        if (lastConfiguration == newConfig) {
            logThemeState(source, newConfig)
            return
        }
        // resources.configuration is mutated in place, so keep a copy to compare against.
        lastConfiguration = Configuration(newConfig)
        nightModeDiagnosticSource = source
        try {
            nightModeOrNull(newConfig.uiMode)?.let { nightModeController.systemChanged(it) }
        } finally {
            nightModeDiagnosticSource = ThemeModeDiagnostics.Source.CARPLAY_MODE
        }
        refreshAppTheme()
        logThemeState(source, newConfig)
    }

    /**
     * Repaints the waiting screen when the resolved app theme changed. The session is
     * never touched: only DiPlay's own waiting chrome repaints, and only on change.
     */
    private fun syncAmapAppThemeListener(resumed: Boolean) {
        val appMode = AirPlayPersistence.loadAppThemeMode(this)
        val wantAmap = resumed && (appMode == AppThemeMode.AMAP ||
            (appMode == AppThemeMode.CARPLAY && carPlayNightMode == CarPlayNightMode.AMAP))
        if (wantAmap && !amapAppThemeListening) {
            amapAppThemeListening = AmapDayNightObserver.acquire(this, amapAppThemeListener)
        } else if (!wantAmap && amapAppThemeListening) {
            AmapDayNightObserver.release(amapAppThemeListener)
            amapAppThemeListening = false
        }
        if (resumed && !trustedClockListening) {
            com.shilapi.xcertplay.airplay.TrustedWallClock.addListener(trustedClockListener)
            trustedClockListening = true
        } else if (!resumed && trustedClockListening) {
            com.shilapi.xcertplay.airplay.TrustedWallClock.removeListener(trustedClockListener)
            trustedClockListening = false
        }
    }

    private fun refreshAppTheme() {
        val next = resolveAppNightForContext(this, fallbackNight = hostAppNight)
        if (next != hostAppNight) {
            hostAppNight = next
            paintWaitingScreen()
            paintSidePanel()
        }
    }

    private fun logThemeState(source: ThemeModeDiagnostics.Source, configuration: Configuration) {
        themeDiagnostics.observe(
            source, configuration.uiMode, darkMode, activeAirPlaySession != null, SystemClock.elapsedRealtime(),
        )?.let(::appendLog)
    }

    private fun syncAirPlayDarkMode(source: ThemeModeDiagnostics.Source) {
        val session = activeAirPlaySession
        val night = nightModeController.night
        darkMode = night
        if (session == null) {
            appendLog("THEME_DIAGNOSTIC request source=${source.label} applied=${if (night) "dark" else "light"} sessionActive=false")
            return
        }
        try {
            airPlayCommandExecutor.execute {
                try {
                    val sent = session.setNightMode(night)
                    // A successful write does not prove the iPhone changed its appearance.
                    appendLog(
                        "THEME_DIAGNOSTIC send source=${source.label} applied=${if (night) "dark" else "light"} commandWritten=$sent",
                    )
                    Log.i(
                        TAG,
                        "AirPlay dark mode=${if (night) "dark" else "light"} eventChannelReady=$sent",
                    )
            } catch (error: Throwable) {
                val failureClass = error.javaClass.simpleName.take(64)
                    .filter { it.isLetterOrDigit() || it == '_' || it == '$' }
                    .ifEmpty { "unknown" }
                appendLog("THEME_DIAGNOSTIC send source=${source.label} failureClass=$failureClass")
                Log.w(TAG, "Could not send AirPlay dark mode update", error)
            }
        }
        } catch (error: java.util.concurrent.RejectedExecutionException) {
            // Issue #310: the executor is shut down in teardown while a
            // resume can still race it, and execute() itself throws outside
            // the runnable's own try. Dropping this best-effort send is
            // correct — it must never crash resume.
            appendLog("THEME_DIAGNOSTIC send source=${source.label} failureClass=RejectedExecutionException")
            Log.w(TAG, "Could not send AirPlay dark mode update: executor shut down", error)
        }
    }

    internal fun audioCaptureDirectory(): File? {
        if (!File(filesDir, AUDIO_CAPTURE_MARKER).isFile) return null
        return File(filesDir, AUDIO_CAPTURE_DIRECTORY)
    }

    private fun scheduleDisplaySize(width: Int, height: Int) {
        if (width <= 0 || height <= 0 || shuttingDown.get()) return
        val size = DisplaySize(width, height)
        if (size == pendingDisplaySize) return
        mainHandler.removeCallbacks(applyDisplaySize)
        if (size == activeDisplaySize && !displayLayoutChanged()) {
            pendingDisplaySize = null
            // A rotation back can cancel the last pending resize after teardown has finished.
            maybeStartCarPlay()
            return
        }
        pendingDisplaySize = size
        // With a turning screen's square canvas nothing reconnects, so the turn need not wait for the size to settle.
        mainHandler.postDelayed(applyDisplaySize,
            if (sessionDisplay?.viewAreas?.turnsWithScreen == true) 0L else DISPLAY_CHANGE_DEBOUNCE_MILLIS)
    }

    internal fun isMultiWindowActive(): Boolean {
        return isRealSdkAtLeast(Build.VERSION_CODES.N) && HostApi24.isMultiWindow(this)
    }

    private fun applyDisplaySize(size: DisplaySize) {
        val display = sessionDisplay
        if (display != null && applyViewArea(size, display)) return
        val layoutChanged = displayLayoutChanged(size)
        if (shuttingDown.get()) return
        if (size == activeDisplaySize && !layoutChanged) {
            // Teardown may have removed the session that made this same-size rotation pending.
            maybeStartCarPlay()
            return
        }
        val previous = activeDisplaySize
        activeDisplaySize = size
        recordDetectedMaximum(size)
        updateResolutionMenu()
        if (previous == null) {
            appendLog("Display detected: ${size.width}x${size.height}")
            maybeStartCarPlay()
        } else if (menuOpen || handshakeResetInProgress) {
            appendLog(
                "Display updated while handshake is reset: " +
                    "${previous.width}x${previous.height} -> ${size.width}x${size.height}",
            )
            reapplyVideoLayout()
        } else if (controller == null && display == null) {
            appendLog(
                "Display updated before CarPlay startup: " +
                    "${previous.width}x${previous.height} -> ${size.width}x${size.height}",
            )
            maybeStartCarPlay()
        } else if (display != null && !layoutChanged &&
            size.width <= display.windowWidth && size.height <= display.windowHeight) {
            // Keep camera shrink/restore cycles within the original window connected. If the
            // session started in a camera window, growth beyond it needs a full-size canvas.
            val message = "Display changed ${previous.width}x${previous.height} -> ${size.width}x${size.height}; " +
                "keeping CarPlay session canvas=${display.width}x${display.height}"
            appendLog(message)
            Log.i(TAG, message)
            reapplyVideoLayout()
        } else {
            restartCarPlay(
                "Display changed ${previous.width}x${previous.height} -> ${size.width}x${size.height}",
            )
        }
    }

    /**
     * Entering or leaving the head unit's split screen, or turning the screen with a square canvas, moves
     * CarPlay to the matching view area instead of reconnecting. The split window is remembered per screen
     * orientation for the next session's area. False when the change is something else (a camera window,
     * a turn without a square canvas), which the usual path handles.
     */
    private fun applyViewArea(size: DisplaySize, display: CarPlaySessionDisplay): Boolean {
        val areas = display.viewAreas ?: return false
        if (controller == null || menuOpen || handshakeResetInProgress || shuttingDown.get()) return false
        val split = isMultiWindowActive()
        // A full window's own shape tells the screen's orientation; during a turn the display metrics and
        // rotation can lag behind the window. A split-screen window can have either shape, so it asks the
        // display, which is settled then.
        val portrait = if (split) screenPortrait() else size.height > size.width
        val previous = activeDisplaySize
        if (areas.turnsWithScreen && display.rotation != displayRotation() && size == previous) {
            // The turn arrived before the window's new size: note it and wait for the size, which picks
            // the area, instead of letting the old rotation look like a changed layout.
            sessionDisplay = display.copy(rotation = displayRotation())
            Log.i(TAG, "Screen turned before the window resized (${size.width}x${size.height}); waiting for its size")
            return true
        }
        val turned = previous != null && !split && (previous.height > previous.width) != portrait
        if (turned && !areas.turnsWithScreen) return false
        if (split) {
            // Against the whole screen, which the system bars (shown in BYD's split screen) do not change.
            val screen = android.util.DisplayMetrics().also { windowManager.defaultDisplay.getRealMetrics(it) }
            val screenLong = maxOf(screen.widthPixels, screen.heightPixels).toFloat()
            val screenShort = minOf(screen.widthPixels, screen.heightPixels).toFloat()
            if (screenLong > 0 && screenShort > 0) {
                if (portrait) SplitScreenSettings.saveWindow(this, true, size.width / screenShort, size.height / screenLong)
                else SplitScreenSettings.saveWindow(this, false, size.width / screenLong, size.height / screenShort)
            }
        }
        val target = areas.indexFor(size.width, size.height, split, portrait) ?: return false
        if (sidePanelShown) resetSidePanel() // a turn or the split screen ends the side panel
        // The same whole-screen area without a turn (a camera window, say) keeps the usual handling.
        if (!turned && target == areas.current && areas.kindOf(target) == CarPlayViewAreas.Kind.FULL_SCREEN) return false
        activeDisplaySize = size
        sessionDisplay = display.copy(rotation = displayRotation())
        val sent = if (target == areas.current) true else controller?.showViewArea(target) == true
        if (sent) areas.use(target)
        videoView?.let { updateVideoLayout(it.width, it.height) }
        val message = "Window ${previous?.width}x${previous?.height} -> ${size.width}x${size.height} " +
            "split=$split portrait=$portrait turned=$turned: view area $target sent=$sent"
        appendLog(message)
        Log.i(TAG, message)
        return true
    }

    /** Whether the screen itself is portrait now (DiPlay's own window may be a split-screen part of it). */
    @Suppress("DEPRECATION")
    private fun screenPortrait(): Boolean {
        val metrics = android.util.DisplayMetrics()
        windowManager.defaultDisplay.getRealMetrics(metrics)
        return metrics.heightPixels > metrics.widthPixels
    }

    @Suppress("DEPRECATION")
    private fun displayRotation(): Int = videoView?.display?.rotation ?: windowManager.defaultDisplay.rotation

    private fun displayLayoutChanged(newSize: DisplaySize? = activeDisplaySize): Boolean {
        val display = sessionDisplay ?: return false
        if (display.rotation != displayRotation()) return true
        if (display.hideTopBar != hideTopBar || display.hideBottomBar != hideBottomBar) return true
        if (newSize != null && newSize.width > 0 && newSize.height > 0) {
            val baseAspect = display.width.toDouble() / display.height
            val currentAspect = newSize.width.toDouble() / newSize.height
            val aspectDiff = kotlin.math.abs(currentAspect / baseAspect - 1.0)
            if (aspectDiff > 0.08 && AirPlayPersistence.loadAdaptPipResolution(this)) {
                return true
            }
        }
        return false
    }

    private fun contentRect(viewWidth: Int, viewHeight: Int): CarPlayVideoLayout {
        val display = sessionDisplay ?: return CarPlayVideoLayout(0f, 0f, viewWidth.toFloat(), viewHeight.toFloat())
        // In the head unit's split screen, or on a turning screen's square canvas, CarPlay draws in part of
        // the canvas; that area fills the window and the rest falls outside it. Video and touches both
        // follow this. An area of the whole canvas keeps the usual fit.
        display.viewAreas?.let { areas ->
            val area = areas.layoutArea(areas.current)
            if (area.width != display.width || area.height != display.height) {
                val scaleX = viewWidth.toFloat() / area.width
                val scaleY = viewHeight.toFloat() / area.height
                return CarPlayVideoLayout(-area.originX * scaleX, -area.originY * scaleY,
                    display.width * scaleX, display.height * scaleY)
            }
        }
        val base = CarPlayVideoLayout.fit(display.width, display.height, viewWidth, viewHeight)
        // IL1C0F: SurfaceView cannot reliably pan off-screen with a negative leftMargin on legacy
        // SurfaceFlinger (e.g. Android 4.2/4.4 clamps the hardware overlay to X=0 while touch
        // mapping uses -newWidth * dockRatio, shifting every tap right by one sidebar width).
        // Keep dock auto-hide pan/zoom restricted to TextureView where Matrix transform is exact.
        if (fallbackVideoView == null && dockAutoHideEnabled && !dockRevealed && display.width > display.height && carPlayDock != CarPlayDock.BOTTOM) {
            val dockRatio = 0.13f
            val appRatio = 1f - dockRatio
            if (base.width > 0f && appRatio > 0f) {
                val scale = viewWidth.toFloat() / (base.width * appRatio)
                val newWidth = base.width * scale
                val newLeft = if (rightHandDrive) 0f else -newWidth * dockRatio
                return CarPlayVideoLayout(newLeft, base.top, newWidth, base.height)
            }
        }
        return base
    }

    private val videoLayout = CarPlayHostVideoLayout(
        activity = this,
        viewport = { videoView },
        currentFallback = { fallbackVideoView },
        contentRect = ::contentRect,
        refreshPicture = { sink?.refreshPicture(SCREEN_TYPE_MAIN) },
        reverseCameraActive = { reverseCameraActive },
        canRefront = {
            dockBarRefrontEnabled && activeAirPlaySession != null && !menuOpen && !shuttingDown.get() &&
                !handshakeResetInProgress && !reverseCameraActive
        },
        placeSidePanel = { width, height -> if (sidePanelShown) placeSidePanel(width, height) },
        appendLog = ::appendLog,
    )

    private fun updateVideoLayout(viewWidth: Int, viewHeight: Int) = videoLayout.updateVideoLayout(viewWidth, viewHeight)

    private fun reapplyVideoLayout() = videoLayout.reapplyVideoLayout()

    private fun revealDockTemporarily(view: View) {
        if (!dockRevealed) {
            dockRevealed = true
            updateVideoLayout(view.width, view.height)
            controller?.sendTouch(emptyList())
        }
        mainHandler.removeCallbacks(hideDockRunnable)
        mainHandler.postDelayed(hideDockRunnable, 5000L)
    }

    private fun hideDock(view: View) {
        mainHandler.removeCallbacks(hideDockRunnable)
        if (dockRevealed) {
            dockRevealed = false
            updateVideoLayout(view.width, view.height)
            controller?.sendTouch(emptyList())
        }
    }

    private fun recordDetectedMaximum(size: DisplaySize) {
        val width = maxOf(maximumDetectedWidthPixels, size.width)
        val height = maxOf(maximumDetectedHeightPixels, size.height)
        if (width == maximumDetectedWidthPixels && height == maximumDetectedHeightPixels) return
        maximumDetectedWidthPixels = width
        maximumDetectedHeightPixels = height
        AirPlayPersistence.saveMaximumDetectedDisplay(this, width, height)
    }

    @JvmName("maybeStartCarPlay")
    internal fun maybeStartCarPlay() {
        if (shuttingDown.get()) return
        if (CarPlayBackgroundSession.hasSession() && !CarPlayBackgroundSession.isOwner(this)) {
            if (!adoptBackgroundSession()) mainHandler.postDelayed({ maybeStartCarPlay() }, 500)
            return
        }
        if (controller == null && adoptBackgroundSession()) return
        // The video view is chosen once per activity; a changed video surface setting needs a new one.
        if (controller == null && (AirPlayPersistence.loadSmoothVideo(this) != smoothVideo ||
            AirPlayPersistence.loadDirectSurfaceView(this) != directSurfaceView)) {
            appendLog("Video surface setting changed; rebuilding the video view")
            // No session runs here, but a restart keeps this host as the session owner; the new instance
            // must be able to start its own.
            if (CarPlayBackgroundSession.isOwner(this)) CarPlayBackgroundSession.clear()
            recreate()
            return
        }
        val size = activeDisplaySize ?: return
        val transportReady = if (wirelessEnabled) wirelessPermissionsReady else vpnReady
        val locationReady = !locationReportingEnabled || locationPermissionAvailable
        if (
            !transportReady ||
            !locationReady ||
            !microphonePermissionResolved ||
            shuttingDown.get() ||
            menuOpen ||
            handshakeResetInProgress ||
            startupRetryStopped ||
            pendingDisplaySize != null ||
            controller != null
        ) {
            return
        }
        startCarPlay(size)
    }

    // Issue #290: visible prompt after 4 consecutive wireless link failures.
    // Dismissing it does not reset the streak (the shown flag persists), so
    // it never nags twice for the same streak; only a session showing video
    // resets.
    private fun showWirelessRepairPrompt() {
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            appendLog("wireless link failures reached prompt threshold; showing forget-and-repair prompt")
            com.shilapi.xcertplay.settings.SettingsTheme.resolveForApp(this).alertDialogBuilder(this)
                .setTitle(R.string.wireless_forget_device_title)
                .setMessage(R.string.wireless_forget_device_message)
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }
    }

    private fun reconnectAfterLoss(reason: String, startupFailure: WirelessStartupFailure? = null) {
        if (!CarPlayBackgroundSession.isOwner(this)) return
        if (menuOpen) recoveryPendingAfterMenu = true
        if (shuttingDown.get() || menuOpen || handshakeResetInProgress || startupRetryStopped) return
        if (reconnectScheduled) return
        val decision = recovery.afterLoss(
            reason, startupFailure, wirelessEnabled, restartGeneration, reconnectAttempts, realSdkInt(),
        )
        val delayMillis = when (decision) {
            CarPlayHostRecovery.Action.RebootRequired -> {
                setConnectionStage(reason)
                return
            }
            is CarPlayHostRecovery.Action.Stop -> {
                startupRetryStopped = true
                startupRetryButton?.visibility = View.VISIBLE
                if (decision.prompt != null) {
                    setConnectionStage(getString(decision.prompt))
                } else {
                    setConnectionStage(if (decision.slowRetry) "$reason\n${getString(R.string.wireless_startup_retries_exhausted)}" else reason)
                    appendLog("wireless startup recovery stopped generation=$restartGeneration reason=$startupFailure detail=$reason retries=${startupRetryBudget.retries}")
                    if (decision.slowRetry) armSlowRetryAfterExhaustion(restartGeneration)
                }
                return
            }
            is CarPlayHostRecovery.Action.Retry -> decision.delayMillis
        }
        reconnectScheduled = true
        val generation = restartGeneration
        reconnectAttempts += 1
        appendLog("$reason; retrying in ${delayMillis}ms generation=$generation startupFailure=$startupFailure startupRetries=${startupRetryBudget.retries}")
        mainHandler.postDelayed(
            {
                reconnectScheduled = false
                if (menuOpen && generation == restartGeneration) recoveryPendingAfterMenu = true
                if (
                    shuttingDown.get() ||
                    menuOpen ||
                    handshakeResetInProgress || startupRetryStopped ||
                    generation != restartGeneration
                ) {
                    return@postDelayed
                }
                restartCarPlay("Reconnecting after $reason")
            },
            delayMillis,
        )
    }

    /**
     * Keeps paging the iPhone after the startup retry budget is spent.
     *
     * The budget latch used to be permanent: once five attempts failed, no
     * automatic path ever cleared it, and the car never listens for an
     * incoming RFCOMM connection, so a sleeping iPhone could only be reached
     * again by user action (retry button, reopen, replug). After a car
     * restart the phone is often simply slow to wake, and its first
     * responses arrive after the budget is already gone — the driver then
     * has to open the iPhone Bluetooth page to get a connection at all.
     *
     * This schedules one slow re-attempt. It fires only if the stop is
     * still in place, the generation is unchanged (a manual retry or any
     * other restart drops the stale runnable), no session started in the
     * meantime, and no handshake reset is already running; behind an open
     * settings menu it defers to the menu-close recovery instead of
     * restarting underneath the menu. Firing mirrors the manual retry
     * button (budget reset, stop cleared, full restart), and a fresh
     * exhaustion re-arms it, so paging continues on a slow cadence until
     * the phone answers or the user takes over. The wired deterministic
     * stops and the hotspot-configuration latch never reach here, and the
     * #359 hard gate is preserved: clearing the stop is this function's
     * own act, only for the budget-exhausted episode it armed.
     */
    private fun armSlowRetryAfterExhaustion(generation: Int) {
        appendLog("wireless startup budget exhausted; slow retry armed in ${SLOW_RETRY_AFTER_EXHAUSTED_MILLIS}ms generation=$generation")
        mainHandler.postDelayed({ retryAfterExhaustion(generation) }, SLOW_RETRY_AFTER_EXHAUSTED_MILLIS)
    }

    @JvmName("retryAfterExhaustion")
    internal fun retryAfterExhaustion(generation: Int) {
        if (!CarPlayBackgroundSession.isOwner(this) || shuttingDown.get() ||
            generation != restartGeneration || handshakeResetInProgress ||
            !startupRetryStopped || activeAirPlaySession != null
        ) return
        if (menuOpen) {
            // A normal "recovery pending" cannot release the startup failure latch.
            deferredSlowRetryGeneration = generation
            return
        }
        appendLog("wireless slow retry after exhaustion firing generation=$generation")
        startupRetryBudget.manualRetry()
        reconnectAttempts = 0
        clearStartupRetryStop()
        restartCarPlay(getString(R.string.connecting_to_your_iphone))
    }

    /** Full-stack fallback when an AirPlay-only reconnect is unavailable. */
    @JvmName("restartCarPlay")
    internal fun restartCarPlay(reason: String) {
        if (!CarPlayBackgroundSession.isOwner(this)) return
        if (shuttingDown.get() || menuOpen || handshakeResetInProgress) return
        // Issue #359: the stop is a hard gate for this connection episode.
        // Automatic restart paths (display changes, deferred recoveries,
        // controller callbacks) must not rebuild the stack behind it; only
        // clearStartupRetryStop() releases it.
        if (startupRetryStopped) {
            appendLog("restart suppressed while automatic retry is stopped: $reason")
            return
        }
        val size = activeDisplaySize ?: return
        startupRetryBudget.disconnected(android.os.SystemClock.elapsedRealtime())
        startupRetryButton?.visibility = View.GONE
        appendLog(reason)
        activeScreenStreamTypes.clear()
        ClusterActivityOutput.setStreamActive(false)
        setConnectionStage(reason)
        connectionUi.resetChainLights()
        Log.i(TAG, "$reason; rebuilding stack at ${size.width}x${size.height}")
        val generation = ++restartGeneration
        // The old listener is now stale and can no longer clear this reference itself.
        activeAirPlaySession = null
        deferredSlowRetryGeneration = null
        handshakeResetInProgress = true
        val oldController = controller
        val oldSink = sink
        CarPlayMediaKeys.detach(oldController)
        CarPlayBackgroundSession.clear(oldController, keepOwner = true)
        controller = null
        oldSink?.let(retiringSinks::add)
        sink = null
        sessionDisplay = null
        hostSession.retireForRestart(oldController, oldSink, generation, sessionLog) {
            if (!shuttingDown.get() && generation == restartGeneration) {
                handshakeResetInProgress = false
                // The display can rotate again while the old stack is closing. Use the
                // latest accepted size, and wait for any pending resize to settle first.
                maybeStartCarPlay()
            }
        }
    }

    /**
     * Hands the screen to Android: tears the CarPlay stack down without scheduling a restart, and
     * tells the arbiter CarPlay has left so the single-owner rule is freed for the Android session.
     * Used only as [MirrorRuntime.Actions.stopCarPlay]; normal CarPlay restarts go through
     * [restartCarPlay], which keeps ownership.
     */
    private fun stopCarPlaySession() {
        val current = controller ?: return
        CarPlayMediaKeys.detach(current)
        CarPlayBackgroundSession.clear(current, keepOwner = true)
        controller = null
        sink = null
        sessionDisplay = null
        DiPlaySessionService.stopIfOwner(applicationContext, foregroundToken)
        foregroundToken = null
        teardownExecutor.execute { current.close() }
        mirrorRuntime.onCarPlayStopped()
    }

    internal fun showDiPlayHome(page: String = "home") {
        controller?.sendTouch(emptyList())
        startActivity(Intent(this, DiPlayActivity::class.java)
            .putExtra("page", page).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
    }

    @JvmName("openSettingsMenu")
    internal fun openSettingsMenu() = openSettingsMenuInternal()
    @JvmName("openPicturePanel")
    internal fun openPicturePanel() = openPicturePanelInternal()
    @JvmName("closePicturePanel")
    internal fun closePicturePanel() = closePicturePanelInternal()
    @JvmName("saveSettingsAndReconnect")
    internal fun saveSettingsAndReconnect() = saveSettingsAndReconnectInternal()
    @JvmName("cancelSettingsEdits")
    internal fun cancelSettingsEdits() = cancelSettingsEditsInternal()
    @JvmName("finishSettingsMenu")
    internal fun finishSettingsMenu(prefix: String, reconnect: Boolean) = finishSettingsMenuInternal(prefix, reconnect)

    /**
     * Restarts DiPlay from scratch without killing the process: the session is torn down exactly as
     * [exitApplication] does, then the launcher activity is started into a cleared task. Because
     * the process survives, the VPN permission is not requested again.
     *
     * The activity is deliberately left running until the relaunch: finishing it first would make
     * the start a background activity launch, which newer releases refuse.
     */
    internal fun restartApplication() {
        if (shuttingDown.get()) return
        val relaunch = packageManager.getLaunchIntentForPackage(packageName)
        if (relaunch == null) {
            exitApplication()
            return
        }
        relaunch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        restoreSettingsBaseline()
        shutdown(terminateProcess = false, reason = "settings restart application") {
            applicationContext.startActivity(relaunch)
        }
    }

    internal fun exitApplication() {
        if (shuttingDown.get()) return
        restoreSettingsBaseline()
        if (isRealSdkAtLeast(Build.VERSION_CODES.LOLLIPOP)) HostApi21.finishTask(this) else finish()
        shutdown(terminateProcess = true, reason = "settings exit application")
    }

    private fun shutdown(terminateProcess: Boolean, reason: String, completion: () -> Unit = {}) {
        if (!shuttingDown.compareAndSet(false, true)) { completion(); return }
        resetSidePanel()
        startupRetryBudget.disconnected(android.os.SystemClock.elapsedRealtime())
        restartGeneration += 1
        mainHandler.removeCallbacks(applyDisplaySize)
        val oldController = controller
        val serviceToken = foregroundToken
        foregroundToken = null
        val oldSink = sink
        browserCast.detach(oldSink)
        CarPlayMediaKeys.detach(oldController)
        CarPlayBackgroundSession.clear(oldController)
        controller = null
        oldSink?.let(retiringSinks::add)
        sink = null
        sessionDisplay = null
        Log.i(TAG, "shutdown reason=$reason terminateProcess=$terminateProcess")
        hostSession.shutdown(oldController, oldSink, serviceToken, terminateProcess, completion)
    }

    private fun observeVideoWindow(texture: TextureView) {
        val probe = object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                // Current ViewCompat delegates directly to the API 19 method.
                // API 17/18 must inspect the window token without invoking that method.
                val attached = if (isRealSdkAtLeast(Build.VERSION_CODES.KITKAT)) {
                    texture.isAttachedToWindow
                } else {
                    texture.windowToken != null
                }
                if (!attached) return true
                removeVideoSurfaceProbe()
                if (isDestroyed || videoView !== texture) return true
                val mode = carPlayVideoSurfaceMode(texture.isHardwareAccelerated, smoothVideo, directSurfaceView)
                appendLog("Video output mode=$mode windowHardwareAccelerated=${texture.isHardwareAccelerated} " +
                    "smoothVideo=$smoothVideo directSurfaceView=$directSurfaceView")
                if (mode == CarPlayVideoSurfaceMode.TEXTURE) return true
                useFallbackVideoSurface(texture)
                return false // Measure the replacement before drawing the software window.
            }
        }
        videoSurfaceProbe = probe
        texture.viewTreeObserver.addOnPreDrawListener(probe)
    }

    private fun removeVideoSurfaceProbe() {
        val probe = videoSurfaceProbe ?: return
        videoView?.viewTreeObserver?.takeIf { it.isAlive }?.removeOnPreDrawListener(probe)
        videoSurfaceProbe = null
    }

    private fun useFallbackVideoSurface(texture: TextureView) {
        val root = texture.parent as? FrameLayout ?: return
        val index = root.indexOfChild(texture)
        val viewport = FrameLayout(this).apply {
            clipChildren = true
            // Issue #283: the wrapper must not reintroduce the rounded clipping the
            // toggle removed from the video views themselves.
            if (AirPlayPersistence.loadForceSquareCorners(this@CarPlayHostActivity) && isRealSdkAtLeast(21)) {
                HostApi21.clearOutline(this)
            }
        }
        val surfaceView = SurfaceView(this).apply {
            // Same square-corner treatment as the TextureView path (issue #240).
            if (AirPlayPersistence.loadForceSquareCorners(this@CarPlayHostActivity) && isRealSdkAtLeast(21)) {
                HostApi21.clearOutline(this)
            }
        }
        pictureBinding?.close()
        pictureBinding = null
        // Detach our wrapper before removing its TextureView; a late destruction callback
        // must not clear the framework-owned replacement surface.
        videoSurfaces.clear()
        texture.surfaceTextureListener = null
        root.removeView(texture)
        videoView = viewport
        fallbackVideoView = surfaceView
        surfaceView.holder.addCallback(fallbackSurfaceCallback)
        viewport.addView(surfaceView, FrameLayout.LayoutParams(-1, -1))
        viewport.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            val width = right - left
            val height = bottom - top
            updateVideoLayout(width, height)
            if (width != oldRight - oldLeft || height != oldBottom - oldTop) {
                scheduleDisplaySize(width, height)
            }
        }
        root.addView(viewport, index, texture.layoutParams)
        appendLog(when {
            smoothVideo ->
                "Using SurfaceView video output: smooth video, frames shown at the iPhone's frame time + a delay " +
                    "starting at ${smoothVideoDelayMillis(fps)} ms; picture adjustments unavailable"
            directSurfaceView ->
                "Using SurfaceView video output: direct hardware overlay (low CPU/GPU overhead); picture adjustments unavailable"
            else ->
                "Using SurfaceView video output: window has no hardware acceleration; picture adjustments unavailable"
        })
    }

    /** A dimension of the platform's own resources in pixels, or 0 when this build has none by [name]. */
    internal fun systemDimension(name: String): Int {
        val id = resources.getIdentifier(name, "dimen", "android")
        return if (id != 0) runCatching { resources.getDimensionPixelSize(id) }.getOrDefault(0) else 0
    }

    private fun attachSurface(surface: Surface) {
        sink?.setSurface(SCREEN_TYPE_MAIN, surface)
        if (AirPlayPersistence.loadClusterMapEnabled(this)) {
            cluster.attachTo(sink)
        } else {
            sink?.setSurface(SCREEN_TYPE_ALT, surface)
        }
    }

    private var lastAudioReclaimAttemptMillis = 0L

    private fun maybeReclaimMainAudioOnTouch() {
        if (activeAirPlaySession == null || AirPlayPersistence.loadCarBluetoothAudio(this)) return
        val now = System.currentTimeMillis()
        if (now - lastAudioReclaimAttemptMillis >= 4000L) {
            lastAudioReclaimAttemptMillis = now
            controller?.takeMainAudio()
        }
    }

    private fun onHostTouch(view: View, event: MotionEvent): Boolean {
        if (menuOpen) return true

        if (hostGestures.consumeSettings(event, gestureFingerCount)) return true
        if (dockAutoHideEnabled && carPlayDock != CarPlayDock.BOTTOM &&
            (sessionDisplay?.let { it.width > it.height } ?: (view.width > view.height)) &&
            hostGestures.consumeDock(view, event, rightHandDrive, dockRevealed)
        ) return true

        val content = contentRect(view.width, view.height)
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            touchOutsideContent = !content.contains(event.x, event.y)
            maybeReclaimMainAudioOnTouch()
        }
        if (touchOutsideContent) {
            // Ignore the entire touch sequence when it starts in a letterbox bar.
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                touchOutsideContent = false
            }
            return true
        }
        val contacts = carPlayTouch.contacts(event, content)
        val queued = controller?.sendTouch(contacts) ?: false
        val action = when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> "ACTION_DOWN"
            MotionEvent.ACTION_POINTER_DOWN -> "ACTION_POINTER_DOWN"
            MotionEvent.ACTION_UP -> "ACTION_UP"
            MotionEvent.ACTION_POINTER_UP -> "ACTION_POINTER_UP"
            MotionEvent.ACTION_CANCEL -> "ACTION_CANCEL"
            else -> null
        }
        if (action != null) {
            Log.i(TAG, "touch action=$action pointers=${event.pointerCount} queued=$queued")
        }
        return true
    }

    internal fun onScreenStreamStateChanged(generation: Int, type: Int, active: Boolean) {
        runOnUiThread {
            if (shuttingDown.get() || generation != restartGeneration) return@runOnUiThread
            if (active) {
                activeScreenStreamTypes.add(type)
            } else {
                activeScreenStreamTypes.remove(type)
            }
            appendLog("Screen stream state: type=$type active=$active generation=$generation")
            if (type == SCREEN_TYPE_ALT) {
                cluster.setStreamActive(active)
                MapMirrors.setStreamActive(active)
                if (active) {
                    mainHandler.removeCallbacks(hideIdleCenterMap)
                    if (!CenterMapOverlay.shown) CenterMapOverlay.scheduleShow()
                } else {
                    mainHandler.postDelayed(hideIdleCenterMap, CENTER_MAP_IDLE_MILLIS)
                }
            }
            updateDebugOverlays()
        }
    }

    private fun setStatus(message: String) {
        runOnUiThread {
            setConnectionStage(message)
            appendLog(message)
        }
    }

    private val connectionUi = CarPlayHostConnectionPanel(this, mainHandler, shuttingDown, ::dp, ::updateDebugOverlays)

    private fun setConnectionStage(message: String) = connectionUi.setConnectionStage(message)

    internal fun updateDebugOverlays() {
        statusScrollView?.visibility = View.GONE
        connectionUi.setVisible(activeScreenStreamTypes.isEmpty())
    }

    internal fun appendLog(message: String) {
        val safe = DiagnosticRedactor.redact(message) ?: return
        sessionLog?.append(formattedLogLine(safe, System.currentTimeMillis()))
    }

    private fun appendFileLog(message: String) {
        sessionLog?.append(formattedLogLine(message, System.currentTimeMillis()))
    }

    internal fun formattedLogLine(message: String, nowMillis: Long): String =
        "${SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date(nowMillis))}  $message"

    private fun initializeSessionLog() {
        val logFile = File(File(filesDir, "logs"), "diplay.log")
        val activeLog = SessionLogFile(logFile)
        runCatching {
            activeLog.reset(
                "DiPlay log started " +
                    "${SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())} " +
                    "pid=${Process.myPid()} path=${logFile.absolutePath}",
            )
        }
        sessionLog = activeLog
        crashDiagnosticLog = activeLog
    }

    /**
     * Records uncaught exceptions into the diagnostic log before the process dies, so
     * crash-class issues can be triaged from the exported report without adb. The previous
     * default handler still runs, preserving the normal crash flow. See issue #106.
     */
    private fun installCrashDiagnostics() {
        if (Thread.getDefaultUncaughtExceptionHandler() is DiPlayCrashHandler) return
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler(DiPlayCrashHandler(previous))
    }

    private class DiPlayCrashHandler(
        private val next: Thread.UncaughtExceptionHandler?,
    ) : Thread.UncaughtExceptionHandler {
        private val reported = AtomicBoolean(false)

        override fun uncaughtException(thread: Thread, error: Throwable) {
            if (reported.compareAndSet(false, true)) {
                runCatching {
                    // safeStackTrace never recurses into the cause chain: a cyclic
                    // cause used to StackOverflow the crash reporter itself (#163)
                    // and hide the original error.
                    val trace = error.safeStackTrace(maxCauses = 4, maxFramesPerCause = 40)
                        .lineSequence().take(40).joinToString("\n")
                    crashDiagnosticLog?.append(
                        "FATAL thread=${thread.name} " +
                            "${error.javaClass.name}: ${error.message}\n$trace",
                    )
                }
            }
            runCatching { next?.uncaughtException(thread, error) }
        }
    }

    private fun refreshLogView(nowMillis: Long) {
        val cutoff = nowMillis - LOG_RETENTION_MILLIS
        while (logLines.firstOrNull()?.timestampMillis?.let { it <= cutoff } == true) {
            logLines.removeFirst()
        }
        statusView?.text = logLines.joinToString("\n") { it.text }
        scrollLogsToBottom()

        mainHandler.removeCallbacks(expireOldLogLines)
        logLines.firstOrNull()?.let { oldest ->
            val delay = (oldest.timestampMillis + LOG_RETENTION_MILLIS - nowMillis + 1L)
                .coerceAtLeast(1L)
            mainHandler.postDelayed(expireOldLogLines, delay)
        }
    }

    private fun scrollLogsToBottom() {
        statusScrollView?.post {
            statusScrollView?.fullScroll(View.FOCUS_DOWN)
        }
    }

    /**
     * Issue #363: with the legacy fullscreen mode, a reverse-camera cycle
     * re-shows the OEM bottom bar and the immediate re-apply on focus regain
     * does not always suppress it again — the system overlay settles after
     * the focus event. Re-assert the same flags a few times over the next
     * ~1.5 s. No-op unless the legacy mode is enabled.
     */
    private fun scheduleHarmanFullscreenReassert() {
        if (!harmanFullscreenEnabled) return
        val generation = windowFocusGeneration
        for (delayMillis in longArrayOf(300L, 800L, 1500L)) {
            mainHandler.postDelayed({
                if (!isDestroyed && harmanFullscreenEnabled &&
                    generation == windowFocusGeneration && hasWindowFocus()
                ) {
                    applyFullscreenMode()
                }
            }, delayMillis)
        }
    }

    @JvmName("applyFullscreenMode")
    internal fun applyFullscreenMode() {
        val multiWindow = isMultiWindowActive()
        if (harmanFullscreenEnabled) {
            WindowCompat.setDecorFitsSystemWindows(window, false)
            // Apply the OEM-specific bit last; the standard insets controller does not preserve it.
            HarmanFullscreenCompat.apply(window)
            harmanFullscreenApplied = true
            return
        }
        if (harmanFullscreenApplied) {
            HarmanFullscreenCompat.clear(window)
            harmanFullscreenApplied = false
        }
        val hideTop = hideTopBar && !multiWindow
        val hideBottom = hideBottomBar && !multiWindow
        WindowCompat.setDecorFitsSystemWindows(window, !(hideTop && hideBottom))
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        if (hideTop) {
            controller.hide(WindowInsetsCompat.Type.statusBars())
        } else {
            controller.show(WindowInsetsCompat.Type.statusBars())
        }
        if (hideBottom) {
            controller.hide(WindowInsetsCompat.Type.navigationBars())
        } else {
            controller.show(WindowInsetsCompat.Type.navigationBars())
        }
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE

        // On Android 4.4 (KitKat / API 19) and custom head-unit ROMs, WindowInsetsControllerCompat
        // does not toggle WindowManager.LayoutParams.FLAG_FULLSCREEN or sticky immersive systemUiVisibility flags.
        if (hideTop) {
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN)
        } else {
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN)
        }
        @Suppress("DEPRECATION")
        var flags = window.decorView.systemUiVisibility
        if (hideTop) {
            flags = flags or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
        } else {
            flags = flags and View.SYSTEM_UI_FLAG_FULLSCREEN.inv() and View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN.inv()
        }
        if (hideBottom) {
            flags = flags or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
        } else {
            flags = flags and View.SYSTEM_UI_FLAG_HIDE_NAVIGATION.inv()
        }
        if (hideTop || hideBottom) {
            // IL1C0F: SYSTEM_UI_FLAG_IMMERSIVE_STICKY was added in API 19 (KitKat). Setting
            // unknown visibility bits on Android 4.2/4.3 (API 17-18) can be ignored by OEM
            // PhoneWindowManager; use LOW_PROFILE on Jelly Bean instead.
            flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
                flags or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            } else {
                flags or View.SYSTEM_UI_FLAG_LOW_PROFILE
            }
        }
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = flags
    }

    internal fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    internal companion object {
        const val SIDE_PANEL_REFRESH_MILLIS = 5_000L
        const val TAG = "xcertplay-usb"
        const val SCREEN_TYPE_MAIN = 110
        const val SCREEN_TYPE_ALT = CarPlayHostCluster.SCREEN_TYPE_ALT
        // On the teardown thread: bounded sequencing wait. Release notification retains ownership beyond
        // this budget when a codec is still busy.
        const val SINK_RELEASE_WAIT_MILLIS = 2_000L
        private const val CENTER_MAP_IDLE_MILLIS = 3_000L // a reconnect is quicker; a session end is not
        const val LOG_RETENTION_MILLIS = 5 * 60_000L
        const val DISPLAY_CHANGE_DEBOUNCE_MILLIS = 500L
        const val CONFIGURATION_POLL_INTERVAL_MILLIS = 2_000L
        // After the startup retry budget is spent on a phone-absence failure
        // (FIRST_TCP_TIMEOUT / HOTSPOT_NOT_READY), keep paging the iPhone on
        // this slow cadence instead of latching recovery off forever; see
        // armSlowRetryAfterExhaustion.
        const val SLOW_RETRY_AFTER_EXHAUSTED_MILLIS = 60_000L
        /**
         * Issue #188 follow-up: a human cannot read and dismiss the system VPN
         * consent dialog faster than this. A quicker CANCELED round-trip means the
         * ROM's consent activity is broken (returns instantly), not a user denial.
         */
        const val VPN_CONSENT_MIN_HUMAN_MILLIS = 1_500L
        const val VPN_CONSENT_INSTANT_DENY_LIMIT = 2
        const val AUDIO_CAPTURE_MARKER = "audio-capture.enabled"
        const val AUDIO_CAPTURE_DIRECTORY = "audio-captures"
        /**
         * Process-global target for [DiPlayCrashHandler]. Kept off the activity instance so the
         * default uncaught-exception handler never retains a destroyed activity. See issue #106.
         */
        @Volatile
        private var crashDiagnosticLog: SessionLogFile? = null
        const val PROTOCOL_TRACE_PREFIX = "TRACE "
        // The menu palette itself is resolved per theme in the MENU_* instance
        // getters; only colors identical in both modes stay here. MENU_DANGER
        // keeps white text readable as a fill on either theme.
        val MENU_DANGER = Color.rgb(190, 45, 45)
        val NO_VIDEO_BACKGROUND = Color.rgb(0x16, 0x16, 0x18)
    }

    internal data class DisplaySize(val width: Int, val height: Int)
    internal data class LogEntry(val timestampMillis: Long, val text: String)
    internal data class HotspotStatus(
        val state: String,
        val ssid: String? = null,
        val band: String? = null,
        val channel: Int? = null,
        val backend: String? = null,
    )
}

// Dalvik verifies every method in the activity at class load, including branches that
// never execute on Jelly Bean or KitKat. Keep newer framework references out of that class.
@androidx.annotation.RequiresApi(Build.VERSION_CODES.LOLLIPOP)
private object HostApi21 {
    fun clearOutline(view: View) {
        view.outlineProvider = null
        view.clipToOutline = false
    }

    fun hideSwitchText(view: Switch) {
        view.showText = false
        view.textOn = ""
        view.textOff = ""
    }

    fun finishTask(activity: android.app.Activity) = activity.finishAndRemoveTask()
}

@androidx.annotation.RequiresApi(Build.VERSION_CODES.N)
private object HostApi24 {
    fun isMultiWindow(activity: android.app.Activity) = activity.isInMultiWindowMode
}
