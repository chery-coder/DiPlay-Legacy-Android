package com.shilapi.xcertplay

import android.app.Service
import android.content.Intent
import android.media.AudioManager
import android.media.MediaCodec
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import com.shilapi.xcertplay.MirroringSessionCoordinator.Protocol
import com.shilapi.xcertplay.aap.AapInputMessages
import com.shilapi.xcertplay.carlife.CarLifeActivity
import com.shilapi.xcertplay.hicar.HiCarActivity
import com.shilapi.xcertplay.hicar.HiCarSessionBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class ProjectionLifecycleRegressionTest {
    private val app get() = RuntimeEnvironment.getApplication()

    private fun field(target: Any, name: String) =
        target.javaClass.getDeclaredField(name).also { it.isAccessible = true }

    @Test
    fun firstOutputBelongsToASessionAndSurvivesCodecRecreation() {
        var firstFrames = 0
        var outputs = 0
        val decoder = AapVideoDecoder(onFirstFrame = { firstFrames++ })
        decoder.onFrameRendered = { outputs++ }
        val drain = decoder.javaClass.getDeclaredMethod("drain", MediaCodec::class.java)
            .also { it.isAccessible = true }
        fun render(): MediaCodec {
            val codec = Mockito.mock(MediaCodec::class.java)
            Mockito.`when`(codec.dequeueOutputBuffer(Mockito.any(MediaCodec.BufferInfo::class.java), Mockito.eq(0L)))
                .thenReturn(0, MediaCodec.INFO_TRY_AGAIN_LATER)
            field(decoder, "codec").set(decoder, codec)
            drain.invoke(decoder, codec)
            Mockito.verify(codec).releaseOutputBuffer(0, true)
            return codec
        }

        decoder.beginSession()
        decoder.setCodecConfig(byteArrayOf(0, 0, 1, 0x67, 1, 0, 0, 1, 0x68, 2))
        val codec = render()
        decoder.detachSurface()
        Mockito.verify(codec).release()
        assertFalse(decoder.running)
        assertNotNull(field(decoder, "sps").get(decoder))
        render()
        assertEquals(1, firstFrames)
        assertEquals(2, outputs)
        decoder.endSession()
        assertNull(field(decoder, "sps").get(decoder))
        assertNull(field(decoder, "pps").get(decoder))
        decoder.beginSession()
        assertEquals(0L, decoder.renderedFrames)
        render()
        assertEquals(2, firstFrames)
        assertEquals(3, outputs)
        decoder.release()
    }

    @Test
    fun aDestroyedSurfaceCannotBeReattachedByALateVideoSizeOrReset() {
        val decoder = AapVideoDecoder()
        val surface = Mockito.mock(Surface::class.java)
        decoder.setSurface(surface, 800, 480)
        val codec = Mockito.mock(MediaCodec::class.java)
        field(decoder, "codec").set(decoder, codec)
        decoder.detachSurface()
        decoder.setVideoSize(1280, 720)
        decoder.reset()
        assertNull(field(decoder, "surface").get(decoder))
        assertFalse(decoder.running)
        Mockito.verify(codec).stop()
        Mockito.verify(codec).release()
    }

    @Test
    fun failingCodecIsReleasedAndSameSurfaceCanRetryThenRotate() {
        val surface = Mockito.mock(Surface::class.java)
        val rotated = Mockito.mock(Surface::class.java)
        Mockito.`when`(surface.isValid).thenReturn(true)
        Mockito.`when`(rotated.isValid).thenReturn(true)
        val failed = Mockito.mock(MediaCodec::class.java)
        val recovered = Mockito.mock(MediaCodec::class.java)
        val replacement = Mockito.mock(MediaCodec::class.java)
        Mockito.doThrow(IllegalStateException("codec start failed")).`when`(failed).start()
        Mockito.mockStatic(MediaCodec::class.java).use { factory ->
            factory.`when`<MediaCodec> { MediaCodec.createDecoderByType(AapVideoDecoder.MIME) }
                .thenReturn(failed, recovered, replacement)
            val decoder = AapVideoDecoder()
            decoder.setCodecConfig(byteArrayOf(0, 0, 1, 0x67, 1, 0, 0, 1, 0x68, 2))
            decoder.setSurface(surface, 800, 480)
            Mockito.verify(failed).release()
            assertFalse(decoder.running)
            decoder.setSurface(surface, 800, 480)
            Mockito.verify(recovered).start()
            assertTrue(decoder.running)
            decoder.setSurface(rotated, 480, 800)
            Mockito.verify(recovered).release()
            Mockito.verify(replacement).start()
            decoder.release()
            Mockito.verify(replacement).release()
        }
    }

    @Test
    fun synchronousFocusRegrantClearsBothDuckAndMute() {
        var ducked = false
        var muted = false
        val focus = AapAudioFocusHelper(app, { ducked = it }, { muted = it })
        val listener = field(focus, "listener").get(focus) as AudioManager.OnAudioFocusChangeListener
        try {
            assertTrue(focus.requestFocus())
            listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
            listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
            assertTrue(ducked)
            assertTrue(muted)
            assertTrue(focus.requestFocus())
            assertFalse(ducked)
            assertFalse(muted)
        } finally {
            focus.abandonFocus()
        }
    }

    @Test
    fun releasingOutsideVideoOrCancellingSendsExactlyOneUpAtTheLastValidPoint() {
        val activity = Robolectric.buildActivity(AndroidAutoActivity::class.java).get()
        val controller = Mockito.mock(AapProjectionController::class.java)
        field(activity, "controller").set(activity, controller)
        field(activity, "videoWidth").setInt(activity, 800)
        field(activity, "videoHeight").setInt(activity, 480)
        val view = View(app).apply { layout(0, 0, 800, 480) }
        val touch = activity.javaClass.getDeclaredMethod("onVideoTouch", View::class.java, MotionEvent::class.java)
            .also { it.isAccessible = true }
        fun send(action: Int, x: Float) {
            val event = MotionEvent.obtain(0, 16, action, x, 200f, 0)
            try {
                touch.invoke(activity, view, event)
            } finally {
                event.recycle()
            }
        }
        send(MotionEvent.ACTION_DOWN, 200f)
        send(MotionEvent.ACTION_MOVE, 799f)
        send(MotionEvent.ACTION_UP, 801f)
        send(MotionEvent.ACTION_DOWN, 70f)
        send(MotionEvent.ACTION_CANCEL, -1f)
        send(MotionEvent.ACTION_UP, 70f)
        send(MotionEvent.ACTION_DOWN, -1f)
        send(MotionEvent.ACTION_UP, 70f)
        field(activity, "controlBar").set(activity, View(app))
        field(activity, "controlBarVisible").setBoolean(activity, true)
        send(MotionEvent.ACTION_DOWN, 130f)
        send(MotionEvent.ACTION_MOVE, 200f)
        send(MotionEvent.ACTION_UP, 210f)
        val order = Mockito.inOrder(controller)
        order.verify(controller).sendTouch(200, 200, AapInputMessages.Action.DOWN)
        order.verify(controller).sendTouch(799, 200, AapInputMessages.Action.MOVED)
        order.verify(controller).sendTouch(799, 200, AapInputMessages.Action.UP)
        order.verify(controller).sendTouch(70, 200, AapInputMessages.Action.DOWN)
        order.verify(controller).sendTouch(70, 200, AapInputMessages.Action.UP)
        Mockito.verifyNoMoreInteractions(controller)
    }

    @Test
    fun notificationResumesExistingProjectionWithoutReconnectingOrChangingMode() {
        val service = Robolectric.buildService(DiPlaySessionService::class.java).create().get()
        val aa = Robolectric.buildActivity(AndroidAutoActivity::class.java).get()
        val controller = Mockito.mock(AapProjectionController::class.java)
        field(aa, "controller").set(aa, controller)
        val carLife = Robolectric.buildActivity(CarLifeActivity::class.java).get()
        val hiCar = Robolectric.buildActivity(HiCarActivity::class.java).get()
        for ((mode, activity) in listOf(
            DiPlaySessionService.MODE_ANDROID_AUTO to aa,
            DiPlaySessionService.MODE_CARLIFE to carLife,
            DiPlaySessionService.MODE_SAMSUNG_CARLINK to carLife,
            DiPlaySessionService.MODE_HICAR to hiCar,
        )) {
            service.onStartCommand(Intent().putExtra(DiPlaySessionService.EXTRA_MODE, mode), 0, 1)
            val note = shadowOf(service as Service).lastForegroundNotification
            val click = shadowOf(note.contentIntent).savedIntent
            assertEquals(activity.javaClass.name, click.component!!.className)
            assertEquals(DiPlaySessionService.ACTION_RETURN, click.action)
            assertTrue(click.flags and Intent.FLAG_ACTIVITY_REORDER_TO_FRONT != 0)
            val original = activity.intent
            activity.javaClass.getDeclaredMethod("onNewIntent", Intent::class.java)
                .apply { isAccessible = true }.invoke(activity, click)
            assertEquals(original, activity.intent)
        }
        Mockito.verifyNoInteractions(controller)
    }

    @Test
    fun notificationForAColdActivityRetainsTheSamsungProfileAndManualAddress() {
        val start = CarLifeActivity.intentForSamsungWireless(app, "192.0.2.24", independentAudio = true)
        val carLife = Robolectric.buildActivity(CarLifeActivity::class.java, start).get()
        val service = Robolectric.buildService(DiPlaySessionService::class.java).create().get()
        val owner = MirroringSessionCoordinator.acquire(Protocol.SAMSUNG_CARLINK) {}
        try {
            DiPlaySessionService.startForMode(carLife, DiPlaySessionService.MODE_SAMSUNG_CARLINK, owner) {}
            service.onStartCommand(shadowOf(app).nextStartedService, 0, 1)
            val click = shadowOf(shadowOf(service as Service).lastForegroundNotification.contentIntent).savedIntent
            assertEquals(start.getStringExtra(CarLifeActivity.EXTRA_PROFILE), click.getStringExtra(CarLifeActivity.EXTRA_PROFILE))
            assertEquals("192.0.2.24", click.getStringExtra(CarLifeActivity.EXTRA_HOST))
            assertTrue(click.getBooleanExtra(CarLifeActivity.EXTRA_INDEPENDENT_AUDIO, false))
        } finally {
            owner.release()
            DiPlaySessionService.stopAndroidSession(app, owner)
        }
    }

    @Test
    fun oldActivityAndOldNotificationCannotDisconnectReplacementEvenWithinSameProtocol() {
        val service = Robolectric.buildService(DiPlaySessionService::class.java).create().get()
        fun displayNotification(): Intent {
            service.onStartCommand(shadowOf(app).nextStartedService, 0, 1)
            val note = shadowOf(service as Service).lastForegroundNotification
            return shadowOf(note.actions.single().actionIntent).savedIntent
        }
        var preempted = false
        var disconnected = 0
        val original = MirroringSessionCoordinator.acquire(Protocol.CARLIFE) { preempted = true }
        DiPlaySessionService.startForMode(app, DiPlaySessionService.MODE_CARLIFE, original) { disconnected++ }
        val obsolete = displayNotification()
        val replaced = HiCarSessionBridge.startSession(app) { disconnected++ }
        val previousStop = displayNotification()
        val current = HiCarSessionBridge.startSession(app) { disconnected++ }
        try {
            val currentStop = displayNotification()
            assertTrue(preempted)
            original.release()
            DiPlaySessionService.stopAndroidSession(app, original)
            HiCarSessionBridge.stopSession(app, replaced)
            DiPlaySessionService.stopAndroidSession(app, null)
            assertTrue(current.current)
            assertNull(shadowOf(app).nextStoppedService)
            service.onStartCommand(obsolete, 0, 2)
            service.onStartCommand(previousStop, 0, 3)
            assertEquals(0, disconnected)
            assertTrue(current.current)
            service.onStartCommand(currentStop, 0, 4)
            assertEquals(1, disconnected)
            assertFalse(current.current)
        } finally {
            HiCarSessionBridge.stopSession(app, current)
        }
    }
}
