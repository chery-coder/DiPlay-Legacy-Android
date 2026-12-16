package com.shilapi.xcertplay

/**
 * Coordinates exclusive ownership of wireless radio (BLE / Wi-Fi P2P / SoftAP), USB, and
 * audio focus across all DiPlay interconnect stacks:
 * CarPlay, Android Auto, Baidu CarLife+, Huawei HiCar (OpenHC), and ICCOA CarLink.
 *
 * Starting any protocol automatically tears down any previously active session so two
 * receivers never fight over the phone's Wi-Fi P2P group or USB interface.
 */
object MirroringSessionCoordinator {

    enum class Protocol(val id: String, val displayName: String) {
        CARPLAY("carplay", "Apple CarPlay"),
        ANDROID_AUTO("android_auto", "Android Auto"),
        CARLIFE("carlife", "Baidu CarLife+"),
        SAMSUNG_CARLINK("samsung_carlink", "三星车联"),
        HICAR("hicar", "Huawei HiCar"),
        CARLINK("carlink", "ICCOA CarLink"),
    }

    /** Identity, not just protocol, distinguishes two successive connections of the same type. */
    class Registration internal constructor(val protocol: Protocol, internal val stopHandler: () -> Unit) {
        val current: Boolean get() = active === this

        fun release() {
            synchronized(lock) {
                if (active === this) active = null
            }
        }
    }

    private val lock = Any()

    @Volatile
    private var active: Registration? = null

    /** Currently active protocol, or null when idle. */
    val activeProtocol: Protocol?
        get() = active?.protocol

    /**
     * Claims exclusive session ownership for [protocol].
     * If another protocol is currently active, its [stopHandler] is invoked first.
     */
    fun acquire(protocol: Protocol, stopHandler: () -> Unit): Registration {
        val registration = Registration(protocol, stopHandler)
        val previous: Registration?
        synchronized(lock) {
            previous = active
            active = registration
        }
        if (previous != null && previous.protocol != protocol) {
            AapDiagnostics.log(
                "coordinator",
                "switching active protocol ${previous.protocol.id} -> ${protocol.id}",
            )
            runCatching { previous.stopHandler.invoke() }
        }
        return registration
    }

    /** Explicitly releases a protocol. Individual activities should call Registration.release(). */
    fun release(protocol: Protocol) {
        synchronized(lock) {
            if (active?.protocol == protocol) {
                active = null
            }
        }
    }

    /** Stops whichever protocol is currently active. */
    fun stopAll() {
        val current: Registration?
        synchronized(lock) {
            current = active
            active = null
        }
        current?.let { runCatching { it.stopHandler.invoke() } }
    }
}
