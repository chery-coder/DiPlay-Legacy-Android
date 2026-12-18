// SPDX-License-Identifier: AGPL-3.0-only
package com.shilapi.xcertplay

import android.content.Intent
import android.provider.Settings
import android.util.Log
import android.view.KeyEvent
import android.widget.LinearLayout
import com.shilapi.xcertplay.host.R

/** Steering-wheel keys for the dashboard map zoom and the CarPlay joystick: the switches, the key service and the keys. */
// One place for the key service setup, above every feature that needs it.
internal fun DiPlayActivity.wheelKeysSettingsInternal(card: LinearLayout) {
    // The joystick and map zoom use BYD's media and custom keys.
    val byd = CarHotspotSetup.isBydHeadUnit(this)
    val zoomAvailable = wheelMapZoomAvailable()
    val vehicleKeysOn = WheelZoomSettings.joystick(this) ||
        (zoomAvailable && WheelZoomSettings.enabled(this))
    if (WheelZoomSettings.siriKey(this) || vehicleKeysOn) wheelKeyServiceControls(card)
    siriKeyControls(card)
    // Keep previously configured controls reachable even if package detection misses the car.
    if (byd || zoomAvailable || WheelZoomSettings.joystick(this)) wheelKeyControls(card)
}

// Map zoom only works where the dashboard map card used to show these controls.
internal fun DiPlayActivity.wheelMapZoomAvailable(): Boolean {
    if (!AirPlayPersistence.loadClusterMapEnabled(this)) return false
    val adbCluster = AdbClusterRouter.enabled(this)
    if (DiLink51ClusterLayout.supported() && !adbCluster) return false
    return adbCluster || ClusterMapPresentation.findDisplay(this) != null
}

internal fun DiPlayActivity.wheelKeyControls(card: LinearLayout) {
    val zoomAvailable = wheelMapZoomAvailable()
    if (zoomAvailable) {
        toggle(card, getString(R.string.wheel_map_zoom), getString(R.string.wheel_map_zoom_description),
            WheelZoomSettings.enabled(this)) {
            WheelZoomSettings.setEnabled(this, it)
            render()
        }
    }
    toggle(card, getString(R.string.wheel_joystick), getString(R.string.wheel_joystick_description),
        WheelZoomSettings.joystick(this)) {
        WheelZoomSettings.setJoystick(this, it)
        render()
    }
    val zoom = zoomAvailable && WheelZoomSettings.enabled(this)
    val joystick = WheelZoomSettings.joystick(this)
    if (!zoom && !joystick) return
    if (zoom) {
        val behaviours = WheelZoomSettings.Behaviour.entries
        choice(card, getString(R.string.wheel_zoom_behaviour),
            listOf(getString(R.string.wheel_zoom_behaviour_toggle), getString(R.string.wheel_zoom_behaviour_timed)),
            behaviours.indexOf(WheelZoomSettings.behaviour(this)), reconnects = false) {
            WheelZoomSettings.setBehaviour(this, behaviours[it])
        }
    }
    if (joystick) {
        toggle(card, getString(R.string.wheel_joystick_auto_off), getString(R.string.wheel_joystick_auto_off_description),
            WheelZoomSettings.joystickAutoOff(this)) { WheelZoomSettings.setJoystickAutoOff(this, it) }
    }
    for (role in WheelZoomSettings.Role.entries) {
        // A key can serve both: the mode key goes back in the joystick, the zoom keys move it.
        val zoomName = when (role) {
            WheelZoomSettings.Role.MODE -> R.string.wheel_key_role_mode
            WheelZoomSettings.Role.ZOOM_IN -> R.string.wheel_key_role_zoom_in
            WheelZoomSettings.Role.ZOOM_OUT -> R.string.wheel_key_role_zoom_out
            else -> null
        }.takeIf { zoom }
        val joystickName = when (role) {
            WheelZoomSettings.Role.MODE -> R.string.wheel_key_role_back
            WheelZoomSettings.Role.ZOOM_IN, WheelZoomSettings.Role.PREVIOUS -> R.string.wheel_key_role_previous
            WheelZoomSettings.Role.ZOOM_OUT, WheelZoomSettings.Role.NEXT -> R.string.wheel_key_role_next
            WheelZoomSettings.Role.JOYSTICK -> R.string.wheel_key_role_joystick
            WheelZoomSettings.Role.SELECT -> R.string.wheel_key_role_select
            WheelZoomSettings.Role.SIRI -> null
        }.takeIf { joystick }
        val names = listOfNotNull(zoomName, joystickName)
        if (names.isEmpty()) continue
        wheelKeyAssignButton(card, role, names.joinToString(" · ") { getString(it) })
    }
}

/** A wheel key that opens Siri on any car whose key reaches the key service. */
internal fun DiPlayActivity.siriKeyControls(card: LinearLayout) {
    toggle(card, getString(R.string.wheel_siri_key), getString(R.string.wheel_siri_key_description),
        WheelZoomSettings.siriKey(this)) {
        WheelZoomSettings.setSiriKey(this, it)
        render()
    }
    if (!WheelZoomSettings.siriKey(this)) return
    wheelKeyAssignButton(card, WheelZoomSettings.Role.SIRI, getString(R.string.wheel_key_role_siri))
}

