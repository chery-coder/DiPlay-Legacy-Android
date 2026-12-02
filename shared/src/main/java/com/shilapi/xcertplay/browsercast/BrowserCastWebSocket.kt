package com.shilapi.xcertplay.browsercast

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/**
 * Minimal, pure-Kotlin RFC 6455 WebSocket handshake and frame codec.
 *
 * Compatible with Android 4.2 (API 17+) and plain JVM tests — avoids `java.util.Base64` (API 26+).
 */
object BrowserCastWebSocket {

    const val OPCODE_TEXT = 0x1
    const val OPCODE_BINARY = 0x2
    const val OPCODE_CLOSE = 0x8
    const val OPCODE_PING = 0x9
    const val OPCODE_PONG = 0xA

    private const val WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
    private const val BASE64_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    data class WsFrame(
        val fin: Boolean,
        val opcode: Int,
        val payload: ByteArray,
    )

    fun computeAcceptKey(secWebSocketKey: String): String {
        val digest = MessageDigest.getInstance("SHA-1")
            .digest((secWebSocketKey.trim() + WS_GUID).toByteArray(Charsets.US_ASCII))
        return encodeBase64(digest)
    }

    fun encodeBase64(input: ByteArray): String {
        if (input.isEmpty()) return ""
        val out = StringBuilder(((input.size + 2) / 3) * 4)
        var i = 0
        while (i < input.size) {
            val b0 = input[i++].toInt() and 0xff
            val hasB1 = i < input.size
            val b1 = if (hasB1) input[i++].toInt() and 0xff else 0
            val hasB2 = i < input.size
            val b2 = if (hasB2) input[i++].toInt() and 0xff else 0

            val triple = (b0 shl 16) or (b1 shl 8) or b2
            out.append(BASE64_ALPHABET[(triple ushr 18) and 0x3f])
            out.append(BASE64_ALPHABET[(triple ushr 12) and 0x3f])
            out.append(if (hasB1) BASE64_ALPHABET[(triple ushr 6) and 0x3f] else '=')
            out.append(if (hasB2) BASE64_ALPHABET[triple and 0x3f] else '=')
        }
        return out.toString()
    }

    @Throws(IOException::class)
    fun readFrame(input: InputStream, maxPayloadBytes: Int = 64 * 1024): WsFrame? {
        val b0 = input.read()
        if (b0 < 0) return null
        val b1 = input.read()
        if (b1 < 0) throw EOFException("unexpected EOF reading WebSocket header")

        val fin = (b0 and 0x80) != 0
        val opcode = b0 and 0x0f
        val masked = (b1 and 0x80) != 0
        var length = (b1 and 0x7f).toLong()

        if (length == 126L) {
            val lenBytes = readExact(input, 2)
            length = (((lenBytes[0].toInt() and 0xff) shl 8) or (lenBytes[1].toInt() and 0xff)).toLong()
        } else if (length == 127L) {
            val lenBytes = readExact(input, 8)
            var v = 0L
            for (k in 0 until 8) {
                v = (v shl 8) or (lenBytes[k].toInt() and 0xff).toLong()
            }
            length = v
        }

        if (length < 0 || length > maxPayloadBytes) {
            throw IOException("WebSocket frame length $length exceeds limit $maxPayloadBytes")
        }

        val maskKey = if (masked) readExact(input, 4) else null
        val payload = readExact(input, length.toInt())
        if (maskKey != null) {
            for (i in payload.indices) {
                payload[i] = (payload[i].toInt() xor (maskKey[i and 3].toInt() and 0xff)).toByte()
            }
        }
        return WsFrame(fin = fin, opcode = opcode, payload = payload)
    }

    @Throws(IOException::class)
    fun writeFrame(output: OutputStream, opcode: Int, payload: ByteArray, maskKey: ByteArray? = null) {
        val len = payload.size
        val headerSize = when {
            len <= 125 -> 2
            len <= 65535 -> 4
            else -> 10
        } + if (maskKey != null) 4 else 0

        val frame = ByteArray(headerSize + len)
        frame[0] = (0x80 or (opcode and 0x0f)).toByte()
        val maskBit = if (maskKey != null) 0x80 else 0
        var pos = 2
        when {
            len <= 125 -> {
                frame[1] = (maskBit or len).toByte()
            }
            len <= 65535 -> {
                frame[1] = (maskBit or 126).toByte()
                frame[2] = ((len ushr 8) and 0xff).toByte()
                frame[3] = (len and 0xff).toByte()
                pos = 4
            }
            else -> {
                frame[1] = (maskBit or 127).toByte()
                val l = len.toLong()
                for (k in 0 until 8) {
                    frame[2 + k] = ((l ushr ((7 - k) * 8)) and 0xffL).toByte()
                }
                pos = 10
            }
        }
        if (maskKey != null) {
            System.arraycopy(maskKey, 0, frame, pos, 4)
            pos += 4
            for (i in 0 until len) {
                frame[pos + i] = (payload[i].toInt() xor (maskKey[i and 3].toInt() and 0xff)).toByte()
            }
        } else if (len > 0) {
            System.arraycopy(payload, 0, frame, pos, len)
        }
        output.write(frame)
        output.flush()
    }

    private fun readExact(input: InputStream, size: Int): ByteArray {
        val out = ByteArray(size)
        var offset = 0
        while (offset < size) {
            val read = input.read(out, offset, size - offset)
            if (read < 0) throw EOFException("unexpected EOF ($offset/$size)")
            offset += read
        }
        return out
    }
}
