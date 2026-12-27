package com.shilapi.xcertplay

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Switch
import com.shilapi.xcertplay.airplay.AirPlayDisplayConfig
import com.shilapi.xcertplay.airplay.AirPlayDisplaySettings
import com.shilapi.xcertplay.airplay.AirPlayPhysicalSizeBasis
import com.shilapi.xcertplay.airplay.AirPlaySafeArea
import com.shilapi.xcertplay.airplay.CarPlayDisplayScale
import com.shilapi.xcertplay.airplay.SafeAreaRect
import com.shilapi.xcertplay.compat.isRealSdkAtLeast
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.network.WirelessStartupFailure
import com.shilapi.xcertplay.orchestration.CarPlayStatus
import com.shilapi.xcertplay.orchestration.ManualHotspotBand
import com.shilapi.xcertplay.orchestration.ManualHotspotSecurity
import com.shilapi.xcertplay.orchestration.MfiTarget
import com.shilapi.xcertplay.orchestration.WirelessHotspotMode
import com.shilapi.xcertplay.orchestration.isManualHotspotChannelCompatible
import com.shilapi.xcertplay.settings.ConnectionSettingsSection
import com.shilapi.xcertplay.settings.DisplaySettingsSection
import com.shilapi.xcertplay.settings.SettingsTheme
import com.shilapi.xcertplay.settings.SettingsWidgets

internal fun CarPlayHostActivity.buildSettingsMenuInternal(): View {
    val overlay = settingsOverlay.build(
        saveSettingsAndReconnect = ::saveSettingsAndReconnect,
        cancelSettingsEdits = ::cancelSettingsEdits,
        showDiPlaySettings = { showDiPlayHome("settings") },
        addCards = ::buildSettingsCards,
    )
    updateHotspotStatusBlock()
    updateResolutionMenu()
    return overlay
}

internal fun CarPlayHostActivity.buildSettingsCards(createCard: (String) -> LinearLayout) {
    val menuBackground = menuTheme(isOverlay = true).background
    val menuButton = menuTheme(isOverlay = true).button
    val menuText = menuTheme(isOverlay = true).textPrimary
    val menuSecondary = menuTheme(isOverlay = true).textSecondary
    val menuAccent = menuTheme(isOverlay = true).accent

    // --- 卡片 1: 连接 (Connection) ---
    val connectionCard = createCard(getString(R.string.connection))
    connectionCard.addView(
        buildMfiTargetSection(),
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(14) },
    )

    val wirelessRowResult = ConnectionSettingsSection.createWirelessCarPlayRow(
        context = this,
        checked = wirelessEnabled,
        theme = menuTheme(isOverlay = false),
    ) { checked ->
        if (wirelessEnabled == checked) return@createWirelessCarPlayRow
        wirelessEnabled = checked
        if (!checked) {
            runCatching {
                com.shilapi.xcertplay.bluetooth.CarPlayBluetoothManager.get(this).disable()
            }
        }
        hotspotStatus = CarPlayHostActivity.HotspotStatus(
            state = if (wirelessEnabled) getString(R.string.hotspot_state_stopped) else getString(R.string.hotspot_state_off),
        )
        updateHotspotStatusBlock()
        appendLog(
            "Wireless CarPlay ${if (wirelessEnabled) "enabled" else "disabled"}; " +
                "applies when settings close",
        )
        requestStartupPrerequisites()
    }
    connectionCard.addView(
        wirelessRowResult.rowView,
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(24) },
    )

    connectionCard.addView(
        buildHotspotModeSection(),
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(24) },
    )

    connectionCard.addView(
        settingsOverlay.menuText(getString(R.string.hotspot_status), 18f, menuSecondary),
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(16) },
    )
    val hotspotStatusText = settingsOverlay.menuText("", 15f, menuAccent)
    connectionCard.addView(
        hotspotStatusText,
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(6) },
    )

    connectionCard.addView(
        settingsOverlay.settingsSwitchRow(
            label = getString(R.string.auto_start_on_boot),
            checked = autoStartOnBoot,
            description = getString(R.string.start_carplay_automatically_after_device_boot),
        ) { checked ->
            autoStartOnBoot = checked
            appendLog("Boot auto-start ${if (checked) "enabled" else "disabled"}")
        },
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(20) },
    )

    // --- 卡片 2: 显示 (Display) ---
    val displayCard = createCard(getString(R.string.settings_display))

    val resolutionControl = DisplaySettingsSection.createResolutionSlider(
        context = this,
        initialPercent = displayScalePercent,
        theme = menuTheme(isOverlay = false),
    ) { percent ->
        displayScalePercent = percent
        displayScaleTenths = CarPlayDisplayScale.sanitize((percent + 5) / 10)
        updateResolutionMenu()
    }
    val resolutionValue = resolutionControl.valueTextView
    displayCard.addView(
        resolutionControl.container,
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ),
    )

    displayCard.addView(
        settingsOverlay.buildStepSliderSection(
            title = getString(R.string.frame_rate),
            values = (
                AirPlayDisplaySettings.MIN_FPS..AirPlayDisplaySettings.MAX_FPS
                step AirPlayDisplaySettings.FPS_STEP
                ).toList(),
            selectedValue = fps,
            label = { "$it fps" },
            onValueChanged = { value ->
                fps = value
                updateResolutionMenu()
            },
        ),
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(20) },
    )

    displayCard.addView(
        settingsChoiceRow(
            label = getString(R.string.physical_size_basis),
            options = listOf(
                AirPlayPhysicalSizeBasis.WIDTH to getString(R.string.widest_width),
                AirPlayPhysicalSizeBasis.HEIGHT to getString(R.string.longest_height),
            ),
            selected = physicalSizeBasis,
        ) { value ->
            physicalSizeBasis = value
            updateResolutionMenu()
        },
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(20) },
    )

    displayCard.addView(
        settingsOverlay.buildStepSliderSection(
            title = getString(R.string.physical_length),
            values = (
                AirPlayDisplaySettings.MIN_WIDTH_PHYSICAL_MM..
                    AirPlayDisplaySettings.MAX_WIDTH_PHYSICAL_MM
                step AirPlayDisplaySettings.WIDTH_PHYSICAL_MM_STEP
                ).toList(),
            selectedValue = widthPhysicalMm,
            label = { "$it mm" },
            onValueChanged = { value ->
                widthPhysicalMm = value
                updateResolutionMenu()
            },
        ),
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(16) },
    )

    val hevcRow = DisplaySettingsSection.createHevcRow(
        context = this,
        checked = hevcEnabled,
        theme = menuTheme(isOverlay = false),
    ) { checked ->
        if (hevcEnabled == checked) return@createHevcRow
        hevcEnabled = checked
        appendLog(
            "HEVC (H.265) ${if (hevcEnabled) "enabled" else "disabled"}; " +
                "applies when settings close",
        )
        updateResolutionMenu()
    }
    displayCard.addView(
        hevcRow.rowView,
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(24) },
    )

    val softwareHevcRow = DisplaySettingsSection.createSoftwareHevcRow(
        context = this,
        checked = hevcSoftwareDecoderEnabled,
        theme = menuTheme(isOverlay = false),
    ) { checked ->
        if (hevcSoftwareDecoderEnabled == checked) return@createSoftwareHevcRow
        hevcSoftwareDecoderEnabled = checked
        appendLog(
            "HEVC software decoder ${if (hevcSoftwareDecoderEnabled) "enabled" else "disabled"}; " +
                "applies when settings close",
        )
        updateResolutionMenu()
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        displayCard.addView(
            softwareHevcRow.rowView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(16) },
        )
    }

    displayCard.addView(
        buildSafeAreaSection(),
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(24) },
    )

    displayCard.addView(
        buildFullscreenSection(),
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(16) },
    )

    // --- 卡片 3: 车辆 (Vehicle) ---
    val vehicleCard = createCard(getString(R.string.settings_vehicle))
    vehicleCard.addView(
        buildIdentitySettingsSection(),
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(12) },
    )
    vehicleCard.addView(
        buildAirPlayIconSectionInternal(),
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(24) },
    )
    vehicleCard.addView(
        buildDrivingSideSection(),
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(24) },
    )
    vehicleCard.addView(
        buildDockSection(),
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(24) },
    )

    // --- 卡片 4: 导航 (Navigation) ---
    val navigationCard = createCard(getString(R.string.settings_navigation))
    navigationCard.addView(
        buildLocationReportingSection(),
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(12) },
    )

    // --- 卡片 5: 音频 (Audio) ---
    if (advancedAudioChannelMappingSupported) {
        val card = createCard(getString(R.string.audio))
        card.addView(
            settingsOverlay.settingsSwitchRow(
                label = getString(R.string.advanced_audio_channel_mapping),
                checked = advancedAudioChannelMapping,
                description = getString(R.string.use_usage_content_type_routing_instead_of_stream_type),
            ) { checked ->
                advancedAudioChannelMapping = checked
                appendLog(
                    "Advanced audio channel mapping ${if (checked) "enabled" else "disabled"}; " +
                        "applies when settings close",
                )
                updateResolutionMenu()
            },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(12) },
        )
    }

    // --- 卡片 6: 诊断与系统 (Diagnostics & System) ---
    val diagnosticsCard = createCard(getString(R.string.diagnostics))
    diagnosticsCard.addView(
        buildDebugLogsSection(),
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(12) },
    )

    val preview = settingsOverlay.menuText("", 16f, menuSecondary)
    diagnosticsCard.addView(
        preview,
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(20) },
    )

    val gestureButton = Button(this).apply {
        isAllCaps = false
        textSize = 15f
        setTextColor(menuText)
        background = settingsOverlay.menuButtonBackground(menuButton, radiusDp = 14)
        minHeight = dp(46)
        setOnClickListener {
            gestureFingerCount = if (gestureFingerCount >= 4) 2 else gestureFingerCount + 1
            text = getString(R.string.settings_gesture_fingers, gestureFingerCount)
        }
    }
    gestureButton.text = getString(R.string.settings_gesture_fingers, gestureFingerCount)
    diagnosticsCard.addView(gestureButton, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })

    val langButton = Button(this).apply {
        text = getString(R.string.language_app_language)
        isAllCaps = false
        textSize = 15f
        setTextColor(menuText)
        background = settingsOverlay.menuButtonBackground(menuButton, radiusDp = 14)
        minHeight = dp(46)
        setOnClickListener { AppLocale.showPicker(this@buildSettingsCards) }
    }
    diagnosticsCard.addView(langButton, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })

    if (sessionDisplay?.viewAreas?.sidePanel() != null) {
        val sidePanelButton = Button(this).apply {
            text = getString(if (sidePanelShown) R.string.side_panel_full_screen else R.string.side_panel_show)
            isAllCaps = false
            textSize = 15f
            setTextColor(menuText)
            background = settingsOverlay.menuButtonBackground(menuButton, radiusDp = 14)
            minHeight = dp(46)
            setOnClickListener {
                cancelSettingsEdits()
                showSidePanel(!sidePanelShown)
            }
        }
        diagnosticsCard.addView(sidePanelButton, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
    }

    val actionRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
    }
    val exitApplicationButton = Button(this).apply {
        text = getString(R.string.exit_application)
        isAllCaps = false
        textSize = 15f
        setTextColor(Color.WHITE)
        background = settingsOverlay.menuButtonBackground(CarPlayHostActivity.MENU_DANGER, radiusDp = 14)
        minHeight = dp(46)
        setOnClickListener { exitApplication() }
    }
    val restartApplicationButton = Button(this).apply {
        text = getString(R.string.restart_application)
        isAllCaps = false
        textSize = 15f
        setTextColor(Color.WHITE)
        background = settingsOverlay.menuButtonBackground(CarPlayHostActivity.MENU_DANGER, radiusDp = 14)
        minHeight = dp(46)
        setOnClickListener { restartApplication() }
    }
    actionRow.addView(exitApplicationButton, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
    actionRow.addView(restartApplicationButton, LinearLayout.LayoutParams(0, -2, 1f))
    diagnosticsCard.addView(actionRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })

    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
        diagnosticsCard.addView(
            settingsOverlay.menuText(
                getString(R.string.settings_android9_compat),
                14f,
                menuSecondary,
            ),
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(14) },
        )
    }

    resolutionValueView = resolutionValue
    resolutionPreviewView = preview
    this.hotspotStatusView = hotspotStatusText
    // Keep unused background val read clear if only button colors needed
    menuBackground
}

