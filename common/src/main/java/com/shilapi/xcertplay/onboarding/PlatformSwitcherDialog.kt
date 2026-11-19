package com.shilapi.xcertplay.onboarding

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.content.res.AppCompatResources
import com.shilapi.xcertplay.DiPlayPreferences
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.mirroring.PrimaryPlatform

/**
 * Settings platform switcher modal dialog for smoothly changing primary phone platform.
 *
 * Implements high-fidelity Design Screen 4 (Settings Platform Switcher).
 */
class PlatformSwitcherDialog(
    private val activity: Activity,
    private val onPlatformChanged: (PrimaryPlatform) -> Unit,
) : Dialog(activity) {

    private var selectedPlatform: PrimaryPlatform =
        DiPlayPreferences.primaryPlatform(activity) ?: PrimaryPlatform.IOS

    private lateinit var appleOptionView: View
    private lateinit var androidOptionView: View
    private lateinit var appleRadio: View
    private lateinit var androidRadio: View

    init {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        setContentView(buildView())
    }

    private fun dp(v: Int): Int = (v * activity.resources.displayMetrics.density).toInt()

    private fun buildView(): View {
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val bg = GradientDrawable().apply {
                colors = intArrayOf(Color.rgb(24, 32, 46), Color.rgb(13, 17, 26))
                cornerRadius = dp(24).toFloat()
                setStroke(dp(1), Color.argb(40, 255, 255, 255))
            }
            background = bg
            val p = dp(28)
            setPadding(p, p, p, p)
        }

        // Header
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val headerText = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        val title = TextView(activity).apply {
            text = activity.getString(R.string.settings_primary_platform_title)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
        }
        val sub = TextView(activity).apply {
            text = activity.getString(R.string.settings_primary_platform_prompt)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(Color.rgb(148, 163, 184))
        }
        headerText.addView(title)
        headerText.addView(sub, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(4)
        })
        header.addView(headerText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val closeBtn = TextView(activity).apply {
            text = "✕"
            setTextColor(Color.rgb(148, 163, 184))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            gravity = Gravity.CENTER
            val cbg = GradientDrawable().apply {
                setColor(Color.argb(30, 255, 255, 255))
                cornerRadius = dp(16).toFloat()
            }
            background = cbg
            setOnClickListener { dismiss() }
        }
        header.addView(closeBtn, LinearLayout.LayoutParams(dp(32), dp(32)))
        root.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(20)
        })

        // Options List
        val optionsList = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }

        appleOptionView = buildOptionItem(
            platform = PrimaryPlatform.IOS,
            iconRes = R.drawable.ic_brand_apple,
            iconColors = intArrayOf(Color.rgb(59, 130, 246), Color.rgb(99, 102, 241)),
            titleText = activity.getString(R.string.settings_primary_platform_ios),
            descText = activity.getString(R.string.settings_primary_platform_ios_desc),
        ) {
            selectedPlatform = PrimaryPlatform.IOS
            updateSelectionState()
        }
        optionsList.addView(appleOptionView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(12)
        })

        androidOptionView = buildOptionItem(
            platform = PrimaryPlatform.ANDROID,
            iconRes = R.drawable.ic_brand_android,
            iconColors = intArrayOf(Color.rgb(16, 185, 129), Color.rgb(5, 150, 105)),
            titleText = activity.getString(R.string.settings_primary_platform_android),
            descText = activity.getString(R.string.settings_primary_platform_android_desc),
        ) {
            selectedPlatform = PrimaryPlatform.ANDROID
            updateSelectionState()
        }
        optionsList.addView(androidOptionView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        root.addView(optionsList, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(24)
        })

        // Footer
        val footer = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val tip = TextView(activity).apply {
            text = activity.getString(R.string.settings_primary_platform_desc)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(Color.rgb(100, 116, 139))
        }
        footer.addView(tip, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            rightMargin = dp(12)
        })

        val cancelBtn = TextView(activity).apply {
            text = activity.getString(android.R.string.cancel)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(Color.rgb(203, 213, 225))
            gravity = Gravity.CENTER
            val cbg = GradientDrawable().apply {
                setColor(Color.argb(20, 255, 255, 255))
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), Color.argb(40, 255, 255, 255))
            }
            background = cbg
            setPadding(dp(18), dp(10), dp(18), dp(10))
            setOnClickListener { dismiss() }
        }
        footer.addView(cancelBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)).apply {
            rightMargin = dp(10)
        })

        val confirmBtn = TextView(activity).apply {
            text = activity.getString(R.string.settings_primary_platform_confirm)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            gravity = Gravity.CENTER
            val cbg = GradientDrawable().apply {
                setColor(Color.rgb(59, 130, 246))
                cornerRadius = dp(12).toFloat()
            }
            background = cbg
            setPadding(dp(22), dp(10), dp(22), dp(10))
            setOnClickListener {
                DiPlayPreferences.savePrimaryPlatform(activity, selectedPlatform)
                dismiss()
                onPlatformChanged(selectedPlatform)
            }
        }
        footer.addView(confirmBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)))

        root.addView(footer, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        updateSelectionState()

        val wide = activity.resources.configuration.screenWidthDp >= 640
        return FrameLayout(activity).apply {
            val lp = FrameLayout.LayoutParams(if (wide) dp(620) else ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.CENTER
                val margin = dp(20)
                setMargins(margin, margin, margin, margin)
            }
            addView(root, lp)
        }
    }

    private fun buildOptionItem(
        platform: PrimaryPlatform,
        iconRes: Int,
        iconColors: IntArray,
        titleText: String,
        descText: String,
        onClick: () -> Unit,
    ): View {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            setOnClickListener { onClick() }
        }

        // Icon Tile
        val iconTile = FrameLayout(activity).apply {
            val tileBg = GradientDrawable().apply {
                colors = iconColors
                cornerRadius = dp(12).toFloat()
            }
            background = tileBg
            val iv = ImageView(activity).apply {
                setImageDrawable(AppCompatResources.getDrawable(activity, iconRes))
                val pad = dp(8)
                setPadding(pad, pad, pad, pad)
            }
            addView(iv, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.CENTER))
        }
        row.addView(iconTile, LinearLayout.LayoutParams(dp(44), dp(44)).apply { rightMargin = dp(14) })

        // Text Column
        val col = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        val tRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val t = TextView(activity).apply {
            text = titleText
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
        }

        val currentPlatform = DiPlayPreferences.primaryPlatform(activity)
        if (currentPlatform == platform) {
            tRow.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val curBadge = TextView(activity).apply {
                text = activity.getString(R.string.settings_primary_platform_current)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                setTextColor(Color.rgb(52, 211, 153))
                isSingleLine = true
                val bg = GradientDrawable().apply {
                    setColor(Color.argb(40, 16, 185, 129))
                    cornerRadius = dp(4).toFloat()
                }
                background = bg
                setPadding(dp(6), dp(1), dp(6), dp(1))
            }
            tRow.addView(curBadge, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = dp(8)
            })
        } else {
            tRow.addView(t, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        col.addView(tRow)

        val d = TextView(activity).apply {
            text = descText
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(Color.rgb(148, 163, 184))
        }
        col.addView(d, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(2)
        })

        row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            rightMargin = dp(12)
        })

        // Radio check indicator
        val radio = View(activity)
        if (platform == PrimaryPlatform.IOS) appleRadio = radio else androidRadio = radio
        row.addView(radio, LinearLayout.LayoutParams(dp(22), dp(22)))

        return row
    }

    private fun updateSelectionState() {
        val isApple = selectedPlatform == PrimaryPlatform.IOS

        // Apple Option Box Background
        val appleBg = GradientDrawable().apply {
            cornerRadius = dp(16).toFloat()
            if (isApple) {
                setColor(Color.argb(30, 59, 130, 246))
                setStroke(dp(2), Color.rgb(59, 130, 246))
            } else {
                setColor(Color.argb(12, 255, 255, 255))
                setStroke(dp(1), Color.argb(20, 255, 255, 255))
            }
        }
        appleOptionView.background = appleBg

        // Android Option Box Background
        val androidBg = GradientDrawable().apply {
            cornerRadius = dp(16).toFloat()
            if (!isApple) {
                setColor(Color.argb(30, 16, 185, 129))
                setStroke(dp(2), Color.rgb(16, 185, 129))
            } else {
                setColor(Color.argb(12, 255, 255, 255))
                setStroke(dp(1), Color.argb(20, 255, 255, 255))
            }
        }
        androidOptionView.background = androidBg

        // Radios
        appleRadio.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            if (isApple) {
                setColor(Color.rgb(59, 130, 246))
            } else {
                setColor(Color.TRANSPARENT)
                setStroke(dp(2), Color.argb(80, 255, 255, 255))
            }
        }

        androidRadio.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            if (!isApple) {
                setColor(Color.rgb(16, 185, 129))
            } else {
                setColor(Color.TRANSPARENT)
                setStroke(dp(2), Color.argb(80, 255, 255, 255))
            }
        }
    }
}
