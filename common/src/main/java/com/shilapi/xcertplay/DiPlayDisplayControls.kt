// SPDX-License-Identifier: AGPL-3.0-only
// UI copy and visual language adapted from DiAuto. See docs/THIRD_PARTY_NOTICES.md.
package com.shilapi.xcertplay

import android.app.AlertDialog
import android.app.TimePickerDialog
import android.view.ViewGroup
import android.widget.*
import com.shilapi.xcertplay.host.R
import java.util.Locale

internal fun DiPlayActivity.bindResolution(
    parent: LinearLayout,
    titleId: Int,
    hintId: Int,
    range: IntRange,
    default: Int,
    summaryId: Int,
    load: () -> Int,
    reconnects: Boolean = false,
    save: (Int) -> Unit,
) {
    val title = getString(titleId)
    fun summary() = getString(R.string.contrib_audio_home_choice_summary, title, getString(summaryId, load()))
    val control = button(summary(), false) {}
    control.setOnClickListener {
        val fields = column().apply { setPadding(dp(24), dp(8), dp(24), dp(8)) }
        val input = dialogEditText {
            setSingleLine()
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText(load().toString())
        }
        fields.addView(input)
        fields.addView(label(getString(hintId), 14, MUTED))
        val dialog = themedAlertDialogBuilder().setTitle(title).setView(fields)
            .setPositiveButton(getString(if (reconnects && CarPlayBackgroundSession.hasSession()) R.string.apply_and_reconnect else R.string.save), null)
            .setNegativeButton(getString(R.string.cancel), null)
            .setNeutralButton(getString(R.string.resolution_reset_defaults), null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val value = input.text.toString().trim().toIntOrNull()
                if (value == null || value !in range) {
                    input.error = getString(R.string.resolution_number_error, range.first, range.last)
                } else {
                    val changed = value != load()
                    save(value)
                    control.text = summary()
                    dialog.dismiss()
                    if (changed && reconnects && CarPlayBackgroundSession.hasSession()) {
                        connect(AirPlayPersistence.loadWirelessEnabled(this))
                    }
                }
            }
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                input.setText(default.toString())
                input.error = null
            }
        }
        showResolutionSettingsDialog(dialog, fields)
    }
    parent.addView(control, matchButton(0, 60))
    parent.addView(space(12))
}

internal fun DiPlayActivity.showResolutionSettingsDialog(dialog: AlertDialog, fields: LinearLayout) {
    dialog.show()
    // AlertDialog replaces the custom view's parameters with MATCH_PARENT. Keep numeric
    // content at its natural height, including on vendor dialog layouts with weighted panels.
    fields.layoutParams = fields.layoutParams.apply { height = ViewGroup.LayoutParams.WRAP_CONTENT }
    val decor = dialog.window?.decorView ?: return
    var panel = fields.parent as? ViewGroup
    while (panel != null && panel !== decor) {
        val params = panel.layoutParams
        if (params is LinearLayout.LayoutParams && params.weight > 0f) {
            panel.layoutParams = params.apply {
                weight = 0f
                height = ViewGroup.LayoutParams.WRAP_CONTENT
            }
            break
        }
        panel = panel.parent as? ViewGroup
    }
    dialog.window?.let { window ->
        window.setLayout(window.attributes.width, ViewGroup.LayoutParams.WRAP_CONTENT)
    }
    // Run another traversal after the platform has finished its initial button measurement.
    decor.post { if (dialog.isShowing) decor.requestLayout() }
}

internal fun DiPlayActivity.bindNightDelay(
    parent: LinearLayout,
    titleId: Int,
    hintId: Int,
    range: IntRange,
    default: Int,
    summaryId: Int,
    load: () -> Int,
    reconnects: Boolean = false,
    save: (Int) -> Unit,
) {
    val title = getString(titleId)
    fun summary() = getString(R.string.contrib_audio_home_choice_summary, title, getString(summaryId, load()))
    val control = button(summary(), false) {}
    control.setOnClickListener {
        val fields = column().apply { setPadding(dp(24), dp(8), dp(24), dp(8)) }
        val input = dialogEditText {
            setSingleLine()
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText(load().toString())
        }
        fields.addView(input)
        fields.addView(label(getString(hintId), 14, MUTED))
        val dialog = themedAlertDialogBuilder().setTitle(title).setView(fields)
            .setPositiveButton(getString(if (reconnects && CarPlayBackgroundSession.hasSession()) R.string.apply_and_reconnect else R.string.save), null)
            .setNegativeButton(getString(R.string.cancel), null)
            .setNeutralButton(getString(R.string.ambient_light_reset_defaults), null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val value = input.text.toString().trim().toIntOrNull()
                if (value == null || value !in range) {
                    input.error = getString(R.string.custom_number_error, range.first, range.last)
                } else {
                    val changed = value != load()
                    save(value)
                    control.text = summary()
                    dialog.dismiss()
                    if (changed && reconnects && CarPlayBackgroundSession.hasSession()) {
                        connect(AirPlayPersistence.loadWirelessEnabled(this))
                    }
                }
            }
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                input.setText(default.toString())
                input.error = null
            }
        }
        showNightModeSettingsDialog(dialog, fields)
    }
    parent.addView(control, matchButton(0, 60))
    parent.addView(space(12))
}

