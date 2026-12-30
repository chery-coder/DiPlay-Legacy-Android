package com.shilapi.xcertplay.network

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.os.SystemClock
import com.shilapi.xcertplay.compat.isRealSdkAtLeast
import com.shilapi.xcertplay.compat.isReflectionFailure
import com.shilapi.xcertplay.compat.realSdkInt
import android.os.Bundle
import android.os.ResultReceiver
import android.provider.Settings
import com.shilapi.xcertplay.adb.AdbKeys
import com.shilapi.xcertplay.adb.LocalAdb
import java.lang.reflect.InvocationTargetException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

/** Uses the car's saved hotspot configuration. This never stops or reconfigures the hotspot. */
object CarHotspotTethering {
    private val startupLock = ReentrantLock()
    enum class Result(val diagnostic: String) {
        READY("Car hotspot is on"),
        PERMISSION_REQUIRED("Hotspot control permission is missing"),
        UNSUPPORTED("This firmware does not support automatic hotspot startup"),
        FAILED("The car could not start its hotspot"),
        TIMED_OUT("Timed out waiting for the car hotspot"),
        CANCELLED("Hotspot startup was cancelled"),
    }

    fun permitted(context: Context): Boolean = !isRealSdkAtLeast(23) || Settings.System.canWrite(context)

    /** Blocking; serialize startup and connection requests, checking cancellation after acquiring the lock. */
    @android.annotation.SuppressLint("SoonBlockedPrivateApi") // API 37+ uses the bounded ADB fallback instead.
    fun enable(
        context: Context,
        isCancelled: () -> Boolean,
        timeoutMillis: Long = WirelessStartupPolicy.HOTSPOT_READY_MILLIS,
        log: (String) -> Unit,
    ): Result {
        disableWifiBeforeHotspot(context, log)
        val deadline = System.nanoTime() + timeoutMillis * 1_000_000L
        val observedAdbState = AtomicReference<Boolean?>()
        val usedWifiApFallback = AtomicBoolean(false)
        val startReflection: (ResultReceiver) -> Unit = { receiver ->
            if (realSdkInt() >= 37) throw NoSuchMethodException("Hidden tethering service is unavailable on API 37+")
            val conn = if (isRealSdkAtLeast(Build.VERSION_CODES.M)) {
                context.getSystemService(ConnectivityManager::class.java)
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            }
            try {
                val service = ConnectivityManager::class.java.getDeclaredField("mService")
                    .apply { isAccessible = true }
                    .get(conn)
                    ?: throw NoSuchMethodException("Connectivity service unavailable")
                invokeTetheringService(service, receiver, context.packageName)
                log("car hotspot: startTethering invoked on API ${realSdkInt()}")
            } catch (error: Exception) {
                // ReflectiveOperationException is API 19 and cannot appear in a catch clause
                // on Android 4.2 (VerifyError for this whole class), so classify by name.
                val cause = if (error is InvocationTargetException) error.targetException ?: error else error
                val securityErrorOnLegacy = realSdkInt() <= 25 && cause is SecurityException
                if (!error.isReflectionFailure() && !securityErrorOnLegacy) throw error
                log("car hotspot: startTethering failed (${cause.javaClass.simpleName}) on API ${realSdkInt()}; trying setWifiApEnabled fallback")
                // T3-class and Android 7.0/7.1 ROMs may lack the tethering service or require
                // TETHER_PRIVILEGED on startTethering while still allowing WifiManager.setWifiApEnabled
                // with WRITE_SETTINGS (P0-3 / IL2357).
                try {
                    startWifiApFallback(context, receiver)
                    usedWifiApFallback.set(true)
                } catch (fallbackError: Exception) {
                    if (securityErrorOnLegacy) throw error
                    throw fallbackError
                }
            }
        }
        val startAdb: () -> Boolean = {
            val client = AtomicReference<LocalAdb?>()
            CarHotspotAdbFallback.bounded(deadline, isCancelled,
                abort = { client.get()?.cancelPendingOperations() }) {
                val adb = LocalAdb(AdbKeys.load(context))
                client.set(adb)
                adb.use {
                    if (isCancelled() || Thread.currentThread().isInterrupted || System.nanoTime() >= deadline) false
                    else if (adb.connect(mayAsk = false) != LocalAdb.Access.READY) false
                    else CarHotspotAdbFallback.start(deadline, isCancelled,
                        state = { CarHotspotStatus.isEnabled(context) }, shell = adb::shell, log = log)
                        .also { if (it) observedAdbState.set(true) }
                }
            }
        }
        return enableUntil(
            deadline,
            isCancelled,
            { permitted(context) },
            stateWithAdbObservation({ CarHotspotStatus.isEnabled(context) }, observedAdbState),
            startFallback = startAdb,
            start = startReflection,
            verifyIpv4OnNougatWifiAp = { usedWifiApFallback.get() && realSdkInt() in 24..25 },
            hasHotspotIpv4 = ::hasUsableHotspotIpv4,
            rollbackWifiAp = {
                log("car hotspot: setWifiApEnabled on API ${realSdkInt()} brought AP up without IPv4/DHCP; rolling back zombie AP")
                disableWifiApFallback(context)
            },
        ).also { log("car hotspot auto-enable: ${it.diagnostic}") }
    }

