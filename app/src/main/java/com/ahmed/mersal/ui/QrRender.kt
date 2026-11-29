package com.ahmed.mersal.ui

import android.graphics.Bitmap
import android.graphics.Color
import com.ahmed.mersal.core.QrEncoder

/**
 * Renders a QR payload to a Bitmap: pure black modules on pure white.
 * Deliberately NOT glass-tinted — scannability beats styling for QR codes;
 * the glass look lives in the card around the white QR plate.
 */
object QrRender {

    fun bitmap(text: String, sizePx: Int): Bitmap? {
        return try {
            val matrix = QrEncoder.encodeMatrix(text, sizePx)
            val w = matrix.width
            val h = matrix.height
            val pixels = IntArray(w * h)
            for (y in 0 until h) {
                val row = y * w
                for (x in 0 until w) {
                    pixels[row + x] = if (matrix[x, y]) Color.BLACK else Color.WHITE
                }
            }
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            bmp.setPixels(pixels, 0, w, 0, 0, w, h)
            bmp
        } catch (e: Exception) {
            null
        }
    }
}