internal fun DiPlayActivity.bindAmbientLightThreshold(parent: LinearLayout) {
    val title = getString(R.string.ambient_light_threshold_title)
    fun summary(): String = getString(
        R.string.contrib_audio_home_choice_summary,
        title,
        getString(R.string.ambient_light_threshold_summary, AirPlayPersistence.loadAmbientLightThreshold(this).lux),
    )

    val control = button(summary(), false) {}
    control.setOnClickListener {
        val fields = column().apply { setPadding(dp(24), dp(8), dp(24), dp(8)) }
        fields.addView(label(getString(R.string.ambient_light_threshold_value), 16, MUTED))
        val input = dialogEditText {
            setSingleLine()
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText(AirPlayPersistence.loadAmbientLightThreshold(this@bindAmbientLightThreshold).lux.toString())
        }
        fields.addView(input)
        fields.addView(label(getString(R.string.ambient_light_threshold_hint), 14, MUTED))
        val dialog = themedAlertDialogBuilder()
            .setTitle(title)
            .setView(fields)
            .setPositiveButton(getString(R.string.save), null)
            .setNegativeButton(getString(R.string.cancel), null)
            .setNeutralButton(getString(R.string.ambient_light_reset_defaults), null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener saveThreshold@{
                val lux = input.text.toString().trim().toIntOrNull()
                if (lux == null || !AmbientLightThreshold.isValid(lux)) {
                    input.error = getString(R.string.ambient_light_threshold_error)
                    return@saveThreshold
                }
                AirPlayPersistence.saveAmbientLightThreshold(this, AmbientLightThreshold(lux))
                control.text = summary()
                dialog.dismiss()
            }
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                input.setText(AmbientLightThreshold.DEFAULT_LUX.toString())
                input.error = null
            }
        }
        showNightModeSettingsDialog(dialog, fields)
    }
    parent.addView(control, matchButton(0, 60))
    parent.addView(space(12))
}

internal fun DiPlayActivity.showNightModeSettingsDialog(dialog: AlertDialog, fields: LinearLayout) {
    dialog.show()
    // AlertDialog replaces the custom view's parameters with MATCH_PARENT. Keep numeric
    // content at its natural height, including on vendor dialog layouts with weighted panels.
    fields.layoutParams = fields.layoutParams.apply { height = ViewGroup.LayoutParams.WRAP_CONTENT }
    val decor = dialog.window?.decorView ?: return
    var panel = fields.parent as? ViewGroup
    while (panel != null && panel !== decor) {
        val params = panel.layoutParams
        if (params is LinearLayout.LayoutParams && params.weight > 0f) {
            panel.layoutParams = params.apply {
                weight = 0f
                height = ViewGroup.LayoutParams.WRAP_CONTENT
            }
            break
        }
        panel = panel.parent as? ViewGroup
    }
    dialog.window?.let { window ->
        window.setLayout(window.attributes.width, ViewGroup.LayoutParams.WRAP_CONTENT)
    }
    // Run another traversal after the platform has finished its initial button measurement.
    decor.post { if (dialog.isShowing) decor.requestLayout() }
}

