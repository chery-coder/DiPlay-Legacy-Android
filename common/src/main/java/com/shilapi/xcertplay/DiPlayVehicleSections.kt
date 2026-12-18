// SPDX-License-Identifier: AGPL-3.0-only
// UI copy and visual language adapted from DiAuto. See docs/THIRD_PARTY_NOTICES.md.
package com.shilapi.xcertplay

import android.widget.*
import com.shilapi.xcertplay.host.R

internal fun DiPlayActivity.addVehicleKeysSections(content: LinearLayout) {
    filteredSection(content, SettingsSection.CARPLAY_CONTROLS,
        getString(R.string.carplay_controls), R.drawable.ic_dp_controls) { card ->
        val gestureFingers = listOf(2, 3, 4)
        choice(card, getString(R.string.settings_gesture_fingers_label),
            gestureFingers.map { getString(R.string.settings_gesture_fingers_option, it) },
            gestureFingers.indexOf(AirPlayPersistence.loadSettingsGestureFingers(this)).coerceAtLeast(0),
            reconnects = false) {
            AirPlayPersistence.saveSettingsGestureFingers(this, gestureFingers[it])
        }
        card.addView(label(getString(R.string.settings_gesture_fingers_hint), 14, MUTED).apply {
            setPadding(0, dp(10), 0, 0)
        })
        toggle(card, getString(R.string.right_hand_drive), getString(R.string.place_carplay_s_controls_closer_to_the_driver), AirPlayPersistence.loadRightHandDrive(this)) { AirPlayPersistence.saveRightHandDrive(this, it); markReconnectNeeded() }
    }
    filteredSection(content, SettingsSection.WHEEL_KEYS,
        getString(R.string.settings_wheel_keys), R.drawable.ic_dp_controls, ::wheelKeysSettings)
}

internal fun DiPlayActivity.addCarButtonSections(content: LinearLayout) {
    filteredSection(content, SettingsSection.CAR_BUTTON,
        getString(R.string.car_button_in_carplay), R.drawable.ic_dp_car) { card -> carButtonCard = card; carButtonControls(card) }
}
