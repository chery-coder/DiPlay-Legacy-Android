// SPDX-License-Identifier: AGPL-3.0-only
// UI copy and visual language adapted from DiAuto. See docs/THIRD_PARTY_NOTICES.md.
package com.shilapi.xcertplay

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import com.shilapi.xcertplay.compat.isRealSdkAtLeast
import android.view.Gravity
import android.view.View
import android.widget.*
import com.shilapi.xcertplay.hud.BydOutputSettings
import com.shilapi.xcertplay.DiPlayActivity.Companion.RIPPLE
import com.shilapi.xcertplay.DiPlayActivity.Companion.SETTINGS_BLOCK_GAP_DP
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.orchestration.WirelessHotspotMode

// Only the category scrolls, so the rail keeps showing where the driver is.
internal fun DiPlayActivity.expandedSettingsShell(header: View, categoryScroll: ScrollView): LinearLayout = column().apply {
    setBackgroundColor(BG)
    setPadding(dp(32), dp(24), dp(32), 0)
    addView(header)
    addView(space(24))
    addView(reconnectBar(), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(SETTINGS_BLOCK_GAP_DP) })
    val split = row().apply { gravity = Gravity.TOP }
    // The rail scrolls on its own only when the window is too short for every destination.
    split.addView(ScrollView(this@expandedSettingsShell).apply {
        addView(settingsRail())
        settingsRailScroll = this
    },
        LinearLayout.LayoutParams(dp(SettingsLayoutPolicy.railWidthDp(resources.configuration.fontScale)), -2))
    split.addView(space(24), LinearLayout.LayoutParams(dp(24), 1))
    split.addView(categoryScroll, LinearLayout.LayoutParams(0, -1, 1f))
    addView(split, LinearLayout.LayoutParams(-1, 0, 1f))
}

internal fun DiPlayActivity.settingsRail(): LinearLayout = column().apply {
    background = rounded(SURFACE, BORDER)
    setPadding(dp(12), dp(12), dp(12), dp(12))
    SettingsCategory.entries.forEach { category ->
        addView(settingsRailDestination(category), matchButton(0, 52).apply {
            bottomMargin = dp(8)
        })
    }
}

internal fun DiPlayActivity.settingsRailDestination(category: SettingsCategory): View {
    val selected = settingsCategory == category
    val title = settingsCategoryTitle(category)
    return row().apply {
        gravity = Gravity.CENTER_VERTICAL
        isClickable = true
        isFocusable = true
        isSelected = selected
        if (isRealSdkAtLeast(Build.VERSION_CODES.M)) foreground = focusRing(12)
        contentDescription = getString(R.string.settings_open_category, title)
        background = compatibleRipple(
            ColorStateList.valueOf(RIPPLE),
            GradientDrawable().apply {
                setColor(if (selected) RAIL_SELECTED else Color.TRANSPARENT)
                cornerRadius = dp(12).toFloat()
                if (selected) setStroke(dp(1), RAIL_SELECTED_BORDER)
            },
            null,
        )
        setPadding(dp(8), 0, dp(12), 0)
        addView(View(this@settingsRailDestination).apply {
            background = GradientDrawable().apply {
                setColor(if (selected) ACCENT else Color.TRANSPARENT)
                cornerRadius = dp(2).toFloat()
            }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(4), dp(34)).apply { marginEnd = dp(10) })
        addView(ImageView(this@settingsRailDestination).apply {
            setImageResource(settingsCategoryIcon(category))
            setColorFilter(if (selected) ACCENT else TEXT, android.graphics.PorterDuff.Mode.SRC_IN)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(26), dp(26)).apply { marginEnd = dp(12) })
        addView(label(title, 16, if (selected) ACCENT else TEXT, true),
            LinearLayout.LayoutParams(0, -1, 1f))
        setOnClickListener {
            settingsCategory = category
            render()
        }
    }
}

internal fun DiPlayActivity.settingsCategoryIcon(category: SettingsCategory): Int = when (category) {
    SettingsCategory.OVERVIEW -> R.drawable.ic_dp_overview
    SettingsCategory.CONNECTION -> R.drawable.ic_dp_connection
    SettingsCategory.DISPLAY -> R.drawable.ic_dp_display
    SettingsCategory.AUDIO -> R.drawable.ic_dp_audio
    SettingsCategory.NAVIGATION -> R.drawable.ic_dp_navigation
    SettingsCategory.VEHICLE -> R.drawable.ic_dp_vehicle
    SettingsCategory.DIAGNOSTICS -> R.drawable.ic_dp_diagnostics
    SettingsCategory.ADVANCED -> R.drawable.ic_dp_advanced
}

