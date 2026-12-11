package com.shilapi.xcertplay.browsercast

import android.content.Context
import com.shilapi.xcertplay.AapDiagnostics
import com.shilapi.xcertplay.DiPlayPreferences
import com.shilapi.xcertplay.carlife.CarLifeDiscovery
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicLong

/**
 * Target session that receives browser reverse-control touches/keys while its projection is active.
 */
interface BrowserCastTarget {
    val protocolId: String
    val protocolLabel: String
    val platform: BrowserCastPlatform
    val videoSupported: Boolean
    val audioAvailable: Boolean
    val hint: String get() = ""

    fun onTouch(event: BrowserCastTouchEvent)
    fun onKey(key: BrowserCastKey)
    fun onRequestKeyframe()
}

data class BrowserCastSnapshot(
    val running: Boolean,
    val port: Int,
    val urls: List<String>,
    val status: BrowserCastStatus,
    val videoFramesPublished: Long,
    val touchEventsReceived: Long,
    val keyEventsReceived: Long,
)

/**
 * Process-wide coordinator for LAN Browser Cast mode.
 *
 * Bridges any active phone-link stack (iOS CarPlay, Samsung CarLink, Baidu CarLife+, Android Auto,
 * Huawei HiCar, or ICCOA CarLink) to an embedded HTTP + WebSocket server so a head-unit browser on
 * the same LAN / hotspot can mirror the interface and send touch/key events back.
 */
object BrowserCastHub {

    interface StateListener {
        fun onSnapshotChanged(snapshot: BrowserCastSnapshot)
    }

    private val lock = Any()
    private var server: BrowserCastServer? = null
    @Volatile private var activeTarget: BrowserCastTarget? = null
    @Volatile private var audioForwardEnabled: Boolean = true
    @Volatile private var videoWidth: Int = 0
    @Volatile private var videoHeight: Int = 0
    @Volatile private var videoSupportedOverride: Boolean? = null
    @Volatile private var customHint: String? = null
    @Volatile private var lastAvccConfig: Triple<ByteArray, Int, Int>? = null
    @Volatile private var lastTouchNotifyMs: Long = 0L

    private val publishedFrames = AtomicLong(0L)
    private val receivedTouches = AtomicLong(0L)
    private val receivedKeys = AtomicLong(0L)
    private val listeners = CopyOnWriteArraySet<StateListener>()

    fun addListener(listener: StateListener) {
        listeners.add(listener)
        listener.onSnapshotChanged(snapshot())
    }

    fun removeListener(listener: StateListener) {
        listeners.remove(listener)
    }

    fun startServer(context: Context, port: Int = DiPlayPreferences.browserCastPort(context)): Int {
        val appContext = context.applicationContext
        audioForwardEnabled = DiPlayPreferences.browserCastAudioEnabled(appContext)
        val boundPort: Int
        synchronized(lock) {
            val existing = server
            if (existing != null && existing.isRunning()) {
                return existing.boundPort()
            }
            val srv = BrowserCastServer(
                requestedPort = port,
                listener = serverListener,
                log = { msg -> AapDiagnostics.log("browsercast", msg) },
            )
            boundPort = srv.start()
            server = srv
            DiPlayPreferences.saveBrowserCastPort(appContext, boundPort)
            srv.updateStatus(buildStatusLocked())
            lastAvccConfig?.let { (avcC, w, h) -> srv.publishAvccConfig(avcC, w, h) }
        }
        activeTarget?.let { runCatching { it.onRequestKeyframe() } }
        AapDiagnostics.log("browsercast", "started on port $boundPort")
        notifyListeners()
        return boundPort
    }

    fun stopServer() {
        synchronized(lock) {
            server?.stop()
            server = null
            publishedFrames.set(0L)
        }
        AapDiagnostics.log("browsercast", "stopped")
        notifyListeners()
    }

    fun isRunning(): Boolean = server?.isRunning() == true

    fun boundPort(context: Context? = null): Int =
        server?.boundPort() ?: context?.let { DiPlayPreferences.browserCastPort(it) } ?: BrowserCastProtocol.DEFAULT_PORT

    fun setAudioForwardEnabled(context: Context, enabled: Boolean) {
        audioForwardEnabled = enabled
        DiPlayPreferences.saveBrowserCastAudioEnabled(context.applicationContext, enabled)
        syncStatus()
    }

    fun isAudioForwardEnabled(): Boolean = audioForwardEnabled

    /** Enumerates reachable LAN URLs (`http://<ip>:<port>`) for the head-unit browser. */
    fun lanUrls(context: Context): List<String> {
        val port = boundPort(context)
        val ips = LinkedHashSet<String>()
        ips.addAll(CarLifeDiscovery.getLocalIpv4Addresses())
        if (ips.isEmpty()) {
            runCatching {
                val interfaces = NetworkInterface.getNetworkInterfaces()
                while (interfaces != null && interfaces.hasMoreElements()) {
                    val iface = interfaces.nextElement()
                    if (!iface.isUp || iface.isLoopback) continue
                    val addrs = iface.inetAddresses
                    while (addrs.hasMoreElements()) {
                        val addr = addrs.nextElement()
                        if (addr is Inet4Address && !addr.isLoopbackAddress) {
                            addr.hostAddress?.let { ips.add(it) }
                        }
                    }
                }
            }
        }
        if (ips.isEmpty()) {
            ips.add("192.168.43.1")
        }
        return ips.map { "http://$it:$port" }
    }

