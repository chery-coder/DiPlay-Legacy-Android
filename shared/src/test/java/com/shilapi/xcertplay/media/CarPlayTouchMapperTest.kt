package com.shilapi.xcertplay.media

import android.view.MotionEvent
import com.shilapi.xcertplay.airplay.AirPlayHid
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class CarPlayTouchMapperTest {
    private val content = CarPlayVideoLayout.fit(1920, 990, 1920, 942)

    @Test fun contentCornersMapToCanvasCorners() {
        contact(MotionEvent.ACTION_DOWN, content.left, content.top).let {
            assertEquals(0.0, it.x, 1e-6)
            assertEquals(0.0, it.y, 1e-6)
            assertTrue(it.down)
        }
        contact(MotionEvent.ACTION_UP, content.left + content.width, content.top + content.height).let {
            assertEquals(1.0, it.x, 1e-6)
            assertEquals(1.0, it.y, 1e-6)
            assertFalse(it.down)
        }
    }

    @Test fun centreRemainsCentred() {
        contact(MotionEvent.ACTION_MOVE, 960f, 471f).let {
            assertEquals(0.5, it.x, 1e-6)
            assertEquals(0.5, it.y, 1e-6)
        }
    }

    @Test fun dragIntoABarClampsToTheCanvasEdge() {
        assertEquals(0.0, contact(MotionEvent.ACTION_MOVE, 0f, 471f).x, 1e-6)
        assertEquals(1.0, contact(MotionEvent.ACTION_MOVE, 1920f, 471f).x, 1e-6)
    }

    @Test fun cancelInABarReleasesTheContact() {
        assertFalse(contact(MotionEvent.ACTION_CANCEL, 0f, 471f).down)
    }

    @Test fun fullViewOverloadKeepsExistingCoordinates() {
        val event = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 480f, 247.5f, 0)
        try {
            val contact = CarPlayTouchMapper.contacts(event, 1920, 990).single()
            assertEquals(0.25, contact.x, 1e-6)
            assertEquals(0.25, contact.y, 1e-6)
        } finally {
            event.recycle()
        }
    }

    @Test fun survivingFingerKeepsItsHidSlotWhenAndroidRenumbersPointers() {
        val gesture = CarPlayTouchMapper.Gesture()
        fun flags(action: Int, vararg ids: Int): String {
            val event = MotionEvent.obtain(
                1, 2, action, ids.size,
                Array(ids.size) { i -> MotionEvent.PointerProperties().apply {
                    id = ids[i]; toolType = MotionEvent.TOOL_TYPE_FINGER
                } },
                Array(ids.size) { i -> MotionEvent.PointerCoords().apply { x = ids[i] * 10f; y = 70f } },
                0, 0, 1f, 1f, 0, 0, 0, 0,
            )
            return try {
                val report = AirPlayHid.touchReport(gesture.contacts(event, content))
                "${report[1]}${report[7]}"
            } finally {
                event.recycle()
            }
        }

        val second = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
        assertEquals("10", flags(MotionEvent.ACTION_DOWN, 7))
        assertEquals("11", flags(MotionEvent.ACTION_POINTER_DOWN or second, 7, 11))
        assertEquals("01", flags(MotionEvent.ACTION_POINTER_UP, 7, 11))
        assertEquals("01", flags(MotionEvent.ACTION_MOVE, 11))
        assertEquals("11", flags(MotionEvent.ACTION_POINTER_DOWN or second, 11, 14))
        assertEquals("01", flags(MotionEvent.ACTION_POINTER_UP or second, 11, 14))
        assertEquals("00", flags(MotionEvent.ACTION_CANCEL, 11))
        assertEquals("10", flags(MotionEvent.ACTION_DOWN, 11))
        assertEquals("00", flags(MotionEvent.ACTION_UP, 11))
    }

    private fun contact(action: Int, x: Float, y: Float) = MotionEvent.obtain(0, 0, action, x, y, 0).let {
        try {
            CarPlayTouchMapper.contacts(it, content).single()
        } finally {
            it.recycle()
        }
    }
}
