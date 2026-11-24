package com.shilapi.xcertplay.carlink.contract

/**
 * Observer callbacks delivered by [CarLinkEngine] to the UI/host layer.
 */
interface CarLinkCallback {
    fun onStateChanged(state: CarLinkState, detail: String? = null)

    fun onPairingCodeChanged(pinCode: String?, deviceName: String)

    fun onVideoSizeChanged(width: Int, height: Int)

    fun onFirstFrameRendered()

    fun onRetryScheduled(errorCode: Int, attempt: Int, delayMs: Long) {}

    fun onAudioChannelStateChanged(channel: CarLinkAudioChannel, active: Boolean) {}

    fun onError(errorCode: Int, message: String, recoverable: Boolean)

    fun onLog(message: String)
}
