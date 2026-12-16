package com.shilapi.xcertplay

import com.shilapi.xcertplay.aap.AapMessage
import com.shilapi.xcertplay.aap.AapTlsStream
import com.shilapi.xcertplay.aap.HeadUnitCertificate
import com.shilapi.xcertplay.aap.LoopbackTransport
import com.shilapi.xcertplay.aap.phone.PhoneTlsStream
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Runs both production TLS endpoints on-device, without USB hardware or network access. */
class AapLegacyProjectionTlsTest {
    @Test
    fun mutualTlsExchangesEncryptedFramesAndRejectsAChangedPhoneFingerprint() {
        val unit = HeadUnitCertificate.generate(commonName = "DiPlay unit")
        val phone = HeadUnitCertificate.generate(commonName = "DiPlay phone")
        val pool = Executors.newFixedThreadPool(2)
        try {
            for (pin in listOf(null, phone.fingerprint, unit.fingerprint)) {
                val (a, b) = LoopbackTransport.pair()
                val client = AapTlsStream(a, unit.keyPair, unit.certificate, pin)
                val server = PhoneTlsStream(b, phone.keyPair, phone.certificate)
                try {
                    val peer = pool.submit(Callable {
                        try {
                            server.handshake()
                        } catch (error: Throwable) {
                            b.close()
                            throw error
                        }
                    })
                    val connection = pool.submit(Callable { client.handshake() })
                    try {
                        connection.get(30, TimeUnit.SECONDS)
                        if (pin == unit.fingerprint) fail("a changed phone fingerprint was accepted")
                    } catch (error: ExecutionException) {
                        val cause = error.cause
                        if (pin != unit.fingerprint || cause !is SSLException ||
                            cause.message?.contains("phone certificate changed") != true
                        ) throw error
                        assertFalse(client.established)
                    }
                    peer.get(30, TimeUnit.SECONDS)
                    assertEquals(unit.fingerprint, server.headUnitFingerprint)
                    assertEquals(phone.fingerprint, client.phoneFingerprint)
                    if (pin == unit.fingerprint) continue
                    assertTrue(client.established)
                    val frame = AapMessage(1, control = false, encrypted = true, id = 0x8001, body = byteArrayOf(1, 2, 3))
                    val exchange = pool.submit(Callable {
                        client.write(frame, flush = true)
                        server.write(checkNotNull(server.read()), flush = true)
                        checkNotNull(client.read())
                    })
                    assertArrayEquals(frame.body, exchange.get(15, TimeUnit.SECONDS).body)
                } finally {
                    client.close()
                    server.close()
                }
            }
        } finally {
            pool.shutdownNow()
        }
    }
}
