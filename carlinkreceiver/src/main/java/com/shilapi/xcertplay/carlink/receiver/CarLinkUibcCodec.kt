/*
 * Copyright (C) 2026 DiPlay Contributors
 *
 * This file is part of DiPlay's ICCOA CarLink receiver module (:carlinkreceiver),
 * licensed under the GNU Affero General Public License v3.0 (AGPL-3.0).
 * Informed by PiggyBackBayonet/MiAuto (AGPL-3.0) UIBC multi-touch forwarding.
 */
package com.shilapi.xcertplay.carlink.receiver

import android.view.MotionEvent
import com.shilapi.xcertplay.carlink.contract.CarLinkCanvasSize
import com.shilapi.xcertplay.carlink.contract.CarLinkTouchAction
import com.shilapi.xcertplay.carlink.contract.CarLinkTouchEvent
import com.shilapi.xcertplay.carlink.contract.CarLinkTouchPointer
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Encodes and decodes ICCOA UIBC multi-touch input packets and maps Android [MotionEvent]s
 * into canvas-normalized [CarLinkTouchEvent]s.
 *
 * Wire layout (big-endian, UIBC generic touch input):
 *  - Byte 0: UIBC version/category header (`0x00` generic input)
 *  - Byte 1: Action wire code (`DOWN=0, UP=1, MOVE=2, CANCEL=3, POINTER_DOWN=5, POINTER_UP=6`)
 *  - Byte 2: Active pointer index (`actionIndex`)
 *  - Byte 3: Active pointer count (`N`, 1..10)
 *  - Bytes 4..11: Event timestamp in milliseconds (int64 big-endian)
 *  - Followed by `N` pointer records of 5 bytes each:
 *      - Byte 0: pointer id (uint8)
 *      - Bytes 1..2: x coordinate (uint16 big-endian)
 *      - Bytes 3..4: y coordinate (uint16 big-endian)
 */
object CarLinkUibcCodec {

    private const val HEADER_BYTES = 12
    private const val POINTER_RECORD_BYTES = 5
    private const val CATEGORY_GENERIC_TOUCH: Byte = 0x00
    const val MAX_POINTERS = 10

    fun encode(event: CarLinkTouchEvent): ByteArray {
        val pointers = event.pointers.take(MAX_POINTERS)
        val clampedActionIndex = event.actionIndex.coerceIn(0, (pointers.size - 1).coerceAtLeast(0))
        val buffer = ByteBuffer.allocate(HEADER_BYTES + pointers.size * POINTER_RECORD_BYTES)
            .order(ByteOrder.BIG_ENDIAN)

        buffer.put(CATEGORY_GENERIC_TOUCH)
        buffer.put(event.action.wireCode.toByte())
        buffer.put(clampedActionIndex.toByte())
        buffer.put(pointers.size.toByte())
        buffer.putLong(event.eventTimeMs)

        for (pointer in pointers) {
            buffer.put((pointer.id and 0xFF).toByte())
            buffer.putShort(pointer.x.coerceIn(0, 0xFFFF).toShort())
            buffer.putShort(pointer.y.coerceIn(0, 0xFFFF).toShort())
        }
        return buffer.array()
    }

    fun decode(packet: ByteArray): CarLinkTouchEvent? {
        if (packet.size < HEADER_BYTES + POINTER_RECORD_BYTES) return null
        val buffer = ByteBuffer.wrap(packet).order(ByteOrder.BIG_ENDIAN)
        val category = buffer.get()
        if (category != CATEGORY_GENERIC_TOUCH) return null
        val actionCode = buffer.get().toInt() and 0xFF
        val action = CarLinkTouchAction.fromWireCode(actionCode) ?: return null
        val actionIndex = buffer.get().toInt() and 0xFF
        val count = buffer.get().toInt() and 0xFF
        if (count <= 0 || count > MAX_POINTERS) return null
        if (packet.size < HEADER_BYTES + count * POINTER_RECORD_BYTES) return null
        val eventTimeMs = buffer.long

        val pointers = ArrayList<CarLinkTouchPointer>(count)
        for (i in 0 until count) {
            val id = buffer.get().toInt() and 0xFF
            val x = buffer.short.toInt() and 0xFFFF
            val y = buffer.short.toInt() and 0xFFFF
            pointers.add(CarLinkTouchPointer(id = id, x = x, y = y))
        }
        if (actionIndex !in pointers.indices) return null
        return CarLinkTouchEvent(
            action = action,
            actionIndex = actionIndex,
            pointers = pointers,
            eventTimeMs = eventTimeMs,
        )
    }

    /**
     * Converts an Android [MotionEvent] from a projection SurfaceView into a multi-touch
     * [CarLinkTouchEvent] with all active pointers mapped into [canvas] coordinates.
     */
    fun fromMotionEvent(
        event: MotionEvent,
        viewWidth: Int,
        viewHeight: Int,
        canvas: CarLinkCanvasSize,
    ): CarLinkTouchEvent? {
        val action = when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> CarLinkTouchAction.DOWN
            MotionEvent.ACTION_UP -> CarLinkTouchAction.UP
            MotionEvent.ACTION_MOVE -> CarLinkTouchAction.MOVE
            MotionEvent.ACTION_CANCEL -> CarLinkTouchAction.CANCEL
            MotionEvent.ACTION_POINTER_DOWN -> CarLinkTouchAction.POINTER_DOWN
            MotionEvent.ACTION_POINTER_UP -> CarLinkTouchAction.POINTER_UP
            else -> return null
        }
        val pointerCount = event.pointerCount.coerceAtMost(MAX_POINTERS)
        if (pointerCount <= 0) return null

        val pointers = ArrayList<CarLinkTouchPointer>(pointerCount)
        for (index in 0 until pointerCount) {
            val (mappedX, mappedY) = CarLinkCanvasNormalizer.mapTouchPoint(
                rawX = event.getX(index),
                rawY = event.getY(index),
                viewWidth = viewWidth,
                viewHeight = viewHeight,
                canvas = canvas,
            )
            pointers.add(
                CarLinkTouchPointer(
                    id = event.getPointerId(index).coerceAtLeast(0),
                    x = mappedX,
                    y = mappedY,
                ),
            )
        }
        val actionIndex = event.actionIndex.coerceIn(0, pointers.lastIndex)
        return CarLinkTouchEvent(
            action = action,
            actionIndex = actionIndex,
            pointers = pointers,
            eventTimeMs = event.eventTime,
        )
    }
}
