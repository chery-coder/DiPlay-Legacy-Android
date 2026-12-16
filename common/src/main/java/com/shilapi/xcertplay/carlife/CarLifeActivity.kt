package com.shilapi.xcertplay.carlife

import android.app.Activity
import android.app.AlertDialog
import com.shilapi.xcertplay.DiPlaySessionService
import com.shilapi.xcertplay.MirroringSessionCoordinator
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.shilapi.xcertplay.AapVideoDecoder
import com.shilapi.xcertplay.adb.AdbKeys
import com.shilapi.xcertplay.adb.AdbSession
import com.shilapi.xcertplay.adb.TcpAdbTransport
import com.shilapi.xcertplay.adb.UsbAdbTransport
import com.shilapi.xcertplay.compat.realSdkInt
import com.shilapi.xcertplay.host.R
import java.io.Closeable
import java.io.IOException

/**
 * The Baidu CarLife desktop activity for Android phones.
 *
 * Supports both:
 * 1. Wireless Wi-Fi / Hotspot direct socket connection (like CarPlay, no cable/ADB required).
 * 2. Wired USB connection via AOA / ADB tunnel.
 *
 * Renders video on a letterboxed SurfaceView, maps touches to the encoded frame, and
 * forwards physical keys back to the mobile phone.
 *
 * Fully compatible with Android 4.2+ (API 17).
 */
class CarLifeActivity : Activity() {

    private lateinit var root: FrameLayout
    private lateinit var surfaceView: SurfaceView
    private lateinit var waitingPanel: View
    private lateinit var waitingTitle: TextView
    private lateinit var waitingStatus: TextView
    private lateinit var waitingDetail: TextView
    private lateinit var waitingDot: View
    private lateinit var controlBar: View
    private lateinit var controlStatus: TextView
    private lateinit var touchStrip: View
    private lateinit var topHandle: View

    @Volatile private var registration: MirroringSessionCoordinator.Registration? = null
    private val main = Handler(Looper.getMainLooper())
    private lateinit var audioFocus: com.shilapi.xcertplay.AapAudioFocusHelper
    private var decoder: AapVideoDecoder? = null
    private var surface: Surface? = null
    private var carLifeSession: CarLifeSession? = null
    private var adbSession: AdbSession? = null
    private var transport: Closeable? = null
    private var discoveryCloser: Closeable? = null
    private var currentHost: String? = null

    private var videoWidth = 0
    private var videoHeight = 0
    private var lastTouchX = -1
    private var lastTouchY = -1
    private var singleFingerDown = false
    private var pinchActive = false
    private var pinchZoomTriggered = false
    private var pinchScale = 1f
    private lateinit var scaleDetector: ScaleGestureDetector
    private var projected = false
    private var controlBarVisible = false
    private var stopping = false
    private var requestedProfile: CarLifeProfile = CarLifeProfile.STANDARD_CARLIFE
    private var independentTcpAudio: Boolean = false
    private var browserCastTarget: com.shilapi.xcertplay.browsercast.BrowserCastTarget? = null
    private var lastBrowserTouchX = -1
    private var lastBrowserTouchY = -1
    private var browserFingerDown = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        goImmersive()

        audioFocus = com.shilapi.xcertplay.AapAudioFocusHelper(
            context = this,
            onDuckChanged = { duck -> carLifeSession?.setAudioDucking(duck) },
            onMuteChanged = { mute -> carLifeSession?.setAudioMuted(mute) },
            log = { log(it) },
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

        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> layoutChrome() }
        root.post { layoutChrome() }

        decoder = AapVideoDecoder(
            log = { log("decoder: $it") },
            onFirstFrame = {
                val owner = registration
                main.post {
                    if (owner?.current != true) return@post
                    projected = true
                    waitingPanel.visibility = View.GONE
                    // Keep control bar visible until continuous live video (>= 5 frames) flows,
                    // so drivers always have a clean exit & diagnostic button if stuck on splash.
                    showControlBar(temporarily = false)
                }
            },
            onStallDetected = {
                log("decoder stall detected; requesting CarLife video encoder reset")
                carLifeSession?.requestVideoReset()
            },
        )

