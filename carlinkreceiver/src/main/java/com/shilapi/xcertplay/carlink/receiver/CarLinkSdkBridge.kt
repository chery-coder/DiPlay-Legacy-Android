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
import java.lang.reflect.Proxy
import java.util.Random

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
    private var isUCarAdapter: Boolean = false
    @Volatile
    private var initializingUCar: Boolean = false
    @Volatile
    private var sdkReady: Boolean = false
    @Volatile
    private var pendingAdvertising: Boolean = false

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
            if (targetClassName == "com.ucar.vehiclesdk.UCarAdapter") {
                return@runCatching initUCarAdapter(clazz, config, listener)
            }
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

    private fun initUCarAdapter(
        clazz: Class<*>,
        config: CarLinkConfig,
        listener: CarLinkSdkBridge.Listener,
    ): Boolean {
        if (initializingUCar) {
            listener.onLog("ReflectiveCarLinkSdkBridge: initUCarAdapter already in progress; ignoring duplicate call")
            return true
        }
        if (sdkReady) {
            listener.onLog("ReflectiveCarLinkSdkBridge: UCarAdapter already initialized and ready")
            return true
        }
        initializingUCar = true
        isUCarAdapter = true
        val instance = runCatching {
            clazz.getMethod("getInstance").invoke(null)
        }.getOrNull() ?: clazz.getDeclaredConstructor().newInstance()
        sdkInstance = instance

        // 1. Register ICarConnectListener proxy
        val connectListenerClass = Class.forName("com.ucar.vehiclesdk.ICarConnectListener")
        val connectProxy = Proxy.newProxyInstance(
            connectListenerClass.classLoader,
            arrayOf(connectListenerClass),
        ) { _, method, args ->
            when (method.name) {
                "onPinCode" -> {
                    val pin = args?.getOrNull(0)?.toString().orEmpty()
                    val carName = args?.getOrNull(1)?.toString().orEmpty()
                    listener.onLog("ReflectiveCarLinkSdkBridge: onPinCode($pin, carName=$carName)")
                    listener.onPairingCodeGenerated(pin)
                    null
                }
                "onConnectStateChanged" -> {
                    val deviceId = args?.getOrNull(0)?.toString().orEmpty()
                    val state = args?.getOrNull(1) as? Int ?: 0
                    val param = args?.getOrNull(2) as? Int ?: 0
                    listener.onLog("ReflectiveCarLinkSdkBridge: onConnectStateChanged(state=$state, param=$param, device=$deviceId)")
                    when (state) {
                        1 -> listener.onNativeStateChanged(CarLinkSdkBridge.NATIVE_STATE_DISCONNECTED, "disconnected")
                        2 -> listener.onNativeStateChanged(CarLinkSdkBridge.NATIVE_STATE_CONNECTING, "connected")
                        3 -> listener.onNativeError(param, "ICCOA connection failed: $param")
                        4 -> {
                            listener.onNativeStateChanged(CarLinkSdkBridge.NATIVE_STATE_PROJECTING, "wfd_ready")
                            listener.onFirstFrameRendered()
                        }
                        5 -> listener.onNativeStateChanged(CarLinkSdkBridge.NATIVE_STATE_CONNECTING, "wfd_stopped")
                        else -> listener.onNativeStateChanged(CarLinkSdkBridge.NATIVE_STATE_ADVERTISING, "state=$state param=$param")
                    }
                    null
                }
                "onConnectingProgress" -> {
                    val progress = args?.getOrNull(1) as? Int ?: 0
                    listener.onLog("ReflectiveCarLinkSdkBridge: connecting progress $progress%")
                    null
                }
                "onSelectWorkMode" -> {
                    runCatching {
                        val wmClass = Class.forName("com.ucar.vehiclesdk.UCarCommon\$WorkMode")
                        wmClass.getField("NORMAL_CAST").get(null)
                    }.getOrNull()
                }
                "toString" -> "UCarConnectListenerProxy"
                "hashCode" -> 1
                "equals" -> args?.getOrNull(0) === this
                else -> null
            }
        }
        runCatching {
            clazz.getMethod("registerCarConnectListener", connectListenerClass).invoke(instance, connectProxy)
        }

        // 2. Build UCarConfig
        val builderClass = Class.forName("com.ucar.vehiclesdk.UCarConfig\$Builder")
        var builder = builderClass.getDeclaredConstructor().newInstance()
        fun setBuilderVal(name: String, type: Class<*>, value: Any?) {
            runCatching {
                val m = builderClass.getMethod(name, type)
                builder = m.invoke(builder, value) ?: builder
            }
        }
        val carBrMac = ByteArray(6).apply {
            Random().nextBytes(this)
            this[0] = (this[0].toInt() and 0xFE or 0x02).toByte()
        }
        setBuilderVal("setCarBrMac", ByteArray::class.java, carBrMac)
        setBuilderVal("setDpi", Int::class.javaPrimitiveType!!, 320)
        setBuilderVal("setRealDpi", Int::class.javaPrimitiveType!!, 320)
        setBuilderVal("setFps", Int::class.javaPrimitiveType!!, config.fps.coerceIn(15, 60))
        setBuilderVal("setScreenWidth", Int::class.javaPrimitiveType!!, config.canvas.width.coerceAtLeast(1))
        setBuilderVal("setScreenHeight", Int::class.javaPrimitiveType!!, config.canvas.height.coerceAtLeast(1))
        setBuilderVal("setVideoDisplayWidth", Int::class.javaPrimitiveType!!, config.canvas.width.coerceAtLeast(1))
        setBuilderVal("setVideoDisplayHeight", Int::class.javaPrimitiveType!!, config.canvas.height.coerceAtLeast(1))
        setBuilderVal("setSupportP2P", Boolean::class.javaPrimitiveType!!, true)
        setBuilderVal("setSupportSoftAP", Boolean::class.javaPrimitiveType!!, false)
        setBuilderVal("setSupportCamera", Boolean::class.javaPrimitiveType!!, false)
        setBuilderVal("setSupportHevc", Boolean::class.javaPrimitiveType!!, false)
        setBuilderVal("setSupportMic", Boolean::class.javaPrimitiveType!!, true)
        runCatching {
            val wmBuilderClass = Class.forName("com.ucar.vehiclesdk.UCarCommon\$WorkMode\$Builder")
            var wmB = wmBuilderClass.getDeclaredConstructor().newInstance()
            wmB = wmBuilderClass.getMethod("setSupportNormalCast", Boolean::class.javaPrimitiveType).invoke(wmB, true) ?: wmB
            val wm = wmBuilderClass.getMethod("build").invoke(wmB)
            val wmClass = Class.forName("com.ucar.vehiclesdk.UCarCommon\$WorkMode")
            setBuilderVal("setSupportedWorkModes", wmClass, wm)
        }
        val uCarConfig = builderClass.getMethod("build").invoke(builder)

        // 3. Register ICarInitCallback proxy
        val initCbClass = Class.forName("com.ucar.vehiclesdk.ICarInitCallback")
        val initProxy = Proxy.newProxyInstance(
            initCbClass.classLoader,
            arrayOf(initCbClass),
        ) { _, method, args ->
            when (method.name) {
                "onInitSuccess" -> {
                    listener.onLog("ReflectiveCarLinkSdkBridge: UCarAdapter onInitSuccess()")
                    initializingUCar = false
                    sdkReady = true
                    if (pendingAdvertising) {
                        pendingAdvertising = false
                        runCatching {
                            val ok = clazz.getMethod("startAdvertise").invoke(instance) as? Boolean ?: true
                            listener.onLog("ReflectiveCarLinkSdkBridge: deferred startAdvertise() = $ok")
                            listener.onNativeStateChanged(CarLinkSdkBridge.NATIVE_STATE_ADVERTISING, "advertising")
                        }
                    } else {
                        listener.onNativeStateChanged(CarLinkSdkBridge.NATIVE_STATE_ADVERTISING, "advertising")
                    }
                    null
                }
                "onInitFailed" -> {
                    val code = args?.getOrNull(0) as? Int ?: -1
                    listener.onLog("ReflectiveCarLinkSdkBridge: UCarAdapter onInitFailed($code)")
                    initializingUCar = false
                    sdkReady = false
                    listener.onNativeError(code, "UCarAdapter init failed: $code")
                    null
                }
                "toString" -> "UCarInitCallbackProxy"
                else -> null
            }
        }

        // 4. Resolve Context & call adapter.init(...)
        val appContext = context?.applicationContext ?: runCatching {
            val activityThread = Class.forName("android.app.ActivityThread")
            activityThread.getMethod("currentApplication").invoke(null) as? Context
        }.getOrNull()

        if (appContext == null) {
            listener.onLog("ReflectiveCarLinkSdkBridge: failed to resolve Application context for UCarAdapter.init")
            return false
        }

        val initMethod = clazz.getMethod("init", Context::class.java, uCarConfig.javaClass, initCbClass)
        val posted = initMethod.invoke(instance, appContext, uCarConfig, initProxy) as? Boolean ?: true
        listener.onLog("ReflectiveCarLinkSdkBridge: UCarAdapter.init() submitted = $posted")
        return posted
    }

    override fun startAdvertising(deviceName: String, pinCode: String): Boolean {
        listener?.onLog("ReflectiveCarLinkSdkBridge: startAdvertising(device=$deviceName, ble+p2p)")
        if (isUCarAdapter) {
            val clazz = sdkClass ?: return false
            val target = sdkInstance ?: return false
            if (!sdkReady) {
                listener?.onLog("ReflectiveCarLinkSdkBridge: startAdvertising deferred until UCarAdapter onInitSuccess()")
                pendingAdvertising = true
                return true
            }
            return runCatching {
                clazz.getMethod("startAdvertise").invoke(target) as? Boolean ?: true
            }.getOrDefault(false)
        }
        invokeOptional("startAdvertising", arrayOf(String::class.java, String::class.java), arrayOf(deviceName, pinCode))
        return sdkInstance != null
    }

    override fun stopAdvertising() {
        listener?.onLog("ReflectiveCarLinkSdkBridge: stopAdvertising()")
        if (isUCarAdapter) {
            val clazz = sdkClass ?: return
            val target = sdkInstance ?: return
            runCatching { clazz.getMethod("stopAdvertise").invoke(target) }
            return
        }
        invokeOptional("stopAdvertising", emptyArray(), emptyArray())
    }

    override fun attachSurface(surface: Any, width: Int, height: Int) {
        val androidSurface = surface as? Surface
        if (androidSurface == null) {
            listener?.onLog("ReflectiveCarLinkSdkBridge: ignoring non-Surface handle")
            return
        }
        if (isUCarAdapter) {
            val clazz = sdkClass ?: return
            val target = sdkInstance ?: return
            runCatching {
                val m = clazz.getMethod("startCast", Surface::class.java, Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!)
                val ok = m.invoke(target, androidSurface, width, height) as? Boolean ?: true
                listener?.onLog("ReflectiveCarLinkSdkBridge: UCarAdapter.startCast(${width}x$height) = $ok")
            }
            return
        }
        invokeOptional(
            "setSurface",
            arrayOf(Surface::class.java, Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!),
            arrayOf(androidSurface, width, height),
        )
    }

    override fun stopRendering() {
        if (isUCarAdapter) {
            val clazz = sdkClass ?: return
            val target = sdkInstance ?: return
            runCatching { clazz.getMethod("pauseCast").invoke(target) }
            return
        }
        invokeOptional("stopRendering", emptyArray(), emptyArray())
    }

    override fun detachSurface() {
        if (isUCarAdapter) {
            val clazz = sdkClass ?: return
            val target = sdkInstance ?: return
            runCatching { clazz.getMethod("pauseCast").invoke(target) }
            return
        }
        invokeOptional("detachSurface", emptyArray(), emptyArray())
    }

    override fun sendUibcTouch(event: CarLinkTouchEvent, encodedPacket: ByteArray): Boolean {
        if (sdkInstance == null) return false
        if (isUCarAdapter) {
            val clazz = sdkClass ?: return false
            val target = sdkInstance ?: return false
            return runCatching {
                val count = event.pointers.size.coerceAtLeast(1)
                val trackIds = IntArray(count) { i -> event.pointers.getOrNull(i)?.id ?: 0 }
                val xs = IntArray(count) { i -> event.pointers.getOrNull(i)?.x ?: 0 }
                val ys = IntArray(count) { i -> event.pointers.getOrNull(i)?.y ?: 0 }
                val action = event.action.wireCode
                val m = clazz.getMethod(
                    "sendTouchEvent",
                    Int::class.javaPrimitiveType!!,
                    Int::class.javaPrimitiveType!!,
                    IntArray::class.java,
                    IntArray::class.java,
                    IntArray::class.java,
                )
                m.invoke(target, action, count, trackIds, xs, ys) as? Boolean ?: true
            }.getOrDefault(false)
        }
        return invokeOptional(
            "sendUibcTouch",
            arrayOf(ByteArray::class.java),
            arrayOf(encodedPacket),
        )
    }

    override fun sendKeyEvent(keyCode: Int, action: Int): Boolean {
        if (sdkInstance == null) return false
        if (isUCarAdapter) {
            val clazz = sdkClass ?: return false
            val target = sdkInstance ?: return false
            return runCatching {
                val m = clazz.getMethod("sendKeyEvent", Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!)
                m.invoke(target, keyCode, action) as? Boolean ?: true
            }.getOrDefault(false)
        }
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
        if (isUCarAdapter) {
            val clazz = sdkClass
            val target = sdkInstance
            if (clazz != null && target != null) {
                runCatching { clazz.getMethod("pauseCast").invoke(target) }
                runCatching { clazz.getMethod("stopAdvertise").invoke(target) }
                runCatching { clazz.getMethod("disconnect").invoke(target) }
                runCatching { clazz.getMethod("deInit").invoke(target) }
            }
            sdkInstance = null
            sdkClass = null
            isUCarAdapter = false
            sdkReady = false
            pendingAdvertising = false
            return
        }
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
