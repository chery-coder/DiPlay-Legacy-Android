package com.shilapi.xcertplay

import android.content.Context
import android.graphics.BitmapFactory
import android.hardware.usb.UsbManager
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.util.Log
import com.shilapi.xcertplay.airplay.AirPlayConfig
import com.shilapi.xcertplay.airplay.AirPlayDisplayConfig
import com.shilapi.xcertplay.airplay.AirPlayDisplaySettings
import com.shilapi.xcertplay.airplay.AirPlayIcon
import com.shilapi.xcertplay.airplay.AirPlayPhysicalSizeMm
import com.shilapi.xcertplay.airplay.AirPlaySafeArea
import com.shilapi.xcertplay.airplay.CarPlayDisplayScale
import com.shilapi.xcertplay.airplay.CarPlayMediaEngine
import com.shilapi.xcertplay.airplay.CarPlayUiScale
import com.shilapi.xcertplay.airplay.MediaRouteArbiter
import com.shilapi.xcertplay.compat.isRealSdkAtLeast
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.hud.BydOutputSettings
import com.shilapi.xcertplay.media.AndroidMediaSink
import com.shilapi.xcertplay.orchestration.CarPlayRuntimeConfig
import com.shilapi.xcertplay.orchestration.CarPlayTransport
import com.shilapi.xcertplay.orchestration.MfiTarget
import com.shilapi.xcertplay.transport.Iap2IdentificationConfig
import com.shilapi.xcertplay.transport.UsbDeviceId

internal data class CanvasSupport(val supported: Boolean, val reason: String, val details: String)

// CH341 USB\VID_1A86&PID_5512&REV_0304 is the deployment-supplied bridge identity.
internal fun CarPlayHostActivity.createRuntimeConfigInternal(): CarPlayRuntimeConfig = CarPlayRuntimeConfig(
    mfiTarget = mfiTarget,
    ch341Devices = if (mfiTarget == MfiTarget.USB_CH341) {
        listOf(UsbDeviceId(0x1a86, 0x5512))
    } else {
        emptyList()
    },
    // The CP latches its I2C address from the RST level at its own power-up, so the host must
    // not pulse RST before discovery. Driving D0 re-latches the part onto the alternate
    // address (0x10), where the accessory certificate is not readable. Leave RST at its
    // hardware pull (VCC -> 0x11) and let the scanner find the part with its certificate.
    // Set this back to 0 to restore the D0 pulse.
    ch341MfiResetGpio = null,
    linuxI2cPath = if (mfiTarget == MfiTarget.I2C) mfiI2cPath.trim() else null,
    remoteMfiServer = remoteMfiServer.trim().takeIf { it.isNotEmpty() },
    remoteMfiToken = remoteMfiToken.takeIf { it.isNotEmpty() },
    identification = Iap2IdentificationConfig(
        name = "DiPlay",
        modelIdentifier = normalizedModel(),
        manufacturer = normalizedManufacturer(),
        serialNumber = "DIPLAY-" + DiPlayBootstrap.deviceId(airPlayIdentity).replace(":", ""),
        firmwareVersion = "0.1.0",
        hardwareVersion = "1.0",
        carPlayUsbInterfaceNumber = 3,
        locationInformationEnabled = locationReportingEnabled,
        vehicleStatusEnabled = BydOutputSettings.batteryToIphoneActive(this),
        chargingConnectors = BydOutputSettings.chargingConnectors(this),
        vehicleSpeedEnabled = locationReportingEnabled && BydOutputSettings.wheelSpeedToIphoneActive(this),
    ),
    label = "DiPlay",
    hostName = "diplay-" + DiPlayBootstrap.deviceId(airPlayIdentity).replace(":", "").lowercase(),
    hostMac = DiPlayBootstrap.deviceId(airPlayIdentity).split(":").map { it.toInt(16).toByte() }.toByteArray(),
    wirelessBluetoothDeviceAddress = DiPlayPreferences.phoneAddress(this),
    wirelessCandidateAddresses = DiPlayPreferences.knownPhones(this).map { it.address },
    transport = if (wirelessEnabled) CarPlayTransport.WIRELESS else CarPlayTransport.WIRED,
    wirelessHotspotMode = wirelessHotspotMode,
    wifiP2pPreferredChannel = AirPlayPersistence.loadWifiP2pPreferredChannel(this),
    manualHotspotSsid = manualHotspotSsid,
    manualHotspotPassphrase = manualHotspotPassphrase,
    manualHotspotBand = manualHotspotBand,
    manualHotspotChannel = manualHotspotChannel,
    manualHotspotSecurity = manualHotspotSecurity,
    manualHotspotInterface = manualHotspotInterface,
    existingWifiSsid = existingWifiSsid,
    existingWifiPassphrase = existingWifiPassphrase,
    hostapdSsid = hostapdSsid,
    hostapdPassphrase = hostapdPassphrase,
    hostapdChannel = hostapdChannel,
    hostapdAppleVendorIe = hostapdAppleVendorIe,
    skipHostapdRadioReload = skipHostapdRadioReload,
    carplayAutoDisconnectBt = carplayAutoDisconnectBt,
    keepUsbBtStandbyAfterHandoff = keepUsbBtStandbyAfterHandoff,
    locationReportingEnabled = locationReportingEnabled,
    directUsbfsMode = AirPlayPersistence.loadDirectUsbfsMode(this),
)