internal fun DiPlayActivity.wheelKeyServiceControls(card: LinearLayout) {
    val connected = WheelKeyService.connected()
    card.addView(label(getString(when {
        connected -> R.string.wheel_keys_service_on
        WheelKeyService.enabledInSettings(this) -> R.string.wheel_keys_service_starting
        else -> R.string.wheel_keys_service_off
    }), 14, if (connected) MUTED else WARNING))
    if (!connected) {
        card.addView(actionButton(getString(R.string.wheel_keys_enable_adb), false) {
            Thread({
                val access = WheelKeyService.enableOverAdb(this)
                runOnUiThread {
                    if (access != com.shilapi.xcertplay.adb.LocalAdb.Access.READY) {
                        toast(getString(R.string.wheel_keys_adb_failed, access.name))
                    }
                    render()
                }
            }, "diplay-wheel-keys-enable").start()
        }, matchButton(10, 56))
        card.addView(button(getString(R.string.wheel_keys_open_settings), false) {
            runCatching { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                .onFailure { toast(getString(R.string.wheel_keys_no_settings)) }
        }, matchButton(10, 56))
    }
}

internal fun DiPlayActivity.wheelKeyAssignButton(card: LinearLayout, role: WheelZoomSettings.Role, name: String) {
    fun current(key: WheelKey? = WheelZoomSettings.key(this, role)) =
        getString(R.string.wheel_key_assign, name, key?.toString() ?: getString(R.string.wheel_key_none))
    lateinit var assign: android.widget.Button
    assign = button(current(), false) {
        val cancelled = { runOnUiThread { assign.text = current() } }
        val refused = { taken: WheelZoomSettings.Role ->
            runOnUiThread {
                assign.text = current()
                toast(getString(R.string.wheel_key_in_use, getString(wheelKeyRoleName(taken))))
            }
        }
        val started = WheelKeyService.learn(role, cancelled, refused) { _, key -> runOnUiThread { assign.text = current(key) } } ||
            // Without the service the Siri key is learnt from this window, so only keys that reach apps.
            (role == WheelZoomSettings.Role.SIRI && learnInWindow(role, cancelled, refused) { assign.text = current(it) })
        if (started) assign.text = getString(R.string.wheel_key_press, name)
        else toast(getString(R.string.wheel_keys_service_off))
    }
    card.addView(assign, matchButton(10, 56))
}

internal fun DiPlayActivity.wheelKeyRoleName(role: WheelZoomSettings.Role): Int = when (role) {
    WheelZoomSettings.Role.MODE -> R.string.wheel_key_role_mode
    WheelZoomSettings.Role.ZOOM_IN -> R.string.wheel_key_role_zoom_in
    WheelZoomSettings.Role.ZOOM_OUT -> R.string.wheel_key_role_zoom_out
    WheelZoomSettings.Role.JOYSTICK -> R.string.wheel_key_role_joystick
    WheelZoomSettings.Role.PREVIOUS -> R.string.wheel_key_role_previous
    WheelZoomSettings.Role.NEXT -> R.string.wheel_key_role_next
    WheelZoomSettings.Role.SELECT -> R.string.wheel_key_role_select
    WheelZoomSettings.Role.SIRI -> R.string.wheel_key_role_siri
}

internal class WindowKeyLearning(
    val role: WheelZoomSettings.Role,
    val cancelled: () -> Unit,
    val refused: (WheelZoomSettings.Role) -> Unit,
    val done: (WheelKey) -> Unit,
)

internal fun DiPlayActivity.learnInWindowInternal(role: WheelZoomSettings.Role, cancelled: () -> Unit,
    refused: (WheelZoomSettings.Role) -> Unit, done: (WheelKey) -> Unit): Boolean {
    cancelKeyLearning()
    windowLearning = WindowKeyLearning(role, cancelled, refused, done)
    handler.postDelayed(endWindowLearning, WheelKeyService.LEARNING_TIMEOUT_MILLIS)
    return true
}

internal fun DiPlayActivity.cancelKeyLearning() {
    WheelKeyService.cancelLearning()
    handler.removeCallbacks(endWindowLearning)
    windowLearning?.cancelled?.invoke()
    windowLearning = null
}

internal fun DiPlayActivity.installWindowKeys() = window.interceptKeys(::handleWindowKey)

internal fun DiPlayActivity.handleWindowKey(event: KeyEvent): Boolean {
    if (event.action != KeyEvent.ACTION_DOWN && event.action != KeyEvent.ACTION_UP) return false
    val action = windowLearningPresses.filter(
        Triple(event.deviceId, event.keyCode, event.scanCode),
        event.action == KeyEvent.ACTION_DOWN, event.repeatCount == 0,
    ) {
        val learning = windowLearning
        if (learning == null || event.keyCode == KeyEvent.KEYCODE_BACK) return@filter WheelZoomKeys.Action.PASS
        if (inCall(this) || !WheelZoomSettings.siriKey(this)) {
            cancelKeyLearning()
            return@filter WheelZoomKeys.Action.PASS
        }
        handler.removeCallbacks(endWindowLearning)
        windowLearning = null
        val key = WheelKey.of(event)
        val taken = WheelZoomSettings.conflict(this, learning.role, key)
        if (taken != null) {
            Log.i(WheelKeyService.TAG, "${learning.role} key $key refused: it is the $taken key (learnt without the service)")
            learning.refused(taken)
        } else {
            WheelZoomSettings.assign(this, learning.role, key)
            Log.i(WheelKeyService.TAG, "${learning.role} key is now $key (learnt without the service)")
            learning.done(key)
        }
        WheelZoomKeys.Action.CONSUME
    }
    return action != WheelZoomKeys.Action.PASS
}
