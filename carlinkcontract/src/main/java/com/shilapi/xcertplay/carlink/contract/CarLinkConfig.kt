package com.shilapi.xcertplay.carlink.contract

/**
 * Display orientation of the head-unit projection canvas.
 */
enum class CarLinkOrientation {
    LANDSCAPE,
    PORTRAIT,
}

/**
 * Real measured canvas dimensions reported to the ICCOA CarLink phone peer.
 */
data class CarLinkCanvasSize(
    val width: Int,
    val height: Int,
    val orientation: CarLinkOrientation = if (width >= height) CarLinkOrientation.LANDSCAPE else CarLinkOrientation.PORTRAIT,
    val densityDpi: Int = DEFAULT_DENSITY_DPI,
) {
    init {
        require(width > 0) { "Canvas width must be positive, got $width" }
        require(height > 0) { "Canvas height must be positive, got $height" }
        require(densityDpi > 0) { "Canvas densityDpi must be positive, got $densityDpi" }
    }

    companion object {
        const val DEFAULT_DENSITY_DPI = 160
        const val DEFAULT_WIDTH = 1280
        const val DEFAULT_HEIGHT = 720
    }
}

/**
 * Session configuration for starting an ICCOA CarLink receiver.
 *
 * IMPORTANT: [advertiseCarHotspot] MUST remain `false`. Sideloaded APKs cannot reliably control
 * system head-unit Wi-Fi hotspots; advertising hotspot capability causes Xiaomi CarWith and OPPO
 * Car+ handshakes to stall indefinitely at 10%. Wireless sessions must strictly use BLE discovery
 * plus Wi-Fi P2P (Wi-Fi Direct).
 */
data class CarLinkConfig(
    val deviceName: String = DEFAULT_DEVICE_NAME,
    val canvas: CarLinkCanvasSize = CarLinkCanvasSize(
        width = CarLinkCanvasSize.DEFAULT_WIDTH,
        height = CarLinkCanvasSize.DEFAULT_HEIGHT,
    ),
    val fps: Int = DEFAULT_FPS,
    val advertiseCarHotspot: Boolean = false,
    val watchdogIntervalMs: Long = DEFAULT_WATCHDOG_INTERVAL_MS,
) {
    init {
        require(deviceName.isNotBlank()) { "deviceName must not be blank" }
        require(fps in 15..120) { "fps must be in 15..120, got $fps" }
        require(!advertiseCarHotspot) {
            "ICCOA CarLink must never advertise car hotspot capability (stalls handshake at 10%); use BLE + Wi-Fi P2P only."
        }
        require(watchdogIntervalMs >= MIN_WATCHDOG_INTERVAL_MS) {
            "watchdogIntervalMs must be >= $MIN_WATCHDOG_INTERVAL_MS ms, got $watchdogIntervalMs"
        }
    }

    companion object {
        const val DEFAULT_DEVICE_NAME = "DiPlay-CarLink"
        const val DEFAULT_FPS = 30
        const val DEFAULT_WATCHDOG_INTERVAL_MS = 30_000L
        const val MIN_WATCHDOG_INTERVAL_MS = 1_000L
    }
}