internal fun CarPlayHostActivity.persistMenuSettingsInternal() {
    AirPlayPersistence.saveSettingsGestureFingers(this, gestureFingerCount)
    AirPlayPersistence.saveWirelessEnabled(this, wirelessEnabled)
    AirPlayPersistence.saveMfiTarget(this, mfiTarget)
    AirPlayPersistence.saveMfiI2cPath(this, mfiI2cPath)
    AirPlayPersistence.saveRemoteMfiServer(this, remoteMfiServer)
    AirPlayPersistence.saveRemoteMfiToken(this, remoteMfiToken)
    AirPlayPersistence.saveWirelessHotspotMode(this, wirelessHotspotMode)
    AirPlayPersistence.saveExistingWifiCredentials(this, existingWifiSsid, existingWifiPassphrase)
    AirPlayPersistence.saveManualHotspotSsid(this, manualHotspotSsid)
    AirPlayPersistence.saveManualHotspotPassphrase(this, manualHotspotPassphrase)
    AirPlayPersistence.saveManualHotspotBand(this, manualHotspotBand)
    AirPlayPersistence.saveManualHotspotChannel(this, manualHotspotChannel)
    AirPlayPersistence.saveManualHotspotSecurity(this, manualHotspotSecurity)
    AirPlayPersistence.saveManualHotspotInterface(this, manualHotspotInterface)
    AirPlayPersistence.saveHostapdSsid(this, hostapdSsid)
    AirPlayPersistence.saveHostapdPassphrase(this, hostapdPassphrase)
    if (hostapdChannel in com.shilapi.xcertplay.network.HostapdConfig.MIN_CHANNEL..com.shilapi.xcertplay.network.HostapdConfig.MAX_CHANNEL) {
        AirPlayPersistence.saveHostapdChannel(this, hostapdChannel)
    }
    AirPlayPersistence.saveLocationReportingEnabled(this, locationReportingEnabled)
    AirPlayPersistence.saveAutoStartOnBoot(this, autoStartOnBoot)
    AirPlayPersistence.saveAdvancedAudioChannelMapping(this, advancedAudioChannelMapping)
    AirPlayPersistence.saveDisplayScaleTenths(this, displayScaleTenths)
    AirPlayPersistence.saveDisplayScalePercent(this, displayScalePercent)
    AirPlayPersistence.saveFps(this, fps)
    AirPlayPersistence.saveWidthPhysicalMm(this, widthPhysicalMm)
    AirPlayPersistence.savePhysicalSizeBasis(this, physicalSizeBasis)
    AirPlayPersistence.saveHevcEnabled(this, hevcEnabled)
    AirPlayPersistence.saveHevcSoftwareDecoderEnabled(this, hevcSoftwareDecoderEnabled)
    AirPlayPersistence.saveManufacturer(this, manufacturer)
    AirPlayPersistence.saveModel(this, model)
    AirPlayPersistence.saveOemLabel(this, oemLabel)
    AirPlayPersistence.saveDebugLogsEnabled(this, debugLogsEnabled)
    AirPlayPersistence.saveRightHandDrive(this, rightHandDrive)
    CarPlayDock.save(this, carPlayDock)
    AirPlayPersistence.saveHideTopBar(this, hideTopBar)
    AirPlayPersistence.saveHideBottomBar(this, hideBottomBar)
    AirPlayPersistence.saveSafeAreaDrawOutside(this, safeAreaDrawOutside)
}

internal fun CarPlayHostActivity.captureSettingsBaselineInternal(): CarPlayHostActivity.SettingsBaseline {
    val safeAreaSize = currentActivitySize()
    val customIconBytes = try {
        AirPlayPersistence.loadCustomAirPlayIconFile(this)?.readBytes()
    } catch (error: Exception) {
        Log.w(CarPlayHostActivity.TAG, "Could not read the current AirPlay icon for settings rollback", error)
        null
    }
    return CarPlayHostActivity.SettingsBaseline(
        safeAreaRects = mutableMapOf<CarPlayHostActivity.DisplaySize, SafeAreaRect?>().apply {
            safeAreaSize?.let { put(it, AirPlayPersistence.loadSafeAreaRect(this@captureSettingsBaselineInternal, it.width, it.height)) }
        },
        customIconBytes = customIconBytes,
    )
}

