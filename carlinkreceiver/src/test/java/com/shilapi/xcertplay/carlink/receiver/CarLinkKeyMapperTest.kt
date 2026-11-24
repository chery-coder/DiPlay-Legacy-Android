package com.shilapi.xcertplay.carlink.receiver

import android.view.KeyEvent
import com.shilapi.xcertplay.carlink.contract.CarLinkKeyAction
import com.shilapi.xcertplay.carlink.contract.CarLinkKeyCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CarLinkKeyMapperTest {

    @Test
    fun mapsSteeringWheelMediaVoiceAndNavKeys() {
        assertEquals(CarLinkKeyCode.MEDIA_NEXT, CarLinkKeyMapper.fromAndroidKeyCode(KeyEvent.KEYCODE_MEDIA_NEXT))
        assertEquals(CarLinkKeyCode.MEDIA_PREVIOUS, CarLinkKeyMapper.fromAndroidKeyCode(KeyEvent.KEYCODE_MEDIA_PREVIOUS))
        assertEquals(CarLinkKeyCode.MEDIA_PLAY_PAUSE, CarLinkKeyMapper.fromAndroidKeyCode(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
        assertEquals(CarLinkKeyCode.MEDIA_PLAY_PAUSE, CarLinkKeyMapper.fromAndroidKeyCode(KeyEvent.KEYCODE_HEADSETHOOK))
        assertEquals(CarLinkKeyCode.VOICE_ASSIST, CarLinkKeyMapper.fromAndroidKeyCode(KeyEvent.KEYCODE_VOICE_ASSIST))
        assertEquals(CarLinkKeyCode.VOICE_ASSIST, CarLinkKeyMapper.fromAndroidKeyCode(KeyEvent.KEYCODE_SEARCH))
        assertEquals(CarLinkKeyCode.BACK, CarLinkKeyMapper.fromAndroidKeyCode(KeyEvent.KEYCODE_BACK))
        assertEquals(CarLinkKeyCode.HOME, CarLinkKeyMapper.fromAndroidKeyCode(KeyEvent.KEYCODE_HOME))
        assertEquals(CarLinkKeyCode.CALL_ANSWER, CarLinkKeyMapper.fromAndroidKeyCode(KeyEvent.KEYCODE_CALL))
        assertEquals(CarLinkKeyCode.CALL_END, CarLinkKeyMapper.fromAndroidKeyCode(KeyEvent.KEYCODE_ENDCALL))
        assertNull(CarLinkKeyMapper.fromAndroidKeyCode(KeyEvent.KEYCODE_VOLUME_UP))
    }

    @Test
    fun mapsKeyDownAndUpActions() {
        assertEquals(CarLinkKeyAction.DOWN, CarLinkKeyMapper.fromAndroidAction(KeyEvent.ACTION_DOWN))
        assertEquals(CarLinkKeyAction.UP, CarLinkKeyMapper.fromAndroidAction(KeyEvent.ACTION_UP))
        assertNull(CarLinkKeyMapper.fromAndroidAction(KeyEvent.ACTION_MULTIPLE))
    }
}
