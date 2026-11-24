/*
 * Copyright (C) 2026 DiPlay Contributors
 *
 * This file is part of DiPlay's ICCOA CarLink receiver module (:carlinkreceiver),
 * licensed under the GNU Affero General Public License v3.0 (AGPL-3.0).
 * Informed by PiggyBackBayonet/MiAuto (AGPL-3.0).
 */
package com.shilapi.xcertplay.carlink.receiver

import android.content.Context
import android.view.Surface
import com.shilapi.xcertplay.carlink.contract.CarLinkAudioChannel
import com.shilapi.xcertplay.carlink.contract.CarLinkConfig
import com.shilapi.xcertplay.carlink.contract.CarLinkTouchEvent

/**
 * Low-level bridge between [CarLinkSessionManager] and the externally injected ICCOA SDK
 * (`icar-sdk.dex` + `arm64-v8a` `.so` libraries).
 *
 * Isolating SDK interaction behind this interface keeps `:carlinkreceiver` 100% buildable without
 * any proprietary binaries and enables full JVM unit testing of the state machine, watchdog,
 * backoff, canvas resize, and surface lifecycle.
 */
interface CarLinkSdkBridge {

    interface Listener {
        fun onPairingCodeGenerated(pinCode: String)
        fun onNativeStateChanged(nativeStateCode: Int, detail: String?)
        fun onVideoSizeChanged(width: Int, height: Int)
        fun onFirstFrameRendered()
        fun onAudioChannelChanged(channel: CarLinkAudioChannel, active: Boolean) {}
        fun onNativeError(errorCode: Int, message: String)
        fun onLog(message: String)
    }

    /** Initializes the underlying SDK with [config] (hotspot capability explicitly disabled). */
    fun initialize(config: CarLinkConfig, listener: Listener): Boolean

    /** Starts BLE discovery advertisement + Wi-Fi P2P listener. */
    fun startAdvertising(deviceName: String, pinCode: String): Boolean

    /** Stops BLE discovery advertisement cleanly without tearing down SDK state. */
    fun stopAdvertising()

    /** Attaches a valid rendering surface (validated as [Surface] on Android). */
    fun attachSurface(surface: Any, width: Int, height: Int)

    /** Stops video rendering output BEFORE detaching or replacing a Surface (prevents black screen). */
    fun stopRendering()

    /** Detaches the currently bound Surface after rendering has been stopped. */
    fun detachSurface()

    /** Sends an encoded UIBC multi-touch packet to the connected phone. */
    fun sendUibcTouch(event: CarLinkTouchEvent, encodedPacket: ByteArray): Boolean

    /** Sends a vehicle steering-wheel or navigation key event to the connected phone. */
    fun sendKeyEvent(keyCode: Int, action: Int): Boolean

    /** Applies head-unit audio focus ducking (e.g., OEM radar/navigation prompt) to SDK audio. */
    fun setAudioDucking(duck: Boolean) {}

    /** Applies head-unit audio focus muting to SDK audio output. */
    fun setAudioMuted(mute: Boolean) {}

    /** Releases all SDK resources. */
    fun release()

    companion object {
        // Canonical native state codes mapped by the bridge (never conflated with parameter codes).
        const val NATIVE_STATE_IDLE = 0
        const val NATIVE_STATE_ADVERTISING = 1
        const val NATIVE_STATE_PAIRING = 2
        const val NATIVE_STATE_CONNECTING = 3
        const val NATIVE_STATE_PROJECTING = 4
        const val NATIVE_STATE_DISCONNECTED = 5
    }
}

/**
 * Reflection-backed bridge for externally injected `icar-sdk.dex`.
 *
 * When `icar-sdk.dex` is absent, initialization gracefully returns `false` with a clear log
 * message and never throws `ClassNotFoundException` or `NoClassDefFoundError`.
 */