internal fun CarPlayHostActivity.restoreSettingsBaselineInternal() {
    val baseline = settingsBaseline ?: return
    loadPersistedSettings()
    baseline.safeAreaRects.forEach { (size, savedRect) ->
        savedRect?.let { rect ->
            AirPlayPersistence.saveSafeAreaRect(
                this,
                size.width,
                size.height,
                rect,
                commit = true,
            )
        } ?: AirPlayPersistence.clearSafeAreaRect(
            this,
            size.width,
            size.height,
            commit = true,
        )
    }
    try {
        baseline.customIconBytes?.let { bytes ->
            AirPlayPersistence.saveCustomAirPlayIcon(this, bytes)
        } ?: AirPlayPersistence.clearCustomAirPlayIcon(this)
    } catch (error: Exception) {
        Log.w(CarPlayHostActivity.TAG, "Could not restore the previous AirPlay icon", error)
    }
    settingsBaseline = null
    locationPermissionAvailable = hasFineLocationPermission()
    hotspotStatus = CarPlayHostActivity.HotspotStatus(
        state = if (wirelessEnabled) getString(R.string.hotspot_state_stopped) else getString(R.string.hotspot_state_off),
    )
    syncMfiSettingsControls()
    updateManualHotspotFields()
    updateAirPlayIconPreview()
    updateSafeAreaSummary()
    updateHotspotStatusBlock()
    updateResolutionMenu()
    updateDebugOverlays()
    applyFullscreenMode()
    refreshDisplaySizeAfterLayout()
}

internal fun CarPlayHostActivity.buildMfiTargetSection(): View {
    val menuSecondary = menuTheme(isOverlay = true).textSecondary
    val section = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
    }
    val targetChoice = ConnectionSettingsSection.createMfiTargetChoice(
        context = this,
        selected = mfiTarget,
        theme = menuTheme(isOverlay = false),
    ) { target ->
        if (mfiTarget == target) return@createMfiTargetChoice
        mfiTarget = target
        updateMfiTargetFields()
        appendLog("MFI target: ${mfiTargetLabel(target)}; applies when settings close")
    }
    mfiTargetGroup = targetChoice.radioGroup
    section.addView(
        targetChoice.container,
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ),
    )

    val i2cFields = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(
            settingsOverlay.settingsInputRow(
                getString(R.string.i2c_device),
                mfiI2cPath,
                onInputCreated = { mfiI2cPathInput = it },
            ) { value ->
                mfiI2cPath = value
                mfiErrorView?.visibility = View.GONE
            },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        addView(
            settingsOverlay.menuText(getString(R.string.linux_device_path_for_example_dev_i2c_1), 14f, menuSecondary),
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(4) },
        )
    }
    section.addView(
        i2cFields,
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(8) },
    )
    mfiI2cFields = i2cFields

    val remoteFields = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(
            settingsOverlay.settingsInputRow(
                getString(R.string.server_address),
                remoteMfiServer,
                onInputCreated = { remoteMfiServerInput = it },
            ) { value ->
                remoteMfiServer = value
            },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        addView(
            settingsOverlay.settingsInputRow(
                getString(R.string.token_optional),
                remoteMfiToken,
                password = true,
                onInputCreated = { remoteMfiTokenInput = it },
            ) { value ->
                remoteMfiToken = value
            },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) },
        )
        addView(
            settingsOverlay.menuText(
                getString(R.string.settings_mfi_address_hint),
                14f,
                menuSecondary,
            ),
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(4) },
        )
    }
    section.addView(
        remoteFields,
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(8) },
    )
    mfiRemoteFields = remoteFields
    val error = settingsOverlay.menuText("", 14f, CarPlayHostActivity.MENU_DANGER).apply {
        visibility = View.GONE
    }
    section.addView(
        error,
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(6) },
    )
    mfiErrorView = error
    updateMfiTargetFields()
    return section
}

internal fun CarPlayHostActivity.updateMfiTargetFields() {
    mfiI2cFields?.visibility = if (mfiTarget == MfiTarget.I2C) View.VISIBLE else View.GONE
    mfiRemoteFields?.visibility = if (mfiTarget == MfiTarget.REMOTE) View.VISIBLE else View.GONE
    mfiErrorView?.visibility = View.GONE
}

internal fun CarPlayHostActivity.syncMfiSettingsControls() {
    mfiTargetGroup?.let { group ->
        val button = (0 until group.childCount)
            .map { group.getChildAt(it) }
            .filterIsInstance<RadioButton>()
            .firstOrNull { it.tag == mfiTarget }
        button?.let { group.check(it.id) }
    }
    if (mfiI2cPathInput?.text?.toString() != mfiI2cPath) {
        mfiI2cPathInput?.setText(mfiI2cPath)
    }
    if (remoteMfiServerInput?.text?.toString() != remoteMfiServer) {
        remoteMfiServerInput?.setText(remoteMfiServer)
    }
    if (remoteMfiTokenInput?.text?.toString() != remoteMfiToken) {
        remoteMfiTokenInput?.setText(remoteMfiToken)
    }
    updateMfiTargetFields()
}

internal fun CarPlayHostActivity.mfiTargetLabel(target: MfiTarget): String = when (target) {
    MfiTarget.LOCAL -> getString(R.string.local_offline)
    MfiTarget.USB_CH341 -> getString(R.string.usb_ch341)
    MfiTarget.I2C -> getString(R.string.i2c)
    MfiTarget.REMOTE -> getString(R.string.remote)
}

internal fun CarPlayHostActivity.buildIdentitySettingsSection(): View {
    val section = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
    }
    section.addView(
        settingsOverlay.settingsInputRow(getString(R.string.manufacturer), manufacturer) { value ->
            manufacturer = value
            updateResolutionMenu()
        },
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ),
    )
    section.addView(
        settingsOverlay.settingsInputRow(getString(R.string.model), model) { value ->
            model = value
            updateResolutionMenu()
        },
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(10) },
    )
    section.addView(
        settingsOverlay.settingsInputRow(getString(R.string.oem_label), oemLabel, onInputCreated = { oemLabelInputView = it }) { value ->
            oemLabel = value
            updateResolutionMenu()
        },
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(10) },
    )
    return section
}

