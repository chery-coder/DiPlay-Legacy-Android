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

    private data class ActiveRegistration(
        val protocol: Protocol,
        val stopHandler: () -> Unit,
    )

    private val lock = Any()

    @Volatile
    private var active: ActiveRegistration? = null

    /** Currently active protocol, or null when idle. */
    val activeProtocol: Protocol?
        get() = active?.protocol

    /**
     * Claims exclusive session ownership for [protocol].
     * If another protocol is currently active, its [stopHandler] is invoked first.
     */
    fun acquire(protocol: Protocol, stopHandler: () -> Unit) {
        val previous: ActiveRegistration?
        synchronized(lock) {
            previous = active
            active = ActiveRegistration(protocol, stopHandler)
        }
        if (previous != null && previous.protocol != protocol) {
            AapDiagnostics.log(
                "coordinator",
                "switching active protocol ${previous.protocol.id} -> ${protocol.id}",
            )
            runCatching { previous.stopHandler.invoke() }
        }
    }

    /** Releases ownership if [protocol] is still the active session. */
    fun release(protocol: Protocol) {
        synchronized(lock) {
            if (active?.protocol == protocol) {
                active = null
            }
        }
    }

    /** Stops whichever protocol is currently active. */
    fun stopAll() {
        val current: ActiveRegistration?
        synchronized(lock) {
            current = active
            active = null
        }
        current?.let { runCatching { it.stopHandler.invoke() } }
    }
}
