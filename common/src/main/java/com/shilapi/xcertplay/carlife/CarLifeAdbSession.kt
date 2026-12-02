package com.shilapi.xcertplay.carlife

import com.shilapi.xcertplay.adb.AdbSession

/**
 * Head-unit half of the CarLife protocol, carried over an ADB tunnel.
 *
 * Extends [CarLifeSession] with [CarLifeAdbTransport] for backwards compatibility.
 */
class CarLifeAdbSession(
    val session: AdbSession,
    profile: CarLifeProfile = CarLifeProfile.STANDARD_CARLIFE,
    independentTcpAudio: Boolean = false,
    log: (String) -> Unit = {},
) : CarLifeSession(
    transport = CarLifeAdbTransport(session, log),
    profile = profile,
    independentTcpAudio = independentTcpAudio,
    log = log,
) {
    constructor(session: AdbSession, log: (String) -> Unit) : this(
        session = session,
        profile = CarLifeProfile.STANDARD_CARLIFE,
        independentTcpAudio = false,
        log = log,
    )
}
