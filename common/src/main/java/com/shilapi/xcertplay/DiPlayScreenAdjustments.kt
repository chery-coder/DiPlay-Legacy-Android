// SPDX-License-Identifier: AGPL-3.0-only
// UI copy and visual language adapted from DiAuto. See docs/THIRD_PARTY_NOTICES.md.
package com.shilapi.xcertplay

import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.ViewGroup
import android.widget.*
import com.shilapi.xcertplay.airplay.CarPlayClusterDisplay
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.settings.SettingsWidgets

// "Left 20 %", "Centre · default", "Down 10 %": a signed step reads as a direction and a distance.
internal fun DiPlayActivity.markerStepLabel(step: Int, negative: String, positive: String): String = when {
    step == 0 -> getString(R.string.marker_centre_default)
    step < 0 -> "$negative ${-step * CarPlayClusterDisplay.MARKER_STEP_PERCENT} %"
    else -> "$positive ${step * CarPlayClusterDisplay.MARKER_STEP_PERCENT} %"
}

/** A 5%-step live volume slider row (0..150%) with +/- 10% quick-step buttons for driving use. */
internal fun DiPlayActivity.safeAreaInsetsSummary(insets: com.shilapi.xcertplay.airplay.AirPlayInsets): String =
    if (insets.top == 0 && insets.bottom == 0 && insets.left == 0 && insets.right == 0) {
        getString(R.string.settings_safe_area_insets_default)
    } else {
        "${insets.top}/${insets.bottom}/${insets.left}/${insets.right} px"
    }

internal fun DiPlayActivity.showSafeAreaInsetsDialog() {
    val current = AirPlayPersistence.loadCustomSafeAreaInsets(this)
    var topPx = current.top
    var bottomPx = current.bottom
    var leftPx = current.left
    var rightPx = current.right
    val step = AirPlayPersistence.SAFE_AREA_INSET_STEP_PX
    val maxSteps = AirPlayPersistence.SAFE_AREA_INSET_MAX_PX / step

    val body = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(12), dp(20), dp(4))
    }
    val resetActions = mutableListOf<() -> Unit>()

    fun addInsetRow(labelRes: Int, initial: Int, onUpdate: (Int) -> Unit) {
        val valueView = label("${initial} px", 15, ACCENT, true)
        val header = row().apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(label(getString(labelRes), 15, TEXT, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(valueView)
        body.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(8)
        })
        lateinit var seekBar: SeekBar
        fun applyPx(px: Int, updateBar: Boolean) {
            val clean = AirPlayPersistence.sanitizeSafeAreaInsetPx(px)
            valueView.text = "$clean px"
            if (updateBar) seekBar.progress = clean / step
            onUpdate(clean)
        }
        fun stepBtn(symbol: String, delta: Int): TextView = TextView(this).apply {
            text = symbol
            textSize = 18f
            setTextColor(TEXT)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(BUTTON)
                cornerRadius = dp(8).toFloat()
            }
            setOnClickListener { applyPx(seekBar.progress * step + delta, updateBar = true) }
        }
        seekBar = SeekBar(this).apply {
            max = maxSteps
            progress = AirPlayPersistence.sanitizeSafeAreaInsetPx(initial) / step
            minimumHeight = dp(40)
            SettingsWidgets.styleSeekBarThumb(this, this@showSafeAreaInsetsDialog, appTheme)
            if (Build.VERSION.SDK_INT >= 21) {
                splitTrack = false
                progressTintList = ColorStateList.valueOf(ACCENT)
                thumbTintList = ColorStateList.valueOf(ACCENT)
            }
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    val px = progress * step
                    valueView.text = "$px px"
                    if (fromUser) onUpdate(px)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) = Unit
                override fun onStopTrackingTouch(sb: SeekBar?) = Unit
            })
        }
        resetActions.add { applyPx(0, updateBar = true) }
        val controls = row().apply { gravity = Gravity.CENTER_VERTICAL }
        controls.addView(stepBtn("−", -10), LinearLayout.LayoutParams(dp(36), dp(36)))
        controls.addView(seekBar, LinearLayout.LayoutParams(0, dp(40), 1f).apply {
            marginStart = dp(8)
            marginEnd = dp(8)
        })
        controls.addView(stepBtn("+", 10), LinearLayout.LayoutParams(dp(36), dp(36)))
        body.addView(controls, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    addInsetRow(R.string.settings_safe_area_top, topPx) { topPx = it }
    addInsetRow(R.string.settings_safe_area_bottom, bottomPx) { bottomPx = it }
    addInsetRow(R.string.settings_safe_area_left, leftPx) { leftPx = it }
    addInsetRow(R.string.settings_safe_area_right, rightPx) { rightPx = it }

    val scroll = ScrollView(this).apply { addView(body) }
    themedAlertDialogBuilder()
        .setTitle(getString(R.string.settings_safe_area_insets))
        .setView(scroll)
        .setPositiveButton(android.R.string.ok) { _, _ ->
            AirPlayPersistence.saveCustomSafeAreaInsets(
                this,
                com.shilapi.xcertplay.airplay.AirPlayInsets(
                    top = topPx,
                    bottom = bottomPx,
                    left = leftPx,
                    right = rightPx,
                ),
            )
            markReconnectNeeded()
            render()
        }
        .setNeutralButton(getString(R.string.settings_safe_area_reset)) { _, _ ->
            AirPlayPersistence.saveCustomSafeAreaInsets(
                this,
                com.shilapi.xcertplay.airplay.AirPlayInsets(),
            )
            markReconnectNeeded()
            render()
        }
        .setNegativeButton(android.R.string.cancel, null)
        .show()
}

