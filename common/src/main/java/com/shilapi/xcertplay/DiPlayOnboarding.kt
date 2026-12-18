// SPDX-License-Identifier: AGPL-3.0-only
// UI copy and visual language adapted from DiAuto. See docs/THIRD_PARTY_NOTICES.md.
package com.shilapi.xcertplay

import android.app.Dialog
import android.view.Window
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import com.shilapi.xcertplay.compat.isRealSdkAtLeast
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import com.shilapi.xcertplay.DiPlayActivity.Companion.RIPPLE
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.settings.SettingsTheme

internal fun DiPlayActivity.showOnboardingDialog() {
    val night = resolveAppNight(
        AirPlayPersistence.loadAppThemeMode(this),
        effectiveSystemNight(
            nightModeOrNull(resources.configuration.uiMode),
            AirPlayPersistence.loadAppThemeTimeWindow(this),
            window = AirPlayPersistence.loadAppThemeNightWindow(this),
        ),
        appliedAppNight ?: true,
    )
    appTheme = SettingsTheme.forSurface(isOverlay = false, night = night)
    appliedAppNight = appTheme.night

    var step = 1
    var chosenWireless = AirPlayPersistence.loadWirelessEnabled(this)
    val container = android.widget.FrameLayout(this).apply {
        background = GradientDrawable().apply {
            setColor(SURFACE)
            cornerRadius = dp(20).toFloat()
            setStroke(dp(1), BORDER)
        }
    }
    var dialog: android.app.Dialog? = null

    fun optionCard(iconRes: Int, title: String, subtitle: String, onClick: () -> Unit): View =
        row().apply {
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            if (isRealSdkAtLeast(Build.VERSION_CODES.M)) foreground = focusRing(14)
            background = compatibleRipple(
                ColorStateList.valueOf(RIPPLE),
                GradientDrawable().apply {
                    setColor(BUTTON)
                    cornerRadius = dp(14).toFloat()
                    setStroke(dp(1), BORDER)
                },
                null,
            )
            setPadding(dp(18), dp(16), dp(16), dp(16))
            addView(ImageView(this@showOnboardingDialog).apply {
                setImageResource(iconRes)
                setColorFilter(ACCENT, android.graphics.PorterDuff.Mode.SRC_IN)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginEnd = dp(14) })
            addView(column().apply {
                addView(label(title, 17, TEXT, true))
                addView(label(subtitle, 13, MUTED).apply {
                    setPadding(0, dp(4), 0, 0)
                    setLineSpacing(dp(2).toFloat(), 1.15f)
                })
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(ImageView(this@showOnboardingDialog).apply {
                setImageResource(R.drawable.ic_dp_chevron)
                setColorFilter(ACCENT, android.graphics.PorterDuff.Mode.SRC_IN)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginStart = dp(10) })
            setOnClickListener { onClick() }
        }

    fun renderStep() {
        container.removeAllViews()
        val body = column().apply { setPadding(dp(24), dp(22), dp(24), dp(20)) }
        val stepBadge = TextView(this@showOnboardingDialog).apply {
            text = "$step / 3"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(ACCENT)
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = GradientDrawable().apply {
                setColor(RAIL_SELECTED)
                cornerRadius = dp(99).toFloat()
                setStroke(dp(1), RAIL_SELECTED_BORDER)
            }
        }
        body.addView(stepBadge, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = dp(10) })
        when (step) {
            1 -> {
                body.addView(label(getString(R.string.s_1_choose_your_connection), 21, TEXT, true))
                body.addView(space(16))
                val wiredCard = optionCard(
                    R.drawable.ic_dp_car,
                    getString(R.string.settings_connect_wired),
                    getString(R.string.settings_connect_wired_hint),
                ) {
                    chosenWireless = false
                    AirPlayPersistence.saveWirelessEnabled(this@showOnboardingDialog, false)
                    step = 2
                    renderStep()
                }
                val wirelessCard = optionCard(
                    R.drawable.ic_dp_connection,
                    getString(R.string.settings_connect_wireless),
                    getString(R.string.settings_connect_wireless_hint),
                ) {
                    chosenWireless = true
                    AirPlayPersistence.saveWirelessEnabled(this@showOnboardingDialog, true)
                    step = 2
                    renderStep()
                }
                body.addView(wiredCard, LinearLayout.LayoutParams(-1, -2))
                body.addView(space(12))
                body.addView(wirelessCard, LinearLayout.LayoutParams(-1, -2))
            }
            2 -> {
                val modeTitle = if (chosenWireless) getString(R.string.wireless_carplay) else getString(R.string.settings_connect_wired)
                body.addView(label("$modeTitle · ${getString(R.string.s_2_pair_your_iphone)}", 20, TEXT, true))
                body.addView(space(14))
                val checklist = if (chosenWireless) {
                    listOf(
                        getString(R.string.keep_bluetooth_and_wi_fi_on_your_iphone_pair_with_the_car),
                        getString(R.string.keep_your_iphone_nearby_with_bluetooth_and_wi_fi_on_allow),
                        getString(R.string.turn_the_car_s_wi_fi_switch_on_allow_location_nearby_devic),
                    )
                } else {
                    listOf(
                        getString(R.string.use_a_usb_data_cable_and_the_car_s_usb_data_port_unlock_yo),
                        getString(R.string.use_a_usb_data_cable_and_unlock_your_iphone_allow_trust_an),
                    )
                }
                checklist.forEach { item ->
                    val itemRow = row().apply { setPadding(0, dp(6), 0, dp(6)); gravity = Gravity.TOP }
                    itemRow.addView(label("•  ", 16, ACCENT, true))
                    itemRow.addView(label(item, 15, TEXT).apply {
                        setLineSpacing(dp(2).toFloat(), 1.15f)
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                    body.addView(itemRow)
                }
                body.addView(space(16))
                val nextBtn = button(getString(R.string.settings_onboarding_next), true) {
                    step = 3
                    renderStep()
                }
                body.addView(nextBtn, matchButton(0, 50))
            }
            3 -> {
                body.addView(label(getString(R.string.s_3_connect), 20, TEXT, true))
                body.addView(space(14))
                body.addView(label(getString(R.string.return_from_car_settings_to_diplay_then_connect_accept_the), 15, MUTED).apply {
                    setLineSpacing(dp(2).toFloat(), 1.15f)
                })
                body.addView(space(16))
                val finishBtn = button(getString(R.string.settings_onboarding_start), true) {
                    AirPlayPersistence.saveOnboardingCompleted(this@showOnboardingDialog, true)
                    dialog?.dismiss()
                    connect(chosenWireless)
                }
                body.addView(finishBtn, matchButton(0, 50))
            }
        }
        body.addView(space(12))
        val skipBtn = button(getString(R.string.settings_onboarding_skip), false) {
            AirPlayPersistence.saveOnboardingCompleted(this@showOnboardingDialog, true)
            dialog?.dismiss()
        }
        body.addView(skipBtn, matchButton(0, 44))
        val scroll = ScrollView(this@showOnboardingDialog).apply { addView(body) }
        container.addView(scroll, android.widget.FrameLayout.LayoutParams(-1, -2))
    }

    renderStep()
    dialog = android.app.Dialog(this).apply {
        requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        setContentView(container)
        setCancelable(true)
        setOnDismissListener {
            if (intent.getStringExtra("page") == "onboarding") {
                finish()
            }
        }
        window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        show()
        val maxWidth = minOf(dp(560), (resources.displayMetrics.widthPixels * 0.90f).toInt())
        window?.setLayout(maxWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
    }
}
