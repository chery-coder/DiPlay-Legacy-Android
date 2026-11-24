/*
 * Copyright (C) 2026 DiPlay Contributors
 *
 * This file is part of DiPlay's :hicarreceiver module (OpenHC Huawei HiCar integration).
 * Licensed under the GNU General Public License v3.0 (GPL-3.0).
 * References GGBondLab/OpenHC (https://github.com/GGBondLab/OpenHC) and
 * LinkeZhang/OpenHC (https://github.com/LinkeZhang/OpenHC).
 */
package com.shilapi.xcertplay.hicarreceiver

import android.view.KeyEvent

/**
 * Maps Android head-unit and steering-wheel [KeyEvent] codes to [HiCarWheelKey]
 * and OpenHC HID / vehicle control codes.
 */
object HiCarWheelKeyMapper {

    fun fromAndroidKeyCode(keyCode: Int): HiCarWheelKey? = when (keyCode) {
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
        KeyEvent.KEYCODE_MEDIA_PLAY,
        KeyEvent.KEYCODE_MEDIA_PAUSE,
        KeyEvent.KEYCODE_HEADSETHOOK -> HiCarWheelKey.PLAY_PAUSE

        KeyEvent.KEYCODE_MEDIA_NEXT -> HiCarWheelKey.NEXT
        KeyEvent.KEYCODE_MEDIA_PREVIOUS -> HiCarWheelKey.PREVIOUS

        KeyEvent.KEYCODE_VOICE_ASSIST,
        KeyEvent.KEYCODE_ASSIST,
        KeyEvent.KEYCODE_SEARCH -> HiCarWheelKey.VOICE_ASSISTANT

        KeyEvent.KEYCODE_CALL -> HiCarWheelKey.ANSWER_CALL
        KeyEvent.KEYCODE_ENDCALL -> HiCarWheelKey.HANG_UP
        KeyEvent.KEYCODE_VOLUME_UP -> HiCarWheelKey.VOLUME_UP
        KeyEvent.KEYCODE_VOLUME_DOWN -> HiCarWheelKey.VOLUME_DOWN
        KeyEvent.KEYCODE_BACK -> HiCarWheelKey.BACK
        KeyEvent.KEYCODE_HOME -> HiCarWheelKey.HOME
        else -> null
    }

    /**
     * Maps [HiCarWheelKey] to OpenHC / HiCar HID consumer control key code.
     */
    fun toOpenHcControlCode(key: HiCarWheelKey): Int = when (key) {
        HiCarWheelKey.PLAY_PAUSE -> 0x00CD
        HiCarWheelKey.NEXT -> 0x00B5
        HiCarWheelKey.PREVIOUS -> 0x00B6
        HiCarWheelKey.VOICE_ASSISTANT -> 0x00CF
        HiCarWheelKey.ANSWER_CALL -> 0x00B0
        HiCarWheelKey.HANG_UP -> 0x00B1
        HiCarWheelKey.VOLUME_UP -> 0x00E9
        HiCarWheelKey.VOLUME_DOWN -> 0x00EA
        HiCarWheelKey.BACK -> 0x0224
        HiCarWheelKey.HOME -> 0x0223
    }
}