internal fun CarPlayHostActivity.largerCanvasSupport(display: AirPlayDisplayConfig): CanvasSupport =
    if (maxOf(display.widthPixels, display.heightPixels) > 3840 || minOf(display.widthPixels, display.heightPixels) > 2160) {
        CanvasSupport(false, "canvas_4k_limit", "Decoder capability check skipped: canvas exceeds enlargement limit")
    } else decoderCanvasSupport(display)

internal fun CarPlayHostActivity.decoderCanvasSupport(display: AirPlayDisplayConfig): CanvasSupport = try {
    if (!isRealSdkAtLeast(21)) {
        CanvasSupport(false, "legacy_decoder_capabilities", "Keep the native screen canvas on Android 4.4")
    } else {
        DecoderCapabilityApi21.probe(display, hevcEnabled, hevcSoftwareDecoderEnabled)
    }
} catch (error: Exception) {
    CanvasSupport(
        false,
        "capability_query_${error.javaClass.simpleName}",
        "Decoder capability query failed error=${error.javaClass.simpleName}",
    )
}

internal fun CarPlayHostActivity.createAirPlayConfigInternal(size: CarPlayHostActivity.DisplaySize): AirPlayConfig {
    // The home settings page can change the name while this host stays alive.
    if (!menuOpen) oemLabel = AirPlayPersistence.loadOemLabel(this)
    val safeWidth = (size.width / 2 * 2).coerceAtLeast(2)
    val safeHeight = (size.height / 2 * 2).coerceAtLeast(2)
    val alignedSize = CarPlayHostActivity.DisplaySize(safeWidth, safeHeight)
    val physical = resolvePhysicalSize(alignedSize)
    val knobPrimary = AndroidTvInputMode.shouldUseKnobAsPrimaryInput(this)
    val baseDisplay = AirPlayDisplayConfig(
        widthPixels = alignedSize.width,
        heightPixels = alignedSize.height,
        widthPhysicalMm = physical.widthMm,
        heightPhysicalMm = physical.heightMm,
        fps = fps,
        // Tell CarPlay to use its native knob/focus model on Android TV and other non-touch
        // hosts. Touch-capable head units remain touchscreen-primary.
        primaryInputDevice = if (knobPrimary) 3 else 1,
    )
    appendLog(
        "CarPlay primary input=${if (knobPrimary) "knob" else "touch"} " +
            "tv=${AndroidTvInputMode.isTelevision(this)} " +
            "touchscreen=${resources.configuration.touchscreen} " +
            "touchDevice=${AndroidTvInputMode.hasTouchscreenInputDevice()}",
    )
    val requestedResolutionPercent = displayScalePercent
    val requestedResolutionDisplay = CarPlayDisplayScale.applyPercent(baseDisplay, requestedResolutionPercent)
    var resolutionDisplay = requestedResolutionDisplay
    val requestedPercent = uiScalePercent
    var scaledDisplay = CarPlayUiScale.apply(resolutionDisplay, uiScalePercent)
    val candidate = scaledDisplay
    var support = when {
        uiScalePercent < CarPlayUiScale.DEFAULT && scaledDisplay === resolutionDisplay ->
            CanvasSupport(false, "canvas_4k_limit", "Decoder capability check skipped: canvas exceeds enlargement limit")
        uiScalePercent < CarPlayUiScale.DEFAULT || scaledDisplay.widthPixels > baseDisplay.widthPixels ||
            scaledDisplay.heightPixels > baseDisplay.heightPixels -> largerCanvasSupport(scaledDisplay)
        else -> CanvasSupport(true, "not_enlarging", "Decoder capability enlargement check not required")
    }
    var smallerUiFallback = false
    var resolutionFallback = false
    if (!support.supported && uiScalePercent < CarPlayUiScale.DEFAULT) {
        val failedCanvas = support
        smallerUiFallback = true
        uiScalePercent = CarPlayUiScale.DEFAULT
        AirPlayPersistence.saveUiScalePercent(this, uiScalePercent)
        scaledDisplay = resolutionDisplay
        appendLog("Larger CarPlay canvas unavailable reason=${failedCanvas.reason}; using Default icon and text size")
        // Removing the smaller-controls enlargement may leave a separately enlarged resolution.
        if (displayScalePercent > 100) {
            val resolutionSupport = largerCanvasSupport(scaledDisplay)
            support = resolutionSupport.copy(
                reason = if (resolutionSupport.supported) failedCanvas.reason else resolutionSupport.reason,
                details = "${failedCanvas.details}\n${resolutionSupport.details}",
            )
        }
    }
    if (!support.supported && displayScalePercent > 100) {
        resolutionFallback = true
        displayScalePercent = 100
        displayScaleTenths = CarPlayDisplayScale.DEFAULT_TENTHS
        AirPlayPersistence.saveDisplayScalePercent(this, displayScalePercent)
        AirPlayPersistence.saveDisplayScaleTenths(this, displayScaleTenths)
        resolutionDisplay = baseDisplay
        scaledDisplay = CarPlayUiScale.apply(resolutionDisplay, uiScalePercent)
        appendLog("Enlarged CarPlay resolution unavailable reason=${support.reason}; using 100%")
    }
    if (smallerUiFallback || resolutionFallback) {
        runOnUiThread {
            android.widget.Toast.makeText(
                this,
                getString(
                    if (resolutionFallback) R.string.resolution_canvas_unsupported
                    else R.string.this_head_unit_cannot_use_the_smaller_size_at_this_resolut,
                ),
                android.widget.Toast.LENGTH_LONG,
            ).show()
        }
    }
    appendLog("CarPlay size=${CarPlayUiScale.label(uiScalePercent)} canvas=${scaledDisplay.widthPixels}x${scaledDisplay.heightPixels}")
    val forceSquareCorners = AirPlayPersistence.loadForceSquareCorners(this)
    val display = scaledDisplay.copy(
        safeArea = if (forceSquareCorners) null else AirPlaySafeArea.applyCustomInsets(
            base = AirPlaySafeArea.toInsets(
                mapping = AirPlayPersistence.loadSafeAreaRect(this, size.width, size.height),
                activityWidthPixels = size.width,
                activityHeightPixels = size.height,
                displayWidthPixels = scaledDisplay.widthPixels,
                displayHeightPixels = scaledDisplay.heightPixels,
            ),
            custom = AirPlayPersistence.loadCustomSafeAreaInsets(this),
            displayWidthPixels = scaledDisplay.widthPixels,
            displayHeightPixels = scaledDisplay.heightPixels,
        ),
        safeAreaDrawOutside = if (forceSquareCorners) null else safeAreaDrawOutside,
        forceSquareCorners = forceSquareCorners,
    )
    // A fixed dock, split-screen support or a turning screen declares several areas the car switches
    // between live. A session that starts in split screen sizes its canvas to that window, so it keeps
    // the plain canvas and one area for it.
    val inSplitScreen = isMultiWindowActive()
    val dock = CarPlayDock.load(this).also { sessionDock = it }
    // The whole screen and CarPlay's full window in each orientation: the system bars take their
    // place in both, so a remembered split window is sized against the window of its orientation.
    val screen = android.util.DisplayMetrics().also { windowManager.defaultDisplay.getRealMetrics(it) }
    val screenLong = maxOf(screen.widthPixels, screen.heightPixels)
    val screenShort = minOf(screen.widthPixels, screen.heightPixels)
    val (landscapeWindow, portraitWindow) = CarPlayRotation.turnedWindows(
        size.width, size.height, screen.widthPixels, screen.heightPixels,
    )
    // Before DiPlay has seen a split window, expect one from the screen, its bars and Android's divider.
    val statusBar = systemDimension("status_bar_height")
    val navigationBar = systemDimension("navigation_bar_height")
    val divider = (systemDimension("docked_stack_divider_thickness") -
        2 * systemDimension("docked_stack_divider_insets")).coerceAtLeast(0)
    val splitWindow: (Boolean) -> Pair<Float, Float>? = { portrait ->
        if (SplitScreenSettings.enabled(this) && !inSplitScreen) {
            val window = if (portrait) portraitWindow else landscapeWindow
            val expected = SplitScreenSettings.expectedWindow(
                portrait, screenLong, screenShort, statusBar, navigationBar, divider,
            )
            SplitScreenSettings.ofWindow(
                SplitScreenSettings.window(this, portrait, expected),
                if (portrait) screenShort else screenLong,
                if (portrait) screenLong else screenShort,
                window.first,
                window.second,
            )
        } else null
    }
    val longPixels = maxOf(display.widthPixels, display.heightPixels)
    val square = if (CarPlayRotation.enabled(this) && !inSplitScreen) {
        CarPlayRotation.squareSide(longPixels, CarPlayRotation.picture(this), hevcEnabled, hevcSoftwareDecoderEnabled)
    } else null
    val canvas = if (square == null) display else {
        // The square keeps the plain canvas's pixel density, so CarPlay's scale (and "CarPlay size")
        // stays the same in both orientations; it has no room for the custom safe area.
        val longMm = if (display.widthPixels >= display.heightPixels) display.widthPhysicalMm else display.heightPhysicalMm
        val squareMm = longMm?.let { (it.toLong() * square / longPixels).toInt() }
        display.copy(
            widthPixels = square, heightPixels = square, widthPhysicalMm = squareMm,
            heightPhysicalMm = squareMm, viewArea = null, safeArea = null,
        )
    }
    val viewAreas = if (square == null) {
        CarPlayViewAreas.build(
            display.widthPixels,
            display.heightPixels,
            listOf(
                CarPlayViewAreas.Screen(display.widthPixels, display.heightPixels, portrait = display.heightPixels > display.widthPixels),
            ),
            dock,
            splitWindow,
            startPortrait = display.heightPixels > display.widthPixels,
            sidePanel = SidePanelSettings.enabled(this),
            rightHandDrive = rightHandDrive,
        )
    } else {
        val (landscape, portrait) = CarPlayRotation.turningAreas(
            square, size.width, size.height, screen.widthPixels, screen.heightPixels,
        )
        CarPlayViewAreas.build(
            square,
            square,
            listOf(
                CarPlayViewAreas.Screen(landscape.first, landscape.second, portrait = false),
                CarPlayViewAreas.Screen(portrait.first, portrait.second, portrait = true),
            ),
            dock,
            splitWindow,
            startPortrait = size.height > size.width,
            sidePanel = SidePanelSettings.enabled(this),
            rightHandDrive = rightHandDrive,
        )
    }
    pendingViewAreas = viewAreas
    val declared = if (viewAreas == null) canvas else canvas.copy(viewAreas = viewAreas.areas, initialViewArea = viewAreas.current)
    if (square != null) appendLog("Turning screen: square canvas ${square}x$square, areas ${viewAreas?.areas}")
    if (SplitScreenSettings.enabled(this) && !inSplitScreen) {
        appendLog("Split screen expected from status bar=$statusBar navigation bar=$navigationBar divider=$divider px")
    }
    val requestSummary = "Display request selected=${CarPlayUiScale.label(requestedPercent)} percent=$requestedPercent " +
        "surface=${size.width}x${size.height} resolution=${requestedResolutionPercent}% " +
        "base=${requestedResolutionDisplay.widthPixels}x${requestedResolutionDisplay.heightPixels} " +
        "candidate=${candidate.widthPixels}x${candidate.heightPixels} fps=$fps " +
        "codec=${if (hevcEnabled) "HEVC" else "H.264"} softwareHevc=$hevcSoftwareDecoderEnabled"
    val effectiveSummary = "Display effective percent=$uiScalePercent resolution=${displayScalePercent}% " +
        "canvas=${display.widthPixels}x${display.heightPixels} decision=${support.reason} " +
        "physical=${physical.widthMm}x${physical.heightMm}mm safeArea=${display.safeArea} " +
        "drawOutside=${display.safeAreaDrawOutside} forceSquareCorners=${display.forceSquareCorners}"
    displayDiagnosticAttempt = DisplayDiagnosticSnapshot.begin(this, requestSummary, support.details, effectiveSummary)
    appendLog(requestSummary)
    appendLog(support.details)
    appendLog(effectiveSummary)
    if (AirPlayPersistence.loadCarBluetoothAudio(this)) {
        appendLog("Car Bluetooth audio: on; CarPlay audio not offered")
        // The USB dongle stack has no A2DP sink: if a dongle is plugged in, audio can only
        // play when the iPhone is also paired with the car's own Bluetooth. Flag it in the
        // log so "no sound at all" reports are diagnosable.
        val donglePresent = runCatching {
            (getSystemService(Context.USB_SERVICE) as? UsbManager)?.let { usbManager ->
                com.shilapi.xcertplay.usbbt.UsbBtDongleDetector(applicationContext)
                    .findDongles(usbManager).isNotEmpty()
            } ?: false
        }.getOrDefault(false)
        if (donglePresent) {
            appendLog("Car Bluetooth audio: WARNING USB Bluetooth dongle present; the dongle cannot play audio, sound needs the car's own Bluetooth")
        }
    }
    return AirPlayConfig(
        deviceName = "DiPlay",
        deviceId = DiPlayBootstrap.deviceId(airPlayIdentity),
        btMac = DiPlayBluetooth.localAddress(this) ?: DiPlayBootstrap.deviceId(airPlayIdentity),
        sourceVersion = "950.7.1",
        main = declared,
        cluster = clusterDisplayConfig(),
        rightHandDrive = rightHandDrive,
        entertainmentSampleRate = AirPlayPersistence.loadAudioSampleRate(this),
        hevc = hevcEnabled,
        microphone = microphoneAvailable,
        microphoneOpus = com.shilapi.xcertplay.media.OpusEncoderSupport.isAvailable(),
        opusAudioOutput = true,
        // IKYVZE v0.4.9 field finding: iOS Wireless CarPlay mandates type-102 AAC-LC in /info;
        // omitting it causes iOS Control Center to hide CarPlay audio output entirely.
        aacAudioOutput = true,
        manufacturer = normalizedManufacturer(),
        model = normalizedModel(),
        oemLabel = oemLabel,
        icons = listOf(loadAirPlayIcon()),
        videoInCar = BydOutputSettings.videoWhileParkedActive(this),
        mainBufferedAudio = AirPlayPersistence.loadMainBufferedAudio(this),
        disableAudioOutput = AirPlayPersistence.loadCarBluetoothAudio(this),
    )
}