internal fun CarPlayHostActivity.buildLocationReportingSection(): View {
    val menuSecondary = menuTheme(isOverlay = true).textSecondary
    return LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val row = LinearLayout(this@buildLocationReportingSection).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(
            settingsOverlay.menuText(getString(R.string.report_location_to_iphone), 20f, menuSecondary),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        val switch = Switch(this@buildLocationReportingSection).apply {
            isChecked = locationReportingEnabled
            contentDescription = getString(R.string.report_android_location_to_the_iphone)
            if (isRealSdkAtLeast(Build.VERSION_CODES.LOLLIPOP)) {
                OverlayApi21.hideSwitchText(this)
            }
            SettingsWidgets.styleSwitch(this, this@buildLocationReportingSection, menuTheme(isOverlay = true))
            setOnCheckedChangeListener { _, checked ->
                onLocationReportingChanged(checked)
            }
        }
        locationReportingSwitch = switch
        row.addView(
            switch,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        addView(
            row,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        addView(
            settingsOverlay.menuText(
                getString(R.string.sends_precise_android_location_as_carplay_gps_data_when_th),
                14f,
                menuSecondary,
            ),
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(6) },
        )
    }
}

internal fun CarPlayHostActivity.onLocationReportingChanged(checked: Boolean) {
    if (locationReportingEnabled == checked) return
    locationReportingEnabled = checked
    appendLog(
        "Location reporting ${if (locationReportingEnabled) "enabled" else "disabled"}; " +
            "applies when settings close",
    )
    updateResolutionMenu()
    if (locationReportingEnabled && !locationPermissionAvailable) {
        requestLocationPermission()
    }
}

internal fun CarPlayHostActivity.buildDebugLogsSection(): View =
    settingsOverlay.settingsSwitchRow(
        label = getString(R.string.debug_logs),
        checked = debugLogsEnabled,
        description = getString(R.string.show_on_screen_debug_logs),
    ) { checked ->
        debugLogsEnabled = checked
        appendLog("Debug logs ${if (debugLogsEnabled) "enabled" else "disabled"}")
        updateDebugOverlays()
    }

internal fun CarPlayHostActivity.buildAirPlayIconSectionInternal(): View {
    val overlayTheme = menuTheme(isOverlay = true)
    val menuButton = overlayTheme.button
    val menuText = overlayTheme.textPrimary
    val menuSecondary = overlayTheme.textSecondary
    val menuTrackOff = overlayTheme.trackOff
    val section = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
    }
    section.addView(
        settingsOverlay.menuText(getString(R.string.airplay_icon), 20f, menuSecondary),
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ),
    )
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    val preview = ImageView(this).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(8).toFloat()
            setColor(menuTrackOff)
        }
    }
    row.addView(
        preview,
        LinearLayout.LayoutParams(dp(72), dp(72)),
    )
    val actions = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
    }
    actions.addView(
        Button(this).apply {
            text = getString(R.string.preset_brand_icons)
            isAllCaps = false
            setTextColor(menuText)
            background = settingsOverlay.menuButtonBackground(menuButton)
            setOnClickListener { showCarBrandPresetsDialog() }
        },
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ),
    )
    actions.addView(
        Button(this).apply {
            text = getString(R.string.choose_image)
            isAllCaps = false
            setTextColor(menuText)
            background = settingsOverlay.menuButtonBackground(menuButton)
            setOnClickListener {
                externalActivityInProgress = true
                launchCarButtonImagePicker(
                    openDocument = imageDocumentPicker?.let { picker -> { picker.launch(arrayOf("image/*")) } },
                    getContent = { imagePicker.launch("image/*") },
                    documentPickerIsSystem = documentPickerIsSystem(),
                ).onFailure {
                    externalActivityInProgress = false
                    appendLog("No image picker: ${it.javaClass.simpleName}")
                    android.widget.Toast.makeText(
                        this@buildAirPlayIconSectionInternal,
                        getString(R.string.this_head_unit_has_no_image_picker),
                        android.widget.Toast.LENGTH_LONG,
                    ).show()
                }
            }
        },
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(8) },
    )
    actions.addView(
        Button(this).apply {
            text = getString(R.string.default_icon)
            isAllCaps = false
            setTextColor(menuText)
            background = settingsOverlay.menuButtonBackground(menuButton)
            setOnClickListener {
                AirPlayPersistence.clearCustomAirPlayIcon(this@buildAirPlayIconSectionInternal)
                AirPlayPersistence.saveOemLabel(this@buildAirPlayIconSectionInternal, AirPlayPersistence.DEFAULT_OEM_LABEL)
                oemLabel = AirPlayPersistence.DEFAULT_OEM_LABEL
                settingsBaseline = settingsBaseline?.copy(customIconBytes = null)
                updateAirPlayIconPreview()
                oemLabelInputView?.setText(AirPlayPersistence.DEFAULT_OEM_LABEL)
                android.widget.Toast.makeText(
                    this@buildAirPlayIconSectionInternal,
                    getString(R.string.default_icon) + " (" + getString(R.string.car_button_saved_next_connection) + ")",
                    android.widget.Toast.LENGTH_SHORT,
                ).show()
            }
        },
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(8) },
    )
    row.addView(
        actions,
        LinearLayout.LayoutParams(
            0,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            1f,
        ).apply { marginStart = dp(16) },
    )
    section.addView(
        row,
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(10) },
    )
    val status = settingsOverlay.menuText("", 14f, menuSecondary)
    section.addView(
        status,
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(8) },
    )
    iconPreviewView = preview
    iconStatusView = status
    updateAirPlayIconPreview()
    return section
}

private fun CarPlayHostActivity.showCarBrandPresetsDialog() {
    val presets = CarBrandPresets.ALL
    val items = presets.map { it.displayName(this) }.toTypedArray()
    SettingsTheme.resolveForApp(this).alertDialogBuilder(this)
        .setTitle(getString(R.string.car_brand_presets_title))
        .setItems(items) { _, which ->
            val preset = presets[which]
            val bytes = preset.loadBytes(this)
            if (bytes != null) {
                AirPlayPersistence.saveCustomAirPlayIcon(this, bytes)
                AirPlayPersistence.saveOemLabel(this, preset.defaultOemName)
                oemLabel = preset.defaultOemName
                settingsBaseline = settingsBaseline?.copy(customIconBytes = bytes)
                updateAirPlayIconPreview()
                oemLabelInputView?.setText(preset.defaultOemName)
                android.widget.Toast.makeText(
                    this,
                    getString(R.string.car_brand_icon_applied, preset.displayName(this)) +
                        " (" + getString(R.string.car_button_saved_next_connection) + ")",
                    android.widget.Toast.LENGTH_SHORT,
                ).show()
            }
        }
        .setNegativeButton(getString(R.string.cancel), null)
        .show()
}

// Between the driver's side and the bottom the dock moves at once (and is saved at once) when the
// running session declared both; to or from automatic waits for Save, which reconnects.
internal fun CarPlayHostActivity.buildDockSection(): View {
    val overlayTheme = menuTheme(isOverlay = true)
    val section = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
    }
    section.addView(
        settingsOverlay.menuText(getString(R.string.carplay_dock), 20f, overlayTheme.textSecondary),
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ),
    )
    val group = RadioGroup(this).apply {
        orientation = RadioGroup.HORIZONTAL
    }
    val labels = mapOf(
        CarPlayDock.AUTOMATIC to R.string.carplay_dock_automatic,
        CarPlayDock.DRIVER_SIDE to R.string.carplay_dock_driver_side,
        CarPlayDock.BOTTOM to R.string.carplay_dock_bottom,
    )
    val buttons = CarPlayDock.entries.associateWith { dock ->
        RadioButton(this).apply {
            id = View.generateViewId()
            text = getString(labels.getValue(dock))
            setTextColor(overlayTheme.textPrimary)
            SettingsWidgets.styleRadioButton(this, this@buildDockSection, menuTheme(isOverlay = true))
            isChecked = carPlayDock == dock
        }.also { group.addView(it) }
    }
    group.setOnCheckedChangeListener { _, checkedId ->
        val next = buttons.entries.firstOrNull { it.value.id == checkedId }?.key ?: return@setOnCheckedChangeListener
        carPlayDock = next
        val from = sessionDock
        val areas = sessionDisplay?.viewAreas
        val target = next.edge?.let { areas?.withDock(it) }
        if (from != null && areas != null && target != null && CarPlayDock.movesLive(from, next) &&
            controller?.showViewArea(target) == true
        ) {
            areas.use(target)
            CarPlayDock.save(this, next)
        }
    }
    section.addView(
        group,
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(8) },
    )
    section.addView(settingsOverlay.menuText(getString(R.string.carplay_dock_hint), 16f, overlayTheme.textSecondary))
    return section
}

internal fun CarPlayHostActivity.buildDrivingSideSection(): View {
    val overlayTheme = menuTheme(isOverlay = true)
    val section = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
    }
    section.addView(
        settingsOverlay.menuText(getString(R.string.driving_side), 20f, overlayTheme.textSecondary),
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ),
    )
    val group = RadioGroup(this).apply {
        orientation = RadioGroup.HORIZONTAL
    }
    val left = RadioButton(this).apply {
        id = View.generateViewId()
        text = getString(R.string.left_hand_drive)
        setTextColor(overlayTheme.textPrimary)
        SettingsWidgets.styleRadioButton(this, this@buildDrivingSideSection, menuTheme(isOverlay = true))
        isChecked = !rightHandDrive
    }
    val right = RadioButton(this).apply {
        id = View.generateViewId()
        text = getString(R.string.right_hand_drive)
        setTextColor(overlayTheme.textPrimary)
        SettingsWidgets.styleRadioButton(this, this@buildDrivingSideSection, menuTheme(isOverlay = true))
        isChecked = rightHandDrive
    }
    group.addView(left)
    group.addView(right)
    group.setOnCheckedChangeListener { _, checkedId ->
        rightHandDrive = checkedId == right.id
        updateResolutionMenu()
    }
    section.addView(
        group,
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(8) },
    )
    return section
}

