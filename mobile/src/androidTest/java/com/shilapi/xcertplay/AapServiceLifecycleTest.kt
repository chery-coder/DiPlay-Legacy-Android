package com.shilapi.xcertplay

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.andrerinas.openheadunit.aap.AapService
import org.junit.Assert.assertEquals
import org.junit.Test

/** Exercise real service creation, foreground promotion and teardown without an attached phone. */
class AapServiceLifecycleTest {
    @Test
    fun foregroundServiceStopsAndRestartsWithoutAnAttachedPhone() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val component = ComponentName(context, AapService::class.java)
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager

        fun awaitState(running: Boolean) {
            val deadline = SystemClock.elapsedRealtime() + 10_000
            do {
                instrumentation.waitForIdleSync()
                val service = manager.getRunningServices(Int.MAX_VALUE).firstOrNull { it.service == component }
                if (running && service != null && service.started && service.foreground && service.pid > 0) return
                if (!running && service == null) return
                SystemClock.sleep(100)
            } while (SystemClock.elapsedRealtime() < deadline)
            throw AssertionError("Timed out waiting for AapService foreground=$running")
        }

        try {
            repeat(2) {
                assertEquals(component, context.startService(Intent().setComponent(component)))
                awaitState(running = true)
                val stop = Intent(AapService.ACTION_STOP_SERVICE).setComponent(component)
                assertEquals(component, context.startService(stop))
                awaitState(running = false)
            }
        } finally {
            context.stopService(Intent().setComponent(component))
        }
    }
}