class ReflectiveCarLinkSdkBridge(
    private val context: Context? = null,
    private val entryClassName: String? = null,
) : CarLinkSdkBridge {

    private var sdkInstance: Any? = null
    private var sdkClass: Class<*>? = null
    private var listener: CarLinkSdkBridge.Listener? = null

    override fun initialize(config: CarLinkConfig, listener: CarLinkSdkBridge.Listener): Boolean {
        this.listener = listener
        val targetClassName = entryClassName
            ?: CarLinkAvailabilityChecker.DEFAULT_SDK_ENTRY_CLASSES.firstOrNull { candidate ->
                CarLinkAvailabilityChecker.DEFAULT_CLASS_PROBE(candidate)
            }

        if (targetClassName == null) {
            listener.onLog("ReflectiveCarLinkSdkBridge: icar-sdk.dex not injected; staying in standby")
            return false
        }

        return runCatching {
            val clazz = Class.forName(targetClassName)
            sdkClass = clazz
            sdkInstance = instantiateSdk(clazz, context)
            listener.onLog(
                "ReflectiveCarLinkSdkBridge: initialized $targetClassName " +
                    "(canvas=${config.canvas.width}x${config.canvas.height}, hotspot=false)",
            )
            invokeOptional(
                "configure",
                arrayOf(Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!, Boolean::class.javaPrimitiveType!!),
                arrayOf(config.canvas.width, config.canvas.height, config.fps, false),
            )
            true
        }.getOrElse { error ->
            listener.onLog("ReflectiveCarLinkSdkBridge: failed to initialize $targetClassName: ${error.message}")
            false
        }
    }

    override fun startAdvertising(deviceName: String, pinCode: String): Boolean {
        listener?.onLog("ReflectiveCarLinkSdkBridge: startAdvertising(device=$deviceName, ble+p2p)")
        invokeOptional("startAdvertising", arrayOf(String::class.java, String::class.java), arrayOf(deviceName, pinCode))
        return sdkInstance != null
    }

    override fun stopAdvertising() {
        listener?.onLog("ReflectiveCarLinkSdkBridge: stopAdvertising()")
        invokeOptional("stopAdvertising", emptyArray(), emptyArray())
    }

    override fun attachSurface(surface: Any, width: Int, height: Int) {
        val androidSurface = surface as? Surface
        if (androidSurface == null) {
            listener?.onLog("ReflectiveCarLinkSdkBridge: ignoring non-Surface handle")
            return
        }
        invokeOptional(
            "setSurface",
            arrayOf(Surface::class.java, Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!),
            arrayOf(androidSurface, width, height),
        )
    }

    override fun stopRendering() {
        invokeOptional("stopRendering", emptyArray(), emptyArray())
    }

    override fun detachSurface() {
        invokeOptional("detachSurface", emptyArray(), emptyArray())
    }

    override fun sendUibcTouch(event: CarLinkTouchEvent, encodedPacket: ByteArray): Boolean {
        if (sdkInstance == null) return false
        return invokeOptional(
            "sendUibcTouch",
            arrayOf(ByteArray::class.java),
            arrayOf(encodedPacket),
        )
    }

    override fun sendKeyEvent(keyCode: Int, action: Int): Boolean {
        if (sdkInstance == null) return false
        return invokeOptional(
            "sendKeyEvent",
            arrayOf(Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!),
            arrayOf(keyCode, action),
        )
    }

    override fun setAudioDucking(duck: Boolean) {
        if (sdkInstance == null) return
        invokeOptional("setAudioDucking", arrayOf(Boolean::class.javaPrimitiveType!!), arrayOf(duck))
    }

    override fun setAudioMuted(mute: Boolean) {
        if (sdkInstance == null) return
        invokeOptional("setAudioMuted", arrayOf(Boolean::class.javaPrimitiveType!!), arrayOf(mute))
    }

    /**
     * Dispatches a native SDK status callback while keeping [statusCode] strictly separated from
     * [parameter] (avoiding the MiAuto 0.1.1 bug that misread parameter values as state codes).
     */
    fun dispatchNativeStatus(statusCode: Int, parameter: Int, detail: String? = null) {
        val activeListener = listener ?: return
        if (statusCode in CarLinkRetryBackoff.DEFAULT_RETRYABLE_ERROR_CODES) {
            activeListener.onNativeError(statusCode, detail ?: "ICCOA wireless error $statusCode (param=$parameter)")
            return
        }
        activeListener.onNativeStateChanged(statusCode, detail ?: "param=$parameter")
    }

    override fun release() {
        invokeOptional("release", emptyArray(), emptyArray())
        sdkInstance = null
        sdkClass = null
    }

    private fun instantiateSdk(clazz: Class<*>, ctx: Context?): Any {
        if (ctx != null) {
            runCatching {
                val getInstance = clazz.getMethod("getInstance", Context::class.java)
                return getInstance.invoke(null, ctx.applicationContext) ?: clazz.getDeclaredConstructor().newInstance()
            }
            runCatching {
                val ctor = clazz.getConstructor(Context::class.java)
                return ctor.newInstance(ctx.applicationContext)
            }
        }
        runCatching {
            val getInstance = clazz.getMethod("getInstance")
            return getInstance.invoke(null) ?: clazz.getDeclaredConstructor().newInstance()
        }
        return clazz.getDeclaredConstructor().newInstance()
    }

    private fun invokeOptional(methodName: String, paramTypes: Array<Class<*>>, args: Array<Any>): Boolean {
        val target = sdkInstance ?: return false
        val clazz = sdkClass ?: return false
        return runCatching {
            val method = clazz.getMethod(methodName, *paramTypes)
            method.invoke(target, *args)
            true
        }.getOrDefault(false)
    }
}
