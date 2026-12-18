// SPDX-License-Identifier: AGPL-3.0-only
// UI copy and visual language adapted from DiAuto. See docs/THIRD_PARTY_NOTICES.md.
package com.shilapi.xcertplay

import android.os.Build
import android.widget.*
import com.shilapi.xcertplay.airplay.CarPlayClusterDisplay
import com.shilapi.xcertplay.airplay.ClusterTurnCardOverlay
import com.shilapi.xcertplay.hud.BydOutputSettings
import com.shilapi.xcertplay.host.R

internal fun DiPlayActivity.addLocationSections(content: LinearLayout) {
    filteredSection(content, SettingsSection.LOCATION,
        getString(R.string.location), R.drawable.ic_dp_navigation) { card ->
        toggle(card, getString(R.string.report_location_to_iphone),
            getString(R.string.sends_precise_android_location_as_carplay_gps_data_when_th),
            AirPlayPersistence.loadLocationReportingEnabled(this), save = permissions::onLocationReportingChanged)
        card.addView(label(getString(R.string.location_reporting_reconnects), 14, MUTED))
    }
    // Cluster video does not require a BYD navigation broadcast receiver.
}

internal fun DiPlayActivity.addNavigationSections(content: LinearLayout) {
    filteredSection(content, SettingsSection.CLUSTER_MAP,
        getString(R.string.carplay_map_on_instrument_cluster_experimental), R.drawable.ic_dp_dashboard) { card ->
        reconnectingToggle(card, getString(R.string.adb_cluster_activity_mode),
            getString(R.string.adb_cluster_activity_description), AirPlayPersistence.loadAdbClusterEnabled(this)) {
            AirPlayPersistence.saveAdbClusterEnabled(this, it)
            ClusterActivityOutput.stopForSettings()
            render()
        }
        val adbCluster = AdbClusterRouter.enabled(this)
        if (adbCluster) {
            card.addView(button(getString(R.string.adb_cluster_authorize), false) { authorizeClusterRouting() }, matchButton(10, 56))
            card.addView(button(getString(R.string.adb_cluster_open), false) { ClusterActivityOutput.retry() }, matchButton(10, 56))
        }
        if (adbCluster && com.shilapi.xcertplay.hud.BydOemClusterNavi.applicable(this)) {
            val holds = com.shilapi.xcertplay.hud.BydOemClusterHold.entries
            card.addView(label(getString(R.string.oem_cluster_map_description), 14, MUTED))
            choice(card, getString(R.string.oem_cluster_map), holds.map { it.localizedLabel(this) },
                holds.indexOf(BydOutputSettings.oemClusterHold(this))) { index ->
                BydOutputSettings.setOemClusterHold(this, holds[index])
                ClusterActivityOutput.stopForSettings()
                markReconnectNeeded()
            }
        }
        val clusterDisplay = ClusterMapPresentation.findDisplay(this)
        val clusterSize = clusterDisplay?.let { ClusterMapPresentation.sizeOf(it) }
        val diLink4 = adbCluster || (clusterDisplay != null && clusterSize != null &&
            DiLink4ClusterDisplay.matches(clusterDisplay.name, clusterSize.x, clusterSize.y))
        val clusterMapEnabled = AirPlayPersistence.loadClusterMapEnabled(this)
        reconnectingToggle(card, getString(R.string.carplay_map_on_instrument_cluster_experimental),
            if (clusterDisplay != null || adbCluster) getString(R.string.shows_the_iphone_s_cluster_map_on_the_instrument_cluster_c)
            else getString(R.string.shows_the_iphone_s_cluster_map_virtual_stream_description),
            clusterMapEnabled) {
            AirPlayPersistence.saveClusterMapEnabled(this, it)
            render()
        }
        // Issue #119: 悬浮小白点，点击打开 DiPlay（部分车机无法添加桌面快捷方式）
        toggle(card, getString(R.string.floating_dot),
            getString(R.string.floating_dot_description),
            AirPlayPersistence.loadFloatingDot(this)) {
            AirPlayPersistence.saveFloatingDot(this, it)
            if (it && !FloatingDotOverlay.permitted(this)) permissions.openOverlayPermission()
            else FloatingDotOverlay.setEnabled(this, it)
            render()
        }
        if (clusterMapEnabled) {
            toggle(card, getString(R.string.center_map_card),
                if (clusterDisplay != null || adbCluster) getString(R.string.center_map_card_description)
                else getString(R.string.center_map_card_virtual_description),
                AirPlayPersistence.loadCenterMapOverlay(this)) {
                AirPlayPersistence.saveCenterMapOverlay(this, it)
                if (it && !CenterMapOverlay.permitted(this)) permissions.openOverlayPermission()
                render()
            }
            if (AirPlayPersistence.loadCenterMapOverlay(this)) {
                toggle(card, getString(R.string.center_map_follows_dashboard), getString(R.string.center_map_follows_dashboard_description),
                    AirPlayPersistence.loadCenterMapFollowsDashboard(this)) {
                    AirPlayPersistence.saveCenterMapFollowsDashboard(this, it)
                }
                toggle(card, getString(R.string.center_map_auto_hide), getString(R.string.center_map_auto_hide_description),
                    AirPlayPersistence.loadCenterMapAutoHide(this)) {
                    AirPlayPersistence.saveCenterMapAutoHide(this, it)
                }
            }
            toggle(card, getString(R.string.launcher_map_sharing), getString(R.string.launcher_map_sharing_description),
                AirPlayPersistence.loadLauncherMapSharing(this)) {
                AirPlayPersistence.saveLauncherMapSharing(this, it)
            }
            if (AirPlayPersistence.loadCenterMapOverlay(this)) {
                val overlay = CenterMapOverlay.permitted(this)
                card.addView(label(if (overlay) getString(R.string.center_map_overlay_allowed)
                    else getString(R.string.center_map_overlay_missing, packageName), 14, if (overlay) MUTED else WARNING))
                val usage = HomeScreenMonitor.hasAccess(this)
                card.addView(label(if (usage) getString(R.string.center_map_auto_hide_active)
                    else getString(R.string.center_map_auto_hide_needed), 14, if (usage) MUTED else WARNING))
                if (!usage) {
                    card.addView(button(getString(R.string.btn_auto_apply_permissions), false) { permissions.autoApplyPermissions() }, matchButton(8, 54))
                }
            }
            if (clusterDisplay != null || adbCluster) {
                if (DiLink51ClusterLayout.supported() && !adbCluster) {
                    val automatic = DiLink51ClusterLayout.automatic(this)
                    toggle(card, getString(R.string.follow_instrument_theme_and_map_card),
                        getString(R.string.show_the_side_map_only_when_its_card_is_open_and_switch_to), automatic) {
                        DiLink51ClusterLayout.saveAutomatic(this, it)
                        render()
                        markReconnectNeeded()
                    }
                    val allowed = Build.VERSION.SDK_INT >= 21 && DiLink51ClusterMonitor.hasAccess(this)
                    card.addView(label(if (allowed) getString(R.string.usage_access_enabled)
                        else getString(R.string.usage_access_setup_needed_for_automatic_mode), 14, if (allowed) MUTED else WARNING))
                    card.addView(actionButton(getString(R.string.automatic_map_setup_adb), false) { permissions.showClusterAccessSetup() }, matchButton(10, 56))
                    if (!automatic) {
                        val themes = DiLink51ClusterLayout.Theme.entries
                        choice(card, getString(R.string.instrument_theme), themes.map { it.localizedLabel(this) }, themes.indexOf(DiLink51ClusterLayout.theme(this))) {
                            DiLink51ClusterLayout.saveTheme(this, themes[it])
                            markReconnectNeeded()
                        }
                        card.addView(label(getString(R.string.manual_mode_match_the_cluster_theme_here_the_map_cannot_fo), 14, MUTED))
                    }
                    val contrasts = DiLink51ClusterLayout.Contrast.entries
                    choice(card, getString(R.string.instrument_contrast), contrasts.map { it.localizedLabel(this) }, contrasts.indexOf(DiLink51ClusterLayout.contrast(this))) {
                        DiLink51ClusterLayout.saveContrast(this, contrasts[it])
                        markReconnectNeeded()
                    }
                } else {
                    if (diLink4) clusterSafeAreaControls(card)
                    val sizes = CarPlayClusterDisplay.scalePresets
                    val contents = CarPlayClusterDisplay.Content.entries
                    val content = AirPlayPersistence.loadClusterContent(this)
                    val customCard = CarPlayClusterDisplay.usesCustomTurnCard(content)
                    val officialCardOnly = content == CarPlayClusterDisplay.Content.TURN_CARD
                    choice(card, getString(R.string.dashboard_shows), listOf(
                        getString(R.string.dashboard_content_map),
                        getString(R.string.dashboard_content_turn_card),
                        getString(R.string.dashboard_content_map_with_turn_card),
                        getString(R.string.dashboard_content_map_with_custom_turn_card),
                    ), contents.indexOf(content).coerceAtLeast(0), reconnects = false) {
                        val next = contents[it]
                        val request = ++clusterContentRequestVersion
                        AirPlayPersistence.saveClusterContent(this, next)
                        render()
                        if (content.url != next.url) {
                            // The iPhone's own contents switch live. DiPlay's card over the map, and the
                            // DiLink 5.1 layout (always the map), are set up at connection, so they reconnect.
                            val controller = CarPlayBackgroundSession.snapshot()?.controller
                            if (customCard || CarPlayClusterDisplay.usesCustomTurnCard(next) ||
                                DiLink51ClusterLayout.supported() || controller == null) {
                                markReconnectNeeded()
                            } else controller.showDashboardContent(next.url) { applied ->
                                runOnUiThread {
                                    if (!applied && request == clusterContentRequestVersion &&
                                        !isFinishing && !isDestroyed &&
                                        AirPlayPersistence.loadClusterContent(this) == next &&
                                        CarPlayBackgroundSession.snapshot()?.controller === controller) {
                                        markReconnectNeeded()
                                    }
                                }
                            }
                        }
                    }
                    if (customCard) {
                        card.addView(overlaySliderRow(
                            getString(R.string.turn_card_overlay_size),
                            ClusterTurnCardOverlay.sizePercents,
                            AirPlayPersistence.loadClusterTurnCardOverlaySizePercent(this),
                        ) { it -> getString(R.string.turn_card_overlay_size_option, it) }
                            .also { it.onSave = { v -> AirPlayPersistence.saveClusterTurnCardOverlaySizePercent(this, v) } })
                        card.addView(overlaySliderRow(
                            getString(R.string.turn_card_overlay_opacity),
                            ClusterTurnCardOverlay.opacityPercents,
                            AirPlayPersistence.loadClusterTurnCardOpacityPercent(this),
                        ) { it -> getString(R.string.turn_card_overlay_opacity_option, it) }
                            .also { it.onSave = { v -> AirPlayPersistence.saveClusterTurnCardOpacityPercent(this, v) } })
                        card.addView(overlaySliderRow(
                            getString(R.string.turn_card_overlay_horizontal),
                            ClusterTurnCardOverlay.xPercents,
                            AirPlayPersistence.loadClusterTurnCardOverlayXPercent(this),
                        ) { it -> overlayOffsetLabel(it, getString(R.string.marker_left), getString(R.string.marker_right), 50) }
                            .also { it.onSave = { v -> AirPlayPersistence.saveClusterTurnCardOverlayXPercent(this, v) } })
                        card.addView(overlaySliderRow(
                            getString(R.string.turn_card_overlay_vertical),
                            ClusterTurnCardOverlay.yPercents,
                            AirPlayPersistence.loadClusterTurnCardOverlayYPercent(this),
                        ) { it -> overlayOffsetLabel(it, getString(R.string.marker_up), getString(R.string.marker_down), 40) }
                            .also { it.onSave = { v -> AirPlayPersistence.saveClusterTurnCardOverlayYPercent(this, v) } })
                        card.addView(button(getString(R.string.reset_turn_card_overlay), false) {
                            AirPlayPersistence.saveClusterTurnCardOverlayXPercent(this, ClusterTurnCardOverlay.DEFAULT_X_PERCENT)
                            AirPlayPersistence.saveClusterTurnCardOverlayYPercent(this, ClusterTurnCardOverlay.DEFAULT_Y_PERCENT)
                            render()
                        }, matchButton(10, 56))
                        card.addView(label(getString(R.string.turn_card_overlay_note), 14, MUTED))
                    }
                    val turnCard = officialCardOnly
                    if (!diLink4) {
                        choice(card, getString(if (turnCard) R.string.turn_card_size else R.string.cluster_map_size),
                            listOf(getString(R.string.cluster_size_standard), getString(R.string.cluster_size_larger), getString(R.string.cluster_size_largest), getString(R.string.cluster_size_smallest)),
                            sizes.indexOf(AirPlayPersistence.loadClusterMapScalePercent(this)).coerceAtLeast(0)) {
                            AirPlayPersistence.saveClusterMapScalePercent(this, sizes[it])
                        }
                    }
                    if (!diLink4 || AirPlayPersistence.loadClusterSafeAreaRect(this) == null) {
                        val across = CarPlayClusterDisplay.horizontalSteps.toList()
                        choice(card, getString(if (turnCard) R.string.turn_card_horizontal else R.string.car_marker_horizontal), across.map { markerStepLabel(it, getString(R.string.marker_left), getString(R.string.marker_right)) },
                            across.indexOf(AirPlayPersistence.loadClusterMarkerHorizontalStep(this)).coerceAtLeast(0)) {
                            AirPlayPersistence.saveClusterMarkerHorizontalStep(this, across[it])
                        }
                        val upDown = CarPlayClusterDisplay.verticalSteps.toList()
                        choice(card, getString(if (turnCard) R.string.turn_card_vertical else R.string.car_marker_vertical), upDown.map { markerStepLabel(it, getString(R.string.marker_up), getString(R.string.marker_down)) },
                            upDown.indexOf(AirPlayPersistence.loadClusterMarkerVerticalStep(this)).coerceAtLeast(0)) {
                            AirPlayPersistence.saveClusterMarkerVerticalStep(this, upDown[it])
                        }
                        card.addView(button(getString(if (turnCard) R.string.reset_turn_card_to_centre else R.string.reset_car_marker_to_centre), false) {
                            AirPlayPersistence.saveClusterMarkerHorizontalStep(this, 0)
                            AirPlayPersistence.saveClusterMarkerVerticalStep(this, 0)
                            render()
                            markReconnectNeeded()
                        }, matchButton(10, 56))
                    }
                    if (!diLink4) {
                        toggle(card, getString(R.string.dashboard_map_only_in_small_and_full_navi),
                            getString(R.string.dashboard_map_only_in_small_and_full_navi_description),
                            BydOutputSettings.clusterStreamPause(this)) {
                            BydOutputSettings.setClusterStreamPause(this, it)
                            if (it) checkAdbState(mayAsk = true)
                        }
                    }
                }
            }
        }
    }
    if (BydOutputSettings.available(this)) filteredSection(content, SettingsSection.BYD_NAVIGATION,
        getString(R.string.byd_navigation), R.drawable.ic_dp_navigation) { card ->
        toggle(card, getString(R.string.navigation_on_hud_and_instrument_cluster),
            getString(R.string.show_phone_navigation_arrows_distance_and_street_names_on),
            com.shilapi.xcertplay.hud.BydOutputSettings.enabled(this)) { com.shilapi.xcertplay.hud.BydOutputSettings.setEnabled(this, it) }
        if (BydOutputSettings.standaloneHudAvailable(this)) {
            toggle(card, getString(R.string.song_on_hud), getString(R.string.song_on_hud_description),
                BydOutputSettings.hudSong(this)) { BydOutputSettings.setHudSong(this, it) }
        }
        clusterSongSwitch(card)
    }
}