    /**
     * Invokes `IConnectivityManager.startTethering`, preferring the 4-argument API 26+ signature
     * and falling back to the 3-argument API 24-25 signature before callers fall back to
     * `WifiManager.setWifiApEnabled`.
     */
    internal fun invokeTetheringService(service: Any, receiver: ResultReceiver, packageName: String) {
        val serviceClass = service.javaClass
        val method4 = runCatching {
            serviceClass.getMethod(
                "startTethering", Int::class.javaPrimitiveType, ResultReceiver::class.java,
                Boolean::class.javaPrimitiveType, String::class.java,
            )
        }.getOrNull()
        if (method4 != null) {
            method4.invoke(service, 0, receiver, false, packageName)
            return
        }
        val method3 = serviceClass.getMethod(
            "startTethering", Int::class.javaPrimitiveType, ResultReceiver::class.java,
            Boolean::class.javaPrimitiveType,
        )
        method3.invoke(service, 0, receiver, false)
    }

    /**
     * Fallback for ROMs without the tethering service: the pre-O hidden
     * `WifiManager.setWifiApEnabled` API. Passing null config reuses the
     * hotspot configuration the user already saved in system settings, so
     * no SSID/password handling is needed here.
     */
    private fun startWifiApFallback(context: Context, receiver: ResultReceiver) {
        val wifi = if (isRealSdkAtLeast(Build.VERSION_CODES.M)) {
            context.getSystemService(android.net.wifi.WifiManager::class.java)
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager
        } ?: throw NoSuchMethodException("WifiManager unavailable")
        val savedConfig = runCatching {
            android.net.wifi.WifiManager::class.java.getMethod("getWifiApConfiguration")
                .invoke(wifi) as? android.net.wifi.WifiConfiguration
        }.getOrNull()
        val ok = android.net.wifi.WifiManager::class.java.getMethod(
            "setWifiApEnabled",
            android.net.wifi.WifiConfiguration::class.java,
            Boolean::class.javaPrimitiveType,
        ).invoke(wifi, savedConfig, true) as? Boolean ?: false
        if (!ok) throw NoSuchMethodException("setWifiApEnabled returned false")
        // 0 = no error; the caller polls isEnabled() until the AP comes up.
        receiver.send(0, null)
    }

    private fun disableWifiApFallback(context: Context) {
        val wifi = if (isRealSdkAtLeast(Build.VERSION_CODES.M)) {
            context.getSystemService(android.net.wifi.WifiManager::class.java)
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager
        } ?: return
        runCatching {
            android.net.wifi.WifiManager::class.java.getMethod(
                "setWifiApEnabled",
                android.net.wifi.WifiConfiguration::class.java,
                Boolean::class.javaPrimitiveType,
            ).invoke(wifi, null, false)
        }
    }

