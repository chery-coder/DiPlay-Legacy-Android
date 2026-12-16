/*
 * Copyright (C) 2026 DiPlay Contributors
 *
 * Licensed under the GNU General Public License v3.0 (GPL-3.0).
 * Native View projection shell for OpenHC (Huawei HiCar), compatible with Android 4.2+ (API 17).
 */
package com.shilapi.xcertplay.hicar

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.shilapi.xcertplay.AapAudioFocusHelper
import com.shilapi.xcertplay.AapDiagnostics
import com.shilapi.xcertplay.AapVideoDecoder
import com.shilapi.xcertplay.compat.realSdkInt
import com.shilapi.xcertplay.hicarreceiver.HarmonyOsProfile
import com.shilapi.xcertplay.hicarreceiver.HiCarAudioChannel
import com.shilapi.xcertplay.hicarreceiver.HiCarAudioConfig
import com.shilapi.xcertplay.hicarreceiver.HiCarAudioRouter
import com.shilapi.xcertplay.hicarreceiver.HiCarBluetoothAutoConnector
import com.shilapi.xcertplay.hicarreceiver.HiCarCompatibility
import com.shilapi.xcertplay.hicarreceiver.HiCarDisplayConfig
import com.shilapi.xcertplay.hicarreceiver.HiCarError
import com.shilapi.xcertplay.hicarreceiver.HiCarIdentityStore
import com.shilapi.xcertplay.hicarreceiver.HiCarPairingInfo
import com.shilapi.xcertplay.hicarreceiver.HiCarQrEncoder
import com.shilapi.xcertplay.hicarreceiver.HiCarReceiverFacade
import com.shilapi.xcertplay.hicarreceiver.HiCarSessionListener
import com.shilapi.xcertplay.hicarreceiver.HiCarSessionState
import com.shilapi.xcertplay.hicarreceiver.HiCarTouchAction
import com.shilapi.xcertplay.hicarreceiver.HiCarTouchEvent
import com.shilapi.xcertplay.hicarreceiver.HiCarTouchPointer
import com.shilapi.xcertplay.hicarreceiver.HiCarTransportMode
import com.shilapi.xcertplay.hicarreceiver.HiCarUsbTransport
import com.shilapi.xcertplay.hicarreceiver.HiCarVideoWatchdog
import com.shilapi.xcertplay.hicarreceiver.HiCarWheelKeyMapper
import com.shilapi.xcertplay.hicarreceiver.HiCarWirelessTransport
import com.shilapi.xcertplay.hicarreceiver.IdentityLoadResult
import com.shilapi.xcertplay.hicarreceiver.OpenHcTransportBridge
import com.shilapi.xcertplay.hicarreceiver.AndroidHiCarUsbPortBackend
import com.shilapi.xcertplay.host.R

/**
 * Huawei HiCar (OpenHC) desktop projection activity.
 *
 * Mirrors [com.shilapi.xcertplay.carlife.CarLifeActivity]'s native View architecture (no Compose,
 * API 17 compatible):
 * - Mode switch between wired USB (API 23+) and wireless QR / Bluetooth auto-reconnect (API 26+)
 * - HarmonyOS NEXT / 4.x handshake compatibility toggle
 * - Scannable QR code preview, 6-digit PIN badge, and Bluetooth auto-reconnect status indicator
 * - Runtime `ACTION_OPEN_DOCUMENT` picker + JSON paste fallback for `openhc-identity.json`
 * - Letterboxed [SurfaceView] with native multi-touch passthrough, steering-wheel key forwarding,
 *   video stall watchdog, and lazy dual-channel audio focus
 * - Exclusive host coordination via [HiCarSessionBridge] (`MirroringSessionCoordinator.Protocol.HICAR`
 *   + `DiPlaySessionService.MODE_HICAR`)
 */
class HiCarActivity : Activity() {

    private lateinit var root: FrameLayout
    private lateinit var surfaceView: SurfaceView
    private lateinit var waitingPanel: View
    private lateinit var waitingDot: View
    private lateinit var waitingTitle: TextView
    private lateinit var waitingStatus: TextView
    private lateinit var waitingDetail: TextView
    private lateinit var btAutoStatusBadge: TextView
    private lateinit var qrImageView: ImageView
    private lateinit var pairingBadge: TextView
    private lateinit var modeUsbButton: TextView
    private lateinit var modeWirelessButton: TextView
    private lateinit var profileCompatButton: TextView
    private lateinit var importIdentityButton: TextView
    private lateinit var controlBar: View
    private lateinit var controlStatus: TextView
    private lateinit var touchStrip: View
    private lateinit var topHandle: View

    private var sessionOwner: com.shilapi.xcertplay.MirroringSessionCoordinator.Registration? = null
    private val main = Handler(Looper.getMainLooper())
    private lateinit var audioFocus: AapAudioFocusHelper
    private lateinit var audioRouter: HiCarAudioRouter
    private lateinit var videoWatchdog: HiCarVideoWatchdog
    private lateinit var facade: HiCarReceiverFacade
    private var decoder: AapVideoDecoder? = null
    private var surface: Surface? = null