        surfaceView.holder.addCallback(object : android.view.SurfaceHolder.Callback {
            override fun surfaceCreated(holder: android.view.SurfaceHolder) {
                surface = holder.surface
                if (videoWidth > 0 && videoHeight > 0) {
                    decoder?.setSurface(holder.surface, videoWidth, videoHeight)
                    carLifeSession?.requestVideoReset()
                }
            }

            override fun surfaceChanged(holder: android.view.SurfaceHolder, format: Int, width: Int, height: Int) {
                surface = holder.surface
                if (videoWidth > 0 && videoHeight > 0) {
                    decoder?.setSurface(holder.surface, videoWidth, videoHeight)
                }
                layoutSurface()
            }

            override fun surfaceDestroyed(holder: android.view.SurfaceHolder) {
                surface = null
                decoder?.detachSurface()
            }
        })
        scaleDetector = ScaleGestureDetector(
            this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                    pinchActive = true
                    pinchZoomTriggered = false
                    pinchScale = 1f
                    if (singleFingerDown && lastTouchX >= 0 && lastTouchY >= 0) {
                        singleFingerDown = false
                        carLifeSession?.sendTouch(CarLifeTouchGesture.UP, lastTouchX, lastTouchY)
                    }
                    return true
                }

                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    pinchScale *= detector.scaleFactor
                    if (!pinchZoomTriggered &&
                        videoWidth > 0 && videoHeight > 0 && surfaceView.width > 0 && surfaceView.height > 0
                    ) {
                        if (pinchScale >= 1.18f) {
                            pinchZoomTriggered = true
                            val fx = ((detector.focusX * videoWidth) / surfaceView.width).toInt().coerceIn(0, videoWidth - 1)
                            val fy = ((detector.focusY * videoHeight) / surfaceView.height).toInt().coerceIn(0, videoHeight - 1)
                            log("touch pinch-out zoom-in -> doubleTap ($fx, $fy) scale=${"%.2f".format(pinchScale)}")
                            carLifeSession?.sendDoubleTap(fx, fy)
                        } else if (pinchScale <= 0.84f) {
                            pinchZoomTriggered = true
                            val fx = ((detector.focusX * videoWidth) / surfaceView.width).toInt().coerceIn(0, videoWidth - 1)
                            val fy = ((detector.focusY * videoHeight) / surfaceView.height).toInt().coerceIn(0, videoHeight - 1)
                            log("touch pinch-in zoom-out -> doubleTapDragUp ($fx, $fy) scale=${"%.2f".format(pinchScale)}")
                            carLifeSession?.sendDoubleTapDragZoomOut(fx, fy, videoHeight)
                        }
                    }
                    return true
                }

                override fun onScaleEnd(detector: ScaleGestureDetector) {
                    pinchScale = 1f
                }
            },
        )
        surfaceView.setOnTouchListener { view, event -> onVideoTouch(view, event) }

        startFrom(intent)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent?.action == DiPlaySessionService.ACTION_RETURN) return
        intent?.let {
            stopSession()
            projected = false
            showWaiting(getString(R.string.carlife_reconnecting))
            startFrom(it)
        }
    }

    override fun onDestroy() {
        stopSession()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) goImmersive()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (projected) {
            val mapped = CarLifeKeyCodes.fromAndroidKeyEvent(keyCode)
            if (mapped != null) {
                log("hardkey sent: keyCode=$keyCode mapped=0x${mapped.toString(16)}")
                carLifeSession?.sendHardKey(mapped)
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun startFrom(intent: Intent?) {
        intent?.let { setIntent(it) }
        decoder?.beginSession()
        stopping = false
        requestedProfile = CarLifeProfile.fromId(intent?.getStringExtra(EXTRA_PROFILE))
        val explicitAudio = intent?.hasExtra(EXTRA_INDEPENDENT_AUDIO) == true
        independentTcpAudio = if (explicitAudio) {
            intent?.getBooleanExtra(EXTRA_INDEPENDENT_AUDIO, false) == true
        } else {
            requestedProfile == CarLifeProfile.SAMSUNG_CARLINK ||
                com.shilapi.xcertplay.browsercast.BrowserCastHub.isRunning()
        }
        val coordinatorProtocol = if (requestedProfile == CarLifeProfile.SAMSUNG_CARLINK) {
            MirroringSessionCoordinator.Protocol.SAMSUNG_CARLINK
        } else {
            MirroringSessionCoordinator.Protocol.CARLIFE
        }
        registration = MirroringSessionCoordinator.acquire(coordinatorProtocol) {
            main.post { if (!isFinishing && registration?.current == false) finish() }
        }
        val deviceId = intent?.getIntExtra(EXTRA_USB_DEVICE_ID, -1) ?: -1
        if (deviceId >= 0) {
            val usb = getSystemService(Context.USB_SERVICE) as? UsbManager
            val device = usb?.deviceList?.values?.firstOrNull { it.deviceId == deviceId }
            if (usb == null || device == null) {
                waitingTitle.text = getString(R.string.carlife_phone_unplugged)
                waitingStatus.text = ""
                waitingDot.setBackgroundColor(WARN)
                return
            }
            if (!usb.hasPermission(device)) {
                waitingStatus.text = getString(R.string.carlife_waiting_usb_permission)
                usb.requestPermission(device, null)
                return
            }
            connectUsb(usb, device)
            return
        }

        // Local loopback mode (CarWithin architecture): connect to this phone's own system
        // CarLife 2.0 / Car+ / CarWith / Samsung CarLink service on 127.0.0.1:7240 and cast
        // directly to the LAN browser with touch reverse control.
        val mode = intent?.getStringExtra(EXTRA_MODE)
        if (mode == MODE_LOCAL_LOOPBACK) {
            if (!com.shilapi.xcertplay.browsercast.BrowserCastHub.isRunning()) {
                runCatching { com.shilapi.xcertplay.browsercast.BrowserCastHub.startServer(this) }
            }
            connectLocalLoopback()
            return
        }

        // If explicit ADB mode was requested (e.g. testing)
        val hasPort = intent?.hasExtra(EXTRA_PORT) == true
        if (mode == MODE_ADB || (hasPort && intent?.getIntExtra(EXTRA_PORT, 0) == DEFAULT_PORT)) {
            val host = intent?.getStringExtra(EXTRA_HOST) ?: "127.0.0.1"
            val port = intent?.getIntExtra(EXTRA_PORT, DEFAULT_PORT) ?: DEFAULT_PORT
            connectTcp(host, port)
            return
        }

        val requestedHost = intent?.getStringExtra(EXTRA_HOST)
        connectWirelessOrDiscover(requestedHost)
    }

    private fun connectWirelessOrDiscover(requestedHost: String?) {
        val owner = registration ?: return
        val host = requestedHost?.takeIf { it.isNotBlank() }
            ?: getSharedPreferences("carlife", Context.MODE_PRIVATE).getString("manual_host", null)?.takeIf { it.isNotBlank() }

        if (!host.isNullOrBlank()) {
            currentHost = host
            connectWireless(host)
            return
        }

        // Wireless Auto-Discovery
        showWaiting(
            if (requestedProfile == CarLifeProfile.SAMSUNG_CARLINK) {
                getString(R.string.samsung_carlink_wireless_searching)
            } else {
                getString(R.string.carlife_wireless_searching)
            },
        )
        waitingTitle.text = if (requestedProfile == CarLifeProfile.SAMSUNG_CARLINK) {
            getString(R.string.samsung_carlink_title)
        } else {
            getString(R.string.carlife_wireless_title)
        }
        waitingDetail.text = if (requestedProfile == CarLifeProfile.SAMSUNG_CARLINK) {
            getString(R.string.samsung_carlink_desktop_hint)
        } else {
            getString(R.string.carlife_desktop_hint)
        }
        log("Starting ${requestedProfile.id} wireless auto-discovery…")

        discoveryCloser?.close()
        discoveryCloser = CarLifeDiscovery.autoDiscover(
            context = this,
            candidateHosts = emptyList(),
            timeoutMs = 6000L,
        ) { foundHost ->
            main.post {
                if (owner.current && !stopping) {
                    log("Discovered CarLife phone at $foundHost")
                    currentHost = foundHost
                    connectWireless(foundHost)
                }
            }
        }
    }

    private fun connectLocalLoopback() {
        val owner = registration ?: return
        currentHost = "127.0.0.1"
        showWaiting(getString(R.string.carlife_local_loopback_waiting))
        waitingTitle.text = getString(R.string.carlife_local_loopback_title)
        waitingDetail.text = getString(R.string.carlife_local_loopback_hint)
        launchLocalCarLinkApp()
        Thread({
            try {
                val deadlineMs = System.currentTimeMillis() + LOCAL_LOOPBACK_WAIT_MS
                var attempt = 0
                while (owner.current && !stopping && System.currentTimeMillis() < deadlineMs) {
                    attempt++
                    if (CarLifeDiscovery.probePort("127.0.0.1", 7240, 260)) {
                        log("carlife-loopback: 127.0.0.1:7240 listening on attempt #$attempt")
                        main.post {
                            if (owner.current && !stopping) {
                                waitingStatus.text = getString(R.string.carlife_wireless_connecting, "127.0.0.1")
                            }
                        }
                        val transport = CarLifeSocketTransport("127.0.0.1") { log(it) }
                        if (!owner.current) {
                            transport.close()
                            return@Thread
                        }
                        this.transport = transport
                        val session = CarLifeSession(
                            transport = transport,
                            profile = requestedProfile,
                            independentTcpAudio = independentTcpAudio,
                            preferV2Encryption = true,
                        ) { log(it) }
                        runCarLifeSession(session, owner)
                        return@Thread
                    }
                    if (attempt == 1 || attempt % 5 == 0) {
                        val n = attempt
                        main.post {
                            if (owner.current && !stopping) {
                                waitingStatus.text = getString(R.string.carlife_local_loopback_retrying, n)
                            }
                        }
                    }
                    try {
                        Thread.sleep(400)
                    } catch (_: InterruptedException) {
                        return@Thread
                    }
                }
                if (owner.current && !stopping) {
                    onSessionFailed(owner, getString(R.string.carlife_local_loopback_timeout))
                }
            } catch (e: Exception) {
                log("Local loopback CarLife connect failed: ${e.message}")
                if (owner.current && !stopping) {
                    onSessionFailed(owner, e.message ?: getString(R.string.carlife_local_loopback_timeout))
                }
            }
        }, "carlife-local-loopback").start()
    }

    /**
     * Automatically launches the phone's built-in CarLife host (e.g. OPPO Car+ `com.oplus.ocar/.CarlifeActivity`,
     * or Baidu CarLife+) so it binds 127.0.0.1:7240 while our loopback poller waits in the background,
     * matching CarWithin's `openCarPlus()` flow.
     */
    private fun launchLocalCarLinkApp() {
        val oplusCar = "com.oplus.ocar"
        val direct = Intent().setComponent(android.content.ComponentName(oplusCar, "$oplusCar.CarlifeActivity"))
        if (runCatching { startActivity(direct) }.isSuccess) {
            log("carlife-loopback: launched $oplusCar.CarlifeActivity")
            return
        }
        val candidates = listOf(oplusCar, "com.baidu.carlife", "com.baidu.carlife.oppo")
        for (pkg in candidates) {
            val launch = packageManager.getLaunchIntentForPackage(pkg) ?: continue
            if (runCatching { startActivity(launch) }.isSuccess) {
                log("carlife-loopback: launched $pkg")
                return
            }
        }
        log("carlife-loopback: no local CarLife launcher found; waiting for manual start")
    }

    private fun connectWireless(host: String) {
        val owner = registration ?: return
        currentHost = host
        showWaiting(getString(R.string.carlife_wireless_connecting, host))
        waitingTitle.text = if (requestedProfile == CarLifeProfile.SAMSUNG_CARLINK) {
            getString(R.string.samsung_carlink_title)
        } else {
            getString(R.string.carlife_wireless_title)
        }
        Thread({
            try {
                log("Connecting Wireless ${requestedProfile.id} to $host (CMD: 7240, VIDEO: 8240, CTRL: 9340, tcpAudio=$independentTcpAudio)")
                val transport = CarLifeSocketTransport(host) { log(it) }
                if (!owner.current) {
                    transport.close()
                    return@Thread
                }
                this.transport = transport
                val session = CarLifeSession(
                    transport = transport,
                    profile = requestedProfile,
                    independentTcpAudio = independentTcpAudio,
                ) { log(it) }
                runCarLifeSession(session, owner)
            } catch (e: Exception) {
                log("Wireless CarLife connect failed: ${e.message}")
                onSessionFailed(owner, e.message ?: "Wireless connection failed")
            }
        }, "carlife-wireless").start()
    }

    private fun connectTcp(host: String, port: Int) {
        val owner = registration ?: return
        showWaiting(getString(R.string.carlife_waiting_status))
        Thread({
            try {
                log("Connecting ADB over TCP $host:$port")
                val t = TcpAdbTransport.connect(host, port)
                if (!owner.current) {
                    t.close()
                    return@Thread
                }
                this.transport = t
                val keys = AdbKeys.load(this)
                val adb = AdbSession(t, keys) { log("adb: $it") }
                if (!owner.current) {
                    adb.close()
                    return@Thread
                }
                adbSession = adb
                main.post { if (owner.current) waitingStatus.text = getString(R.string.carlife_status_waiting) }
                val state = adb.connect()
                if (state != AdbSession.State.READY) {
                    throw IOException("ADB handshake rejected or not ready ($state)")
                }
                val session = CarLifeAdbSession(adb, requestedProfile, independentTcpAudio) { log("carlife: $it") }
                runCarLifeSession(session, owner)
            } catch (e: Exception) {
                log("TCP connect failed: ${e.message}")
                onSessionFailed(owner, e.message ?: "Connection failed")
            }
        }, "carlife-tcp").start()
    }

    private fun connectUsb(usb: UsbManager, device: android.hardware.usb.UsbDevice) {
        val owner = registration ?: return
        showWaiting(getString(R.string.carlife_waiting_status))
        Thread({
            try {
                val connection = usb.openDevice(device) ?: throw IOException("Could not open USB device")
                val t = UsbAdbTransport.open(device, connection)
                    ?: throw IOException("No ADB bulk endpoints found")
                if (!owner.current) {
                    t.close()
                    return@Thread
                }
                this.transport = t
                val keys = AdbKeys.load(this)
                val adb = AdbSession(t, keys) { log("adb: $it") }
                if (!owner.current) {
                    adb.close()
                    return@Thread
                }
                adbSession = adb
                main.post { if (owner.current) waitingStatus.text = getString(R.string.carlife_status_waiting) }
                val state = adb.connect()
                if (state != AdbSession.State.READY) {
                    throw IOException("ADB handshake rejected or not ready ($state)")
                }
                val session = CarLifeAdbSession(adb, requestedProfile, independentTcpAudio) { log("carlife: $it") }
                runCarLifeSession(session, owner)
            } catch (e: Exception) {
                log("USB connect failed: ${e.message}")
                onSessionFailed(owner, e.message ?: "USB connection failed")
            }
        }, "carlife-usb").start()
    }

    private fun runCarLifeSession(carlife: CarLifeSession, owner: MirroringSessionCoordinator.Registration) {
        if (!owner.current) {
            carlife.close()
            return
        }
        carLifeSession = carlife

        val screenW = resources.displayMetrics.widthPixels
        val screenH = resources.displayMetrics.heightPixels
        val highResEligible = realSdkInt() > Build.VERSION_CODES.LOLLIPOP && maxOf(screenW, screenH) > 1024
        val targetW = if (highResEligible) 1280 else 800
        val targetH = if (highResEligible) 720 else 480

        val matched = carlife.handshake(
            deviceInfo = CarLifeDeviceInfo(
                os = "Android",
                board = android.os.Build.BOARD.ifBlank { "BYD" },
                bootloader = android.os.Build.BOOTLOADER.ifBlank { "unknown" },
                brand = android.os.Build.BRAND.ifBlank { "BYD" },
                cpuAbi = @Suppress("DEPRECATION") android.os.Build.CPU_ABI.ifBlank { "arm64-v8a" },
                device = android.os.Build.DEVICE.ifBlank { "BYD" },
                display = android.os.Build.DISPLAY.ifBlank { "BYD" },
                hardware = android.os.Build.HARDWARE.ifBlank { "qcom" },
                manufacturer = android.os.Build.MANUFACTURER.ifBlank { "BYD" },
                model = android.os.Build.MODEL.ifBlank { "DiLink" },
                product = Build.PRODUCT.ifBlank { "DiLink" },
                sdk = realSdkInt().toString(),
                sdkInt = realSdkInt(),
            ),
            width = targetW,
            height = targetH,
            frameRate = 30,
        )

        if (!owner.current) {
            carlife.close()
            return
        }
        if (!matched) {
            throw IOException("CarLife protocol handshake timed out or refused")
        }

        videoWidth = carlife.videoWidth.takeIf { it > 0 } ?: targetW
        videoHeight = carlife.videoHeight.takeIf { it > 0 } ?: targetH
        carlife.onVideoSizeChanged = { newW, newH ->
            main.post {
                if (owner.current && !stopping && (newW != videoWidth || newH != videoHeight)) {
                    log("carlife video size changed: ${videoWidth}x$videoHeight -> ${newW}x$newH")
                    videoWidth = newW
                    videoHeight = newH
                    layoutSurface()
                    surface?.let { decoder?.setSurface(it, videoWidth, videoHeight) }
                }
            }
        }
        val sessionLabel = if (requestedProfile == CarLifeProfile.SAMSUNG_CARLINK || carlife.isSamsungPeer) {
            "三星车联"
        } else {
            "Baidu CarLife+"
        }
        val sessionProtoId = if (requestedProfile == CarLifeProfile.SAMSUNG_CARLINK || carlife.isSamsungPeer) {
            "samsung_carlink"
        } else {
            "carlife"
        }
        com.shilapi.xcertplay.AapDiagnostics.recordSessionStart(sessionLabel, "${videoWidth}x${videoHeight}", "H.264")
        carlife.onPeerIdentified = { peer ->
            if (peer.isSamsungDevice()) {
                main.post {
                    if (!owner.current) return@post
                    controlStatus.text = "三星车联 · ${peer.model ?: "Galaxy"}"
                }
            }
        }
        carlife.onTcpAudioActive = { if (owner.current) audioFocus.requestFocus() }
        carlife.onAudioPcm = { rate, ch, data, off, len ->
            com.shilapi.xcertplay.browsercast.BrowserCastHub.publishPcmAudio(rate, ch, data, off, len)
        }
        registerBrowserCastTarget(carlife, sessionProtoId, sessionLabel)

        main.post {
            if (!owner.current || isFinishing || isDestroyed) return@post
            layoutSurface()
            surface?.let { decoder?.setSurface(it, videoWidth, videoHeight) }
            waitingStatus.text = getString(R.string.carlife_status_connected)
            waitingDetail.text = getString(R.string.carlife_waiting_screen_permission)
            controlStatus.text = sessionLabel
            DiPlaySessionService.startForMode(
                this,
                if (sessionProtoId == "samsung_carlink") {
                    DiPlaySessionService.MODE_SAMSUNG_CARLINK
                } else {
                    DiPlaySessionService.MODE_CARLIFE
                },
                owner,
            ) {
                main.post { if (registration === owner) finish() }
            }
        }

        var videoFrames = 0
        carlife.pumpVideo { nal ->
            if (owner.current && !stopping) {
                val frameNum = ++videoFrames
                if (frameNum <= 10 || frameNum % 30 == 1) {
                    log("video frame #$frameNum ${nal.size}B dropped=${decoder?.dropped ?: 0} rendered=${decoder?.renderedFrames ?: 0}")
                }
                decoder?.queue(nal, 0, nal.size, System.nanoTime() / 1_000)
                com.shilapi.xcertplay.browsercast.BrowserCastHub.publishAnnexBFrame(nal, videoWidth, videoHeight)
                if (frameNum == 5) {
                    main.post {
                        if (owner.current && !stopping && projected && controlBarVisible) {
                            showControlBar(temporarily = true)
                        }
                    }
                }
            }
        }

        if (owner.current && !stopping) {
            log("video stream ended, phone probably exited")
            onSessionFailed(owner, getString(R.string.carlife_disconnected))
        }
    }

    private fun onSessionFailed(owner: MirroringSessionCoordinator.Registration, reason: String) {
        if (!owner.current) return
        val current = carLifeSession
        com.shilapi.xcertplay.AapDiagnostics.updateSessionMetrics(
            resolution = "${videoWidth}x${videoHeight}",
            renderedFrames = decoder?.renderedFrames ?: 0L,
            droppedVideoFrames = (decoder?.dropped ?: 0).toLong(),
            decoderResets = decoder?.stallRecoveries ?: 0,
            playedAudioChunks = current?.playedAudioChunks() ?: 0L,
            droppedAudioChunks = current?.droppedAudioChunks() ?: 0L,
        )
        com.shilapi.xcertplay.AapDiagnostics.recordSessionEnd(reason)
        main.post {
            if (!owner.current) return@post
            projected = false
            controlBarVisible = false
            main.removeCallbacks(hideControlRunnable)
            controlBar.visibility = View.GONE
            topHandle.visibility = View.GONE
            DiPlaySessionService.stopAndroidSession(this, owner)
            waitingTitle.text = getString(R.string.carlife_disconnected)
            waitingStatus.text = reason
            waitingDetail.text = getString(R.string.carlife_xiaomi_hint)
            waitingDot.setBackgroundColor(WARN)
            waitingPanel.visibility = View.VISIBLE
            waitingPanel.alpha = 1f
        }
    }

    private fun registerBrowserCastTarget(
        carlife: CarLifeSession,
        protocolId: String,
        protocolLabel: String,
    ) {
        val target = object : com.shilapi.xcertplay.browsercast.BrowserCastTarget {
            override val protocolId: String = protocolId
            override val protocolLabel: String = protocolLabel
            override val platform = com.shilapi.xcertplay.browsercast.BrowserCastPlatform.ANDROID
            override val videoSupported: Boolean = true
            override val audioAvailable: Boolean = independentTcpAudio

            override fun onTouch(event: com.shilapi.xcertplay.browsercast.BrowserCastTouchEvent) {
                val w = videoWidth
                val h = videoHeight
                if (w <= 0 || h <= 0 || event.pointers.isEmpty()) return
                val ptr = event.pointers[0]
                val fx = (ptr.x * w).toInt().coerceIn(0, w - 1)
                val fy = (ptr.y * h).toInt().coerceIn(0, h - 1)
                when (event.action) {
                    com.shilapi.xcertplay.browsercast.BrowserCastTouchAction.DOWN -> {
                        browserFingerDown = true
                        lastBrowserTouchX = fx
                        lastBrowserTouchY = fy
                        carlife.sendTouch(CarLifeTouchGesture.DOWN, fx, fy)
                    }
                    com.shilapi.xcertplay.browsercast.BrowserCastTouchAction.MOVE -> {
                        if (!browserFingerDown || (fx == lastBrowserTouchX && fy == lastBrowserTouchY)) return
                        lastBrowserTouchX = fx
                        lastBrowserTouchY = fy
                        carlife.sendTouch(CarLifeTouchGesture.MOVE, fx, fy)
                    }
                    com.shilapi.xcertplay.browsercast.BrowserCastTouchAction.UP,
                    com.shilapi.xcertplay.browsercast.BrowserCastTouchAction.CANCEL -> {
                        if (browserFingerDown) {
                            browserFingerDown = false
                            carlife.sendTouch(CarLifeTouchGesture.UP, fx, fy)
                        }
                        lastBrowserTouchX = -1
                        lastBrowserTouchY = -1
                    }
                }
            }

            override fun onKey(key: com.shilapi.xcertplay.browsercast.BrowserCastKey) {
                val code = when (key) {
                    com.shilapi.xcertplay.browsercast.BrowserCastKey.HOME -> CarLifeKeyCodes.KEY_HOME
                    com.shilapi.xcertplay.browsercast.BrowserCastKey.BACK -> CarLifeKeyCodes.KEY_BACK
                    com.shilapi.xcertplay.browsercast.BrowserCastKey.VOICE -> CarLifeKeyCodes.KEY_VOICE
                    com.shilapi.xcertplay.browsercast.BrowserCastKey.PLAY_PAUSE -> CarLifeKeyCodes.KEY_MEDIA_PLAY_PAUSE
                    com.shilapi.xcertplay.browsercast.BrowserCastKey.NEXT -> CarLifeKeyCodes.KEY_MEDIA_NEXT
                    com.shilapi.xcertplay.browsercast.BrowserCastKey.PREV -> CarLifeKeyCodes.KEY_MEDIA_PREV
                    com.shilapi.xcertplay.browsercast.BrowserCastKey.NAV -> CarLifeKeyCodes.KEY_NAVI
                    com.shilapi.xcertplay.browsercast.BrowserCastKey.MUSIC -> CarLifeKeyCodes.KEY_MEDIA
                }
                carlife.sendHardKey(code)
            }

            override fun onRequestKeyframe() {
                carlife.requestVideoReset()
            }
        }
        browserCastTarget?.let { com.shilapi.xcertplay.browsercast.BrowserCastHub.unregisterTarget(it) }
        browserCastTarget = target
        com.shilapi.xcertplay.browsercast.BrowserCastHub.registerTarget(target)
    }

    private fun stopSession() {
        stopping = true
        browserCastTarget?.let { com.shilapi.xcertplay.browsercast.BrowserCastHub.unregisterTarget(it) }
        browserCastTarget = null
        val owner = registration
        registration = null
        owner?.release()
        DiPlaySessionService.stopAndroidSession(this, owner)
        audioFocus.abandonFocus()
        discoveryCloser?.close()
        discoveryCloser = null
        val current = carLifeSession
        if (current != null) {
            com.shilapi.xcertplay.AapDiagnostics.updateSessionMetrics(
                resolution = "${videoWidth}x${videoHeight}",
                renderedFrames = decoder?.renderedFrames ?: 0L,
                droppedVideoFrames = (decoder?.dropped ?: 0).toLong(),
                decoderResets = decoder?.stallRecoveries ?: 0,
                playedAudioChunks = current.playedAudioChunks(),
                droppedAudioChunks = current.droppedAudioChunks(),
            )
            com.shilapi.xcertplay.AapDiagnostics.recordSessionEnd(null)
        }
        carLifeSession?.close()
        carLifeSession = null
        adbSession?.close()
        adbSession = null
        runCatching { transport?.close() }
        transport = null
        decoder?.endSession()
    }

    private fun onVideoTouch(view: View, event: MotionEvent): Boolean {
        val session = carLifeSession ?: return false
        if (!projected) return false
        if (videoWidth <= 0 || videoHeight <= 0 || view.width <= 0 || view.height <= 0) return false

        scaleDetector.onTouchEvent(event)

        val frameX = ((event.x * videoWidth) / view.width).toInt().coerceIn(0, videoWidth - 1)
        val frameY = ((event.y * videoHeight) / view.height).toInt().coerceIn(0, videoHeight - 1)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pinchActive = false
                pinchZoomTriggered = false
                pinchScale = 1f
                singleFingerDown = true
                lastTouchX = frameX
                lastTouchY = frameY
                log("touch DOWN: ($frameX, $frameY)")
                session.sendTouch(CarLifeTouchGesture.DOWN, frameX, frameY)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                pinchActive = true
                if (singleFingerDown && lastTouchX >= 0 && lastTouchY >= 0) {
                    singleFingerDown = false
                    session.sendTouch(CarLifeTouchGesture.UP, lastTouchX, lastTouchY)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (pinchActive || event.pointerCount > 1) return true
                if (!singleFingerDown || (frameX == lastTouchX && frameY == lastTouchY)) return true
                lastTouchX = frameX
                lastTouchY = frameY
                session.sendTouch(CarLifeTouchGesture.MOVE, frameX, frameY)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (singleFingerDown) {
                    singleFingerDown = false
                    log("touch UP: ($frameX, $frameY)")
                    session.sendTouch(CarLifeTouchGesture.UP, frameX, frameY)
                }
                pinchActive = false
                pinchZoomTriggered = false
                pinchScale = 1f
                lastTouchX = -1
                lastTouchY = -1
            }
        }
        return true
    }

    private fun showWaiting(status: String) {
        controlBarVisible = false
        main.removeCallbacks(hideControlRunnable)
        controlBar.visibility = View.GONE
        topHandle.visibility = View.GONE
        waitingTitle.text = getString(R.string.carlife_waiting_title)
        waitingStatus.text = status
        waitingDetail.text = getString(R.string.carlife_desktop_hint)
        waitingDot.setBackgroundColor(ACCENT)
        waitingPanel.visibility = View.VISIBLE
        waitingPanel.alpha = 1f
    }

    private fun layoutSurface() {
        if (videoWidth <= 0 || videoHeight <= 0) return
        val rect = surfaceRect()
        val params = surfaceView.layoutParams as? FrameLayout.LayoutParams ?: return
        if (params.width == rect.width() && params.height == rect.height() && params.gravity == Gravity.CENTER) {
            return
        }
        params.width = rect.width()
        params.height = rect.height()
        params.gravity = Gravity.CENTER
        surfaceView.layoutParams = params
    }

    private fun surfaceRect(): android.graphics.Rect {
        val availableW = root.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val availableH = root.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        if (videoWidth <= 0 || videoHeight <= 0) return android.graphics.Rect(0, 0, availableW, availableH)

        val targetRatio = videoWidth.toFloat() / videoHeight.toFloat()
        val screenRatio = availableW.toFloat() / availableH.toFloat()

        return if (screenRatio > targetRatio) {
            val w = (availableH * targetRatio).toInt()
            val left = (availableW - w) / 2
            android.graphics.Rect(left, 0, left + w, availableH)
        } else {
            val h = (availableW / targetRatio).toInt()
            val top = (availableH - h) / 2
            android.graphics.Rect(0, top, availableW, top + h)
        }
    }

    private fun layoutChrome() {
        if (root.width == 0 || root.height == 0) return
        layoutSurface()
        val targetW = minOf(root.width - dp(24), dp(430))
        val barParams = controlBar.layoutParams as? FrameLayout.LayoutParams ?: return
        if (barParams.width != targetW) {
            barParams.width = targetW
            controlBar.layoutParams = barParams
        }
    }

    private fun promptManualIp() {
        val current = currentHost
            ?: CarLifeDiscovery.getWifiGatewayIp(this)
            ?: (if (CarLifeDiscovery.isEmulator()) "10.0.2.2" else "192.168.43.1")
        val input = EditText(this).apply {
            setText(current)
            setSelection(text.length)
            setTextColor(INK)
            setSingleLine(true)
            hint = "192.168.43.1 / 10.0.2.2"
        }
        com.shilapi.xcertplay.settings.SettingsTheme.resolveForApp(this).alertDialogBuilder(this)
            .setTitle(R.string.carlife_wireless_ip_dialog_title)
            .setMessage(R.string.carlife_wireless_ip_dialog_message)
            .setView(input)
            .setPositiveButton(R.string.carlife_connect) { _, _ ->
                val host = input.text.toString().trim()
                if (host.isNotEmpty()) {
                    getSharedPreferences("carlife", Context.MODE_PRIVATE)
                        .edit()
                        .putString("manual_host", host)
                        .apply()
                    stopSession()
                    startFrom(intentForWireless(this, host).apply {
                        putExtra(EXTRA_PROFILE, requestedProfile.id)
                        putExtra(EXTRA_INDEPENDENT_AUDIO, independentTcpAudio)
                    })
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun buildWaitingPanel(): View {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(BACKGROUND)
        }
        waitingDot = View(this).apply { background = circle(16f, ACCENT) }
        panel.addView(waitingDot, LinearLayout.LayoutParams(dp(32), dp(32)).apply { bottomMargin = dp(20) })

        waitingTitle = TextView(this).apply {
            text = getString(R.string.carlife_waiting_title)
            setTextColor(INK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER
        }
        panel.addView(waitingTitle, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        waitingStatus = TextView(this).apply {
            text = getString(R.string.carlife_waiting_status)
            setTextColor(MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            gravity = Gravity.CENTER
        }
        panel.addView(waitingStatus, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(8)
        })

        waitingDetail = TextView(this).apply {
            text = getString(R.string.carlife_desktop_hint)
            setTextColor(FAINT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
            setPadding(dp(24), 0, dp(24), 0)
        }
        panel.addView(waitingDetail, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(16)
        })

        // Action buttons split cleanly into 2 centered rows so 800x480 screens never clip horizontally.
        val buttonRow1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        buttonRow1.addView(capsuleButton(getString(R.string.carlife_retry), quiet = true) {
            stopSession()
            startFrom(intent)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)).apply {
            rightMargin = dp(10)
        })
        buttonRow1.addView(capsuleButton(getString(R.string.carlife_wireless_manual_ip), quiet = true) {
            promptManualIp()
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)).apply {
            rightMargin = dp(10)
        })
        buttonRow1.addView(capsuleButton("浏览器投屏", quiet = true) {
            startActivity(com.shilapi.xcertplay.browsercast.BrowserCastActivity.intent(this))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)))

        val buttonRow2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        buttonRow2.addView(capsuleButton("诊断日志", quiet = true) {
            showLiveLogDialog()
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)).apply {
            rightMargin = dp(10)
        })
        buttonRow2.addView(capsuleButton(getString(R.string.aa_desktop_leave), quiet = true) {
            finish()
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)))

        panel.addView(buttonRow1, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(24)
        })
        panel.addView(buttonRow2, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(10)
        })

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
            text = "Baidu CarLife"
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
                log("user tapped refresh video")
                carLifeSession?.requestVideoReset()
                showControlBar(temporarily = true)
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)).apply {
                rightMargin = dp(8)
            },
        )
        bar.addView(
            capsuleButton("浏览器投屏", quiet = true, compact = true) {
                startActivity(com.shilapi.xcertplay.browsercast.BrowserCastActivity.intent(this))
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)).apply {
                rightMargin = dp(8)
            },
        )
        bar.addView(
            capsuleButton(if (independentTcpAudio) "独立音频:开" else "独立音频:关", quiet = true, compact = true) {
                val nextAudio = !independentTcpAudio
                val nextIntent = Intent(this, CarLifeActivity::class.java).apply {
                    putExtra(EXTRA_MODE, intent?.getStringExtra(EXTRA_MODE) ?: MODE_WIRELESS)
                    putExtra(EXTRA_PROFILE, requestedProfile.id)
                    putExtra(EXTRA_INDEPENDENT_AUDIO, nextAudio)
                    currentHost?.let { putExtra(EXTRA_HOST, it) }
                }
                stopSession()
                projected = false
                showWaiting(getString(R.string.carlife_reconnecting))
                startFrom(nextIntent)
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
        val lines = com.shilapi.xcertplay.AapDiagnostics.snapshot().takeLast(45)
        val body = if (lines.isEmpty()) "暂无 CarLife 诊断日志" else lines.joinToString("\n")
        com.shilapi.xcertplay.settings.SettingsTheme.resolveForApp(this).alertDialogBuilder(this)
            .setTitle("CarLife 实时日志")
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
        android.util.Log.d("CarLifeActivity", message)
        com.shilapi.xcertplay.AapDiagnostics.log("carlife", message)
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
        const val EXTRA_HOST = "host"
        const val EXTRA_PORT = "port"
        const val EXTRA_USB_DEVICE_ID = "usb_device_id"
        const val EXTRA_MODE = "mode"
        const val EXTRA_PROFILE = "profile"
        const val EXTRA_INDEPENDENT_AUDIO = "independent_audio"

        const val MODE_WIRELESS = "wireless"
        const val MODE_LOCAL_LOOPBACK = "local_loopback"
        const val MODE_ADB = "adb"
        const val MODE_USB = "usb"

        const val DEFAULT_PORT = 5555
        private const val LOCAL_LOOPBACK_WAIT_MS = 60_000L

        private val BACKGROUND = Color.rgb(8, 12, 19)
        private val INK = Color.rgb(241, 245, 252)
        private val MUTED = Color.rgb(168, 182, 202)
        private val FAINT = Color.rgb(122, 137, 158)
        private val ACCENT = Color.rgb(166, 200, 255)
        private val WARN = Color.rgb(255, 176, 120)
        private val CAPSULE = Color.argb(232, 14, 21, 32)
        private val CAPSULE_STROKE = Color.argb(46, 190, 210, 240)
        private val QUIET = Color.argb(28, 255, 255, 255)

        fun intentForLocalLoopback(
            context: Context,
            independentAudio: Boolean = false,
        ): Intent = Intent(context, CarLifeActivity::class.java).apply {
            putExtra(EXTRA_MODE, MODE_LOCAL_LOOPBACK)
            putExtra(EXTRA_HOST, "127.0.0.1")
            putExtra(EXTRA_PROFILE, CarLifeProfile.STANDARD_CARLIFE.id)
            putExtra(EXTRA_INDEPENDENT_AUDIO, independentAudio)
        }

        fun intentForWireless(context: Context, host: String? = null): Intent =
            Intent(context, CarLifeActivity::class.java).apply {
                putExtra(EXTRA_MODE, MODE_WIRELESS)
                putExtra(EXTRA_PROFILE, CarLifeProfile.STANDARD_CARLIFE.id)
                if (!host.isNullOrBlank()) putExtra(EXTRA_HOST, host)
            }

        fun intentForSamsungWireless(
            context: Context,
            host: String? = null,
            independentAudio: Boolean? = null,
        ): Intent = Intent(context, CarLifeActivity::class.java).apply {
            putExtra(EXTRA_MODE, MODE_WIRELESS)
            putExtra(EXTRA_PROFILE, CarLifeProfile.SAMSUNG_CARLINK.id)
            if (independentAudio != null) putExtra(EXTRA_INDEPENDENT_AUDIO, independentAudio)
            if (!host.isNullOrBlank()) putExtra(EXTRA_HOST, host)
        }

        fun intentForSamsungUsb(context: Context, deviceId: Int = -1): Intent =
            Intent(context, CarLifeActivity::class.java).apply {
                if (deviceId >= 0) putExtra(EXTRA_USB_DEVICE_ID, deviceId)
                putExtra(EXTRA_MODE, MODE_USB)
                putExtra(EXTRA_PROFILE, CarLifeProfile.SAMSUNG_CARLINK.id)
                putExtra(EXTRA_INDEPENDENT_AUDIO, true)
            }

        fun intentForTcp(context: Context, host: String = "127.0.0.1", port: Int = DEFAULT_PORT): Intent =
            Intent(context, CarLifeActivity::class.java).apply {
                putExtra(EXTRA_HOST, host)
                putExtra(EXTRA_PORT, port)
                putExtra(EXTRA_MODE, MODE_ADB)
            }

        fun intentForUsb(context: Context, deviceId: Int): Intent =
            Intent(context, CarLifeActivity::class.java).apply {
                putExtra(EXTRA_USB_DEVICE_ID, deviceId)
                putExtra(EXTRA_MODE, MODE_USB)
            }
    }
}
