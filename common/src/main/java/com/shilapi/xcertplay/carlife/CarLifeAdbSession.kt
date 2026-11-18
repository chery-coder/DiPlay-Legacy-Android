package com.shilapi.xcertplay.carlife

import com.shilapi.xcertplay.adb.AdbSession

/**
 * Head-unit half of the CarLife protocol, carried over an ADB tunnel.
 *
 * Extends [CarLifeSession] with [CarLifeAdbTransport] for backwards compatibility.
 */
class CarLifeAdbSession(
    val session: AdbSession,
    log: (String) -> Unit = {},
) : CarLifeSession(CarLifeAdbTransport(session, log), log)
