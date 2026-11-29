package com.ahmed.mersal.core

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/**
 * QR matrix generation on top of ZXing core — pure JVM (no Android imports) so
 * the encode side is unit-testable. Rendering the matrix to an Android Bitmap
 * lives in ui/QrRender. A small quiet-zone margin (2 modules) is baked into the
 * matrix; the white card around it in the UI adds the rest.
 */
object QrEncoder {

    fun encodeMatrix(text: String, sizePx: Int): BitMatrix {
        val hints = mapOf<EncodeHintType, Any>(
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.MARGIN to 2,
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M
        )
        return QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
    }
}
