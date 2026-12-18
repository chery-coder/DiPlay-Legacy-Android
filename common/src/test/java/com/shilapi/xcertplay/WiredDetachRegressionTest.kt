package com.shilapi.xcertplay

import com.shilapi.xcertplay.airplay.*
import com.shilapi.xcertplay.iap2.session.Iap2Session
import com.shilapi.xcertplay.network.CarPlayVpnService
import com.shilapi.xcertplay.orchestration.*
import com.shilapi.xcertplay.transport.*
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import android.os.Looper
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.LooperMode
import org.robolectric.util.ReflectionHelpers.ClassParameter.from
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.*
import org.robolectric.RuntimeEnvironment
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class WiredDetachRegressionTest {
    private val CarPlayController.wired: Any get() = ReflectionHelpers.getField(this, "wired")

    private fun controller() = CarPlayController(RuntimeEnvironment.getApplication(),
            CarPlayRuntimeConfig(mfiTarget = MfiTarget.LOCAL, identification = Iap2IdentificationConfig(
                name = "test", modelIdentifier = "test", manufacturer = "test", serialNumber = "test",
                firmwareVersion = "1", hardwareVersion = "1", carPlayUsbInterfaceNumber = 3)),
            AirPlayConfig(deviceName = "test", deviceId = "02:00:00:00:00:02", btMac = "02:00:00:00:00:01",
                sourceVersion = "1", main = AirPlayDisplayConfig(widthPixels = 800, heightPixels = 480)),
            AirPlayIdentity.generate(), PairingStore(), object : AirPlaySessionListener {},
            object : AirPlayMediaHandler {}, {})

    @Test fun directConnectionArmsTheWatchBeforeOpeningNcmOnTheControlWorker() {
        val controller = controller()
        val session = mock(Iap2UsbSession::class.java)
        val device = SysfsUsbDevice("usb1", 0x05ac, 1, 1, 1, null, null, null)
        val phase = ReflectionHelpers.getField<Enum<*>>(controller, "phase")
        ReflectionHelpers.setField(controller, "phase", checkNotNull(phase.javaClass.enumConstants).first { it.name == "IPHONE" })
        val control = ReflectionHelpers.getField<ExecutorService>(controller, "executor")
        val timer = ReflectionHelpers.getField<ScheduledThreadPoolExecutor>(controller, "startupTimer")
        val generation = ReflectionHelpers.getField<AtomicInteger>(controller, "availabilityPollGeneration")
        val resume = CountDownLatch(1)
        val worker = AtomicReference<Thread>()
        control.execute {
            worker.set(Thread.currentThread())
            resume.await(5, TimeUnit.SECONDS)
        }
        // A simulated USB session without descriptors makes NCM setup fail and close
        // the session right on the worker, without needing native USB on the test host.
        val closedOn = AtomicReference<Thread>()
        doAnswer { closedOn.set(Thread.currentThread()); null }.`when`(session).close()
        try {
            ReflectionHelpers.callInstanceMethod<Unit>(controller.wired, "onDirectSessionConnected",
                from(Iap2UsbSession::class.java, session), from(SysfsUsbDevice::class.java, device),
                from(Int::class.javaPrimitiveType, generation.get()))
            assertTrue(timer.queue.isNotEmpty())
            assertNull(closedOn.get())
            resume.countDown()
            control.submit {}.get(3, TimeUnit.SECONDS)
            assertSame(worker.get(), closedOn.get())
            assertNotSame(Thread.currentThread(), closedOn.get())
        } finally {
            resume.countDown()
            controller.close()
            assertTrue(controller.awaitClosed(5_000))
        }
    }

    @Test fun timedOutCleanupCannotDetachTheReplacementOrFinishItsTeardown() {
        val controller = controller()
        val service = mock(CarPlayVpnService::class.java)
        val csm = mock(Iap2Session::class.java)
        val first = mock(NcmUsbBridge::class.java)
        val second = mock(NcmUsbBridge::class.java)
        val usb = mock(Iap2UsbSession::class.java)
        val staleReader = mock(AirPlaySession::class.java)
        val listener = ReflectionHelpers.callInstanceMethod<AirPlaySessionListener>(controller.wired, "wiredSessionListener",
            from(Int::class.javaPrimitiveType, 0))
        val waiting = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val oldClosed = CountDownLatch(1)
        val pending = ReflectionHelpers.getField<AtomicBoolean>(controller.wired, "wiredTeardownPending")
        val generations = ReflectionHelpers.getField<AtomicInteger>(controller.wired, "wiredGeneration")
        val main = shadowOf(Looper.getMainLooper())
        ReflectionHelpers.setField(controller, "vpnService", service)
        ReflectionHelpers.setField(controller.wired, "wiredNcm", first)
        ReflectionHelpers.setField(controller.wired, "wiredUsbSession", usb)
        ReflectionHelpers.setField(controller.wired, "csm", csm)
        doAnswer { waiting.countDown(); resume.await(5, TimeUnit.SECONDS); null }.`when`(csm).close()
        doAnswer { oldClosed.countDown(); null }.`when`(usb).close()
        try {
            ReflectionHelpers.callInstanceMethod<Unit>(controller.wired, "beginWiredTeardown")
            val firstGeneration = generations.get()
            assertTrue(waiting.await(2, TimeUnit.SECONDS))
            main.idleFor(2499, TimeUnit.MILLISECONDS)
            assertTrue(pending.get())
            main.idleFor(1, TimeUnit.MILLISECONDS)
            assertFalse(pending.get())
            ReflectionHelpers.callInstanceMethod<Int>(controller.wired, "startWiredDataPaths")
            ReflectionHelpers.setField(controller.wired, "wiredNcm", second)
            listener.onSessionActive(staleReader)
            verify(staleReader).close()
            assertNull(ReflectionHelpers.getField<AirPlaySession?>(controller, "activeSession"))
            resume.countDown()
            assertTrue(oldClosed.await(2, TimeUnit.SECONDS))
            main.idle()
            verify(service).detachWired(first, true)
            verify(service, never()).detachWired(second, true)
            verify(second, never()).close()
            assertSame(second, ReflectionHelpers.getField<NcmUsbBridge>(controller.wired, "wiredNcm"))
            assertEquals("DATAPATHS", ReflectionHelpers.getField<Enum<*>>(controller, "phase").name)
            ReflectionHelpers.callInstanceMethod<Unit>(controller.wired, "beginWiredTeardown")
            ReflectionHelpers.callInstanceMethod<Unit>(controller.wired, "finishWiredTeardown",
                from(Int::class.javaPrimitiveType, firstGeneration), from(Boolean::class.javaPrimitiveType, false))
            assertTrue(pending.get())
            verify(second).markAborted()
        } finally {
            resume.countDown()
            controller.close()
            assertTrue(controller.awaitClosed(5_000))
        }
    }

    @Test fun serviceRejectsCleanupOwnedByAnotherNcmBridge() {
        val service = Robolectric.buildService(CarPlayVpnService::class.java).get()
        val current = mock(NcmUsbBridge::class.java)
        ReflectionHelpers.setField(service, "wiredOwner", current)
        service.detachWired(mock(NcmUsbBridge::class.java), true)
        assertSame(current, ReflectionHelpers.getField<NcmUsbBridge>(service, "wiredOwner"))
    }

    @Test fun detachStopsOldResourcesWhileControlExecutorIsStillBusy() {
        val controller = controller()
        val control = ReflectionHelpers.getField<ExecutorService>(controller, "executor")
        val entered = CountDownLatch(1)
        val unblock = CountDownLatch(1)
        val cleaned = CountDownLatch(1)
        val csm = mock(Iap2Session::class.java)
        val mux = mock(Iap2UsbMuxHost::class.java)
        val ncm = mock(NcmUsbBridge::class.java)
        val service = mock(CarPlayVpnService::class.java)
        ReflectionHelpers.setField(controller.wired, "csm", csm)
        ReflectionHelpers.setField(controller.wired, "mux", mux)
        ReflectionHelpers.setField(controller.wired, "wiredNcm", ncm)
        ReflectionHelpers.setField(controller, "vpnService", service)
        doAnswer { cleaned.countDown(); null }.`when`(csm).close()
        control.execute { entered.countDown(); unblock.await(5, TimeUnit.SECONDS) }
        try {
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            ReflectionHelpers.callInstanceMethod<Unit>(controller.wired, "beginWiredTeardown")
            verify(mux).markAborted()
            verify(ncm).markAborted()
            verify(service).markWiredAborted()
            assertTrue("cleanup must not queue behind the live control loop", cleaned.await(2, TimeUnit.SECONDS))
            assertTrue(ReflectionHelpers.getField<AtomicBoolean>(controller.wired, "wiredTeardownPending").get())
            unblock.countDown()
            control.submit {}.get(3, TimeUnit.SECONDS)
        } finally {
            unblock.countDown()
            controller.close()
            assertTrue(controller.awaitClosed(5_000))
        }
    }
}