internal fun DiPlayActivity.settingsCategoryTitle(category: SettingsCategory): String = getString(when (category) {
    SettingsCategory.OVERVIEW -> R.string.settings_overview
    SettingsCategory.CONNECTION -> R.string.connection
    SettingsCategory.DISPLAY -> R.string.settings_display
    SettingsCategory.AUDIO -> R.string.audio
    SettingsCategory.NAVIGATION -> R.string.settings_navigation
    SettingsCategory.VEHICLE -> R.string.settings_vehicle
    SettingsCategory.DIAGNOSTICS -> R.string.diagnostics
    SettingsCategory.ADVANCED -> R.string.settings_advanced
})

internal fun DiPlayActivity.settingsCategoryContent(content: LinearLayout) {
    when (settingsCategory) {
        SettingsCategory.OVERVIEW -> settingsOverview(content)
        SettingsCategory.CONNECTION -> buildConnectionPage(content)
        SettingsCategory.DISPLAY -> buildDisplayPage(content)
        SettingsCategory.AUDIO -> audioSettings(content)
        SettingsCategory.NAVIGATION -> navigationSettings(content)
        SettingsCategory.VEHICLE -> vehicleSettings(content)
        SettingsCategory.DIAGNOSTICS -> diagnosticsSettings(content)
        SettingsCategory.ADVANCED -> advancedSettings(content)
    }
}

internal fun DiPlayActivity.settingsOverview(content: LinearLayout) {
    settingsPageTitle(content, getString(R.string.settings_overview), getString(R.string.settings_overview_subtitle))
    val readiness = card().apply {
        setPadding(dp(20), dp(if (isExpandedSettingsLayout) 16 else 12), dp(20), dp(if (isExpandedSettingsLayout) 16 else 12))
    }
    settingsCatalog.bindReadiness(readiness)
    refreshReadiness()
    content.addView(readiness, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(20) })

    val destinations = listOf(
        SettingsCategory.CONNECTION to R.string.settings_connection_summary,
        SettingsCategory.DISPLAY to R.string.settings_display_summary,
        SettingsCategory.AUDIO to R.string.settings_audio_summary,
        SettingsCategory.NAVIGATION to R.string.settings_navigation_summary,
        SettingsCategory.VEHICLE to R.string.settings_vehicle_summary,
    )
    val twoColumns = isExpandedSettingsLayout && resources.configuration.let {
        SettingsLayoutPolicy.overviewHasTwoColumns(it.screenWidthDp, it.fontScale)
    }
    if (twoColumns) {
        val columns = row().apply { gravity = Gravity.TOP }
        val setup = column()
        setup.addView(settingsSectionHeading(R.string.settings_your_setup))
        destinations.forEach { item ->
            setup.addView(settingsSummaryCard(item.first, getString(item.second)),
                LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
        columns.addView(setup, LinearLayout.LayoutParams(0, -2, 1f))
        columns.addView(space(14), LinearLayout.LayoutParams(dp(14), 1))
        val quick = column()
        quick.addView(settingsSectionHeading(R.string.settings_quick_settings))
        quick.addView(quickSettingsCard())
        columns.addView(quick, LinearLayout.LayoutParams(0, -2, 1f))
        content.addView(columns, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16) })
    } else {
        content.addView(settingsSectionHeading(R.string.settings_your_setup))
        destinations.forEach { item ->
            content.addView(settingsSummaryCard(item.first, getString(item.second)),
                LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
        content.addView(settingsSectionHeading(R.string.settings_quick_settings).apply { setPadding(0, dp(10), 0, dp(8)) })
        content.addView(quickSettingsCard(), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(18) })
    }

    content.addView(settingsUtilitiesCard(), LinearLayout.LayoutParams(-1, -2).apply {
        bottomMargin = dp(SETTINGS_BLOCK_GAP_DP)
    })
    renderSections(content, SettingsInformationArchitecture.sectionsByCategory.getValue(SettingsCategory.OVERVIEW))
}

internal fun DiPlayActivity.currentReadiness() = SettingsReadiness.of(
    setupError = setupError != null,
    active = CarPlayBackgroundSession.active,
    running = CarPlayBackgroundSession.hasSession(),
    wireless = AirPlayPersistence.loadWirelessEnabled(this),
    phoneChosen = DiPlayPreferences.phoneAddress(this) != null,
    hotspotSetupNeeded = AirPlayPersistence.loadWirelessHotspotMode(this) == WirelessHotspotMode.MANUAL &&
        (pendingCarHotspotSetup || hotspotError(storedSsid(), storedPassword()) != null),
)

