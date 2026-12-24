// SPDX-License-Identifier: AGPL-3.0-only
// UI copy and visual language adapted from DiAuto. See docs/THIRD_PARTY_NOTICES.md.
package com.shilapi.xcertplay

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.app.Dialog
import android.view.Window
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import com.shilapi.xcertplay.compat.BluetoothCompat
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioFormat
import android.media.AudioTrack
import android.net.Uri
import android.os.Build
import com.shilapi.xcertplay.compat.isRealSdkAtLeast
import com.shilapi.xcertplay.compat.realSdkInt
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.graphics.drawable.DrawableCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.shilapi.xcertplay.adb.LocalAdb
import com.shilapi.xcertplay.autoreceiver.AutoReceiver
import com.shilapi.xcertplay.autoreceiver.DiAutoReceiver
import com.shilapi.xcertplay.bluetooth.BluetoothAddressResolver
import com.shilapi.xcertplay.bluetooth.CarPlayBluetoothManager
import com.shilapi.xcertplay.usbbt.UsbBtDongleDetector
import com.shilapi.xcertplay.hud.BydAdbAccess
import com.shilapi.xcertplay.hud.BydNavigationOutputs
import com.shilapi.xcertplay.hud.BydFieldSource
import com.shilapi.xcertplay.hud.BydOutputSettings
import com.shilapi.xcertplay.hud.BydVehicleCapabilities
import com.shilapi.xcertplay.hud.BydVehicleField
import com.shilapi.xcertplay.hud.BydVehicleFieldStore
import com.shilapi.xcertplay.hud.BydVehicleProbeOutcome
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.network.CarHotspotSettings
import com.shilapi.xcertplay.network.CarHotspotTethering
import com.shilapi.xcertplay.network.WifiP2pChannels
import com.shilapi.xcertplay.orchestration.WirelessHotspotMode
import com.shilapi.xcertplay.onboarding.PlatformOnboardingDialog
import com.shilapi.xcertplay.settings.SettingsTheme
import com.shilapi.xcertplay.settings.SettingsWidgets
import com.shilapi.xcertplay.transport.EvChargingConnectors
import java.util.Locale
import kotlin.math.roundToInt

internal enum class SettingsCategory {
    OVERVIEW, CONNECTION, DISPLAY, AUDIO, NAVIGATION, VEHICLE, DIAGNOSTICS, ADVANCED,
}

/** A settings card. Every entry needs one category in [SettingsInformationArchitecture]; see AGENTS.md. */
internal enum class SettingsSection {
    CARPLAY_CONTROLS,
    WHEEL_KEYS,
    CONNECTION_SETUP,
    USB_BLUETOOTH,
    DIAGNOSTICS,
    AUTOMATIC_CONNECTION,
    BYD_ADB,
    DISPLAY_AND_PERFORMANCE,
    EXPERIMENTAL_DISPLAY,
    ADVANCED_MEDIA,
    ADVANCED_CONNECTION,
    CAR_BUTTON,
    AUDIO_ROUTING,
    LOCATION,
    CLUSTER_MAP,
    BYD_NAVIGATION,
    PERMISSIONS_AND_HELP,
    ABOUT,
    LANGUAGE,
}

internal object SettingsInformationArchitecture {
    val sectionsByCategory: Map<SettingsCategory, Set<SettingsSection>> = mapOf(
        SettingsCategory.OVERVIEW to setOf(SettingsSection.ABOUT, SettingsSection.LANGUAGE),
        SettingsCategory.CONNECTION to setOf(
            SettingsSection.CONNECTION_SETUP,
            SettingsSection.USB_BLUETOOTH,
            SettingsSection.AUTOMATIC_CONNECTION,
            SettingsSection.BYD_ADB,
            SettingsSection.PERMISSIONS_AND_HELP,
        ),
        SettingsCategory.DISPLAY to setOf(SettingsSection.DISPLAY_AND_PERFORMANCE),
        SettingsCategory.AUDIO to setOf(SettingsSection.AUDIO_ROUTING),
        SettingsCategory.NAVIGATION to setOf(SettingsSection.LOCATION, SettingsSection.BYD_NAVIGATION),
        SettingsCategory.VEHICLE to setOf(
            SettingsSection.CARPLAY_CONTROLS,
            SettingsSection.WHEEL_KEYS,
            SettingsSection.CAR_BUTTON,
        ),
        SettingsCategory.DIAGNOSTICS to setOf(SettingsSection.DIAGNOSTICS),
        SettingsCategory.ADVANCED to setOf(
            SettingsSection.CLUSTER_MAP,
            SettingsSection.EXPERIMENTAL_DISPLAY,
            SettingsSection.ADVANCED_MEDIA,
            SettingsSection.ADVANCED_CONNECTION,
        ),
    )
}

private const val APP_THEME_CONFIGURATION_POLL_MILLIS = 1_000L

/** DiAuto's visual language, with a connection flow for an independent CarPlay receiver. */
class DiPlayActivity : ComponentActivity() {
    internal val handler = Handler(Looper.getMainLooper())
    private val automaticUpdateCheck = Runnable {
        if (!isFinishing && !isDestroyed) updater.checkAutomatically()
    }
    private val updaterDelegate = lazy { DiPlayUpdater(this) }
    internal val updater by updaterDelegate
    private fun lazyUpdaterInitialized() = updaterDelegate.isInitialized()
    internal var windowLearning: WindowKeyLearning? = null
    internal val windowLearningPresses = WheelKeyPresses()
    internal val endWindowLearning = Runnable { cancelKeyLearning() }
    internal var page = "home"
    // App theme, resolved from the theme setting + system night state at the start of
    // every render(). The palette getters below are the single source of the settings
    // UI colors; they used to be fixed dark constants in the companion object.
    internal var appTheme: SettingsTheme = SettingsTheme.CARD
    internal var appliedAppNight: Boolean? = null
    internal fun themedAlertDialogBuilder(): AlertDialog.Builder = appTheme.alertDialogBuilder(this)
    internal fun themedDialogContext(): Context = appTheme.dialogContext(this)

