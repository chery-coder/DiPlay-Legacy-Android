package com.shilapi.xcertplay

import com.shilapi.xcertplay.airplay.AirPlayContact
import com.shilapi.xcertplay.airplay.AirPlayKnobState
import com.shilapi.xcertplay.airplay.CarPlayMediaButton
import com.shilapi.xcertplay.airplay.VideoCodec
import com.shilapi.xcertplay.browsercast.BrowserCastHub
import com.shilapi.xcertplay.browsercast.BrowserCastKey
import com.shilapi.xcertplay.browsercast.BrowserCastPlatform
import com.shilapi.xcertplay.browsercast.BrowserCastTarget
import com.shilapi.xcertplay.browsercast.BrowserCastTouchAction
import com.shilapi.xcertplay.browsercast.BrowserCastTouchEvent
import com.shilapi.xcertplay.media.AndroidMediaSink
import com.shilapi.xcertplay.orchestration.CarPlayController

/** Keeps taps bound to the active host, including when a background session is adopted. */
internal class CarPlayBrowserCastBinding(
    private val controller: () -> CarPlayController?,
    private val sink: () -> AndroidMediaSink?,
    private val displayWidth: () -> Int,
    private val displayHeight: () -> Int,
) {
    @Volatile
    private var browserCastTarget: BrowserCastTarget? = null

    fun detach(oldSink: AndroidMediaSink?) {
        oldSink?.rawVideoTap = null
        oldSink?.rawAudioTap = null
        browserCastTarget?.let { BrowserCastHub.unregisterTarget(it) }
        browserCastTarget = null
    }

    fun attach(targetSink: AndroidMediaSink) {
        val target = object : BrowserCastTarget {
            override val protocolId: String = "carplay"
            override val protocolLabel: String = "Apple CarPlay"
            override val platform = BrowserCastPlatform.IOS
            override val videoSupported: Boolean = true
            override val audioAvailable: Boolean = true
            override fun onTouch(event: BrowserCastTouchEvent) {
                val ctrl = controller() ?: return
                val contacts = event.pointers.take(2).mapIndexed { index, ptr ->
                    AirPlayContact(
                        id = index,
                        x = ptr.x.coerceIn(0.0, 1.0),
                        y = ptr.y.coerceIn(0.0, 1.0),
                        down = ptr.down &&
                            event.action != BrowserCastTouchAction.UP &&
                            event.action != BrowserCastTouchAction.CANCEL,
                    )
                }
                if (contacts.isNotEmpty()) ctrl.sendTouch(contacts)
            }

            override fun onKey(key: BrowserCastKey) {
                val ctrl = controller() ?: return
                when (key) {
                    BrowserCastKey.VOICE -> ctrl.requestSiri()
                    BrowserCastKey.PLAY_PAUSE ->
                        ctrl.sendMediaButton(CarPlayMediaButton.PLAY_PAUSE)
                    BrowserCastKey.NEXT ->
                        ctrl.sendMediaButton(CarPlayMediaButton.NEXT)
                    BrowserCastKey.PREV ->
                        ctrl.sendMediaButton(CarPlayMediaButton.PREVIOUS)
                    BrowserCastKey.HOME ->
                        ctrl.sendKnob(AirPlayKnobState(home = true), momentary = true)
                    BrowserCastKey.BACK ->
                        ctrl.sendKnob(AirPlayKnobState(back = true), momentary = true)
                    BrowserCastKey.NAV,
                    BrowserCastKey.MUSIC ->
                        ctrl.sendKnob(AirPlayKnobState(home = true), momentary = true)
                }
            }

            override fun onRequestKeyframe() {
                sink()?.refreshPicture(SCREEN_TYPE_MAIN)
                controller()?.takeMainAudioAndScreen()
            }
        }
        browserCastTarget = target
        var activeCodec = VideoCodec.H264
        targetSink.rawVideoTap = object : AndroidMediaSink.RawVideoTap {
            override fun onVideoConfig(
                type: Int,
                codec: VideoCodec,
                codecData: ByteArray,
            ) {
                if (type != SCREEN_TYPE_MAIN) return
                activeCodec = codec
                if (codec == VideoCodec.H265) {
                    BrowserCastHub.updateVideoAvailability(
                        target,
                        supported = false,
                        hint = "当前 CarPlay 处于 HEVC/H.265 模式，请在「设置 → 高级 → HEVC 视频」关闭后重连以启用浏览器投屏",
                    )
                    return
                }
                val w = displayWidth()
                val h = displayHeight()
                BrowserCastHub.registerTarget(target)
                BrowserCastHub.updateVideoAvailability(target, supported = true, hint = "")
                BrowserCastHub.publishAvccConfig(
                    codecData,
                    w,
                    h,
                )
            }

            override fun onVideoFrame(type: Int, naluBytes: ByteArray) {
                if (type != SCREEN_TYPE_MAIN || activeCodec == VideoCodec.H265) return
                val w = displayWidth()
                val h = displayHeight()
                BrowserCastHub.publishAnnexBFrame(
                    naluBytes,
                    w,
                    h,
                )
            }

            override fun onScreenStreamActive(type: Int, active: Boolean) {
                if (type != SCREEN_TYPE_MAIN) return
                if (active) {
                    BrowserCastHub.registerTarget(target)
                } else {
                    BrowserCastHub.unregisterTarget(target)
                }
            }
        }
        targetSink.rawAudioTap = { rate, ch, pcm, off, len ->
            BrowserCastHub.publishPcmAudio(rate, ch, pcm, off, len)
        }
    }

    private companion object {
        const val SCREEN_TYPE_MAIN = 110
    }
}
