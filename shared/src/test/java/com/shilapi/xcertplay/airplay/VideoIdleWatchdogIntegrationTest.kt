package com.shilapi.xcertplay.airplay

import java.io.Closeable
import java.net.Socket
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class VideoIdleWatchdogIntegrationTest {

    @Test
    fun mainScreenIdleWithSilentControlClosesDeadSession() {
        val screenEvents = Collections.synchronizedList(mutableListOf<Pair<Int, Boolean>>())
        val ended = CountDownLatch(1)
        val debugLogs = Collections.synchronizedList(mutableListOf<String>())
        val sink = object : MediaSink {
            override fun onScreenStreamActive(type: Int, active: Boolean) {
                screenEvents += type to active
            }
        }
        val engine = CarPlayMediaEngine(sink).apply {
            videoIdleProbeMillis = 60L
            videoIdleProbeResponseMillis = 40L
            videoIdleControlSilentMillis = 80L
            videoIdleMaxProbes = 2
        }
        var fakeNanos = 1_000_000_000L
        lateinit var activeSession: AirPlaySession
        activeSession = testSession(
            media = engine,
            listener = object : AirPlaySessionListener {
                override fun onSessionEnded(session: AirPlaySession) {
                    if (session === activeSession) ended.countDown()
                }

                override fun onDebugLog(message: String) {
                    debugLogs += message
                }
            },
        )
        val session = activeSession
        session.peerClockNanos = { fakeNanos }
        session.recordPeerControlActivity()
        withSharedSecret(session)

        try {
            assertNotNull(engine.onScreen(session, 110, mapOf("streamConnectionID" to 1L)))
            // Advance peer clock so control channel appears silent as well.
            fakeNanos += 200_000_000L

            assertTrue("Dead session should close after video + control silence", ended.await(3, TimeUnit.SECONDS))
            assertTrue(session.isClosed)
            assertEquals(listOf(110 to true, 110 to false), screenEvents.toList())

            val watchdogLogs = debugLogs.filter { it.contains("Video idle watchdog") }
            assertTrue("Expected watchdog logs, got $debugLogs", watchdogLogs.isNotEmpty())
            assertTrue(watchdogLogs.any { it.contains("closing dead session") })
            watchdogLogs.forEach { line ->
                assertFalse("Log line must stay redactor-safe: $line", FORBIDDEN_REDACTOR_TOKENS.containsMatchIn(line))
            }
        } finally {
            engine.onSessionClosed(session)
            session.close()
        }
    }

    @Test
    fun mainScreenIdleWithAliveControlClosesStreamAndSchedulesReap() {
        val activeLatch = CountDownLatch(1)
        val inactiveLatch = CountDownLatch(1)
        val ended = CountDownLatch(1)
        val sink = object : MediaSink {
            override fun onScreenStreamActive(type: Int, active: Boolean) {
                if (type == 110) {
                    if (active) activeLatch.countDown() else inactiveLatch.countDown()
                }
            }
        }
        val engine = CarPlayMediaEngine(sink).apply {
            videoIdleProbeMillis = 60L
            videoIdleProbeResponseMillis = 40L
            videoIdleControlSilentMillis = 5_000L
            videoIdleMaxProbes = 2
            screenReapGraceMillis = 250L
        }
        lateinit var activeSession: AirPlaySession
        activeSession = testSession(
            media = engine,
            listener = object : AirPlaySessionListener {
                override fun onSessionEnded(session: AirPlaySession) {
                    if (session === activeSession) ended.countDown()
                }
            },
        )
        val session = activeSession
        // Control channel stays freshly active.
        session.peerClockNanos = { 10_000_000_000L }
        session.recordPeerControlActivity()
        withSharedSecret(session)

        try {
            assertNotNull(engine.onScreen(session, 110, mapOf("streamConnectionID" to 2L)))
            assertTrue(activeLatch.await(1, TimeUnit.SECONDS))
            assertTrue("Stalled stream should close for re-SETUP", inactiveLatch.await(3, TimeUnit.SECONDS))
            assertFalse("Control session should remain open during screen reap grace", session.isClosed)
            assertTrue("Screen reap should be armed after closing stalled stream", hasPendingReap(engine, session))

            // If the phone does not re-SETUP within reap grace, the reap closes the session cleanly.
            assertTrue("Unrecovered session should close after reap grace", ended.await(3, TimeUnit.SECONDS))
            assertTrue(session.isClosed)
        } finally {
            engine.onSessionClosed(session)
            session.close()
        }
    }

    @Test
    fun videoActivityPreventsWatchdogFromClosingSession() {
        val ended = CountDownLatch(1)
        val engine = CarPlayMediaEngine(object : MediaSink {}).apply {
            videoIdleProbeMillis = 80L
            videoIdleProbeResponseMillis = 40L
            videoIdleControlSilentMillis = 50L
            videoIdleMaxProbes = 2
        }
        var fakeNanos = 1_000_000_000L
        lateinit var activeSession: AirPlaySession
        activeSession = testSession(
            media = engine,
            listener = object : AirPlaySessionListener {
                override fun onSessionEnded(session: AirPlaySession) {
                    if (session === activeSession) ended.countDown()
                }
            },
        )
        val session = activeSession
        session.peerClockNanos = { fakeNanos }
        session.recordPeerControlActivity()
        fakeNanos += 500_000_000L // Control appears silent, only video keeps arriving.
        withSharedSecret(session)

        try {
            assertNotNull(engine.onScreen(session, 110, mapOf("streamConnectionID" to 3L)))
            val screen = streamsOf(engine)[CarPlayMediaEngine.StreamKey(session, 110)] as ScreenStream
            val listener = listenerOf(screen)
            val frame = byteArrayOf(0, 0, 0, 1, 0x41, 0x22)

            repeat(15) {
                Thread.sleep(30)
                listener.onFrame(frame, 1L, 2L)
            }

            assertFalse("Active video frames must keep session alive", session.isClosed)
            assertEquals(1L, ended.count)
        } finally {
            engine.onSessionClosed(session)
            session.close()
        }
    }

    @Test
    fun altScreenIdleNeverTriggersWatchdog() {
        val engine = CarPlayMediaEngine(object : MediaSink {}).apply {
            videoIdleProbeMillis = 60L
            videoIdleProbeResponseMillis = 40L
            videoIdleControlSilentMillis = 50L
            videoIdleMaxProbes = 2
        }
        var fakeNanos = 1_000_000_000L
        val session = testSession(media = engine)
        session.peerClockNanos = { fakeNanos }
        session.recordPeerControlActivity()
        fakeNanos += 500_000_000L
        withSharedSecret(session)

        try {
            assertNotNull(engine.onScreen(session, 111, mapOf("streamConnectionID" to 4L)))
            Thread.sleep(350)
            assertFalse("Cluster alt screen (111) legitimately goes idle and must not close session", session.isClosed)
        } finally {
            engine.onSessionClosed(session)
            session.close()
        }
    }

    @Test
    fun closingZombieSessionDoesNotDeactivateReplacementSessionScreen() {
        val screenEvents = Collections.synchronizedList(mutableListOf<Pair<Int, Boolean>>())
        val sink = object : MediaSink {
            override fun onScreenStreamActive(type: Int, active: Boolean) {
                screenEvents += type to active
            }
        }
        val engine = CarPlayMediaEngine(sink)
        val oldSession = testSession(media = engine)
        val newSession = testSession(media = engine)
        withSharedSecret(oldSession)
        withSharedSecret(newSession)

        try {
            assertNotNull(engine.onScreen(oldSession, 110, mapOf("streamConnectionID" to 10L)))
            assertNotNull(engine.onScreen(newSession, 110, mapOf("streamConnectionID" to 11L)))
            screenEvents.clear()

            engine.onSessionClosed(oldSession)
            assertTrue(
                "Closing zombie session must not turn off live replacement screen: $screenEvents",
                screenEvents.none { it == (110 to false) },
            )
            assertTrue(streamsOf(engine).containsKey(CarPlayMediaEngine.StreamKey(newSession, 110)))

            engine.onSessionClosed(newSession)
            assertEquals(listOf(110 to false), screenEvents.toList())
        } finally {
            engine.onSessionClosed(oldSession)
            engine.onSessionClosed(newSession)
            oldSession.close()
            newSession.close()
        }
    }

    private fun withSharedSecret(session: AirPlaySession) {
        PairVerify::class.java.getDeclaredField("sharedSecret").apply { isAccessible = true }
            .set(session.pairVerify, ByteArray(32) { it.toByte() })
    }

    @Suppress("UNCHECKED_CAST")
    private fun streamsOf(engine: CarPlayMediaEngine): Map<CarPlayMediaEngine.StreamKey, Closeable> =
        CarPlayMediaEngine::class.java.getDeclaredField("streams").apply { isAccessible = true }
            .get(engine) as Map<CarPlayMediaEngine.StreamKey, Closeable>

    private fun listenerOf(screen: ScreenStream): ScreenStream.Listener =
        ScreenStream::class.java.getDeclaredField("listener").apply { isAccessible = true }
            .get(screen) as ScreenStream.Listener

    @Suppress("UNCHECKED_CAST")
    private fun hasPendingReap(engine: CarPlayMediaEngine, session: AirPlaySession): Boolean {
        val field = CarPlayMediaEngine::class.java.getDeclaredField("pendingScreenReaps")
        field.isAccessible = true
        val pending = field.get(engine) as Map<AirPlaySession, *>
        return pending.containsKey(session)
    }

    private fun testSession(
        media: AirPlayMediaHandler,
        listener: AirPlaySessionListener = object : AirPlaySessionListener {},
    ): AirPlaySession = AirPlaySession(
        socket = Socket(),
        config = AirPlayConfig(
            deviceName = "test",
            deviceId = "02:00:00:00:00:02",
            btMac = "02:00:00:00:00:01",
            sourceVersion = "1.0",
            main = AirPlayDisplayConfig(widthPixels = 800, heightPixels = 480),
        ),
        identity = AirPlayIdentity.generate(),
        pairings = PairingStore(),
        mfi = null,
        listener = listener,
        media = media,
    )

    private companion object {
        val FORBIDDEN_REDACTOR_TOKENS = Regex("(?i)(pass(word|phrase)?|token|private.?key|certificate|pair.?record|ssid|body=|payload=|hex=|(phone|device|peer|host)?name[=:]|TRACE |PHONE )")
    }
}