internal fun DiPlayActivity.refreshReadiness() {
    val card = settingsCatalog.readinessCard ?: return
    val state = currentReadiness()
    if (!settingsCatalog.readinessChanged(state)) return
    card.removeAllViews()
    val title = getString(when (state) {
        SettingsReadiness.SETUP_ERROR, SettingsReadiness.HOTSPOT_SETUP -> R.string.setup_needs_attention
        SettingsReadiness.CONNECTED -> R.string.carplay_connected
        SettingsReadiness.CONNECTING -> R.string.connecting_to_your_iphone
        SettingsReadiness.CHOOSE_IPHONE -> R.string.settings_choose_iphone_title
        SettingsReadiness.READY_WIRELESS, SettingsReadiness.READY_USB -> R.string.ready
    })
    val detail = when (state) {
        SettingsReadiness.SETUP_ERROR -> setupError.orEmpty()
        SettingsReadiness.HOTSPOT_SETUP -> getString(R.string.save_the_name_and_password_from_the_car_s_hotspot_settings)
        SettingsReadiness.CONNECTED -> getString(R.string.settings_ready_connected)
        SettingsReadiness.CONNECTING -> getString(R.string.settings_connecting_description)
        SettingsReadiness.CHOOSE_IPHONE -> getString(R.string.settings_choose_iphone_description)
        SettingsReadiness.READY_WIRELESS -> getString(R.string.settings_ready_wireless, DiPlayPreferences.phoneName(this))
        SettingsReadiness.READY_USB -> getString(R.string.settings_ready_usb)
    }
    val tint = when {
        state.needsAction -> WARNING
        state == SettingsReadiness.CONNECTED -> READY
        else -> TEXT
    }
    card.addView(label(title, 22, tint, true))
    card.addView(label(detail, 15, MUTED).apply { setPadding(0, dp(6), 0, 0) })
    when (state) {
        SettingsReadiness.CHOOSE_IPHONE -> card.addView(button(getString(R.string.settings_choose_iphone_action), true) {
            choosePhone()
        }, matchButton(12, 56))
        SettingsReadiness.SETUP_ERROR, SettingsReadiness.HOTSPOT_SETUP -> card.addView(button(getString(R.string.open_connection_setup), true) {
            openConnectionSetupFromSettings()
        }, matchButton(12, 56))
        else -> Unit
    }
}

internal fun DiPlayActivity.settingsUtilitiesCard(): LinearLayout = card().apply {
    setPadding(0, 0, 0, 0)
    addView(settingsUtilityRow(
        SettingsCategory.DIAGNOSTICS,
        R.drawable.ic_dp_diagnostics,
        getString(R.string.settings_diagnostics_summary),
    ), LinearLayout.LayoutParams(-1, dp(72)))
    addView(View(this@settingsUtilitiesCard).apply { setBackgroundColor(BORDER) },
        LinearLayout.LayoutParams(-1, dp(1)).apply {
            marginStart = dp(16)
            marginEnd = dp(16)
        })
    addView(settingsUtilityRow(
        SettingsCategory.ADVANCED,
        R.drawable.ic_dp_advanced,
        getString(R.string.settings_advanced_subtitle),
        warning = true,
    ), LinearLayout.LayoutParams(-1, dp(72)))
}

internal fun DiPlayActivity.settingsUtilityRow(
    category: SettingsCategory,
    icon: Int,
    description: String,
    warning: Boolean = false,
): LinearLayout = row().apply {
    val tint = if (warning) WARNING else ACCENT
    gravity = Gravity.CENTER_VERTICAL
    isClickable = true
    isFocusable = true
    contentDescription = getString(R.string.settings_open_category, settingsCategoryTitle(category))
    if (isRealSdkAtLeast(Build.VERSION_CODES.M)) {
        foreground = android.graphics.drawable.LayerDrawable(arrayOf<android.graphics.drawable.Drawable>(
            android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(RIPPLE), null, null), focusRing(12)))
    }
    setPadding(dp(16), 0, dp(16), 0)
    addView(ImageView(this@settingsUtilityRow).apply {
        setImageResource(icon)
        setColorFilter(tint, android.graphics.PorterDuff.Mode.SRC_IN)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }, LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginEnd = dp(14) })
    addView(column().apply {
        addView(label(settingsCategoryTitle(category), 17, if (warning) WARNING else TEXT, true))
        addView(label(description, 13, MUTED).apply { setPadding(0, dp(2), 0, 0) })
    }, LinearLayout.LayoutParams(0, -2, 1f))
    addView(ImageView(this@settingsUtilityRow).apply {
        setImageResource(R.drawable.ic_dp_chevron)
        setColorFilter(ACCENT, android.graphics.PorterDuff.Mode.SRC_IN)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }, LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginStart = dp(12) })
    setOnClickListener {
        settingsCategory = category
        render()
    }
}

