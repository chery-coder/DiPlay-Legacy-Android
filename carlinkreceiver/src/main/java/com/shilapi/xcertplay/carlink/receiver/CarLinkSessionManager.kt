/*
 * Copyright (C) 2026 DiPlay Contributors
 *
 * This file is part of DiPlay's ICCOA CarLink receiver module (:carlinkreceiver),
 * licensed under the GNU Affero General Public License v3.0 (AGPL-3.0).
 * Informed by PiggyBackBayonet/MiAuto and guo-zhc/MiAuto (AGPL-3.0).
 */
package com.shilapi.xcertplay.carlink.receiver

import com.shilapi.xcertplay.carlink.contract.CarLinkAudioChannel
import com.shilapi.xcertplay.carlink.contract.CarLinkAudioState
import com.shilapi.xcertplay.carlink.contract.CarLinkAvailability
import com.shilapi.xcertplay.carlink.contract.CarLinkCallback
import com.shilapi.xcertplay.carlink.contract.CarLinkCanvasSize
import com.shilapi.xcertplay.carlink.contract.CarLinkConfig
import com.shilapi.xcertplay.carlink.contract.CarLinkEngine
import com.shilapi.xcertplay.carlink.contract.CarLinkKeyAction
import com.shilapi.xcertplay.carlink.contract.CarLinkKeyCode
import com.shilapi.xcertplay.carlink.contract.CarLinkState
import com.shilapi.xcertplay.carlink.contract.CarLinkTouchEvent
import java.security.SecureRandom

/**
 * Core ICCOA CarLink session orchestrator implementing [CarLinkEngine].
 *
 * Responsibilities:
 *  1. Runtime ABI (`arm64-v8a`) and SDK availability guard via [CarLinkAvailabilityChecker].
 *  2. 30-second unconnected BLE re-broadcast watchdog (`stopAdvertising -> startAdvertising`)
 *     that immediately suspends during [CarLinkState.CONNECTING] and [CarLinkState.PROJECTING].
 *  3. Exponential backoff (`1.2s -> 2.4s -> 4.8s -> 8s` cap) for consecutive wireless link
 *     failures (`10003`, `10006`, `10008`).
 *  4. Real canvas dimension measurement & landscape/portrait normalization with automatic
 *     re-initialization when the projection surface changes size or orientation.
 *  5. Safe Surface lifecycle: always stops rendering BEFORE detaching or switching Surfaces
 *     to prevent black-screen regressions on background/foreground transitions.
 *  6. UIBC multi-touch packet packing and forwarding.
 */
