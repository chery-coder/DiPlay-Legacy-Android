package com.shilapi.xcertplay.browsercast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class BrowserCastWebSocketTest {

    @Test
    fun computesRfc6455TestVectorAcceptKey() {
        val key = "dGhlIHNhbXBsZSBub25jZQ=="
        assertEquals("s3pPLMBiTxaQ9kYGzzhZRbK+xOo=", BrowserCastWebSocket.computeAcceptKey(key))
    }

    @Test
    fun roundTripsMaskedAndExtendedFrames() {
        val shortPayload = """{"t":"key","code":"home"}""".toByteArray(Charsets.UTF_8)
        val mediumPayload = ByteArray(512) { (it and 0xff).toByte() }
        val out = ByteArrayOutputStream()
        val mask = byteArrayOf(0x12, 0x34, 0x56, 0x78)

        BrowserCastWebSocket.writeFrame(out, BrowserCastWebSocket.OPCODE_TEXT, shortPayload, mask)
        BrowserCastWebSocket.writeFrame(out, BrowserCastWebSocket.OPCODE_BINARY, mediumPayload, mask)

        val input = ByteArrayInputStream(out.toByteArray())
        val f1 = BrowserCastWebSocket.readFrame(input)
        val f2 = BrowserCastWebSocket.readFrame(input)
        assertNotNull(f1)
        assertNotNull(f2)
        assertEquals(BrowserCastWebSocket.OPCODE_TEXT, f1!!.opcode)
        assertTrue(shortPayload.contentEquals(f1.payload))
        assertEquals(BrowserCastWebSocket.OPCODE_BINARY, f2!!.opcode)
        assertTrue(mediumPayload.contentEquals(f2.payload))
    }

    @Test
    fun parsesTouchAndKeyCommandsAndClampsCoordinates() {
        val touchCmd = BrowserCastProtocol.parseClientCommand(
            """{"t":"touch","action":"move","pointers":[{"id":0,"x":1.4,"y":-0.2,"down":true},{"id":1,"x":0.5,"y":0.6,"down":true}]}""",
        ) as? BrowserCastClientCommand.Touch
        assertNotNull(touchCmd)
        assertEquals(BrowserCastTouchAction.MOVE, touchCmd!!.event.action)
        assertEquals(2, touchCmd.event.pointers.size)
        assertEquals(1.0, touchCmd.event.pointers[0].x, 0.0001)
        assertEquals(0.0, touchCmd.event.pointers[0].y, 0.0001)
        assertEquals(0.5, touchCmd.event.pointers[1].x, 0.0001)

        val keyCmd = BrowserCastProtocol.parseClientCommand("""{"t":"key","code":"voice"}""") as? BrowserCastClientCommand.Key
        assertNotNull(keyCmd)
        assertEquals(BrowserCastKey.VOICE, keyCmd!!.key)

        assertEquals(BrowserCastClientCommand.RequestKeyframe, BrowserCastProtocol.parseClientCommand("""{"t":"req_idr"}"""))
        assertNull(BrowserCastProtocol.parseClientCommand("""{"t":"unknown"}"""))
    }
}
