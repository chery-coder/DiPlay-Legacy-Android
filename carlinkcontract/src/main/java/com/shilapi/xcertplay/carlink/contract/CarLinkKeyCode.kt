package com.shilapi.xcertplay.carlink.contract

/**
 * Steering-wheel and head-unit vehicle key actions forwarded over ICCOA CarLink.
 */
enum class CarLinkKeyAction(val wireCode: Int) {
    DOWN(0),
    UP(1),
    ;

    companion object {
        fun fromWireCode(code: Int): CarLinkKeyAction? = entries.firstOrNull { it.wireCode == code }
    }
}

/**
 * Canonical steering-wheel and cockpit hard keys supported by ICCOA CarLink
 * (Xiaomi CarWith / OPPO Car+ / vivo Jovi InCar).
 */
enum class CarLinkKeyCode(val iccoaCode: Int) {
    MEDIA_PLAY_PAUSE(85),
    MEDIA_NEXT(87),
    MEDIA_PREVIOUS(88),
    VOICE_ASSIST(231),
    BACK(4),
    HOME(3),
    CALL_ANSWER(5),
    CALL_END(6),
    DPAD_UP(19),
    DPAD_DOWN(20),
    DPAD_LEFT(21),
    DPAD_RIGHT(22),
    DPAD_CENTER(23),
}
