/*
 * Copyright (C) 2026 DiPlay Contributors
 *
 * This file is part of DiPlay's :hicarreceiver module (OpenHC Huawei HiCar integration).
 * Licensed under the GNU General Public License v3.0 (GPL-3.0).
 * References GGBondLab/OpenHC (https://github.com/GGBondLab/OpenHC) and
 * LinkeZhang/OpenHC (https://github.com/LinkeZhang/OpenHC).
 */
package com.shilapi.xcertplay.hicarreceiver

/**
 * High-level session states exposed by [HiCarReceiverFacade] to UI and coordinator layers.
 */
enum class HiCarSessionState {
    /** Receiver is inactive and holds no transport or codec resources. */
    IDLE,

    /** `openhc-identity.json` is missing or invalid; waiting for user import or build injection. */
    WAITING_IDENTITY,

    /** Waiting for a Huawei / HarmonyOS phone to connect over USB. */
    USB_WAITING,

    /** Wireless hotspot / QR discovery is active, waiting for the phone to scan or connect. */
    WIRELESS_QR,

    /** Handshake in progress; a 6-digit pairing PIN code is ready for confirmation. */
    PAIRING_CODE,

    /** Active HiCar video/audio projection session. */
    PROJECTING,

    /** Unrecoverable or API-gated error state; detail is carried in [HiCarError]. */
    ERROR,
}

/**
 * Supported HiCar link transports.
 */
enum class HiCarTransportMode {
    /** Wired USB (Android 6.0 / API 23+). */
    USB,

    /** Wireless hotspot + QR code pairing (Android 8.0 / API 26+). */
    WIRELESS_QR,

    /** Wireless automatic reconnect triggered by Bluetooth pairing (Android 8.0 / API 26+). */
    BLUETOOTH_AUTO,
}

/**
 * Dual-channel audio separation matching OpenHC DMSDP audio streams and DiPlay audio routing.
 */
enum class HiCarAudioChannel {
    /** Music / media playback stream. */
    MEDIA,

    /** Turn-by-turn navigation TTS / voice guidance stream. */
    NAVIGATION,

    /** Hands-free voice call / voice assistant stream. */
    VOICE_CALL,
}

/**
 * Steering-wheel and head-unit physical keys forwarded to the HiCar phone.
 */
enum class HiCarWheelKey {
    PLAY_PAUSE,
    NEXT,
    PREVIOUS,
    VOICE_ASSISTANT,
    ANSWER_CALL,
    HANG_UP,
    VOLUME_UP,
    VOLUME_DOWN,
    BACK,
    HOME,
}

/**
 * Single touch contact in encoded HiCar display coordinates.
 */
data class HiCarTouchPointer(
    val id: Int,
    val x: Int,
    val y: Int,
)

enum class HiCarTouchAction {
    DOWN,
    MOVE,
    UP,
    POINTER_DOWN,
    POINTER_UP,
    CANCEL,
}

/**
 * Native multi-touch event forwarded to OpenHC HiSight input channel.
 */
data class HiCarTouchEvent(
    val action: HiCarTouchAction,
    val actionIndex: Int,
    val pointers: List<HiCarTouchPointer>,
    val timestampMs: Long = System.currentTimeMillis(),
)

/**
 * Negotiated display surface geometry sent during HiSight capability exchange.
 */
data class HiCarDisplayConfig(
    val width: Int,
    val height: Int,
    val fps: Int = 60,
    val dpi: Int = 160,
) {
    init {
        require(width > 0) { "width must be positive" }
        require(height > 0) { "height must be positive" }
        require(fps > 0) { "fps must be positive" }
        require(dpi > 0) { "dpi must be positive" }
    }
}

/**
 * Pairing metadata shown to the driver during USB PIN pairing or wireless QR discovery.
 */
data class HiCarPairingInfo(
    val pinCode: String? = null,
    val qrPayload: String? = null,
    val hotspotSsid: String? = null,
    val bluetoothMac: String? = null,
)

/**
 * Audio stream parameters for independent media / navigation output routing.
 */
data class HiCarAudioConfig(
    val channel: HiCarAudioChannel,
    val sampleRateHz: Int = 48_000,
    val channelCount: Int = 2,
    val streamType: Int = 3, // AudioManager.STREAM_MUSIC
)

/**
 * Structured error reported by [HiCarReceiverFacade].
 */
data class HiCarError(
    val code: Int,
    val message: String,
    val recoverable: Boolean = true,
) {
    companion object {
        const val CODE_UNSUPPORTED_SDK = 1001
        const val CODE_MISSING_IDENTITY = 1002
        const val CODE_INVALID_IDENTITY = 1003
        const val CODE_TRANSPORT_FAILED = 2001
        const val CODE_AUTH_FAILED = 2002
        const val CODE_SESSION_CLOSED = 2003
    }
}
