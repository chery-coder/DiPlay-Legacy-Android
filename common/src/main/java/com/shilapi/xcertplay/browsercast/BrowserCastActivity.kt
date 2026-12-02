package com.shilapi.xcertplay.browsercast

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.shilapi.xcertplay.AndroidAutoActivity
import com.shilapi.xcertplay.CarPlayHostActivity
import com.shilapi.xcertplay.carlife.CarLifeActivity
import com.shilapi.xcertplay.hicar.HiCarActivity
import com.shilapi.xcertplay.hicarreceiver.HiCarQrEncoder
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.settings.SettingsTheme

/**
 * Browser Cast control screen (Android & iOS).
 *
 * Starts the embedded LAN HTTP/WebSocket server, displays reachable local network URLs and a
 * scannable QR code for the head-unit browser, shows connected clients and reverse-touch stats,
 * and lets the driver launch any supported phone-link protocol (CarPlay, Samsung CarLink,
 * Baidu CarLife+, Android Auto, or HiCar) while Browser Cast keeps streaming in the background.
 *
 * Native Android Views only — compatible with Android 4.2+ (API 17).
 */
class BrowserCastActivity : Activity(), BrowserCastHub.StateListener {

    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var themePalette: SettingsTheme

    private lateinit var statusPill: TextView
    private lateinit var urlsText: TextView
    private lateinit var qrView: ImageView
    private lateinit var metricsText: TextView
    private lateinit var toggleServerBtn: TextView
    private lateinit var toggleAudioBtn: TextView
    private var lastQrUrl: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        themePalette = SettingsTheme.resolveForApp(this)
        if (!BrowserCastHub.isRunning()) {
            runCatching { BrowserCastHub.startServer(this) }
        }
        setContentView(buildContentView())
        BrowserCastHub.addListener(this)
        renderSnapshot(BrowserCastHub.snapshot(this))
    }

    override fun onDestroy() {
        BrowserCastHub.removeListener(this)
        super.onDestroy()
    }

    override fun onSnapshotChanged(snapshot: BrowserCastSnapshot) {
        mainHandler.post {
            if (!isFinishing) {
                renderSnapshot(BrowserCastHub.snapshot(this))
            }
        }
    }

    private fun buildContentView(): View {
        val isCompact = resources.configuration.screenWidthDp < 600
        val scroll = ScrollView(this).apply {
            setBackgroundColor(themePalette.background)
            isFillViewport = true
        }
        val padH = dp(if (isCompact) 16 else 24)
        val baseTop = dp(if (isCompact) 14 else 20)
        val baseBottom = dp(24)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padH, baseTop, padH, baseBottom)
        }
        if (android.os.Build.VERSION.SDK_INT >= 20) {
            scroll.setOnApplyWindowInsetsListener { _, insets ->
                @Suppress("DEPRECATION")
                val topInset = insets.systemWindowInsetTop
                @Suppress("DEPRECATION")
                val bottomInset = insets.systemWindowInsetBottom
                root.setPadding(padH, baseTop + topInset, padH, baseBottom + bottomInset)
                insets
            }
        }

        // Top header bar
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(
            actionButton(getString(R.string.back), primary = false) { finish() },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)).apply {
                rightMargin = dp(12)
            },
        )
        header.addView(
            TextView(this).apply {
                text = getString(R.string.browser_cast_title)
                setTextColor(themePalette.textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isCompact) 17f else 20f)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        statusPill = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            isSingleLine = true
        }
        header.addView(statusPill)
        root.addView(header)

        root.addView(space(16))

        // Main card: LAN URLs + QR + server actions
        val mainCard = cardLayout().apply {
            val row = LinearLayout(this@BrowserCastActivity).apply {
                orientation = if (isCompact) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
                gravity = if (isCompact) Gravity.CENTER_HORIZONTAL else Gravity.CENTER_VERTICAL
            }
            val leftCol = LinearLayout(this@BrowserCastActivity).apply {
                orientation = LinearLayout.VERTICAL
            }
            leftCol.addView(label(getString(R.string.browser_cast_url_label), 14f, themePalette.textSecondary, false))
            leftCol.addView(space(6))
            urlsText = label("", if (isCompact) 16f else 18f, themePalette.textPrimary, true).apply {
                setOnClickListener { copyPrimaryUrl() }
            }
            leftCol.addView(urlsText)
            leftCol.addView(space(8))
            metricsText = label("", 13f, themePalette.textSecondary, false)
            leftCol.addView(metricsText)

            if (isCompact) {
                row.addView(leftCol, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            } else {
                row.addView(leftCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
            qrView = ImageView(this@BrowserCastActivity).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                setBackgroundColor(Color.WHITE)
                setPadding(dp(6), dp(6), dp(6), dp(6))
            }
            val qrSize = dp(if (isCompact) 144 else 136)
            row.addView(
                qrView,
                LinearLayout.LayoutParams(qrSize, qrSize).apply {
                    if (isCompact) topMargin = dp(12) else leftMargin = dp(16)
                },
            )
            addView(row)

            addView(space(16))
            toggleServerBtn = actionButton(getString(R.string.browser_cast_stop), primary = true) {
                if (BrowserCastHub.isRunning()) {
                    BrowserCastHub.stopServer()
                } else {
                    runCatching { BrowserCastHub.startServer(this@BrowserCastActivity) }
                }
                renderSnapshot(BrowserCastHub.snapshot(this@BrowserCastActivity))
            }
            toggleAudioBtn = actionButton("", primary = false) {
                BrowserCastHub.setAudioForwardEnabled(this@BrowserCastActivity, !BrowserCastHub.isAudioForwardEnabled())
                renderSnapshot(BrowserCastHub.snapshot(this@BrowserCastActivity))
            }
            val portBtn = actionButton(getString(R.string.browser_cast_change_port), primary = false) {
                promptPortDialog()
            }
            val refreshBtn = actionButton(getString(R.string.browser_cast_refresh_net), primary = false) {
                renderSnapshot(BrowserCastHub.snapshot(this@BrowserCastActivity))
            }
            if (isCompact) {
                val r1 = LinearLayout(this@BrowserCastActivity).apply { orientation = LinearLayout.HORIZONTAL }
                r1.addView(toggleServerBtn, LinearLayout.LayoutParams(0, dp(42), 1f).apply { rightMargin = dp(8) })
                r1.addView(toggleAudioBtn, LinearLayout.LayoutParams(0, dp(42), 1f))
                val r2 = LinearLayout(this@BrowserCastActivity).apply { orientation = LinearLayout.HORIZONTAL }
                r2.addView(portBtn, LinearLayout.LayoutParams(0, dp(42), 1f).apply { rightMargin = dp(8) })
                r2.addView(refreshBtn, LinearLayout.LayoutParams(0, dp(42), 1f))
                addView(r1)
                addView(space(8))
                addView(r2)
            } else {
                val btnRow = LinearLayout(this@BrowserCastActivity).apply { orientation = LinearLayout.HORIZONTAL }
                btnRow.addView(toggleServerBtn, LinearLayout.LayoutParams(0, dp(42), 1f).apply { rightMargin = dp(8) })
                btnRow.addView(toggleAudioBtn, LinearLayout.LayoutParams(0, dp(42), 1.15f).apply { rightMargin = dp(8) })
                btnRow.addView(portBtn, LinearLayout.LayoutParams(0, dp(42), 0.75f).apply { rightMargin = dp(8) })
                btnRow.addView(refreshBtn, LinearLayout.LayoutParams(0, dp(42), 0.75f))
                addView(btnRow)
            }
        }
        root.addView(mainCard)

        root.addView(space(16))

        // Protocol launcher card (covers both iOS and Android)
        val launcherCard = cardLayout().apply {
            addView(
                label(getString(R.string.browser_cast_launch_section), 16f, themePalette.textPrimary, true).apply {
                    isSingleLine = true
                    ellipsize = TextUtils.TruncateAt.END
                },
            )
            addView(space(12))

            val localLoopbackBtn = actionButton(getString(R.string.browser_cast_launch_local_loopback), primary = true) {
                startActivity(CarLifeActivity.intentForLocalLoopback(this@BrowserCastActivity, independentAudio = false))
            }
            addView(localLoopbackBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46)))
            addView(space(10))

            val carPlayBtn = actionButton(getString(R.string.browser_cast_launch_carplay), primary = false) {
                startActivity(
                    Intent(this@BrowserCastActivity, CarPlayHostActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
                )
            }
            val samsungBtn = actionButton(getString(R.string.browser_cast_launch_samsung), primary = true) {
                startActivity(CarLifeActivity.intentForSamsungWireless(this@BrowserCastActivity, independentAudio = true))
            }
            val carLifeBtn = actionButton(getString(R.string.browser_cast_launch_carlife), primary = false) {
                startActivity(CarLifeActivity.intentForWireless(this@BrowserCastActivity))
            }
            val aaBtn = actionButton(getString(R.string.browser_cast_launch_aa), primary = false) {
                startActivity(AndroidAutoActivity.intentForListening(this@BrowserCastActivity))
            }
            val hiCarBtn = actionButton(getString(R.string.browser_cast_launch_hicar), primary = false) {
                startActivity(HiCarActivity.intentForAuto(this@BrowserCastActivity))
            }

            if (isCompact) {
                // 2-column grid on portrait/narrow screens so labels never ellipsize.
                val row1 = LinearLayout(this@BrowserCastActivity).apply { orientation = LinearLayout.HORIZONTAL }
                row1.addView(carPlayBtn, LinearLayout.LayoutParams(0, dp(44), 1f).apply { rightMargin = dp(8) })
                row1.addView(samsungBtn, LinearLayout.LayoutParams(0, dp(44), 1f))
                val row2 = LinearLayout(this@BrowserCastActivity).apply { orientation = LinearLayout.HORIZONTAL }
                row2.addView(carLifeBtn, LinearLayout.LayoutParams(0, dp(44), 1f).apply { rightMargin = dp(8) })
                row2.addView(aaBtn, LinearLayout.LayoutParams(0, dp(44), 1f))
                val row3 = LinearLayout(this@BrowserCastActivity).apply { orientation = LinearLayout.HORIZONTAL }
                row3.addView(hiCarBtn, LinearLayout.LayoutParams(0, dp(44), 1f))
                addView(row1)
                addView(space(8))
                addView(row2)
                addView(space(8))
                addView(row3)
            } else {
                val row1 = LinearLayout(this@BrowserCastActivity).apply { orientation = LinearLayout.HORIZONTAL }
                row1.addView(carPlayBtn, LinearLayout.LayoutParams(0, dp(44), 1f).apply { rightMargin = dp(8) })
                row1.addView(samsungBtn, LinearLayout.LayoutParams(0, dp(44), 1f).apply { rightMargin = dp(8) })
                row1.addView(carLifeBtn, LinearLayout.LayoutParams(0, dp(44), 1f))
                val row2 = LinearLayout(this@BrowserCastActivity).apply { orientation = LinearLayout.HORIZONTAL }
                row2.addView(aaBtn, LinearLayout.LayoutParams(0, dp(44), 1f).apply { rightMargin = dp(8) })
                row2.addView(hiCarBtn, LinearLayout.LayoutParams(0, dp(44), 1f))
                addView(row1)
                addView(space(8))
                addView(row2)
            }
        }
        root.addView(launcherCard)

        scroll.addView(root)
        return scroll
    }

    private fun renderSnapshot(snapshot: BrowserCastSnapshot) {
        val running = snapshot.running
        statusPill.text = if (running) {
            getString(R.string.browser_cast_status_running, snapshot.port)
        } else {
            getString(R.string.browser_cast_status_stopped)
        }
        statusPill.setTextColor(if (running) themePalette.ready else themePalette.textSecondary)
        statusPill.background = GradientDrawable().apply {
            cornerRadius = dp(16).toFloat()
            setColor(if (running) Color.argb(32, 16, 185, 129) else themePalette.button)
        }

        val urls = snapshot.urls
        urlsText.text = if (urls.isEmpty()) "http://192.168.43.1:${snapshot.port}" else urls.joinToString("\n")
        val primaryUrl = urls.firstOrNull() ?: "http://192.168.43.1:${snapshot.port}"
        if (primaryUrl != lastQrUrl) {
            lastQrUrl = primaryUrl
            qrView.setImageBitmap(HiCarQrEncoder.encodeBitmap(primaryUrl, 240))
        }

        val st = snapshot.status
        val res = if (st.videoWidth > 0 && st.videoHeight > 0) "${st.videoWidth}×${st.videoHeight}" else "--"
        metricsText.text = getString(
            R.string.browser_cast_metrics,
            st.protocolLabel,
            res,
            st.clientCount,
            snapshot.touchEventsReceived,
        )

        toggleServerBtn.text = getString(
            if (running) R.string.browser_cast_stop else R.string.browser_cast_start,
        )
        toggleAudioBtn.text = getString(
            if (BrowserCastHub.isAudioForwardEnabled()) R.string.browser_cast_audio_on else R.string.browser_cast_audio_off,
        )
    }

    private fun promptPortDialog() {
        val input = EditText(this).apply {
            setText(BrowserCastHub.boundPort(this@BrowserCastActivity).toString())
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setSingleLine(true)
        }
        themePalette.alertDialogBuilder(this)
            .setTitle(R.string.browser_cast_change_port)
            .setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val port = input.text.toString().trim().toIntOrNull()?.coerceIn(1024, 65535) ?: return@setPositiveButton
                BrowserCastHub.stopServer()
                runCatching { BrowserCastHub.startServer(this, port) }
                renderSnapshot(BrowserCastHub.snapshot(this))
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun cardLayout(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            cornerRadius = dp(16).toFloat()
            setColor(themePalette.surface)
            setStroke(dp(1), themePalette.border)
        }
        setPadding(dp(20), dp(18), dp(20), dp(18))
    }

    private fun label(text: String, sp: Float, color: Int, bold: Boolean): TextView = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        setTextColor(color)
        typeface = Typeface.create("sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
    }

    private fun copyPrimaryUrl() {
        val url = lastQrUrl ?: return
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText("DiPlay Browser Cast URL", url))
        Toast.makeText(this, url, Toast.LENGTH_SHORT).show()
    }

    private fun actionButton(text: String, primary: Boolean, onClick: () -> Unit): TextView = TextView(this).apply {
        this.text = text
        gravity = Gravity.CENTER
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        isClickable = true
        isFocusable = true
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        setPadding(dp(10), 0, dp(10), 0)
        setTextColor(if (primary) themePalette.buttonText else themePalette.textPrimary)
        background = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(if (primary) themePalette.accent else themePalette.button)
        }
        setOnClickListener { onClick() }
    }

    private fun space(heightDp: Int): View = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(1, dp(heightDp))
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        fun intent(context: Context): Intent =
            Intent(context, BrowserCastActivity::class.java)
    }
}
