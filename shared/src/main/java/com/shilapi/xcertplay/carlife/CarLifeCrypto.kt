package com.shilapi.xcertplay.carlife

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/**
 * CarLife 2.0 authentication & content-encryption primitives (compatible with OPPO Car+ 8.6.8+,
 * CarWith, Samsung CarLink, and Baidu CarLife+ local loopback on 127.0.0.1).
 *
 * Pure JVM/Kotlin implementation — no `java.util.Base64` or Android API > 17 dependencies.
 */
object CarLifeCrypto {

    data class MdInfoSummary(
        val brand: String,
        val model: String,
        val sdk: String,
    )

    private const val BASE64_ALPHABET =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    private val BASE64_DECODE = IntArray(128) { -1 }.apply {
        for (i in BASE64_ALPHABET.indices) {
            this[BASE64_ALPHABET[i].code] = i
        }
    }

    /** Generates a 16-byte random challenge encoded as 32 lowercase hex characters. */
    fun generateChallengeHex(random: SecureRandom = SecureRandom()): String {
        val rnd = ByteArray(16)
        random.nextBytes(rnd)
        return toLowerHex(rnd)
    }

    /**
     * Computes the expected CarLife 2.0 phone proof:
     * `lower_hex(MD5("CARLIFE" + brand + model + sdk + challengeHex))`.
     */
    fun expectedProof(brand: String, model: String, sdk: String, challengeHex: String): String {
        val md = MessageDigest.getInstance("MD5")
        md.update("CARLIFE".toByteArray(Charsets.US_ASCII))
        md.update(brand.toByteArray(Charsets.UTF_8))
        md.update(model.toByteArray(Charsets.UTF_8))
        md.update(sdk.toByteArray(Charsets.UTF_8))
        md.update(challengeHex.toByteArray(Charsets.UTF_8))
        return toLowerHex(md.digest())
    }