internal fun DiPlayActivity.quickSettingsCard(): LinearLayout = card().also(::buildQuickSettings).also(::normalizeSpacing)

internal fun DiPlayActivity.buildQuickSettings(card: LinearLayout): Unit = card.run {
    toggle(this, getString(R.string.connect_when_diplay_opens),
        getString(R.string.default_connection_description),
        DiPlayPreferences.autoConnect(this@buildQuickSettings)) { DiPlayPreferences.saveAutoConnect(this@buildQuickSettings, it) }
    appearanceControl(this)
    toggle(this, getString(R.string.full_screen), getString(R.string.settings_full_screen_description),
        AirPlayPersistence.loadHideTopBar(this@buildQuickSettings) && AirPlayPersistence.loadHideBottomBar(this@buildQuickSettings)) { enabled ->
        AirPlayPersistence.saveHideTopBar(this@buildQuickSettings, enabled)
        AirPlayPersistence.saveHideBottomBar(this@buildQuickSettings, enabled)
    }
    toggle(this, getString(R.string.report_location_to_iphone),
        "${getString(R.string.location_reporting_reconnects)} ${getString(R.string.sends_precise_android_location_as_carplay_gps_data_when_th)}",
        AirPlayPersistence.loadLocationReportingEnabled(this@buildQuickSettings), save = permissions::onLocationReportingChanged)
    Unit
}

internal fun DiPlayActivity.settingsSectionHeading(title: Int) = label(getString(title), 22, TEXT, true).apply {
    setPadding(0, 0, 0, dp(10))
}

internal fun DiPlayActivity.settingsSummaryCard(category: SettingsCategory, summary: String): LinearLayout = card().apply {
    setPadding(dp(16), dp(10), dp(16), dp(10))
    isClickable = true
    isFocusable = true
    if (isRealSdkAtLeast(Build.VERSION_CODES.M)) {
        foreground = android.graphics.drawable.LayerDrawable(arrayOf<android.graphics.drawable.Drawable>(
            android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(RIPPLE), null, null), focusRing(12)))
    }
    contentDescription = getString(R.string.settings_open_category, settingsCategoryTitle(category))
    addView(label(settingsCategoryTitle(category), 17, TEXT, true))
    addView(label(summary, 13, MUTED).apply { setPadding(0, dp(3), 0, 0) })
    setOnClickListener { settingsCategory = category; render() }
}

internal fun DiPlayActivity.settingsPageTitle(content: LinearLayout, title: String, subtitle: String) {
    content.addView(label(title, if (isExpandedSettingsLayout) 34 else 26, TEXT, true))
    content.addView(label(subtitle, 16, MUTED).apply { setPadding(0, dp(6), 0, dp(20)) })
}

internal fun DiPlayActivity.buildConnectionPage(content: LinearLayout) {
    settingsPageTitle(content, getString(R.string.connection), getString(R.string.settings_connection_summary))
    renderSections(content, SettingsInformationArchitecture.sectionsByCategory.getValue(SettingsCategory.CONNECTION))
}

internal fun DiPlayActivity.buildDisplayPage(content: LinearLayout) {
    settingsPageTitle(content, getString(R.string.settings_display), getString(R.string.settings_display_summary))
    renderSections(content, SettingsInformationArchitecture.sectionsByCategory.getValue(SettingsCategory.DISPLAY))
}

internal fun DiPlayActivity.nightModeLabels() = CarPlayNightMode.entries.map { mode ->
    getString(when (mode) {
        CarPlayNightMode.SYSTEM -> R.string.carplay_night_system
        CarPlayNightMode.AMBIENT -> R.string.carplay_night_ambient
        CarPlayNightMode.DAY -> R.string.carplay_night_day
        CarPlayNightMode.NIGHT -> R.string.carplay_night_night
        CarPlayNightMode.SCHEDULE -> R.string.carplay_night_schedule
        CarPlayNightMode.AMAP -> R.string.carplay_night_amap
    })
}

