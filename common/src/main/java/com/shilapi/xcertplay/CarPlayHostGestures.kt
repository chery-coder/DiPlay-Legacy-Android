package com.shilapi.xcertplay

import android.view.MotionEvent
import android.view.View

/** Tracks multi-finger settings swipes and one-finger dock swipes independently of projection input. */
internal class CarPlayHostGestures(
    private val dp: (Int) -> Int,
    private val onSettingsStart: (Int) -> Unit,
    private val openSettingsMenu: () -> Unit,
    private val extendDockTimeout: () -> Unit,
    private val revealDockTemporarily: (View) -> Unit,
    private val hideDock: (View) -> Unit,
) {
    private var gestureSequenceActive = false
    private var gestureTracking = false
    private var gestureStartX = 0f
    private var gestureStartY = 0f
    private var dockEdgeSwipeActive = false
    private var dockEdgeStartX = 0f
    private var dockEdgeStartY = 0f
    private var dockCloseSwipeActive = false
    private var dockCloseStartX = 0f
    private var dockCloseStartY = 0f
    private var dockGestureIntercepted = false

    fun resetSettings() {
        gestureSequenceActive = false
        gestureTracking = false
    }

    fun resetDock() {
        dockEdgeSwipeActive = false
        dockCloseSwipeActive = false
        dockGestureIntercepted = false
    }

    fun consumeSettings(event: MotionEvent, gestureFingerCount: Int): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                resetSettings()
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.pointerCount == gestureFingerCount && !gestureSequenceActive) {
                    gestureSequenceActive = true
                    gestureTracking = true
                    gestureStartX = pointerCentroid(event, horizontal = true)
                    gestureStartY = pointerCentroid(event, horizontal = false)
                    onSettingsStart(gestureFingerCount)
                    return true
                }
            }
        }

        if (gestureSequenceActive) {
            if (event.actionMasked == MotionEvent.ACTION_POINTER_UP || event.pointerCount != gestureFingerCount) {
                gestureTracking = false
            }
            if (!gestureTracking || event.pointerCount != gestureFingerCount) {
                if (event.actionMasked == MotionEvent.ACTION_UP ||
                    event.actionMasked == MotionEvent.ACTION_CANCEL
                ) {
                    resetSettings()
                } else if (event.actionMasked == MotionEvent.ACTION_POINTER_UP) {
                    gestureTracking = false
                }
                return true
            }
            if (event.actionMasked == MotionEvent.ACTION_MOVE) {
                val deltaX = Math.abs(pointerCentroid(event, horizontal = true) - gestureStartX)
                val deltaY = pointerCentroid(event, horizontal = false) - gestureStartY
                if (
                    deltaY >= dp(SETTINGS_SWIPE_DISTANCE_DP) &&
                    deltaY >= deltaX * SETTINGS_SWIPE_DIRECTION_RATIO
                ) {
                    resetSettings()
                    openSettingsMenu()
                    return true
                }
            }
            return true
        }

        return false
    }

    fun consumeDock(view: View, event: MotionEvent, rightHandDrive: Boolean, dockRevealed: Boolean): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dockEdgeSwipeActive = false
                dockCloseSwipeActive = false
                dockGestureIntercepted = false
                if (!dockRevealed) {
                    val isNearEdge = if (rightHandDrive) {
                        event.x >= view.width - dp(48)
                    } else {
                        event.x <= dp(48)
                    }
                    if (isNearEdge) {
                        dockEdgeSwipeActive = true
                        dockEdgeStartX = event.x
                        dockEdgeStartY = event.y
                    }
                } else {
                    val isOnDock = if (rightHandDrive) {
                        event.x >= view.width * 0.75f
                    } else {
                        event.x <= view.width * 0.25f
                    }
                    if (isOnDock) {
                        dockCloseSwipeActive = true
                        dockCloseStartX = event.x
                        dockCloseStartY = event.y
                    }
                    extendDockTimeout()
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (dockGestureIntercepted) {
                    return true
                }
                if (dockEdgeSwipeActive) {
                    val dx = event.x - dockEdgeStartX
                    val dy = Math.abs(event.y - dockEdgeStartY)
                    val swipedToOpen = if (rightHandDrive) {
                        dx <= -dp(36) && -dx > dy * 1.2f
                    } else {
                        dx >= dp(36) && dx > dy * 1.2f
                    }
                    if (swipedToOpen) {
                        dockEdgeSwipeActive = false
                        dockGestureIntercepted = true
                        revealDockTemporarily(view)
                        return true
                    }
                } else if (dockCloseSwipeActive) {
                    val dx = event.x - dockCloseStartX
                    val dy = Math.abs(event.y - dockCloseStartY)
                    val swipedToClose = if (rightHandDrive) {
                        dx >= dp(36) && dx > dy * 1.2f
                    } else {
                        dx <= -dp(36) && -dx > dy * 1.2f
                    }
                    if (swipedToClose) {
                        dockCloseSwipeActive = false
                        dockGestureIntercepted = true
                        hideDock(view)
                        return true
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dockEdgeSwipeActive = false
                dockCloseSwipeActive = false
                if (dockGestureIntercepted) {
                    dockGestureIntercepted = false
                    return true
                }
            }
        }

        return false
    }

    private fun pointerCentroid(event: MotionEvent, horizontal: Boolean): Float {
        var total = 0f
        for (index in 0 until event.pointerCount) {
            total += if (horizontal) event.getX(index) else event.getY(index)
        }
        return total / event.pointerCount
    }

    private companion object {
        const val SETTINGS_SWIPE_DISTANCE_DP = 72
        const val SETTINGS_SWIPE_DIRECTION_RATIO = 1.15f
    }
}
