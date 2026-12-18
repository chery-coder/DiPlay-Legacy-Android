package com.shilapi.xcertplay

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothServerSocket
import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.media.AudioManager
import android.media.AudioRecord
import android.os.Build
import android.os.Looper
import com.shilapi.xcertplay.hicarreceiver.AndroidHiCarUsbPortBackend
import com.shilapi.xcertplay.hicarreceiver.HiCarUsbDeviceInfo
import com.shilapi.xcertplay.orchestration.CarPlayController
import io.github.gcbond.openhc.platform.bluetooth.RfcommListeners
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedConstruction
import org.mockito.Mockito
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowBuild
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class LegacyAudioAndBluetoothTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test
    fun reportedNewerSdkDoesNotSelectModernMediaSessionOrAudioFocusOnAndroid4() {
        val original = Build.VERSION.RELEASE
        shadowOf(app.getSystemService(AudioManager::class.java))
            .setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        for (release in listOf("4.2.2", "4.4.4")) {
            val controller = Mockito.mock(CarPlayController::class.java)
            val focus = AapAudioFocusHelper(app, {}, {})
            try {
                ShadowBuild.setVersionRelease(release)
                CarPlayMediaKeys.attach(app, controller)
                CarPlayMediaKeys.onMediaAudioChanged(true)
                shadowOf(Looper.getMainLooper()).idle()
                assertNotNull(ReflectionHelpers.getField<Any?>(CarPlayMediaKeys, "legacyFocusListener"))
                assertNotNull(ReflectionHelpers.getField<Any?>(CarPlayMediaKeys, "legacyButtonComponent"))
                assertNull(ReflectionHelpers.getField<Any?>(CarPlayMediaKeys, "session"))
                assertNull(ReflectionHelpers.getField<Any?>(CarPlayMediaKeys, "focusRequest"))
                assertTrue(focus.requestFocus())
                assertNull(ReflectionHelpers.getField<Any?>(focus, "focusRequestObj"))
            } finally {
                focus.abandonFocus()
                CarPlayMediaKeys.detach(controller)
                ShadowBuild.setVersionRelease(original)
            }
            assertNull(ReflectionHelpers.getField<Any?>(CarPlayMediaKeys, "legacyFocusListener"))
            assertNull(ReflectionHelpers.getField<Any?>(CarPlayMediaKeys, "legacyButtonComponent"))
        }
    }

    @Test
    fun permissionRevokedAtLegacyMicrophoneStartReleasesTheRecorder() {
        val original = Build.VERSION.RELEASE
        val denied = CountDownLatch(1)
        val mic = AapMicrophone { if (it.contains("permission denied")) denied.countDown() }
        val setup = MockedConstruction.MockInitializer<AudioRecord> { record, _ ->
            Mockito.`when`(record.state).thenReturn(AudioRecord.STATE_INITIALIZED)
            Mockito.doThrow(SecurityException("access revoked")).`when`(record).startRecording()
        }
        try {
            ShadowBuild.setVersionRelease("4.4.4")
            Mockito.mockConstruction(AudioRecord::class.java, setup).use { records ->
                mic.start(16_000, 1, 16) { _, _ -> error("Permission denied") }
                assertTrue(denied.await(5, TimeUnit.SECONDS))
                assertFalse(mic.isRunning)
                Mockito.verify(records.constructed().single()).release()
            }
        } finally {
            mic.stop()
            ShadowBuild.setVersionRelease(original)
        }
    }

    @Test
    fun hiCarUsbDiscoveryPreservesDevicesWhenTheProductNameIsUnavailable() {
        val context = Mockito.mock(Context::class.java)
        val manager = Mockito.mock(UsbManager::class.java)
        val device = Mockito.mock(UsbDevice::class.java)
        Mockito.`when`(context.applicationContext).thenReturn(context)
        Mockito.`when`(context.getSystemService(Context.USB_SERVICE)).thenReturn(manager)
        Mockito.`when`(manager.deviceList).thenReturn(hashMapOf("phone" to device))
        Mockito.`when`(device.vendorId).thenReturn(HiCarUsbDeviceInfo.VENDOR_HUAWEI)
        val backend = AndroidHiCarUsbPortBackend(context)
        val original = Build.VERSION.RELEASE
        try {
            for (release in listOf("4.2.2", "4.4.4")) {
                ShadowBuild.setVersionRelease(release)
                val found = backend.listConnectedDevices().single()
                assertTrue(found.isHuaweiOrHonor())
                assertNull(found.productName)
            }
            Mockito.verify(device, Mockito.never()).productName
        } finally {
            ShadowBuild.setVersionRelease(original)
        }

        Mockito.`when`(device.productName).thenThrow(SecurityException("no descriptor access")).thenReturn("phone")
        assertNull(backend.listConnectedDevices().single().productName)
        assertEquals("phone", backend.listConnectedDevices().single().productName)
    }

    @Test
    @Config(sdk = [33])
    fun bluetoothSelfTestReportsMissingNearbyDevicesAccessBeforeOpeningSockets() {
        shadowOf(app).denyPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        assertTrue(RfcommListeners.selfTest(app).contains("附近的设备"))
    }

    @Test
    fun permissionLossDuringRfcommListenIsReportedAndSecureFallbackStillWorks() {
        val adapter = Mockito.mock(BluetoothAdapter::class.java)
        val uuid = UUID.randomUUID()
        val secure = Mockito.mock(BluetoothServerSocket::class.java)
        Mockito.`when`(adapter.listenUsingInsecureRfcommWithServiceRecord("test", uuid))
            .thenThrow(SecurityException("access revoked"))
        Mockito.`when`(adapter.listenUsingRfcommWithServiceRecord("test", uuid))
            .thenThrow(SecurityException("access revoked"))
            .thenReturn(secure)
        val denied = RfcommListeners.openWithServiceRecord(adapter, "test", uuid, rounds = 1)
        assertNull(denied.socket)
        assertTrue(denied.error.orEmpty().contains("没有蓝牙权限"))
        val fallback = RfcommListeners.openWithServiceRecord(adapter, "test", uuid, rounds = 1)
        assertSame(secure, fallback.socket)
        fallback.socket?.close()
    }
}
