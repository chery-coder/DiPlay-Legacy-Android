package com.shilapi.xcertplay

import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import com.shilapi.xcertplay.media.AndroidMediaSink

/** Owns the texture wrapper and the display callbacks, never a framework-owned SurfaceView surface. */
internal class CarPlayHostSurfaces(
    private val liveSink: () -> AndroidMediaSink?,
    private val retiringSinks: Collection<AndroidMediaSink>,
    private val isDestroyed: () -> Boolean,
    private val fallbackHolder: () -> SurfaceHolder?,
    private val smoothVideo: () -> Boolean,
    private val attachSurface: (Surface) -> Unit,
    private val reapplyVideoLayout: () -> Unit,
    private val scheduleDisplaySize: (Int, Int) -> Unit,
    private val appendLog: (String) -> Unit,
) : TextureView.SurfaceTextureListener, SurfaceHolder.Callback {
    private val videoSurfaceOwner = CarPlayVideoSurfaceOwner<Surface>(
        detach = { surface ->
            liveSink()?.clearSurface(SCREEN_TYPE_MAIN, surface)
            liveSink()?.clearSurface(SCREEN_TYPE_ALT, surface)
        },
        release = { it.release() },
    )
    val currentSurface: Surface? get() = videoSurfaceOwner.current
    private var currentSurfaceTexture: SurfaceTexture? = null

    fun restore(surface: Surface) = videoSurfaceOwner.replace(surface, releaseOnDetach = false)

    fun clear() {
        videoSurfaceOwner.clear()
        currentSurfaceTexture = null
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        val existing = currentSurface
        val surface = if (
            existing != null &&
            currentSurfaceTexture === texture &&
            existing.isValid
        ) {
            existing
        } else {
            Surface(texture).also {
                videoSurfaceOwner.replace(it, releaseOnDetach = true)
                currentSurfaceTexture = texture
            }
        }
        appendLog(if (existing === surface) "Texture surface reused" else "Texture surface created")
        attachSurface(surface)
        // Like the SurfaceView path: after a surface rebuild (e.g. the reverse camera took
        // the display and gave it back, #250/#214) a still CarPlay screen sends no frames,
        // so ask for one or the screen stays black even though audio keeps playing.
        liveSink()?.refreshPicture(SCREEN_TYPE_MAIN)
        // Issue #290: a surface rebuild can land while the view is still at an
        // intermediate size; the two-stage reapply (immediate + posted/settle)
        // is the only pass guaranteed to run again once the size has settled.
        reapplyVideoLayout()
        scheduleDisplaySize(width, height)
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {
        reapplyVideoLayout()
        scheduleDisplaySize(width, height)
    }

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        if (currentSurfaceTexture !== texture) return true
        currentSurface?.let(videoSurfaceOwner::clear)
        currentSurfaceTexture = null
        appendLog("Texture surface destroyed")
        return true
    }

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit

    override fun surfaceCreated(holder: SurfaceHolder) {
        if (isDestroyed() || holder !== fallbackHolder()) return
        val surface = holder.surface
        videoSurfaceOwner.replace(surface, releaseOnDetach = false)
        appendLog("SurfaceView video surface created valid=${surface.isValid}")
        attachSurface(surface)
        // A still CarPlay screen sends no frames, so ask for one so the screen is immediately populated.
        liveSink()?.refreshPicture(SCREEN_TYPE_MAIN)
        // Issue #290: same two-stage reapply as the TextureView path — a rebuild
        // with no following display-size change otherwise never refits.
        reapplyVideoLayout()
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (holder !== fallbackHolder()) return
        // Holder dimensions describe the fitted video, not the host window/CarPlay canvas.
        reapplyVideoLayout()
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        val surface = holder.surface
        // The SurfaceHolder contract: nothing may render to the surface once this returns. Every decoder
        // is asked at once, then waited for against one deadline; each confirms once it has moved,
        // parked or released its codec, and closing decoders count once their workers exit. With
        // smooth video the live session's main decoder parks off screen and keeps its state.
        val live = liveSink()
        val detaches = (listOfNotNull(live) + retiringSinks).distinct()
            .map { owner -> owner.beginSurfaceDetach(surface, parkMain = smoothVideo() && owner === live) }
        val confirmed = detaches.map { it.await() }.all { it }
        videoSurfaceOwner.clear(surface)
        appendLog("SurfaceView video surface destroyed detachConfirmed=$confirmed")
    }

    private companion object {
        const val SCREEN_TYPE_MAIN = 110
        const val SCREEN_TYPE_ALT = 111
    }
}
