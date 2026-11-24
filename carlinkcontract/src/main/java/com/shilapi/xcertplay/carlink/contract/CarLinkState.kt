package com.shilapi.xcertplay.carlink.contract

/**
 * Lifecycle states of an ICCOA CarLink wireless projection session.
 */
enum class CarLinkState {
    /** Receiver is stopped and holding no BLE/Wi-Fi P2P resources. */
    IDLE,

    /** BLE advertising is active and waiting for a nearby phone to discover this head unit. */
    ADVERTISING,

    /** A phone has initiated pairing and a 6-digit PIN code is being verified. */
    PAIRING,

    /** Wi-Fi P2P / control channel handshake is in progress; watchdog must stay suspended. */
    CONNECTING,

    /** Live video/audio/UIBC projection is active; watchdog must stay suspended. */
    PROJECTING,

    /** Unrecoverable error or fatal state requiring user action or retry backoff. */
    ERROR,
    ;

    /**
     * Returns true while a connection handshake or active projection is in progress.
     * The 30-second re-broadcast watchdog MUST NOT interrupt while this is true.
     */
    val isActiveSession: Boolean
        get() = this == CONNECTING || this == PROJECTING

    /**
     * Returns true when the receiver is waiting for a phone to discover or complete pairing.
     */
    val isAwaitingConnection: Boolean
        get() = this == ADVERTISING || this == PAIRING
}
