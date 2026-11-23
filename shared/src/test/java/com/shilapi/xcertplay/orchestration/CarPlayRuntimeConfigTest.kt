package com.shilapi.xcertplay.orchestration

import com.shilapi.xcertplay.transport.Iap2IdentificationConfig
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarPlayRuntimeConfigTest {
    @Test
    fun radioReloadIsKeptByDefault() {
        // IKVWMF: the reload is what flushes driver residue on the Honda
        // units (#330/#348); it must stay on unless the driver opts out.
        assertFalse(config().skipHostapdRadioReload)
    }

    @Test
    fun radioReloadSkipIsRetained() {
        assertTrue(config(skipHostapdRadioReload = true).skipHostapdRadioReload)
    }

    private fun config(skipHostapdRadioReload: Boolean = false): CarPlayRuntimeConfig =
        CarPlayRuntimeConfig(
            mfiTarget = MfiTarget.LOCAL,
            skipHostapdRadioReload = skipHostapdRadioReload,
            identification = Iap2IdentificationConfig(
                name = "test",
                modelIdentifier = "test",
                manufacturer = "test",
                serialNumber = "test",
                firmwareVersion = "1",
                hardwareVersion = "1",
                carPlayUsbInterfaceNumber = 3,
            ),
        )
}
