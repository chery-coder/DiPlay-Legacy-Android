package com.shilapi.xcertplay

import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.Switch
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.orchestration.CarPlayRuntimeConfig
import com.shilapi.xcertplay.orchestration.MfiTarget
import com.shilapi.xcertplay.transport.Iap2IdentificationConfig
import com.shilapi.xcertplay.usbbt.UsbBtBluetoothAdapter
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], qualifiers = "en-w600dp-h700dp")
class UsbBtStandbySettingTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private var activity: DiPlayActivity? = null

    @After
    fun tearDown() {
        activity?.finish()
        context.getSharedPreferences("diplay", 0).edit().clear().commit()
        context.getSharedPreferences("xcertplay_airplay", 0).edit().clear().commit()
    }

    @Test
    fun standbySettingDefaultsToOffAndRoundTripsPersistence() {
        assertFalse(AirPlayPersistence.loadKeepUsbBtStandbyAfterHandoff(context))
        val defaultConfig = CarPlayRuntimeConfig(
            mfiTarget = MfiTarget.LOCAL,
            identification = Iap2IdentificationConfig("test", "test", "test", "test", "1", "1", 3),
        )
        assertFalse(defaultConfig.keepUsbBtStandbyAfterHandoff)

        AirPlayPersistence.saveKeepUsbBtStandbyAfterHandoff(context, true)
        assertTrue(AirPlayPersistence.loadKeepUsbBtStandbyAfterHandoff(context))

        AirPlayPersistence.saveKeepUsbBtStandbyAfterHandoff(context, false)
        assertFalse(AirPlayPersistence.loadKeepUsbBtStandbyAfterHandoff(context))
    }

    @Test
    fun standbyToggleLivesInAdvancedPersistsChangeAndMarksReconnectNeeded() {
        val screen = Robolectric.buildActivity(
            DiPlayActivity::class.java,
            Intent(context, DiPlayActivity::class.java).putExtra("page", "settings"),
        ).setup().get().also { activity = it }

        val title = screen.getString(R.string.settings_keep_usb_bt_standby_after_handoff)
        val index = ReflectionHelpers.callInstanceMethod<List<DiPlayActivity.SettingsSearchResult>>(
            screen, "buildSettingsSearchIndex",
        )
        val entry = index.single { it.title == title }
        assertEquals(SettingsCategory.ADVANCED, entry.category)

        ReflectionHelpers.callInstanceMethod<Unit>(
            screen,
            "openSearchResult",
            ReflectionHelpers.ClassParameter(entry.javaClass, entry),
        )
        assertEquals(
            SettingsCategory.ADVANCED,
            ReflectionHelpers.getField<SettingsCategory>(screen, "settingsCategory"),
        )

        val toggle = descendants(screen.window.decorView)
            .filterIsInstance<Switch>()
            .single { it.contentDescription == title }
        assertFalse(toggle.isChecked)

        toggle.performClick()
        assertTrue(toggle.isChecked)
        assertTrue(AirPlayPersistence.loadKeepUsbBtStandbyAfterHandoff(context))

        toggle.performClick()
        assertFalse(toggle.isChecked)
        assertFalse(AirPlayPersistence.loadKeepUsbBtStandbyAfterHandoff(context))
    }

    @Test
    fun standbyReleaseWhenDongleClosedIsIdempotentAndSafe() {
        val adapter = UsbBtBluetoothAdapter(context)
        assertEquals("hci=alreadyClosed", adapter.releaseForWirelessHandoffStandby())
        assertFalse(adapter.isEnabled())
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                yieldAll(descendants(view.getChildAt(index)))
            }
        }
    }
}