    /** Creates a dialog EditText styled for the active light/dark dialog surface across API 17–37. */
    internal fun dialogEditText(configure: EditText.() -> Unit = {}): EditText =
        EditText(themedDialogContext()).apply {
            setTextColor(TEXT)
            setHintTextColor(MUTED)
            textSize = 16f
            background = GradientDrawable().apply {
                setColor(BUTTON)
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), BORDER)
            }
            setPadding(dp(12), dp(8), dp(12), dp(8))
            minHeight = dp(44)
            configure()
        }

    /** Creates a dialog CheckBox styled for the active light/dark dialog surface across API 17–37. */
    internal fun dialogCheckBox(labelText: String, onChanged: (Boolean) -> Unit): CheckBox =
        CheckBox(themedDialogContext()).apply {
            text = labelText
            setTextColor(TEXT)
            setOnCheckedChangeListener { _, checked -> onChanged(checked) }
        }
    internal val BG get() = appTheme.background
    internal val SURFACE get() = appTheme.surface
    // One step lighter than a card, so a button reads as a button even where its 1 px border is faint.
    internal val BUTTON get() = appTheme.button
    internal val BORDER get() = appTheme.border
    internal val ACCENT get() = appTheme.accent
    internal val RAIL_SELECTED get() = appTheme.railSelected
    internal val RAIL_SELECTED_BORDER get() = appTheme.railSelectedBorder
    internal val TEXT get() = appTheme.textPrimary
    internal val MUTED get() = appTheme.textSecondary
    internal val WARNING get() = appTheme.warning
    internal val READY get() = appTheme.ready
    internal var settingsCategory = SettingsCategory.OVERVIEW
    private var connectionSettingsReturnCategory: SettingsCategory? = null
    internal val settingsCatalog = DiPlaySettingsCatalog()
    private var clusterSafeAreaDialog: Dialog? = null
    internal var clusterContentRequestVersion = 0L
    internal var pendingCarHotspotSetup = false
    internal var hotspotJoinControls: HotspotJoinControls? = null
    internal var setupError: String? = null
    private val homeScreen = DiPlayHomeScreen(this)
    internal val diagnostics = DiPlayDiagnostics(this)
    internal var pendingWireless = false
    private var initialLaunch = true

    /** Live status of the merged Android Auto receiver, shown in the connection card. */
    internal var androidReceiverStatusView: TextView? = null
    private val androidReceiverListener = AutoReceiver.Listener { state, detail ->
        updateAndroidReceiverStatus(state, detail)
    }

    /** Rows that offer a background-found update, kept so a later check can refresh them. */
    private val updateAvailableRows = mutableListOf<SettingButton>()
    internal var usbPermissionOperationFactory: (Context) -> UsbPermissionSetup.Operation = {
        UsbPermissionSetup.Operation(it.applicationContext)
    }
    private var navigationStreamType = android.media.AudioManager.STREAM_MUSIC
    private var testToneTrack: AudioTrack? = null
    private var toneStop: Runnable? = null
    internal var rootScroll: ScrollView? = null
        private set
    internal var settingsRailScroll: ScrollView? = null
    private var reconnectBar: View? = null
    private var renderedPage: String? = null
    private var renderedSettingsCategory: SettingsCategory? = null
    private var pendingScrollY: Int? = null
    private var pendingRailScrollY: Int? = null
    private var pendingRailFocus = false
    internal var bydVehicleAdvancedExpanded = false
    internal var adbAccessState: BydAdbAccess.State? = null
    internal var adbCheckInProgress = false
    internal var adbCheckMayAsk = false
    internal var adbCheckFailed = false
    internal var vehicleProbeAuthorizationInProgress = false
    internal var vehicleProbeInProgress = false
    internal var vehicleProbeOutcome: BydVehicleProbeOutcome? = null
    internal var adbCheckGeneration = 0
    internal var adbStatus: TextView? = null
    internal var carButtonCard: LinearLayout? = null
    internal var bydAdbControls: LinearLayout? = null
    internal var adbSwitchChangePending = false
    internal var pausedForAdbSwitchChange = false
    internal var updatingAdbSwitches = false
    internal val adbSwitches = mutableMapOf<Int, Pair<Switch, () -> Boolean>>()
    internal var hotspotStartupResult: CarHotspotTethering.Result? = null
    @Volatile internal var startupHotspotCancelled = false
    @Volatile internal var vehicleProbeGeneration = 0
    @Volatile internal var vehicleValidationGeneration = 0
    internal val vehicleOperationLock = Any()
    internal var automaticVehicleValidationStarted = false
    internal var automaticVehicleValidationInProgress = false
    internal var automaticVehicleValidationPending = false
    internal var pendingVehicleReplacement: BydVehicleCapabilities? = null
    // The saved snapshot [pendingVehicleReplacement] was compared with.
    internal var pendingVehicleReplacementExpected: BydVehicleCapabilities? = null
    internal var pendingVehicleLostFields: Set<BydVehicleField> = emptySet()
    internal var defaultVehicleStatus: BydAdbAccess.Status? = null
    internal var vehicleDataReconnectPending = false
    internal val automaticVehicleValidation = Runnable {
        automaticVehicleValidationPending = false
        validateSavedVehicleConfigurationAutomatically()
    }
    internal data class VehicleProbeAttempt(
        val outcome: BydVehicleProbeOutcome,
        val heldCandidate: BydVehicleCapabilities? = null,
        val lostFields: Set<BydVehicleField> = emptySet(),
        val snapshotChanged: Boolean = false,
        val allowedOnlyOnce: Boolean = false,
    )

    internal data class VehicleValidationAttempt(
        val status: BydAdbAccess.Status,
        val outcome: BydVehicleProbeOutcome? = null,
        val heldCandidate: BydVehicleCapabilities? = null,
        val lostFields: Set<BydVehicleField> = emptySet(),
        val snapshotChanged: Boolean = false,
        val savedFieldsReadable: Boolean = false,
    )
    internal val permissions = DiPlayPermissions(this)
    private val tick = object : Runnable {
        override fun run() { refreshStatus(); handler.postDelayed(this, 1000) }
    }
    private val iconPicker = registerForActivityResult(ActivityResultContracts.GetContent(), ::cropIcon)
    private val iconDocumentPicker = if (isRealSdkAtLeast(Build.VERSION_CODES.KITKAT)) {
        registerForActivityResult(ActivityResultContracts.OpenDocument(), ::cropIcon)
    } else null
    private fun cropIcon(uri: Uri?) {
        if (uri != null) iconCrop.launch(Intent(this, ImageCropActivity::class.java).setData(uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }
    private val iconCrop = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != RESULT_OK) return@registerForActivityResult
        refreshCarButton()
        carButtonSaved()
    }
    internal val export = if (isRealSdkAtLeast(Build.VERSION_CODES.KITKAT)) {
        registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
            if (uri != null) diagnostics.exportDiagnostics(uri)
        }
    } else null

    private var languagePreferenceAtCreate = AppLocale.SYSTEM
    private var userNavigatedFromCarPlay = false

    private var interfaceOverride: Configuration? = null
    private var interfaceSystemDensityDpi = 0
    private var interfaceRecreateRequested = false

    private fun enforceInterfaceSize(): Boolean {
        val language = AppLocale.enforce(this)
        if (language) android.util.Log.i("DiPlayUi", "app language re-applied")
        val override = interfaceOverride ?: return language
        val found = resources.displayMetrics.densityDpi
        if (!InterfaceSize.enforce(resources, override)) return language
        android.util.Log.i("DiPlayUi", "interface size re-applied: $found -> ${override.densityDpi} dpi")
        return true
    }

    override fun attachBaseContext(newBase: Context) {
        val base = AppLocale.wrap(newBase)
        super.attachBaseContext(base)
        interfaceSystemDensityDpi = base.resources.configuration.densityDpi
        interfaceOverride = InterfaceSize.attach(this, base)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installWindowKeys()
        if (savedInstanceState == null && LegacyProbePolicy.runAtStartup(realSdkInt())) {
            val app = applicationContext
            Thread({ LegacyConnectionProbe.log(app) }, "DiPlayProbeLog").apply { isDaemon = true }.start()
        }
        // Back on the home page finishes this activity while the session runs on, so the icon lands here.
        if (savedInstanceState == null && isLauncherIntent(intent) && CarPlayBackgroundSession.hasSession()) {
            openProjection(); finish(); return
        }
        if (intent.hasExtra("page")) {
            userNavigatedFromCarPlay = true
        }
        enforceInterfaceSize()
        navigationStreamType = AirPlayPersistence.loadNavigationStreamType(this)
        languagePreferenceAtCreate = AppLocale.preference(this)
        com.shilapi.xcertplay.hud.BydNavigationOutputs.onAppOpened(applicationContext)
        WheelKeyService.restoreIfNeeded(this)
        WindowCompat.setDecorFitsSystemWindows(window, true)
        if (isRealSdkAtLeast(Build.VERSION_CODES.LOLLIPOP)) {
            window.statusBarColor = BG
            window.navigationBarColor = BG
        }
        runCatching {
            WindowInsetsControllerCompat(window, window.decorView).apply {
                isAppearanceLightStatusBars = false
                hide(WindowInsetsCompat.Type.statusBars())
            }
        }
        setupError = runCatching { DiPlayBootstrap.ensure(this, AirPlayPersistence.loadMfiTarget(this)) }.exceptionOrNull()?.let {
            android.util.Log.e("DiPlaySetup", "CarPlay authentication could not be loaded", it)
            getString(R.string.setup_error_auth)
        }
        DiPlayBootstrap.restoreUsbBluetooth(this)
        pendingCarHotspotSetup = savedInstanceState?.getBoolean("pending_car_hotspot") ?: false
        bydVehicleAdvancedExpanded = savedInstanceState?.getBoolean("byd_vehicle_advanced") ?: false
        settingsCategory = savedInstanceState?.getString("settings_category")
            ?.let { runCatching { SettingsCategory.valueOf(it) }.getOrNull() }
            ?: intent.getStringExtra("category")?.let { runCatching { SettingsCategory.valueOf(it) }.getOrNull() }
            ?: SettingsCategory.OVERVIEW
        connectionSettingsReturnCategory = savedInstanceState?.getString("connection_settings_return_category")
            ?.let { runCatching { SettingsCategory.valueOf(it) }.getOrNull() }
        page = savedInstanceState?.getString("page") ?: intent.getStringExtra("page") ?: "home"
        render()
        if (savedInstanceState == null && !DiPlayPreferences.isOnboardingCompleted(this)) {
            PlatformOnboardingDialog(this, appTheme) {
                render()
            }.show()
        }
        handler.postDelayed(automaticUpdateCheck, 4000L)
        scheduleAutomaticVehicleValidation()
        handleWirelessRecovery()
        // USB-Bluetooth dongle: route Numeric Comparison pairing requests to
        // this Activity's dialog (no-op when no dongle stack is present).
        runCatching {
            UsbBtPairingUiRouter.installOn(
                com.shilapi.xcertplay.bluetooth.CarPlayBluetoothManager.get(this),
            )
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (page != "home") navigateBack()
                else { isEnabled = false; onBackPressedDispatcher.onBackPressed(); isEnabled = true }
            }
        })
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent); setIntent(intent)
        connectionSettingsReturnCategory = null
        // CarPlay runs in its own task, so the launcher icon resumes this one. Settings opened from
        // CarPlay carry a "page" extra, which isLauncherIntent rejects.
        if (isLauncherIntent(intent) && CarPlayBackgroundSession.hasSession()) {
            userNavigatedFromCarPlay = false
            page = "home"; render(); openProjection(); return
        }
        val explicitPage = intent.getStringExtra("page")
        if (explicitPage != null) {
            userNavigatedFromCarPlay = true
            page = explicitPage
            intent.getStringExtra("category")?.let {
                runCatching { SettingsCategory.valueOf(it) }.getOrNull()?.let { cat -> settingsCategory = cat }
            }
            render()
        } else if (CarPlayBackgroundSession.hasSession() && !userNavigatedFromCarPlay) {
            page = "home"; render(); openProjection(); return
        } else {
            page = "home"; render()
        }
        automaticVehicleValidationStarted = false
        scheduleAutomaticVehicleValidation()
        handleWirelessRecovery()
    }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("page", page)
        outState.putString("settings_category", settingsCategory.name)
        connectionSettingsReturnCategory?.let { outState.putString("connection_settings_return_category", it.name) }
        outState.putBoolean("pending_car_hotspot", pendingCarHotspotSetup)
        outState.putBoolean("byd_vehicle_advanced", bydVehicleAdvancedExpanded)
        super.onSaveInstanceState(outState)
    }
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (updateInterfaceSize(newConfig)) return
        render()
    }

    /** True while a density change is recreating this activity. */
    private fun updateInterfaceSize(configuration: Configuration): Boolean {
        if (interfaceRecreateRequested) return true
        // The activity handles real system density changes too. Its callback contains our installed
        // density, while application resources retain the current unscaled system density.
        applicationContext.resources.configuration.densityDpi.takeIf { it > 0 }?.let {
            interfaceSystemDensityDpi = it
        }
        val next = InterfaceSize.configurationChange(configuration, interfaceSystemDensityDpi,
            InterfaceSize.preference(this))
        if (InterfaceSize.needsRecreate(interfaceOverride, next)) {
            interfaceRecreateRequested = true
            recreate()
            return true
        }
        interfaceOverride = next
        return false
    }

    override fun onStart() {
        super.onStart()
        // Results from the image picker and crop screens arrive before onResume.
        enforceInterfaceSize()
        CenterMapOverlay.onDiPlayScreenShown()
        DiAutoReceiver.addListener(androidReceiverListener)
    }

    override fun onStop() {
        permissions.cancelUsbPermissionSetup()
        clusterSafeAreaDialog?.dismiss()
        startupHotspotCancelled = true
        super.onStop()
        DiAutoReceiver.removeListener(androidReceiverListener)
        if (!isFinishing && !isChangingConfigurations) CenterMapOverlay.scheduleShow()
    }

    override fun onResume() {
        super.onResume()
        UsbBtPairingUiRouter.register(this)
        DiPlayBootstrap.restoreUsbBluetooth(this)
        // Returning from another activity can bring the head unit's own density back.
        if (enforceInterfaceSize()) render()
        // Some head units change uiMode without delivering onConfigurationChanged:
        // re-render when the resolved app theme changed while this activity was away.
        val lastAppNight = appliedAppNight
        if (lastAppNight != null && resolveAppNightForContext(this, fallbackNight = lastAppNight) != lastAppNight) {
            render()
        }
        if (Build.VERSION.SDK_INT < 33 && AppLocale.preference(this) != languagePreferenceAtCreate) {
            recreate()
            return
        }
        handler.removeCallbacks(tick); handler.post(tick)
        activityResumed = true
        lastPolledUiMode = resources.configuration.uiMode
        handler.removeCallbacks(appThemeConfigurationPoll)
        handler.postDelayed(appThemeConfigurationPoll, APP_THEME_CONFIGURATION_POLL_MILLIS)
        syncAmapAppThemeListener()
        scheduleAppThemeBoundaryCheck()
        updater.onResume()
        // Back from the car settings: refresh the car hotspot reminder on the home page.
        if (!initialLaunch && !adbSwitchChangePending && !pausedForAdbSwitchChange &&
            (page == "home" || page == "settings" || page == "connection")) render()
        pausedForAdbSwitchChange = false
        if (!initialLaunch && CarPlayBackgroundSession.hasSession() && page == "home" && !userNavigatedFromCarPlay) {
            openProjection()
            return
        }
        if (initialLaunch) {
            initialLaunch = false
            startCarHotspotOnLaunch()
            if (intent.getStringExtra("page") == "onboarding") {
                handler.post { if (!isFinishing && !isDestroyed) showOnboardingDialog() }
            }
            if (setupError == null && !CarPlayBackgroundSession.hasSession() &&
                DiPlayPreferences.autoConnect(this) && intent.getStringExtra("page") == null) {
                handler.post { connect(DiPlayPreferences.autoConnectWireless(this)) }
            }
        }
    }
    override fun onPause() {
        UsbBtPairingUiRouter.unregister(this)
        userNavigatedFromCarPlay = false
        cancelKeyLearning()
        pausedForAdbSwitchChange = adbSwitchChangePending
        handler.removeCallbacks(tick)
        activityResumed = false
        syncAmapAppThemeListener()
        handler.removeCallbacks(appThemeBoundaryCheck)
        handler.removeCallbacks(appThemeConfigurationPoll)
        super.onPause()
    }

    override fun onDestroy() {
        activityResumed = false
        syncAmapAppThemeListener()
        handler.removeCallbacks(automaticUpdateCheck)
        handler.removeCallbacks(appThemeBoundaryCheck)
        handler.removeCallbacks(appThemeConfigurationPoll)
        if (lazyUpdaterInitialized()) updater.close()
        hotspotJoinControls?.close()
        permissions.cancelUsbPermissionSetup()
        cancelKeyLearning()
        handler.removeCallbacks(automaticVehicleValidation)
        adbCheckGeneration++
        synchronized(vehicleOperationLock) {
            vehicleProbeGeneration++
            vehicleValidationGeneration++
        }
        adbCheckInProgress = false
        vehicleProbeAuthorizationInProgress = false
        vehicleProbeInProgress = false
        automaticVehicleValidationInProgress = false
        super.onDestroy()
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        if (updateInterfaceSize(newConfig)) return
        render()
    }

    internal val isCompactLayout: Boolean
        // Window size only: a multi-window task can fill the whole screen, and in multi-window the
        // configuration already reports the window's own size.
        get() = resources.configuration.screenWidthDp < 550 ||
            resources.configuration.screenHeightDp < 450

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // Some head units put their own density back without any other callback.
        if (hasFocus && enforceInterfaceSize()) render()
    }

    internal val isExpandedSettingsLayout: Boolean
        get() = resources.configuration.let {
            SettingsLayoutPolicy.isExpanded(it.screenWidthDp, it.screenHeightDp, it.fontScale)
        }

    /**
     * Fires at the next time-window boundary (06:00 / 18:30). Re-renders only
     * when the resolved theme actually flipped; otherwise re-arms for the
     * following boundary (the clock may have moved). Removed on pause and
     * destroy, re-armed on resume and on every render.
     */
    private var activityResumed = false
    private var amapAppThemeListening = false
    private var carPlayThemeSyncListening = false
    private val amapAppThemeListener: (Boolean) -> Unit = {
        if (!isDestroyed && !isFinishing) refreshResolvedAppThemeIfChanged()
    }
    private val carPlayNightAppThemeListener: (Boolean) -> Unit = {
        handler.post { if (!isDestroyed && !isFinishing) refreshResolvedAppThemeIfChanged() }
    }
    private val trustedWallClockThemeListener: () -> Unit = {
        handler.post { if (!isDestroyed && !isFinishing) refreshResolvedAppThemeIfChanged() }
    }

    private fun refreshResolvedAppThemeIfChanged() {
        val next = resolveAppNightForContext(this, fallbackNight = appliedAppNight ?: true)
        if (next != appliedAppNight) render() else scheduleAppThemeBoundaryCheck()
    }

    private fun syncAmapAppThemeListener() {
        val appMode = AirPlayPersistence.loadAppThemeMode(this)
        val carPlayMode = AirPlayPersistence.loadCarPlayNightMode(this)
        val wantAmap = activityResumed &&
            (appMode == AppThemeMode.AMAP || (appMode == AppThemeMode.CARPLAY && carPlayMode == CarPlayNightMode.AMAP))
        if (wantAmap && !amapAppThemeListening) {
            amapAppThemeListening = AmapDayNightObserver.acquire(this, amapAppThemeListener)
        } else if (!wantAmap && amapAppThemeListening) {
            AmapDayNightObserver.release(amapAppThemeListener)
            amapAppThemeListening = false
        }
        val wantExternalSync = activityResumed && (
            appMode == AppThemeMode.CARPLAY ||
                (appMode == AppThemeMode.SYSTEM && AirPlayPersistence.loadAppThemeTimeWindow(this))
            )
        if (wantExternalSync && !carPlayThemeSyncListening) {
            CarPlayNightState.addListener(carPlayNightAppThemeListener)
            com.shilapi.xcertplay.airplay.TrustedWallClock.addListener(trustedWallClockThemeListener)
            carPlayThemeSyncListening = true
        } else if (!wantExternalSync && carPlayThemeSyncListening) {
            CarPlayNightState.removeListener(carPlayNightAppThemeListener)
            com.shilapi.xcertplay.airplay.TrustedWallClock.removeListener(trustedWallClockThemeListener)
            carPlayThemeSyncListening = false
        }
    }

    private val appThemeBoundaryCheck = Runnable {
        if (isDestroyed || isFinishing) return@Runnable
        refreshResolvedAppThemeIfChanged()
    }

    /** Some head units switch uiMode without delivering onConfigurationChanged. */
    private var lastPolledUiMode = 0
    private val appThemeConfigurationPoll = object : Runnable {
        override fun run() {
            if (isDestroyed || isFinishing || !activityResumed) return
            val uiMode = resources.configuration.uiMode
            if (uiMode != lastPolledUiMode) {
                lastPolledUiMode = uiMode
                refreshResolvedAppThemeIfChanged()
            }
            handler.postDelayed(this, APP_THEME_CONFIGURATION_POLL_MILLIS)
        }
    }

    /**
     * Arms [appThemeBoundaryCheck] whenever a time window can decide the theme: either
     * Follow-system mode with the app time window enabled, or Follow-CarPlay mode while
     * CarPlay itself is set to scheduled switching.
     */
    private fun scheduleAppThemeBoundaryCheck() {
        handler.removeCallbacks(appThemeBoundaryCheck)
        val appMode = AirPlayPersistence.loadAppThemeMode(this)
        val activeWindow = when {
            appMode == AppThemeMode.SYSTEM && AirPlayPersistence.loadAppThemeTimeWindow(this) ->
                AirPlayPersistence.loadAppThemeNightWindow(this)
            appMode == AppThemeMode.CARPLAY &&
                AirPlayPersistence.loadCarPlayNightMode(this) == CarPlayNightMode.SCHEDULE -> {
                val schedule = AirPlayPersistence.loadCarPlayNightSchedule(this)
                AppThemeNightWindow(schedule.startMinute, schedule.endMinute)
            }
            else -> null
        } ?: return
        val calendar = com.shilapi.xcertplay.airplay.TrustedWallClock.localCalendar()
        handler.postDelayed(
            appThemeBoundaryCheck,
            millisUntilNextThemeBoundary(
                calendar.get(java.util.Calendar.HOUR_OF_DAY) * 60 +
                    calendar.get(java.util.Calendar.MINUTE),
                calendar.get(java.util.Calendar.SECOND),
                calendar.get(java.util.Calendar.MILLISECOND),
                activeWindow,
            ),
        )
    }

    @JvmName("render")
    internal fun render() {
        enforceInterfaceSize()
        // Resolve the app theme before rebuilding: every color below reads appTheme.
        appTheme = SettingsTheme.forSurface(
            isOverlay = false,
            night = resolveAppNightForContext(this, fallbackNight = appliedAppNight ?: true),
        )
        appliedAppNight = appTheme.night
        syncAmapAppThemeListener()
        scheduleAppThemeBoundaryCheck()
        // A pending assignment belongs to the widgets being replaced, never to another page.
        cancelKeyLearning()
        // A restore still waiting for layout keeps its target: the old page was never laid out.
        val sameDestination = renderedPage == page &&
            (page != "settings" || renderedSettingsCategory == settingsCategory)
        val previousScrollY = (pendingScrollY ?: rootScroll?.scrollY)?.takeIf { sameDestination }
        // The rail is one destination even when its selected category changes.
        val keepRailPosition = renderedPage == "settings" && page == "settings"
        val previousRailScrollY = (pendingRailScrollY ?: settingsRailScroll?.scrollY)
            ?.takeIf { keepRailPosition }
        val restoreRailFocus = keepRailPosition &&
            (pendingRailFocus || settingsRailScroll?.hasFocus() == true)
        settingsRailScroll = null
        homeScreen.clearViews()
        carButtonCard = null
        reconnectBar = null
        settingsCatalog.bindReadiness(null)
        diagnostics.clearExportButton()
        updateAvailableRows.clear()
        bydAdbControls = null
        adbSwitches.clear()
        adbStatus = null
        val compact = isCompactLayout
        val scroll = ScrollView(this).apply { setBackgroundColor(BG); isFillViewport = true; clipToPadding = false }
        rootScroll = scroll
        val content = column()
        scroll.addView(content)
        val header = if (page == "settings") settingsHeader(compact) else standardHeader(compact)
        val root: View = if (page == "settings" && isExpandedSettingsLayout) {
            content.setPadding(0, 0, 0, dp(32))
            settingsCategoryContent(content)
            expandedSettingsShell(header, scroll)
        } else {
            if (compact) content.setPadding(dp(12), dp(6), dp(12), dp(10))
            else content.setPadding(dp(32), dp(24), dp(32), dp(32))
            content.addView(header)
            content.addView(space(if (compact) 4 else 24))
            if (page == "settings") content.addView(reconnectBar(), LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = dp(SETTINGS_BLOCK_GAP_DP)
            })
            when (page) {
                "connection" -> connectionSetup(content)
                "settings" -> settingsCategoryContent(content)
                "about" -> about(content)
                else -> home(content)
            }
            scroll
        }
        setContentView(root)
        renderedPage = page
        renderedSettingsCategory = settingsCategory.takeIf { page == "settings" }
        refreshStatus()
        pendingScrollY = previousScrollY
        // A stopped window still dispatches pre-draw but skips layout, so wait for a real layout;
        // the listener stays on this view and goes away with it.
        previousScrollY?.let { y ->
            scroll.afterLegacyLayout {
                if (rootScroll === scroll) {
                    scroll.scrollTo(0, y)
                    pendingScrollY = null
                }
            }
        }
        val rail = settingsRailScroll
        pendingRailScrollY = previousRailScrollY.takeIf { rail != null }
        pendingRailFocus = restoreRailFocus && rail != null
        rail?.afterLegacyLayout {
            if (settingsRailScroll !== rail) return@afterLegacyLayout
            previousRailScrollY?.let { rail.scrollTo(0, it) }
            val destinations = rail.getChildAt(0) as ViewGroup
            val selected = (0 until destinations.childCount)
                .map(destinations::getChildAt).firstOrNull { it.isSelected }
            if (selected != null) {
                if (restoreRailFocus) selected.requestFocus()
                selected.requestRectangleOnScreen(android.graphics.Rect(0, 0, selected.width, selected.height), true)
            }
            pendingRailScrollY = null
            pendingRailFocus = false
        }
    }

    private fun standardHeader(compact: Boolean): LinearLayout = row().apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(ImageView(this@DiPlayActivity).apply {
            setImageResource(R.drawable.ic_carplay)
            contentDescription = getString(R.string.carplay)
        }, LinearLayout.LayoutParams(if (compact) dp(24) else dp(36), if (compact) dp(24) else dp(36)))
        addView(label(getString(R.string.diplay), if (compact) 18 else 26, TEXT, true).apply {
            setPadding(if (compact) dp(8) else dp(12), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, if (compact) dp(36) else dp(56), 1f))
        if (page != "home" || !compact) {
            addView(button(if (page == "home") getString(R.string.car_home) else getString(R.string.back), false) {
                if (page == "home") startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))
                else navigateBack()
            }, LinearLayout.LayoutParams(if (compact) dp(80) else dp(130), if (compact) dp(36) else dp(56)))
        }
    }

    private fun navigateBack() {
        val returnCategory = connectionSettingsReturnCategory
        when {
            page == "connection" && returnCategory != null -> {
                page = "settings"
                settingsCategory = returnCategory
                connectionSettingsReturnCategory = null
            }
            page == "settings" && !isExpandedSettingsLayout && settingsCategory != SettingsCategory.OVERVIEW -> {
                settingsCategory = SettingsCategory.OVERVIEW
            }
            else -> {
                page = "home"
                connectionSettingsReturnCategory = null
            }
        }
        render()
    }

    internal fun openConnectionSetupFromSettings() {
        connectionSettingsReturnCategory = settingsCategory
        page = "connection"
        render()
    }

    private fun settingsHeader(compact: Boolean): LinearLayout = row().apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(button(getString(R.string.back), false, ::navigateBack),
            LinearLayout.LayoutParams(if (compact) dp(78) else dp(112), if (compact) dp(44) else dp(52)))
        addView(label(getString(R.string.settings), if (compact) 20 else 26, TEXT, true).apply {
            setPadding(dp(12), 0, dp(12), 0)
        }, LinearLayout.LayoutParams(0, if (compact) dp(44) else dp(52), 1f))
        addView(button(getString(R.string.settings_search), false) { showSettingsSearch() },
            LinearLayout.LayoutParams(if (compact) dp(92) else dp(140), if (compact) dp(44) else dp(52)))
    }

    private fun home(content: LinearLayout) = homeScreen.renderInto(content)
    private fun connectionSettings(content: LinearLayout) = buildConnectionPage(content)
    private fun displaySettings(content: LinearLayout) = buildDisplayPage(content)
    internal data class SettingsSearchResult(val title: String, val category: SettingsCategory)
    private fun buildSettingsSearchIndex() = indexSettingsPages()
    private fun searchSettings(index: List<SettingsSearchResult>, query: String) = matchSettingsPages(index, query)
    private fun openSearchResult(result: SettingsSearchResult) = navigateToSearchResult(result)
    internal fun View.afterLegacyLayout(action: () -> Unit) {
        addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
            override fun onLayoutChange(
                v: View?,
                left: Int,
                top: Int,
                right: Int,
                bottom: Int,
                oldLeft: Int,
                oldTop: Int,
                oldRight: Int,
                oldBottom: Int,
            ) {
                removeOnLayoutChangeListener(this)
                action()
            }
        })
    }
    @JvmName("about")
    internal fun about(content: LinearLayout) {
        content.addView(label(getString(R.string.diplay), 40, TEXT, true))
        content.addView(label(getString(R.string.carplay_at_home_in_your_car), 20, MUTED).apply { setPadding(0, dp(8), 0, dp(24)) })
        section(content, "${getString(R.string.about_public_preview_prefix)}${version()}") { card ->
            card.addView(label(getString(R.string.an_independent_carplay_receiver_for_android_head_units_wir), 17, TEXT))
        }
        section(content, getString(R.string.update_section)) { card ->
            toggle(card, getString(R.string.update_auto_check),
                getString(R.string.update_auto_description), updater.autoEnabled()) {
                updater.setAutoEnabled(it)
            }
            card.addView(button(getString(R.string.update_check_now), false) {
                updater.check(manual = true)
            }, matchButton(10, 60))
            updateAvailabilityRow(card)
        }
        section(content, getString(R.string.made_possible_by_open_source)) { card ->
            card.addView(label(getString(R.string.receiver_based_on_xcertplay_licensed_under_gpl_3_0_diplay), 16, MUTED))
        }
    }

    /**
     * Offers a background-checked update as a row rather than a dialog.
     *
     * The automatic check runs a few seconds after the unit boots. Raising its release as a modal
     * there covered the page the driver had just opened and demanded a Cancel tap before anything
     * else could be touched, which is the wrong trade on a car that is starting up. The row says
     * the same thing and waits to be pressed.
     */
    internal fun updateAvailabilityRow(card: LinearLayout) {
        // Somewhere on this page the current availability can be reflected as soon as it changes.
        updater.onReleaseAvailable = { tag -> refreshUpdateAvailability(tag) }
        val tag = updater.availableTag()
        val row = button(updateAvailabilityText(tag), true) { updater.openAvailable() }
        row.visibility = if (tag == null) View.GONE else View.VISIBLE
        card.addView(row, matchButton(12, 56))
        updateAvailableRows += row
    }

    private fun updateAvailabilityText(tag: String?): String =
        getString(R.string.update_available_row, tag.orEmpty())

    private fun refreshUpdateAvailability(tag: String?) {
        updateAvailableRows.forEach { row ->
            if (tag == null) {
                row.visibility = View.GONE
            } else {
                row.text = updateAvailabilityText(tag)
                row.visibility = View.VISIBLE
            }
        }
    }

    @JvmName("renderBydAdbControls")
    internal fun renderBydAdbControls(container: LinearLayout, access: LocalAdb.Access) =
        renderBydAdbControlsInternal(container, access)
    @JvmName("updateAdbSwitches")
    internal fun updateAdbSwitches() = updateAdbSwitchesInternal()
    @JvmName("wirelessLinkControls")
    internal fun wirelessLinkControls(parent: LinearLayout) = wirelessLinkControlsInternal(parent)

    internal fun mediaChannelControl(parent: LinearLayout) {
        val summary: (Int) -> String = {
            getString(R.string.contrib_audio_home_choice_summary, getString(R.string.contrib_audio_home_media_channel_label), channelLabel(it))
        }
        val control = button(summary(AirPlayPersistence.loadMediaAudioChannel(this)), false) {}
        control.setOnClickListener {
            val current = AirPlayPersistence.loadMediaAudioChannel(this)
            showChannelDialog(
                title = getString(R.string.contrib_audio_home_media_channel_label),
                current = current,
                navigation = false,
                onApply = { value -> applyMediaChannel(value, current, control, summary) },
            )
        }
        parent.addView(control, matchButton(12, 60))
    }

    internal fun navigationChannelControl(parent: LinearLayout) {
        val summary: (Int) -> String = {
            getString(R.string.contrib_audio_home_choice_summary, getString(R.string.contrib_audio_home_nav_channel_label), channelLabel(it))
        }
        val control = button(summary(AirPlayPersistence.loadNavigationAudioChannel(this)), false) {}
        control.setOnClickListener {
            val current = AirPlayPersistence.loadNavigationAudioChannel(this)
            showChannelDialog(
                title = getString(R.string.contrib_audio_home_nav_channel_label),
                current = current,
                navigation = true,
                onApply = { value -> applyNavigationChannel(value, current, control, summary) },
            )
        }
        parent.addView(control, matchButton(10, 60))
        parent.addView(label(getString(R.string.contrib_audio_home_nav_channel_note), 14, MUTED).apply {
            setPadding(0, dp(8), 0, dp(18))
        })
    }

    private fun showChannelDialog(title: String, current: Int, navigation: Boolean, onApply: (Int) -> Unit) {
        val preview = AudioChannelPreview { channel ->
            toast(getString(R.string.contrib_audio_home_channel_preview_unavailable, channel))
        }
        val channels = AirPlayPersistence.AUDIO_CHANNELS
        val labels = channels.map(Int::toString).toTypedArray()
        var selection = current.coerceIn(channels.first, channels.last)
        themedAlertDialogBuilder().setTitle(title)
            .setSingleChoiceItems(labels, selection) { _, which ->
                selection = which
                preview.play(which, navigation)
            }
            .setPositiveButton(if (CarPlayBackgroundSession.hasSession()) getString(R.string.apply_and_reconnect) else getString(R.string.save)) { _, _ ->
                onApply(selection)
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .setOnDismissListener { preview.close() }
            .show()
    }

    private fun applyMediaChannel(value: Int, previous: Int, control: Button, summary: (Int) -> String) {
        if (value == previous) return
        AirPlayPersistence.saveMediaAudioChannel(this, value)
        control.text = summary(value)
        if (CarPlayBackgroundSession.hasSession()) connect(AirPlayPersistence.loadWirelessEnabled(this))
    }

    private fun applyNavigationChannel(value: Int, previous: Int, control: Button, summary: (Int) -> String) {
        if (value == previous) return
        AirPlayPersistence.saveNavigationAudioChannel(this, value)
        control.text = summary(value)
        if (CarPlayBackgroundSession.hasSession()) connect(AirPlayPersistence.loadWirelessEnabled(this))
    }

    private fun channelLabel(value: Int): String = value.toString()


    internal fun overlaySliderRow(title: String, values: List<Int>, current: Int, describe: (Int) -> String): OverlaySliderRow =
        OverlaySliderRow(this, title, values, current, describe)

    internal inner class OverlaySliderRow(
        context: android.content.Context,
        title: String,
        private val steps: List<Int>,
        current: Int,
        private val describe: (Int) -> String,
    ) : LinearLayout(context) {
        var onSave: (Int) -> Unit = {}
        val slider: SeekBar

        init {
            orientation = VERTICAL
            val valueView = label(describe(current), 16, ACCENT, true)
            val head = row().apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(12), 0, 0) }
            head.addView(label(title, 16, TEXT, true), LinearLayout.LayoutParams(0, -2, 1f))
            head.addView(valueView)
            addView(head)
            slider = SeekBar(context).apply {
                max = steps.lastIndex
                progress = steps.indexOf(current).coerceIn(steps.indices)
                minimumHeight = dp(44)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                        val value = steps[progress.coerceIn(steps.indices)]
                        valueView.text = describe(value)
                        if (fromUser) onSave(value)
                    }
                    override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                    override fun onStopTrackingTouch(seekBar: SeekBar?) {}
                })
            }
            addView(slider, LinearLayout.LayoutParams(-1, dp(44)))
        }
    }

    internal fun overlayOffsetLabel(percent: Int, negative: String, positive: String, centre: Int): String {
        val delta = percent - centre
        return when {
            delta == 0 -> getString(R.string.marker_centre_default)
            delta < 0 -> "$negative ${-delta} %"
            else -> "$positive $delta %"
        }
    }

    @JvmName("autoApplyPermissions")
    internal fun autoApplyPermissions() = permissions.autoApplyPermissions()
    @JvmName("wheelKeysSettings")
    internal fun wheelKeysSettings(card: LinearLayout) = wheelKeysSettingsInternal(card)
    @JvmName("learnInWindow")
    internal fun learnInWindow(
        role: WheelZoomSettings.Role,
        cancelled: () -> Unit,
        refused: (WheelZoomSettings.Role) -> Unit,
        done: (WheelKey) -> Unit,
    ): Boolean = learnInWindowInternal(role, cancelled, refused, done)

    /** The 0.2.9 Dashboard song setting, shown once: in the BYD navigation card, or under Advanced vehicle data. */
    internal fun clusterSongSwitch(card: LinearLayout) {
        toggle(card, getString(R.string.cluster_song),
            getString(R.string.cluster_song_description),
            BydOutputSettings.clusterSong(this), enabled = !adbSwitchChangePending) {
            BydOutputSettings.setClusterSong(this, it)
            if (it) checkAdbState(mayAsk = true)
            BydNavigationOutputs.clusterSongChanged(it)
        }
        toggle(card, getString(R.string.cluster_song_on_change), getString(R.string.cluster_song_on_change_description),
            BydOutputSettings.clusterSongOnChange(this), enabled = !adbSwitchChangePending) {
            BydOutputSettings.setClusterSongOnChange(this, it)
            BydNavigationOutputs.clusterSongOnChangeChanged()
        }
        toggle(card, getString(R.string.carplay_call_controls_experimental),
            getString(R.string.carplay_call_controls_experimental_description),
            BydOutputSettings.carPlayCallControls(this)) {
            BydOutputSettings.setCarPlayCallControls(this, it)
            if (it && !WheelKeyService.connected()) {
                Thread({
                    val access = WheelKeyService.enableOverAdb(this)
                    if (access != com.shilapi.xcertplay.adb.LocalAdb.Access.READY) {
                        runOnUiThread { toast(getString(R.string.wheel_keys_adb_failed, access.name)) }
                    }
                }, "diplay-call-keys-enable").start()
            }
        }
        toggle(card, getString(R.string.carplay_calls_on_dashboard),
            getString(R.string.carplay_calls_on_dashboard_description),
            BydOutputSettings.carPlayCalls(this), enabled = !adbSwitchChangePending) {
            BydOutputSettings.setCarPlayCalls(this, it)
            if (it) checkAdbState(mayAsk = true)
            BydNavigationOutputs.carPlayCallsChanged(it)
        }
    }

    @JvmName("advancedVehicleData")
    internal fun advancedVehicleData(card: LinearLayout) = advancedVehicleDataInternal(card)
    @JvmName("selectVehicleDataMode")
    internal fun selectVehicleDataMode(legacyMode: Boolean) = selectVehicleDataModeInternal(legacyMode)
    @JvmName("checkAdbState")
    internal fun checkAdbState(mayAsk: Boolean) = checkAdbStateInternal(mayAsk)
    @JvmName("probeVehicleData")
    internal fun probeVehicleData(mayAsk: Boolean) = probeVehicleDataInternal(mayAsk)
    @JvmName("scheduleAutomaticVehicleValidation")
    internal fun scheduleAutomaticVehicleValidation() = scheduleAutomaticVehicleValidationInternal()
    @JvmName("cancelAutomaticVehicleValidationForUserOperation")
    internal fun cancelAutomaticVehicleValidationForUserOperation(
        resumeAfter: Boolean,
    ): BydVehicleCapabilities? = cancelAutomaticVehicleValidationForUserOperationInternal(resumeAfter)
    @JvmName("runPendingAutomaticVehicleValidation")
    internal fun runPendingAutomaticVehicleValidation() = runPendingAutomaticVehicleValidationInternal()
    // The cluster screen is described at connection time, so a running session reconnects over
    // its current link. The position choices need no call: getString(R.string.apply_and_reconnect) already does it.
    internal fun clusterSafeAreaControls(card: LinearLayout) {
        val rect = AirPlayPersistence.loadClusterSafeAreaRect(this)
            ?: DiLink4ClusterDisplay.defaultSafeAreaRect(
                AirPlayPersistence.loadClusterMarkerHorizontalStep(this),
                AirPlayPersistence.loadClusterMarkerVerticalStep(this))
        card.addView(label(getString(R.string.safe_area_mapping_summary,
            rect.width, rect.height, rect.left, rect.top, 1920, 720), 14, MUTED))
        card.addView(actionButton(getString(R.string.cluster_safe_area_edit), false) {
            openClusterSafeAreaEditor()
        }, matchButton(10, 56))
        card.addView(button(getString(R.string.cluster_safe_area_reset), false) {
            AirPlayPersistence.clearClusterSafeAreaRect(this)
            render()
            markReconnectNeeded()
        }, matchButton(10, 56))
        card.addView(label(getString(R.string.cluster_safe_area_hint), 14, MUTED))
    }

    private fun openClusterSafeAreaEditor() {
        clusterSafeAreaDialog?.dismiss()
        val previewOwner = Any()
        val initial = AirPlayPersistence.loadClusterSafeAreaRect(this)
            ?: DiLink4ClusterDisplay.defaultSafeAreaRect(
                AirPlayPersistence.loadClusterMarkerHorizontalStep(this),
                AirPlayPersistence.loadClusterMarkerVerticalStep(this))
        val editor = SafeAreaEditorView(this).apply {
            setBackgroundColor(Color.rgb(35, 39, 45))
            setRect(initial, 1920, 720)
        }
        // A standalone dialog gives the weighted preview an exact available height.
        // AlertDialog's wrap-content custom panel can collapse it to zero.
        val dialog = Dialog(this).apply { requestWindowFeature(Window.FEATURE_NO_TITLE) }
        val panel = column().apply {
            setPadding(dp(16), dp(8), dp(16), dp(8))
            setBackgroundColor(BG)
        }
        panel.addView(label(getString(R.string.cluster_safe_area_edit), 18, TEXT, true))
        panel.addView(label(getString(R.string.cluster_safe_area_live_hint), 14, MUTED))
        panel.addView(ClusterSafeAreaPreviewFrame(this, editor), LinearLayout.LayoutParams(-1, 0, 1f))
        val actions = row()
        actions.addView(button(getString(R.string.cancel), false) { dialog.dismiss() },
            LinearLayout.LayoutParams(0, dp(56), 1f))
        actions.addView(button(getString(if (CarPlayBackgroundSession.hasSession())
            R.string.apply_and_reconnect else R.string.save), true) {
            editor.currentRectForSource()?.let { AirPlayPersistence.saveClusterSafeAreaRect(this, it) }
            dialog.dismiss()
            render()
            reconnectIfRunning()
        }, LinearLayout.LayoutParams(0, dp(56), 1f))
        panel.addView(actions)
        dialog.setContentView(panel, ViewGroup.LayoutParams(-1, -1))
        editor.onRectChanged = { ClusterActivityOutput.updateSafeAreaPreview(previewOwner, it) }
        clusterSafeAreaDialog = dialog
        dialog.setOnDismissListener {
            editor.onRectChanged = null
            ClusterActivityOutput.endSafeAreaPreview(previewOwner)
            if (clusterSafeAreaDialog === dialog) clusterSafeAreaDialog = null
        }
        dialog.show()
        dialog.window?.setLayout((resources.displayMetrics.widthPixels * 0.9f).toInt(),
            (resources.displayMetrics.heightPixels * 0.85f).toInt())
        ClusterActivityOutput.beginSafeAreaPreview(previewOwner, initial, this)
    }

    internal fun reconnectIfRunning() {
        if (CarPlayBackgroundSession.hasSession()) connect(AirPlayPersistence.loadWirelessEnabled(this))
    }

    // Saved without dropping CarPlay; the reconnect bar lets the driver choose when.
    internal fun markReconnectNeeded() {
        CarPlayBackgroundSession.snapshot()?.controller?.let(PendingReconnect::mark)
        refreshReconnectBar()
    }

    /**
     * Human-readable status for the merged Android Auto receiver. While the experimental switch is
     * off the receiver is dormant, so it reads as "Off" rather than the idle state it would report
     * once a session had been torn down.
     */
    internal fun describeAndroidReceiverStatus(state: AutoReceiver.State, detail: String?): String =
        if (!DiPlayPreferences.androidModeEnabled(this)) {
            getString(R.string.aa_receiver_state_off)
        } else {
            when (state) {
                AutoReceiver.State.PROJECTING -> getString(R.string.aa_receiver_state_projecting)
                AutoReceiver.State.STARTING -> getString(R.string.aa_receiver_state_starting)
                AutoReceiver.State.ERROR ->
                    getString(R.string.aa_receiver_state_error) + (detail?.let { " · $it" } ?: "")
                else -> getString(R.string.aa_receiver_state_idle)
            }
        }

    /** Updates the on-screen receiver status line; no-op until the connection card has built it. */
    internal fun updateAndroidReceiverStatus(state: AutoReceiver.State, detail: String?) {
        val view = androidReceiverStatusView ?: return
        view.text = describeAndroidReceiverStatus(state, detail)
        view.setTextColor(
            when {
                !DiPlayPreferences.androidModeEnabled(this) -> MUTED
                state == AutoReceiver.State.PROJECTING -> READY
                state == AutoReceiver.State.STARTING -> WARNING
                state == AutoReceiver.State.ERROR -> Color.rgb(255, 128, 128)
                else -> MUTED
            },
        )
    }

    internal fun refreshReconnectBar() {
        reconnectBar?.visibility =
            if (PendingReconnect.isPending(CarPlayBackgroundSession.snapshot()?.controller)) View.VISIBLE else View.GONE
    }

    internal fun reconnectBar(): View = row().apply {
        gravity = Gravity.CENTER_VERTICAL
        background = rounded(RAIL_SELECTED, RAIL_SELECTED_BORDER)
        setPadding(dp(20), dp(10), dp(12), dp(10))
        addView(label(getString(R.string.settings_reconnect_pending), 16, TEXT), LinearLayout.LayoutParams(0, -2, 1f))
        addView(button(getString(R.string.settings_reconnect_now), true) {
            // No clear(): if connect() stops early (hotspot off, a permission prompt), the change is still pending.
            reconnectIfRunning()
        }, LinearLayout.LayoutParams(-2, dp(52)).apply { marginStart = dp(12) })
        reconnectBar = this
        refreshReconnectBar()
    }


    internal fun textInput(title: String, current: String, secret: Boolean, save: (String) -> Unit) {
        val input = dialogEditText {
            setText(current)
            setSingleLine()
            inputType = if (secret) {
                android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            } else {
                android.text.InputType.TYPE_CLASS_TEXT
            }
        }
        val box = column().apply {
            setPadding(dp(20), dp(8), dp(20), dp(8))
            addView(input)
        }
        themedAlertDialogBuilder().setTitle(title).setView(box)
            .setPositiveButton(getString(R.string.save)) { _, _ -> save(input.text.toString().let { if (secret) it else it.trim() }) }
            .setNegativeButton(getString(R.string.cancel), null).show()
    }

    @JvmName("resolutionSettingControl")
    internal fun resolutionSettingControl(
        parent: LinearLayout,
        titleId: Int,
        hintId: Int,
        range: IntRange,
        default: Int,
        summaryId: Int,
        load: () -> Int,
        reconnects: Boolean = false,
        save: (Int) -> Unit,
    ) = bindResolution(parent, titleId, hintId, range, default, summaryId, load, reconnects, save)

    @JvmName("nightDelaySettingControl")
    internal fun nightDelaySettingControl(
        parent: LinearLayout,
        titleId: Int,
        hintId: Int,
        range: IntRange,
        default: Int,
        summaryId: Int,
        load: () -> Int,
        reconnects: Boolean = false,
        save: (Int) -> Unit,
    ) = bindNightDelay(parent, titleId, hintId, range, default, summaryId, load, reconnects, save)

    @JvmName("ambientLightThresholdControl")
    internal fun ambientLightThresholdControl(parent: LinearLayout) = bindAmbientLightThreshold(parent)
    @JvmName("carButtonControls")
    internal fun carButtonControls(parent: LinearLayout) {
        val custom = AirPlayPersistence.loadCustomAirPlayIconBitmap(this)
        val preview = row().apply { gravity = Gravity.CENTER_VERTICAL }
        preview.addView(ImageView(this).apply {
            setImageBitmap(custom ?: BitmapFactory.decodeResource(resources, R.raw.ic_car_home))
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = rounded(SURFACE, BORDER)
            if (isRealSdkAtLeast(21)) clipToOutline = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(72), dp(72)).apply { marginEnd = dp(16) })
        val text = column()
        text.addView(label(getString(R.string.car_button_icon), 18, TEXT, true))
        text.addView(label(getString(if (custom != null) R.string.car_button_icon_custom else R.string.default_icon), 14, MUTED).apply { setPadding(0, dp(6), 0, 0) })
        preview.addView(text, LinearLayout.LayoutParams(0, -2, 1f))
        parent.addView(preview)
        parent.addView(button(getString(R.string.preset_brand_icons), false) {
            showCarBrandPresetsDialog()
        }, matchButton(16, 60))
        parent.addView(button(getString(R.string.choose_image), false) {
            launchCarButtonImagePicker(
                openDocument = iconDocumentPicker?.let { picker -> { picker.launch(arrayOf("image/*")) } },
                getContent = { iconPicker.launch("image/*") },
                documentPickerIsSystem = documentPickerIsSystem(),
            ).onFailure { toast(getString(R.string.this_head_unit_has_no_image_picker)) }
        }, matchButton(10, 60))
        if (custom != null) parent.addView(button(getString(R.string.default_icon), false) {
            AirPlayPersistence.clearCustomAirPlayIcon(this)
            refreshCarButton()
            carButtonSaved()
        }, matchButton(10, 60))
        val name = AirPlayPersistence.loadOemLabel(this)
        parent.addView(button("${getString(R.string.car_button_name)} · $name", false) {
            textInput(getString(R.string.car_button_name), name, secret = false) {
                AirPlayPersistence.saveOemLabel(this, it)
                refreshCarButton()
                carButtonSaved()
            }
        }, matchButton(10, 60))
        parent.addView(label(getString(R.string.car_button_description), 14, MUTED).apply { setPadding(0, dp(12), 0, 0) })
    }

    private fun showCarBrandPresetsDialog() {
        val presets = CarBrandPresets.ALL
        val items = presets.map { it.displayName(this) }.toTypedArray()
        themedAlertDialogBuilder()
            .setTitle(getString(R.string.car_brand_presets_title))
            .setItems(items) { _, which ->
                val preset = presets[which]
                val bytes = preset.loadBytes(this)
                if (bytes != null) {
                    AirPlayPersistence.saveCustomAirPlayIcon(this, bytes)
                    AirPlayPersistence.saveOemLabel(this, preset.defaultOemName)
                    refreshCarButton()
                    carButtonSaved()
                    toast(
                        getString(R.string.car_brand_icon_applied, preset.displayName(this)) +
                            " (" + getString(R.string.car_button_saved_next_connection) + ")",
                    )
                }
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
    }

    private fun carButtonSaved() {
        markReconnectNeeded()
        if (CarPlayBackgroundSession.hasSession()) toast(getString(R.string.car_button_saved_next_connection))
    }

    // Rebuilds only this card: render() would scroll the page back to the top.
    private fun refreshCarButton() {
        val card = carButtonCard ?: return
        card.removeViews(1, card.childCount - 1)
        carButtonControls(card)
        normalizeSpacing(card)
    }

    @JvmName("connect")
    internal fun connect(wireless: Boolean) {
        startupHotspotCancelled = true
        if (wireless && pendingCarHotspotSetup) { toast(getString(R.string.save_your_hotspot_details_in_connection_setup_first)); page = "connection"; render(); return }
        if (setupError != null) { toast(setupError!!); return }
        if (wireless && AirPlayPersistence.loadWirelessHotspotMode(this) == WirelessHotspotMode.MANUAL &&
            hotspotError(storedSsid(), storedPassword()) != null) {
            pendingCarHotspotSetup = true
            page = "connection"
            render()
            toast(getString(R.string.save_the_name_and_password_from_the_car_s_hotspot_settings))
            return
        }
        // OEM Android 8 head units can report hotspot state=false even while SoftAP is active.
        // Always let the runtime probe the real hotspot interface instead of blocking here.
        if (wireless && DiPlayPreferences.phoneAddress(this) == null) {
            pendingWireless = true; choosePhone(); return
        }
        if (permissions.requestNotifications(wireless)) return
        val open = {
            AirPlayPersistence.saveWirelessEnabled(this, wireless)
            openProjection()
        }
        if (CarPlayBackgroundSession.hasSession()) CarPlayBackgroundSession.stop { runOnUiThread { open() } }
        else open()
    }
    internal fun openProjection() {
        startActivity(Intent(this, CarPlayHostActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
    }
    data class DiscoveredBluetoothDevice(
        val address: String,
        val name: String,
        val isConnected: Boolean,
    )

    internal val bluetoothExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()


    private fun refreshStatus() = homeScreen.refreshStatus()
    internal fun authorizeClusterRouting() {
        val app = applicationContext
        Thread({
            val result = runCatching {
                com.shilapi.xcertplay.adb.LocalAdb(com.shilapi.xcertplay.adb.AdbKeys.load(app)).use {
                    it.connect(mayAsk = true)
                }
            }.getOrNull()
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    toast(if (result == com.shilapi.xcertplay.adb.LocalAdb.Access.READY)
                        getString(R.string.adb_access_ready) else getString(R.string.adb_not_approved))
                    if (result == com.shilapi.xcertplay.adb.LocalAdb.Access.READY) ClusterActivityOutput.retry()
                }
            }
        }, "adb-cluster-authorize").start()
    }

    @JvmName("chooseReportDestination")
    internal fun chooseReportDestination() = diagnostics.chooseReportDestination()
    internal fun openSystem(intent: Intent) { runCatching { startActivity(intent) }.onFailure { toast(getString(R.string.open_this_setting_from_your_car_s_settings_app)) } }
    internal fun toast(message: String) { Toast.makeText(this, message, Toast.LENGTH_LONG).show() }

    private fun playTestTone(streamType: Int) {
        toneStop?.let { handler.removeCallbacks(it) }
        toneStop = null
        testToneTrack?.let { runCatching { it.stop(); it.release() } }
        testToneTrack = null
        var candidate: AudioTrack? = null
        val track = try {
            val pcm = assets.open("navigation_test.pcm").use { it.readBytes() }
            AudioTrack(streamType, 44100, AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT, pcm.size, AudioTrack.MODE_STREAM).also {
                candidate = it
                check(it.state == AudioTrack.STATE_INITIALIZED)
                check(it.write(pcm, 0, pcm.size) == pcm.size)
                it.play()
            }
        } catch (error: Exception) {
            val state = candidate?.state ?: AudioTrack.STATE_UNINITIALIZED
            candidate?.let { runCatching { it.release() } }
            Log.w("DiPlay", "playTestTone streamType=$streamType unavailable", error)
            toast(getString(R.string.audio_stream_unavailable, streamType, state.toString()))
            return
        }
        Log.i("DiPlay", "playTestTone streamType=$streamType state=${track.state} playState=${track.playState}")
        testToneTrack = track
        val stop = Runnable {
            track.stop()
            track.release()
            if (testToneTrack === track) testToneTrack = null
            toneStop = null
        }
        toneStop = stop
        handler.postDelayed(stop, 4500)
    }

    private val channelButtons = mutableListOf<Button>()

    private fun paintChannel(index: Int, selected: Boolean) {
        val target = channelButtons.getOrNull(index) ?: return
        target.isSelected = selected
        target.setTextColor(if (selected) BG else TEXT)
        target.background = compatibleRipple(
            ColorStateList.valueOf(RIPPLE),
            rounded(if (selected) ACCENT else SURFACE, if (selected) ACCENT else BORDER),
            null
        )
    }

    private fun channelSelector(): ViewGroup {
        channelButtons.clear()
        val grid = GridLayout(this).apply {
            columnCount = 7
            rowCount = 3
            setPadding(0, dp(8), 0, dp(8))
        }
        for (i in 0..20) {
            val btn = Button(this).apply {
                text = i.toString()
                isAllCaps = false
                textSize = 16f
                minHeight = dp(48)
                if (isRealSdkAtLeast(Build.VERSION_CODES.LOLLIPOP)) stateListAnimator = null
                setOnClickListener {
                    val previous = navigationStreamType
                    navigationStreamType = i
                    AirPlayPersistence.saveNavigationStreamType(this@DiPlayActivity, i)
                    if (previous != i) {
                        paintChannel(previous, false)
                        paintChannel(i, true)
                    }
                    playTestTone(i)
                }
            }
            val params = GridLayout.LayoutParams().apply {
                width = 0
                height = dp(48)
                width = (resources.displayMetrics.widthPixels - dp(80)) / 7
                setMargins(dp(4), dp(4), dp(4), dp(4))
            }
            grid.addView(btn, params)
            channelButtons.add(btn)
            paintChannel(i, i == navigationStreamType)
        }
        return grid
    }
    internal fun version() = packageManager.getPackageInfo(packageName, 0).versionName ?: "0.1.0-beta.1"
    internal fun languageSettings(content: LinearLayout) {
        filteredSection(content, SettingsSection.LANGUAGE,
            getString(R.string.language_section_title), R.drawable.ic_dp_language) { card ->
            card.addView(label(getString(R.string.language_hint), 14, MUTED))
            val current = AppLocale.preference(this)
            val languageButton = button("${getString(R.string.language_app_language)} · ${AppLocale.displayName(this, current)}", false) { }
            languageButton.setOnClickListener { AppLocale.showPicker(this) }
            card.addView(languageButton, matchButton(12, 60))
        }
    }

    internal fun section(parent: LinearLayout, title: String, icon: Int? = null, build: (LinearLayout) -> Unit) {
        settingsCatalog.searchIndexSink?.add(title)
        val card = card()
        val heading = row().apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, 0, 0, dp(16)) }
        if (icon != null) heading.addView(ImageView(this).apply {
            setImageDrawable(AppCompatResources.getDrawable(this@DiPlayActivity, icon)?.let {
                DrawableCompat.wrap(it.mutate()).apply { DrawableCompat.setTint(this, ACCENT) }
            })
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginEnd = dp(12) })
        heading.addView(label(title, 22, TEXT, true), LinearLayout.LayoutParams(0, -2, 1f))
        card.addView(heading)
        build(card)
        if (page == "settings") normalizeSpacing(card)
        parent.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(18) })
    }
    @JvmName("audioFocusControls")
    internal fun audioFocusControls(parent: LinearLayout) {
        val enabled = AirPlayPersistence.loadAudioFocusEnabled(this)
        val dependent = column().apply { visibility = if (enabled) View.VISIBLE else View.GONE }
        toggle(parent, getString(R.string.contrib_audio_home_toggle_audio_focus),
            getString(R.string.contrib_audio_home_toggle_audio_focus_desc), enabled) {
            AirPlayPersistence.saveAudioFocusEnabled(this, it)
            markReconnectNeeded()
            dependent.visibility = if (it) View.VISIBLE else View.GONE
        }
        toggle(dependent, getString(R.string.audio_focus_auto_yield), getString(R.string.audio_focus_auto_yield_desc),
            AirPlayPersistence.loadAudioFocusAutoYield(this)) {
            AirPlayPersistence.saveAudioFocusAutoYield(this, it)
        }
        toggle(dependent, getString(R.string.settings_media_focus_exclusive),
            getString(R.string.settings_media_focus_exclusive_description),
            AirPlayPersistence.loadMediaFocusExclusive(this)) {
            AirPlayPersistence.saveMediaFocusExclusive(this, it)
            markReconnectNeeded()
        }
        parent.addView(dependent)
    }

    // Routing changes affect the live cluster surface as soon as the host resumes.
    // Ask before saving them instead of promising to defer only part of the change.
    internal fun reconnectingToggle(parent: LinearLayout, title: String, description: String,
        value: Boolean, save: (Boolean) -> Unit) {
        toggle(parent, title, description, value) { selected ->
            if (!CarPlayBackgroundSession.hasSession()) {
                save(selected)
            } else {
                themedAlertDialogBuilder().setTitle(title).setMessage(description)
                    .setPositiveButton(R.string.apply_and_reconnect) { _, _ ->
                        save(selected)
                        reconnectIfRunning()
                    }
                    .setNegativeButton(R.string.cancel) { _, _ -> render() }
                    .setOnCancelListener { render() }
                    .show()
            }
        }
    }

    internal fun toggle(parent: LinearLayout, title: String, description: String, value: Boolean, enabled: Boolean = true, save: (Boolean) -> Unit): Switch {
        settingsCatalog.searchIndexSink?.add(title)
        val result = SettingsWidgets.createSwitchRow(
            context = this,
            label = title,
            description = description,
            checked = value,
            theme = appTheme,
            contentDescription = title,
            enabled = enabled,
            onChanged = save,
        )
        parent.addView(result.rowView)
        return result.switch
    }
    // [announcesReconnect] labels a choice whose [save] reconnects by itself.
    internal fun choice(parent: LinearLayout, title: String, options: List<String>, current: Int, reconnects: Boolean = true,
        announcesReconnect: Boolean = reconnects, enabled: Boolean = true, save: (Int) -> Unit) {
        var selection = current
        val button = button("$title · ${options[selection]}", false) {}.apply { isEnabled = enabled }
        button.setOnClickListener {
            var pendingSelection = selection
            themedAlertDialogBuilder().setTitle(title)
                .setSingleChoiceItems(options.toTypedArray(), selection) { _, index -> pendingSelection = index }
                .setPositiveButton(getString(if (announcesReconnect && CarPlayBackgroundSession.hasSession()) R.string.apply_and_reconnect else R.string.save)) { _, _ ->
                    if (pendingSelection != selection) {
                        selection = pendingSelection
                        save(selection)
                        button.text = "$title · ${options[selection]}"
                        if (reconnects && CarPlayBackgroundSession.hasSession()) {
                            connect(AirPlayPersistence.loadWirelessEnabled(this))
                        }
                    }
                }.setNegativeButton(getString(R.string.cancel), null).show()
        }
        parent.addView(button, matchButton(0, 60)); parent.addView(space(12))
    }
    internal fun card() = column().apply { background = rounded(SURFACE, BORDER); setPadding(dp(24), dp(24), dp(24), dp(24)) }
    internal fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; layoutParams = LinearLayout.LayoutParams(-1, -2) }
    internal fun row() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; layoutParams = LinearLayout.LayoutParams(-1, -2) }
    internal fun label(value: String, size: Int, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = value; textSize = size.toFloat(); setTextColor(color); gravity = Gravity.CENTER_VERTICAL
        typeface = if (bold) Typeface.create("sans-serif-medium", Typeface.NORMAL) else Typeface.create("sans-serif", Typeface.NORMAL)
        setLineSpacing(dp(3).toFloat(), 1f)
    }
    // Keep the head unit's Holo/Material button metrics. Only supply missing support
    // attributes for AppCompatButton, without restyling dialogs or the rest of the activity.
    private val settingButtonContext by lazy {
        val buttonTheme = resources.newTheme().apply {
            setTo(this@DiPlayActivity.theme)
            applyStyle(androidx.appcompat.R.style.Theme_AppCompat_NoActionBar, false)
        }
        androidx.appcompat.view.ContextThemeWrapper(this, buttonTheme)
    }

    internal fun button(title: String, primary: Boolean, click: () -> Unit) = SettingButton(settingButtonContext).apply {
        isAllCaps = false; textSize = 18f; setTextColor(if (primary) BG else TEXT)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        background = compatibleRipple(ColorStateList.valueOf(RIPPLE), rounded(if (primary) ACCENT else BUTTON, if (primary) ACCENT else BORDER), null)
        setPadding(dp(16), 0, dp(16), 0); minHeight = dp(56)
        if (isRealSdkAtLeast(21)) stateListAnimator = null
        compoundDrawablePadding = dp(12)
        if (isRealSdkAtLeast(Build.VERSION_CODES.M)) foreground = focusRing()
        text = title
        settingsCatalog.searchIndexSink?.add(title.substringBefore(VALUE_SEPARATOR))
        setOnClickListener { click() }
    }

    // For an action whose label happens to contain the separator, such as "Turn on … · ADB".
    internal fun actionButton(title: String, primary: Boolean, click: () -> Unit) =
        button(title, primary, click).apply { action = true; text = title }

    /**
     * Text in the "Title · Value" form opens a choice, so it reads as a setting row:
     * start-aligned, muted value, chevron. Any other text stays a centred action button.
     * The plain text is unchanged, so callers and tests keep matching "Title · Value".
     */
    // Inner so the row reads the activity's resolved theme (MUTED/ACCENT) at setText time.
    internal inner class SettingButton(context: android.content.Context) :
        androidx.appcompat.widget.AppCompatButton(context, null, android.R.attr.buttonStyle) {
        var action = false

        override fun setText(text: CharSequence?, type: BufferType?) {
            val split = if (action) -1 else text?.indexOf(VALUE_SEPARATOR) ?: -1
            if (text == null || split <= 0) {
                super.setText(text, type)
                gravity = Gravity.CENTER
                setCompoundDrawablesRelative(null, null, null, null)
                return
            }
            val valueColor = if (currentTextColor == BG) Color.argb(200, 255, 255, 255) else MUTED
            val styled = android.text.SpannableString(text).apply {
                setSpan(android.text.style.ForegroundColorSpan(valueColor), split, text.length,
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            super.setText(styled, BufferType.SPANNABLE)
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            val chevron = androidx.appcompat.content.res.AppCompatResources.getDrawable(context, R.drawable.ic_dp_chevron)?.mutate()?.apply {
                val tintColor = if (currentTextColor == BG) BG else ACCENT
                androidx.core.graphics.drawable.DrawableCompat.setTint(this, tintColor)
            }
            setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, chevron, null)
        }
    }
    // Remote and D-pad users need to see where they are; touch mode never shows it.
    internal fun focusRing(radiusDp: Int = 20) = android.graphics.drawable.StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply {
            setColor(Color.TRANSPARENT); cornerRadius = dp(radiusDp).toFloat(); setStroke(dp(3), ACCENT)
        })
    }

    internal fun rounded(color: Int, stroke: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(20).toFloat(); setStroke(dp(1), stroke) }
    internal fun matchButton(top: Int = 0, height: Int = 68) = LinearLayout.LayoutParams(-1, dp(height)).apply { topMargin = dp(top) }
    internal fun space(height: Int) = View(this).apply { layoutParams = LinearLayout.LayoutParams(1, dp(height)); tag = SPACER }

    /**
     * One vertical rhythm for every card, whatever margins each control builder chose:
     * buttons are one height with one gap, a note under a button closes its group with a larger gap,
     * and the last item adds nothing to the card's own padding.
     */
    internal fun normalizeSpacing(container: LinearLayout, isCard: Boolean = true) {
        if (container.orientation != LinearLayout.VERTICAL) return
        for (i in container.childCount - 1 downTo 0) {
            if (container.getChildAt(i).tag == SPACER) container.removeViewAt(i)
        }
        fun isNote(view: View?) = view is TextView && view !is Button
        fun isToggleRow(view: View?) = view is LinearLayout && view.orientation == LinearLayout.HORIZONTAL &&
            (0 until view.childCount).any { view.getChildAt(it) is Switch }
        fun isControl(view: View?) = view is Button || isToggleRow(view)
        var previous: View? = null
        var last: View? = null
        var noteFollowsButton = false
        for (i in 0 until container.childCount) {
            val child = container.getChildAt(i)
            val next = container.getChildAt(i + 1)
            val lp = child.layoutParams as? LinearLayout.LayoutParams ?: continue
            when {
                child is Button -> {
                    lp.height = dp(CONTROL_HEIGHT_DP); lp.topMargin = 0
                    lp.bottomMargin = dp(if (isNote(next)) NOTE_ATTACH_GAP_DP else CONTROL_GAP_DP)
                }
                // Toggle rows carried their own vertical padding, which doubled the gap after a button.
                isToggleRow(child) -> {
                    child.setPadding(child.paddingLeft, 0, child.paddingRight, 0)
                    lp.topMargin = 0
                    lp.bottomMargin = dp(if (isNote(next)) NOTE_ATTACH_GAP_DP else CONTROL_GAP_DP)
                }
                child is TextView -> {
                    if (!isNote(previous)) noteFollowsButton = isControl(previous)
                    child.setPadding(child.paddingLeft, 0, child.paddingRight, 0)
                    lp.topMargin = 0
                    // Lines of one note stay together; the gap after the last line closes the group.
                    lp.bottomMargin = dp(when {
                        isNote(next) -> NOTE_LINE_GAP_DP
                        noteFollowsButton -> GROUP_GAP_DP
                        else -> CONTROL_GAP_DP
                    })
                }
                child is LinearLayout && child.orientation == LinearLayout.VERTICAL -> {
                    normalizeSpacing(child, isCard = false)
                    lp.topMargin = 0; lp.bottomMargin = 0
                }
                // Any other row (an icon preview, a status line) gets the same gap; the card heading keeps its padding.
                i > 0 || !isCard -> { lp.topMargin = 0; lp.bottomMargin = dp(CONTROL_GAP_DP) }
            }
            child.layoutParams = lp
            if (child.visibility != View.GONE) last = child
            previous = child
        }
        // A nested group keeps its trailing gap so it does not touch the control after it.
        if (isCard && !(last is LinearLayout && last.orientation == LinearLayout.VERTICAL)) {
            (last?.layoutParams as? LinearLayout.LayoutParams)?.let { it.bottomMargin = 0; last.layoutParams = it }
        }
    }
    // Rounded, not truncated: below 160 dpi dp(1) became 0 and every border vanished.
    internal fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
    companion object {
        internal fun isLauncherIntent(intent: Intent): Boolean =
            intent.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_LAUNCHER) &&
                !intent.hasExtra("page")

        internal const val BYD_VEHICLE_TAG = "DiPlay-BYD13"
        internal const val VEHICLE_VALIDATION_RETRY_MILLIS = 500L
        /** Issue #172: 开机自启动热点失败后的补试等待时长（等系统网络服务就绪）。 */
        internal const val HOTSPOT_BOOT_RETRY_DELAY_MILLIS = 60_000L
        internal const val ADB_KEY_SAVE_WAIT_MILLIS = 500L
        internal const val RIPPLE = 0x336F9FD9
        internal const val VALUE_SEPARATOR = " · "
        private const val SPACER = "spacer"
        private const val CONTROL_HEIGHT_DP = 60
        private const val CONTROL_GAP_DP = 12
        private const val GROUP_GAP_DP = 20
        private const val NOTE_LINE_GAP_DP = 4
        private const val NOTE_ATTACH_GAP_DP = 6
        internal const val SETTINGS_BLOCK_GAP_DP = 18
    }
}
