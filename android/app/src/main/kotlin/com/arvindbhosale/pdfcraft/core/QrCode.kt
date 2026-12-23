package com.arvindbhosale.pdfcraft.core

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.WriterException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter

/** A QR code as squares, `side` along each edge, with the white border readers need. */
class QrCode private constructor(val side: Int, private val dark: BooleanArray) {
    fun isDark(x: Int, y: Int) = dark[y * side + x]

    /** The code as pixels, `scale` to a square. */
    fun pixels(scale: Int): IntArray {
        val width = side * scale
        return IntArray(width * width) { if (isDark(it % width / scale, it / width / scale)) BLACK else WHITE }
    }

    companion object {
        private const val BLACK = 0xFF000000.toInt()
        private const val WHITE = 0xFFFFFFFF.toInt()

        /** Null for no text, or more than a QR code can hold. */
        fun of(text: String): QrCode? {
            if (text.isEmpty()) return null
            // Plain Latin text goes without a character set mark, which some readers show as text.
            val hints = if (text.all { it.code < 128 }) emptyMap() else mapOf(EncodeHintType.CHARACTER_SET to "UTF-8")
            val code = try {
                QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, hints)
            } catch (_: WriterException) {
                return null
            }
            return QrCode(code.width, BooleanArray(code.width * code.height) { code[it % code.width, it / code.width] })
        }

        /** The text of the QR code in a picture, or null when none is found. */
        fun read(width: Int, height: Int, pixels: IntArray): String? = try {
            QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(width, height, pixels))), mapOf(DecodeHintType.TRY_HARDER to true)).text
        } catch (_: ReaderException) {
            null
        }
    }
}
