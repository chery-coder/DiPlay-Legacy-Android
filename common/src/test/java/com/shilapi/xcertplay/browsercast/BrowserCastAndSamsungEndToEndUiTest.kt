package com.shilapi.xcertplay.browsercast

import android.graphics.drawable.BitmapDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import com.shilapi.xcertplay.AndroidAutoActivity
import com.shilapi.xcertplay.CarPlayHostActivity
import com.shilapi.xcertplay.DiPlayActivity
import com.shilapi.xcertplay.DiPlayPreferences
import com.shilapi.xcertplay.MirroringSessionCoordinator
import com.shilapi.xcertplay.carlife.CarLifeActivity
import com.shilapi.xcertplay.carlife.CarLifeProfile
import com.shilapi.xcertplay.hicar.HiCarActivity
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.mirroring.PrimaryPlatform
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.BufferedInputStream
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class BrowserCastAndSamsungEndToEndUiTest {

    private val context get() = RuntimeEnvironment.getApplication()

    @After
    fun tearDown() {
        BrowserCastHub.stopServer()
        MirroringSessionCoordinator.stopAll()
        context.getSharedPreferences("diplay", 0).edit().clear().commit()
        context.getSharedPreferences("carlife", 0).edit().clear().commit()
    }

    @Test
    @Config(sdk = [29], qualifiers = "zh-rCN-w1024dp-h600dp-land")
    fun iosHomeExposesBrowserCastAndLaunchesActivity() {
        DiPlayPreferences.savePrimaryPlatform(context, PrimaryPlatform.IOS)
        val controller = Robolectric.buildActivity(DiPlayActivity::class.java).setup()
        val activity = controller.get()
        try {
            val btn = findText(activity.findViewById(android.R.id.content), activity.getString(R.string.browser_cast_home_btn))
            assertNotNull("iOS home must show Browser Cast button", btn)
            assertEquals(View.VISIBLE, btn!!.visibility)
            btn.performClick()

            val next = shadowOf(activity).nextStartedActivity
            assertNotNull(next)
            assertEquals(BrowserCastActivity::class.java.name, next.component?.className)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    @Config(sdk = [29], qualifiers = "zh-rCN-w480dp-h800dp-port")
    fun androidHomePortraitLaunchesSamsungCarLinkAndBrowserCast() {
        DiPlayPreferences.savePrimaryPlatform(context, PrimaryPlatform.ANDROID)
        val controller = Robolectric.buildActivity(DiPlayActivity::class.java).setup()
        val activity = controller.get()
        try {
            val root = activity.findViewById<ViewGroup>(android.R.id.content)
            val samsungBtn = findText(root, activity.getString(R.string.android_home_samsung_launch))
            assertNotNull("Portrait Android home must show Samsung CarLink button", samsungBtn)
            samsungBtn!!.performClick()

            val samsungIntent = shadowOf(activity).nextStartedActivity
            assertEquals(CarLifeActivity::class.java.name, samsungIntent.component?.className)
            assertEquals(CarLifeProfile.SAMSUNG_CARLINK.id, samsungIntent.getStringExtra(CarLifeActivity.EXTRA_PROFILE))

            val browserBtn = findText(root, activity.getString(R.string.android_home_browser_cast_launch))
            assertNotNull("Portrait Android home must show Browser Cast button", browserBtn)
            browserBtn!!.performClick()

            val browserIntent = shadowOf(activity).nextStartedActivity
            assertEquals(BrowserCastActivity::class.java.name, browserIntent.component?.className)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    @Config(sdk = [29], qualifiers = "zh-rCN-w1024dp-h600dp-land")
    fun browserCastActivityFullControlsAndQuickLaunchersLandscape() {
        verifyBrowserCastActivityFlow()
    }

    @Test
    @Config(sdk = [29], qualifiers = "zh-rCN-w480dp-h800dp-port")
    fun browserCastActivityCompactPortraitLayoutAndControls() {
        verifyBrowserCastActivityFlow()
    }

    @Test
    @Config(sdk = [29], qualifiers = "zh-rCN-w800dp-h480dp-land")
    fun samsungCarLinkActivityShowsOneUiGuidanceAndAcquiresCoordinator() {
        val intent = CarLifeActivity.intentForSamsungWireless(context)
        val controller = Robolectric.buildActivity(CarLifeActivity::class.java, intent).setup()
        val activity = controller.get()
        try {
            val root = activity.findViewById<ViewGroup>(android.R.id.content)
            assertNotNull(findText(root, activity.getString(R.string.samsung_carlink_title)))
            assertEquals(MirroringSessionCoordinator.Protocol.SAMSUNG_CARLINK, MirroringSessionCoordinator.activeProtocol)

            val browserBtn = findText(root, "浏览器投屏")
            assertNotNull("CarLife waiting panel must expose Browser Cast shortcut", browserBtn)
            browserBtn!!.performClick()
            val next = shadowOf(activity).nextStartedActivity
            assertEquals(BrowserCastActivity::class.java.name, next.component?.className)
        } finally {
            controller.pause().stop().destroy()
        }
        assertEquals(null, MirroringSessionCoordinator.activeProtocol)
    }

    @Test
    @Config(sdk = [29])
    fun lateStartedServerReplaysCachedCarPlayAvccToBrowserClient() {
        val idrRequested = CountDownLatch(1)
        val iosTarget = object : BrowserCastTarget {
            override val protocolId = "carplay"
            override val protocolLabel = "Apple CarPlay"
            override val platform = BrowserCastPlatform.IOS
            override val videoSupported = true
            override val audioAvailable = true
            override fun onTouch(event: BrowserCastTouchEvent) = Unit
            override fun onKey(key: BrowserCastKey) = Unit
            override fun onRequestKeyframe() {
                idrRequested.countDown()
            }
        }

        // Simulate CarPlay already running and emitting avcC BEFORE user opens Browser Cast.
        BrowserCastHub.registerTarget(iosTarget)
        val sps = byteArrayOf(0x67, 0x64, 0x00, 0x28, 0xac.toByte(), 0xd9.toByte(), 0x40)
        val pps = byteArrayOf(0x68, 0xee.toByte(), 0x3c, 0x80.toByte())
        val avcC = byteArrayOf(
            0x01, 0x64, 0x00, 0x28, 0xff.toByte(),
            0xe1.toByte(), 0x00, sps.size.toByte(),
            *sps,
            0x01, 0x00, pps.size.toByte(),
            *pps,
        )
        BrowserCastHub.publishAvccConfig(avcC, 1280, 720)

        // Now start server late and verify a newly connecting browser immediately receives BIN_VIDEO_INIT.
        val port = BrowserCastHub.startServer(context, port = 0)
        assertTrue(idrRequested.await(2, TimeUnit.SECONDS))

        Socket("127.0.0.1", port).use { ws ->
            ws.soTimeout = 3000
            val out = ws.getOutputStream()
            val input = BufferedInputStream(ws.getInputStream())
            val handshake = "GET /ws HTTP/1.1\r\n" +
                "Host: 127.0.0.1:$port\r\n" +
                "Upgrade: websocket\r\n" +
                "Connection: Upgrade\r\n" +
                "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n" +
                "Sec-WebSocket-Version: 13\r\n\r\n"
            out.write(handshake.toByteArray(Charsets.US_ASCII))
            out.flush()
            val sb = StringBuilder()
            while (!sb.endsWith("\r\n\r\n")) {
                val c = input.read()
                if (c < 0) break
                sb.append(c.toChar())
            }
            assertTrue(sb.toString().contains("101 Switching Protocols"))

            var sawInit = false
            val deadline = System.currentTimeMillis() + 2500
            while (System.currentTimeMillis() < deadline && !sawInit) {
                val frame = BrowserCastWebSocket.readFrame(input) ?: break
                if (frame.opcode == BrowserCastWebSocket.OPCODE_BINARY &&
                    frame.payload.isNotEmpty() &&
                    frame.payload[0] == BrowserCastProtocol.BIN_VIDEO_INIT
                ) {
                    sawInit = true
                }
            }
            assertTrue("Late-started server must replay cached avcC init segment to browser", sawInit)
        }
        BrowserCastHub.unregisterTarget(iosTarget)
    }

    private fun verifyBrowserCastActivityFlow() {
        DiPlayPreferences.saveBrowserCastPort(context, 0)
        val controller = Robolectric.buildActivity(BrowserCastActivity::class.java).setup()
        val activity = controller.get()
        try {
            assertTrue("BrowserCastActivity must auto-start server", BrowserCastHub.isRunning())
            val root = activity.findViewById<ViewGroup>(android.R.id.content)

            // Verify LAN URL and QR code bitmap rendered
            val allTexts = collectTexts(root)
            assertTrue("LAN URL should be displayed", allTexts.any { it.text.toString().startsWith("http://") })
            val qrView = collectViews(root).filterIsInstance<ImageView>().firstOrNull()
            assertNotNull("QR ImageView must exist", qrView)
            val qrDrawable = qrView!!.drawable as? BitmapDrawable
            assertNotNull("QR bitmap must be rendered", qrDrawable?.bitmap)

            // Toggle audio forwarding
            val audioBtn = findText(root, activity.getString(R.string.browser_cast_audio_on))
            assertNotNull(audioBtn)
            audioBtn!!.performClick()
            assertFalse(BrowserCastHub.isAudioForwardEnabled())
            assertEquals(activity.getString(R.string.browser_cast_audio_off), audioBtn.text.toString())

            // Toggle server stop -> start
            val stopBtn = findText(root, activity.getString(R.string.browser_cast_stop))
            assertNotNull(stopBtn)
            stopBtn!!.performClick()
            assertFalse(BrowserCastHub.isRunning())
            assertEquals(activity.getString(R.string.browser_cast_start), stopBtn.text.toString())
            stopBtn.performClick()
            assertTrue(BrowserCastHub.isRunning())

            // Verify all 5 quick-launchers fire exact target activities while server stays running
            findText(root, activity.getString(R.string.browser_cast_launch_carplay))!!.performClick()
            assertEquals(CarPlayHostActivity::class.java.name, shadowOf(activity).nextStartedActivity.component?.className)

            findText(root, activity.getString(R.string.browser_cast_launch_samsung))!!.performClick()
            val samsungIntent = shadowOf(activity).nextStartedActivity
            assertEquals(CarLifeActivity::class.java.name, samsungIntent.component?.className)
            assertEquals(CarLifeProfile.SAMSUNG_CARLINK.id, samsungIntent.getStringExtra(CarLifeActivity.EXTRA_PROFILE))
            assertTrue(samsungIntent.getBooleanExtra(CarLifeActivity.EXTRA_INDEPENDENT_AUDIO, false))

            findText(root, activity.getString(R.string.browser_cast_launch_carlife))!!.performClick()
            assertEquals(CarLifeActivity::class.java.name, shadowOf(activity).nextStartedActivity.component?.className)

            findText(root, activity.getString(R.string.browser_cast_launch_aa))!!.performClick()
            assertEquals(AndroidAutoActivity::class.java.name, shadowOf(activity).nextStartedActivity.component?.className)

            findText(root, activity.getString(R.string.browser_cast_launch_hicar))!!.performClick()
            assertEquals(HiCarActivity::class.java.name, shadowOf(activity).nextStartedActivity.component?.className)

            assertTrue("Server must stay running in background after launching protocols", BrowserCastHub.isRunning())
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun collectViews(view: View): List<View> {
        val out = mutableListOf(view)
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) out.addAll(collectViews(view.getChildAt(i)))
        }
        return out
    }

    private fun collectTexts(view: View): List<TextView> =
        collectViews(view).filterIsInstance<TextView>()

    private fun findText(root: View, text: String): TextView? =
        collectTexts(root).firstOrNull { it.text.toString() == text }
}