internal fun CarPlayHostActivity.loadAirPlayIcon(): AirPlayIcon {
    val customBytes = AirPlayPersistence.loadCustomAirPlayIconBytes(this)
    if (customBytes != null) {
        decodeAirPlayIcon(normalizeAirPlayIconBytes(customBytes))?.let { return it }
        Log.w(CarPlayHostActivity.TAG, "Custom AirPlay icon could not be decoded, falling back to default")
    }
    return decodeAirPlayIcon(defaultAirPlayIconBytes())
        ?: throw IllegalStateException("Packaged AirPlay icon is invalid")
}

internal fun CarPlayHostActivity.normalizeAirPlayIconBytes(encoded: ByteArray): ByteArray =
    AirPlayPersistence.normalizeCustomAirPlayIconBytes(encoded)

internal fun decodeAirPlayIcon(encoded: ByteArray): AirPlayIcon? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(encoded, 0, encoded.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0 ||
        bounds.outWidth != bounds.outHeight
    ) {
        return null
    }
    return AirPlayIcon(bounds.outWidth, bounds.outHeight, encoded)
}

internal fun CarPlayHostActivity.defaultAirPlayIconBytes(): ByteArray =
    resources.openRawResource(R.raw.ic_car_home).use { it.readBytes() }

internal fun CarPlayHostActivity.currentActivitySize(): CarPlayHostActivity.DisplaySize? {
    val view = videoView
    if (view != null && view.width > 0 && view.height > 0) {
        return CarPlayHostActivity.DisplaySize(view.width, view.height)
    }
    return activeDisplaySize
}

