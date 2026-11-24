/*
 * Copyright (C) 2026 DiPlay Contributors
 *
 * This file is part of DiPlay's ICCOA CarLink receiver module (:carlinkreceiver),
 * licensed under the GNU Affero General Public License v3.0 (AGPL-3.0).
 * Informed by guo-zhc/MiAuto (AGPL-3.0) real-canvas measurement and orientation ordering.
 */
package com.shilapi.xcertplay.carlink.receiver

import com.shilapi.xcertplay.carlink.contract.CarLinkCanvasSize
import com.shilapi.xcertplay.carlink.contract.CarLinkOrientation
import kotlin.math.abs

/**
 * Normalizes real measured head-unit canvas dimensions and orientation for ICCOA CarLink.
 *
 * Absorbs the `guo-zhc/MiAuto` real-vehicle fix:
 *  - Measures the actual Surface/display canvas rather than hardcoding 1280x720.
 *  - Orders width/height to match the real landscape or portrait orientation so phones never
 *    stretch portrait frames or offset touch coordinates.
 *  - Aligns dimensions to even integers required by H.264/HEVC video encoders.
 */
object CarLinkCanvasNormalizer {

    const val MIN_WIDTH = 320
    const val MIN_HEIGHT = 240
    const val MAX_DIMENSION = 3840

    /**
     * Normalizes raw measured [rawWidth] x [rawHeight] into an even-aligned [CarLinkCanvasSize]
     * preserving the true orientation (`width >= height` => LANDSCAPE, else PORTRAIT).
     */
    fun normalize(
        rawWidth: Int,
        rawHeight: Int,
        densityDpi: Int = CarLinkCanvasSize.DEFAULT_DENSITY_DPI,
    ): CarLinkCanvasSize {
        val safeW = rawWidth.takeIf { it > 0 } ?: CarLinkCanvasSize.DEFAULT_WIDTH
        val safeH = rawHeight.takeIf { it > 0 } ?: CarLinkCanvasSize.DEFAULT_HEIGHT
        val orientation = if (safeW >= safeH) CarLinkOrientation.LANDSCAPE else CarLinkOrientation.PORTRAIT

        val minW = if (orientation == CarLinkOrientation.LANDSCAPE) MIN_WIDTH else MIN_HEIGHT
        val minH = if (orientation == CarLinkOrientation.LANDSCAPE) MIN_HEIGHT else MIN_WIDTH

        val clampedW = alignEven(safeW.coerceIn(minW, MAX_DIMENSION))
        val clampedH = alignEven(safeH.coerceIn(minH, MAX_DIMENSION))
        val safeDpi = densityDpi.coerceIn(120, 640)

        return CarLinkCanvasSize(
            width = clampedW,
            height = clampedH,
            orientation = orientation,
            densityDpi = safeDpi,
        )
    }

    /**
     * Returns true when [next] represents a meaningful size or orientation change compared to
     * [current] that requires safely re-initializing the CarLink projection canvas.
     */
    fun requiresReinit(current: CarLinkCanvasSize?, next: CarLinkCanvasSize): Boolean {
        if (current == null) return true
        if (current.orientation != next.orientation) return true
        return abs(current.width - next.width) >= 4 || abs(current.height - next.height) >= 4
    }

    /**
     * Maps a raw view-space touch point ([rawX], [rawY]) inside ([viewWidth], [viewHeight])
     * into normalized projection canvas coordinates ([canvas.width], [canvas.height]).
     */
    fun mapTouchPoint(
        rawX: Float,
        rawY: Float,
        viewWidth: Int,
        viewHeight: Int,
        canvas: CarLinkCanvasSize,
    ): Pair<Int, Int> {
        if (viewWidth <= 0 || viewHeight <= 0) return 0 to 0
        val mappedX = ((rawX * canvas.width) / viewWidth.toFloat()).toInt()
            .coerceIn(0, (canvas.width - 1).coerceAtLeast(0))
        val mappedY = ((rawY * canvas.height) / viewHeight.toFloat()).toInt()
            .coerceIn(0, (canvas.height - 1).coerceAtLeast(0))
        return mappedX to mappedY
    }

    private fun alignEven(value: Int): Int = (value and 1.inv()).coerceAtLeast(2)
}
