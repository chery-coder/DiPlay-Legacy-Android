package com.shilapi.xcertplay.onboarding

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.content.res.AppCompatResources
import com.shilapi.xcertplay.DiPlayPreferences
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.mirroring.PrimaryPlatform
import com.shilapi.xcertplay.settings.SettingsTheme

/**
 * First-run full-screen onboarding modal for selecting primary phone platform (iOS vs Android).
 *
 * Implements the high-fidelity cockpit HMI specification with full light/dark theme support.
 */
class PlatformOnboardingDialog(
    private val activity: Activity,
    private val theme: SettingsTheme = SettingsTheme.resolveForApp(activity),
    private val onPlatformSelected: (PrimaryPlatform) -> Unit,
) : Dialog(
    activity,
    if (theme.night) android.R.style.Theme_Black_NoTitleBar_Fullscreen
    else android.R.style.Theme_Light_NoTitleBar_Fullscreen,
) {

    init {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        window?.setBackgroundDrawable(ColorDrawable(theme.background))
        setContentView(buildView())
        setCancelable(false)
        setCanceledOnTouchOutside(false)
    }

    private fun dp(v: Int): Int = (v * activity.resources.displayMetrics.density).toInt()

    private fun buildView(): View {
        val root = FrameLayout(activity).apply {
            setBackgroundColor(theme.background)
        }

        val scroll = ScrollView(activity).apply {
            isFillViewport = true
            clipToPadding = false
        }

        val conf = activity.resources.configuration
        val isLandscape = conf.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val swDp = conf.screenWidthDp
        val shDp = conf.screenHeightDp

        // Multi-tier automotive display adaptation:
        // 1. Ultra-compact: 800x480 @ 240dpi (shDp < 360), small split-windows
        val isUltraCompact = shDp < 360
        // 2. Compact: 1024x600 @ 213dpi/160dpi, 800x480 @ 160dpi (shDp < 460 || swDp < 560)
        val isCompact = isUltraCompact || shDp < 460 || swDp < 560
        // 3. Side-by-side mode: only enabled when screen has sufficient horizontal width (>= 560dp)
        val isSideBySide = (isLandscape || swDp >= 600) && swDp >= 560

        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            val padH = dp(if (isCompact) 16 else 24)
            val padV = dp(if (isUltraCompact) 6 else if (isCompact) 10 else 20)
            setPadding(padH, padV, padH, padV)
        }

        // 1. Badge Pill
        val badge = TextView(activity).apply {
            text = activity.getString(R.string.onboarding_step_badge)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isCompact) 10.5f else 12f)
            setTextColor(theme.accent)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            val bg = GradientDrawable().apply {
                setColor(theme.railSelected)
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1), theme.railSelectedBorder)
            }
            background = bg
            setPadding(dp(if (isCompact) 10 else 14), dp(if (isUltraCompact) 2 else 4), dp(if (isCompact) 10 else 14), dp(if (isUltraCompact) 2 else 4))
        }
        content.addView(badge, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(if (isUltraCompact) 2 else if (isCompact) 4 else 8)
        })

        // 2. Title
        val title = TextView(activity).apply {
            text = activity.getString(R.string.onboarding_title)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isUltraCompact) 17f else if (isCompact) 19f else 26f)
            setTextColor(theme.textPrimary)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            gravity = Gravity.CENTER
        }
        content.addView(title, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(if (isUltraCompact) 2 else if (isCompact) 4 else 6)
        })

        // 3. Subtitle
        val subtitle = TextView(activity).apply {
            text = activity.getString(R.string.onboarding_subtitle)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isUltraCompact) 10.5f else if (isCompact) 11.5f else 13f)
            setTextColor(theme.textSecondary)
            gravity = Gravity.CENTER
            setLineSpacing(dp(1).toFloat(), 1.15f)
        }
        content.addView(subtitle, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            bottomMargin = dp(if (isUltraCompact) 6 else if (isCompact) 10 else 18)
        })

        // 4. Dual Platform Cards
        val cardsContainer = LinearLayout(activity).apply {
            orientation = if (isSideBySide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }

        val cardApple = buildAppleCard(isSideBySide, isCompact, isUltraCompact)
        val cardAndroid = buildAndroidCard(isSideBySide, isCompact, isUltraCompact)

        if (isSideBySide) {
            cardsContainer.addView(cardApple, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                rightMargin = dp(if (isCompact) 8 else 12)
            })
            cardsContainer.addView(cardAndroid, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                leftMargin = dp(if (isCompact) 8 else 12)
            })
        } else {
            cardsContainer.addView(cardApple, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(if (isCompact) 10 else 16)
            })
            cardsContainer.addView(cardAndroid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }

        content.addView(cardsContainer, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            bottomMargin = dp(if (isUltraCompact) 6 else if (isCompact) 10 else 16)
        })

        // 5. Footer Tip
        val footerTip = TextView(activity).apply {
            text = activity.getString(R.string.onboarding_footer_tip)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isUltraCompact) 10f else 11.5f)
            setTextColor(theme.textSecondary)
            gravity = Gravity.CENTER
        }
        content.addView(footerTip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        scroll.addView(content)
        root.addView(scroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        return root
    }

    private fun buildAppleCard(isSideBySide: Boolean, isCompact: Boolean, isUltraCompact: Boolean): View {
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val bg = GradientDrawable().apply {
                setColor(if (theme.night) Color.argb(200, 22, 29, 44) else theme.surface)
                cornerRadius = dp(if (isCompact) 16 else 24).toFloat()
                setStroke(dp(1), if (theme.night) Color.argb(80, 59, 130, 246) else theme.railSelectedBorder)
            }
            background = bg
            val p = if (isUltraCompact) dp(12) else if (isCompact) dp(16) else dp(22)
            setPadding(p, p, p, p)
        }

        // Header: Icon + Titles
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val tileDim = dp(if (isUltraCompact) 36 else if (isCompact) 42 else 50)
        val iconTile = FrameLayout(activity).apply {
            val tileBg = GradientDrawable().apply {
                colors = intArrayOf(Color.rgb(59, 130, 246), Color.rgb(99, 102, 241))
                cornerRadius = dp(if (isCompact) 10 else 16).toFloat()
            }
            background = tileBg
            val iv = ImageView(activity).apply {
                setImageDrawable(AppCompatResources.getDrawable(activity, R.drawable.ic_brand_apple))
                val pad = dp(if (isUltraCompact) 6 else if (isCompact) 8 else 10)
                setPadding(pad, pad, pad, pad)
            }
            addView(iv, FrameLayout.LayoutParams(tileDim, tileDim, Gravity.CENTER))
        }
        header.addView(iconTile, LinearLayout.LayoutParams(tileDim, tileDim).apply {
            rightMargin = dp(if (isCompact) 10 else 16)
        })

        val titleCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }

        val titleRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val t = TextView(activity).apply {
            text = activity.getString(R.string.onboarding_ios_title)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isUltraCompact) 14f else if (isCompact) 15.5f else 17.5f)
            setTextColor(theme.textPrimary)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
        }
        val badge = TextView(activity).apply {
            text = activity.getString(R.string.onboarding_ios_badge)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isCompact) 9.5f else 10.5f)
            setTextColor(theme.accent)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            isSingleLine = true
            val bg = GradientDrawable().apply {
                setColor(theme.railSelected)
                cornerRadius = dp(5).toFloat()
            }
            background = bg
            setPadding(dp(5), dp(1), dp(5), dp(1))
        }
        titleRow.addView(t, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        titleRow.addView(badge, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = dp(6)
        })
        titleCol.addView(titleRow)

        val sub = TextView(activity).apply {
            text = activity.getString(R.string.onboarding_ios_sub)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isUltraCompact) 10f else if (isCompact) 11f else 12f)
            setTextColor(theme.textSecondary)
        }
        titleCol.addView(sub, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(1)
        })

        header.addView(titleCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(if (isUltraCompact) 6 else if (isCompact) 8 else 12)
        })

        // Feature list
        val feats = listOf(
            activity.getString(R.string.onboarding_ios_feat1),
            activity.getString(R.string.onboarding_ios_feat2),
            activity.getString(R.string.onboarding_ios_feat3),
        )
        val featCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        for (feat in feats) {
            val item = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                val dot = TextView(activity).apply {
                    text = "✓"
                    setTextColor(theme.accent)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isCompact) 11f else 13f)
                    typeface = Typeface.create("sans-serif", Typeface.BOLD)
                }
                val txt = TextView(activity).apply {
                    text = feat
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isUltraCompact) 10f else if (isCompact) 11f else 12f)
                    setTextColor(theme.textPrimary)
                    setLineSpacing(dp(1).toFloat(), 1.05f)
                }
                addView(dot, LinearLayout.LayoutParams(dp(if (isCompact) 14 else 18), ViewGroup.LayoutParams.WRAP_CONTENT))
                addView(txt, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            featCol.addView(item, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(if (isUltraCompact) 2 else if (isCompact) 4 else 6)
            })
        }
        card.addView(featCol, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(if (isUltraCompact) 8 else if (isCompact) 10 else 14)
        })

        // Action Button
        val btn = TextView(activity).apply {
            text = activity.getString(R.string.onboarding_ios_btn)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isUltraCompact) 12.5f else if (isCompact) 13.5f else 14.5f)
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            gravity = Gravity.CENTER
            val btnBg = GradientDrawable().apply {
                colors = intArrayOf(Color.rgb(59, 130, 246), Color.rgb(79, 70, 229))
                cornerRadius = dp(if (isCompact) 12 else 16).toFloat()
            }
            background = btnBg
            setOnClickListener {
                DiPlayPreferences.savePrimaryPlatform(activity, PrimaryPlatform.IOS)
                dismiss()
                onPlatformSelected(PrimaryPlatform.IOS)
            }
        }
        card.addView(btn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(if (isUltraCompact) 38 else if (isCompact) 42 else 48)))

        return card
    }

    private fun buildAndroidCard(isSideBySide: Boolean, isCompact: Boolean, isUltraCompact: Boolean): View {
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val bg = GradientDrawable().apply {
                setColor(if (theme.night) Color.argb(200, 18, 30, 36) else theme.surface)
                cornerRadius = dp(if (isCompact) 16 else 24).toFloat()
                setStroke(dp(1), if (theme.night) Color.argb(80, 16, 185, 129) else Color.argb(120, 22, 132, 80))
            }
            background = bg
            val p = if (isUltraCompact) dp(12) else if (isCompact) dp(16) else dp(22)
            setPadding(p, p, p, p)
        }

        // Header: Icon + Titles
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val tileDim = dp(if (isUltraCompact) 36 else if (isCompact) 42 else 50)
        val iconTile = FrameLayout(activity).apply {
            val tileBg = GradientDrawable().apply {
                colors = intArrayOf(Color.rgb(16, 185, 129), Color.rgb(5, 150, 105))
                cornerRadius = dp(if (isCompact) 10 else 16).toFloat()
            }
            background = tileBg
            val iv = ImageView(activity).apply {
                setImageDrawable(AppCompatResources.getDrawable(activity, R.drawable.ic_brand_android))
                val pad = dp(if (isUltraCompact) 6 else if (isCompact) 8 else 10)
                setPadding(pad, pad, pad, pad)
            }
            addView(iv, FrameLayout.LayoutParams(tileDim, tileDim, Gravity.CENTER))
        }
        header.addView(iconTile, LinearLayout.LayoutParams(tileDim, tileDim).apply {
            rightMargin = dp(if (isCompact) 10 else 16)
        })

        val titleCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }

        val titleRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val t = TextView(activity).apply {
            text = activity.getString(R.string.onboarding_android_title)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isUltraCompact) 14f else if (isCompact) 15.5f else 17.5f)
            setTextColor(theme.textPrimary)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
        }
        val badge = TextView(activity).apply {
            text = activity.getString(R.string.onboarding_android_badge)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isCompact) 9.5f else 10.5f)
            setTextColor(theme.ready)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            isSingleLine = true
            val bg = GradientDrawable().apply {
                setColor(if (theme.night) Color.argb(50, 16, 185, 129) else Color.argb(32, 22, 132, 80))
                cornerRadius = dp(5).toFloat()
            }
            background = bg
            setPadding(dp(5), dp(1), dp(5), dp(1))
        }
        titleRow.addView(t, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        titleRow.addView(badge, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = dp(6)
        })
        titleCol.addView(titleRow)

        val sub = TextView(activity).apply {
            text = activity.getString(R.string.onboarding_android_sub)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isUltraCompact) 10f else if (isCompact) 11f else 12f)
            setTextColor(theme.textSecondary)
        }
        titleCol.addView(sub, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(1)
        })

        header.addView(titleCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(if (isUltraCompact) 6 else if (isCompact) 8 else 12)
        })

        // Feature list
        val feats = listOf(
            activity.getString(R.string.onboarding_android_feat1),
            activity.getString(R.string.onboarding_android_feat2),
            activity.getString(R.string.onboarding_android_feat3),
        )
        val featCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        for (feat in feats) {
            val item = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                val dot = TextView(activity).apply {
                    text = "✓"
                    setTextColor(theme.ready)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isCompact) 11f else 13f)
                    typeface = Typeface.create("sans-serif", Typeface.BOLD)
                }
                val txt = TextView(activity).apply {
                    text = feat
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isUltraCompact) 10f else if (isCompact) 11f else 12f)
                    setTextColor(theme.textPrimary)
                    setLineSpacing(dp(1).toFloat(), 1.05f)
                }
                addView(dot, LinearLayout.LayoutParams(dp(if (isCompact) 14 else 18), ViewGroup.LayoutParams.WRAP_CONTENT))
                addView(txt, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            featCol.addView(item, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(if (isUltraCompact) 2 else if (isCompact) 4 else 6)
            })
        }
        card.addView(featCol, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(if (isUltraCompact) 8 else if (isCompact) 10 else 14)
        })

        // Action Button
        val btn = TextView(activity).apply {
            text = activity.getString(R.string.onboarding_android_btn)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isUltraCompact) 12.5f else if (isCompact) 13.5f else 14.5f)
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            gravity = Gravity.CENTER
            val btnBg = GradientDrawable().apply {
                colors = intArrayOf(Color.rgb(16, 185, 129), Color.rgb(5, 150, 105))
                cornerRadius = dp(if (isCompact) 12 else 16).toFloat()
            }
            background = btnBg
            setOnClickListener {
                DiPlayPreferences.savePrimaryPlatform(activity, PrimaryPlatform.ANDROID)
                dismiss()
                onPlatformSelected(PrimaryPlatform.ANDROID)
            }
        }
        card.addView(btn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(if (isUltraCompact) 38 else if (isCompact) 42 else 48)))

        return card
    }
}
