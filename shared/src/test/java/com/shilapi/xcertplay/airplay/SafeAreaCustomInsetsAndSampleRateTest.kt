package com.shilapi.xcertplay.airplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SafeAreaCustomInsetsAndSampleRateTest {
    @Test
    fun customInsetsComposeWithBaseAndAlignToEvenDimensions() {
        val base = AirPlayInsets(top = 10, bottom = 0, left = 0, right = 12)
        val custom = AirPlayInsets(top = 24, bottom = 36, left = 18, right = 8)
        val merged = AirPlaySafeArea.applyCustomInsets(base, custom, displayWidthPixels = 1920, displayHeightPixels = 720)
        assertEquals(24, merged.top)
        assertEquals(36, merged.bottom)
        assertEquals(18, merged.left)
        assertEquals(12, merged.right)
        assertEquals(0, (1920 - merged.left - merged.right) % 2)
        assertEquals(0, (720 - merged.top - merged.bottom) % 2)
    }

    @Test
    fun extremeCustomInsetsAreClampedToKeepValidInnerArea() {
        val merged = AirPlaySafeArea.applyCustomInsets(
            base = AirPlayInsets(),
            custom = AirPlayInsets(top = 400, bottom = 400, left = 400, right = 400),
            displayWidthPixels = 800,
            displayHeightPixels = 480,
        )
        assertTrue(800 - merged.left - merged.right >= 64)
        assertTrue(480 - merged.top - merged.bottom >= 64)
        assertEquals(0, (800 - merged.left - merged.right) % 2)
        assertEquals(0, (480 - merged.top - merged.bottom) % 2)
    }

    @Test
    fun airPlayInfoPlistAdvertisesSelectedEntertainmentSampleRate() {
        fun aacMaskFor(rate: Int): Int {
            val config = AirPlayConfig(
                deviceName = "DiPlay",
                deviceId = "AA:BB:CC:DD:EE:FF",
                btMac = "AA:BB:CC:DD:EE:FF",
                sourceVersion = "950.7.1",
                main = AirPlayDisplayConfig(1280, 720),
                entertainmentSampleRate = rate,
            )
            val info = AirPlayInfoPlist.build(config)
            @Suppress("UNCHECKED_CAST")
            val formats = info["audioFormats"] as List<Map<String, Any?>>
            val aacEntry = formats.first { it["type"] == 102 && it["audioType"] == "media" }
            return aacEntry["audioOutputFormats"] as Int
        }
        assertEquals(0x800000, aacMaskFor(48_000))
        assertEquals(0x400000, aacMaskFor(44_100))
    }
}