    private var selectedMode: HiCarTransportMode = HiCarTransportMode.USB
    private var videoWidth = 0
    private var videoHeight = 0
    private var projected = false
    private var controlBarVisible = false
    @Volatile private var browserCastTarget: com.shilapi.xcertplay.browsercast.BrowserCastTarget? = null

    private val watchdogTickRunnable = object : Runnable {
        override fun run() {
            audioRouter.checkIdleFocusRelease()
            if (projected) {
                videoWatchdog.checkStall {
                    log("video watchdog detected stall; requesting IDR keyframe")
                    facade.requestKeyFrame()
                }
                val health = videoWatchdog.snapshot()
                val audio = audioRouter.stats()
                AapDiagnostics.updateSessionMetrics(
                    receivedFrames = health.receivedFrames,
                    renderedFrames = health.renderedFrames,
                    droppedVideoFrames = health.droppedFrames,
                    decoderResets = decoder?.stallRecoveries ?: 0,
                    playedAudioChunks = audio.mediaChunks + audio.navigationChunks,
                )
            }
            main.postDelayed(this, WATCHDOG_INTERVAL_MS)
        }
    }

    private val sessionListener = object : HiCarSessionListener {
        override fun onStateChanged(state: HiCarSessionState, detail: String?) {
            main.post { applyState(state, detail) }
        }

        override fun onPairingInfoUpdated(info: HiCarPairingInfo) {
            main.post { applyPairingInfo(info) }
        }

        override fun onVideoConfigChanged(width: Int, height: Int, codec: String) {
            main.post {
                videoWidth = width
                videoHeight = height
                layoutSurface()
                surface?.let { decoder?.setSurface(it, width, height) }
                videoWatchdog.onProjectionStarted()
                AapDiagnostics.recordSessionStart("hicar", "${width}x${height}", codec)
                registerBrowserCastTarget()
            }
        }

        override fun onVideoCodecConfig(data: ByteArray, offset: Int, length: Int) {
            decoder?.setCodecConfig(data, offset, length)
            if (length > 0) {
                com.shilapi.xcertplay.browsercast.BrowserCastHub.publishAnnexBFrame(
                    data.copyOfRange(offset, offset + length),
                    videoWidth,
                    videoHeight,
                )
            }
        }

        override fun onVideoFrame(data: ByteArray, offset: Int, length: Int, presentationTimeUs: Long) {
            decoder?.queue(data, offset, length, presentationTimeUs)
            if (length > 0) {
                com.shilapi.xcertplay.browsercast.BrowserCastHub.publishAnnexBFrame(
                    data.copyOfRange(offset, offset + length),
                    videoWidth,
                    videoHeight,
                )
            }
        }

        override fun onAudioConfigChanged(config: HiCarAudioConfig) {
            log("audio stream active: ${config.channel} ${config.sampleRateHz}Hz/${config.channelCount}ch stream=${config.streamType}")
        }

        override fun onAudioPcm(channel: HiCarAudioChannel, pcm: ByteArray, offset: Int, length: Int) {
            if (browserCastTarget == null) return
            if (channel != HiCarAudioChannel.MEDIA && channel != HiCarAudioChannel.NAVIGATION) return
            val config = audioRouter.configFor(channel)
            com.shilapi.xcertplay.browsercast.BrowserCastHub.publishPcmAudio(
                config.sampleRateHz, config.channelCount, pcm, offset, length,
            )
        }

        override fun onError(error: HiCarError) {
            main.post {
                waitingDot.background = circle(16f, WARN)
                waitingStatus.text = error.message
            }
        }

        override fun onDiagnosticLog(message: String) {
            log(message)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        goImmersive()

        audioFocus = AapAudioFocusHelper(
            context = this,
            onDuckChanged = { duck ->
                audioRouter.setDucking(duck)
                log("audio duck=$duck")
            },
            onMuteChanged = { mute ->
                audioRouter.setMuted(mute)
                log("audio mute=$mute")
            },
            log = { log(it) },
        )
        audioRouter = HiCarAudioRouter(
            onRequestMediaFocus = { audioFocus.requestFocus() },
            onAbandonMediaFocus = { audioFocus.abandonFocus() },
        )
        videoWatchdog = HiCarVideoWatchdog()

        val compatibility = HiCarCompatibility { realSdkInt() }
        val transportBridge = OpenHcTransportBridge(
            compatibility = compatibility,
            usbTransport = HiCarUsbTransport(
                compatibility = compatibility,
                backend = AndroidHiCarUsbPortBackend(this, sdkIntProvider = { realSdkInt() }),
            ),
            wirelessTransport = HiCarWirelessTransport(compatibility = compatibility),
            audioRouter = audioRouter,
            videoWatchdog = videoWatchdog,
            appContext = applicationContext,
        )
        facade = HiCarReceiverFacade(
            identityStore = HiCarIdentityStore(this),
            compatibility = compatibility,
            bridge = transportBridge,
            bluetoothAutoConnector = HiCarBluetoothAutoConnector(compatibility = compatibility),
        )
        facade.addListener(sessionListener)

        sessionOwner = HiCarSessionBridge.startSession(this) {
            main.post {
                if (!isFinishing) {
                    facade.stop()
                    finish()
                }
            }
        }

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

        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> layoutChrome() }
        root.post { layoutChrome() }

        decoder = AapVideoDecoder(
            log = { log("decoder: $it") },
            onFirstFrame = {
                main.post {
                    projected = true
                    waitingPanel.visibility = View.GONE
                    showControlBar(temporarily = true)
                }
            },
            onStallDetected = {
                log("decoder stall detected; requesting HiCar keyframe")
                facade.requestKeyFrame()
            },
        ).apply {
            onFrameRendered = videoWatchdog::onFrameRendered
            onFrameDropped = videoWatchdog::onFrameDropped
        }

        surfaceView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                surface = holder.surface
                val w = if (videoWidth > 0) videoWidth else surfaceView.width.coerceAtLeast(1280)
                val h = if (videoHeight > 0) videoHeight else surfaceView.height.coerceAtLeast(720)
                facade.bindSurface(holder.surface, w, h)
                if (videoWidth > 0 && videoHeight > 0) {
                    decoder?.setSurface(holder.surface, videoWidth, videoHeight)
                }
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                surface = holder.surface
                layoutSurface()
                if (width > 0 && height > 0) {
                    facade.bindSurface(holder.surface, width, height)
                }
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                surface = null
                facade.unbindSurface()
                decoder?.detachSurface()
            }
        })

        surfaceView.setOnTouchListener { _, event -> handleSurfaceTouch(event) }

        selectedMode = resolveInitialMode(intent)
        updateModeButtons()
        updateBtAutoStatus()
        startHiCarSession(selectedMode)
        main.postDelayed(watchdogTickRunnable, WATCHDOG_INTERVAL_MS)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent?.action == com.shilapi.xcertplay.DiPlaySessionService.ACTION_RETURN) return
        if (intent != null) {
            setIntent(intent)
            val mode = resolveInitialMode(intent)
            if (mode != selectedMode) {
                selectedMode = mode
                updateModeButtons()
                startHiCarSession(mode)
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) goImmersive()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val mapped = HiCarWheelKeyMapper.fromAndroidKeyCode(keyCode)
        if (mapped != null && projected && facade.sendWheelKey(mapped)) {
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PICK_IDENTITY && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            importIdentityFromUri(uri)
        } else if (requestCode == REQ_VPN_CONSENT) {
            if (resultCode == RESULT_OK) {
                log("VPN TUN consent granted; starting wired HiCar")
                startHiCarSession(HiCarTransportMode.USB)
            } else {
                waitingDot.background = circle(16f, WARN)
                waitingStatus.text = "未授予本机 VPN 虚拟网卡权限，有线 HiCar 无法启动"
            }
        }
    }

    private fun registerBrowserCastTarget() {
        val target = object : com.shilapi.xcertplay.browsercast.BrowserCastTarget {
            override val protocolId: String = "hicar"
            override val protocolLabel: String = "华为 HiCar"
            override val platform = com.shilapi.xcertplay.browsercast.BrowserCastPlatform.ANDROID
            override val videoSupported: Boolean = true
            override val audioAvailable: Boolean = true

            override fun onTouch(event: com.shilapi.xcertplay.browsercast.BrowserCastTouchEvent) {
                val targetW = if (videoWidth > 0) videoWidth else surfaceView.width
                val targetH = if (videoHeight > 0) videoHeight else surfaceView.height
                if (targetW <= 0 || targetH <= 0 || event.pointers.isEmpty()) return
                val action = when (event.action) {
                    com.shilapi.xcertplay.browsercast.BrowserCastTouchAction.DOWN -> HiCarTouchAction.DOWN
                    com.shilapi.xcertplay.browsercast.BrowserCastTouchAction.MOVE -> HiCarTouchAction.MOVE
                    com.shilapi.xcertplay.browsercast.BrowserCastTouchAction.UP -> HiCarTouchAction.UP
                    com.shilapi.xcertplay.browsercast.BrowserCastTouchAction.CANCEL -> HiCarTouchAction.CANCEL
                }
                val pointers = event.pointers.map { ptr ->
                    HiCarTouchPointer(
                        id = ptr.id,
                        x = (ptr.x * targetW).toInt().coerceIn(0, targetW - 1),
                        y = (ptr.y * targetH).toInt().coerceIn(0, targetH - 1),
                    )
                }
                facade.dispatchTouch(
                    HiCarTouchEvent(
                        action = action,
                        actionIndex = 0,
                        pointers = pointers,
                        timestampMs = System.currentTimeMillis(),
                    ),
                )
            }

            override fun onKey(key: com.shilapi.xcertplay.browsercast.BrowserCastKey) {
                val mapped = when (key) {
                    com.shilapi.xcertplay.browsercast.BrowserCastKey.HOME -> com.shilapi.xcertplay.hicarreceiver.HiCarWheelKey.HOME
                    com.shilapi.xcertplay.browsercast.BrowserCastKey.BACK -> com.shilapi.xcertplay.hicarreceiver.HiCarWheelKey.BACK
                    com.shilapi.xcertplay.browsercast.BrowserCastKey.VOICE -> com.shilapi.xcertplay.hicarreceiver.HiCarWheelKey.VOICE_ASSISTANT
                    com.shilapi.xcertplay.browsercast.BrowserCastKey.PLAY_PAUSE -> com.shilapi.xcertplay.hicarreceiver.HiCarWheelKey.PLAY_PAUSE
                    com.shilapi.xcertplay.browsercast.BrowserCastKey.NEXT -> com.shilapi.xcertplay.hicarreceiver.HiCarWheelKey.NEXT
                    com.shilapi.xcertplay.browsercast.BrowserCastKey.PREV -> com.shilapi.xcertplay.hicarreceiver.HiCarWheelKey.PREVIOUS
                    com.shilapi.xcertplay.browsercast.BrowserCastKey.NAV,
                    com.shilapi.xcertplay.browsercast.BrowserCastKey.MUSIC -> com.shilapi.xcertplay.hicarreceiver.HiCarWheelKey.HOME
                }
                facade.sendWheelKey(mapped)
            }

            override fun onRequestKeyframe() {
                facade.requestKeyFrame()
            }
        }
        browserCastTarget?.let { com.shilapi.xcertplay.browsercast.BrowserCastHub.unregisterTarget(it) }
        browserCastTarget = target
        com.shilapi.xcertplay.browsercast.BrowserCastHub.registerTarget(target)
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        browserCastTarget?.let { com.shilapi.xcertplay.browsercast.BrowserCastHub.unregisterTarget(it) }
        browserCastTarget = null
        facade.removeListener(sessionListener)
        facade.stop()
        videoWatchdog.reset()
        audioRouter.reset()
        decoder?.release()
        decoder = null
        audioFocus.abandonFocus()
        HiCarSessionBridge.stopSession(this, sessionOwner)
        AapDiagnostics.recordSessionEnd("activity_destroyed")
        super.onDestroy()
    }

    private fun resolveInitialMode(intent: Intent?): HiCarTransportMode {
        val compat = facade.compatibilityReport()
        return when (intent?.getStringExtra(EXTRA_MODE)) {
            MODE_WIRELESS -> if (compat.wirelessQrSupported) HiCarTransportMode.WIRELESS_QR else HiCarTransportMode.USB
            MODE_USB -> HiCarTransportMode.USB
            else -> if (compat.usbSupported) HiCarTransportMode.USB else HiCarTransportMode.WIRELESS_QR
        }
    }

    private fun startHiCarSession(mode: HiCarTransportMode) {
        HiCarSessionBridge.updateReturnMode(this, sessionOwner, mode == HiCarTransportMode.WIRELESS_QR)
        projected = false
        waitingPanel.visibility = View.VISIBLE
        controlBar.visibility = View.GONE
        topHandle.visibility = View.GONE
        qrImageView.visibility = View.GONE

        if (mode == HiCarTransportMode.USB &&
            realSdkInt() >= HiCarCompatibility.MIN_USB_SDK &&
            facade.inspectIdentity() is IdentityLoadResult.Loaded
        ) {
            when (val vpn = io.github.gcbond.openhc.platform.net.VpnConsent.request(this, REQ_VPN_CONSENT)) {
                io.github.gcbond.openhc.platform.net.VpnConsent.Status.Granted -> Unit
                is io.github.gcbond.openhc.platform.net.VpnConsent.Status.NeedsUserConsent -> {
                    waitingDot.background = circle(16f, ACCENT)
                    waitingTitle.text = "等待 VPN 虚拟网卡授权"
                    waitingStatus.text = "有线 HiCar 需要本机 VPN 虚拟网卡承载 USB 网络，请在弹窗中点击同意"
                    return
                }
                is io.github.gcbond.openhc.platform.net.VpnConsent.Status.Unavailable -> {
                    waitingDot.background = circle(16f, WARN)
                    waitingStatus.text = "系统不支持 VPN 虚拟网卡：${vpn.reason}"
                    return
                }
            }
        }

        val displayW = resources.displayMetrics.widthPixels.coerceAtLeast(800)
        val displayH = resources.displayMetrics.heightPixels.coerceAtLeast(480)
        val displayConfig = HiCarDisplayConfig(
            width = displayW,
            height = displayH,
            fps = 60,
            dpi = resources.displayMetrics.densityDpi.coerceIn(120, 480),
        )
        log("starting HiCar mode=$mode profile=${facade.harmonyOsProfile()} display=${displayW}x${displayH}")
        decoder?.beginSession()
        facade.switchMode(mode, displayConfig)
        updateBtAutoStatus()
    }

    private fun cycleHarmonyOsProfile() {
        val next = when (facade.harmonyOsProfile()) {
            HarmonyOsProfile.AUTO -> HarmonyOsProfile.HARMONY_4X
            HarmonyOsProfile.HARMONY_4X -> HarmonyOsProfile.HARMONY_NEXT
            HarmonyOsProfile.HARMONY_NEXT -> HarmonyOsProfile.AUTO
        }
        facade.setHarmonyOsProfile(next)
        profileCompatButton.text = profileLabel(next)
        startHiCarSession(selectedMode)
    }

    private fun profileLabel(profile: HarmonyOsProfile): String = when (profile) {
        HarmonyOsProfile.AUTO -> "协议：自动兼容"
        HarmonyOsProfile.HARMONY_4X -> "协议：鸿蒙 4.x"
        HarmonyOsProfile.HARMONY_NEXT -> "协议：鸿蒙 NEXT"
    }

    private fun updateBtAutoStatus() {
        val report = facade.compatibilityReport()
        val trustedCount = facade.bluetoothAutoConnector.trustedDevices().size
        val text = when {
            !report.bluetoothAutoSupported -> "蓝牙自动回连：需 Android 4.2+ (当前 API ${report.sdkInt})"
            trustedCount > 0 -> "蓝牙自动回连：已就绪（已信任 $trustedCount 台设备）"
            else -> "蓝牙自动回连：首次无线扫码配对后自动启用"
        }
        btAutoStatusBadge.text = text
    }

    private fun applyState(state: HiCarSessionState, detail: String?) {
        when (state) {
            HiCarSessionState.IDLE -> {
                projected = false
                waitingPanel.visibility = View.VISIBLE
                waitingDot.background = circle(16f, FAINT)
                waitingTitle.text = "华为 HiCar（实验性）"
                waitingStatus.text = detail ?: "未连接"
                qrImageView.visibility = View.GONE
                pairingBadge.visibility = View.GONE
                importIdentityButton.visibility = View.GONE
            }

            HiCarSessionState.WAITING_IDENTITY -> {
                projected = false
                waitingPanel.visibility = View.VISIBLE
                waitingDot.background = circle(16f, WARN)
                waitingTitle.text = "需要导入 openhc-identity.json"
                waitingStatus.text = detail ?: "未检测到 OpenHC 车机身份凭据"
                waitingDetail.text = "为遵守开源合规要求，仓库不内置私密凭据。\n请点击下方「导入凭据」选择本地 openhc-identity.json，或在构建时配置 openhc.identity.dir。"
                qrImageView.visibility = View.GONE
                pairingBadge.visibility = View.GONE
                importIdentityButton.visibility = View.VISIBLE
            }

            HiCarSessionState.USB_WAITING -> {
                projected = false
                waitingPanel.visibility = View.VISIBLE
                waitingDot.background = circle(16f, ACCENT)
                waitingTitle.text = "等待华为 / 鸿蒙手机 USB 连接"
                waitingStatus.text = detail ?: "请使用数据线连接车机 USB 接口"
                waitingDetail.text = "支持有线 USB 投屏与原生多点触控。如手机弹出 HiCar 授权提示，请点击允许。"
                qrImageView.visibility = View.GONE
                pairingBadge.visibility = View.GONE
                importIdentityButton.visibility = View.GONE
            }

            HiCarSessionState.WIRELESS_QR -> {
                projected = false
                waitingPanel.visibility = View.VISIBLE
                waitingDot.background = circle(16f, ACCENT)
                waitingTitle.text = "无线 HiCar 扫码 / 蓝牙配对"
                waitingStatus.text = detail ?: "正在准备车机热点与无线发现"
                waitingDetail.text = "请在华为手机「设置 → 更多连接 → HiCar 智行」中扫描二维码或输入 6 位连接码；退出时自动恢复车机 Wi-Fi。"
                importIdentityButton.visibility = View.GONE
            }

            HiCarSessionState.PAIRING_CODE -> {
                projected = false
                waitingPanel.visibility = View.VISIBLE
                waitingDot.background = circle(16f, ACCENT)
                waitingTitle.text = "请在手机端确认 6 位连接码"
                waitingStatus.text = detail ?: "连接码验证中"
                importIdentityButton.visibility = View.GONE
            }

            HiCarSessionState.PROJECTING -> {
                projected = true
                waitingPanel.visibility = View.GONE
                controlStatus.text = "Huawei HiCar"
                showControlBar(temporarily = true)
            }

            HiCarSessionState.ERROR -> {
                projected = false
                waitingPanel.visibility = View.VISIBLE
                waitingDot.background = circle(16f, WARN)
                waitingTitle.text = "HiCar 当前不可用"
                waitingStatus.text = detail ?: "发生连接错误"
                val report = facade.compatibilityReport()
                waitingDetail.text = buildString {
                    append("当前车机系统：Android API ${report.sdkInt}")
                    report.usbReason?.let { append("\n• ").append(it) }
                    report.wirelessReason?.let { append("\n• ").append(it) }
                }
                qrImageView.visibility = View.GONE
                pairingBadge.visibility = View.GONE
                importIdentityButton.visibility = View.GONE
            }
        }
        updateBtAutoStatus()
    }

    private fun applyPairingInfo(info: HiCarPairingInfo) {
        val qrBitmap = info.qrPayload?.takeIf { it.isNotBlank() }?.let {
            HiCarQrEncoder.encodeBitmap(it, sizePx = dp(148).coerceIn(160, 280))
        }
        if (qrBitmap != null) {
            qrImageView.setImageBitmap(qrBitmap)
            qrImageView.visibility = View.VISIBLE
        } else {
            qrImageView.visibility = View.GONE
        }

        val lines = mutableListOf<String>()
        info.pinCode?.takeIf { it.isNotBlank() }?.let { lines.add("连接码：$it") }
        info.hotspotSsid?.takeIf { it.isNotBlank() }?.let { lines.add("无线热点：$it") }
        if (lines.isEmpty()) {
            pairingBadge.visibility = View.GONE
        } else {
            pairingBadge.text = lines.joinToString("  ·  ")
            pairingBadge.visibility = View.VISIBLE
        }
    }

    private fun handleSurfaceTouch(event: MotionEvent): Boolean {
        if (!projected) return false
        val targetW = if (videoWidth > 0) videoWidth else surfaceView.width
        val targetH = if (videoHeight > 0) videoHeight else surfaceView.height
        val viewW = surfaceView.width
        val viewH = surfaceView.height
        if (targetW <= 0 || targetH <= 0 || viewW <= 0 || viewH <= 0) return false

        val action = when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> HiCarTouchAction.DOWN
            MotionEvent.ACTION_MOVE -> HiCarTouchAction.MOVE
            MotionEvent.ACTION_UP -> HiCarTouchAction.UP
            MotionEvent.ACTION_POINTER_DOWN -> HiCarTouchAction.POINTER_DOWN
            MotionEvent.ACTION_POINTER_UP -> HiCarTouchAction.POINTER_UP
            MotionEvent.ACTION_CANCEL -> HiCarTouchAction.CANCEL
            else -> return false
        }

        val pointers = ArrayList<HiCarTouchPointer>(event.pointerCount)
        for (i in 0 until event.pointerCount) {
            val mappedX = (event.getX(i) * targetW / viewW).toInt().coerceIn(0, targetW - 1)
            val mappedY = (event.getY(i) * targetH / viewH).toInt().coerceIn(0, targetH - 1)
            pointers.add(HiCarTouchPointer(id = event.getPointerId(i), x = mappedX, y = mappedY))
        }

        return facade.dispatchTouch(
            HiCarTouchEvent(
                action = action,
                actionIndex = event.actionIndex,
                pointers = pointers,
                timestampMs = event.eventTime,
            ),
        )
    }

    private fun promptImportIdentity() {
        val options = if (realSdkInt() >= 19) {
            arrayOf("从车机文件选择 openhc-identity.json", "粘贴 JSON 内容导入")
        } else {
            arrayOf("粘贴 JSON 内容导入")
        }
        com.shilapi.xcertplay.settings.SettingsTheme.resolveForApp(this).alertDialogBuilder(this)
            .setTitle("导入 OpenHC 凭据")
            .setItems(options) { _, which ->
                if (realSdkInt() >= 19 && which == 0) {
                    launchFilePicker()
                } else {
                    showPasteIdentityDialog()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun launchFilePicker() {
        val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        runCatching {
            @Suppress("DEPRECATION")
            startActivityForResult(picker, REQ_PICK_IDENTITY)
        }.onFailure {
            log("SAF picker unavailable: ${it.message}; falling back to paste dialog")
            showPasteIdentityDialog()
        }
    }

    private fun importIdentityFromUri(uri: Uri) {
        val raw = runCatching {
            contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
        }.getOrNull()
        if (raw.isNullOrBlank()) {
            showImportResultDialog("读取所选文件失败或文件为空。")
            return
        }
        applyImportedJson(raw)
    }

    private fun showBluetoothMacDialog() {
        val current = facade.manualBluetoothMac()
        val input = EditText(this).apply {
            hint = "AA:BB:CC:DD:EE:FF"
            setText(current.orEmpty())
            setTextColor(INK)
            setHintTextColor(FAINT)
            isSingleLine = true
        }
        com.shilapi.xcertplay.settings.SettingsTheme.resolveForApp(this).alertDialogBuilder(this)
            .setTitle("设置车机本机蓝牙 MAC")
            .setMessage("部分 Android 10+ 车机屏蔽系统读取蓝牙地址，可从车机「设置 → 关于本机/蓝牙」查看后填写；留空或点恢复自动则使用系统读取。")
            .setView(input)
            .setPositiveButton("保存并重连") { _, _ ->
                runCatching {
                    facade.setManualBluetoothMac(input.text.toString())
                }.onSuccess { saved ->
                    if (saved != null) {
                        log("已保存本机蓝牙 MAC，正在重新初始化连接")
                    }
                    startHiCarSession(selectedMode)
                }.onFailure { err ->
                    showImportResultDialog(err.message ?: "蓝牙地址格式无效")
                }
            }
            .setNeutralButton("恢复自动") { _, _ ->
                facade.setManualBluetoothMac(null)
                startHiCarSession(selectedMode)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showPasteIdentityDialog() {
        val input = EditText(this).apply {
            hint = "{\"format\":1,\"host\":{\"modelId\":\"000405\",\"subModelId\":\"04\",\"brand\":\"BYD\",\"deviceName\":\"DiPlay\"},\"nearbyKeys\":{...},\"authService\":{...}}"
            setTextColor(INK)
            setHintTextColor(FAINT)
            minLines = 5
            gravity = Gravity.TOP or Gravity.START
        }
        com.shilapi.xcertplay.settings.SettingsTheme.resolveForApp(this).alertDialogBuilder(this)
            .setTitle("粘贴 openhc-identity.json")
            .setMessage("凭据仅保存在 DiPlay 应用私有目录，不会上传或写入诊断日志。")
            .setView(input)
            .setPositiveButton("验证并导入") { _, _ ->
                applyImportedJson(input.text.toString())
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun applyImportedJson(rawJson: String) {
        when (val result = facade.importIdentity(rawJson, autoRestartIfWaiting = true)) {
            is IdentityLoadResult.Loaded -> {
                showImportResultDialog("导入成功（${result.identity.redactedSummary()}）。")
            }
            is IdentityLoadResult.InvalidIdentity -> {
                showImportResultDialog("校验失败：${result.error}")
            }
            is IdentityLoadResult.MissingIdentity -> {
                showImportResultDialog(result.reason)
            }
        }
    }

    private fun showImportResultDialog(message: String) {
        com.shilapi.xcertplay.settings.SettingsTheme.resolveForApp(this).alertDialogBuilder(this)
            .setTitle("OpenHC 凭据导入")
            .setMessage(message)
            .setPositiveButton("确定", null)
            .show()
    }

    private fun layoutSurface() {
        if (root.width <= 0 || root.height <= 0 || videoWidth <= 0 || videoHeight <= 0) return
        val rect = fitRect(root.width, root.height, videoWidth, videoHeight)
        val params = surfaceView.layoutParams as? FrameLayout.LayoutParams ?: return
        if (params.width != rect.width() || params.height != rect.height()) {
            params.width = rect.width()
            params.height = rect.height()
            params.gravity = Gravity.CENTER
            surfaceView.layoutParams = params
        }
    }

    private fun fitRect(availableW: Int, availableH: Int, contentW: Int, contentH: Int): Rect {
        val scaleW = availableW.toFloat() / contentW.toFloat()
        val scaleH = availableH.toFloat() / contentH.toFloat()
        return if (scaleW > scaleH) {
            val w = (contentW * scaleH).toInt()
            val left = (availableW - w) / 2
            Rect(left, 0, left + w, availableH)
        } else {
            val h = (contentH * scaleW).toInt()
            val top = (availableH - h) / 2
            Rect(0, top, availableW, top + h)
        }
    }

    private fun layoutChrome() {
        if (root.width == 0 || root.height == 0) return
        layoutSurface()
        val targetW = minOf(root.width - dp(24), dp(460))
        val barParams = controlBar.layoutParams as? FrameLayout.LayoutParams ?: return
        if (barParams.width != targetW) {
            barParams.width = targetW
            controlBar.layoutParams = barParams
        }
    }

    private fun updateModeButtons() {
        val usbSelected = selectedMode == HiCarTransportMode.USB
        styleModeButton(modeUsbButton, selected = usbSelected)
        styleModeButton(modeWirelessButton, selected = !usbSelected)
    }

    private fun styleModeButton(button: TextView, selected: Boolean) {
        if (selected) {
            button.setTextColor(Color.rgb(9, 14, 22))
            button.background = rounded(18f, ACCENT)
        } else {
            button.setTextColor(MUTED)
            button.background = rounded(18f, QUIET)
        }
    }

    private fun buildWaitingPanel(): View {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(BACKGROUND)
            setPadding(dp(24), dp(18), dp(24), dp(18))
        }

        // Mode selector pills (Wired USB / Wireless QR / HarmonyOS compat)
        val modeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        modeUsbButton = capsuleButton("有线 USB", quiet = false) {
            selectedMode = HiCarTransportMode.USB
            updateModeButtons()
            startHiCarSession(HiCarTransportMode.USB)
        }
        modeWirelessButton = capsuleButton("无线扫码", quiet = true) {
            selectedMode = HiCarTransportMode.WIRELESS_QR
            updateModeButtons()
            startHiCarSession(HiCarTransportMode.WIRELESS_QR)
        }
        profileCompatButton = capsuleButton(profileLabel(facade.harmonyOsProfile()), quiet = true, compact = true) {
            cycleHarmonyOsProfile()
        }
        modeRow.addView(
            modeUsbButton,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)).apply { rightMargin = dp(8) },
        )
        modeRow.addView(
            modeWirelessButton,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)).apply { rightMargin = dp(8) },
        )
        modeRow.addView(
            profileCompatButton,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)),
        )
        panel.addView(
            modeRow,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(16)
            },
        )

        waitingDot = View(this).apply { background = circle(14f, ACCENT) }
        panel.addView(waitingDot, LinearLayout.LayoutParams(dp(28), dp(28)).apply { bottomMargin = dp(12) })

        waitingTitle = TextView(this).apply {
            text = "华为 HiCar（实验性）"
            setTextColor(INK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER
        }
        panel.addView(waitingTitle, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        waitingStatus = TextView(this).apply {
            text = "正在初始化 OpenHC 接收端…"
            setTextColor(MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            gravity = Gravity.CENTER
        }
        panel.addView(
            waitingStatus,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6)
            },
        )

        qrImageView = ImageView(this).apply {
            visibility = View.GONE
            scaleType = ImageView.ScaleType.FIT_CENTER
            background = rounded(12f, Color.WHITE)
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        panel.addView(
            qrImageView,
            LinearLayout.LayoutParams(dp(156), dp(156)).apply {
                topMargin = dp(12)
            },
        )

        pairingBadge = TextView(this).apply {
            visibility = View.GONE
            setTextColor(INK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.MONOSPACE
            gravity = Gravity.CENTER
            background = rounded(14f, CAPSULE, stroke = 1f, strokeColor = CAPSULE_STROKE)
            setPadding(dp(18), dp(10), dp(18), dp(10))
        }
        panel.addView(
            pairingBadge,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(12)
            },
        )

        btAutoStatusBadge = TextView(this).apply {
            text = "蓝牙自动回连：初始化中"
            setTextColor(MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
        }
        panel.addView(
            btAutoStatusBadge,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            },
        )

        waitingDetail = TextView(this).apply {
            text = "支持华为 / 鸿蒙手机有线 USB 与无线扫码互联。"
            setTextColor(FAINT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
            setPadding(dp(24), 0, dp(24), 0)
        }
        panel.addView(
            waitingDetail,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10)
            },
        )

        val buttonRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }

        importIdentityButton = capsuleButton("导入凭据", quiet = false) {
            promptImportIdentity()
        }.apply { visibility = View.GONE }
        buttonRow.addView(
            importIdentityButton,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)).apply { rightMargin = dp(10) },
        )

        buttonRow.addView(
            capsuleButton("蓝牙地址", quiet = true) {
                showBluetoothMacDialog()
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)).apply { rightMargin = dp(10) },
        )

        buttonRow.addView(
            capsuleButton("重新检测", quiet = true) {
                startHiCarSession(selectedMode)
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)).apply { rightMargin = dp(10) },
        )

        buttonRow.addView(
            capsuleButton("诊断日志", quiet = true) {
                showLiveLogDialog()
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)).apply { rightMargin = dp(10) },
        )

        buttonRow.addView(
            capsuleButton(getString(R.string.aa_desktop_leave), quiet = true) {
                finish()
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)),
        )

        panel.addView(
            buttonRow,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(18)
            },
        )

        waitingPanel = panel
        return panel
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
            text = "Huawei HiCar"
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
            capsuleButton("刷新画面", quiet = true, compact = true) {
                facade.requestKeyFrame()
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
            capsuleButton(getString(R.string.aa_desktop_leave), quiet = false, compact = true) {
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
        val body = if (lines.isEmpty()) "暂无 HiCar 诊断日志" else lines.joinToString("\n")
        com.shilapi.xcertplay.settings.SettingsTheme.resolveForApp(this).alertDialogBuilder(this)
            .setTitle("HiCar 实时日志")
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
        android.util.Log.d("HiCarActivity", message)
        AapDiagnostics.log("hicar", message)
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
        const val EXTRA_MODE = "hicar_mode"
        const val EXTRA_USB_DEVICE_ID = "hicar_usb_device_id"
        const val MODE_USB = "usb"
        const val MODE_WIRELESS = "wireless"
        const val MODE_AUTO = "auto"

        private const val REQ_PICK_IDENTITY = 4101
        private const val REQ_VPN_CONSENT = 4103
        private const val WATCHDOG_INTERVAL_MS = 2_000L

        private val BACKGROUND = Color.rgb(8, 12, 19)
        private val INK = Color.rgb(241, 245, 252)
        private val MUTED = Color.rgb(168, 182, 202)
        private val FAINT = Color.rgb(122, 137, 158)
        private val ACCENT = Color.rgb(166, 200, 255)
        private val WARN = Color.rgb(255, 176, 120)
        private val CAPSULE = Color.argb(232, 14, 21, 32)
        private val CAPSULE_STROKE = Color.argb(46, 190, 210, 240)
        private val QUIET = Color.argb(28, 255, 255, 255)

        fun intentForUsb(context: Context, deviceId: Int = -1): Intent =
            Intent(context, HiCarActivity::class.java).apply {
                putExtra(EXTRA_MODE, MODE_USB)
                if (deviceId >= 0) putExtra(EXTRA_USB_DEVICE_ID, deviceId)
            }

        fun intentForWireless(context: Context): Intent =
            Intent(context, HiCarActivity::class.java).apply {
                putExtra(EXTRA_MODE, MODE_WIRELESS)
            }

        fun intentForAuto(context: Context): Intent =
            Intent(context, HiCarActivity::class.java).apply {
                putExtra(EXTRA_MODE, MODE_AUTO)
            }
    }
}
