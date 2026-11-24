package com.shilapi.xcertplay.carlink.receiver

import com.shilapi.xcertplay.carlink.contract.CarLinkOrientation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarLinkCanvasNormalizerTest {

    @Test
    fun normalizesLandscapeAndPortraitWithEvenAlignment() {
        val landscape = CarLinkCanvasNormalizer.normalize(1921, 1081, 240)
        assertEquals(1920, landscape.width)
        assertEquals(1080, landscape.height)
        assertEquals(CarLinkOrientation.LANDSCAPE, landscape.orientation)
        assertEquals(240, landscape.densityDpi)

        val portrait = CarLinkCanvasNormalizer.normalize(1081, 1921, 320)
        assertEquals(1080, portrait.width)
        assertEquals(1920, portrait.height)
        assertEquals(CarLinkOrientation.PORTRAIT, portrait.orientation)
    }

    @Test
    fun detectsOrientationAndSizeChangesForReinit() {
        val initial = CarLinkCanvasNormalizer.normalize(1280, 720)
        val tinyDelta = CarLinkCanvasNormalizer.normalize(1282, 720)
        val splitScreen = CarLinkCanvasNormalizer.normalize(960, 720)
        val rotated = CarLinkCanvasNormalizer.normalize(720, 1280)

        assertFalse(CarLinkCanvasNormalizer.requiresReinit(initial, tinyDelta))
        assertTrue(CarLinkCanvasNormalizer.requiresReinit(initial, splitScreen))
        assertTrue(CarLinkCanvasNormalizer.requiresReinit(initial, rotated))
    }

    @Test
    fun mapsTouchCoordinatesAccuratelyAndClampsBounds() {
        val canvas = CarLinkCanvasNormalizer.normalize(1280, 720)
        val center = CarLinkCanvasNormalizer.mapTouchPoint(500f, 250f, 1000, 500, canvas)
        assertEquals(640 to 360, center)

        val clampedLow = CarLinkCanvasNormalizer.mapTouchPoint(-50f, -10f, 1000, 500, canvas)
        assertEquals(0 to 0, clampedLow)

        val clampedHigh = CarLinkCanvasNormalizer.mapTouchPoint(2000f, 900f, 1000, 500, canvas)
        assertEquals(1279 to 719, clampedHigh)
    }
}