internal fun CarPlayHostActivity.buildFullscreenSectionInternal(): View {
    val overlayTheme = menuTheme(isOverlay = true)
    val section = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
    }
    section.addView(
        settingsOverlay.menuText(getString(R.string.fullscreen), 20f, overlayTheme.textSecondary),
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ),
    )
    addSystemBarControls(
        hideTopBar = hideTopBar,
        hideBottomBar = hideBottomBar,
        onHideTopBarChanged = { checked ->
            hideTopBar = checked
            applyFullscreenMode()
            refreshDisplaySizeAfterLayout()
        },
        onHideBottomBarChanged = { checked ->
            hideBottomBar = checked
            applyFullscreenMode()
            refreshDisplaySizeAfterLayout()
        },
    ) { label, checked, onChanged ->
        section.addView(
            settingsOverlay.settingsSwitchRow(getString(label), checked, getString(label), onChanged),
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) },
        )
    }
    return section
}

internal fun CarPlayHostActivity.buildSafeAreaSection(): View {
    val overlayTheme = menuTheme(isOverlay = true)
    val section = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
    }
    section.addView(
        settingsOverlay.menuText(getString(R.string.safe_area), 20f, overlayTheme.textSecondary),
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ),
    )
    val summary = settingsOverlay.menuText("", 15f, overlayTheme.accent)
    section.addView(
        summary,
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(6) },
    )
    val buttons = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
    }
    buttons.addView(
        Button(this).apply {
            text = getString(R.string.set)
            isAllCaps = false
            setTextColor(overlayTheme.textPrimary)
            background = settingsOverlay.menuButtonBackground(overlayTheme.button)
            setOnClickListener { openSafeAreaEditor() }
        },
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
    )
    buttons.addView(
        Button(this).apply {
            text = getString(R.string.reset)
            isAllCaps = false
            setTextColor(overlayTheme.textPrimary)
            background = settingsOverlay.menuButtonBackground(overlayTheme.button)
            setOnClickListener { resetSafeAreaForCurrentSize() }
        },
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dp(12)
        },
    )
    section.addView(
        buttons,
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(10) },
    )
    section.addView(
        settingsOverlay.settingsSwitchRow(
            label = getString(R.string.draw_outside_safe_area),
            checked = safeAreaDrawOutside,
            description = getString(R.string.allow_carplay_ui_outside_the_safe_area),
        ) { checked ->
            safeAreaDrawOutside = checked
            updateResolutionMenu()
        },
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(12) },
    )
    safeAreaSummaryView = summary
    updateSafeAreaSummary()
    return section
}

internal fun CarPlayHostActivity.buildSafeAreaEditorInternal(): View {
    val overlayTheme = menuTheme(isOverlay = true)
    val overlay = FrameLayout(this).apply {
        setBackgroundColor(Color.BLACK)
        isClickable = true
    }
    val editor = SafeAreaEditorView(this)
    overlay.addView(
        editor,
        FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
        ),
    )
    overlay.addView(
        settingsOverlay.menuText(getString(R.string.safe_area), 24f, Color.WHITE, bold = true).apply {
            setPadding(dp(16), dp(12), dp(16), dp(8))
        },
        FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.START,
        ),
    )
    val controls = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        setPadding(dp(16), dp(10), dp(16), dp(16))
    }
    controls.addView(
        Button(this).apply {
            text = getString(R.string.cancel)
            isAllCaps = false
            setTextColor(overlayTheme.textPrimary)
            background = settingsOverlay.menuButtonBackground(overlayTheme.button)
            setOnClickListener { closeSafeAreaEditor() }
        },
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
    )
    controls.addView(
        Button(this).apply {
            text = getString(R.string.save)
            isAllCaps = false
            setTextColor(overlayTheme.buttonText)
            background = settingsOverlay.menuButtonBackground(overlayTheme.accent)
            setOnClickListener { saveSafeAreaEditor() }
        },
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dp(12)
        },
    )
    overlay.addView(
        controls,
        FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM,
        ),
    )
    safeAreaEditorView = editor
    return overlay
}

internal fun CarPlayHostActivity.buildHotspotModeSection(): View {
    val menuSecondary = menuTheme(isOverlay = true).textSecondary
    val section = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
    }
    section.addView(
        settingsOverlay.menuText(getString(R.string.wi_fi_session), 20f, menuSecondary),
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ),
    )

    val group = RadioGroup(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, dp(8), 0, 0)
    }
    val modes = buildList {
        if (isRealSdkAtLeast(Build.VERSION_CODES.N)) {
            add(
                WirelessHotspotMode.WIFI_P2P to
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        getString(R.string.wi_fi_p2p_5_ghz)
                    } else {
                        getString(R.string.wifi_direct)
                    },
            )
        }
        add(WirelessHotspotMode.MANUAL to getString(R.string.built_in_car_hotspot))
        add(WirelessHotspotMode.EXISTING_WIFI to getString(R.string.existing_wifi_title))
        if (AirPlayPersistence.loadRootHotspotEnabled(this@buildHotspotModeSection)) {
            add(WirelessHotspotMode.HOSTAPD to getString(R.string.hotspot_mode_hostapd))
        }
    }
    var selectedId = View.NO_ID
    for ((mode, label) in modes) {
        val button = RadioButton(this).apply {
            id = View.generateViewId()
            text = label
            textSize = 18f
            setTextColor(menuSecondary)
            SettingsWidgets.styleRadioButton(this, this@buildHotspotModeSection, menuTheme(isOverlay = true))
            tag = mode
            isChecked = wirelessHotspotMode == mode
        }
        if (wirelessHotspotMode == mode) selectedId = button.id
        group.addView(
            button,
            RadioGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
    }
    if (selectedId != View.NO_ID) group.check(selectedId)
    group.setOnCheckedChangeListener { radioGroup, checkedId ->
        val selected = radioGroup.findViewById<RadioButton>(checkedId)
            ?.tag as? WirelessHotspotMode
            ?: return@setOnCheckedChangeListener
        if (wirelessHotspotMode == selected) return@setOnCheckedChangeListener
        wirelessHotspotMode = selected
        hotspotStatus = CarPlayHostActivity.HotspotStatus(
            state = if (wirelessEnabled) getString(R.string.hotspot_state_stopped) else getString(R.string.hotspot_state_off),
        )
        updateHotspotStatusBlock()
        updateManualHotspotFields()
        appendLog(
            "Wi-Fi session mode: ${hotspotModeLabel(wirelessHotspotMode)}; " +
                "applies when settings close",
        )
    }
    section.addView(
        group,
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ),
    )

    val manualFields = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
    }
    manualFields.addView(
        settingsOverlay.settingsInputRow(getString(R.string.hotspot_ssid), manualHotspotSsid) { value ->
            manualHotspotSsid = value
            manualHotspotErrorView?.visibility = View.GONE
        },
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ),
    )

    manualFields.addView(
        settingsChoiceRow(
            label = getString(R.string.band),
            options = listOf(
                ManualHotspotBand.AUTO to getString(R.string.auto),
                ManualHotspotBand.GHZ_2_4 to getString(R.string.s_2_4_ghz),
                ManualHotspotBand.GHZ_5 to getString(R.string.s_5_ghz),
            ),
            selected = manualHotspotBand,
        ) { value ->
            manualHotspotBand = value
            manualHotspotErrorView?.visibility = View.GONE
        },
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(10) },
    )

    manualFields.addView(
        settingsOverlay.settingsInputRow(
            label = getString(R.string.channel_0_auto),
            value = manualHotspotChannel.toString(),
            numeric = true,
        ) { value ->
            manualHotspotChannel = value.toIntOrNull() ?: -1
            manualHotspotErrorView?.visibility = View.GONE
        },
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(10) },
    )

    manualFields.addView(
        settingsOverlay.settingsInputRow(
            label = getString(R.string.hotspot_password),
            value = manualHotspotPassphrase,
            password = true,
        ) { value ->
            manualHotspotPassphrase = value
            manualHotspotErrorView?.visibility = View.GONE
        },
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(10) },
    )

    manualFields.addView(
        settingsChoiceRow(
            label = getString(R.string.security),
            options = listOf(
                ManualHotspotSecurity.OPEN to getString(R.string.open),
                ManualHotspotSecurity.WPA2 to getString(R.string.wpa2),
                ManualHotspotSecurity.WPA3_TRANSITION to getString(R.string.wpa3_transition),
                ManualHotspotSecurity.WPA3 to getString(R.string.wpa3),
            ),
            selected = manualHotspotSecurity,
        ) { value ->
            manualHotspotSecurity = value
            manualHotspotErrorView?.visibility = View.GONE
        },
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(10) },
    )

    val error = settingsOverlay.menuText("", 14f, CarPlayHostActivity.MENU_DANGER).apply {
        visibility = View.GONE
    }
    manualFields.addView(
        error,
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(8) },
    )

    section.addView(
        manualFields,
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(8) },
    )
    manualHotspotFields = manualFields
    manualHotspotErrorView = error

    val existingFields = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(settingsOverlay.menuText(getString(R.string.existing_wifi_instructions), 14f, menuSecondary))
        addView(settingsOverlay.settingsInputRow(getString(R.string.existing_wifi_ssid), existingWifiSsid) {
            existingWifiSsid = it
            existingWifiErrorView?.visibility = View.GONE
        })
        addView(settingsOverlay.settingsInputRow(getString(R.string.existing_wifi_password), existingWifiPassphrase, password = true) {
            existingWifiPassphrase = it
            existingWifiErrorView?.visibility = View.GONE
        })
    }
    existingWifiErrorView = settingsOverlay.menuText("", 14f, CarPlayHostActivity.MENU_DANGER).apply { visibility = View.GONE }
    existingFields.addView(existingWifiErrorView)
    section.addView(existingFields)
    existingWifiFields = existingFields

    val hostapdFields = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(settingsOverlay.menuText(getString(R.string.hotspot_mode_hostapd_desc), 14f, menuSecondary))
        addView(settingsOverlay.settingsInputRow(getString(R.string.hotspot_ssid), hostapdSsid) {
            hostapdSsid = it
            hostapdErrorView?.visibility = View.GONE
        })
        addView(
            settingsOverlay.settingsInputRow(
                label = getString(R.string.hostapd_channel_1_13),
                value = hostapdChannel.toString(),
                numeric = true,
            ) {
                hostapdChannel = it.toIntOrNull() ?: -1
                hostapdErrorView?.visibility = View.GONE
            },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) },
        )
        addView(
            settingsOverlay.settingsInputRow(getString(R.string.hotspot_password), hostapdPassphrase, password = true) {
                hostapdPassphrase = it
                hostapdErrorView?.visibility = View.GONE
            },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) },
        )
    }
    hostapdErrorView = settingsOverlay.menuText("", 14f, CarPlayHostActivity.MENU_DANGER).apply { visibility = View.GONE }
    hostapdFields.addView(hostapdErrorView)
    section.addView(
        hostapdFields,
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(8) },
    )
    hostapdHotspotFields = hostapdFields
    updateManualHotspotFields()
    return section
}

