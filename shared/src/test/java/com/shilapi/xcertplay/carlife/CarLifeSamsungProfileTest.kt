package com.shilapi.xcertplay.carlife

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarLifeSamsungProfileTest {

    @Test
    fun samsungDeviceDetectionCoversBrandManufacturerAndModelPrefix() {
        assertTrue(CarLifeDeviceInfo(brand = "samsung").isSamsungDevice())
        assertTrue(CarLifeDeviceInfo(manufacturer = "Samsung").isSamsungDevice())
        assertTrue(CarLifeDeviceInfo(model = "SM-S9280").isSamsungDevice())
        assertFalse(CarLifeDeviceInfo(brand = "Xiaomi", manufacturer = "Xiaomi", model = "24031PN0DC").isSamsungDevice())
    }

    @Test
    fun samsungFeatureConfigSwitchesAudioModeAndIncludesSamsungKeys() {
        val standard = CarLifeProto.featureConfigFor(CarLifeProfile.STANDARD_CARLIFE, independentTcpAudio = false).toMap()
        assertEquals(0, standard["AUDIO_TRANSMISSION_MODE"])
        assertFalse(standard.containsKey("TOUCH_SCREEN_TYPE"))

        val samsungTcp = CarLifeProto.featureConfigFor(CarLifeProfile.SAMSUNG_CARLINK, independentTcpAudio = true).toMap()
        assertEquals(1, samsungTcp["AUDIO_TRANSMISSION_MODE"])
        assertEquals(0, samsungTcp["ENGINE_TYPE"])
        assertEquals(1, samsungTcp["TOUCH_SCREEN_TYPE"])
    }

    @Test
    fun btPairInfoEncodesStatusAndDeviceName() {
        val bytes = CarLifeProto.encodeBtPairInfo(status = 1, address = "AA:BB:CC:DD:EE:FF", name = "DiPlay")
        val reader = CarLifeWire.Reader(bytes)
        val fields = mutableMapOf<Int, CarLifeWire.Field>()
        while (true) {
            val f = reader.next() ?: break
            fields[f.number] = f
        }
        assertEquals("AA:BB:CC:DD:EE:FF", fields[1]?.bytesValue?.toString(Charsets.UTF_8))
        assertEquals(1L, fields[4]?.intValue)
        assertEquals("DiPlay", fields[6]?.bytesValue?.toString(Charsets.UTF_8))
    }

    @Test
    fun profileLookupAndShortcutKeyCodes() {
        assertEquals(CarLifeProfile.SAMSUNG_CARLINK, CarLifeProfile.fromId("samsung"))
        assertEquals(CarLifeProfile.STANDARD_CARLIFE, CarLifeProfile.fromId("unknown"))
        assertEquals(0x0010, CarLifeKeyCodes.KEY_NAVI)
        assertEquals(0x0011, CarLifeKeyCodes.KEY_MEDIA)
        assertEquals(0x0012, CarLifeKeyCodes.KEY_PHONE)
    }
}
