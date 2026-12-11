package com.shilapi.xcertplay.browsercast

import com.shilapi.xcertplay.DiPlayPreferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class BrowserCastHubTest {

    private val context get() = RuntimeEnvironment.getApplication()

    @After
    fun tearDown() {
        BrowserCastHub.stopServer()
        context.getSharedPreferences("diplay", 0).edit().clear().commit()
    }

    @Test
    fun persistsPortAndAudioPreferencesAndRoutesIosAndAndroidTargets() {
        DiPlayPreferences.saveBrowserCastPort(context, 18899)
        DiPlayPreferences.saveBrowserCastAudioEnabled(context, false)
        assertEquals(18899, DiPlayPreferences.browserCastPort(context))
        assertFalse(DiPlayPreferences.browserCastAudioEnabled(context))

        val bound = BrowserCastHub.startServer(context, port = 0)
        assertTrue(bound > 0)
        assertTrue(BrowserCastHub.isRunning())

        val iosTarget = object : BrowserCastTarget {
            override val protocolId = "carplay"
            override val protocolLabel = "Apple CarPlay"
            override val platform = BrowserCastPlatform.IOS
            override val videoSupported = true
            override val audioAvailable = true
            override fun onTouch(event: BrowserCastTouchEvent) = Unit
            override fun onKey(key: BrowserCastKey) = Unit
            override fun onRequestKeyframe() = Unit
        }
        BrowserCastHub.registerTarget(iosTarget)
        val snapIos = BrowserCastHub.snapshot(context)
        assertTrue(snapIos.status.active)
        assertEquals(BrowserCastPlatform.IOS, snapIos.status.platform)
        assertEquals("carplay", snapIos.status.protocolId)

        val androidTarget = object : BrowserCastTarget {
            override val protocolId = "samsung_carlink"
            override val protocolLabel = "三星车联"
            override val platform = BrowserCastPlatform.ANDROID
            override val videoSupported = true
            override val audioAvailable = true
            override fun onTouch(event: BrowserCastTouchEvent) = Unit
            override fun onKey(key: BrowserCastKey) = Unit
            override fun onRequestKeyframe() = Unit
        }
        BrowserCastHub.registerTarget(androidTarget)
        val snapSamsung = BrowserCastHub.snapshot(context)
        assertEquals(BrowserCastPlatform.ANDROID, snapSamsung.status.platform)
        assertEquals("samsung_carlink", snapSamsung.status.protocolId)

        BrowserCastHub.unregisterTarget(androidTarget)
        val snapIdle = BrowserCastHub.snapshot(context)
        assertFalse(snapIdle.status.active)
        assertEquals(BrowserCastPlatform.IDLE, snapIdle.status.platform)
    }

    @Test
    fun repeatedRegisterTargetForSameInstanceDoesNotSpamDiagnosticLog() {
        val target = object : BrowserCastTarget {
            override val protocolId = "carplay-dedupe-test"
            override val protocolLabel = "Apple CarPlay"
            override val platform = BrowserCastPlatform.IOS
            override val videoSupported = true
            override val audioAvailable = true
            override fun onTouch(event: BrowserCastTouchEvent) = Unit
            override fun onKey(key: BrowserCastKey) = Unit
            override fun onRequestKeyframe() = Unit
        }
        try {
            repeat(5) { BrowserCastHub.registerTarget(target) }
            val report = com.shilapi.xcertplay.AapDiagnostics.diagnosticReport()
            val matches = report.lines().count { it.contains("target registered: carplay-dedupe-test (ios)") }
            assertEquals("Same target must only log registration once", 1, matches)
        } finally {
            BrowserCastHub.unregisterTarget(target)
        }
    }
}
