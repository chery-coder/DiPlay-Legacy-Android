package com.shilapi.xcertplay.carlife

import android.content.Context
import com.shilapi.xcertplay.compat.realSdkInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class CarLifeActivityTest {

    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Test
    fun intentForTcpConstructsProperExtras() {
        val intent = CarLifeActivity.intentForTcp(context, "192.168.1.100", 7240)
        assertEquals("192.168.1.100", intent.getStringExtra("host"))
        assertEquals(7240, intent.getIntExtra("port", 0))
        assertNotNull(intent.component)
        assertEquals(CarLifeActivity::class.java.name, intent.component?.className)
    }

    @Test
    fun intentForUsbConstructsProperExtras() {
        val intent = CarLifeActivity.intentForUsb(context, 42)
        assertEquals(42, intent.getIntExtra("usb_device_id", -1))
        assertNotNull(intent.component)
        assertEquals(CarLifeActivity::class.java.name, intent.component?.className)
    }

    @Test
    fun intentForWirelessConstructsProperExtras() {
        val intent = CarLifeActivity.intentForWireless(context, "192.168.43.1")
        assertEquals("192.168.43.1", intent.getStringExtra("host"))
        assertEquals("wireless", intent.getStringExtra("mode"))
        assertNotNull(intent.component)
        assertEquals(CarLifeActivity::class.java.name, intent.component?.className)
    }

    @Test
    fun activityCreatesSuccessfullyUnderSimulatedAndroid42HeadUnit() {
        try {
            ShadowBuild.setVersionRelease("4.2.2")
            assertEquals(17, realSdkInt())
            val controller = Robolectric.buildActivity(CarLifeActivity::class.java, CarLifeActivity.intentForTcp(context))
            val activity = controller.create().get()
            assertNotNull(activity)
            controller.destroy()
        } finally {
            ShadowBuild.reset()
        }
    }
}
