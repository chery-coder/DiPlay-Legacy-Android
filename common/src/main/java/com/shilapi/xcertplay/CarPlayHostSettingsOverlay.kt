package com.shilapi.xcertplay

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import com.shilapi.xcertplay.compat.isRealSdkAtLeast
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.settings.SettingsTheme
import com.shilapi.xcertplay.settings.SettingsWidgets

/** Constructs the in-session settings sheet and its controls. Values and save/cancel stay with the host. */
internal class CarPlayHostSettingsOverlay(
    private val host: Context,
    private val theme: (Boolean) -> SettingsTheme,
    private val dp: (Int) -> Int,
) {
    private fun menuTheme(isOverlay: Boolean): SettingsTheme = theme(isOverlay)

    private val MENU_BACKGROUND get() = menuTheme(isOverlay = true).background
    private val MENU_SURFACE get() = menuTheme(isOverlay = true).surface
    private val MENU_BUTTON get() = menuTheme(isOverlay = true).button
    private val MENU_BORDER get() = menuTheme(isOverlay = true).border
    private val MENU_TEXT get() = menuTheme(isOverlay = true).textPrimary
    private val MENU_SECONDARY get() = menuTheme(isOverlay = true).textSecondary
    private val MENU_ACCENT get() = menuTheme(isOverlay = true).accent
    private val MENU_BUTTON_TEXT get() = menuTheme(isOverlay = true).buttonText
    private val MENU_RAIL_SELECTED get() = menuTheme(isOverlay = true).railSelected
    private val MENU_RAIL_SELECTED_BORDER get() = menuTheme(isOverlay = true).railSelectedBorder

    /** Dimmed backdrop behind the menu panel, tinted with the themed menu background. */
    private fun menuScrimColor(): Int {
        val bg = MENU_BACKGROUND
        return Color.argb(220, Color.red(bg), Color.green(bg), Color.blue(bg))
    }

    /** Card treatment matching the main settings UI: surface fill, 1dp border, 20dp corners. */
    private fun menuCardBackground(): GradientDrawable = GradientDrawable().apply {
        setColor(MENU_SURFACE)
        cornerRadius = dp(20).toFloat()
        setStroke(dp(1), MENU_BORDER)
    }

    /** Filled rounded background for the menu's buttons, in place of API 21+ background tints. */
    fun menuButtonBackground(fill: Int, radiusDp: Int = 20): GradientDrawable =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dp(radiusDp).toFloat()
            setStroke(dp(1), if (fill == MENU_BUTTON) MENU_BORDER else fill)
        }

    /**
     * The rail is derived from the cards actually added. This keeps optional audio settings,
     * the scroll destination and the category badge in sync for each head unit.
     */
    fun build(
        saveSettingsAndReconnect: () -> Unit,
        cancelSettingsEdits: () -> Unit,
        showDiPlaySettings: () -> Unit,
        addCards: (createCard: (String) -> LinearLayout) -> Unit,
    ): View {
        val overlay = FrameLayout(host).apply {
            setBackgroundColor(menuScrimColor())
            isClickable = true
        }
        val panel = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(MENU_BACKGROUND)
        }

        // --- 1. 顶部现代化导航与操作栏 ---
        val header = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(10), dp(20), dp(10))
            background = GradientDrawable().apply {
                setColor(MENU_SURFACE)
                setStroke(dp(1), MENU_BORDER)
            }
        }

        header.addView(
            menuText(host.getString(R.string.carplay_settings), 20f, MENU_TEXT, bold = true),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )

        val categoryBadge = TextView(host).apply {
            textSize = 13f
            setTextColor(MENU_ACCENT)
            typeface = Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply {
                setColor(MENU_RAIL_SELECTED)
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), MENU_RAIL_SELECTED_BORDER)
            }
            setPadding(dp(10), dp(4), dp(10), dp(4))
            text = host.getString(R.string.connection)
        }
        header.addView(
            categoryBadge,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(12)
            },
        )

        header.addView(View(host), LinearLayout.LayoutParams(0, 1, 1f))

        val save = Button(host).apply {
            text = host.getString(R.string.save_and_reconnect)
            isAllCaps = false
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(MENU_BUTTON_TEXT)
            background = menuButtonBackground(MENU_ACCENT, radiusDp = 14)
            minHeight = dp(38)
            setPadding(dp(16), 0, dp(16), 0)
            setOnClickListener { saveSettingsAndReconnect() }
        }
        header.addView(
            save,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)).apply {
                marginEnd = dp(10)
            },
        )

        val openDiPlaySettingsButton = Button(host).apply {
            text = "${host.getString(R.string.app_name)} ${host.getString(R.string.settings)}"
            isAllCaps = false
            textSize = 14f
            setTextColor(MENU_TEXT)
            background = menuButtonBackground(MENU_BUTTON, radiusDp = 14)
            minHeight = dp(38)
            setPadding(dp(14), 0, dp(14), 0)
            setOnClickListener {
                cancelSettingsEdits()
                showDiPlaySettings()
            }
        }
        header.addView(
            openDiPlaySettingsButton,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)).apply {
                marginEnd = dp(10)
            },
        )

        val closeButton = Button(host).apply {
            text = host.getString(R.string.cancel)
            isAllCaps = false
            textSize = 14f
            setTextColor(MENU_SECONDARY)
            background = menuButtonBackground(MENU_BUTTON, radiusDp = 14)
            contentDescription = host.getString(R.string.discard_changes_and_exit_settings)
            minHeight = dp(38)
            setPadding(dp(14), 0, dp(14), 0)
            setOnClickListener { cancelSettingsEdits() }
        }
        header.addView(
            closeButton,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)),
        )

        panel.addView(
            header,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )

        // --- 2. 主体双栏区域 ---
        val body = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
        }

        val railScroll = ScrollView(host).apply {
            isFillViewport = true
        }
        val railContainer = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(12), dp(8), dp(12))
            background = GradientDrawable().apply {
                setColor(MENU_BACKGROUND)
                setStroke(dp(1), MENU_BORDER)
            }
        }
        railScroll.addView(
            railContainer,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        body.addView(
            railScroll,
            LinearLayout.LayoutParams(dp(160), ViewGroup.LayoutParams.MATCH_PARENT),
        )

        val cardsScroll = ScrollView(host).apply {
            isFillViewport = true
        }
        val cardsContainer = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(24))
        }
        cardsScroll.addView(
            cardsContainer,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        body.addView(
            cardsScroll,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f),
        )

        panel.addView(
            body,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f),
        )

        val cards = mutableListOf<Pair<String, View>>()
        fun createCard(title: String): LinearLayout {
            val card = LinearLayout(host).apply {
                orientation = LinearLayout.VERTICAL
                background = menuCardBackground()
                setPadding(dp(22), dp(18), dp(22), dp(20))
            }
            card.addView(settingsCategoryHeader(title))
            cardsContainer.addView(
                card,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(16) },
            )
            cards.add(title to card)
            return card
        }

        addCards(::createCard)

        // --- 3. 配置左侧分类导航 Rail ---
        data class RailEntry(val title: String, val card: View, val button: Button)
        val railEntries = mutableListOf<RailEntry>()

        fun addRailItem(title: String, targetCard: View) {
            val btn = Button(host).apply {
                text = title
                isAllCaps = false
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(12), dp(8), dp(12), dp(8))
                minHeight = dp(42)
                gravity = Gravity.CENTER_VERTICAL
            }
            railContainer.addView(
                btn,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(42)).apply {
                    topMargin = dp(3)
                    bottomMargin = dp(3)
                },
            )
            railEntries.add(RailEntry(title, targetCard, btn))
        }

        fun updateRailSelection(selectedIndex: Int) {
            for (i in railEntries.indices) {
                val entry = railEntries[i]
                val selected = i == selectedIndex
                if (selected) {
                    entry.button.setTextColor(MENU_ACCENT)
                    entry.button.background = GradientDrawable().apply {
                        setColor(MENU_RAIL_SELECTED)
                        cornerRadius = dp(10).toFloat()
                        setStroke(dp(1), MENU_RAIL_SELECTED_BORDER)
                    }
                    categoryBadge.text = entry.title
                } else {
                    entry.button.setTextColor(MENU_SECONDARY)
                    entry.button.background = null
                }
            }
        }

        for ((title, card) in cards) addRailItem(title, card)

        for (i in railEntries.indices) {
            val entry = railEntries[i]
            entry.button.setOnClickListener {
                updateRailSelection(i)
                cardsScroll.post { cardsScroll.smoothScrollTo(0, entry.card.top) }
            }
        }
        updateRailSelection(0)

        overlay.addView(
            panel,
            FrameLayout.LayoutParams(
                minOf(host.resources.displayMetrics.widthPixels, MAX_SETTINGS_MENU_WIDTH_PX),
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.CENTER,
            ),
        )
        overlay.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
            val desiredWidth = minOf(view.width, MAX_SETTINGS_MENU_WIDTH_PX)
            val params = panel.layoutParams
            if (params.width != desiredWidth) {
                params.width = desiredWidth
                panel.layoutParams = params
            }
        }

        return overlay
    }

    private fun settingsCategoryHeader(title: String): TextView =
        SettingsWidgets.createCategoryHeader(host, title, menuTheme(isOverlay = false))

    fun buildStepSliderSection(
        title: String,
        values: List<Int>,
        selectedValue: Int,
        label: (Int) -> String,
        onValueChanged: (Int) -> Unit,
    ): View {
        val section = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
        }
        val header = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(
            menuText(title, 20f, MENU_SECONDARY),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        val selectedIndex = values.indexOf(selectedValue)
            .takeIf { it >= 0 }
            ?: 0
        val valueView = menuText(label(values[selectedIndex]), 22f, MENU_ACCENT, bold = true)
        header.addView(
            valueView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        section.addView(
            header,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        val seekBar = SeekBar(host).apply {
            max = (values.size - 1).coerceAtLeast(0)
            progress = selectedIndex
            SettingsWidgets.styleSeekBarThumb(this, host, menuTheme(isOverlay = true))
            if (isRealSdkAtLeast(Build.VERSION_CODES.LOLLIPOP)) {
                SliderApi21.tintSlider(this, MENU_ACCENT)
            }
            setOnSeekBarChangeListener(
                object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                        val value = values.getOrNull(progress) ?: return
                        valueView.text = label(value)
                        if (fromUser) onValueChanged(value)
                    }

                    override fun onStartTrackingTouch(seekBar: SeekBar) = Unit
                    override fun onStopTrackingTouch(seekBar: SeekBar) = Unit
                },
            )
        }
        section.addView(
            seekBar,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) },
        )
        return section
    }

    fun settingsInputRow(
        label: String,
        value: String,
        password: Boolean = false,
        numeric: Boolean = false,
        onInputCreated: ((EditText) -> Unit)? = null,
        onChanged: (String) -> Unit,
    ): View = LinearLayout(host).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(
            menuText(label, 18f, MENU_SECONDARY).apply {
                gravity = Gravity.CENTER_VERTICAL
            },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        addView(
            EditText(host).apply {
                setText(value)
                textSize = 18f
                setTextColor(MENU_TEXT)
                setHintTextColor(MENU_SECONDARY)
                // Rounded filled field matching the main settings UI; the stock
                // underline came from the framework background, whose tint needs
                // API 21+ and silently fell back to the ROM style on older units.
                background = GradientDrawable().apply {
                    setColor(MENU_BUTTON)
                    cornerRadius = dp(12).toFloat()
                    setStroke(dp(1), MENU_BORDER)
                }
                setPadding(dp(14), 0, dp(14), 0)
                minHeight = dp(48)
                isSingleLine = true
                inputType = when {
                    numeric -> InputType.TYPE_CLASS_NUMBER
                    password -> InputType.TYPE_CLASS_TEXT or
                        InputType.TYPE_TEXT_VARIATION_PASSWORD or
                        InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                    else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                }
                addTextChangedListener(afterTextChanged(onChanged))
                onInputCreated?.invoke(this)
            },
            LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f,
            ).apply { marginStart = dp(12) },
        )
    }

    fun settingsSwitchRow(
        label: String,
        checked: Boolean,
        description: String,
        onChanged: (Boolean) -> Unit,
    ): View = SettingsWidgets.createSwitchRow(
        context = host,
        label = label,
        description = description,
        checked = checked,
        theme = menuTheme(isOverlay = false),
        contentDescription = description,
        onChanged = onChanged,
    ).rowView

    private fun afterTextChanged(onChanged: (String) -> Unit): TextWatcher =
        object : TextWatcher {
            override fun beforeTextChanged(
                text: CharSequence?,
                start: Int,
                count: Int,
                after: Int,
            ) = Unit

            override fun onTextChanged(
                text: CharSequence?,
                start: Int,
                before: Int,
                count: Int,
            ) = Unit

            override fun afterTextChanged(text: Editable?) {
                onChanged(text?.toString().orEmpty())
            }
        }

    fun menuText(
        text: String,
        sizeSp: Float,
        color: Int,
        bold: Boolean = false,
    ): TextView = TextView(host).apply {
        this.text = text
        textSize = sizeSp
        setTextColor(color)
        typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        includeFontPadding = false
    }

    private companion object {
        const val MAX_SETTINGS_MENU_WIDTH_PX = 1200
    }
}

@androidx.annotation.RequiresApi(Build.VERSION_CODES.LOLLIPOP)
private object SliderApi21 {
    fun tintSlider(view: SeekBar, color: Int) {
        view.splitTrack = false
        view.progressTintList = ColorStateList.valueOf(color)
        view.thumbTintList = ColorStateList.valueOf(color)
    }
}