internal fun CarPlayHostActivity.updateManualHotspotFields() {
    existingWifiFields?.visibility = if (wirelessHotspotMode == WirelessHotspotMode.EXISTING_WIFI) View.VISIBLE else View.GONE
    existingWifiErrorView?.visibility = View.GONE
    val visible = wirelessHotspotMode == WirelessHotspotMode.MANUAL
    manualHotspotFields?.visibility = if (visible) View.VISIBLE else View.GONE
    if (!visible) manualHotspotErrorView?.visibility = View.GONE
    val hostapdVisible = wirelessHotspotMode == WirelessHotspotMode.HOSTAPD
    hostapdHotspotFields?.visibility = if (hostapdVisible) View.VISIBLE else View.GONE
    if (!hostapdVisible) hostapdErrorView?.visibility = View.GONE
}

internal fun CarPlayHostActivity.validateMfiSettings(): Boolean {
    val error = when {
        mfiTarget == MfiTarget.LOCAL && runCatching { DiPlayBootstrap.ensure(this, mfiTarget) }.isFailure ->
            getString(R.string.setup_error_auth)
        mfiTarget == MfiTarget.I2C && mfiI2cPath.isBlank() ->
            getString(R.string.i2c_device_path_is_required)
        mfiTarget == MfiTarget.REMOTE && remoteMfiServer.isBlank() ->
            getString(R.string.remote_server_address_is_required)
        mfiTarget == MfiTarget.REMOTE &&
            !remoteMfiServer.trim().startsWith("http://") &&
            !remoteMfiServer.trim().startsWith("https://") ->
            getString(R.string.remote_server_address_must_start_with_http_or_https)
        '\u0000' in mfiI2cPath -> getString(R.string.i2c_device_path_contains_u_0000)
        '\u0000' in remoteMfiServer -> getString(R.string.remote_server_address_contains_u_0000)
        '\u0000' in remoteMfiToken -> getString(R.string.remote_token_contains_u_0000)
        else -> null
    }
    mfiErrorView?.text = error.orEmpty()
    mfiErrorView?.visibility = if (error == null) View.GONE else View.VISIBLE
    return error == null
}

internal fun CarPlayHostActivity.manualHotspotSettingsError(): String? {
    if (wirelessHotspotMode == WirelessHotspotMode.HOSTAPD) {
        return when {
            hostapdSsid.isBlank() -> getString(R.string.hotspot_ssid_is_required)
            hostapdSsid.encodeToByteArray().size > 32 ->
                getString(R.string.hotspot_ssid_must_be_at_most_32_utf_8_bytes)
            '\u0000' in hostapdSsid -> getString(R.string.hotspot_ssid_contains_u_0000)
            // Line breaks and other control characters would reach the root-run
            // hostapd.conf as extra directives (HostapdConfig.error).
            com.shilapi.xcertplay.network.HostapdConfig.hasControlCharacter(hostapdSsid) ->
                getString(R.string.hotspot_ssid_contains_control_character)
            hostapdChannel !in 1..13 -> getString(R.string.hostapd_channel_must_be_1_13)
            '\u0000' in hostapdPassphrase -> getString(R.string.hotspot_password_contains_u_0000)
            com.shilapi.xcertplay.network.HostapdConfig.hasControlCharacter(hostapdPassphrase) ->
                getString(R.string.hotspot_password_contains_control_character)
            hostapdPassphrase.encodeToByteArray().size !in 8..63 ->
                getString(R.string.wpa2_wpa3_password_must_be_8_63_characters)
            else -> null
        }
    }
    if (wirelessHotspotMode == WirelessHotspotMode.EXISTING_WIFI) {
        val error = com.shilapi.xcertplay.orchestration.ManualHotspotValidation.error(existingWifiSsid, existingWifiPassphrase)
        return error?.let { getString(it.messageResource()) }
    }
    if (wirelessHotspotMode != WirelessHotspotMode.MANUAL) return null
    return when {
        manualHotspotSsid.isBlank() -> getString(R.string.hotspot_ssid_is_required)
        manualHotspotSsid.encodeToByteArray().size > 32 ->
            getString(R.string.hotspot_ssid_must_be_at_most_32_utf_8_bytes)
        '\u0000' in manualHotspotSsid -> getString(R.string.hotspot_ssid_contains_u_0000)
        manualHotspotChannel !in 0..196 -> getString(R.string.channel_must_be_0_or_1_196)
        manualHotspotChannel != 0 &&
            !isManualHotspotChannelCompatible(manualHotspotBand, manualHotspotChannel) ->
            getString(R.string.channel_is_not_valid_for_the_selected_band)
        '\u0000' in manualHotspotPassphrase -> getString(R.string.hotspot_password_contains_u_0000)
        manualHotspotSecurity == ManualHotspotSecurity.OPEN &&
            manualHotspotPassphrase.isNotEmpty() ->
            getString(R.string.password_must_be_empty_when_security_is_open)
        manualHotspotSecurity != ManualHotspotSecurity.OPEN &&
            manualHotspotPassphrase.length !in 8..63 ->
            getString(R.string.wpa2_wpa3_password_must_be_8_63_characters)
        else -> null
    }
}

