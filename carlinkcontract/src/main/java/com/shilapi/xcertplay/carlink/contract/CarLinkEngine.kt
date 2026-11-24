package com.shilapi.xcertplay.carlink.contract

/**
 * Engine contract for ICCOA CarLink receivers.
 *
 * Surface references are typed as [Any] so `:carlinkcontract` stays free of Android framework
 * types; Android implementations validate `surface as? android.view.Surface`.
 */
interface CarLinkEngine {
    val state: CarLinkState

    val currentPinCode: String?

    fun checkAvailability(): CarLinkAvailability

    fun start(config: CarLinkConfig, callback: CarLinkCallback): Boolean

    fun stop()

    fun refreshPairingCode()

    fun attachSurface(surface: Any, width: Int, height: Int)

    fun detachSurface()

    fun onCanvasResized(width: Int, height: Int, densityDpi: Int = CarLinkCanvasSize.DEFAULT_DENSITY_DPI)

    fun sendTouchEvent(event: CarLinkTouchEvent): Boolean

    fun sendKeyEvent(keyCode: Int, action: Int): Boolean

    fun sendKeyCode(code: CarLinkKeyCode, action: CarLinkKeyAction): Boolean =
        sendKeyEvent(code.iccoaCode, action.wireCode)

    fun setAudioDucking(duck: Boolean) {}

    fun setAudioMuted(mute: Boolean) {}
}