    /** Generates a fresh RSA-2048 key pair for CarLife 2.0 AES key negotiation. */
    fun generateRsaKeyPair(): KeyPair {
        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048)
        return kpg.generateKeyPair()
    }

    /** Unwraps the Base64-encoded RSA/ECB/PKCS1Padding AES key sent in `MD_AES_KEY`. */
    @Throws(IOException::class)
    fun unwrapAesKey(privateKey: PrivateKey, wrappedBase64: String): ByteArray {
        val cipherText = decodeBase64(wrappedBase64)
        if (cipherText.size != 256) {
            throw IOException("Unexpected RSA ciphertext length: ${cipherText.size}")
        }
        val key = try {
            val rsa = Cipher.getInstance("RSA/ECB/PKCS1Padding")
            rsa.init(Cipher.DECRYPT_MODE, privateKey)
            rsa.doFinal(cipherText)
        } catch (e: Exception) {
            throw IOException("RSA unwrap failed: ${e.message}", e)
        }
        if (key.size != 16 && key.size != 24 && key.size != 32) {
            throw IOException("Unexpected AES key length: ${key.size}")
        }
        return key
    }

    /** Encrypts a frame payload using AES/ECB/PKCS5Padding (headers remain plaintext). */
    @Throws(IOException::class)
    fun aesEncrypt(aesKey: ByteArray, plaintext: ByteArray): ByteArray =
        aesTransform(Cipher.ENCRYPT_MODE, aesKey, plaintext)

    /** Decrypts a frame payload using AES/ECB/PKCS5Padding. */
    @Throws(IOException::class)
    fun aesDecrypt(aesKey: ByteArray, ciphertext: ByteArray): ByteArray =
        aesTransform(Cipher.DECRYPT_MODE, aesKey, ciphertext)

    private fun aesTransform(mode: Int, aesKey: ByteArray, input: ByteArray): ByteArray {
        return try {
            val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
            cipher.init(mode, SecretKeySpec(aesKey, "AES"))
            cipher.doFinal(input)
        } catch (e: Exception) {
            throw IOException("AES transform failed: ${e.message}", e)
        }
    }

    /** Pure-Kotlin RFC 4648 Base64 encoder (safe on Android API 17+). */
    fun encodeBase64(data: ByteArray): String {
        if (data.isEmpty()) return ""
        val out = StringBuilder(((data.size + 2) / 3) * 4)
        var i = 0
        while (i < data.size) {
            val b0 = data[i++].toInt() and 0xFF
            val hasB1 = i < data.size
            val b1 = if (hasB1) data[i++].toInt() and 0xFF else 0
            val hasB2 = i < data.size
            val b2 = if (hasB2) data[i++].toInt() and 0xFF else 0

            val triple = (b0 shl 16) or (b1 shl 8) or b2
            out.append(BASE64_ALPHABET[(triple ushr 18) and 0x3F])
            out.append(BASE64_ALPHABET[(triple ushr 12) and 0x3F])
            out.append(if (hasB1) BASE64_ALPHABET[(triple ushr 6) and 0x3F] else '=')
            out.append(if (hasB2) BASE64_ALPHABET[triple and 0x3F] else '=')
        }
        return out.toString()
    }

    /** Pure-Kotlin RFC 4648 Base64 decoder (ignores ASCII whitespace, safe on Android API 17+). */
    @Throws(IOException::class)
    fun decodeBase64(text: String): ByteArray {
        val clean = StringBuilder(text.length)
        for (ch in text) {
            if (!ch.isWhitespace()) clean.append(ch)
        }
        if (clean.isEmpty()) return ByteArray(0)
        if (clean.length % 4 != 0) {
            throw IOException("Invalid Base64 length: ${clean.length}")
        }
        val out = ByteArrayOutputStream((clean.length / 4) * 3)
        var i = 0
        while (i < clean.length) {
            val c0 = decodeBase64Char(clean[i++])
            val c1 = decodeBase64Char(clean[i++])
            val ch2 = clean[i++]
            val ch3 = clean[i++]
            val pad2 = ch2 == '='
            val pad3 = ch3 == '='
            val c2 = if (pad2) 0 else decodeBase64Char(ch2)
            val c3 = if (pad3) 0 else decodeBase64Char(ch3)

            val triple = (c0 shl 18) or (c1 shl 12) or (c2 shl 6) or c3
            out.write((triple ushr 16) and 0xFF)
            if (!pad2) out.write((triple ushr 8) and 0xFF)
            if (!pad3) out.write(triple and 0xFF)
        }
        return out.toByteArray()
    }

    private fun decodeBase64Char(ch: Char): Int {
        val code = ch.code
        val v = if (code in 0..127) BASE64_DECODE[code] else -1
        if (v < 0) throw IOException("Invalid Base64 char: $ch")
        return v
    }

    /** Encodes protobuf `{ 1: string value }`. */
    fun encodeSingleString(value: String): ByteArray {
        val out = ByteArrayOutputStream()
        writeStringField(out, 1, value)
        return out.toByteArray()
    }

    /** Decodes field 1 string from a protobuf message. */
    fun decodeSingleString(payload: ByteArray): String? = readStringField(payload, 1)

    /** Encodes protobuf `{ 1: bool value }`. */
    fun encodeSingleBool(value: Boolean): ByteArray {
        val out = ByteArrayOutputStream()
        writeVarint(out, (1 shl 3) or 0)
        writeVarint(out, if (value) 1 else 0)
        return out.toByteArray()
    }

    /** Decodes field 1 bool from a protobuf message. */
    fun decodeSingleBool(payload: ByteArray, defaultValue: Boolean = true): Boolean {
        val v = readVarintField(payload, 1) ?: return defaultValue
        return v != 0L
    }

    /**
     * Decodes `MD_INFO` fields used in CarLife 2.0 proof computation:
     * field 4 = brand, field 14 = model, field 20 = sdk.
     */
    fun decodeMdInfoSummary(payload: ByteArray): MdInfoSummary = MdInfoSummary(
        brand = readStringField(payload, 4).orEmpty(),
        model = readStringField(payload, 14).orEmpty(),
        sdk = readStringField(payload, 20).orEmpty(),
    )

    /** Encodes CarLife 2.0 `HU_FEATURE_CONFIG_RESPONSE_V2` declaring `CONTENT_ENCRYPTION=1`. */
    fun encodeContentEncryptionFeature(extra: List<Pair<String, Int>> = emptyList()): ByteArray {
        val entries = buildList {
            add("CONTENT_ENCRYPTION" to 1)
            for (pair in extra) {
                if (pair.first != "CONTENT_ENCRYPTION") add(pair)
            }
        }
        val out = ByteArrayOutputStream()
        writeVarint(out, (1 shl 3) or 0)
        writeVarint(out, entries.size)
        for ((k, v) in entries) {
            val item = ByteArrayOutputStream()
            writeStringField(item, 1, k)
            writeVarint(item, (2 shl 3) or 0)
            writeVarint(item, v)
            val bytes = item.toByteArray()
            writeVarint(out, (2 shl 3) or 2)
            writeVarint(out, bytes.size)
            out.write(bytes)
        }
        return out.toByteArray()
    }

    private fun toLowerHex(bytes: ByteArray): String {
        val hex = "0123456789abcdef"
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            sb.append(hex[v ushr 4])
            sb.append(hex[v and 0x0F])
        }
        return sb.toString()
    }

    private fun writeStringField(out: ByteArrayOutputStream, fieldNumber: Int, value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        writeVarint(out, (fieldNumber shl 3) or 2)
        writeVarint(out, bytes.size)
        out.write(bytes)
    }

    private fun writeVarint(out: ByteArrayOutputStream, value: Int) {
        var v = value.toLong() and 0xFFFFFFFFL
        while (v >= 0x80L) {
            out.write(((v and 0x7FL) or 0x80L).toInt())
            v = v ushr 7
        }
        out.write(v.toInt())
    }

    private fun readStringField(payload: ByteArray, targetField: Int): String? {
        var idx = 0
        while (idx < payload.size) {
            val (tag, next) = readVarint(payload, idx) ?: return null
            idx = next
            val fieldNum = (tag ushr 3).toInt()
            val wireType = (tag and 0x7L).toInt()
            when (wireType) {
                0 -> {
                    val (_, after) = readVarint(payload, idx) ?: return null
                    idx = after
                }
                1 -> idx += 8
                2 -> {
                    val (lenLong, afterLen) = readVarint(payload, idx) ?: return null
                    val len = lenLong.toInt()
                    if (len < 0 || afterLen + len > payload.size) return null
                    if (fieldNum == targetField) {
                        return String(payload, afterLen, len, Charsets.UTF_8)
                    }
                    idx = afterLen + len
                }
                5 -> idx += 4
                else -> return null
            }
        }
        return null
    }

    private fun readVarintField(payload: ByteArray, targetField: Int): Long? {
        var idx = 0
        while (idx < payload.size) {
            val (tag, next) = readVarint(payload, idx) ?: return null
            idx = next
            val fieldNum = (tag ushr 3).toInt()
            val wireType = (tag and 0x7L).toInt()
            when (wireType) {
                0 -> {
                    val (v, after) = readVarint(payload, idx) ?: return null
                    if (fieldNum == targetField) return v
                    idx = after
                }
                1 -> idx += 8
                2 -> {
                    val (lenLong, afterLen) = readVarint(payload, idx) ?: return null
                    val len = lenLong.toInt()
                    if (len < 0 || afterLen + len > payload.size) return null
                    idx = afterLen + len
                }
                5 -> idx += 4
                else -> return null
            }
        }
        return null
    }

    private fun readVarint(data: ByteArray, start: Int): Pair<Long, Int>? {
        var result = 0L
        var shift = 0
        var idx = start
        while (idx < data.size && shift < 64) {
            val b = data[idx++].toInt() and 0xFF
            result = result or ((b and 0x7F).toLong() shl shift)
            if ((b and 0x80) == 0) return result to idx
            shift += 7
        }
        return null
    }
}