    /**
     * On AOSP Android 7.0/7.1 (API 24-25), raw `WifiManager.setWifiApEnabled` starts hostapd
     * without `Tethering`/`dnsmasq`, leaving `wlan0` with only IPv6 link-local (`ipv4Usable=0`,
     * Gitee #IL6VER). Checking for a usable site-local IPv4 distinguishes a real tethered AP
     * from a zombie SoftAP that would stall CarPlay at step 11 (`FIRST_TCP_TIMEOUT`).
     */
    internal fun hasUsableHotspotIpv4(): Boolean = runCatching {
        Collections.list(NetworkInterface.getNetworkInterfaces()).any { iface ->
            runCatching {
                !iface.isLoopback && iface.isUp && wirelessInterfaceName(iface.name) &&
                    Collections.list(iface.inetAddresses).any { it is Inet4Address && it.isSiteLocalAddress }
            }.getOrDefault(false)
        }
    }.getOrDefault(false)

    /**
     * Issue #172: on some head units the Wi-Fi station and the hotspot AP conflict,
     * so starting the AP with Wi-Fi still on fails silently at boot. The user-verified
     * flow is to turn Wi-Fi off (twice, ~1s apart) before starting the hotspot; mirror
     * it here. This only runs in the head-unit-as-AP autostart path, and any failure
     * just falls through to the normal AP startup, so units without the conflict
     * behave exactly as before.
     */
    private fun disableWifiBeforeHotspot(context: Context, log: (String) -> Unit) {
        val wifi = if (isRealSdkAtLeast(Build.VERSION_CODES.M)) {
            context.getSystemService(android.net.wifi.WifiManager::class.java)
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager
        } ?: return
        repeat(2) { attempt ->
            val enabled = runCatching { wifi.isWifiEnabled }.getOrNull() ?: return
            if (!enabled) {
                log("car hotspot: wifi already off before AP start")
                return
            }
            if (runCatching { wifi.setWifiEnabled(false) }.getOrNull() != true) {
                log("car hotspot: could not turn wifi off (attempt ${attempt + 1})")
                return
            }
            val waitUntil = SystemClock.elapsedRealtime() + 1_000L
            while (runCatching { wifi.isWifiEnabled }.getOrDefault(true) &&
                SystemClock.elapsedRealtime() < waitUntil) {
                try {
                    Thread.sleep(100L)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return
                }
            }
            if (runCatching { wifi.isWifiEnabled }.getOrDefault(true)) {
                log("car hotspot: wifi still on after turn-off (attempt ${attempt + 1})")
            }
        }
        log("car hotspot: wifi turned off before AP start")
    }

    /** An ADB observation supplements hidden platform status, but never overrides a current off state. */
    internal fun stateWithAdbObservation(
        platformState: () -> Boolean?,
        observation: AtomicReference<Boolean?>,
    ): () -> Boolean? = { platformState() ?: observation.get() }

    internal fun enable(
        timeoutMillis: Long,
        isCancelled: () -> Boolean,
        canWrite: () -> Boolean,
        isEnabled: () -> Boolean?,
        start: (ResultReceiver) -> Unit,
    ): Result = enable(timeoutMillis, isCancelled, canWrite, isEnabled, null, start)

    internal fun enable(
        timeoutMillis: Long,
        isCancelled: () -> Boolean,
        canWrite: () -> Boolean,
        isEnabled: () -> Boolean?,
        startFallback: (() -> Boolean)?,
        start: (ResultReceiver) -> Unit,
        verifyIpv4OnNougatWifiAp: () -> Boolean = { false },
        hasHotspotIpv4: () -> Boolean = { true },
        rollbackWifiAp: () -> Unit = {},
        ipv4WaitMillis: Long = NOUGAT_WIFI_AP_IPV4_WAIT_MILLIS,
    ): Result = enableUntil(
        System.nanoTime() + timeoutMillis * 1_000_000L,
        isCancelled, canWrite, isEnabled, startFallback, start,
        verifyIpv4OnNougatWifiAp, hasHotspotIpv4, rollbackWifiAp, ipv4WaitMillis,
    )

    private const val NOUGAT_WIFI_AP_IPV4_WAIT_MILLIS = 3_500L

