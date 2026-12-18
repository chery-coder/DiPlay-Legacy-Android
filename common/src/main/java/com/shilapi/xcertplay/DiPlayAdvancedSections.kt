// SPDX-License-Identifier: AGPL-3.0-only
// UI copy and visual language adapted from DiAuto. See docs/THIRD_PARTY_NOTICES.md.
package com.shilapi.xcertplay

import com.shilapi.xcertplay.airplay.RoutePreference
import android.hardware.usb.UsbManager
import android.widget.*
import com.shilapi.xcertplay.autoreceiver.DiAutoReceiver
import com.shilapi.xcertplay.host.R

internal fun DiPlayActivity.addAdvancedSections(content: LinearLayout) {
    filteredSection(content, SettingsSection.EXPERIMENTAL_DISPLAY,
        getString(R.string.settings_experimental_display), R.drawable.ic_dp_display) { card ->
        toggle(card, getString(R.string.settings_harman_fullscreen_experimental),
            getString(R.string.settings_harman_fullscreen_experimental_description),
            AirPlayPersistence.loadHarmanFullscreen(this)) { enabled ->
            AirPlayPersistence.saveHarmanFullscreen(this, enabled)
        }
        // Issue #363: on launchers that keep a dock bar over the
        // picture, the reporter proved that bringing the app task to
        // the front drops the bar without any desktop round-trip. When
        // this is on, the host re-fronts its own task when it detects
        // the squeeze. Applies at the next connection.
        toggle(card, getString(R.string.settings_dock_bar_refront),
            getString(R.string.settings_dock_bar_refront_description),
            AirPlayPersistence.loadDockBarRefront(this)) {
            AirPlayPersistence.saveDockBarRefront(this, it)
            markReconnectNeeded()
        }
        toggle(card, getString(R.string.split_screen_areas), getString(R.string.split_screen_areas_description),
            SplitScreenSettings.enabled(this)) {
            SplitScreenSettings.setEnabled(this, it)
            markReconnectNeeded()
        }
        toggle(card, getString(R.string.carplay_rotation), getString(R.string.carplay_rotation_description),
            CarPlayRotation.enabled(this)) {
            CarPlayRotation.setEnabled(this, it)
            render()
            markReconnectNeeded()
        }
        toggle(card, getString(R.string.side_panel), getString(R.string.side_panel_description), SidePanelSettings.enabled(this)) {
            SidePanelSettings.setEnabled(this, it)
            markReconnectNeeded()
        }
        toggle(card, getString(R.string.settings_legacy_reverse_cold_start),
            getString(R.string.settings_legacy_reverse_cold_start_description),
            AirPlayPersistence.loadLegacyReverseColdStart(this)) { enabled ->
            AirPlayPersistence.saveLegacyReverseColdStart(this, enabled)
        }
        if (CarPlayRotation.enabled(this)) {
            val pictures = CarPlayRotation.Picture.entries
            choice(card, getString(R.string.carplay_rotation_picture), listOf(
                getString(R.string.carplay_rotation_smoother),
                getString(R.string.carplay_rotation_sharper),
            ), pictures.indexOf(CarPlayRotation.picture(this)), reconnects = false) {
                CarPlayRotation.setPicture(this, pictures[it])
                markReconnectNeeded()
            }
        }
    }
    // Opt-in controls that can cost sound or video on some head units.
    filteredSection(content, SettingsSection.ADVANCED_MEDIA,
        getString(R.string.settings_advanced_media), R.drawable.ic_dp_advanced) { card ->
        toggle(card, getString(R.string.efficient_video), getString(R.string.use_hevc_leave_off_for_the_widest_head_unit_compatibility), AirPlayPersistence.loadHevcEnabled(this)) { AirPlayPersistence.saveHevcEnabled(this, it); markReconnectNeeded() }
        toggle(card, getString(R.string.smooth_video), getString(R.string.smooth_video_description),
            AirPlayPersistence.loadSmoothVideo(this)) {
            AirPlayPersistence.saveSmoothVideo(this, it)
            reconnectIfRunning()
        }
        toggle(card, getString(R.string.settings_direct_surface_view),
            getString(R.string.settings_direct_surface_view_description),
            AirPlayPersistence.loadDirectSurfaceView(this)) {
            AirPlayPersistence.saveDirectSurfaceView(this, it)
            reconnectIfRunning()
        }
        toggle(card, getString(R.string.call_echo_cancellation), getString(R.string.call_echo_cancellation_description),
            AirPlayPersistence.loadCallEchoCancellation(this)) {
            AirPlayPersistence.saveCallEchoCancellation(this, it)
            markReconnectNeeded()
        }
        toggle(card, getString(R.string.call_voice_filter), getString(R.string.call_voice_filter_description),
            AirPlayPersistence.loadCallVoiceFilter(this)) {
            AirPlayPersistence.saveCallVoiceFilter(this, it)
            markReconnectNeeded()
        }
        toggle(card, getString(R.string.settings_call_mic_compatibility),
            getString(R.string.settings_call_mic_compatibility_description),
            AirPlayPersistence.loadCallMicCompatibility(this)) {
            AirPlayPersistence.saveCallMicCompatibility(this, it)
            markReconnectNeeded()
        }
        audioFocusControls(card)
        if (resources.getBoolean(R.bool.config_advanced_audio_channel_mapping)) {
            toggle(card, getString(R.string.advanced_audio_channel_mapping),
                getString(R.string.use_usage_content_type_routing_instead_of_stream_type),
                AirPlayPersistence.loadAdvancedAudioChannelMapping(this)) {
                AirPlayPersistence.saveAdvancedAudioChannelMapping(this, it)
                markReconnectNeeded()
            }
        }
        toggle(card, getString(R.string.main_buffered_audio), getString(R.string.main_buffered_audio_description),
            AirPlayPersistence.loadMainBufferedAudio(this)) {
            AirPlayPersistence.saveMainBufferedAudio(this, it)
            reconnectIfRunning()
        }
        // IKTCRS §5 R1: automatic audio stall recovery (experimental)
        toggle(
            card,
            getString(R.string.settings_audio_recovery_experimental),
            getString(R.string.settings_audio_recovery_description),
            AirPlayPersistence.loadAudioRecoveryEnabled(this),
        ) {
            AirPlayPersistence.saveAudioRecoveryEnabled(this, it)
        }
        var carBluetoothAudioSwitch: android.widget.Switch? = null
        var carBluetoothAudioGuard = false
        carBluetoothAudioSwitch = toggle(card, getString(R.string.settings_car_bluetooth_audio), getString(R.string.settings_car_bluetooth_audio_description),
            AirPlayPersistence.loadCarBluetoothAudio(this)) { enabled ->
            if (carBluetoothAudioGuard) return@toggle
            if (enabled && usbBluetoothDonglePresent()) {
                // The USB dongle has no A2DP sink: with a dongle (the usual sign the car's own
                // Bluetooth cannot play audio) this feature would leave the driver with no sound
                // at all. Revert the switch and warn first; enable only on explicit confirm.
                carBluetoothAudioGuard = true
                carBluetoothAudioSwitch?.isChecked = false
                carBluetoothAudioGuard = false
                themedAlertDialogBuilder()
                    .setTitle(getString(R.string.settings_car_bluetooth_audio))
                    .setMessage(getString(R.string.settings_car_bluetooth_audio_dongle_warning))
                    .setPositiveButton(getString(R.string.settings_car_bluetooth_audio_enable_anyway)) { _, _ ->
                        AirPlayPersistence.saveCarBluetoothAudio(this, true)
                        carBluetoothAudioGuard = true
                        carBluetoothAudioSwitch?.isChecked = true
                        carBluetoothAudioGuard = false
                        reconnectIfRunning()
                    }
                    .setNegativeButton(getString(R.string.cancel), null)
                    .show()
            } else {
                AirPlayPersistence.saveCarBluetoothAudio(this, enabled)
                reconnectIfRunning()
            }
        }
        toggle(card, getString(R.string.settings_bluetooth_music_auto_open), getString(R.string.settings_bluetooth_music_auto_open_description),
            AirPlayPersistence.loadBluetoothMusicAutoOpen(this)) {
            AirPlayPersistence.saveBluetoothMusicAutoOpen(this, it)
            markReconnectNeeded()
        }
    }
    // Firmware-specific opt-ins that change how the wired link itself is established.
    filteredSection(content, SettingsSection.ADVANCED_CONNECTION,
        getString(R.string.settings_advanced_connection), R.drawable.ic_dp_advanced) { card ->
        // Android mode is the merged DiAuto receiver, and it is experimental: AGENTS.md puts an
        // experimental switch in Advanced, not in the connection flow every driver reads. It
        // stays dormant until this switch is on — with it off nothing from the receiver
        // initialises and CarPlay behaves as before.
        toggle(
            card,
            getString(R.string.settings_android_mode_title),
            getString(R.string.settings_android_mode_description),
            DiPlayPreferences.androidModeEnabled(this),
        ) { enabled ->
            if (!enabled) {
                // Turning the master switch off mid-session must release the receiver and free
                // the USB device, hotspot and ADB link it held so CarPlay can reclaim them.
                DiAutoReceiver.stop(this)
            }
            DiPlayPreferences.saveAndroidModeEnabled(this, enabled)
            // The status line only refreshes on receiver state events; flipping the master
            // switch fires none, so refresh it here or it keeps showing the stale Off state.
            updateAndroidReceiverStatus(DiAutoReceiver.state(this), null)
            markReconnectNeeded()
        }
        // Live status of the merged receiver: Idle / Connecting / Projecting / Error, or Off
        // while the experimental switch above is disabled.
        card.addView(label(getString(R.string.settings_android_receiver_status), 15, MUTED).apply {
            setPadding(0, dp(14), 0, dp(4))
        })
        androidReceiverStatusView = TextView(this).apply {
            textSize = 15f
            setTextColor(MUTED)
            setPadding(0, dp(2), 0, 0)
            text = describeAndroidReceiverStatus(DiAutoReceiver.state(this@addAdvancedSections), null)
        }
        card.addView(androidReceiverStatusView)
        updateAndroidReceiverStatus(DiAutoReceiver.state(this), null)
        // Issue #266: direct usbfs mode for ROMs whose UsbManager list stays empty.
        toggle(card, getString(R.string.settings_direct_usbfs_mode),
            getString(R.string.settings_direct_usbfs_mode_description),
            AirPlayPersistence.loadDirectUsbfsMode(this)) {
            AirPlayPersistence.saveDirectUsbfsMode(this, it)
            reconnectIfRunning()
        }
        // IKTCRS §2: dual-link arbitration master switch (experimental)
        toggle(
            card,
            getString(R.string.settings_dual_link_arbiter_experimental),
            getString(R.string.settings_dual_link_arbiter_description),
            AirPlayPersistence.loadDualLinkArbiterEnabled(this),
        ) {
            AirPlayPersistence.saveDualLinkArbiterEnabled(this, it)
        }
        // IKTCRS §4: video route source preference (experimental)
        val videoRouteOptions = listOf(
            getString(R.string.settings_route_source_auto),
            getString(R.string.settings_route_source_wired_only),
            getString(R.string.settings_route_source_wireless_only),
        )
        choice(
            card,
            getString(R.string.settings_video_route_source_experimental),
            videoRouteOptions,
            AirPlayPersistence.loadVideoRoutePreference(this).ordinal,
        ) { selectedIndex ->
            AirPlayPersistence.saveVideoRoutePreference(this, RoutePreference.fromOrdinal(selectedIndex))
            markReconnectNeeded()
        }
        card.addView(label(getString(R.string.settings_video_route_source_description), 14, MUTED).apply {
            setPadding(0, dp(4), 0, dp(8))
        })
        // Issues #294/#299: experimental root hostapd hotspot for units
        // whose framework cannot open an AP at all. The mode itself is
        // picked in Connection setup once this opt-in is on.
        toggle(card, getString(R.string.settings_root_hotspot_mode),
            getString(R.string.settings_root_hotspot_mode_description),
            AirPlayPersistence.loadRootHotspotEnabled(this)) {
            AirPlayPersistence.saveRootHotspotEnabled(this, it)
            markReconnectNeeded()
        }
        // Issue #344: Apple vendor IE on the root hostapd beacon — iPhones
        // never auto-join an AP without it (a manual tap connects fine,
        // which proves the rest of the chain). Only affects Root hotspot
        // mode; applies at the next connection.
        toggle(card, getString(R.string.settings_hostapd_apple_vendor_ie),
            getString(R.string.settings_hostapd_apple_vendor_ie_description),
            AirPlayPersistence.loadHostapdAppleVendorIe(this)) {
            AirPlayPersistence.saveHostapdAppleVendorIe(this, it)
            markReconnectNeeded()
        }
        // IKVWMF: on head units where the failure-path radio reload itself
        // wedges the driver, skip it and leave the radio as it is. Off by
        // default — the reload is what flushes driver residue on the Honda
        // units (#330/#348). Only affects the Root hotspot failure path;
        // applies at the next connection.
        toggle(card, getString(R.string.settings_skip_hostapd_radio_reload),
            getString(R.string.settings_skip_hostapd_radio_reload_description),
            AirPlayPersistence.loadSkipHostapdRadioReload(this)) {
            AirPlayPersistence.saveSkipHostapdRadioReload(this, it)
            markReconnectNeeded()
        }
        // Issue #343: after wireless CarPlay connects, the phone's native
        // Bluetooth call screen keeps popping up next to the CarPlay call
        // screen. This switch turns the head unit Bluetooth off once the
        // session is fully on Wi-Fi (tunnel handoff done), which drops the
        // native Bluetooth link; Bluetooth is turned back on when the
        // session ends. Wireless only; applies at the next connection.
        toggle(card, getString(R.string.settings_carplay_auto_disconnect_bt),
            getString(R.string.settings_carplay_auto_disconnect_bt_description),
            AirPlayPersistence.loadCarplayAutoDisconnectBt(this)) {
            AirPlayPersistence.saveCarplayAutoDisconnectBt(this, it)
            markReconnectNeeded()
        }
        // IKX0YA: after wireless CarPlay hands off to Wi-Fi, release only the
        // bootstrap RFCOMM/ACL link and keep the external USB Bluetooth dongle
        // running in standby instead of resetting/closing it. Helps faster
        // reconnect after unexpected drops. Applies at the next connection.
        toggle(card, getString(R.string.settings_keep_usb_bt_standby_after_handoff),
            getString(R.string.settings_keep_usb_bt_standby_after_handoff_description),
            AirPlayPersistence.loadKeepUsbBtStandbyAfterHandoff(this)) {
            AirPlayPersistence.saveKeepUsbBtStandbyAfterHandoff(this, it)
            markReconnectNeeded()
        }
        // Issue #343-Q1: when the call downlink is silent on the telephony stream
        // while media audio works, route just the downlink through the music stream.
        // Call mode and the microphone uplink stay unchanged; applies at the next
        // connection, and only affects the telephony stream type and usage.
        toggle(card, getString(R.string.settings_telephony_downlink_via_music),
            getString(R.string.settings_telephony_downlink_via_music_description),
            AirPlayPersistence.loadTelephonyDownlinkViaMusic(this)) {
            AirPlayPersistence.saveTelephonyDownlinkViaMusic(this, it)
            markReconnectNeeded()
        }
        // Issue #364: some phones/head units never duck media for a
        // navigation prompt, an assistant reply or a call, so the prompt
        // fights the music at full volume. When this is on, frame
        // activity on an announcement channel ducks the media
        // renderer's gain inside the app and restores it shortly after
        // the announcement ends. Applies at the next connection.
        toggle(card, getString(R.string.settings_announcement_duck_media),
            getString(R.string.settings_announcement_duck_media_description),
            AirPlayPersistence.loadAnnouncementDuckMedia(this)) {
            AirPlayPersistence.saveAnnouncementDuckMedia(this, it)
            markReconnectNeeded()
        }
    }
}