class CarLinkSessionManager(
    private val availabilityChecker: CarLinkAvailabilityChecker = CarLinkAvailabilityChecker(),
    private val bridgeFactory: (CarLinkAvailability) -> CarLinkSdkBridge = { availability ->
        ReflectiveCarLinkSdkBridge(entryClassName = availability.sdkEntryClass)
    },
    private val scheduler: CarLinkScheduler = ExecutorCarLinkScheduler(),
    private val retryBackoff: CarLinkRetryBackoff = CarLinkRetryBackoff(),
    private val pinGenerator: () -> String = DEFAULT_PIN_GENERATOR,
    private val requestSystemAudioFocus: () -> Boolean = { true },
    private val abandonSystemAudioFocus: () -> Unit = {},
) : CarLinkEngine {

    private val lock = Any()

    private val audioController = CarLinkAudioController(
        requestSystemFocus = requestSystemAudioFocus,
        abandonSystemFocus = abandonSystemAudioFocus,
        onDuckApplied = { duck -> bridge?.setAudioDucking(duck) },
        onMuteApplied = { mute -> bridge?.setAudioMuted(mute) },
    )

    @Volatile
    private var currentState: CarLinkState = CarLinkState.IDLE

    @Volatile
    private var pinCode: String? = null

    private var config: CarLinkConfig? = null
    private var callback: CarLinkCallback? = null
    private var bridge: CarLinkSdkBridge? = null
    private var watchdog: CarLinkBroadcastWatchdog? = null
    private var retryTask: CarLinkScheduler.Cancellable? = null

    private var currentCanvas: CarLinkCanvasSize? = null
    private var attachedSurface: Any? = null
    private var surfaceWidth: Int = 0
    private var surfaceHeight: Int = 0
    private var started: Boolean = false

    override val state: CarLinkState
        get() = currentState

    override val currentPinCode: String?
        get() = pinCode

    override fun checkAvailability(): CarLinkAvailability = availabilityChecker.check()

    override fun start(config: CarLinkConfig, callback: CarLinkCallback): Boolean {
        val availability = availabilityChecker.check()
        synchronized(lock) {
            this.callback = callback
            if (!availability.isAvailable) {
                log("CarLink unavailable: ${availability.unavailableReason} — ${availability.detail}")
                transitionToLocked(CarLinkState.ERROR, availability.detail)
                callback.onError(
                    errorCode = ERROR_UNAVAILABLE,
                    message = availability.detail,
                    recoverable = false,
                )
                return false
            }

            stopInternalLocked(notifyIdle = false)

            val normalizedCanvas = CarLinkCanvasNormalizer.normalize(
                rawWidth = config.canvas.width,
                rawHeight = config.canvas.height,
                densityDpi = config.canvas.densityDpi,
            )
            val normalizedConfig = config.copy(canvas = normalizedCanvas, advertiseCarHotspot = false)
            this.config = normalizedConfig
            this.currentCanvas = normalizedCanvas
            this.retryBackoff.reset()

            val sdkBridge = bridgeFactory(availability)
            this.bridge = sdkBridge

            val initialized = sdkBridge.initialize(normalizedConfig, bridgeListener)
            if (!initialized) {
                val msg = "ICCOA SDK initialization failed for ${availability.sdkEntryClass}"
                log(msg)
                transitionToLocked(CarLinkState.ERROR, msg)
                callback.onError(ERROR_SDK_INIT_FAILED, msg, recoverable = false)
                return false
            }

            this.watchdog = CarLinkBroadcastWatchdog(
                scheduler = scheduler,
                intervalMs = normalizedConfig.watchdogIntervalMs,
                stateProvider = { currentState },
                onRebroadcast = { performWatchdogRebroadcast() },
            )

            started = true
            startAdvertisingLocked(rotatePin = true)
            attachedSurface?.let { surface ->
                sdkBridge.attachSurface(surface, surfaceWidth, surfaceHeight)
            }
            return true
        }
    }

    override fun stop() {
        synchronized(lock) {
            stopInternalLocked(notifyIdle = true)
        }
    }

    override fun refreshPairingCode() {
        synchronized(lock) {
            if (!started) return
            if (currentState.isActiveSession) {
                log("Ignoring manual pairing refresh while session is active ($currentState)")
                return
            }
            retryTask?.cancel()
            retryTask = null
            retryBackoff.reset()
            bridge?.stopAdvertising()
            startAdvertisingLocked(rotatePin = true)
        }
    }

    override fun attachSurface(surface: Any, width: Int, height: Int) {
        synchronized(lock) {
            val previous = attachedSurface
            if (previous != null && previous !== surface) {
                log("Switching Surface safely: stopping rendering before detaching previous Surface")
                bridge?.stopRendering()
                bridge?.detachSurface()
            }
            attachedSurface = surface
            surfaceWidth = width
            surfaceHeight = height

            if (width > 0 && height > 0) {
                val density = currentCanvas?.densityDpi ?: CarLinkCanvasSize.DEFAULT_DENSITY_DPI
                handleCanvasResizeLocked(width, height, density, reattachAfterInit = false)
            }

            if (started) {
                bridge?.attachSurface(surface, surfaceWidth, surfaceHeight)
            }
        }
    }

    override fun detachSurface() {
        synchronized(lock) {
            if (attachedSurface == null) return
            log("Detaching Surface safely: stopRendering -> detachSurface")
            bridge?.stopRendering()
            bridge?.detachSurface()
            attachedSurface = null
            surfaceWidth = 0
            surfaceHeight = 0
        }
    }

    override fun onCanvasResized(width: Int, height: Int, densityDpi: Int) {
        synchronized(lock) {
            handleCanvasResizeLocked(width, height, densityDpi, reattachAfterInit = true)
        }
    }

    override fun sendTouchEvent(event: CarLinkTouchEvent): Boolean {
        val activeBridge = synchronized(lock) {
            if (!started || currentState != CarLinkState.PROJECTING) return false
            bridge
        } ?: return false

        val encoded = CarLinkUibcCodec.encode(event)
        return activeBridge.sendUibcTouch(event, encoded)
    }

    override fun sendKeyEvent(keyCode: Int, action: Int): Boolean {
        val activeBridge = synchronized(lock) {
            if (!started || !currentState.isActiveSession) return false
            bridge
        } ?: return false
        return activeBridge.sendKeyEvent(keyCode, action)
    }

    override fun sendKeyCode(code: CarLinkKeyCode, action: CarLinkKeyAction): Boolean {
        val sent = sendKeyEvent(code.iccoaCode, action.wireCode)
        if (sent) {
            log("Steering/vehicle key dispatched: $code ($action)")
        }
        return sent
    }

    override fun setAudioDucking(duck: Boolean) {
        audioController.setDucking(duck)
    }

    override fun setAudioMuted(mute: Boolean) {
        audioController.setMuted(mute)
    }

    fun audioState(): CarLinkAudioState = audioController.snapshot()

    private fun handleCanvasResizeLocked(
        width: Int,
        height: Int,
        densityDpi: Int,
        reattachAfterInit: Boolean,
    ) {
        if (width <= 0 || height <= 0) return
        val nextCanvas = CarLinkCanvasNormalizer.normalize(width, height, densityDpi)
        if (!CarLinkCanvasNormalizer.requiresReinit(currentCanvas, nextCanvas)) return

        val previous = currentCanvas
        currentCanvas = nextCanvas
        val activeConfig = config ?: return
        val updatedConfig = activeConfig.copy(canvas = nextCanvas, advertiseCarHotspot = false)
        config = updatedConfig

        if (!started) return
        val activeBridge = bridge ?: return

        log(
            "Canvas changed ${previous?.width}x${previous?.height}(${previous?.orientation}) -> " +
                "${nextCanvas.width}x${nextCanvas.height}(${nextCanvas.orientation}); re-initializing SDK safely",
        )
        if (attachedSurface != null) {
            activeBridge.stopRendering()
            activeBridge.detachSurface()
        }
        activeBridge.stopAdvertising()
        activeBridge.initialize(updatedConfig, bridgeListener)

        if (reattachAfterInit) {
            attachedSurface?.let { surface ->
                activeBridge.attachSurface(surface, nextCanvas.width, nextCanvas.height)
            }
        }
        if (!currentState.isActiveSession) {
            startAdvertisingLocked(rotatePin = false)
        }
        callback?.onVideoSizeChanged(nextCanvas.width, nextCanvas.height)
    }

    private fun startAdvertisingLocked(rotatePin: Boolean) {
        val activeConfig = config ?: return
        val activeBridge = bridge ?: return
        val nextPin = if (rotatePin || pinCode.isNullOrBlank()) pinGenerator() else pinCode!!
        pinCode = nextPin
        activeBridge.startAdvertising(activeConfig.deviceName, nextPin)
        transitionToLocked(CarLinkState.ADVERTISING, "BLE + Wi-Fi P2P advertising (${activeConfig.deviceName})")
        callback?.onPairingCodeChanged(nextPin, activeConfig.deviceName)
    }

    private fun performWatchdogRebroadcast() {
        synchronized(lock) {
            if (!started || !currentState.isAwaitingConnection) return
            val activeConfig = config ?: return
            val activeBridge = bridge ?: return
            val activePin = pinCode ?: pinGenerator().also { pinCode = it }
            log("30s watchdog: cycling BLE advertisement (stop -> start) to refresh phone pairing popup")
            activeBridge.stopAdvertising()
            activeBridge.startAdvertising(activeConfig.deviceName, activePin)
        }
    }

    private fun stopInternalLocked(notifyIdle: Boolean) {
        started = false
        retryTask?.cancel()
        retryTask = null
        watchdog?.stop()
        watchdog = null
        retryBackoff.reset()
        audioController.reset()

        bridge?.let { activeBridge ->
            if (attachedSurface != null) {
                activeBridge.stopRendering()
                activeBridge.detachSurface()
            }
            activeBridge.stopAdvertising()
            activeBridge.release()
        }
        bridge = null
        pinCode = null

        if (notifyIdle) {
            transitionToLocked(CarLinkState.IDLE, "Stopped")
        } else {
            currentState = CarLinkState.IDLE
        }
    }

    private fun transitionToLocked(next: CarLinkState, detail: String?) {
        currentState = next
        watchdog?.onStateChanged(next)
        if (next.isActiveSession) {
            retryTask?.cancel()
            retryTask = null
            retryBackoff.reset()
        }
        callback?.onStateChanged(next, detail)
    }

    private fun log(message: String) {
        callback?.onLog(message)
    }

    private val bridgeListener = object : CarLinkSdkBridge.Listener {
        override fun onPairingCodeGenerated(pinCode: String) {
            synchronized(lock) {
                if (!started) return
                this@CarLinkSessionManager.pinCode = pinCode
                val deviceName = config?.deviceName ?: CarLinkConfig.DEFAULT_DEVICE_NAME
                transitionToLocked(CarLinkState.PAIRING, "Pairing PIN ready")
                callback?.onPairingCodeChanged(pinCode, deviceName)
            }
        }

        override fun onNativeStateChanged(nativeStateCode: Int, detail: String?) {
            synchronized(lock) {
                if (!started) return
                val mapped = when (nativeStateCode) {
                    CarLinkSdkBridge.NATIVE_STATE_IDLE -> CarLinkState.IDLE
                    CarLinkSdkBridge.NATIVE_STATE_ADVERTISING -> CarLinkState.ADVERTISING
                    CarLinkSdkBridge.NATIVE_STATE_PAIRING -> CarLinkState.PAIRING
                    CarLinkSdkBridge.NATIVE_STATE_CONNECTING -> CarLinkState.CONNECTING
                    CarLinkSdkBridge.NATIVE_STATE_PROJECTING -> CarLinkState.PROJECTING
                    CarLinkSdkBridge.NATIVE_STATE_DISCONNECTED -> CarLinkState.ADVERTISING
                    else -> {
                        log("Ignoring unknown native state code: $nativeStateCode ($detail)")
                        return
                    }
                }
                log("Native state -> $mapped (code=$nativeStateCode, detail=$detail)")
                transitionToLocked(mapped, detail)
                if (nativeStateCode == CarLinkSdkBridge.NATIVE_STATE_DISCONNECTED) {
                    audioController.reset()
                    bridge?.stopRendering()
                    startAdvertisingLocked(rotatePin = false)
                }
            }
        }

        override fun onVideoSizeChanged(width: Int, height: Int) {
            synchronized(lock) {
                if (!started || width <= 0 || height <= 0) return
                callback?.onVideoSizeChanged(width, height)
            }
        }

        override fun onFirstFrameRendered() {
            synchronized(lock) {
                if (!started) return
                if (currentState != CarLinkState.PROJECTING) {
                    transitionToLocked(CarLinkState.PROJECTING, "First frame rendered")
                }
                callback?.onFirstFrameRendered()
            }
        }

        override fun onAudioChannelChanged(channel: CarLinkAudioChannel, active: Boolean) {
            synchronized(lock) {
                if (!started) return
                val snapshot = audioController.onChannelStateChanged(channel, active)
                log("Audio channel $channel active=$active (focusHeld=${snapshot.focusHeld}, activeChannels=${snapshot.activeChannels})")
                callback?.onAudioChannelStateChanged(channel, active)
            }
        }

        override fun onNativeError(errorCode: Int, message: String) {
            synchronized(lock) {
                if (!started) return
                val delayMs = retryBackoff.recordFailure(errorCode)
                if (delayMs != null) {
                    val attempt = retryBackoff.attemptCount()
                    log("Retryable wireless error $errorCode ($message); backing off ${delayMs}ms (attempt #$attempt)")
                    watchdog?.stop()
                    bridge?.stopRendering()
                    bridge?.stopAdvertising()
                    transitionToLocked(CarLinkState.ERROR, "Error $errorCode — retrying in ${delayMs}ms")
                    callback?.onRetryScheduled(errorCode, attempt, delayMs)
                    callback?.onError(errorCode, message, recoverable = true)

                    retryTask?.cancel()
                    retryTask = scheduler.schedule(delayMs) {
                        synchronized(lock) {
                            if (!started) return@synchronized
                            log("Executing backoff retry #$attempt after error $errorCode")
                            startAdvertisingLocked(rotatePin = false)
                        }
                    }
                } else {
                    log("Fatal CarLink error $errorCode: $message")
                    watchdog?.stop()
                    bridge?.stopRendering()
                    transitionToLocked(CarLinkState.ERROR, message)
                    callback?.onError(errorCode, message, recoverable = false)
                }
            }
        }

        override fun onLog(message: String) {
            callback?.onLog(message)
        }
    }

    companion object {
        const val ERROR_UNAVAILABLE = -1001
        const val ERROR_SDK_INIT_FAILED = -1002

        private val secureRandom = SecureRandom()

        val DEFAULT_PIN_GENERATOR: () -> String = {
            val number = secureRandom.nextInt(1_000_000)
            String.format(java.util.Locale.US, "%06d", number)
        }
    }
}