    fun registerTarget(target: BrowserCastTarget) {
        val changed: Boolean
        val overrideChanged: Boolean
        synchronized(lock) {
            changed = activeTarget !== target
            overrideChanged = videoSupportedOverride != null || customHint != null
            activeTarget = target
            videoSupportedOverride = null
            customHint = null
            if (changed) {
                videoWidth = 0
                videoHeight = 0
                lastAvccConfig = null
                server?.resetVideoStream()
            }
            if (changed || overrideChanged) {
                server?.updateStatus(buildStatusLocked())
            }
        }
        if (changed) {
            AapDiagnostics.log("browsercast", "target registered: ${target.protocolId} (${target.platform.id})")
        }
        if (changed || overrideChanged) {
            notifyListeners()
        }
    }

    fun unregisterTarget(target: BrowserCastTarget) {
        synchronized(lock) {
            if (activeTarget !== target) return
            activeTarget = null
            videoSupportedOverride = null
            customHint = null
            videoWidth = 0
            videoHeight = 0
            lastAvccConfig = null
            server?.resetVideoStream()
            server?.updateStatus(buildStatusLocked())
        }
        AapDiagnostics.log("browsercast", "target unregistered: ${target.protocolId}")
        notifyListeners()
    }

    fun updateVideoAvailability(target: BrowserCastTarget, supported: Boolean, hint: String) {
        synchronized(lock) {
            if (activeTarget !== target) return
            videoSupportedOverride = supported
            customHint = hint
            server?.updateStatus(buildStatusLocked())
        }
        notifyListeners()
    }

    fun publishAvccConfig(avcC: ByteArray, width: Int, height: Int) {
        if (width > 0 && height > 0) {
            videoWidth = width
            videoHeight = height
        }
        lastAvccConfig = Triple(avcC.copyOf(), width, height)
        val srv = server ?: return
        if (!srv.isRunning()) return
        srv.publishAvccConfig(avcC, width, height)
    }

    fun publishAnnexBFrame(annexB: ByteArray, width: Int, height: Int) {
        val srv = server ?: return
        if (!srv.isRunning()) return
        if (width > 0 && height > 0) {
            videoWidth = width
            videoHeight = height
        }
        srv.publishAnnexBFrame(annexB, width, height)
        publishedFrames.incrementAndGet()
    }

    fun publishPcmAudio(sampleRate: Int, channels: Int, pcm: ByteArray, offset: Int = 0, length: Int = pcm.size - offset) {
        if (!audioForwardEnabled) return
        val srv = server ?: return
        if (!srv.isRunning()) return
        srv.publishPcmAudio(sampleRate, channels, pcm, offset, length)
    }

    fun snapshot(context: Context? = null): BrowserCastSnapshot {
        val srv = server
        val port = srv?.boundPort() ?: context?.let { DiPlayPreferences.browserCastPort(it) } ?: BrowserCastProtocol.DEFAULT_PORT
        val urls = context?.let { lanUrls(it) } ?: emptyList()
        val status = synchronized(lock) { buildStatusLocked(port) }
        return BrowserCastSnapshot(
            running = srv?.isRunning() == true,
            port = port,
            urls = urls,
            status = status,
            videoFramesPublished = publishedFrames.get(),
            touchEventsReceived = receivedTouches.get(),
            keyEventsReceived = receivedKeys.get(),
        )
    }

    private fun syncStatus() {
        synchronized(lock) {
            server?.updateStatus(buildStatusLocked())
        }
        notifyListeners()
    }

    private fun buildStatusLocked(portOverride: Int? = null): BrowserCastStatus {
        val target = activeTarget
        val port = portOverride ?: server?.boundPort() ?: BrowserCastProtocol.DEFAULT_PORT
        val count = server?.clientCount() ?: 0
        if (target == null) {
            return BrowserCastStatus(
                active = false,
                protocolId = "idle",
                protocolLabel = "等待车联会话",
                platform = BrowserCastPlatform.IDLE,
                videoWidth = 0,
                videoHeight = 0,
                codec = "",
                videoSupported = true,
                audioAvailable = audioForwardEnabled,
                clientCount = count,
                port = port,
                hint = "请在 DiPlay 中启动 CarPlay、三星车联、CarLife+、Android Auto 或 HiCar",
            )
        }
        return BrowserCastStatus(
            active = true,
            protocolId = target.protocolId,
            protocolLabel = target.protocolLabel,
            platform = target.platform,
            videoWidth = videoWidth,
            videoHeight = videoHeight,
            codec = "",
            videoSupported = videoSupportedOverride ?: target.videoSupported,
            audioAvailable = audioForwardEnabled && target.audioAvailable,
            clientCount = count,
            port = port,
            hint = customHint ?: target.hint,
        )
    }

    private fun notifyListeners() {
        val snap = snapshot()
        for (l in listeners) {
            runCatching { l.onSnapshotChanged(snap) }
        }
    }

    private val serverListener = object : BrowserCastServer.Listener {
        override fun onClientCountChanged(count: Int) {
            syncStatus()
        }

        override fun onTouchCommand(event: BrowserCastTouchEvent) {
            val target = activeTarget ?: return
            receivedTouches.incrementAndGet()
            runCatching { target.onTouch(event) }
            val now = System.currentTimeMillis()
            if (event.action != BrowserCastTouchAction.MOVE || now - lastTouchNotifyMs >= 400L) {
                lastTouchNotifyMs = now
                notifyListeners()
            }
        }

        override fun onKeyCommand(key: BrowserCastKey) {
            val target = activeTarget ?: return
            receivedKeys.incrementAndGet()
            runCatching { target.onKey(key) }
            notifyListeners()
        }

        override fun onRequestKeyframe() {
            val target = activeTarget ?: return
            runCatching { target.onRequestKeyframe() }
        }
    }
}
