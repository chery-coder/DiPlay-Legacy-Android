// SPDX-License-Identifier: AGPL-3.0-only
// UI copy and visual language adapted from DiAuto. See docs/THIRD_PARTY_NOTICES.md.
package com.shilapi.xcertplay

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import com.shilapi.xcertplay.compat.isRealSdkAtLeast
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.content.res.AppCompatResources
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.network.CarHotspotSettings
import com.shilapi.xcertplay.network.CarHotspotTethering
import com.shilapi.xcertplay.orchestration.WirelessHotspotMode
import com.shilapi.xcertplay.mirroring.PrimaryPlatform
import com.shilapi.xcertplay.onboarding.PlatformSwitcherDialog

/** Holds only current home-page views. Rendering a different page invalidates them together. */
internal class DiPlayHomeScreen(private val activity: DiPlayActivity) {
    private var status: TextView? = null
    private var connectButton: Button? = null
    private var disconnectButton: Button? = null
    private var lastRunning: Boolean? = null

    fun renderInto(content: LinearLayout) = activity.buildHome(content)

    fun refreshStatus() = activity.refreshHomeStatus()

    fun clearViews() {
        status = null
        connectButton = null
        disconnectButton = null
        lastRunning = null
    }

    private fun DiPlayActivity.buildHome(content: LinearLayout) {
        if (DiPlayPreferences.primaryPlatform(this) == PrimaryPlatform.ANDROID) {
            androidHome(content)
            return
        }
        val compact = isCompactLayout
        if (compact) {
            val card = card().apply { setPadding(dp(12), dp(10), dp(12), dp(10)) }
            status = label(getString(R.string.ready_when_you_are), 16, TEXT, true).apply {
                setPadding(0, 0, 0, dp(8))
            }
            card.addView(status)
            connectButton = button(getString(R.string.connect_phone), true) {
                if (CarPlayBackgroundSession.hasSession()) openProjection()
                else connect(true)
            }
            card.addView(connectButton, matchButton(0, 44))

            val buttonRow = row().apply {
                setPadding(0, dp(8), 0, 0)
                gravity = Gravity.CENTER_VERTICAL
            }
            val usbBtn = button(getString(R.string.connect_with_usb), false) { connect(false) }
            val settingsBtn = button(getString(R.string.settings), false) { page = "settings"; render() }
            buttonRow.addView(usbBtn, LinearLayout.LayoutParams(0, dp(38), 1f))
            buttonRow.addView(space(8), LinearLayout.LayoutParams(dp(8), 1))
            buttonRow.addView(settingsBtn, LinearLayout.LayoutParams(0, dp(38), 1f))
            card.addView(buttonRow)
            card.addView(button(getString(R.string.browser_cast_home_btn), false) {
                startActivity(com.shilapi.xcertplay.browsercast.BrowserCastActivity.intent(this))
            }.apply {
                isSingleLine = true
                ellipsize = android.text.TextUtils.TruncateAt.END
            }, matchButton(8, 38))

            disconnectButton = button(getString(R.string.disconnect), false) {
                disconnectButton?.isEnabled = false
                CarPlayBackgroundSession.stop { runOnUiThread { refreshHomeStatus() } }
            }.apply { visibility = View.GONE }
            card.addView(disconnectButton, matchButton(8, 38))

            content.addView(card)
            setupError?.let { content.addView(label(it, 13, WARNING).apply { setPadding(0, dp(6), 0, 0) }) }
            return
        }

        val wide = resources.configuration.screenWidthDp >= 850
        val body = column()
        val left = column()
        left.addView(label(getString(R.string.your_phone_your_drive), 12, ACCENT, true).apply {
            if (isRealSdkAtLeast(Build.VERSION_CODES.LOLLIPOP)) letterSpacing = .16f
        })
        left.addView(label(getString(R.string.a_familiar_drive), if (wide) 42 else 36, TEXT, true).apply { setPadding(0, dp(12), 0, dp(10)) })
        left.addView(label(getString(R.string.your_maps_music_and_conversations_carplay_right_here_on_yo), 19, MUTED))
        val card = card()
        card.addView(label(getString(R.string.wireless_carplay), 12, ACCENT, true).apply {
            if (isRealSdkAtLeast(Build.VERSION_CODES.LOLLIPOP)) letterSpacing = .12f
        })
        status = label(getString(R.string.ready_when_you_are), 24, TEXT, true).apply { setPadding(0, dp(10), 0, dp(16)) }
        card.addView(status)
        connectButton = button(getString(R.string.connect_phone), true) {
            if (CarPlayBackgroundSession.hasSession()) openProjection()
            else connect(true)
        }
        card.addView(connectButton, matchButton())
        val connectionHint = when (AirPlayPersistence.loadWirelessHotspotMode(this)) {
            WirelessHotspotMode.EXISTING_WIFI -> getString(R.string.existing_wifi_hint)
            WirelessHotspotMode.MANUAL -> getString(R.string.hotspot_hint_manual)
            WirelessHotspotMode.HOSTAPD -> getString(R.string.hotspot_hint_hostapd)
            WirelessHotspotMode.LOCAL_ONLY_HOTSPOT -> getString(R.string.hotspot_hint_local)
            else -> getString(R.string.hotspot_hint_p2p)
        }
        card.addView(label(connectionHint, 15, MUTED).apply { setPadding(0, dp(14), 0, 0) })
        val startupProblem = hotspotStartupResult?.takeIf {
            it != CarHotspotTethering.Result.READY && it != CarHotspotTethering.Result.CANCELLED &&
                CarHotspotSettings.shouldEnable(this, true, AirPlayPersistence.loadWirelessHotspotMode(this)) &&
                com.shilapi.xcertplay.network.CarHotspotStatus.isEnabled(this) != true
        }
        if (startupProblem != null) {
            card.addView(label(hotspotResultText(startupProblem), 15, WARNING))
            card.addView(button(getString(R.string.open_car_hotspot_settings), false) { openCarWifiSettings() }, matchButton(10, 56))
        } else if (carHotspotOff()) {
            card.addView(label(getString(R.string.msg_car_hotspot_off, AirPlayPersistence.loadManualHotspotSsid(this)), 15, WARNING).apply { setPadding(0, dp(14), 0, 0) })
            card.addView(button(getString(R.string.open_car_hotspot_settings), false) { openCarWifiSettings() }, matchButton(10, 56))
        }
        card.addView(button(getString(R.string.choose_iphone), false) { choosePhone() }, matchButton(16, 56))
        card.addView(button(getString(R.string.browser_cast_home_btn), false) {
            startActivity(com.shilapi.xcertplay.browsercast.BrowserCastActivity.intent(this))
        }.apply {
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, matchButton(10, 56))
        disconnectButton = button(getString(R.string.disconnect), false) {
            disconnectButton?.isEnabled = false
            CarPlayBackgroundSession.stop { runOnUiThread { refreshHomeStatus() } }
        }.apply { visibility = View.GONE }
        card.addView(disconnectButton, matchButton(10, 56))
        val right = column().apply { gravity = Gravity.CENTER_HORIZONTAL }
        val logo = ImageView(this).apply {
            setImageResource(R.drawable.ic_carplay)
            contentDescription = getString(R.string.carplay_icon)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        val branding = column().apply {
            gravity = Gravity.CENTER
            addView(logo, LinearLayout.LayoutParams(dp(96), dp(96)))
        }
        right.addView(button(getString(R.string.connect_with_usb), false) { connect(false) }, matchButton())
        right.addView(label(getString(R.string.plug_your_iphone_into_a_usb_data_port_allow_carplay_when_y), 14, MUTED).apply { gravity = Gravity.CENTER; setPadding(dp(8), dp(10), dp(8), dp(24)) })
        right.addView(button(getString(R.string.settings), false) { page = "settings"; render() }, matchButton())
        right.addView(label(getString(R.string.make_diplay_feel_right_for_your_car), 14, MUTED).apply { gravity = Gravity.CENTER; setPadding(0, dp(10), 0, dp(24)) })
        right.addView(label("${getString(R.string.home_public_preview)}${version()}", 12, MUTED).apply {
            if (isRealSdkAtLeast(Build.VERSION_CODES.LOLLIPOP)) letterSpacing = .08f
        })
        if (wide) {
            // Both rows share column widths. The USB button starts at the wireless
            // card's top edge, independently of hero wrapping or font scaling.
            fun columns(first: View, second: View, stretchSecond: Boolean = false) = row().apply {
                gravity = Gravity.TOP
                addView(first, LinearLayout.LayoutParams(0, -2, 1.6f))
                addView(space(40), LinearLayout.LayoutParams(dp(40), 1))
                addView(second, LinearLayout.LayoutParams(0, if (stretchSecond) -1 else -2, 1f))
            }
            body.addView(columns(left, branding, true))
            body.addView(space(26))
            body.addView(columns(card, right))
        } else {
            body.addView(left)
            body.addView(space(26))
            body.addView(card)
            body.addView(space(26))
            body.addView(branding)
            body.addView(space(24))
            body.addView(right)
        }
        setupError?.let { body.addView(label(it, 16, WARNING).apply { setPadding(0, dp(16), 0, 0) }) }
        content.addView(body)
    }

    private fun DiPlayActivity.androidHome(content: LinearLayout) {
        val conf = resources.configuration
        val isLandscape = conf.orientation == Configuration.ORIENTATION_LANDSCAPE
        val swDp = conf.screenWidthDp
        val shDp = conf.screenHeightDp

        val isUltraCompact = shDp < 360
        val isCompact = isUltraCompact || shDp < 460 || swDp < 560
        val wide = (isLandscape || swDp >= 600) && swDp >= 580

        // 1. Top Header Row: Page Title + Subtitle + Switch to iOS Button
        val headerRow = row().apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(if (isUltraCompact) 4 else if (isCompact) 6 else 14))
        }

        val titleCol = column()
        val titleLine = row().apply { gravity = Gravity.CENTER_VERTICAL }
        titleLine.addView(label(getString(R.string.android_home_title), if (isUltraCompact) 17 else if (isCompact) 19 else 24, TEXT, true))
        val badge = TextView(this).apply {
            text = getString(R.string.android_home_badge)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isCompact) 10f else 11.5f)
            setTextColor(READY)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            val bg = GradientDrawable().apply {
                setColor(Color.argb(35, 16, 185, 129))
                cornerRadius = dp(if (isCompact) 4 else 6).toFloat()
                setStroke(dp(1), Color.argb(80, 16, 185, 129))
            }
            background = bg
            val padH = dp(if (isCompact) 6 else 8)
            val padV = dp(if (isUltraCompact) 1 else 2)
            setPadding(padH, padV, padH, padV)
        }
        titleLine.addView(badge, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = dp(if (isCompact) 6 else 10)
        })
        titleCol.addView(titleLine)
        titleCol.addView(label(getString(R.string.android_home_sub), if (isUltraCompact) 10.5f.toInt() else if (isCompact) 11 else 13, MUTED).apply {
            setPadding(0, dp(if (isCompact) 1 else 3), 0, 0)
        })
        headerRow.addView(titleCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val switchIosBtn = button(getString(R.string.android_home_switch_ios), false) {
            com.shilapi.xcertplay.onboarding.PlatformSwitcherDialog(this) {
                render()
            }.show()
        }.apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isCompact) 12f else 13.5f)
            setPadding(dp(if (isCompact) 10 else 16), 0, dp(if (isCompact) 10 else 16), 0)
            minHeight = 0
            isSingleLine = true
        }
        val settingsBtn = button(getString(R.string.settings), false) {
            page = "settings"
            render()
        }.apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isCompact) 12f else 13.5f)
            setPadding(dp(if (isCompact) 10 else 16), 0, dp(if (isCompact) 10 else 16), 0)
            minHeight = 0
            isSingleLine = true
        }
        val hdrBtnH = dp(if (isUltraCompact) 34 else if (isCompact) 38 else 44)
        headerRow.addView(switchIosBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, hdrBtnH))
        headerRow.addView(settingsBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, hdrBtnH).apply {
            leftMargin = dp(if (isCompact) 6 else 10)
        })
        content.addView(headerRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // 2. 4-Mode Service Cards (2x2 Grid on landscape/wide, vertical stack on portrait)
        val cardsRow = (if (wide) row().apply { isBaselineAligned = false } else column()).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        val cardPad = dp(if (isUltraCompact) 10 else if (isCompact) 12 else 14)
        val tileDim = dp(if (isUltraCompact) 32 else if (isCompact) 36 else 40)
        val tilePad = dp(if (isUltraCompact) 6 else 7)
        val btnH = dp(if (isUltraCompact) 34 else if (isCompact) 36 else 42)

        // CARD A: Baidu CarLife+
        val cardCarLife = card().apply {
            setPadding(cardPad, cardPad, cardPad, cardPad)
            // Header
            val h = row().apply { gravity = Gravity.CENTER_VERTICAL }
            val iconTile = FrameLayout(activity).apply {
                background = GradientDrawable().apply {
                    colors = intArrayOf(Color.rgb(16, 185, 129), Color.rgb(5, 150, 105))
                    cornerRadius = dp(if (isCompact) 10 else 14).toFloat()
                }
                val iv = ImageView(activity).apply {
                    setImageDrawable(AppCompatResources.getDrawable(activity, R.drawable.ic_brand_android))
                    setPadding(tilePad, tilePad, tilePad, tilePad)
                }
                addView(iv, FrameLayout.LayoutParams(tileDim, tileDim, Gravity.CENTER))
            }
            h.addView(iconTile, LinearLayout.LayoutParams(tileDim, tileDim).apply {
                rightMargin = dp(if (isCompact) 10 else 12)
            })

            val meta = column()
            val nameRow = row().apply { gravity = Gravity.CENTER_VERTICAL }
            nameRow.addView(label(getString(R.string.carlife_waiting_title) + "+", if (isUltraCompact) 14 else if (isCompact) 15 else 18, TEXT, true))
            val tag = TextView(activity).apply {
                text = getString(R.string.android_home_carlife_tag)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isCompact) 9.5f else 11f)
                setTextColor(READY)
                background = GradientDrawable().apply {
                    setColor(Color.argb(30, 16, 185, 129))
                    cornerRadius = dp(4).toFloat()
                }
                setPadding(dp(5), dp(1), dp(5), dp(1))
            }
            nameRow.addView(tag, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = dp(if (isCompact) 6 else 8)
            })
            meta.addView(nameRow)
            meta.addView(label(getString(R.string.android_home_carlife_desc), if (isUltraCompact) 10 else if (isCompact) 10.5f.toInt() else 12, MUTED).apply {
                setPadding(0, dp(if (isCompact) 1 else 2), 0, 0)
            })
            h.addView(meta, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(h)

            // Features Checklist (compact in landscape 2x2 so all 4 cards fit comfortably)
            if (!wide || shDp >= 560) {
                addView(space(if (isUltraCompact) 4 else if (isCompact) 6 else 8))
                val featSize = if (isUltraCompact) 10 else if (isCompact) 11 else 12
                val featPad = dp(1)
                addView(label("✓ " + getString(R.string.onboarding_android_feat1), featSize, MUTED).apply {
                    setPadding(0, featPad, 0, featPad)
                })
                addView(label("✓ " + getString(R.string.onboarding_android_feat2), featSize, MUTED).apply {
                    setPadding(0, featPad, 0, featPad)
                })
                addView(label("✓ " + getString(R.string.onboarding_android_feat3), featSize, MUTED).apply {
                    setPadding(0, featPad, 0, featPad)
                })
            }

            // Actions Row
            addView(space(if (isUltraCompact) 6 else if (isCompact) 8 else 10))
            val actRow = row()
            val launchBtn = button(getString(R.string.android_home_carlife_launch), true) {
                startActivity(com.shilapi.xcertplay.carlife.CarLifeActivity.intentForWireless(activity))
            }.apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isCompact) 12f else 13.5f)
                setPadding(dp(4), 0, dp(4), 0)
                minHeight = 0
                isSingleLine = true
            }
            val ipBtn = button(getString(R.string.android_home_carlife_manual_ip), false) {
                promptCarLifeManualIp()
            }.apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isCompact) 11.5f else 13f)
                setPadding(dp(4), 0, dp(4), 0)
                minHeight = 0
                isSingleLine = true
            }
            actRow.addView(launchBtn, LinearLayout.LayoutParams(0, btnH, 1.6f).apply { rightMargin = dp(if (isCompact) 6 else 10) })
            actRow.addView(ipBtn, LinearLayout.LayoutParams(0, btnH, 1f))
            addView(actRow)
        }

        // CARD B: Android Auto
        val cardAa = card().apply {
            setPadding(cardPad, cardPad, cardPad, cardPad)
            // Header
            val h = row().apply { gravity = Gravity.CENTER_VERTICAL }
            val iconTile = FrameLayout(activity).apply {
                background = GradientDrawable().apply {
                    colors = intArrayOf(Color.rgb(59, 130, 246), Color.rgb(37, 99, 235))
                    cornerRadius = dp(if (isCompact) 10 else 14).toFloat()
                }
                val iv = ImageView(activity).apply {
                    setImageDrawable(AppCompatResources.getDrawable(activity, R.drawable.ic_dp_navigation))
                    setPadding(tilePad, tilePad, tilePad, tilePad)
                }
                addView(iv, FrameLayout.LayoutParams(tileDim, tileDim, Gravity.CENTER))
            }
            h.addView(iconTile, LinearLayout.LayoutParams(tileDim, tileDim).apply {
                rightMargin = dp(if (isCompact) 10 else 12)
            })

            val meta = column()
            val nameRow = row().apply { gravity = Gravity.CENTER_VERTICAL }
            nameRow.addView(label("Android Auto", if (isUltraCompact) 14 else if (isCompact) 15 else 18, TEXT, true))
            val tag = TextView(activity).apply {
                text = getString(R.string.android_home_aa_tag)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isCompact) 9.5f else 11f)
                setTextColor(ACCENT)
                background = GradientDrawable().apply {
                    setColor(Color.argb(30, 59, 130, 246))
                    cornerRadius = dp(4).toFloat()
                }
                setPadding(dp(5), dp(1), dp(5), dp(1))
            }
            nameRow.addView(tag, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = dp(if (isCompact) 6 else 8)
            })
            meta.addView(nameRow)
            meta.addView(label(getString(R.string.android_home_aa_desc), if (isUltraCompact) 10 else if (isCompact) 10.5f.toInt() else 12, MUTED).apply {
                setPadding(0, dp(if (isCompact) 1 else 2), 0, 0)
            })
            h.addView(meta, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(h)

            // Actions Row
            addView(space(if (isUltraCompact) 6 else if (isCompact) 8 else 10))
            val actRow = row()
            val launchBtn = button(getString(R.string.android_home_aa_launch), true) {
                startActivity(AndroidAutoActivity.intentForListening(activity))
            }.apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isCompact) 12f else 13.5f)
                setPadding(dp(4), 0, dp(4), 0)
                minHeight = 0
                isSingleLine = true
            }
            val helpBtn = button(getString(R.string.android_home_aa_help), false) {
                themedAlertDialogBuilder()
                    .setTitle(R.string.android_home_aa_help)
                    .setMessage(R.string.aa_desktop_waiting_hint)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            }.apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isCompact) 11.5f else 13f)
                setPadding(dp(4), 0, dp(4), 0)
                minHeight = 0
                isSingleLine = true
            }
            actRow.addView(launchBtn, LinearLayout.LayoutParams(0, btnH, 1.6f).apply { rightMargin = dp(if (isCompact) 6 else 10) })
            actRow.addView(helpBtn, LinearLayout.LayoutParams(0, btnH, 1f))
            addView(actRow)
        }

        // CARD C: ICCOA CarLink (Xiaomi CarWith / OPPO Car+ / vivo Jovi InCar)
        val cardCarLink = card().apply {
            setPadding(cardPad, cardPad, cardPad, cardPad)
            val h = row().apply { gravity = Gravity.CENTER_VERTICAL }
            val iconTile = FrameLayout(activity).apply {
                background = GradientDrawable().apply {
                    colors = intArrayOf(Color.rgb(249, 115, 22), Color.rgb(234, 88, 12))
                    cornerRadius = dp(if (isCompact) 10 else 14).toFloat()
                }
                val iv = ImageView(activity).apply {
                    setImageDrawable(AppCompatResources.getDrawable(activity, R.drawable.ic_dp_connection))
                    setPadding(tilePad, tilePad, tilePad, tilePad)
                }
                addView(iv, FrameLayout.LayoutParams(tileDim, tileDim, Gravity.CENTER))
            }
            h.addView(iconTile, LinearLayout.LayoutParams(tileDim, tileDim).apply {
                rightMargin = dp(if (isCompact) 10 else 12)
            })
            val meta = column()
            val nameRow = row().apply { gravity = Gravity.CENTER_VERTICAL }
            nameRow.addView(label("ICCOA CarLink", if (isUltraCompact) 14 else if (isCompact) 15 else 18, TEXT, true))
            val tag = TextView(activity).apply {
                text = getString(R.string.android_home_carlink_tag)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isCompact) 9.5f else 11f)
                setTextColor(Color.rgb(234, 88, 12))
                background = GradientDrawable().apply {
                    setColor(Color.argb(30, 249, 115, 22))
                    cornerRadius = dp(4).toFloat()
                }
                setPadding(dp(5), dp(1), dp(5), dp(1))
            }
            nameRow.addView(tag, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = dp(if (isCompact) 6 else 8)
            })
            meta.addView(nameRow)
            meta.addView(label(getString(R.string.android_home_carlink_desc), if (isUltraCompact) 10 else if (isCompact) 10.5f.toInt() else 12, MUTED).apply {
                setPadding(0, dp(if (isCompact) 1 else 2), 0, 0)
            })
            h.addView(meta, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(h)

            addView(space(if (isUltraCompact) 6 else if (isCompact) 8 else 10))
            val actRow = row()
            val launchBtn = button(getString(R.string.android_home_carlink_launch), true) {
                startActivity(com.shilapi.xcertplay.carlink.CarLinkActivity.intent(activity))
            }.apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isCompact) 12f else 13.5f)
                setPadding(dp(4), 0, dp(4), 0)
                minHeight = 0
                isSingleLine = true
            }
            actRow.addView(launchBtn, LinearLayout.LayoutParams(0, btnH, 1f))
            addView(actRow)
        }

        // CARD D: Huawei HiCar (OpenHC)
        val cardHiCar = card().apply {
            setPadding(cardPad, cardPad, cardPad, cardPad)
            val h = row().apply { gravity = Gravity.CENTER_VERTICAL }
            val iconTile = FrameLayout(activity).apply {
                background = GradientDrawable().apply {
                    colors = intArrayOf(Color.rgb(225, 29, 72), Color.rgb(190, 18, 60))
                    cornerRadius = dp(if (isCompact) 10 else 14).toFloat()
                }
                val iv = ImageView(activity).apply {
                    setImageDrawable(AppCompatResources.getDrawable(activity, R.drawable.ic_dp_connection))
                    setPadding(tilePad, tilePad, tilePad, tilePad)
                }
                addView(iv, FrameLayout.LayoutParams(tileDim, tileDim, Gravity.CENTER))
            }
            h.addView(iconTile, LinearLayout.LayoutParams(tileDim, tileDim).apply {
                rightMargin = dp(if (isCompact) 10 else 12)
            })
            val meta = column()
            val nameRow = row().apply { gravity = Gravity.CENTER_VERTICAL }
            nameRow.addView(label(getString(R.string.android_home_hicar_title), if (isUltraCompact) 14 else if (isCompact) 15 else 18, TEXT, true))
            val tag = TextView(activity).apply {
                text = getString(R.string.android_home_hicar_tag)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isCompact) 9.5f else 11f)
                setTextColor(Color.rgb(225, 29, 72))
                background = GradientDrawable().apply {
                    setColor(Color.argb(30, 225, 29, 72))
                    cornerRadius = dp(4).toFloat()
                }
                setPadding(dp(5), dp(1), dp(5), dp(1))
            }
            nameRow.addView(tag, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = dp(if (isCompact) 6 else 8)
            })
            meta.addView(nameRow)
            meta.addView(label(getString(R.string.android_home_hicar_desc), if (isUltraCompact) 10 else if (isCompact) 10.5f.toInt() else 12, MUTED).apply {
                setPadding(0, dp(if (isCompact) 1 else 2), 0, 0)
            })
            h.addView(meta, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(h)

            addView(space(if (isUltraCompact) 6 else if (isCompact) 8 else 10))
            val actRow = row()
            val launchBtn = button(getString(R.string.android_home_hicar_launch), true) {
                startActivity(com.shilapi.xcertplay.hicar.HiCarActivity.intentForAuto(activity))
            }.apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isCompact) 12f else 13.5f)
                setPadding(dp(4), 0, dp(4), 0)
                minHeight = 0
                isSingleLine = true
            }
            val usbBtn = button(getString(R.string.android_home_hicar_usb), false) {
                startActivity(com.shilapi.xcertplay.hicar.HiCarActivity.intentForUsb(activity))
            }.apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isCompact) 11.5f else 13f)
                setPadding(dp(4), 0, dp(4), 0)
                minHeight = 0
                isSingleLine = true
            }
            actRow.addView(launchBtn, LinearLayout.LayoutParams(0, btnH, 1.8f).apply { rightMargin = dp(if (isCompact) 6 else 10) })
            actRow.addView(usbBtn, LinearLayout.LayoutParams(0, btnH, 0.9f))
            addView(actRow)
        }

        val cardsRow2 = LinearLayout(this).apply {
            orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            isBaselineAligned = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(if (isCompact) 10 else 12)
                bottomMargin = dp(12)
            }
        }

        // CARD E: Samsung CarLink (One UI CarLife+ Samsung Edition)
        val cardSamsung = card().apply {
            setPadding(cardPad, cardPad, cardPad, cardPad)
            val h = row().apply { gravity = Gravity.CENTER_VERTICAL }
            val iconTile = FrameLayout(activity).apply {
                background = GradientDrawable().apply {
                    colors = intArrayOf(Color.rgb(20, 40, 160), Color.rgb(37, 99, 235))
                    cornerRadius = dp(if (isCompact) 10 else 14).toFloat()
                }
                val iv = ImageView(activity).apply {
                    setImageDrawable(AppCompatResources.getDrawable(activity, R.drawable.ic_brand_android))
                    setPadding(tilePad, tilePad, tilePad, tilePad)
                }
                addView(iv, FrameLayout.LayoutParams(tileDim, tileDim, Gravity.CENTER))
            }
            h.addView(iconTile, LinearLayout.LayoutParams(tileDim, tileDim).apply {
                rightMargin = dp(if (isCompact) 10 else 12)
            })
            val meta = column()
            val nameRow = row().apply { gravity = Gravity.CENTER_VERTICAL }
            nameRow.addView(label(getString(R.string.samsung_carlink_title), if (isUltraCompact) 14 else if (isCompact) 15 else 18, TEXT, true))
            val tag = TextView(activity).apply {
                text = getString(R.string.android_home_samsung_tag)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isCompact) 9.5f else 11f)
                setTextColor(ACCENT)
                background = GradientDrawable().apply {
                    setColor(Color.argb(30, 59, 130, 246))
                    cornerRadius = dp(4).toFloat()
                }
                setPadding(dp(5), dp(1), dp(5), dp(1))
            }
            nameRow.addView(tag, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = dp(if (isCompact) 6 else 8)
            })
            meta.addView(nameRow)
            meta.addView(label(getString(R.string.android_home_samsung_desc), if (isUltraCompact) 10 else if (isCompact) 10.5f.toInt() else 12, MUTED).apply {
                setPadding(0, dp(if (isCompact) 1 else 2), 0, 0)
            })
            h.addView(meta, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(h)

            addView(space(if (isUltraCompact) 6 else if (isCompact) 8 else 10))
            val actRow = row()
            val launchBtn = button(getString(R.string.android_home_samsung_launch), true) {
                startActivity(com.shilapi.xcertplay.carlife.CarLifeActivity.intentForSamsungWireless(activity))
            }.apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isCompact) 12f else 13.5f)
                setPadding(dp(4), 0, dp(4), 0)
                minHeight = 0
                isSingleLine = true
            }
            val ipBtn = button(getString(R.string.android_home_carlife_manual_ip), false) {
                promptCarLifeManualIp(samsungMode = true)
            }.apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isCompact) 11.5f else 13f)
                setPadding(dp(4), 0, dp(4), 0)
                minHeight = 0
                isSingleLine = true
            }
            actRow.addView(launchBtn, LinearLayout.LayoutParams(0, btnH, 1.6f).apply { rightMargin = dp(if (isCompact) 6 else 10) })
            actRow.addView(ipBtn, LinearLayout.LayoutParams(0, btnH, 1f))
            addView(actRow)
        }

        // CARD F: Browser Cast Mode (Android & iOS)
        val cardBrowserCast = card().apply {
            setPadding(cardPad, cardPad, cardPad, cardPad)
            val h = row().apply { gravity = Gravity.CENTER_VERTICAL }
            val iconTile = FrameLayout(activity).apply {
                background = GradientDrawable().apply {
                    colors = intArrayOf(Color.rgb(14, 165, 233), Color.rgb(2, 132, 199))
                    cornerRadius = dp(if (isCompact) 10 else 14).toFloat()
                }
                val iv = ImageView(activity).apply {
                    setImageDrawable(AppCompatResources.getDrawable(activity, R.drawable.ic_dp_connection))
                    setPadding(tilePad, tilePad, tilePad, tilePad)
                }
                addView(iv, FrameLayout.LayoutParams(tileDim, tileDim, Gravity.CENTER))
            }
            h.addView(iconTile, LinearLayout.LayoutParams(tileDim, tileDim).apply {
                rightMargin = dp(if (isCompact) 10 else 12)
            })
            val meta = column()
            val nameRow = row().apply { gravity = Gravity.CENTER_VERTICAL }
            nameRow.addView(label(getString(R.string.browser_cast_title), if (isUltraCompact) 14 else if (isCompact) 15 else 18, TEXT, true))
            val tag = TextView(activity).apply {
                text = getString(R.string.android_home_browser_cast_tag)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isCompact) 9.5f else 11f)
                setTextColor(Color.rgb(14, 165, 233))
                background = GradientDrawable().apply {
                    setColor(Color.argb(30, 14, 165, 233))
                    cornerRadius = dp(4).toFloat()
                }
                setPadding(dp(5), dp(1), dp(5), dp(1))
            }
            nameRow.addView(tag, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = dp(if (isCompact) 6 else 8)
            })
            meta.addView(nameRow)
            meta.addView(label(getString(R.string.android_home_browser_cast_desc), if (isUltraCompact) 10 else if (isCompact) 10.5f.toInt() else 12, MUTED).apply {
                setPadding(0, dp(if (isCompact) 1 else 2), 0, 0)
            })
            h.addView(meta, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(h)

            addView(space(if (isUltraCompact) 6 else if (isCompact) 8 else 10))
            val actRow = row()
            val launchBtn = button(getString(R.string.android_home_browser_cast_launch), true) {
                startActivity(com.shilapi.xcertplay.browsercast.BrowserCastActivity.intent(activity))
            }.apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isCompact) 12f else 13.5f)
                setPadding(dp(4), 0, dp(4), 0)
                minHeight = 0
                isSingleLine = true
            }
            actRow.addView(launchBtn, LinearLayout.LayoutParams(0, btnH, 1f))
            addView(actRow)
        }

        val cardsRow3 = LinearLayout(this).apply {
            orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            isBaselineAligned = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                bottomMargin = dp(12)
            }
        }

        if (wide) {
            val cardGap = dp(if (isCompact) 8 else 12)
            cardsRow.addView(cardCarLink, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = cardGap
            })
            cardsRow.addView(cardHiCar, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = cardGap
            })
            cardsRow2.addView(cardCarLife, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = cardGap
            })
            cardsRow2.addView(cardAa, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = cardGap
            })
            cardsRow3.addView(cardSamsung, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = cardGap
            })
            cardsRow3.addView(cardBrowserCast, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = cardGap
            })
        } else {
            cardsRow.addView(cardCarLink, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(if (isCompact) 10 else 14)
            })
            cardsRow.addView(cardHiCar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            cardsRow2.addView(cardCarLife, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(if (isCompact) 10 else 14)
            })
            cardsRow2.addView(cardAa, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            cardsRow3.addView(cardSamsung, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(if (isCompact) 10 else 14)
            })
            cardsRow3.addView(cardBrowserCast, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }

        content.addView(cardsRow)
        content.addView(cardsRow2)
        content.addView(cardsRow3)
    }

    private fun DiPlayActivity.promptCarLifeManualIp(samsungMode: Boolean = false) {
        val input = dialogEditText {
            hint = "192.168.43.xxx"
            setText(getSharedPreferences("carlife", Context.MODE_PRIVATE).getString("manual_host", ""))
            setSingleLine()
        }
        val box = column().apply {
            setPadding(dp(20), dp(8), dp(20), dp(8))
            addView(input)
        }
        themedAlertDialogBuilder()
            .setTitle(R.string.carlife_wireless_ip_dialog_title)
            .setMessage(R.string.carlife_wireless_ip_dialog_message)
            .setView(box)
            .setPositiveButton(R.string.carlife_connect) { _, _ ->
                val host = input.text.toString().trim()
                if (host.isNotEmpty()) {
                    getSharedPreferences("carlife", Context.MODE_PRIVATE)
                        .edit()
                        .putString("manual_host", host)
                        .apply()
                    val launchIntent = if (samsungMode) {
                        com.shilapi.xcertplay.carlife.CarLifeActivity.intentForSamsungWireless(this, host)
                    } else {
                        com.shilapi.xcertplay.carlife.CarLifeActivity.intentForWireless(this, host)
                    }
                    startActivity(launchIntent)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun DiPlayActivity.refreshHomeStatus() {
        val running = CarPlayBackgroundSession.hasSession()
        status?.text = when {
            setupError != null -> getString(R.string.setup_needs_attention)
            CarPlayBackgroundSession.active -> getString(R.string.carplay_connected)
            running -> getString(R.string.connecting_to_your_iphone)
            DiPlayPreferences.phoneAddress(this) != null -> "${getString(R.string.status_ready_for_prefix)}${DiPlayPreferences.phoneName(this)}"
            else -> getString(R.string.ready_when_you_are)
        }
        if (lastRunning != running) {
            connectButton?.text = if (running) getString(R.string.open_carplay) else getString(R.string.connect_phone)
            disconnectButton?.visibility = if (running) View.VISIBLE else View.GONE
            disconnectButton?.isEnabled = true
            lastRunning = running
        }
        connectButton?.isEnabled = setupError == null
        refreshReconnectBar()
        refreshReadiness()
    }
}
