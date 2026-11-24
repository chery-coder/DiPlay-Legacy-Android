package com.shilapi.xcertplay.carlink.receiver

import com.shilapi.xcertplay.carlink.contract.CarLinkTouchAction
import com.shilapi.xcertplay.carlink.contract.CarLinkTouchEvent
import com.shilapi.xcertplay.carlink.contract.CarLinkTouchPointer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class CarLinkUibcCodecTest {

    @Test
    fun roundTripsMultiTouchPinchEvent() {
        val original = CarLinkTouchEvent(
            action = CarLinkTouchAction.MOVE,
            actionIndex = 1,
            pointers = listOf(
                CarLinkTouchPointer(id = 0, x = 412, y = 318),
                CarLinkTouchPointer(id = 1, x = 860, y = 512),
                CarLinkTouchPointer(id = 2, x = 1024, y = 640),
            ),
            eventTimeMs = 987_654_321L,
        )

        val packet = CarLinkUibcCodec.encode(original)
        val decoded = CarLinkUibcCodec.decode(packet)

        assertNotNull(decoded)
        assertEquals(original, decoded)
    }

    @Test
    fun rejectsTruncatedOrMalformedPackets() {
        assertNull(CarLinkUibcCodec.decode(ByteArray(4)))
        val invalidCategory = ByteArray(20).apply { this[0] = 0x7F }
        assertNull(CarLinkUibcCodec.decode(invalidCategory))
    }
}
