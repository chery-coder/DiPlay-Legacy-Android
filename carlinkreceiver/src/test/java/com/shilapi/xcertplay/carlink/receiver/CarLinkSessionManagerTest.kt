package com.shilapi.xcertplay.carlink.receiver

import com.shilapi.xcertplay.carlink.contract.CarLinkAudioChannel
import com.shilapi.xcertplay.carlink.contract.CarLinkCallback
import com.shilapi.xcertplay.carlink.contract.CarLinkCanvasSize
import com.shilapi.xcertplay.carlink.contract.CarLinkConfig
import com.shilapi.xcertplay.carlink.contract.CarLinkKeyAction
import com.shilapi.xcertplay.carlink.contract.CarLinkKeyCode
import com.shilapi.xcertplay.carlink.contract.CarLinkState
import com.shilapi.xcertplay.carlink.contract.CarLinkTouchAction
import com.shilapi.xcertplay.carlink.contract.CarLinkTouchEvent
import com.shilapi.xcertplay.carlink.contract.CarLinkTouchPointer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarLinkSessionManagerTest {

    private class FakeBridge : CarLinkSdkBridge {
        val calls = mutableListOf<String>()
        val uibcPackets = mutableListOf<ByteArray>()
        var lastConfig: CarLinkConfig? = null
        var listener: CarLinkSdkBridge.Listener? = null

        override fun initialize(config: CarLinkConfig, listener: CarLinkSdkBridge.Listener): Boolean {
            this.lastConfig = config
            this.listener = listener
            calls.add("init:${config.canvas.width}x${config.canvas.height}:hotspot=${config.advertiseCarHotspot}")
            return true
        }

        override fun startAdvertising(deviceName: String, pinCode: String): Boolean {
            calls.add("startAdv:$deviceName:$pinCode")
            return true
        }

        override fun stopAdvertising() {
            calls.add("stopAdv")
        }

        override fun attachSurface(surface: Any, width: Int, height: Int) {
            calls.add("attachSurface:$surface:${width}x$height")
        }

        override fun stopRendering() {
            calls.add("stopRendering")
        }

        override fun detachSurface() {
            calls.add("detachSurface")
        }

        override fun sendUibcTouch(event: CarLinkTouchEvent, encodedPacket: ByteArray): Boolean {
            uibcPackets.add(encodedPacket)
            calls.add("uibc:${event.action}:${event.pointers.size}")
            return true
        }

        override fun sendKeyEvent(keyCode: Int, action: Int): Boolean {
            calls.add("key:$keyCode:$action")
            return true
        }

        override fun setAudioDucking(duck: Boolean) {
            calls.add("duck:$duck")
        }

        override fun setAudioMuted(mute: Boolean) {
            calls.add("mute:$mute")
        }

        override fun release() {
            calls.add("release")
        }
    }

    private class RecordingCallback : CarLinkCallback {
        val states = mutableListOf<CarLinkState>()
        val pins = mutableListOf<String?>()
        val retries = mutableListOf<Triple<Int, Int, Long>>()
        val errors = mutableListOf<Triple<Int, String, Boolean>>()
        val videoSizes = mutableListOf<Pair<Int, Int>>()
        var firstFrameCount = 0

        override fun onStateChanged(state: CarLinkState, detail: String?) {
            states.add(state)
        }

        override fun onPairingCodeChanged(pinCode: String?, deviceName: String) {
            pins.add(pinCode)
        }

        override fun onVideoSizeChanged(width: Int, height: Int) {
            videoSizes.add(width to height)
        }

        override fun onFirstFrameRendered() {
            firstFrameCount += 1
        }

        override fun onRetryScheduled(errorCode: Int, attempt: Int, delayMs: Long) {
            retries.add(Triple(errorCode, attempt, delayMs))
        }

        override fun onError(errorCode: Int, message: String, recoverable: Boolean) {
            errors.add(Triple(errorCode, message, recoverable))
        }

        override fun onLog(message: String) = Unit
    }

    private fun availableChecker() = CarLinkAvailabilityChecker(
        abiProvider = { arrayOf("arm64-v8a") },
        sdkClassProbe = { it == "com.iccoa.carlink.CarLinkManager" },
    )

    @Test
    fun refusesStartCleanlyWhen32BitOrSdkMissing() {
        val checker = CarLinkAvailabilityChecker(
            abiProvider = { emptyArray() },
            sdkClassProbe = { false },
        )
        val callback = RecordingCallback()
        val manager = CarLinkSessionManager(
            availabilityChecker = checker,
            scheduler = FakeCarLinkScheduler(),
        )

        assertFalse(manager.start(CarLinkConfig(), callback))
        assertEquals(CarLinkState.ERROR, manager.state)
        assertEquals(1, callback.errors.size)
        assertFalse(callback.errors.first().third)
    }

    @Test
    fun watchdogCyclesAdvertisingAndStopsDuringConnectingAndProjecting() {
        val scheduler = FakeCarLinkScheduler()
        val bridge = FakeBridge()
        val callback = RecordingCallback()
        val manager = CarLinkSessionManager(
            availabilityChecker = availableChecker(),
            bridgeFactory = { bridge },
            scheduler = scheduler,
            pinGenerator = { "123456" },
        )

        assertTrue(manager.start(CarLinkConfig(deviceName = "DiPlay-Test"), callback))
        assertEquals(CarLinkState.ADVERTISING, manager.state)
        assertEquals("123456", manager.currentPinCode)
        assertEquals(false, bridge.lastConfig?.advertiseCarHotspot)

        // 30s elapsed while unconnected -> stopAdv then startAdv.
        scheduler.advanceBy(30_000L)
        assertEquals(
            listOf("init:1280x720:hotspot=false", "startAdv:DiPlay-Test:123456", "stopAdv", "startAdv:DiPlay-Test:123456"),
            bridge.calls,
        )

        // Phone begins connecting -> watchdog must not fire anymore.
        bridge.listener?.onNativeStateChanged(CarLinkSdkBridge.NATIVE_STATE_CONNECTING, "p2p")
        assertEquals(CarLinkState.CONNECTING, manager.state)
        val countBefore = bridge.calls.size
        scheduler.advanceBy(90_000L)
        assertEquals(countBefore, bridge.calls.size)

        // First frame -> PROJECTING, UIBC multi-touch works.
        bridge.listener?.onFirstFrameRendered()
        assertEquals(CarLinkState.PROJECTING, manager.state)
        assertEquals(1, callback.firstFrameCount)

        val pinch = CarLinkTouchEvent(
            action = CarLinkTouchAction.MOVE,
            actionIndex = 1,
            pointers = listOf(
                CarLinkTouchPointer(0, 200, 200),
                CarLinkTouchPointer(1, 600, 400),
            ),
            eventTimeMs = 100L,
        )
        assertTrue(manager.sendTouchEvent(pinch))
        assertEquals(1, bridge.uibcPackets.size)
        assertEquals(pinch, CarLinkUibcCodec.decode(bridge.uibcPackets.first()))
    }

    @Test
    fun appliesExponentialBackoffFor10003_10006_10008() {
        val scheduler = FakeCarLinkScheduler()
        val bridge = FakeBridge()
        val callback = RecordingCallback()
        val manager = CarLinkSessionManager(
            availabilityChecker = availableChecker(),
            bridgeFactory = { bridge },
            scheduler = scheduler,
            pinGenerator = { "654321" },
        )

        assertTrue(manager.start(CarLinkConfig(), callback))

        bridge.listener?.onNativeError(10003, "p2p busy")
        scheduler.advanceBy(1_200L)
        bridge.listener?.onNativeError(10006, "handshake timeout")
        scheduler.advanceBy(2_400L)
        bridge.listener?.onNativeError(10008, "channel reset")
        scheduler.advanceBy(4_800L)
        bridge.listener?.onNativeError(10003, "p2p busy again")
        scheduler.advanceBy(8_000L)

        assertEquals(
            listOf(
                Triple(10003, 1, 1_200L),
                Triple(10006, 2, 2_400L),
                Triple(10008, 3, 4_800L),
                Triple(10003, 4, 8_000L),
            ),
            callback.retries,
        )
        assertEquals(CarLinkState.ADVERTISING, manager.state)
    }

    @Test
    fun safeSurfaceSwitchStopsRenderingBeforeDetachAndCanvasResizeReinitializes() {
        val scheduler = FakeCarLinkScheduler()
        val bridge = FakeBridge()
        val callback = RecordingCallback()
        val manager = CarLinkSessionManager(
            availabilityChecker = availableChecker(),
            bridgeFactory = { bridge },
            scheduler = scheduler,
            pinGenerator = { "112233" },
        )

        assertTrue(manager.start(CarLinkConfig(canvas = CarLinkCanvasSize(1280, 720)), callback))
        manager.attachSurface("surfaceA", 1280, 720)
        bridge.calls.clear()

        // Switching to surfaceB must stopRendering -> detachSurface -> attachSurface(surfaceB).
        manager.attachSurface("surfaceB", 1280, 720)
        assertEquals(
            listOf("stopRendering", "detachSurface", "attachSurface:surfaceB:1280x720"),
            bridge.calls,
        )

        // Canvas rotation to portrait (720x1280) triggers safe stopRendering -> detach -> re-init -> attach.
        bridge.calls.clear()
        manager.onCanvasResized(720, 1280, 240)
        assertTrue(bridge.calls.indexOf("stopRendering") < bridge.calls.indexOf("detachSurface"))
        assertTrue(bridge.calls.contains("init:720x1280:hotspot=false"))
        assertTrue(bridge.calls.contains("attachSurface:surfaceB:720x1280"))
        assertEquals(listOf(720 to 1280), callback.videoSizes)
    }

    @Test
    fun dispatchesSteeringKeysAndCoordinatesLazyAudioFocusAndDisconnectReset() {
        val scheduler = FakeCarLinkScheduler()
        val bridge = FakeBridge()
        val callback = RecordingCallback()
        var focusRequested = 0
        var focusAbandoned = 0
        val manager = CarLinkSessionManager(
            availabilityChecker = availableChecker(),
            bridgeFactory = { bridge },
            scheduler = scheduler,
            pinGenerator = { "778899" },
            requestSystemAudioFocus = {
                focusRequested += 1
                true
            },
            abandonSystemAudioFocus = { focusAbandoned += 1 },
        )

        assertTrue(manager.start(CarLinkConfig(), callback))

        // Keys are ignored while merely advertising.
        assertFalse(manager.sendKeyCode(CarLinkKeyCode.MEDIA_NEXT, CarLinkKeyAction.DOWN))

        // Enter projecting state -> keys and lazy audio focus work.
        bridge.listener?.onFirstFrameRendered()
        assertEquals(CarLinkState.PROJECTING, manager.state)
        assertEquals(0, focusRequested)

        assertTrue(manager.sendKeyCode(CarLinkKeyCode.VOICE_ASSIST, CarLinkKeyAction.DOWN))
        assertTrue(bridge.calls.contains("key:${CarLinkKeyCode.VOICE_ASSIST.iccoaCode}:0"))

        bridge.listener?.onAudioChannelChanged(CarLinkAudioChannel.MEDIA, true)
        assertEquals(1, focusRequested)
        assertTrue(manager.audioState().focusHeld)

        manager.setAudioDucking(true)
        manager.setAudioMuted(true)
        assertTrue(bridge.calls.contains("duck:true"))
        assertTrue(bridge.calls.contains("mute:true"))

        // Disconnect resets audio focus and returns to advertising.
        bridge.listener?.onNativeStateChanged(CarLinkSdkBridge.NATIVE_STATE_DISCONNECTED, "peer left")
        assertEquals(1, focusAbandoned)
        assertFalse(manager.audioState().focusHeld)
        assertEquals(CarLinkState.ADVERTISING, manager.state)
    }
}