internal fun CarPlayHostActivity.resolvePhysicalSize(size: CarPlayHostActivity.DisplaySize): AirPlayPhysicalSizeMm =
    AirPlayDisplaySettings.resolvePhysicalSizeMm(
        currentWidthPixels = size.width,
        currentHeightPixels = size.height,
        maximumWidthPixels = maxOf(maximumDetectedWidthPixels, size.width),
        maximumHeightPixels = maxOf(maximumDetectedHeightPixels, size.height),
        referenceMillimeters = widthPhysicalMm,
        basis = physicalSizeBasis,
    )

internal fun CarPlayHostActivity.normalizedManufacturer(): String =
    manufacturer.trim().ifBlank { AirPlayPersistence.DEFAULT_MANUFACTURER }

internal fun CarPlayHostActivity.normalizedModel(): String =
    model.trim().ifBlank { AirPlayPersistence.DEFAULT_MODEL }

internal fun CarPlayHostActivity.createMediaSinkInternal(
    videoWidth: Int,
    videoHeight: Int,
    controllerGeneration: Int,
): AndroidMediaSink {
    // Capture this session's log: late decoder shutdown must not write into a new session.
    val diagnosticLog = sessionLog
    return AndroidMediaSink(
        surface = null,
        videoWidth = videoWidth,
        videoHeight = videoHeight,
        preferSoftwareHevcDecoder = hevcSoftwareDecoderEnabled,
        advancedAudioChannelMapping = advancedAudioChannelMapping,
        telephonyDownlinkViaMusic = telephonyDownlinkViaMusic,
        announcementDuck = announcementDuckMedia,
        audioFocusEnabled = AirPlayPersistence.loadAudioFocusEnabled(this),
        audioFocusAutoYield = AirPlayPersistence.loadAudioFocusAutoYield(this),
        mediaFocusExclusive = AirPlayPersistence.loadMediaFocusExclusive(this),
        mediaChannel = AirPlayPersistence.loadMediaAudioChannel(this),
        navigationChannel = AirPlayPersistence.loadNavigationAudioChannel(this),
        mediaVolumePercent = AirPlayPersistence.loadMediaVolumePercent(this),
        navigationVolumePercent = AirPlayPersistence.loadNavigationVolumePercent(this),
        callVolumePercent = AirPlayPersistence.loadCallVolumePercent(this),
        siriVolumePercent = AirPlayPersistence.loadSiriVolumePercent(this),
        duckVolumePercent = AirPlayPersistence.loadDuckVolumePercent(this),
        context = this,
        navigationStreamType = navigationStreamType,
        onScreenStreamActiveChanged = { type, active ->
            onScreenStreamStateChanged(controllerGeneration, type, active)
        },
        mediaBufferMillis = AirPlayPersistence.loadMediaBufferMillis(this),
        onAudioDiagnostic = { message ->
            if (message.startsWith("Microphone: ")) {
                AsyncDiagnosticLog.append(diagnosticLog, message)
            } else {
                diagnosticLog?.append(formattedLogLine(message, System.currentTimeMillis()))
            }
        },
        onMediaAudioChanged = CarPlayMediaKeys::onMediaAudioChanged,
        callEchoCancellation = AirPlayPersistence.loadCallEchoCancellation(this),
        callVoiceFilter = AirPlayPersistence.loadCallVoiceFilter(this),
        callMicCompatibility = AirPlayPersistence.loadCallMicCompatibility(this),
        // Only a SurfaceView honours release timestamps; smooth video always selects one.
        videoPacingDelayMillis = if (smoothVideo) smoothVideoDelayMillis(fps) else 0,
        audioRecoveryEnabled = AirPlayPersistence.loadAudioRecoveryEnabled(this),
    ).also { createdSink ->
        browserCast.attach(createdSink)
    }
}