internal fun DiPlayActivity.streamVolumeSliderRow(
    parent: LinearLayout,
    title: String,
    initialPercent: Int,
    minPercent: Int = AirPlayPersistence.STREAM_VOLUME_MIN_PERCENT,
    maxPercent: Int = AirPlayPersistence.STREAM_VOLUME_MAX_PERCENT,
    step: Int = AirPlayPersistence.STREAM_VOLUME_STEP_PERCENT,
    onSave: (Int) -> Unit,
) {
    fun sanitize(percent: Int): Int =
        ((percent.coerceIn(minPercent, maxPercent) + step / 2) / step * step).coerceIn(minPercent, maxPercent)
    val maxSteps = (maxPercent - minPercent) / step
    val container = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, dp(12), 0, dp(4))
    }
    val valueView = label("${sanitize(initialPercent)}%", 16, ACCENT, true)
    val header = row().apply { gravity = Gravity.CENTER_VERTICAL }
    header.addView(label(title, 16, TEXT, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    header.addView(valueView)
    container.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

    lateinit var seekBar: SeekBar
    fun applyPercent(percent: Int, updateBar: Boolean) {
        val clean = sanitize(percent)
        valueView.text = "$clean%"
        if (updateBar) {
            seekBar.progress = (clean - minPercent) / step
        }
        onSave(clean)
    }
    fun stepButton(symbol: String, delta: Int): TextView = TextView(this).apply {
        text = symbol
        textSize = 18f
        setTextColor(TEXT)
        gravity = Gravity.CENTER
        background = GradientDrawable().apply {
            setColor(BUTTON)
            cornerRadius = dp(8).toFloat()
        }
        setOnClickListener {
            val current = minPercent + seekBar.progress * step
            applyPercent(current + delta, updateBar = true)
        }
    }

    seekBar = SeekBar(this).apply {
        max = maxSteps
        progress = (sanitize(initialPercent) - minPercent) / step
        minimumHeight = dp(44)
        SettingsWidgets.styleSeekBarThumb(this, this@streamVolumeSliderRow, appTheme)
        if (Build.VERSION.SDK_INT >= 21) {
            splitTrack = false
            progressTintList = ColorStateList.valueOf(ACCENT)
            thumbTintList = ColorStateList.valueOf(ACCENT)
        }
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val percent = minPercent + progress * step
                valueView.text = "$percent%"
                if (fromUser) onSave(percent)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) = Unit
            override fun onStopTrackingTouch(sb: SeekBar?) = Unit
        })
    }
    val controls = row().apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(4), 0, 0)
    }
    controls.addView(stepButton("−", -10), LinearLayout.LayoutParams(dp(36), dp(36)))
    controls.addView(
        seekBar,
        LinearLayout.LayoutParams(0, dp(44), 1f).apply {
            marginStart = dp(8)
            marginEnd = dp(8)
        },
    )
    controls.addView(stepButton("+", 10), LinearLayout.LayoutParams(dp(36), dp(36)))
    container.addView(controls, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    parent.addView(container, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
}

/** A 2%-step slider row for overlay placement; every step saves, so the card moves live. */