internal fun DiPlayActivity.appThemeLabels() = AppThemeMode.entries.map { mode ->
    getString(when (mode) {
        AppThemeMode.SYSTEM -> R.string.settings_app_theme_system
        AppThemeMode.CARPLAY -> R.string.settings_app_theme_carplay
        AppThemeMode.DARK -> R.string.settings_app_theme_dark
        AppThemeMode.LIGHT -> R.string.settings_app_theme_light
        AppThemeMode.AMAP -> R.string.settings_app_theme_amap
    })
}

internal fun DiPlayActivity.appearanceControl(parent: LinearLayout) {
    val modes = CarPlayNightMode.entries
    choice(parent, getString(R.string.carplay_night_mode), nightModeLabels(),
        modes.indexOf(AirPlayPersistence.loadCarPlayNightMode(this)), reconnects = false) { index ->
        AirPlayPersistence.saveCarPlayNightMode(this, modes[index])
        if (AirPlayPersistence.loadAppThemeMode(this) == AppThemeMode.CARPLAY) render()
    }
}

internal fun DiPlayActivity.audioSettings(content: LinearLayout) {
    settingsPageTitle(content, getString(R.string.audio), getString(R.string.settings_audio_summary))
    renderSections(content, SettingsInformationArchitecture.sectionsByCategory.getValue(SettingsCategory.AUDIO))
}

internal fun DiPlayActivity.navigationSettings(content: LinearLayout) {
    settingsPageTitle(content, getString(R.string.settings_navigation), getString(R.string.settings_navigation_summary))
    renderSections(content, SettingsInformationArchitecture.sectionsByCategory.getValue(SettingsCategory.NAVIGATION))
    // The BYD card is hidden without its receiver; say so instead of leaving a gap.
    if (!BydOutputSettings.available(this)) {
        content.addView(label(getString(R.string.settings_byd_navigation_unavailable), 15, MUTED).apply {
            setPadding(dp(4), 0, dp(4), dp(SETTINGS_BLOCK_GAP_DP))
        })
    }
}

internal fun DiPlayActivity.vehicleSettings(content: LinearLayout) {
    settingsPageTitle(content, getString(R.string.settings_vehicle), getString(R.string.settings_vehicle_summary))
    renderSections(content, SettingsInformationArchitecture.sectionsByCategory.getValue(SettingsCategory.VEHICLE))
    section(content, getString(R.string.settings_advanced), R.drawable.ic_dp_advanced) { card ->
        card.addView(label(getString(R.string.settings_vehicle_description), 16, MUTED))
        card.addView(button(getString(R.string.settings_open_advanced), false) {
            settingsCategory = SettingsCategory.ADVANCED
            render()
        }, matchButton(14, 56))
    }
}

internal fun DiPlayActivity.diagnosticsSettings(content: LinearLayout) {
    settingsPageTitle(content, getString(R.string.diagnostics), getString(R.string.settings_diagnostics_summary))
    renderSections(content, SettingsInformationArchitecture.sectionsByCategory.getValue(SettingsCategory.DIAGNOSTICS))
}

internal fun DiPlayActivity.advancedSettings(content: LinearLayout) {
    settingsPageTitle(content, getString(R.string.settings_advanced), getString(R.string.settings_advanced_subtitle))
    val caution = card().apply {
        addView(label(getString(R.string.settings_advanced_caution_title), 18, WARNING, true))
        addView(label(getString(R.string.settings_advanced_caution_description), 14, MUTED).apply {
            setPadding(0, dp(6), 0, 0)
        })
    }
    content.addView(caution, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(18) })
    renderSections(content, SettingsInformationArchitecture.sectionsByCategory.getValue(SettingsCategory.ADVANCED))
    advancedVehicleDataSettings(content)
}

internal fun DiPlayActivity.advancedVehicleDataSettings(content: LinearLayout) {
    section(content, getString(R.string.settings_vehicle), R.drawable.ic_dp_dashboard) { card ->
        card.addView(button(getString(if (bydVehicleAdvancedExpanded)
            R.string.hide_advanced_vehicle_data else R.string.advanced_vehicle_data), false) {
            bydVehicleAdvancedExpanded = !bydVehicleAdvancedExpanded
            render()
        }, matchButton(0, 56))
        if (bydVehicleAdvancedExpanded) {
            advancedVehicleData(card)
            if (!BydOutputSettings.available(this)) clusterSongSwitch(card)
        }
    }
}
