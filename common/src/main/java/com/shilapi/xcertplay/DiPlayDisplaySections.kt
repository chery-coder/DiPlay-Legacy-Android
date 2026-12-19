// SPDX-License-Identifier: AGPL-3.0-only
// UI copy and visual language adapted from DiAuto. See docs/THIRD_PARTY_NOTICES.md.
package com.shilapi.xcertplay

import android.content.Intent
import android.view.View
import android.widget.*
import com.shilapi.xcertplay.airplay.CarPlayDisplayScale
import com.shilapi.xcertplay.host.R

internal fun DiPlayActivity.addDisplaySections(content: LinearLayout) {
    filteredSection(content, SettingsSection.DISPLAY_AND_PERFORMANCE,
        getString(R.string.display_and_performance), R.drawable.ic_dp_display) { card ->
        val nightModes = CarPlayNightMode.entries
        val nightMode = AirPlayPersistence.loadCarPlayNightMode(this)
        val ambientControls = column().apply {
            visibility = if (nightMode == CarPlayNightMode.AMBIENT) View.VISIBLE else View.GONE
        }
        val scheduleControls = column().apply {
            visibility = if (nightMode == CarPlayNightMode.SCHEDULE) View.VISIBLE else View.GONE
        }
        val amapControls = column().apply {
            visibility = if (nightMode == CarPlayNightMode.AMAP) View.VISIBLE else View.GONE
        }
        choice(
            card,
            getString(R.string.carplay_night_mode),
            nightModeLabels(),
            nightModes.indexOf(nightMode),
            reconnects = false,
        ) { index ->
            AirPlayPersistence.saveCarPlayNightMode(this, nightModes[index])
            ambientControls.visibility = if (nightModes[index] == CarPlayNightMode.AMBIENT) View.VISIBLE else View.GONE
            scheduleControls.visibility = if (nightModes[index] == CarPlayNightMode.SCHEDULE) View.VISIBLE else View.GONE
            amapControls.visibility = if (nightModes[index] == CarPlayNightMode.AMAP) View.VISIBLE else View.GONE
            if (AirPlayPersistence.loadAppThemeMode(this) == AppThemeMode.CARPLAY) render()
        }
        card.addView(label(getString(R.string.carplay_night_hint), 14, MUTED))
        card.addView(label(getString(R.string.carplay_night_time_note), 14, MUTED).apply {
            setPadding(0, 0, 0, dp(18))
        })
        ambientControls.addView(label(getString(R.string.carplay_night_ambient_hint), 14, MUTED).apply {
            setPadding(0, 0, 0, dp(18))
        })
        ambientLightThresholdControl(ambientControls)
        nightDelaySettingControl(ambientControls, R.string.ambient_delay_title, R.string.ambient_delay_hint,
            0..60, 2, R.string.ambient_delay_summary, { AirPlayPersistence.loadAmbientDelaySeconds(this) },
            save = { AirPlayPersistence.saveAmbientDelaySeconds(this, it) })
        card.addView(ambientControls)
        scheduleControls.addView(label(getString(R.string.carplay_night_schedule_hint), 14, MUTED).apply {
            setPadding(0, 0, 0, dp(18))
        })
        scheduleTimeControl(scheduleControls, start = true)
        scheduleTimeControl(scheduleControls, start = false)
        card.addView(scheduleControls)
        amapControls.addView(label(getString(R.string.carplay_night_amap_hint), 14, MUTED).apply {
            setPadding(0, 0, 0, dp(18))
        })
        card.addView(amapControls)
        val appThemeModes = AppThemeMode.entries
        choice(
            card,
            getString(R.string.settings_app_theme),
            appThemeLabels(),
            appThemeModes.indexOf(AirPlayPersistence.loadAppThemeMode(this)),
            reconnects = false,
        ) { index ->
            AirPlayPersistence.saveAppThemeMode(this, appThemeModes[index])
            render()
        }
        card.addView(label(getString(R.string.settings_app_theme_description), 14, MUTED).apply {
            setPadding(0, 0, 0, dp(18))
        })
        val timeWindowEnabled = AirPlayPersistence.loadAppThemeTimeWindow(this)
        toggle(card, getString(R.string.settings_app_theme_time_window), getString(R.string.settings_app_theme_time_window_description),
            timeWindowEnabled) { enabled ->
            AirPlayPersistence.saveAppThemeTimeWindow(this, enabled)
            render()
        }
        val timeWindowControls = column().apply {
            visibility = if (timeWindowEnabled) View.VISIBLE else View.GONE
        }
        themeWindowTimeControl(timeWindowControls, start = true)
        themeWindowTimeControl(timeWindowControls, start = false)
        card.addView(timeWindowControls)
        card.addView(button(getString(R.string.picture_adjustments), false) {
            startActivity(Intent(this, CarPlayHostActivity::class.java)
                .putExtra("picture_controls", true).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        }, matchButton(0, 56).apply { bottomMargin = dp(24) })
        carPlaySizeControl(card)
        resolutionSettingControl(
            card, R.string.resolution, R.string.custom_resolution_hint,
            CarPlayDisplayScale.MIN_PERCENT..CarPlayDisplayScale.MAX_PERCENT, 100,
            R.string.custom_resolution_summary,
            { AirPlayPersistence.loadDisplayScalePercent(this) }, reconnects = true,
            save = { AirPlayPersistence.saveDisplayScalePercent(this, it) },
        )
        choice(card, getString(R.string.frame_rate), listOf(
            getString(R.string.s_15_fps_lightest_load),
            getString(R.string.s_30_fps_lighter_load),
            getString(R.string.s_45_fps_balanced),
            getString(R.string.s_60_fps_smoother_motion),
        ), when (AirPlayPersistence.loadFps(this)) {
            15 -> 0; 45 -> 2; 60 -> 3; else -> 1
        }) { AirPlayPersistence.saveFps(this, listOf(15, 30, 45, 60)[it]) }
        carPlayDockControl(card)
        toggle(card, getString(R.string.settings_dock_auto_hide),
            getString(R.string.settings_dock_auto_hide_description),
            AirPlayPersistence.loadDockAutoHide(this)) {
            AirPlayPersistence.saveDockAutoHide(this, it)
        }
        toggle(card, getString(R.string.settings_force_square_corners),
            getString(R.string.settings_force_square_corners_description),
            AirPlayPersistence.loadForceSquareCorners(this)) {
            AirPlayPersistence.saveForceSquareCorners(this, it)
            markReconnectNeeded()
        }
        val customSafeArea = AirPlayPersistence.loadCustomSafeAreaInsets(this)
        card.addView(button(
            "${getString(R.string.settings_safe_area_insets)} · ${safeAreaInsetsSummary(customSafeArea)}",
            false,
        ) {
            showSafeAreaInsetsDialog()
        }, matchButton(12, 60))
        card.addView(label(getString(R.string.settings_safe_area_insets_description), 14, MUTED).apply {
            setPadding(0, 0, 0, dp(12))
        })
        addSystemBarControls(
            hideTopBar = AirPlayPersistence.loadHideTopBar(this),
            hideBottomBar = AirPlayPersistence.loadHideBottomBar(this),
            onHideTopBarChanged = { AirPlayPersistence.saveHideTopBar(this, it) },
            onHideBottomBarChanged = { AirPlayPersistence.saveHideBottomBar(this, it) },
        ) { label, checked, onChanged ->
            toggle(card, getString(label), getString(R.string.hide_the_car_s_system_bars_while_carplay_is_open), checked, save = onChanged)
        }
        toggle(card, getString(R.string.adapt_pip_resolution), getString(R.string.adapt_pip_resolution_description), AirPlayPersistence.loadAdaptPipResolution(this)) {
            AirPlayPersistence.saveAdaptPipResolution(this, it)
        }
        card.addView(button("${getString(R.string.settings_interface_size)} · ${InterfaceSize.displayName(this, InterfaceSize.preference(this))}", false) {
            InterfaceSize.showPicker(this)
        }, matchButton(12, 60))
        card.addView(label(getString(R.string.settings_interface_size_hint), 14, MUTED))
    }
}
