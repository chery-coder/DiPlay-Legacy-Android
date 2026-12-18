package com.shilapi.xcertplay

import android.content.Intent
import android.graphics.Matrix
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.Surface
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.shilapi.xcertplay.media.CarPlayVideoLayout

/** Fitting and settling of the main video output, bound to one activity's surface lifetime. */
internal class CarPlayHostVideoLayout(
    private val activity: CarPlayHostActivity,
    private val viewport: () -> View?,
    private val currentFallback: () -> SurfaceView?,
    private val contentRect: (Int, Int) -> CarPlayVideoLayout,
    private val refreshPicture: () -> Unit,
    private val reverseCameraActive: () -> Boolean,
    private val canRefront: () -> Boolean,
    private val placeSidePanel: (Int, Int) -> Unit,
    private val appendLog: (String) -> Unit,
) {
    private var fallbackVideoBounds: CarPlaySurfaceBounds? = null
    /** Issue #290: size established by the latest grow re-add, with its timestamp. */
    private var surfaceReaddBounds: CarPlaySurfaceBounds? = null
    // Issue #363: the view instance the shrink-guard baseline belongs to. A
    // different instance means a newly created surface, whose first
    // established size must arm the baseline (see updateVideoLayout).
    private var surfaceBaselineView: SurfaceView? = null
    private var surfaceReaddAtMs: Long = 0L
    private var dockRefrontAttempts = 0
    private var dockRefrontLastAttemptMs = 0L

    fun clear() {
        fallbackVideoBounds = null
        surfaceBaselineView = null
    }

    /**
     * Issue #290: true while [bounds] is a transitional shrink below the size the
     * surface was established at (initial creation, #363, or the latest grow
     * re-add), inside the same settle window the
     * reapply listener uses (3 s). A genuine later shrink (a new reverse entry)
     * either exceeds the re-added size or arrives after the window and applies
     * normally.
     */
    private fun isTransitionalShrinkAfterReadd(bounds: CarPlaySurfaceBounds): Boolean {
        val readd = surfaceReaddBounds ?: return false
        if (bounds.width >= readd.width || bounds.height >= readd.height) return false
        return SystemClock.elapsedRealtime() - surfaceReaddAtMs < 3_000L
    }

    /**
     * Issue #363 (v0.3.14 retest): the head unit's dock bar can squeeze the
     * window vertically long after the settle window above — the layout fit
     * then shrinks the surface proportionally (a 1024x600 canvas fitted into
     * a 1024x500 window becomes 854x500) and the black borders latch. That
     * squeeze is not a content size change: the window keeps its width, only
     * its height is compressed, the fit is height-driven (the fitted bounds
     * fill the squeezed height and keep the canvas aspect), and the session
     * canvas itself is unchanged. Recognize it at any age and keep the
     * established size: the window clips the surface while the bar is up
     * and the picture is intact when it drops. A genuine reverse entry is
     * not this — while reversing, the reverse flag is set and the video
     * view has already yielded the display surface.
     */
    /**
     * Issue #363: the reporter's discriminator proved the dock bar is
     * dropped by task re-fronting, not by focus gain (focus returns after
     * every reverse exit and the bar stays). Bounded per squeeze episode
     * (3 attempts, 5 s apart) so a
     * launcher that refuses is not fought forever; the episode resets
     * when full height is restored.
     *
     * The start target is the launcher activity with NEW_TASK — the exact
     * form the reporter's manual test proved. The first implementation
     * re-fronted this host itself with REORDER_TO_FRONT, which the
     * v0.3.15 retest showed is a no-op: a singleTask host already at the
     * top of its own task has nothing to reorder, only onNewIntent fires
     * and the window layer never moves.
     */
    private fun maybeRefrontForDockBar() {
        if (!canRefront()) return
        val now = SystemClock.elapsedRealtime()
        if (dockRefrontAttempts >= 3 || now - dockRefrontLastAttemptMs < 5_000L) return
        dockRefrontAttempts += 1
        dockRefrontLastAttemptMs = now
        appendLog("Display: dock squeeze detected; bringing the app task to the front (attempt $dockRefrontAttempts)")
        runCatching {
            activity.startActivity(
                Intent(activity, DiPlayActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }.onFailure { appendLog("Display: task re-front failed: ${it.message}") }
    }

    private fun isDockSqueezedShrink(bounds: CarPlaySurfaceBounds, viewWidth: Int, viewHeight: Int): Boolean {
        if (reverseCameraActive()) return false
        val baseline = surfaceReaddBounds ?: return false
        if (bounds.width >= baseline.width || bounds.height >= baseline.height) return false
        if (viewHeight - bounds.height > 1) return false
        // The squeezed fit keeps the established aspect (within rounding).
        // Compare against the baseline, not the current display size: a
        // display-changed callback can rewrite the latter to the squeezed
        // size before this layout pass runs, which made a canvas-referenced
        // comparison fail and let the small size through (v0.3.15 retest).
        return kotlin.math.abs(bounds.width * baseline.height - bounds.height * baseline.width) <= baseline.height
    }

    fun updateVideoLayout(viewWidth: Int, viewHeight: Int) {
        val view = viewport() ?: return
        if (viewWidth <= 0 || viewHeight <= 0) return
        val content = contentRect(viewWidth, viewHeight)
        val fallback = currentFallback()
        if (fallback != null) {
            val bounds = CarPlaySurfaceBounds.from(content)
            if (fallback !== surfaceBaselineView && bounds.width > 0 && bounds.height > 0) {
                // Issue #363: arm the shrink-guard baseline from CREATION,
                // not from a size change. The 0.3.9 arming sat inside the
                // bounds-changed branch below; when a recreated surface's
                // first size equalled the previous surface's last bounds
                // (both 1024x600), that branch never ran, no baseline was
                // recorded, and the settle shrink 0.7 s later applied
                // unguarded. Keying on the view instance cannot miss:
                // every new surface arms at the first size it establishes.
                surfaceBaselineView = fallback
                surfaceReaddBounds = bounds
                surfaceReaddAtMs = SystemClock.elapsedRealtime()
            }
            // Issue #290 (0.3.5 retest): right after the grow re-add below recreates
            // the Surface at the restored size, the video view passes through a
            // transitional smaller size; fitting to it would setFixedSize the new
            // Surface back down and the settle listener would keep re-asserting
            // the small size, so the loop ended small instead of converging.
            val readdBounds = surfaceReaddBounds
            if (dockRefrontAttempts > 0 && readdBounds != null &&
                bounds.height >= readdBounds.height) {
                appendLog("Display: full height restored; dock re-front episode closed (attempts=$dockRefrontAttempts)")
                dockRefrontAttempts = 0
            }
            val transitionalShrink = fallbackVideoBounds != bounds && isTransitionalShrinkAfterReadd(bounds)
            if (transitionalShrink) {
                appendLog(
                    "Display: ignored transitional shrink to ${bounds.width}x${bounds.height} " +
                        "after surface re-add; keeping ${surfaceReaddBounds?.width}x${surfaceReaddBounds?.height}",
                )
            }
            val dockSqueezedShrink = fallbackVideoBounds != bounds && !transitionalShrink &&
                isDockSqueezedShrink(bounds, viewWidth, viewHeight)
            if (dockSqueezedShrink) {
                appendLog(
                    "Display: ignored dock-squeezed shrink to ${bounds.width}x${bounds.height}; " +
                        "keeping ${surfaceReaddBounds?.width}x${surfaceReaddBounds?.height}",
                )
                maybeRefrontForDockBar()
            }
            if (fallbackVideoBounds != bounds && !transitionalShrink && !dockSqueezedShrink) {
                val previousBounds = fallbackVideoBounds
                fallbackVideoBounds = bounds
                if (previousBounds == null && bounds.width > 0 && bounds.height > 0) {
                    // Issue #363: the transitional-shrink guard below was only
                    // armed by the grow re-add, so a surface created directly
                    // at its full size (Activity resume) had no baseline: the
                    // settle shrink ~1 s later applied and latched, leaving
                    // black borders. Arm the same baseline at first
                    // establishment; a genuine shrink after the window still
                    // applies normally.
                    surfaceReaddBounds = bounds
                    surfaceReaddAtMs = SystemClock.elapsedRealtime()
                }
                fallback.layoutParams = FrameLayout.LayoutParams(bounds.width, bounds.height,
                    Gravity.TOP or Gravity.LEFT).apply {
                    leftMargin = bounds.left
                    topMargin = bounds.top
                }
                if (bounds.width > 0 && bounds.height > 0) {
                    fallback.holder.setFixedSize(bounds.width, bounds.height)
                    // Issue #290: the reapply log alone could not prove whether
                    // this branch ran, so a retest could not tell a skipped
                    // resize from a resize the Surface ignored. Trace it.
                    appendLog(
                        "Display: fallback surface fixed size " +
                            "${bounds.width}x${bounds.height} (was " +
                            "${previousBounds?.width}x${previousBounds?.height})",
                    )
                }
                fallback.requestLayout()
                fallback.invalidate()
                if (previousBounds != null && bounds.height > previousBounds.height) {
                    surfaceReaddBounds = bounds
                    surfaceReaddAtMs = SystemClock.elapsedRealtime()
                    // Issue #290: on some firmwares a live Surface ignores
                    // setFixedSize — the size is latched at creation. A
                    // reverse window is shorter than full screen, so on the
                    // return trip the window grows back taller but the
                    // surface stays at the reverse size, leaving borders on
                    // all four sides until something rebuilds it (re-entering
                    // from the desktop recreates the surface, which is why
                    // that workaround clears the borders). Force one
                    // recreation here: remove the view and re-add it so
                    // a new surface is created at the fixed size requested
                    // above. Height growth is the reverse-return signature;
                    // width-only growth (dock reveal) is left untouched.
                    // Issue #290 (0.3.4 retest): hiding and re-showing the
                    // same view did NOT recreate its Surface on this
                    // firmware — the picture stayed at the reverse size
                    // even though the recreate log fired. Removing the
                    // view from its parent and re-adding it forces
                    // surfaceDestroyed / surfaceCreated, the same
                    // lifecycle desktop re-entry already survives.
                    val parent = fallback.parent as? ViewGroup
                    if (parent != null) {
                        // Issue #290 (0.3.5/0.3.6 startup crash): removing and
                        // re-adding the view synchronously inside this layout
                        // pass crashes on Android 5.1.1 — the following layout
                        // dereferences the SurfaceView's not-yet-ready window
                        // (startup size oscillation 600->500->600, 6 of 6
                        // crashes). Post it to after the current traversal
                        // and re-validate the view state there.
                        fallback.post {
                            if (activity.isDestroyed || currentFallback() !== fallback) return@post
                            val currentParent = fallback.parent as? ViewGroup ?: return@post
                            val index = currentParent.indexOfChild(fallback)
                            if (index < 0) return@post
                            currentParent.removeView(fallback)
                            currentParent.addView(fallback, index, fallback.layoutParams)
                            appendLog(
                                "Display: fallback surface re-add after grow to " +
                                    "${bounds.width}x${bounds.height} (was " +
                                    "${previousBounds.width}x${previousBounds.height})",
                            )
                            refreshPicture()
                        }
                    } else {
                        fallback.visibility = View.GONE
                        fallback.post {
                            if (currentFallback() === fallback) fallback.visibility = View.VISIBLE
                        }
                        appendLog(
                            "Display: fallback surface re-add after grow to " +
                                "${bounds.width}x${bounds.height} (was " +
                                "${previousBounds.width}x${previousBounds.height})",
                        )
                    }
                }
                if (previousBounds != null && (bounds.width > previousBounds.width || bounds.height > previousBounds.height)) {
                    refreshPicture()
                }
            }
        } else {
            (view as? TextureView)?.setTransform(Matrix().apply {
                setScale(content.width / viewWidth, content.height / viewHeight)
                postTranslate(content.left, content.top)
            })
        }
        placeSidePanel(viewWidth, viewHeight)
    }

    /**
     * Recompute the fitted video bounds now and once more after the pending layout
     * pass. Around camera shrink/restore cycles some ROMs deliver the size change
     * before the video view has actually been laid out at it, so a single pass can
     * fit the picture to the size the window just left — the picture then stays
     * letterboxed at the shrunken size until the process restarts (issue #290).
     */
    fun reapplyVideoLayout() {
        val view = viewport() ?: return
        updateVideoLayout(view.width, view.height)
        view.post {
            if (activity.isDestroyed || viewport() !== view) return@post
            updateVideoLayout(view.width, view.height)
            // Issue #290: the recompute left no trace in a report, so a retest
            // could not prove whether it ran. Log the settled view size and the
            // fitted content size it produced.
            val content = contentRect(view.width, view.height)
            appendLog(
                "Display: video layout reapplied view=${view.width}x${view.height} " +
                    "content=${content.width.toInt()}x${content.height.toInt()}",
            )
            armSettledVideoReapply(view)
        }
    }

    /**
     * Issue #290: some ROMs settle the video view's size over several layout
     * passes after a camera cycle, so even the posted recompute can run against
     * a mid-transition size and nothing re-triggers it afterwards. Recompute
     * on every size change inside the settle window, then disarm; the delayed
     * disarm keeps a later unrelated resize from being mistaken for this
     * cycle's settle. (An earlier one-shot version removed the listener on
     * the first change, so an intermediate size consumed it and the final
     * size never recomputed — the stuck small canvas behind the reverse
     * black border and the first-entry bottom bar.)
     */
    private fun armSettledVideoReapply(view: View) {
        val listener = object : View.OnLayoutChangeListener {
            override fun onLayoutChange(
                changedView: View, left: Int, top: Int, right: Int, bottom: Int,
                oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int,
            ) {
                if ((right - left) == (oldRight - oldLeft) && (bottom - top) == (oldBottom - oldTop)) return
                if (activity.isDestroyed || viewport() !== changedView) return
                updateVideoLayout(changedView.width, changedView.height)
                val content = contentRect(changedView.width, changedView.height)
                appendLog(
                    "Display: video layout reapplied after settle view=${changedView.width}x${changedView.height} " +
                        "content=${content.width.toInt()}x${content.height.toInt()}",
                )
                refreshPicture()
            }
        }
        view.addOnLayoutChangeListener(listener)
        view.postDelayed({ runCatching { view.removeOnLayoutChangeListener(listener) } }, 3_000L)
    }
}
