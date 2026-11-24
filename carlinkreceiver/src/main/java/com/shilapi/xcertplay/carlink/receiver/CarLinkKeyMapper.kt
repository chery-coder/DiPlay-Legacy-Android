/*
 * Copyright (C) 2026 DiPlay Contributors
 *
 * This file is part of DiPlay's ICCOA CarLink receiver module (:carlinkreceiver),
 * licensed under the GNU Affero General Public License v3.0 (AGPL-3.0).
 * Informed by PiggyBackBayonet/MiAuto (AGPL-3.0).
 */
package com.shilapi.xcertplay.carlink.receiver

import android.view.KeyEvent
import com.shilapi.xcertplay.carlink.contract.CarLinkKeyAction
import com.shilapi.xcertplay.carlink.contract.CarLinkKeyCode

/**
 * Maps Android steering-wheel and cockpit [KeyEvent] codes to canonical [CarLinkKeyCode]s.
 */
object CarLinkKeyMapper {

    fun fromAndroidKeyCode(keyCode: Int): CarLinkKeyCode? = when (keyCode) {
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
        KeyEvent.KEYCODE_MEDIA_PLAY,
        KeyEvent.KEYCODE_MEDIA_PAUSE,
        KeyEvent.KEYCODE_HEADSETHOOK,
        -> CarLinkKeyCode.MEDIA_PLAY_PAUSE

        KeyEvent.KEYCODE_MEDIA_NEXT -> CarLinkKeyCode.MEDIA_NEXT
        KeyEvent.KEYCODE_MEDIA_PREVIOUS -> CarLinkKeyCode.MEDIA_PREVIOUS

        KeyEvent.KEYCODE_VOICE_ASSIST,
        KeyEvent.KEYCODE_ASSIST,
        KeyEvent.KEYCODE_SEARCH,
        -> CarLinkKeyCode.VOICE_ASSIST

        KeyEvent.KEYCODE_BACK -> CarLinkKeyCode.BACK
        KeyEvent.KEYCODE_HOME -> CarLinkKeyCode.HOME
        KeyEvent.KEYCODE_CALL -> CarLinkKeyCode.CALL_ANSWER
        KeyEvent.KEYCODE_ENDCALL -> CarLinkKeyCode.CALL_END

        KeyEvent.KEYCODE_DPAD_UP -> CarLinkKeyCode.DPAD_UP
        KeyEvent.KEYCODE_DPAD_DOWN -> CarLinkKeyCode.DPAD_DOWN
        KeyEvent.KEYCODE_DPAD_LEFT -> CarLinkKeyCode.DPAD_LEFT
        KeyEvent.KEYCODE_DPAD_RIGHT -> CarLinkKeyCode.DPAD_RIGHT
        KeyEvent.KEYCODE_DPAD_CENTER,
        KeyEvent.KEYCODE_ENTER,
        -> CarLinkKeyCode.DPAD_CENTER

        else -> null
    }

    fun fromAndroidAction(action: Int): CarLinkKeyAction? = when (action) {
        KeyEvent.ACTION_DOWN -> CarLinkKeyAction.DOWN
        KeyEvent.ACTION_UP -> CarLinkKeyAction.UP
        else -> null
    }
}
