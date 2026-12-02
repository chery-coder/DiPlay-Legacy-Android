package com.shilapi.xcertplay.browsercast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class BrowserCastServerTest {

    @Test
    fun servesHttpPageAndWebSocketStreamingWithReverseTouch() {
        val touches = CopyOnWriteArrayList<BrowserCastTouchEvent>()
        val keys = CopyOnWriteArrayList<BrowserCastKey>()
        val clientConnected = CountDownLatch(1)
        val idrRequested = CountDownLatch(1)
        val touchReceived = CountDownLatch(1)
        val keyReceived = CountDownLatch(1)

        val server = BrowserCastServer(
            requestedPort = 0,
            listener = object : BrowserCastServer.Listener {
                override fun onClientCountChanged(count: Int) {
                    if (count == 1) clientConnected.countDown()
                }

                override fun onTouchCommand(event: BrowserCastTouchEvent) {
                    touches.add(event)
                    touchReceived.countDown()
                }

                override fun onKeyCommand(key: BrowserCastKey) {
                    keys.add(key)
                    keyReceived.countDown()
                }

                override fun onRequestKeyframe() {
                    idrRequested.countDown()
                }
            },
        )
        val port = server.start()
        try {
            server.updateStatus(
                BrowserCastStatus(
                    active = true,
                    protocolId = "samsung_carlink",
                    protocolLabel = "三星车联",
                    platform = BrowserCastPlatform.ANDROID,
                    videoWidth = 1280,
                    videoHeight = 720,
                    videoSupported = true,
                    audioAvailable = true,
                ),
            )

            // 1. Verify GET / returns HTML player with touch reverse control script.
            Socket("127.0.0.1", port).use { http ->
                val out = http.getOutputStream()
                out.write("GET / HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
                out.flush()
                val htmlResponse = http.getInputStream().bufferedReader(Charsets.UTF_8).readText()
                assertTrue(htmlResponse.contains("200 OK"))
                assertTrue(htmlResponse.contains("MediaSource"))
                assertTrue(htmlResponse.contains("/ws"))
            }

            // 2. Verify GET /api/status returns active JSON status.
            Socket("127.0.0.1", port).use { http ->
                val out = http.getOutputStream()
                out.write("GET /api/status HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
                out.flush()
                val statusResponse = http.getInputStream().bufferedReader(Charsets.UTF_8).readText()
                assertTrue(statusResponse.contains("samsung_carlink"))
                assertTrue(statusResponse.contains("\"active\":true"))
            }

            // 3. Upgrade /ws to WebSocket, receive status + init + IDR frame, and send touch + key back.
            Socket("127.0.0.1", port).use { ws ->
                ws.soTimeout = 4000
                val out = ws.getOutputStream()
                val input = BufferedInputStream(ws.getInputStream())
                val handshake = "GET /ws HTTP/1.1\r\n" +
                    "Host: 127.0.0.1:$port\r\n" +
                    "Upgrade: websocket\r\n" +
                    "Connection: Upgrade\r\n" +
                    "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n" +
                    "Sec-WebSocket-Version: 13\r\n\r\n"
                out.write(handshake.toByteArray(Charsets.US_ASCII))
                out.flush()

                val respHeader = readUntilDoubleCrlf(input)
                assertTrue(respHeader.contains("101 Switching Protocols"))
                assertTrue(respHeader.contains("s3pPLMBiTxaQ9kYGzzhZRbK+xOo="))
                assertTrue(clientConnected.await(2, TimeUnit.SECONDS))
                assertTrue(idrRequested.await(2, TimeUnit.SECONDS))

                // First server frame is initial status text.
                val statusFrame = BrowserCastWebSocket.readFrame(input)
                assertNotNull(statusFrame)
                assertEquals(BrowserCastWebSocket.OPCODE_TEXT, statusFrame!!.opcode)
                assertTrue(String(statusFrame.payload, Charsets.UTF_8).contains("samsung_carlink"))

                // Push Annex-B SPS + PPS + IDR and confirm client receives Init(0x01) + Media(0x02).
                val annexB = byteArrayOf(
                    0, 0, 0, 1, 0x67, 0x64, 0x00, 0x28, 0xac.toByte(),
                    0, 0, 0, 1, 0x68, 0xee.toByte(), 0x3c, 0x80.toByte(),
                    0, 0, 0, 1, 0x65, 0x88.toByte(), 0x84.toByte(), 0x21,
                )
                server.publishAnnexBFrame(annexB, 1280, 720)

                // Read until binary init + binary media frames arrive (status update text may precede init).
                var sawInit = false
                var sawMedia = false
                val deadline = System.currentTimeMillis() + 3000
                while (System.currentTimeMillis() < deadline && !(sawInit && sawMedia)) {
                    val frame = BrowserCastWebSocket.readFrame(input) ?: break
                    if (frame.opcode == BrowserCastWebSocket.OPCODE_BINARY && frame.payload.isNotEmpty()) {
                        when (frame.payload[0]) {
                            BrowserCastProtocol.BIN_VIDEO_INIT -> sawInit = true
                            BrowserCastProtocol.BIN_VIDEO_MEDIA -> sawMedia = true
                        }
                    }
                }
                assertTrue("Client must receive fMP4 init segment", sawInit)
                assertTrue("Client must receive fMP4 IDR media segment", sawMedia)

                // Send touch and key commands from browser client to server.
                val mask = byteArrayOf(0x31, 0x41, 0x59, 0x26)
                BrowserCastWebSocket.writeFrame(
                    out,
                    BrowserCastWebSocket.OPCODE_TEXT,
                    """{"t":"touch","action":"down","pointers":[{"id":0,"x":0.25,"y":0.75,"down":true}]}""".toByteArray(Charsets.UTF_8),
                    mask,
                )
                BrowserCastWebSocket.writeFrame(
                    out,
                    BrowserCastWebSocket.OPCODE_TEXT,
                    """{"t":"key","code":"nav"}""".toByteArray(Charsets.UTF_8),
                    mask,
                )
                assertTrue(touchReceived.await(2, TimeUnit.SECONDS))
                assertTrue(keyReceived.await(2, TimeUnit.SECONDS))
                assertEquals(BrowserCastTouchAction.DOWN, touches.first().action)
                assertEquals(0.25, touches.first().pointers.first().x, 0.001)
                assertEquals(BrowserCastKey.NAV, keys.first())
            }
        } finally {
            server.stop()
        }
    }

    private fun readUntilDoubleCrlf(input: BufferedInputStream): String {
        val sb = StringBuilder()
        while (true) {
            val ch = input.read()
            if (ch < 0) break
            sb.append(ch.toChar())
            if (sb.endsWith("\r\n\r\n")) break
        }
        return sb.toString()
    }
}