internal fun CarPlayHostActivity.validateManualHotspotSettings(): Boolean {
    val error = manualHotspotSettingsError()
    existingWifiErrorView?.text = if (wirelessHotspotMode == WirelessHotspotMode.EXISTING_WIFI) error.orEmpty() else ""
    existingWifiErrorView?.visibility = if (wirelessHotspotMode == WirelessHotspotMode.EXISTING_WIFI && error != null) View.VISIBLE else View.GONE
    hostapdErrorView?.text = if (wirelessHotspotMode == WirelessHotspotMode.HOSTAPD) error.orEmpty() else ""
    hostapdErrorView?.visibility = if (wirelessHotspotMode == WirelessHotspotMode.HOSTAPD && error != null) View.VISIBLE else View.GONE
    manualHotspotErrorView?.text = if (wirelessHotspotMode == WirelessHotspotMode.MANUAL) error.orEmpty() else ""
    manualHotspotErrorView?.visibility = if (wirelessHotspotMode == WirelessHotspotMode.MANUAL && error != null) View.VISIBLE else View.GONE
    return error == null
}

internal fun CarPlayHostActivity.hotspotModeLabel(mode: WirelessHotspotMode): String = when (mode) {
    WirelessHotspotMode.WIFI_P2P -> getString(R.string.wi_fi_p2p_5_ghz)
    WirelessHotspotMode.LOCAL_ONLY_HOTSPOT -> getString(R.string.localonlyhotspot)
    WirelessHotspotMode.MANUAL -> getString(R.string.manual_hotspot)
    WirelessHotspotMode.EXISTING_WIFI -> getString(R.string.existing_wifi_title)
    WirelessHotspotMode.HOSTAPD -> getString(R.string.hotspot_mode_hostapd)
}

internal fun CarPlayHostActivity.updateHotspotStatus(status: CarPlayStatus) {
    if (!wirelessEnabled) return
    hotspotStatus = when (status) {
        CarPlayStatus.StartingHotspot -> CarPlayHostActivity.HotspotStatus(state = getString(R.string.starting))
        is CarPlayStatus.HotspotReady -> CarPlayHostActivity.HotspotStatus(
            state = getString(R.string.ready),
            ssid = status.ssid,
            band = status.band,
            channel = status.channel,
            backend = status.backend,
        )
        CarPlayStatus.WaitingForPairedIphone ->
            hotspotStatus.copy(state = getString(R.string.waiting_for_paired_iphone))
        CarPlayStatus.ConnectingBluetooth ->
            hotspotStatus.copy(state = getString(R.string.connecting_bluetooth))
        CarPlayStatus.RunningWireless ->
            hotspotStatus.copy(state = getString(R.string.running))
        CarPlayStatus.WirelessActive, CarPlayStatus.WirelessActiveFallback ->
            hotspotStatus.copy(state = getString(R.string.active))
        CarPlayStatus.AttachingNetwork ->
            hotspotStatus.copy(state = getString(R.string.starting_airplay_service))
        is CarPlayStatus.Failed -> hotspotStatus.copy(state = getString(R.string.error))
        else -> return
    }
    updateHotspotStatusBlock()
}

internal fun CarPlayHostActivity.updateHotspotStatusBlock() {
    if (!wirelessEnabled) {
        hotspotStatusView?.text = getString(R.string.wireless_hotspot_off)
        return
    }
    val status = hotspotStatus
    hotspotStatusView?.text = buildString {
        append(getString(R.string.hotspot_wireless_prefix)).append(status.state)
        status.ssid?.let { append(getString(R.string.hotspot_ssid_prefix)).append(it) }
        status.backend?.let { append(getString(R.string.hotspot_backend_prefix)).append(it) }
        status.band?.let { append(getString(R.string.hotspot_band_prefix)).append(it) }
        status.channel?.let {
            append(getString(R.string.hotspot_channel_prefix)).append(if (it == 0) getString(R.string.auto_label) else it.toString())
        }
    }
}

internal fun <T> CarPlayHostActivity.settingsChoiceRow(
    label: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelected: (T) -> Unit,
): View = SettingsWidgets.createChoiceRow(
    context = this,
    label = label,
    options = options,
    selected = selected,
    theme = menuTheme(isOverlay = false),
    onSelected = onSelected,
).container

internal fun CarPlayHostActivity.updateResolutionMenu() {
    resolutionValueView?.text = "${displayScalePercent}%"
    val native = activeDisplaySize ?: currentActivitySize()
    val resolution = if (native == null) {
        getString(R.string.handshake_resolution_waiting_for_display)
    } else {
        val negotiated = CarPlayDisplayScale.applyPercent(
            AirPlayDisplayConfig(
                widthPixels = native.width,
                heightPixels = native.height,
                widthPhysicalMm = widthPhysicalMm,
                fps = fps,
            ),
            displayScalePercent,
        )
        "${getString(R.string.resolution_handshake_prefix)}${native.width} x ${native.height} -> " +
            "${negotiated.widthPixels} x ${negotiated.heightPixels}"
    }
    val transport = if (!hevcEnabled) {
        "H.264"
    } else {
        "HEVC (H.265, ${if (hevcSoftwareDecoderEnabled) "software" else "hardware"})"
    }
    val fullscreen = buildString {
        append(if (hideTopBar) getString(R.string.fullscreen_top_hidden) else getString(R.string.fullscreen_top_shown))
        append(", ")
        append(if (hideBottomBar) getString(R.string.fullscreen_bottom_hidden) else getString(R.string.fullscreen_bottom_shown))
    }
    resolutionPreviewView?.text = buildString {
        append(resolution).append('\n')
        append(getString(R.string.preview_identity)).append(normalizedManufacturer()).append(" / ")
            .append(normalizedModel()).append('\n')
        append(getString(R.string.preview_oem_label)).append(oemLabel.ifBlank { getString(R.string.preview_empty) }).append('\n')
        append(getString(R.string.preview_frame_rate)).append(fps).append(" fps\n")
        append(getString(R.string.preview_detected_maximum))
            .append(maximumDetectedWidthPixels).append(" x ")
            .append(maximumDetectedHeightPixels).append(" px\n")
        append(getString(R.string.preview_physical_reference))
            .append(
                when (physicalSizeBasis) {
                    AirPlayPhysicalSizeBasis.WIDTH -> getString(R.string.basis_widest_width)
                    AirPlayPhysicalSizeBasis.HEIGHT -> getString(R.string.basis_longest_height)
                },
            )
            .append(" = ").append(widthPhysicalMm).append(" mm\n")
        native?.let { size ->
            val physical = resolvePhysicalSize(size)
            append(getString(R.string.preview_carplay_physical_size))
                .append(physical.widthMm).append(" x ")
                .append(physical.heightMm).append(" mm\n")
        }
        append(getString(R.string.preview_driving_side)).append(if (rightHandDrive) getString(R.string.driving_side_right) else getString(R.string.driving_side_left)).append('\n')
        append(getString(R.string.preview_fullscreen)).append(fullscreen).append('\n')
        append(getString(R.string.preview_video_transport)).append(transport).append('\n')
        append(getString(R.string.preview_location_reporting))
            .append(if (locationReportingEnabled) getString(R.string.enabled_value) else getString(R.string.disabled_value))
            .append('\n')
        if (advancedAudioChannelMappingSupported) {
            append(getString(R.string.preview_audio_channel_mapping))
                .append(if (advancedAudioChannelMapping) getString(R.string.mapping_aaos_buses) else getString(R.string.mapping_mobile_compatible))
                .append('\n')
        }
        append(safeAreaSummary())
    }
}

internal fun CarPlayHostActivity.updateAirPlayIconPreview() {
    val preview = iconPreviewView ?: return
    val customBitmap = AirPlayPersistence.loadCustomAirPlayIconBitmap(this)
    val bitmap = customBitmap ?: BitmapFactory.decodeResource(resources, R.raw.placeholder_icon)
    preview.setImageBitmap(bitmap)
    iconStatusView?.text =
        if (customBitmap != null) getString(R.string.custom_1_1_icon) else getString(R.string.default_placeholder_icon)
}

internal fun CarPlayHostActivity.safeAreaSummary(): String {
    val size = currentActivitySize() ?: return getString(R.string.safe_area_waiting_for_activity_size)
    val mapping = AirPlayPersistence.loadSafeAreaRect(this, size.width, size.height)
    return if (mapping == null) {
        "${getString(R.string.safe_area_full_screen_at)}${size.width} x ${size.height}"
    } else {
        getString(
            R.string.safe_area_mapping_summary,
            mapping.width, mapping.height, mapping.left, mapping.top, size.width, size.height,
        )
    }
}

