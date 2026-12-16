package io.github.gcbond.openhc.core.auth.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HiCarAesGcmTest {
    private fun hex(value: String): ByteArray = value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test fun standardGcmVectorWithAadAndPartialBlock() {
        val key = hex("feffe9928665731c6d6a8f9467308308")
        val nonce = hex("cafebabefacedbaddecaf888")
        val aad = hex("feedfacedeadbeeffeedfacedeadbeefabaddad2")
        val plaintext = hex(
            "d9313225f88406e5a55909c5aff5269a86a7a9531534f7da2e4c303d8a318a72" +
                "1c3c0c95956809532fcf0e2449a6b525b16aedf5aa0de657ba637b39",
        )
        val sealed = hex(
            "42831ec2217774244b7221b784d0d49ce3aa212f2c02a4e035c17e2329aca12e" +
                "21d514b25466931c7d8f6a5aac84aa051ba30b396a0aac973d58e091" +
                "5bc94fbc3221a5db94fae95ae7121a47",
        )
        assertArrayEquals(sealed, AesGcm.encrypt(key, nonce, aad, plaintext))
        assertArrayEquals(plaintext, AesGcm.decrypt(key, nonce, aad, sealed))
        assertNull(AesGcm.decrypt(key, nonce, byteArrayOf(), sealed))
        assertNull(AesGcm.decrypt(key, nonce, aad, sealed.copyOf(sealed.size - 1)))
        assertNull(AesGcm.decrypt(key, nonce, aad, sealed.clone().apply { this[lastIndex] = 0 }))
        assertNull(AesGcm.decrypt(key, nonce, aad, sealed.clone().apply { this[0] = 0 }))
    }

    @Test fun supportsAllHandshakeKeySizesAndRejectsInvalidInputs() {
        val nonce = ByteArray(12)
        val aad = ByteArray(0)
        for (size in listOf(16, 24, 32)) {
            val key = ByteArray(size)
            val plain = ByteArray(257) { it.toByte() }
            val sealed = AesGcm.encrypt(key, nonce, aad, plain)
            assertArrayEquals(plain, AesGcm.decrypt(key, nonce, aad, sealed))
            assertNull(AesGcm.decrypt(key, nonce.clone().apply { this[0] = 1 }, aad, sealed))
            assertNull(AesGcm.decrypt(key, nonce, aad, sealed.copyOf(AesGcm.TAG_LENGTH - 1)))
            assertNull(AesGcm.decrypt(ByteArray(15), nonce, aad, sealed))
            assertNull(AesGcm.decrypt(key, ByteArray(0), aad, sealed))
        }
    }
}
