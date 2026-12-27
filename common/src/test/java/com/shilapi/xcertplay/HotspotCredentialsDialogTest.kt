package com.shilapi.xcertplay

import android.app.AlertDialog
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import com.shilapi.xcertplay.settings.SettingsTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "en-w1024dp-h600dp-land", manifest = Config.NONE)
class HotspotCredentialsDialogTest {
    private lateinit var controller: ActivityController<DiPlayActivity>
    private lateinit var activity: DiPlayActivity

    @Before fun setUp() {
        controller = Robolectric.buildActivity(DiPlayActivity::class.java)
        activity = controller.get()
        activity.setTheme(android.R.style.Theme_Material_NoActionBar)
        activity.getSharedPreferences("xcertplay_airplay", 0).edit().clear().commit()
        CarPlayBackgroundSession.clear()
        controller.setup().visible()
    }

    @After fun tearDown() {
        controller.pause().stop().destroy()
        CarPlayBackgroundSession.clear()
    }

    @Test fun lightModeHotspotDialogUsesReadableDarkTextAndSideBySideLandscapeFields() {
        AirPlayPersistence.saveAppThemeMode(activity, AppThemeMode.LIGHT)
        activity.render()

        var saved: Triple<String, String, String>? = null
        activity.askHotspotCredentials { name, secret, iface -> saved = Triple(name, secret, iface) }
        shadowOf(Looper.getMainLooper()).idle()

        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        assertNotNull(dialog)
        val root = dialog.window?.decorView ?: error("dialog decor missing")
        val edits = descendants(root).filterIsInstance<EditText>().toList()
        val checks = descendants(root).filterIsInstance<CheckBox>().toList()

        assertEquals(3, edits.size)
        assertEquals(1, checks.size)
        val scroll = generateSequence(edits[0].parent) { it.parent }.filterIsInstance<ScrollView>().firstOrNull()
        assertNotNull(scroll)
        assertFalse(scroll!!.isScrollbarFadingEnabled)

        for (edit in edits) {
            assertEquals(SettingsTheme.CARD_LIGHT.textPrimary, edit.currentTextColor)
            assertEquals(SettingsTheme.CARD_LIGHT.textSecondary, edit.currentHintTextColor)
        }
        assertEquals(SettingsTheme.CARD_LIGHT.textPrimary, checks.single().currentTextColor)

        // Wide landscape head-unit screens put SSID and password side-by-side in a horizontal row
        // so both fields stay visible together above the soft keyboard.
        val parentRow = edits[0].parent as LinearLayout
        assertEquals(parentRow, edits[1].parent)
        assertEquals(LinearLayout.HORIZONTAL, parentRow.orientation)

        edits[0].setText("CarHotspot5G")
        edits[1].setText("12345678")
        edits[2].setText("eth0.3")
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(Triple("CarHotspot5G", "12345678", "eth0.3"), saved)
        assertFalse(dialog.isShowing)
    }

    @Test fun darkModeHotspotDialogUsesReadableLightText() {
        AirPlayPersistence.saveAppThemeMode(activity, AppThemeMode.DARK)
        activity.render()

        activity.askHotspotCredentials { _, _, _ -> }
        shadowOf(Looper.getMainLooper()).idle()

        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        assertNotNull(dialog)
        val root = dialog.window?.decorView ?: error("dialog decor missing")
        val edits = descendants(root).filterIsInstance<EditText>().toList()
        val checks = descendants(root).filterIsInstance<CheckBox>().toList()

        assertEquals(3, edits.size)
        for (edit in edits) {
            assertEquals(SettingsTheme.CARD.textPrimary, edit.currentTextColor)
            assertEquals(SettingsTheme.CARD.textSecondary, edit.currentHintTextColor)
        }
        assertEquals(SettingsTheme.CARD.textPrimary, checks.single().currentTextColor)
    }

    @Test
    @Config(sdk = [28], qualifiers = "en-w360dp-h640dp-port", manifest = Config.NONE)
    fun narrowPortraitScreenStacksHotspotFieldsVertically() {
        AirPlayPersistence.saveAppThemeMode(activity, AppThemeMode.LIGHT)
        activity.render()

        activity.askHotspotCredentials { _, _, _ -> }
        shadowOf(Looper.getMainLooper()).idle()

        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        val root = dialog.window?.decorView ?: error("dialog decor missing")
        val edits = descendants(root).filterIsInstance<EditText>().toList()
        assertEquals(3, edits.size)
        val parentCol = edits[0].parent as LinearLayout
        assertEquals(parentCol, edits[1].parent)
        assertEquals(LinearLayout.VERTICAL, parentCol.orientation)
    }

    @Test fun lightModeHostapdDialogUsesReadableTextAndSavesCredentials() {
        AirPlayPersistence.saveAppThemeMode(activity, AppThemeMode.LIGHT)
        activity.render()

        var doneCalled = false
        activity.askHostapdCredentials { doneCalled = true }
        shadowOf(Looper.getMainLooper()).idle()

        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        val root = dialog.window?.decorView ?: error("dialog decor missing")
        val edits = descendants(root).filterIsInstance<EditText>().toList()
        val checks = descendants(root).filterIsInstance<CheckBox>().toList()

        assertEquals(2, edits.size)
        assertEquals(1, checks.size)
        assertEquals(SettingsTheme.CARD_LIGHT.textPrimary, edits[0].currentTextColor)
        assertEquals(SettingsTheme.CARD_LIGHT.textSecondary, edits[0].currentHintTextColor)
        assertEquals(SettingsTheme.CARD_LIGHT.textPrimary, checks.single().currentTextColor)

        edits[0].setText("DiPlayAP")
        edits[1].setText("87654321")
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(doneCalled)
        assertEquals("DiPlayAP", AirPlayPersistence.loadHostapdSsid(activity))
        assertEquals("87654321", AirPlayPersistence.loadHostapdPassphrase(activity))
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) yieldAll(descendants(view.getChildAt(i)))
        }
    }
}