internal fun CarPlayHostActivity.createMediaEngineInternal(sink: AndroidMediaSink): CarPlayMediaEngine {
    val arbiter = MediaRouteArbiter(
        enabled = AirPlayPersistence.loadDualLinkArbiterEnabled(this),
        audioPreference = AirPlayPersistence.loadAudioRoutePreference(this),
        videoPreference = AirPlayPersistence.loadVideoRoutePreference(this),
        logDiagnostic = { message ->
            sessionLog?.append(formattedLogLine(message, System.currentTimeMillis()))
        },
    )
    return CarPlayMediaEngine(
        sink = sink,
        microphoneEnabled = microphoneAvailable,
        audioCaptureDirectory = audioCaptureDirectory(),
        routeArbiter = arbiter,
    )
}

@androidx.annotation.RequiresApi(Build.VERSION_CODES.LOLLIPOP)
private object DecoderCapabilityApi21 {
    fun probe(
        display: AirPlayDisplayConfig,
        hevcEnabled: Boolean,
        hevcSoftwareDecoderEnabled: Boolean,
    ): CanvasSupport {
        val mime = if (hevcEnabled) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
        // Match MediaCodec.createDecoderByType's first suitable decoder; do not silently force
        // an enlarged stream through a software decoder on a slower head unit.
        val decoder = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull {
            !it.isEncoder && it.supportedTypes.any { type -> type.equals(mime, ignoreCase = true) }
        } ?: return CanvasSupport(false, "no_decoder", "Decoder capability mime=$mime result=no_decoder")

        val hardware = if (isRealSdkAtLeast(29)) {
            DecoderHardwareApi29.isHardwareAccelerated(decoder)
        } else {
            !decoder.name.startsWith("OMX.google.") && !decoder.name.startsWith("c2.android.")
        }
        val video = decoder.getCapabilitiesForType(mime).videoCapabilities
        val sizeSupported = video?.isSizeSupported(display.widthPixels, display.heightPixels) == true
        val rateSupported = sizeSupported && video?.areSizeAndRateSupported(
            display.widthPixels,
            display.heightPixels,
            display.fps.toDouble(),
        ) == true
        val reason = when {
            !hardware -> "software_decoder"
            hevcEnabled && hevcSoftwareDecoderEnabled -> "software_hevc_selected"
            video == null -> "no_video_capabilities"
            !sizeSupported -> "canvas_dimensions_unsupported"
            !rateSupported -> "frame_rate_unsupported"
            else -> "supported"
        }
        return CanvasSupport(
            reason == "supported",
            reason,
            "Decoder capability codec=${decoder.name} mime=$mime hardware=$hardware " +
                "sizeSupported=$sizeSupported rateSupported=$rateSupported " +
                "widths=${video?.supportedWidths} heights=${video?.supportedHeights} " +
                "alignment=${video?.widthAlignment}x${video?.heightAlignment} " +
                "fpsRange=${video?.supportedFrameRates} result=$reason",
        )
    }
}

@androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
private object DecoderHardwareApi29 {
    fun isHardwareAccelerated(info: MediaCodecInfo): Boolean = info.isHardwareAccelerated
}
