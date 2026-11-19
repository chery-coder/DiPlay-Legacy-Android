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

/**
 * First-run full-screen onboarding modal for selecting primary phone platform (iOS vs Android).
 *
 * Implements the high-fidelity cockpit HMI specification.
 */
class PlatformOnboardingDialog(
    private val activity: Activity,
    private val onPlatformSelected: (PrimaryPlatform) -> Unit,
) : Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen) {

    init {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        window?.setBackgroundDrawable(ColorDrawable(Color.rgb(8, 12, 19)))
        setContentView(buildView())
        setCancelable(false)
        setCanceledOnTouchOutside(false)
    }

    private fun dp(v: Int): Int = (v * activity.resources.displayMetrics.density).toInt()

    private fun buildView(): View {
        val root = FrameLayout(activity).apply {
            setBackgroundColor(Color.rgb(9, 13, 20))
        }

        val scroll = ScrollView(activity).apply {
            isFillViewport = true
            clipToPadding = false
        }

        val isLandscape = activity.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val isLandscapeWide = isLandscape || activity.resources.configuration.screenWidthDp >= 600

        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(if (isLandscape) 12 else 24), dp(24), dp(if (isLandscape) 12 else 24))
        }

        // 1. Badge Pill
        val badge = TextView(activity).apply {
            text = activity.getString(R.string.onboarding_step_badge)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isLandscape) 11f else 12f)
            setTextColor(Color.rgb(147, 197, 253))
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            val bg = GradientDrawable().apply {
                setColor(Color.argb(38, 59, 130, 246))
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1), Color.argb(80, 147, 197, 253))
            }
            background = bg
            setPadding(dp(14), dp(4), dp(14), dp(4))
        }
        content.addView(badge, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(if (isLandscape) 6 else 12)
        })

        // 2. Title
        val title = TextView(activity).apply {
            text = activity.getString(R.string.onboarding_title)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isLandscape) 22f else 28f)
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            gravity = Gravity.CENTER
        }
        content.addView(title, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(if (isLandscape) 4 else 8)
        })

        // 3. Subtitle
        val subtitle = TextView(activity).apply {
            text = activity.getString(R.string.onboarding_subtitle)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isLandscape) 12f else 14f)
            setTextColor(Color.rgb(148, 163, 184))
            gravity = Gravity.CENTER
            setLineSpacing(dp(2).toFloat(), 1.15f)
        }
        content.addView(subtitle, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            bottomMargin = dp(if (isLandscape) 12 else 24)
        })

        // 4. Dual Platform Cards
        val cardsContainer = LinearLayout(activity).apply {
            orientation = if (isLandscapeWide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }

        val cardApple = buildAppleCard(isLandscapeWide)
        val cardAndroid = buildAndroidCard(isLandscapeWide)

        if (isLandscapeWide) {
            cardsContainer.addView(cardApple, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                rightMargin = dp(12)
            })
            cardsContainer.addView(cardAndroid, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                leftMargin = dp(12)
            })
        } else {
            cardsContainer.addView(cardApple, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(16)
            })
            cardsContainer.addView(cardAndroid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }

        content.addView(cardsContainer, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            bottomMargin = dp(if (isLandscape) 12 else 24)
        })

        // 5. Footer Tip
        val footerTip = TextView(activity).apply {
            text = activity.getString(R.string.onboarding_footer_tip)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(Color.rgb(100, 116, 139))
            gravity = Gravity.CENTER
        }
        content.addView(footerTip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        scroll.addView(content)
        root.addView(scroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        return root
    }

    private fun buildAppleCard(isWide: Boolean): View {
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val bg = GradientDrawable().apply {
                setColor(Color.argb(200, 22, 29, 44))
                cornerRadius = dp(24).toFloat()
                setStroke(dp(1), Color.argb(80, 59, 130, 246))
            }
            background = bg
            val p = if (isWide) dp(20) else dp(24)
            setPadding(p, p, p, p)
        }

        // Header: Icon + Titles
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val iconTile = FrameLayout(activity).apply {
            val tileBg = GradientDrawable().apply {
                colors = intArrayOf(Color.rgb(59, 130, 246), Color.rgb(99, 102, 241))
                cornerRadius = dp(16).toFloat()
            }
            background = tileBg
            val iv = ImageView(activity).apply {
                setImageDrawable(AppCompatResources.getDrawable(activity, R.drawable.ic_brand_apple))
                val pad = dp(10)
                setPadding(pad, pad, pad, pad)
            }
            addView(iv, FrameLayout.LayoutParams(dp(52), dp(52), Gravity.CENTER))
        }
        header.addView(iconTile, LinearLayout.LayoutParams(dp(52), dp(52)).apply { rightMargin = dp(16) })

        val titleCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }

        val titleRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val t = TextView(activity).apply {
            text = activity.getString(R.string.onboarding_ios_title)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isWide) 16f else 18f)
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
        }
        val badge = TextView(activity).apply {
            text = activity.getString(R.string.onboarding_ios_badge)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isWide) 10f else 11f)
            setTextColor(Color.rgb(147, 197, 253))
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            isSingleLine = true
            val bg = GradientDrawable().apply {
                setColor(Color.argb(50, 59, 130, 246))
                cornerRadius = dp(6).toFloat()
            }
            background = bg
            setPadding(dp(6), dp(2), dp(6), dp(2))
        }
        titleRow.addView(t, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        titleRow.addView(badge, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = dp(8)
        })
        titleCol.addView(titleRow)

        val sub = TextView(activity).apply {
            text = activity.getString(R.string.onboarding_ios_sub)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(Color.rgb(148, 163, 184))
        }
        titleCol.addView(sub, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(2)
        })

        header.addView(titleCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(if (isWide) 12 else 18)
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
                    setTextColor(Color.rgb(59, 130, 246))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    typeface = Typeface.create("sans-serif", Typeface.BOLD)
                }
                val txt = TextView(activity).apply {
                    text = feat
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setTextColor(Color.rgb(203, 213, 225))
                    setLineSpacing(dp(1).toFloat(), 1.1f)
                }
                addView(dot, LinearLayout.LayoutParams(dp(18), ViewGroup.LayoutParams.WRAP_CONTENT))
                addView(txt, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            featCol.addView(item, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(if (isWide) 6 else 8)
            })
        }
        card.addView(featCol, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(if (isWide) 14 else 18)
        })

        // Action Button
        val btn = TextView(activity).apply {
            text = activity.getString(R.string.onboarding_ios_btn)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isWide) 14f else 15f)
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            gravity = Gravity.CENTER
            val btnBg = GradientDrawable().apply {
                colors = intArrayOf(Color.rgb(59, 130, 246), Color.rgb(79, 70, 229))
                cornerRadius = dp(16).toFloat()
            }
            background = btnBg
            setOnClickListener {
                DiPlayPreferences.savePrimaryPlatform(activity, PrimaryPlatform.IOS)
                dismiss()
                onPlatformSelected(PrimaryPlatform.IOS)
            }
        }
        card.addView(btn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(if (isWide) 48 else 54)))

        return card
    }

    private fun buildAndroidCard(isWide: Boolean): View {
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val bg = GradientDrawable().apply {
                setColor(Color.argb(200, 18, 30, 36))
                cornerRadius = dp(24).toFloat()
                setStroke(dp(1), Color.argb(80, 16, 185, 129))
            }
            background = bg
            val p = if (isWide) dp(20) else dp(24)
            setPadding(p, p, p, p)
        }

        // Header: Icon + Titles
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val iconTile = FrameLayout(activity).apply {
            val tileBg = GradientDrawable().apply {
                colors = intArrayOf(Color.rgb(16, 185, 129), Color.rgb(5, 150, 105))
                cornerRadius = dp(16).toFloat()
            }
            background = tileBg
            val iv = ImageView(activity).apply {
                setImageDrawable(AppCompatResources.getDrawable(activity, R.drawable.ic_brand_android))
                val pad = dp(10)
                setPadding(pad, pad, pad, pad)
            }
            addView(iv, FrameLayout.LayoutParams(dp(52), dp(52), Gravity.CENTER))
        }
        header.addView(iconTile, LinearLayout.LayoutParams(dp(52), dp(52)).apply { rightMargin = dp(16) })

        val titleCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }

        val titleRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val t = TextView(activity).apply {
            text = activity.getString(R.string.onboarding_android_title)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isWide) 16f else 18f)
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
        }
        val badge = TextView(activity).apply {
            text = activity.getString(R.string.onboarding_android_badge)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isWide) 10f else 11f)
            setTextColor(Color.rgb(52, 211, 153))
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            isSingleLine = true
            val bg = GradientDrawable().apply {
                setColor(Color.argb(50, 16, 185, 129))
                cornerRadius = dp(6).toFloat()
            }
            background = bg
            setPadding(dp(6), dp(2), dp(6), dp(2))
        }
        titleRow.addView(t, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        titleRow.addView(badge, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = dp(8)
        })
        titleCol.addView(titleRow)

        val sub = TextView(activity).apply {
            text = activity.getString(R.string.onboarding_android_sub)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(Color.rgb(148, 163, 184))
        }
        titleCol.addView(sub, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(2)
        })

        header.addView(titleCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(if (isWide) 12 else 18)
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
                    setTextColor(Color.rgb(16, 185, 129))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    typeface = Typeface.create("sans-serif", Typeface.BOLD)
                }
                val txt = TextView(activity).apply {
                    text = feat
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setTextColor(Color.rgb(203, 213, 225))
                    setLineSpacing(dp(1).toFloat(), 1.1f)
                }
                addView(dot, LinearLayout.LayoutParams(dp(18), ViewGroup.LayoutParams.WRAP_CONTENT))
                addView(txt, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            featCol.addView(item, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(if (isWide) 6 else 8)
            })
        }
        card.addView(featCol, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(if (isWide) 14 else 18)
        })

        // Action Button
        val btn = TextView(activity).apply {
            text = activity.getString(R.string.onboarding_android_btn)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isWide) 14f else 15f)
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            gravity = Gravity.CENTER
            val btnBg = GradientDrawable().apply {
                colors = intArrayOf(Color.rgb(16, 185, 129), Color.rgb(5, 150, 105))
                cornerRadius = dp(16).toFloat()
            }
            background = btnBg
            setOnClickListener {
                DiPlayPreferences.savePrimaryPlatform(activity, PrimaryPlatform.ANDROID)
                dismiss()
                onPlatformSelected(PrimaryPlatform.ANDROID)
            }
        }
        card.addView(btn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(if (isWide) 48 else 54)))

        return card
    }
}
