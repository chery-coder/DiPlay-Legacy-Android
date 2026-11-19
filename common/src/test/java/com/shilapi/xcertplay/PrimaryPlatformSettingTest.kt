package com.shilapi.xcertplay

import android.content.Context
import com.shilapi.xcertplay.mirroring.PhoneTypePreference
import com.shilapi.xcertplay.mirroring.PrimaryPlatform
import com.shilapi.xcertplay.onboarding.PlatformOnboardingDialog
import com.shilapi.xcertplay.onboarding.PlatformSwitcherDialog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class PrimaryPlatformSettingTest {

    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Test
    fun defaultPrimaryPlatformIsNullBeforeOnboarding() {
        context.getSharedPreferences("diplay_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        assertNull(DiPlayPreferences.primaryPlatform(context))
        assertFalse(DiPlayPreferences.isOnboardingCompleted(context))
    }

    @Test
    fun savePrimaryPlatformIosSetsCarPlayPreferences() {
        context.getSharedPreferences("diplay_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        DiPlayPreferences.savePrimaryPlatform(context, PrimaryPlatform.IOS)

        assertEquals(PrimaryPlatform.IOS, DiPlayPreferences.primaryPlatform(context))
        assertTrue(DiPlayPreferences.isOnboardingCompleted(context))
        assertEquals(PhoneTypePreference.CARPLAY_ONLY, DiPlayPreferences.phoneType(context))
        assertFalse(DiPlayPreferences.androidModeEnabled(context))
    }

    @Test
    fun savePrimaryPlatformAndroidSetsAndroidPreferences() {
        context.getSharedPreferences("diplay_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        DiPlayPreferences.savePrimaryPlatform(context, PrimaryPlatform.ANDROID)

        assertEquals(PrimaryPlatform.ANDROID, DiPlayPreferences.primaryPlatform(context))
        assertTrue(DiPlayPreferences.isOnboardingCompleted(context))
        assertEquals(PhoneTypePreference.ANDROID_ONLY, DiPlayPreferences.phoneType(context))
        assertTrue(DiPlayPreferences.androidModeEnabled(context))
    }

    @Test
    fun platformOnboardingDialogCanBeConstructed() {
        val controller = Robolectric.buildActivity(DiPlayActivity::class.java).setup()
        val activity = controller.get()
        var selected: PrimaryPlatform? = null
        val dialog = PlatformOnboardingDialog(activity) { platform ->
            selected = platform
        }
        dialog.show()
        assertTrue(dialog.isShowing)
        dialog.dismiss()
    }

    @Test
    fun platformSwitcherDialogCanBeConstructed() {
        val controller = Robolectric.buildActivity(DiPlayActivity::class.java).setup()
        val activity = controller.get()
        var changed: PrimaryPlatform? = null
        val dialog = PlatformSwitcherDialog(activity) { platform ->
            changed = platform
        }
        dialog.show()
        assertTrue(dialog.isShowing)
        dialog.dismiss()
    }
}
