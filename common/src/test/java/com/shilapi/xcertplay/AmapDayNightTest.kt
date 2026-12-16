package com.shilapi.xcertplay

import android.content.Intent
import android.os.Looper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 33], manifest = Config.NONE)
class AmapDayNightTest {
    @Before
    fun setUp() {
        AmapDayNightObserver.resetForTest()
    }

    @After
    fun tearDown() {
        AmapDayNightObserver.resetForTest()
    }

    @Test
    fun parsesStandardAmapSendAndRecvDayNightBroadcasts() {
        assertEquals(
            false,
            AmapDayNightProtocol.parseNightMode(
                AmapDayNightProtocol.ACTION_AMAP_SEND,
                AmapDayNightProtocol.KEY_TYPE_STATE,
                extraState = AmapDayNightProtocol.STATE_DAY_MODE,
            ),
        )
        assertEquals(
            true,
            AmapDayNightProtocol.parseNightMode(
                AmapDayNightProtocol.ACTION_AMAP_SEND,
                AmapDayNightProtocol.KEY_TYPE_STATE,
                extraState = AmapDayNightProtocol.STATE_NIGHT_MODE,
            ),
        )
        assertNull(
            AmapDayNightProtocol.parseNightMode(
                AmapDayNightProtocol.ACTION_AMAP_SEND,
                AmapDayNightProtocol.KEY_TYPE_STATE,
                extraState = 0,
            ),
        )
        assertNull(
            AmapDayNightProtocol.parseNightMode(
                AmapDayNightProtocol.ACTION_AMAP_SEND,
                keyType = 10001,
                extraState = AmapDayNightProtocol.STATE_NIGHT_MODE,
            ),
        )

        assertEquals(
            false,
            AmapDayNightProtocol.parseNightMode(
                AmapDayNightProtocol.ACTION_AMAP_RECV,
                AmapDayNightProtocol.KEY_TYPE_SET_DAY_NIGHT,
                extraDayNightMode = AmapDayNightProtocol.MODE_DAY,
            ),
        )
        assertEquals(
            true,
            AmapDayNightProtocol.parseNightMode(
                AmapDayNightProtocol.ACTION_AMAP_RECV,
                AmapDayNightProtocol.KEY_TYPE_SET_DAY_NIGHT,
                extraDayNightMode = AmapDayNightProtocol.MODE_NIGHT,
            ),
        )
        assertNull(
            AmapDayNightProtocol.parseNightMode(
                AmapDayNightProtocol.ACTION_AMAP_RECV,
                AmapDayNightProtocol.KEY_TYPE_SET_DAY_NIGHT,
                extraDayNightMode = 0,
            ),
        )
        assertNull(AmapDayNightProtocol.parseNightMode("other.action", 10019, extraState = 38))
    }

    @Test
    fun observerReceivesLiveBroadcastsCachesLastKnownStateAndCleansUp() {
        val app = RuntimeEnvironment.getApplication()
        val source = AndroidAmapDayNightSource(app)
        val received = mutableListOf<Boolean>()

        assertNull(source.lastKnownNight)
        assertTrue(source.start { received.add(it) })

        app.sendBroadcast(
            Intent(AmapDayNightProtocol.ACTION_AMAP_SEND)
                .putExtra(AmapDayNightProtocol.EXTRA_KEY_TYPE, AmapDayNightProtocol.KEY_TYPE_STATE)
                .putExtra(AmapDayNightProtocol.EXTRA_STATE, AmapDayNightProtocol.STATE_NIGHT_MODE),
        )
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(true), received)
        assertEquals(true, source.lastKnownNight)
        assertEquals(true, resolveAppNight(AppThemeMode.AMAP, systemNight = false, fallbackNight = false))

        app.sendBroadcast(
            Intent(AmapDayNightProtocol.ACTION_AMAP_RECV)
                .putExtra(AmapDayNightProtocol.EXTRA_KEY_TYPE, AmapDayNightProtocol.KEY_TYPE_SET_DAY_NIGHT)
                .putExtra(AmapDayNightProtocol.EXTRA_DAY_NIGHT_MODE, AmapDayNightProtocol.MODE_DAY),
        )
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(true, false), received)
        assertEquals(false, source.lastKnownNight)
        assertEquals(false, resolveAppNight(AppThemeMode.AMAP, systemNight = true, fallbackNight = true))

        source.stop()
        app.sendBroadcast(
            Intent(AmapDayNightProtocol.ACTION_AMAP_SEND)
                .putExtra(AmapDayNightProtocol.EXTRA_KEY_TYPE, AmapDayNightProtocol.KEY_TYPE_STATE)
                .putExtra(AmapDayNightProtocol.EXTRA_STATE, AmapDayNightProtocol.STATE_NIGHT_MODE),
        )
        shadowOf(Looper.getMainLooper()).idle()
        // No longer registered after stop(); previously cached value remains untouched.
        assertEquals(listOf(true, false), received)
        assertFalse(source.lastKnownNight!!)
    }
}
