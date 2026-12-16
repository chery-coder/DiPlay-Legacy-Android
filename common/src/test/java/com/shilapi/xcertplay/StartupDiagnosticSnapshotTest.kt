package com.shilapi.xcertplay

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class StartupDiagnosticSnapshotTest {
    private val app get() = RuntimeEnvironment.getApplication()
    @Before fun reset() {
        app.getSharedPreferences("diplay_startup_diagnostics", Context.MODE_PRIVATE).edit().clear().commit()
        AirPlayPersistence.saveAutoStartOnBoot(app, false)
    }

    @Test fun disabledBootIsRecordedWithoutLaunchingOrChangingTheSetting() {
        var launched = false
        val context = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) { launched = true }
        }
        BootReceiver().onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertFalse(launched)
        assertFalse(AirPlayPersistence.loadAutoStartOnBoot(app))
        assertTrue(StartupDiagnosticSnapshot.report(app).contains("launchEnabledAtBoot=false launchResult=disabled"))
    }

    @Test fun successfulLaunchMeansAnActivityRequestAndRetainsTheExistingFlags() {
        AirPlayPersistence.saveAutoStartOnBoot(app, true)
        var launch: Intent? = null
        val context = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) {
                launch = intent
                BootFrontingPolicy.ownWindowFocused = true
            }
        }
        val previousFocus = BootFrontingPolicy.ownWindowFocused
        try {
            BootFrontingPolicy.ownWindowFocused = false
            BootReceiver().onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        } finally {
            BootFrontingPolicy.ownWindowFocused = previousFocus
        }
        assertEquals(DiPlayActivity::class.java.name, launch!!.component!!.className)
        assertTrue(launch!!.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        val report = StartupDiagnosticSnapshot.report(app)
        assertTrue(report.contains("launchResult=startActivity-returned"))
        assertTrue(report.contains("ownTaskBeforeLaunch=unknown hostFocusBeforeLaunch=false"))
    }

    @Test fun lateBroadcastRetainsPreLaunchEvidenceEvenAfterWatchdogSeesTheHostInFront() {
        StartupDiagnosticSnapshot.received(app, true, 152_000L, ownTaskBeforeLaunch = true, hostFocusBeforeLaunch = true)
        StartupDiagnosticSnapshot.launchResult(app)
        StartupDiagnosticSnapshot.bootWatchdog(app, "already-front")
        val report = StartupDiagnosticSnapshot.report(app)
        assertTrue(report.contains("elapsedSinceBootMs=152000 ownTaskBeforeLaunch=true hostFocusBeforeLaunch=true"))
        assertTrue(report.contains("bootWatchdog=already-front"))
    }

    @Test fun nextBootCannotInheritPriorFocusTaskOrBluetoothMusicEvidence() {
        StartupDiagnosticSnapshot.received(app, true, 20_000L, ownTaskBeforeLaunch = false, hostFocusBeforeLaunch = false)
        StartupDiagnosticSnapshot.bluetoothMusic(app, "opened")
        assertTrue(StartupDiagnosticSnapshot.report(app).contains("ownTaskBeforeLaunch=false hostFocusBeforeLaunch=false"))
        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        val report = StartupDiagnosticSnapshot.report(app)
        assertTrue(report.contains("ownTaskBeforeLaunch=unknown hostFocusBeforeLaunch=unknown"))
        assertTrue(report.contains("bluetoothMusic=not-attempted"))
    }

    @Test fun launchFailureRecordsOnlyItsClassAndASecondBootReplacesOldEvidence() {
        AirPlayPersistence.saveAutoStartOnBoot(app, true)
        val context = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) { throw SecurityException("Jane's phone token=private-data") }
        }
        BootReceiver().onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        val failed = StartupDiagnosticSnapshot.report(app)
        assertTrue(failed.contains("launchResult=failed failureClass=SecurityException"))
        assertFalse(failed.contains("Jane")); assertFalse(failed.contains("private-data"))
        val persistedLog = java.io.File(app.filesDir, "logs/diplay.log").readText()
        assertTrue(persistedLog.contains("BootReceiver startActivity failed=SecurityException"))
        assertFalse(persistedLog.contains("private-data"))
        assertNotNull(DiagnosticRedactor.redact(failed))
        AirPlayPersistence.saveAutoStartOnBoot(app, false)
        BootReceiver().onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertTrue(StartupDiagnosticSnapshot.report(app).contains("launchResult=disabled failureClass=none"))
    }

    @Test fun unrelatedBroadcastsDoNotCreateOrOverwriteBootEvidence() {
        BootReceiver().onReceive(app, Intent("custom.intent.token=secret"))
        assertTrue(StartupDiagnosticSnapshot.report(app).contains("received=false"))
    }
}
