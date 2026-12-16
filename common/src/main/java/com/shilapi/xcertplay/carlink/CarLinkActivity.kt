package com.shilapi.xcertplay.carlink

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.shilapi.xcertplay.AapAudioFocusHelper
import com.shilapi.xcertplay.AapDiagnostics
import com.shilapi.xcertplay.carlife.CarLifeActivity
import com.shilapi.xcertplay.carlink.contract.CarLinkAudioChannel
import com.shilapi.xcertplay.carlink.contract.CarLinkAvailability
import com.shilapi.xcertplay.carlink.contract.CarLinkCallback
import com.shilapi.xcertplay.carlink.contract.CarLinkCanvasSize
import com.shilapi.xcertplay.carlink.contract.CarLinkConfig
import com.shilapi.xcertplay.carlink.contract.CarLinkEngine
import com.shilapi.xcertplay.carlink.contract.CarLinkKeyAction
import com.shilapi.xcertplay.carlink.contract.CarLinkState
import com.shilapi.xcertplay.carlink.contract.CarLinkUnavailableReason
import com.shilapi.xcertplay.carlink.receiver.CarLinkCanvasNormalizer
import com.shilapi.xcertplay.carlink.receiver.CarLinkKeyMapper
import com.shilapi.xcertplay.carlink.receiver.CarLinkSessionManager
import com.shilapi.xcertplay.carlink.receiver.CarLinkUibcCodec
import com.shilapi.xcertplay.carlink.receiver.ReflectiveCarLinkSdkBridge
import com.shilapi.xcertplay.compat.realSdkInt

/**
 * ICCOA CarLink wireless projection activity for Xiaomi CarWith, OPPO Car+, and vivo Jovi InCar.
 *
 * Built with native Android Views (no Compose) for full compatibility down to API 17.
 * On 32-bit head units or builds without an externally injected `icar-sdk.dex`, renders a clear
 * guidance card instead of crashing.
 */
class CarLinkActivity : Activity() {

    private lateinit var root: FrameLayout
    private lateinit var surfaceView: SurfaceView
    private lateinit var waitingPanel: View
    private lateinit var waitingDot: View
    private lateinit var waitingTitle: TextView
    private lateinit var waitingStatus: TextView
    private lateinit var deviceNameLabel: TextView
    private lateinit var pinCard: LinearLayout
    private lateinit var pinCodeValue: TextView
    private lateinit var waitingDetail: TextView
    private lateinit var refreshPinButton: TextView
    private lateinit var fallbackCarLifeButton: TextView
    private lateinit var touchStrip: View
    private lateinit var topHandle: View
    private lateinit var controlBar: View
    private lateinit var controlStatus: TextView

    private var sessionOwner: com.shilapi.xcertplay.MirroringSessionCoordinator.Registration? = null
    private val main = Handler(Looper.getMainLooper())
    private lateinit var audioFocus: AapAudioFocusHelper
    private lateinit var engine: CarLinkEngine
    private var activeCanvas: CarLinkCanvasSize = CarLinkCanvasSize(
        CarLinkCanvasSize.DEFAULT_WIDTH,
        CarLinkCanvasSize.DEFAULT_HEIGHT,
    )
    private var projected = false
    private var controlBarVisible = false
    private var browserCastTarget: com.shilapi.xcertplay.browsercast.BrowserCastTarget? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        goImmersive()

        audioFocus = AapAudioFocusHelper(
            context = this,
            onDuckChanged = { duck -> engine.setAudioDucking(duck) },
            onMuteChanged = { mute -> engine.setAudioMuted(mute) },
            log = { log("audio: $it") },
        )

        engine = engineFactory?.invoke(this) ?: CarLinkSessionManager(
            bridgeFactory = { availability ->
                ReflectiveCarLinkSdkBridge(
                    context = applicationContext,
                    entryClassName = availability.sdkEntryClass,
                )
            },
            requestSystemAudioFocus = { audioFocus.requestFocus() },
            abandonSystemAudioFocus = { audioFocus.abandonFocus() },
        )

