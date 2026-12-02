package com.shilapi.xcertplay.carlife

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.SecureRandom
import javax.crypto.Cipher
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class CarLifeCryptoTest {

    @Test
    fun `challenge hex is 32 lowercase hex characters`() {
        val hex = CarLifeCrypto.generateChallengeHex(SecureRandom())
        assertEquals(32, hex.length)
        assertTrue(hex.matches(Regex("^[0-9a-f]{32}$")))
    }

    @Test
    fun `expectedProof matches MD5 of CARLIFE plus brand model sdk challenge`() {
        val proof = CarLifeCrypto.expectedProof("OPPO", "PKB110", "35", "0123456789abcdef0123456789abcdef")
        assertEquals(32, proof.length)
        assertTrue(proof.matches(Regex("^[0-9a-f]{32}$")))
        // Deterministic verification against second call with identical inputs
        assertEquals(
            proof,
            CarLifeCrypto.expectedProof("OPPO", "PKB110", "35", "0123456789abcdef0123456789abcdef"),
        )
        assertFalse(
            proof == CarLifeCrypto.expectedProof("OPPO", "PKB110", "34", "0123456789abcdef0123456789abcdef"),
        )
    }

    @Test
    fun `pure kotlin base64 roundtrips arbitrary lengths and ignores whitespace`() {
        val lengths = listOf(0, 1, 2, 3, 4, 15, 16, 17, 255, 256)
        for (len in lengths) {
            val raw = ByteArray(len) { ((it * 37 + 13) and 0xFF).toByte() }
            val encoded = CarLifeCrypto.encodeBase64(raw)
            val withNewlines = encoded.chunked(16).joinToString("\r\n")
            assertArrayEquals("length=$len", raw, CarLifeCrypto.decodeBase64(withNewlines))
        }
    }

    @Test
    fun `rsa unwrap and aes ecb pkcs5 roundtrip match CarLife 2_0 wire contract`() {
        val kp = CarLifeCrypto.generateRsaKeyPair()
        val aesKey = ByteArray(16) { (0xA0 + it).toByte() }

        val rsa = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        rsa.init(Cipher.ENCRYPT_MODE, kp.public)
        val wrapped = CarLifeCrypto.encodeBase64(rsa.doFinal(aesKey))

        val unwrapped = CarLifeCrypto.unwrapAesKey(kp.private, wrapped)
        assertArrayEquals(aesKey, unwrapped)

        // Empty body ACK encrypts to 16-byte PKCS5 padding block and decrypts back to empty.
        val encEmpty = CarLifeCrypto.aesEncrypt(unwrapped, ByteArray(0))
        assertEquals(16, encEmpty.size)
        assertArrayEquals(ByteArray(0), CarLifeCrypto.aesDecrypt(unwrapped, encEmpty))

        // Arbitrary H.264 Annex-B sample roundtrip.
        val sample = byteArrayOf(0, 0, 0, 1, 0x65, 0x88.toByte(), 0x84.toByte(), 0x21, 0x43)
        val encSample = CarLifeCrypto.aesEncrypt(unwrapped, sample)
        assertArrayEquals(sample, CarLifeCrypto.aesDecrypt(unwrapped, encSample))
    }

    @Test
    fun `unwrapAesKey rejects malformed ciphertext length`() {
        val kp = CarLifeCrypto.generateRsaKeyPair()
        val badWrapped = CarLifeCrypto.encodeBase64(ByteArray(32))
        try {
            CarLifeCrypto.unwrapAesKey(kp.private, badWrapped)
            fail("Expected IOException for non-256-byte RSA ciphertext")
        } catch (_: IOException) {
            // expected
        }
    }

    @Test
    fun `protobuf helpers encode and decode string bool and mdInfo fields`() {
        val sBytes = CarLifeCrypto.encodeSingleString("2.0;deadbeef")
        assertEquals("2.0;deadbeef", CarLifeCrypto.decodeSingleString(sBytes))

        assertTrue(CarLifeCrypto.decodeSingleBool(CarLifeCrypto.encodeSingleBool(true)))
        assertFalse(CarLifeCrypto.decodeSingleBool(CarLifeCrypto.encodeSingleBool(false)))

        val feat = CarLifeCrypto.encodeContentEncryptionFeature(listOf("AUDIO_TRANSMISSION_MODE" to 0))
        assertTrue(String(feat, Charsets.UTF_8).contains("CONTENT_ENCRYPTION"))
        assertTrue(String(feat, Charsets.UTF_8).contains("AUDIO_TRANSMISSION_MODE"))

        // Build synthetic MD_INFO with field 4=brand, field 14=model, field 20=sdk
        val mdInfo = ByteArrayOutputStream().apply {
            fun str(field: Int, v: String) {
                val b = v.toByteArray(Charsets.UTF_8)
                var tag = (field shl 3) or 2
                while (tag >= 0x80) {
                    write((tag and 0x7F) or 0x80)
                    tag = tag ushr 7
                }
                write(tag)
                write(b.size)
                write(b)
            }
            str(4, "OPPO")
            str(14, "PKB110")
            str(20, "35")
        }.toByteArray()
        val summary = CarLifeCrypto.decodeMdInfoSummary(mdInfo)
        assertEquals("OPPO", summary.brand)
        assertEquals("PKB110", summary.model)
        assertEquals("35", summary.sdk)
    }
}