    private fun enableUntil(
        deadline: Long,
        isCancelled: () -> Boolean,
        canWrite: () -> Boolean,
        isEnabled: () -> Boolean?,
        startFallback: (() -> Boolean)?,
        start: (ResultReceiver) -> Unit,
        verifyIpv4OnNougatWifiAp: () -> Boolean = { false },
        hasHotspotIpv4: () -> Boolean = { true },
        rollbackWifiAp: () -> Unit = {},
        ipv4WaitMillis: Long = NOUGAT_WIFI_AP_IPV4_WAIT_MILLIS,
    ): Result {
        fun stopped(): Result? = when {
            isCancelled() || Thread.currentThread().isInterrupted -> Result.CANCELLED
            System.nanoTime() >= deadline -> Result.TIMED_OUT
            else -> null
        }
        while (true) {
            stopped()?.let { return it }
            val remaining = (deadline - System.nanoTime()) / 1_000_000L
            if (remaining <= 0) return Result.TIMED_OUT
            try {
                if (startupLock.tryLock(minOf(250L, remaining), TimeUnit.MILLISECONDS)) break
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return Result.CANCELLED
            }
        }
        try {
            stopped()?.let { return it }
            val initialState = isEnabled()
            stopped()?.let { return it }
            if (initialState == true) return Result.READY
            val permission = canWrite()
            stopped()?.let { return it }
            if (!permission) return Result.PERMISSION_REQUIRED
            fun fallback(): Boolean {
                stopped()?.let { return false }
                return try { startFallback?.invoke() == true } catch (error: Exception) {
                    if (error is InterruptedException) Thread.currentThread().interrupt()
                    false
                }
            }
            val unknown = initialState == null
            if (unknown) {
                if (!fallback()) return stopped() ?: Result.UNSUPPORTED
            }
            val response = AtomicInteger(-1)
            try {
                stopped()?.let { return it }
                if (!unknown) {
                    start(object : ResultReceiver(null) {
                        override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
                            response.set(resultCode)
                        }
                    })
                }
            } catch (error: Exception) {
                val adbRecovered = ((error.isReflectionFailure() && error !is InvocationTargetException) ||
                    error is SecurityException ||
                    (error is InvocationTargetException && error.targetException is SecurityException)) &&
                    fallback()
                if (!adbRecovered) {
                    stopped()?.let { return it }
                    return when {
                        error is InvocationTargetException -> if (error.targetException is SecurityException) Result.PERMISSION_REQUIRED else Result.FAILED
                        error.isReflectionFailure() -> Result.UNSUPPORTED
                        error is SecurityException -> Result.PERMISSION_REQUIRED
                        else -> Result.FAILED
                    }
                }
            }
            while (true) {
                stopped()?.let { return it }
                val enabled = isEnabled()
                stopped()?.let { return it }
                if (enabled == true) {
                    if (!verifyIpv4OnNougatWifiAp()) return Result.READY
                    val ipv4Deadline = minOf(deadline, System.nanoTime() + ipv4WaitMillis * 1_000_000L)
                    while (true) {
                        stopped()?.let { return it }
                        if (hasHotspotIpv4()) return Result.READY
                        val ipv4Remaining = (ipv4Deadline - System.nanoTime()) / 1_000_000L
                        if (ipv4Remaining <= 0) break
                        try {
                            Thread.sleep(minOf(250L, ipv4Remaining))
                        } catch (_: InterruptedException) {
                            Thread.currentThread().interrupt()
                            return Result.CANCELLED
                        }
                    }
                    // #IL6VER: setWifiApEnabled on API 24-25 brought up hostapd without IPv4/DHCP.
                    // Roll back the zombie AP instead of stalling CarPlay at step 11.
                    rollbackWifiAp()
                    if (fallback()) {
                        // ADB fallback started real tethering; wait for AP enabled state.
                        while (true) {
                            stopped()?.let { return it }
                            if (isEnabled() == true) return Result.READY
                            val rem = (deadline - System.nanoTime()) / 1_000_000L
                            if (rem <= 0) return Result.TIMED_OUT
                            try {
                                Thread.sleep(minOf(250L, rem))
                            } catch (_: InterruptedException) {
                                Thread.currentThread().interrupt()
                                return Result.CANCELLED
                            }
                        }
                    }
                    return stopped() ?: Result.UNSUPPORTED
                }
                if (response.get() > 0) return Result.FAILED
                val remainingMillis = (deadline - System.nanoTime()) / 1_000_000L
                if (remainingMillis <= 0) return Result.TIMED_OUT
                try {
                    Thread.sleep(minOf(250L, remainingMillis))
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return Result.CANCELLED
                }
            }
        } finally {
            startupLock.unlock()
        }
    }
}