        root = FrameLayout(this).apply { setBackgroundColor(BACKGROUND) }
        surfaceView = SurfaceView(this)
        root.addView(
            surfaceView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER,
            ),
        )
        root.addView(
            buildWaitingPanel(),
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        root.addView(
            buildTouchStrip(),
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(24),
                Gravity.BOTTOM,
            ),
        )
        root.addView(
            buildTopHandle(),
            FrameLayout.LayoutParams(
                dp(128),
                dp(32),
                Gravity.TOP or Gravity.CENTER_HORIZONTAL,
            ).apply { topMargin = dp(4) },
        )
        root.addView(
            buildControlBar(),
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
            ).apply { bottomMargin = dp(18) },
        )
        setContentView(root)

        root.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            val w = right - left
            val h = bottom - top
            val oldW = oldRight - oldLeft
            val oldH = oldBottom - oldTop
            if (w > 0 && h > 0 && (w != oldW || h != oldH)) {
                val densityDpi = resources.displayMetrics.densityDpi
                activeCanvas = CarLinkCanvasNormalizer.normalize(w, h, densityDpi)
                engine.onCanvasResized(w, h, densityDpi)
            }
        }

        surfaceView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                val w = surfaceView.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
                val h = surfaceView.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
                activeCanvas = CarLinkCanvasNormalizer.normalize(w, h, resources.displayMetrics.densityDpi)
                engine.attachSurface(holder.surface, activeCanvas.width, activeCanvas.height)
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                if (width > 0 && height > 0) {
                    activeCanvas = CarLinkCanvasNormalizer.normalize(width, height, resources.displayMetrics.densityDpi)
                    engine.attachSurface(holder.surface, activeCanvas.width, activeCanvas.height)
                }
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                // Always stop rendering before releasing Surface to prevent black screen on resume.
                engine.detachSurface()
            }
        })

        surfaceView.setOnTouchListener { view, event -> onProjectionTouch(view, event) }

        checkPermissionsAndStart()
    }

    override fun onStop() {
        if (!isChangingConfigurations) {
            engine.detachSurface()
        }
        super.onStop()
    }

    override fun onDestroy() {
        main.removeCallbacks(hideControlRunnable)
        browserCastTarget?.let { com.shilapi.xcertplay.browsercast.BrowserCastHub.unregisterTarget(it) }
        browserCastTarget = null
        engine.stop()
        audioFocus.abandonFocus()
        CarLinkSessionBridge.stopForegroundKeepAlive(this, sessionOwner)
        sessionOwner?.release()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) goImmersive()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (projected) {
            val mapped = CarLinkKeyMapper.fromAndroidKeyCode(keyCode)
            if (mapped != null) {
                log("hardkey down: android=$keyCode -> $mapped")
                if (engine.sendKeyCode(mapped, CarLinkKeyAction.DOWN)) return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (projected) {
            val mapped = CarLinkKeyMapper.fromAndroidKeyCode(keyCode)
            if (mapped != null) {
                log("hardkey up: android=$keyCode -> $mapped")
                if (engine.sendKeyCode(mapped, CarLinkKeyAction.UP)) return true
            }
        }
        return super.onKeyUp(keyCode, event)
    }

    private fun checkPermissionsAndStart() {
        val permissions = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            permissions.add(Manifest.permission.BLUETOOTH_SCAN)
            permissions.add(Manifest.permission.BLUETOOTH_ADVERTISE)
            permissions.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions.add(Manifest.permission.NEARBY_WIFI_DEVICES)
        }
        permissions.add(Manifest.permission.ACCESS_FINE_LOCATION)

        val missing = permissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (missing.isNotEmpty()) {
            log("CarLink: requesting missing runtime permissions: $missing")
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), RC_CARLINK_PERMISSIONS)
            return
        }

        startCarLinkSession()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == RC_CARLINK_PERMISSIONS) {
            log("CarLink: runtime permissions callback received; starting session")
            startCarLinkSession()
        }
    }

    private fun startCarLinkSession() {
        val deviceName = resolveBroadcastDeviceName()
        deviceNameLabel.text = "广播名称：$deviceName"

        val availability = engine.checkAvailability()
        log("availability: available=${availability.isAvailable}, reason=${availability.unavailableReason}, detail=${availability.detail}")

        if (!availability.isAvailable) {
            showUnavailableState(availability)
            return
        }

        val owner = CarLinkSessionBridge.acquireRadio {
            main.post { finish() }
        }
        sessionOwner = owner
        CarLinkSessionBridge.startForegroundKeepAlive(this, owner) {
            main.post { finish() }
        }

        val metrics = resources.displayMetrics
        activeCanvas = CarLinkCanvasNormalizer.normalize(
            rawWidth = metrics.widthPixels,
            rawHeight = metrics.heightPixels,
            densityDpi = metrics.densityDpi,
        )
        val config = CarLinkConfig(
            deviceName = deviceName,
            canvas = activeCanvas,
            fps = CarLinkConfig.DEFAULT_FPS,
            advertiseCarHotspot = false,
        )

        AapDiagnostics.recordSessionStart(
            protocol = "ICCOA CarLink",
            resolution = "${activeCanvas.width}x${activeCanvas.height}",
            codec = "H.264",
        )
        engine.start(config, engineCallback)
    }

    private fun onProjectionTouch(view: View, event: MotionEvent): Boolean {
        if (!projected) return false
        val touch = CarLinkUibcCodec.fromMotionEvent(
            event = event,
            viewWidth = view.width,
            viewHeight = view.height,
            canvas = activeCanvas,
        ) ?: return false
        return engine.sendTouchEvent(touch)
    }

    private val engineCallback = object : CarLinkCallback {
        override fun onStateChanged(state: CarLinkState, detail: String?) {
            main.post {
                log("state -> $state (${detail.orEmpty()})")
                when (state) {
                    CarLinkState.IDLE -> {
                        projected = false
                        waitingPanel.visibility = View.VISIBLE
                        waitingDot.background = circle(5f, MUTED)
                        waitingStatus.text = "已停止"
                    }
                    CarLinkState.ADVERTISING -> {
                        projected = false
                        waitingPanel.visibility = View.VISIBLE
                        waitingDot.background = circle(5f, ACCENT)
                        waitingTitle.text = "ICCOA CarLink 无线互联"
                        waitingStatus.text = "正在等待手机发现（BLE + Wi-Fi P2P）…"
                        waitingDetail.text = "请打开小米 CarWith / OPPO Car+ / vivo Jovi InCar 搜索车机并核对 6 位配对码"
                        pinCard.visibility = View.VISIBLE
                        refreshPinButton.visibility = View.VISIBLE
                        fallbackCarLifeButton.visibility = View.GONE
                    }
                    CarLinkState.PAIRING -> {
                        projected = false
                        waitingPanel.visibility = View.VISIBLE
                        waitingDot.background = circle(5f, ACCENT)
                        waitingStatus.text = "请在手机端输入下方 6 位配对码"
                        pinCard.visibility = View.VISIBLE
                    }
                    CarLinkState.CONNECTING -> {
                        projected = false
                        waitingPanel.visibility = View.VISIBLE
                        waitingDot.background = circle(5f, OK_GREEN)
                        waitingStatus.text = "正在建立 Wi-Fi P2P 高速投屏通道…"
                        waitingDetail.text = detail ?: "连接建立中，请勿关闭手机蓝牙与 Wi-Fi"
                    }
                    CarLinkState.PROJECTING -> {
                        projected = true
                        waitingPanel.visibility = View.GONE
                        controlStatus.text = "ICCOA CarLink · ${activeCanvas.width}×${activeCanvas.height}"
                        showControlBar(temporarily = true)
                        registerBrowserCastTarget()
                    }
                    CarLinkState.ERROR -> {
                        projected = false
                        waitingPanel.visibility = View.VISIBLE
                        waitingDot.background = circle(5f, WARN)
                        waitingStatus.text = detail ?: "连接异常"
                    }
                }
            }
        }

        override fun onPairingCodeChanged(pinCode: String?, deviceName: String) {
            main.post {
                deviceNameLabel.text = "广播名称：$deviceName"
                if (pinCode.isNullOrBlank()) {
                    pinCodeValue.text = "- - - - - -"
                } else {
                    pinCodeValue.text = pinCode.toCharArray().joinToString(" ")
                }
            }
        }

        override fun onVideoSizeChanged(width: Int, height: Int) {
            main.post {
                activeCanvas = CarLinkCanvasNormalizer.normalize(width, height, resources.displayMetrics.densityDpi)
                if (projected) {
                    controlStatus.text = "ICCOA CarLink · ${activeCanvas.width}×${activeCanvas.height}"
                }
            }
        }

        override fun onFirstFrameRendered() {
            main.post {
                projected = true
                waitingPanel.visibility = View.GONE
                showControlBar(temporarily = true)
            }
        }

        override fun onRetryScheduled(errorCode: Int, attempt: Int, delayMs: Long) {
            main.post {
                waitingDot.background = circle(5f, WARN)
                waitingStatus.text = "无线握手退避重试中（错误码 $errorCode，第 $attempt 次，${delayMs}ms）"
            }
        }

        override fun onAudioChannelStateChanged(channel: CarLinkAudioChannel, active: Boolean) {
            log("audio channel $channel active=$active")
        }

        override fun onError(errorCode: Int, message: String, recoverable: Boolean) {
            main.post {
                log("error code=$errorCode recoverable=$recoverable msg=$message")
                waitingDot.background = circle(5f, WARN)
                waitingStatus.text = if (recoverable) "无线链路恢复中（$errorCode）" else "ICCOA CarLink 不可用"
                waitingDetail.text = message
            }
        }

        override fun onLog(message: String) {
            log(message)
        }
    }

    private fun registerBrowserCastTarget() {
        val target = object : com.shilapi.xcertplay.browsercast.BrowserCastTarget {
            override val protocolId: String = "carlink"
            override val protocolLabel: String = "ICCOA CarLink"
            override val platform = com.shilapi.xcertplay.browsercast.BrowserCastPlatform.ANDROID
            override val videoSupported: Boolean = false
            override val audioAvailable: Boolean = false
            override val hint: String = "ICCOA CarLink 闭源 SDK 直接渲染本地 Surface，未提供原始 H.264 视频流；如需浏览器投屏画面请改用「三星车联 / 百度 CarLife+」或「Android Auto」"

            override fun onTouch(event: com.shilapi.xcertplay.browsercast.BrowserCastTouchEvent) {
                if (event.pointers.isEmpty()) return
                val action = when (event.action) {
                    com.shilapi.xcertplay.browsercast.BrowserCastTouchAction.DOWN -> com.shilapi.xcertplay.carlink.contract.CarLinkTouchAction.DOWN
                    com.shilapi.xcertplay.browsercast.BrowserCastTouchAction.MOVE -> com.shilapi.xcertplay.carlink.contract.CarLinkTouchAction.MOVE
                    com.shilapi.xcertplay.browsercast.BrowserCastTouchAction.UP -> com.shilapi.xcertplay.carlink.contract.CarLinkTouchAction.UP
                    com.shilapi.xcertplay.browsercast.BrowserCastTouchAction.CANCEL -> com.shilapi.xcertplay.carlink.contract.CarLinkTouchAction.CANCEL
                }
                val pointers = event.pointers.map { ptr ->
                    com.shilapi.xcertplay.carlink.contract.CarLinkTouchPointer(
                        id = ptr.id,
                        x = (ptr.x * activeCanvas.width).toInt().coerceIn(0, activeCanvas.width),
                        y = (ptr.y * activeCanvas.height).toInt().coerceIn(0, activeCanvas.height),
                    )
                }
                engine.sendTouchEvent(
                    com.shilapi.xcertplay.carlink.contract.CarLinkTouchEvent(
                        action = action,
                        actionIndex = 0,
                        pointers = pointers,
                        eventTimeMs = System.currentTimeMillis(),
                    ),
                )
            }

            override fun onKey(key: com.shilapi.xcertplay.browsercast.BrowserCastKey) {
                val mapped = when (key) {
                    com.shilapi.xcertplay.browsercast.BrowserCastKey.HOME -> com.shilapi.xcertplay.carlink.contract.CarLinkKeyCode.HOME
                    com.shilapi.xcertplay.browsercast.BrowserCastKey.BACK -> com.shilapi.xcertplay.carlink.contract.CarLinkKeyCode.BACK
                    com.shilapi.xcertplay.browsercast.BrowserCastKey.VOICE -> com.shilapi.xcertplay.carlink.contract.CarLinkKeyCode.VOICE_ASSIST
                    com.shilapi.xcertplay.browsercast.BrowserCastKey.PLAY_PAUSE -> com.shilapi.xcertplay.carlink.contract.CarLinkKeyCode.MEDIA_PLAY_PAUSE
                    com.shilapi.xcertplay.browsercast.BrowserCastKey.NEXT -> com.shilapi.xcertplay.carlink.contract.CarLinkKeyCode.MEDIA_NEXT
                    com.shilapi.xcertplay.browsercast.BrowserCastKey.PREV -> com.shilapi.xcertplay.carlink.contract.CarLinkKeyCode.MEDIA_PREVIOUS
                    com.shilapi.xcertplay.browsercast.BrowserCastKey.NAV,
                    com.shilapi.xcertplay.browsercast.BrowserCastKey.MUSIC -> com.shilapi.xcertplay.carlink.contract.CarLinkKeyCode.HOME
                }
                engine.sendKeyCode(mapped, CarLinkKeyAction.DOWN)
                engine.sendKeyCode(mapped, CarLinkKeyAction.UP)
            }

            override fun onRequestKeyframe() = Unit
        }
        browserCastTarget?.let { com.shilapi.xcertplay.browsercast.BrowserCastHub.unregisterTarget(it) }
        browserCastTarget = target
        com.shilapi.xcertplay.browsercast.BrowserCastHub.registerTarget(target)
    }

    private fun showUnavailableState(availability: CarLinkAvailability) {
        projected = false
        waitingPanel.visibility = View.VISIBLE
        pinCard.visibility = View.GONE
        refreshPinButton.visibility = View.GONE
        waitingDot.background = circle(5f, WARN)

        when (availability.unavailableReason) {
            CarLinkUnavailableReason.UNSUPPORTED_ABI_32BIT -> {
                waitingTitle.text = "当前车机为 32 位架构"
                waitingStatus.text = "ICCOA CarLink 仅支持 64 位（arm64-v8a）车机"
                waitingDetail.text = "检测到当前设备不包含 arm64-v8a 运行环境，已安全降级。建议使用「百度 CarLife+」进行无线/有线互联。"
                fallbackCarLifeButton.visibility = View.VISIBLE
            }
            CarLinkUnavailableReason.SDK_NOT_INJECTED -> {
                waitingTitle.text = "未注入 ICCOA 运行库"
                waitingStatus.text = "当前构建不包含闭源 icar-sdk.dex"
                waitingDetail.text = "为遵守开源合规要求，仓库不内置闭源二进制。本地联调请在 local.properties 配置 iccoa.sdk.dir 并重新打包。"
                fallbackCarLifeButton.visibility = View.GONE
            }
            else -> {
                waitingTitle.text = "ICCOA CarLink 暂不可用"
                waitingStatus.text = availability.unavailableReason.name
                waitingDetail.text = availability.detail
                fallbackCarLifeButton.visibility = View.GONE
            }
        }
    }

    private fun buildWaitingPanel(): View {
        val container = FrameLayout(this).apply {
            setBackgroundColor(BACKGROUND)
            setPadding(dp(28), dp(24), dp(28), dp(24))
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = rounded(20f, CARD_BG, stroke = 1f, strokeColor = CAPSULE_STROKE)
            setPadding(dp(28), dp(24), dp(28), dp(24))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        waitingDot = View(this).apply {
            background = circle(5f, ACCENT)
        }
        header.addView(
            waitingDot,
            LinearLayout.LayoutParams(dp(10), dp(10)).apply { rightMargin = dp(10) },
        )
        waitingTitle = TextView(this).apply {
            text = "ICCOA CarLink 无线互联"
            setTextColor(INK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }
        header.addView(waitingTitle)
        card.addView(header)

        deviceNameLabel = TextView(this).apply {
            text = "广播名称：${CarLinkConfig.DEFAULT_DEVICE_NAME}"
            setTextColor(MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, dp(8), 0, 0)
        }
        card.addView(deviceNameLabel)

        waitingStatus = TextView(this).apply {
            text = "正在初始化 ICCOA CarLink…"
            setTextColor(INK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(12))
        }
        card.addView(waitingStatus)

        pinCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = rounded(14f, PIN_BG, stroke = 1f, strokeColor = CAPSULE_STROKE)
            setPadding(dp(24), dp(14), dp(24), dp(14))
        }
        val pinCaption = TextView(this).apply {
            text = "6 位无线配对码"
            setTextColor(FAINT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        }
        pinCard.addView(pinCaption)

        pinCodeValue = TextView(this).apply {
            text = "- - - - - -"
            setTextColor(ACCENT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
            typeface = Typeface.MONOSPACE
            setPadding(0, dp(4), 0, 0)
        }
        pinCard.addView(pinCodeValue)
        card.addView(
            pinCard,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(14)
            },
        )

        waitingDetail = TextView(this).apply {
            text = "支持小米 CarWith · OPPO Car+ · vivo Jovi InCar（BLE + Wi-Fi P2P）"
            setTextColor(MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
        }
        card.addView(
            waitingDetail,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(18)
            },
        )

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        refreshPinButton = capsuleButton("刷新配对码", quiet = false) {
            log("user tapped refresh pairing code")
            engine.refreshPairingCode()
        }
        actions.addView(
            refreshPinButton,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)).apply {
                rightMargin = dp(10)
            },
        )
        fallbackCarLifeButton = capsuleButton("改用百度 CarLife+", quiet = false) {
            startActivity(CarLifeActivity.intentForWireless(this))
            finish()
        }.apply {
            visibility = View.GONE
        }
        actions.addView(
            fallbackCarLifeButton,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)).apply {
                rightMargin = dp(10)
            },
        )
        actions.addView(
            capsuleButton("诊断日志", quiet = true) { showLiveLogDialog() },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)).apply {
                rightMargin = dp(10)
            },
        )
        actions.addView(
            capsuleButton("返回 DiPlay", quiet = true) { finish() },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)),
        )
        card.addView(actions)

        container.addView(
            card,
            FrameLayout.LayoutParams(dp(560), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER),
        )
        waitingPanel = container
        return container
    }

    private fun buildTouchStrip(): View {
        touchStrip = View(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener {
                if (projected) showControlBar(temporarily = true)
            }
        }
        return touchStrip
    }

    private fun buildTopHandle(): View {
        val container = FrameLayout(this).apply {
            visibility = View.GONE
            isClickable = true
            isFocusable = true
            setOnClickListener {
                if (projected) showControlBar(temporarily = true)
            }
        }
        val pill = View(this).apply {
            background = rounded(4f, Color.argb(140, 220, 232, 250))
        }
        container.addView(
            pill,
            FrameLayout.LayoutParams(dp(48), dp(5), Gravity.CENTER_HORIZONTAL or Gravity.TOP).apply {
                topMargin = dp(8)
            },
        )
        topHandle = container
        return container
    }

    private fun buildControlBar(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(28f, CAPSULE, stroke = 1f, strokeColor = CAPSULE_STROKE)
            setPadding(dp(18), dp(10), dp(12), dp(10))
            visibility = View.GONE
        }
        controlStatus = TextView(this).apply {
            text = "ICCOA CarLink"
            setTextColor(INK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            isSingleLine = true
        }
        bar.addView(
            controlStatus,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                rightMargin = dp(16)
            },
        )
        bar.addView(
            capsuleButton("刷新配对码", quiet = true, compact = true) {
                log("user tapped refresh pairing code from control bar")
                engine.refreshPairingCode()
                showControlBar(temporarily = true)
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)).apply {
                rightMargin = dp(8)
            },
        )
        bar.addView(
            capsuleButton("诊断日志", quiet = true, compact = true) {
                showLiveLogDialog()
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)).apply {
                rightMargin = dp(8)
            },
        )
        bar.addView(
            capsuleButton("返回 DiPlay", quiet = false, compact = true) {
                finish()
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)),
        )
        controlBar = bar
        return bar
    }

    private fun showLiveLogDialog() {
        main.removeCallbacks(hideControlRunnable)
        val lines = AapDiagnostics.snapshot().takeLast(45)
        val body = if (lines.isEmpty()) "暂无 ICCOA CarLink 诊断日志" else lines.joinToString("\n")
        com.shilapi.xcertplay.settings.SettingsTheme.resolveForApp(this).alertDialogBuilder(this)
            .setTitle("ICCOA CarLink 实时日志")
            .setMessage(body)
            .setPositiveButton("刷新") { _, _ -> showLiveLogDialog() }
            .setNeutralButton("返回 DiPlay") { _, _ -> finish() }
            .setNegativeButton("关闭") { _, _ ->
                if (projected) showControlBar(temporarily = true)
            }
            .show()
    }

    private fun showControlBar(temporarily: Boolean) {
        controlBarVisible = true
        controlBar.visibility = View.VISIBLE
        controlBar.alpha = 1f
        topHandle.visibility = View.GONE
        main.removeCallbacks(hideControlRunnable)
        if (temporarily) {
            main.postDelayed(hideControlRunnable, 6_000L)
        }
    }

    private val hideControlRunnable = Runnable {
        controlBarVisible = false
        controlBar.visibility = View.GONE
        topHandle.visibility = if (projected) View.VISIBLE else View.GONE
    }

    private fun resolveBroadcastDeviceName(): String {
        val model = Build.MODEL?.trim().orEmpty()
        return if (model.isNotEmpty() && model.length <= 16) {
            "DiPlay-$model"
        } else {
            CarLinkConfig.DEFAULT_DEVICE_NAME
        }
    }

    private fun goImmersive() {
        if (realSdkInt() >= 19) {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_FULLSCREEN
            )
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_LOW_PROFILE
                    or View.SYSTEM_UI_FLAG_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            )
        }
    }

    private fun log(message: String) {
        android.util.Log.d("CarLinkActivity", message)
        AapDiagnostics.log("carlink", message)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun rounded(radiusDp: Float, fill: Int, stroke: Float = 0f, strokeColor: Int = Color.TRANSPARENT) =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp.toInt()).toFloat()
            setColor(fill)
            if (stroke > 0f) setStroke(dp(stroke.toInt()).coerceAtLeast(1), strokeColor)
        }

    private fun circle(radiusDp: Float, fill: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(fill)
        setSize(dp(radiusDp.toInt() * 2), dp(radiusDp.toInt() * 2))
    }

    private fun capsuleButton(
        text: String,
        quiet: Boolean = false,
        compact: Boolean = false,
        onClick: () -> Unit,
    ): TextView = TextView(this).apply {
        this.text = text
        gravity = Gravity.CENTER
        isClickable = true
        isFocusable = true
        isSingleLine = true
        includeFontPadding = false
        val horizontalPadding = dp(if (compact) 14 else 18)
        setPadding(horizontalPadding, 0, horizontalPadding, 0)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, if (compact) 13f else 14f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        if (quiet) {
            setTextColor(MUTED)
            background = rounded(19f, QUIET)
        } else {
            setTextColor(Color.rgb(9, 14, 22))
            background = rounded(19f, ACCENT)
        }
        setOnClickListener { onClick() }
    }

    companion object {
        private const val RC_CARLINK_PERMISSIONS = 0x2c01
        @Volatile
        var engineFactory: ((Context) -> CarLinkEngine)? = null

        private val BACKGROUND = Color.rgb(8, 12, 19)
        private val CARD_BG = Color.argb(235, 16, 23, 35)
        private val PIN_BG = Color.argb(200, 10, 16, 26)
        private val INK = Color.rgb(241, 245, 252)
        private val MUTED = Color.rgb(168, 182, 202)
        private val FAINT = Color.rgb(122, 137, 158)
        private val ACCENT = Color.rgb(166, 200, 255)
        private val OK_GREEN = Color.rgb(122, 230, 168)
        private val WARN = Color.rgb(255, 176, 120)
        private val CAPSULE = Color.argb(232, 14, 21, 32)
        private val CAPSULE_STROKE = Color.argb(46, 190, 210, 240)
        private val QUIET = Color.argb(28, 255, 255, 255)

        fun intent(context: Context): Intent = Intent(context, CarLinkActivity::class.java)
    }
}
