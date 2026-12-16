package com.shilapi.xcertplay

import android.content.BroadcastReceiver
import android.content.Intent
import android.os.Build
import androidx.core.content.ContextCompat
import android.os.Handler
import android.os.Looper
import com.shilapi.xcertplay.airplay.AirPlaySession
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 34], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class ReverseCameraReceiverTest {
    @Test fun receivesOemEventsAndCancelsAnEarlyExitOnReentry() {
        val activity = Robolectric.buildActivity(CarPlayHostActivity::class.java).get()
        activity.setTheme(android.R.style.Theme_Material_NoActionBar)
        ReflectionHelpers.setField(activity, "activeAirPlaySession", mock(AirPlaySession::class.java))
        val main = shadowOf(Looper.getMainLooper())
        fun active() = ReflectionHelpers.getField<Boolean>(activity, "reverseCameraActive")
        fun send(intent: Intent) {
            activity.application.sendBroadcast(intent)
            main.idle()
        }
        ReflectionHelpers.callInstanceMethod<Unit>(activity, "registerReverseCameraReceiver")
        val receiver = ReflectionHelpers.getField<BroadcastReceiver>(activity, "reverseCameraReceiver")
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                val registration = shadowOf(activity.application).registeredReceivers.single { it.broadcastReceiver === receiver }
                assertTrue(registration.flags and ContextCompat.RECEIVER_EXPORTED != 0)
            }
            send(Intent("other.action.BACKCAR_START"))
            send(Intent("com.ts.car.backcar").putExtra("state", 42))
            assertFalse(active())
            send(Intent("com.yecon.action.BACKCAR_START"))
            assertTrue(active())
            send(Intent("com.yecon.action.BACKCAR_STOP"))
            send(Intent("com.ts.car.backcar").putExtra("state", 1))
            main.idleFor(10, TimeUnit.SECONDS)
            assertTrue(active())
            send(Intent("com.ts.car.backcar").putExtra("state", 0))
            assertTrue("do not restore immediately over the camera", active())
            main.idleFor(10, TimeUnit.SECONDS)
            assertFalse(active())
        } finally {
            ReflectionHelpers.getField<Handler>(activity, "mainHandler").removeCallbacksAndMessages(null)
            activity.unregisterReceiver(receiver)
        }
    }
}