internal fun CarPlayHostActivity.updateSafeAreaSummary() {
    safeAreaSummaryView?.text = safeAreaSummary()
}

internal fun CarPlayHostActivity.openSafeAreaEditorInternal() {
    val size = currentActivitySize()
    if (size == null) {
        appendLog("Safe area editor is unavailable before display layout")
        return
    }
    val editorView = safeAreaEditorView ?: return
    val initial = AirPlayPersistence.loadSafeAreaRect(this, size.width, size.height)
        ?: AirPlaySafeArea.default(size.width, size.height)
    safeAreaEditSize = size
    safeAreaEditorActive = true
    // Keep the current activity size; changing system bars here would remap the safe area.
    settingsMenu?.visibility = View.GONE
    safeAreaEditor?.visibility = View.VISIBLE
    editorView.setRect(initial, size.width, size.height)
    appendLog(
        "Safe area editor opened for ${size.width}x${size.height}; " +
            "drag the four boundaries",
    )
}

internal fun CarPlayHostActivity.closeSafeAreaEditorInternal() {
    if (!safeAreaEditorActive) return
    safeAreaEditorActive = false
    safeAreaEditSize = null
    safeAreaEditor?.visibility = View.GONE
    settingsMenu?.visibility = View.VISIBLE
    updateSafeAreaSummary()
    updateResolutionMenu()
    appendLog("Safe area editor closed")
}

internal fun CarPlayHostActivity.saveSafeAreaEditorInternal() {
    val size = safeAreaEditSize ?: currentActivitySize() ?: return
    val rect = safeAreaEditorView?.currentRectForSource() ?: return
    rememberSafeAreaBeforeEdit(size)
    AirPlayPersistence.saveSafeAreaRect(this, size.width, size.height, rect)
    appendLog(
        "Safe area saved for ${size.width}x${size.height}: " +
            "${rect.width}x${rect.height} at (${rect.left}, ${rect.top})",
    )
    closeSafeAreaEditor()
}

internal fun CarPlayHostActivity.resetSafeAreaForCurrentSizeInternal() {
    val size = currentActivitySize()
    if (size == null) {
        appendLog("Safe area reset is unavailable before display layout")
        return
    }
    rememberSafeAreaBeforeEdit(size)
    AirPlayPersistence.clearSafeAreaRect(this, size.width, size.height)
    updateSafeAreaSummary()
    updateResolutionMenu()
    appendLog("Safe area reset to full screen for ${size.width}x${size.height}")
}

internal fun CarPlayHostActivity.rememberSafeAreaBeforeEdit(size: CarPlayHostActivity.DisplaySize) {
    val baseline = settingsBaseline ?: return
    if (!baseline.safeAreaRects.containsKey(size)) {
        baseline.safeAreaRects[size] = AirPlayPersistence.loadSafeAreaRect(this, size.width, size.height)
    }
}

internal fun CarPlayHostActivity.openSettingsMenuInternal() {
    if (menuOpen) return
    controller?.sendTouch(emptyList())
    loadPersistedSettings()
    settingsBaseline = captureSettingsBaseline()
    // Rebuild controls from saved values so a cancelled edit cannot reappear on reopening.
    settingsMenu?.let { previous ->
        // The old menu may already be detached (hierarchy torn down and rebuilt);
        // a hard cast on a null parent used to crash the process from the gesture
        // handler after repeated opens. Fall back to the content root so the menu
        // still shows instead of crashing.
        val parent = previous.parent as? ViewGroup
            ?: findViewById<ViewGroup>(android.R.id.content)
            ?: return@let
        val index = parent.indexOfChild(previous).takeIf { it >= 0 } ?: parent.childCount
        if (previous.parent === parent) parent.removeView(previous)
        settingsMenu = buildSettingsMenu()
        parent.addView(settingsMenu, index.coerceAtMost(parent.childCount), FrameLayout.LayoutParams(-1, -1))
    }
    menuOpen = true
    gestureOverlay?.visibility = View.GONE
    settingsMenu?.visibility = View.VISIBLE
    safeAreaEditor?.visibility = View.GONE
    updateSafeAreaSummary()
    updateResolutionMenu()
    updateDebugOverlays()
}

internal fun CarPlayHostActivity.openPicturePanelInternal() {
    closePicturePanel()
    val generation = picturePanelGeneration
    val root = videoView?.parent as? FrameLayout ?: return
    controller?.sendTouch(emptyList())
    root.post {
        if (generation != picturePanelGeneration || isFinishing || isDestroyed) return@post
        val panel = CarPlayPicturePanel(
            this,
            adjustmentsAvailable = fallbackVideoView == null,
            close = ::closePicturePanel,
        )
        val availableWidth = (root.width - dp(24)).coerceAtLeast(1)
        val width = minOf(dp(420), if (root.width < dp(800)) availableWidth else (root.width * 0.42f).toInt())
        val height = minOf(dp(540), root.height - dp(24)).coerceAtLeast(1)
        root.addView(
            panel,
            FrameLayout.LayoutParams(width, height, Gravity.END or Gravity.TOP).apply {
                topMargin = dp(12)
                marginEnd = dp(12)
            },
        )
        picturePanel = panel
    }
}

internal fun CarPlayHostActivity.closePicturePanelInternal() {
    ++picturePanelGeneration
    picturePanel?.let { (it.parent as? ViewGroup)?.removeView(it) }
    picturePanel = null
    CarPlayPicture.showOriginal(false)
}

internal fun CarPlayHostActivity.saveSettingsAndReconnectInternal() {
    if (!menuOpen) return
    if (!validateMfiSettings()) return
    if (!validateManualHotspotSettings()) return
    persistMenuSettings()
    settingsBaseline = null
    finishSettingsMenu("Settings saved", reconnect = true)
}

internal fun CarPlayHostActivity.cancelSettingsEditsInternal() {
    if (!menuOpen) return
    restoreSettingsBaseline()
    finishSettingsMenu("Settings changes discarded", reconnect = false)
}

internal fun CarPlayHostActivity.finishSettingsMenuInternal(prefix: String, reconnect: Boolean) {
    if (!menuOpen) return
    menuOpen = false
    settingsMenu?.visibility = View.GONE
    gestureOverlay?.visibility = View.VISIBLE
    settingsGestureHint?.text = getString(R.string.open_diplay_settings_hint, gestureFingerCount)
    updateDebugOverlays()
    logLines.clear()
    appendLog(
        "$prefix; resolution " +
            "${displayScalePercent}% with " +
            (if (hevcEnabled) "HEVC (H.265)" else "H.264") +
            ", MFI ${mfiTargetLabel(mfiTarget)}" +
            ", Wi-Fi session ${hotspotModeLabel(wirelessHotspotMode)}",
    )
    val failure = failurePendingAfterMenu
    failurePendingAfterMenu = null
    val recoveryPending = recoveryPendingAfterMenu || failure != null
    recoveryPendingAfterMenu = false
    val slowRetry = deferredSlowRetryGeneration
    deferredSlowRetryGeneration = null
    if (!reconnect && slowRetry != null && slowRetry == restartGeneration &&
        startupRetryStopped && failure?.startupFailure != WirelessStartupFailure.HOTSPOT_CONFIGURATION &&
        failure?.wifiResetRequired != true
    ) {
        retryAfterExhaustion(slowRetry)
        return
    }
    if (reconnect) {
        startupRetryBudget.manualRetry()
        startupRetryStopped = false
    }
    if (failure?.startupFailure != null && !reconnect) {
        createStatusReporter(restartGeneration)(failure)
    } else if (failure?.wifiResetRequired == true && (!reconnect || wirelessEnabled)) {
        createStatusReporter(restartGeneration)(failure)
    } else if (handshakeResetInProgress) {
        startAfterHandshakeReset = true
    } else if ((reconnect || recoveryPending) && controller != null) {
        restartCarPlay(if (reconnect) "Settings saved; reconnecting" else "Connection lost while settings were open; reconnecting")
    } else {
        maybeStartCarPlay()
    }
}

@androidx.annotation.RequiresApi(Build.VERSION_CODES.LOLLIPOP)
private object OverlayApi21 {
    fun hideSwitchText(view: Switch) {
        view.showText = false
        view.textOn = ""
        view.textOff = ""
    }
}
