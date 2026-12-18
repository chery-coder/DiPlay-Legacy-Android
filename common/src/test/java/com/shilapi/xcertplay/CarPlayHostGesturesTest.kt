package com.shilapi.xcertplay

import android.view.MotionEvent
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class CarPlayHostGesturesTest {
    private val events = mutableListOf<String>()
    private val gestures = CarPlayHostGestures(
        dp = { it },
        onSettingsStart = { events += "release-$it" },
        openSettingsMenu = { events += "settings" },
        extendDockTimeout = { events += "extend" },
        revealDockTemporarily = { events += "reveal" },
        hideDock = { events += "hide" },
    )

    private fun event(action: Int, count: Int, x: Float, y: Float, handle: (MotionEvent) -> Boolean): Boolean {
        val properties = Array(count) { MotionEvent.PointerProperties().apply { id = it } }
        val coordinates = Array(count) { MotionEvent.PointerCoords().apply { this.x = x + it; this.y = y } }
        val motion = MotionEvent.obtain(1L, 2L, action, count, properties, coordinates, 0, 0,
            1f, 1f, 0, 0, 0, 0)
        return try { handle(motion) } finally { motion.recycle() }
    }

    private fun swipe(action: Int, count: Int, x: Float, y: Float) =
        event(action, count, x, y) { gestures.consumeSettings(it, 3) }

    @Test fun settingsStartsAtThreeFingersAndOpensOnlyAfterPredominantlyDownwardSwipe() {
        assertFalse(swipe(MotionEvent.ACTION_DOWN, 1, 20f, 10f))
        assertFalse(swipe(MotionEvent.ACTION_POINTER_DOWN, 2, 20f, 10f))
        assertTrue(swipe(MotionEvent.ACTION_POINTER_DOWN, 3, 20f, 10f))
        assertTrue(swipe(MotionEvent.ACTION_MOVE, 3, 180f, 95f))
        assertEquals(listOf("release-3"), events)
        assertTrue(swipe(MotionEvent.ACTION_MOVE, 3, 20f, 90f))
        assertEquals(listOf("release-3", "settings"), events)
    }

    @Test fun losingAFingerConsumesTheRestOfTheGestureUntilTheNextDown() {
        assertTrue(swipe(MotionEvent.ACTION_POINTER_DOWN, 3, 20f, 10f))
        assertTrue(swipe(MotionEvent.ACTION_POINTER_UP, 3, 20f, 10f))
        assertTrue(swipe(MotionEvent.ACTION_MOVE, 2, 20f, 130f))
        assertTrue(swipe(MotionEvent.ACTION_CANCEL, 1, 20f, 130f))
        assertFalse(swipe(MotionEvent.ACTION_DOWN, 1, 20f, 20f))
        assertEquals(listOf("release-3"), events)
    }

    @Test fun dockClaimsOnlyHorizontalSwipesAtTheDrivingSideEdge() {
        val view = View(RuntimeEnvironment.getApplication()).apply { layout(0, 0, 800, 480) }
        for (right in listOf(false, true)) {
            events.clear()
            fun dock(action: Int, x: Float, revealed: Boolean = false) =
                event(action, 1, if (right) 800f - x else x, 50f) {
                    gestures.consumeDock(view, it, right, revealed)
                }
            assertFalse(dock(MotionEvent.ACTION_DOWN, 300f))
            assertFalse(dock(MotionEvent.ACTION_MOVE, 380f))
            assertFalse(dock(MotionEvent.ACTION_DOWN, 10f))
            assertTrue(dock(MotionEvent.ACTION_MOVE, 80f))
            assertTrue(dock(MotionEvent.ACTION_UP, 90f))
            assertFalse(dock(MotionEvent.ACTION_DOWN, 100f, true))
            assertTrue(dock(MotionEvent.ACTION_MOVE, 20f, true))
            assertEquals(listOf("reveal", "extend", "hide"), events)
            gestures.resetDock()
            assertFalse(dock(MotionEvent.ACTION_MOVE, 20f, true))
        }
    }
}