/** Where CarPlay puts its dock; between the two fixed edges it moves at once, otherwise on reconnect. */
internal fun DiPlayActivity.carPlayDockControl(card: LinearLayout) {
    val docks = CarPlayDock.entries
    choice(card, getString(R.string.carplay_dock), listOf(
        getString(R.string.carplay_dock_automatic),
        getString(R.string.carplay_dock_driver_side),
        getString(R.string.carplay_dock_bottom),
    ), docks.indexOf(CarPlayDock.load(this)), reconnects = false) {
        val from = CarPlayDock.load(this)
        val to = docks[it]
        CarPlayDock.save(this, to)
        val session = CarPlayBackgroundSession.snapshot()
        val areas = session?.display?.viewAreas
        val target = to.edge?.let { areas?.withDock(it) }
        if (CarPlayDock.movesLive(from, to) && areas != null && target != null) {
            if (session.controller.showViewArea(target)) areas.use(target)
        } else {
            markReconnectNeeded()
        }
    }
    card.addView(label(getString(R.string.carplay_dock_hint), 14, MUTED).apply { setPadding(0, 0, 0, dp(18)) })
}

internal fun DiPlayActivity.carPlaySizeControl(parent: LinearLayout) {
    val sizes = com.shilapi.xcertplay.airplay.CarPlaySize.entries
    val current = com.shilapi.xcertplay.airplay.CarPlaySize.fromWidthMillimeters(AirPlayPersistence.loadWidthPhysicalMm(this))
    choice(parent, getString(R.string.carplay_size), sizes.map { it.localizedLabel(this) }, sizes.indexOf(current)) {
        AirPlayPersistence.saveWidthPhysicalMm(this, sizes[it].widthMillimeters)
    }
    parent.addView(label(getString(R.string.changes_the_size_of_carplay_icons_and_text_applying_a_size), 14, MUTED).apply {
        setPadding(0, 0, 0, dp(18))
    })
}

internal fun DiPlayActivity.scheduleTimeControl(parent: LinearLayout, start: Boolean) {
    val title = getString(if (start) R.string.carplay_night_start else R.string.carplay_night_end)
    fun labelFor(minute: Int) = "$title · ${String.format(Locale.getDefault(), "%02d:%02d", minute / 60, minute % 60)}"
    val initial = AirPlayPersistence.loadCarPlayNightSchedule(this)
    val control = button(labelFor(if (start) initial.startMinute else initial.endMinute), false) {}
    control.setOnClickListener {
        val current = AirPlayPersistence.loadCarPlayNightSchedule(this)
        val selected = if (start) current.startMinute else current.endMinute
        TimePickerDialog(this, { _, hour, minute ->
            val updatedMinute = hour * 60 + minute
            val other = if (start) current.endMinute else current.startMinute
            if (updatedMinute == other) {
                toast(getString(R.string.carplay_night_schedule_same_time))
            } else {
                val updated = if (start) current.copy(startMinute = updatedMinute)
                    else current.copy(endMinute = updatedMinute)
                AirPlayPersistence.saveCarPlayNightSchedule(this, updated)
                control.text = labelFor(updatedMinute)
                if (AirPlayPersistence.loadAppThemeMode(this) == AppThemeMode.CARPLAY) render()
            }
        }, selected / 60, selected % 60, true).show()
    }
    parent.addView(control, matchButton(0, 60))
    parent.addView(space(12))
}

internal fun DiPlayActivity.themeWindowTimeControl(parent: LinearLayout, start: Boolean) {
    val title = getString(if (start) R.string.settings_app_theme_night_start else R.string.settings_app_theme_night_end)
    fun labelFor(minute: Int) = "$title · ${String.format(Locale.getDefault(), "%02d:%02d", minute / 60, minute % 60)}"
    val initial = AirPlayPersistence.loadAppThemeNightWindow(this)
    val control = button(labelFor(if (start) initial.startMinute else initial.endMinute), false) {}
    control.setOnClickListener {
        val current = AirPlayPersistence.loadAppThemeNightWindow(this)
        val selected = if (start) current.startMinute else current.endMinute
        TimePickerDialog(this, { _, hour, minute ->
            val updatedMinute = hour * 60 + minute
            val other = if (start) current.endMinute else current.startMinute
            if (updatedMinute == other) {
                toast(getString(R.string.carplay_night_schedule_same_time))
            } else {
                val updated = if (start) current.copy(startMinute = updatedMinute)
                    else current.copy(endMinute = updatedMinute)
                AirPlayPersistence.saveAppThemeNightWindow(this, updated)
                control.text = labelFor(updatedMinute)
                render()
            }
        }, selected / 60, selected % 60, true).show()
    }
    parent.addView(control, matchButton(0, 60))
    parent.addView(space(12))
}
