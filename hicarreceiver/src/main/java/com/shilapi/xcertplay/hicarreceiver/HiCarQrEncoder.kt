/*
 * Copyright (C) 2026 DiPlay Contributors
 *
 * This file is part of DiPlay's :hicarreceiver module (OpenHC Huawei HiCar integration).
 * Licensed under the GNU General Public License v3.0 (GPL-3.0).
 */
package com.shilapi.xcertplay.hicarreceiver

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

/**
 * Pure-JVM + Android Bitmap QR code helper for wireless HiCar pairing payloads.
 */
object HiCarQrEncoder {

    data class QrMatrix(
        val width: Int,
        val height: Int,
        val bits: BooleanArray,
    ) {
        fun isDark(x: Int, y: Int): Boolean = bits[y * width + x]
    }

    fun encodeMatrix(payload: String, sizePx: Int = 240): QrMatrix {
        require(payload.isNotBlank()) { "QR payload must not be blank" }
        require(sizePx > 0) { "sizePx must be positive" }
        val hints = mapOf(
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.MARGIN to 1,
        )
        val matrix = QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        val bits = BooleanArray(matrix.width * matrix.height)
        for (y in 0 until matrix.height) {
            val rowOffset = y * matrix.width
            for (x in 0 until matrix.width) {
                bits[rowOffset + x] = matrix.get(x, y)
            }
        }
        return QrMatrix(matrix.width, matrix.height, bits)
    }

    fun encodeBitmap(
        payload: String,
        sizePx: Int = 240,
        foreground: Int = Color.rgb(12, 18, 28),
        background: Int = Color.WHITE,
    ): Bitmap? = runCatching {
        val qr = encodeMatrix(payload, sizePx)
        val pixels = IntArray(qr.width * qr.height) { i ->
            if (qr.bits[i]) foreground else background
        }
        Bitmap.createBitmap(pixels, qr.width, qr.height, Bitmap.Config.ARGB_8888)
    }.getOrNull()
}
