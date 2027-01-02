package com.arvindbhosale.pdfcraft

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Typeface
import android.media.ExifInterface
import android.net.Uri
import com.arvindbhosale.pdfcraft.core.QrCode
import com.arvindbhosale.pdfcraft.data.Drawing
import java.io.File
import java.io.IOException
import java.io.InputStream

/** The looks a typed signature can have, by the name Android has for such a font. */
enum class NameStyle(val family: String, val slanted: Boolean = false) { Script("cursive"), Hand("casual"), Slanted("serif", true) }

/** Pictures on their way into a scan, and signatures. */
object Pictures {
    /** Enough for a sheet of paper at about 350 dpi; more only makes the PDF heavier. */
    private const val LONGEST_SIDE = 4096

    /** The PDF core takes a signature from at most 4 megapixels. */
    private const val SIGNATURE_SIDE = 2000
    private const val NAME_WIDTH = 2400f

    /**
     * Store the picture at `uri` as a JPEG standing upright. The scanner's pages are already that
     * and are copied as they are; a gallery picture can be HEIC, turned, or larger than needed.
     */
    fun toUprightJpeg(context: Context, uri: Uri, target: File) {
        fun open(): InputStream = context.contentResolver.openInputStream(uri) ?: throw IOException("the picture can't be opened")
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open().use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException("this isn't a picture")
        val degrees = open().use { turn(it) }
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        if (bounds.outMimeType == "image/jpeg" && degrees == 0f && longest <= LONGEST_SIDE) {
            open().use { from -> target.outputStream().use { from.copyTo(it) } }
            return
        }
        val bitmap = open().use { BitmapFactory.decodeStream(it, null, sampled(longest, LONGEST_SIDE)) } ?: throw IOException("this isn't a picture")
        write(fit(bitmap, LONGEST_SIDE, degrees), target, 92)
    }

    /** Store the picture at `uri` upright, for a signature to be taken from it. What is see-through stays so. */
    fun toSignaturePhoto(context: Context, uri: Uri, target: File) {
        fun open(): InputStream = context.contentResolver.openInputStream(uri) ?: throw IOException("the picture can't be opened")
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open().use { BitmapFactory.decodeStream(it, null, bounds) }
        val bitmap = open().use { BitmapFactory.decodeStream(it, null, sampled(maxOf(bounds.outWidth, bounds.outHeight), SIGNATURE_SIDE)) }
            ?: throw IOException("this isn't a picture")
        val upright = fit(bitmap, SIGNATURE_SIDE, open().use { turn(it) })
        write(upright, target, 95, if (upright.hasAlpha()) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG)
    }

    /** A stored picture, small enough to show, turned `quarterTurns` clockwise. */
    fun turned(source: File, quarterTurns: Int, side: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.path, bounds)
        return BitmapFactory.decodeFile(source.path, sampled(maxOf(bounds.outWidth, bounds.outHeight), side))?.let { fit(it, side, quarterTurns * 90f) }
    }

    /** A name as a signature: black letters on nothing. Letters the style lacks come from the phone's other fonts. */
    fun name(text: String, style: NameStyle): Bitmap {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(style.family, if (style.slanted) Typeface.ITALIC else Typeface.NORMAL)
            textSize = 300f
        }
        val box = Rect()
        paint.getTextBounds(text, 0, text.length, box)
        if (box.width() > NAME_WIDTH) {
            paint.textSize *= NAME_WIDTH / box.width()
            paint.getTextBounds(text, 0, text.length, box)
        }
        // Smooth edges reach a little outside the measured box.
        val edge = 4
        val bitmap = Bitmap.createBitmap(box.width() + 2 * edge, box.height() + 2 * edge, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).drawText(text, (edge - box.left).toFloat(), (edge - box.top).toFloat(), paint)
        return bitmap
    }

    /** A drawn signature in `color` on nothing. */
    fun drawn(drawing: Drawing, color: Int): Bitmap {
        val scale = 1600 / maxOf(drawing.width, drawing.height, 0.05f)
        val line = scale * Drawing.INK_WIDTH
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeWidth = line
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val bitmap = Bitmap.createBitmap((drawing.width * scale + line * 2).toInt(), (drawing.height * scale + line * 2).toInt(), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        for (stroke in drawing.strokes) {
            val points = stroke.map { (it.x - drawing.left) * scale + line to (it.y - drawing.top) * scale + line }
            val path = Path()
            points.forEachIndexed { i, (x, y) ->
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                if (points.size == 1) path.lineTo(x + 0.1f, y)
            }
            canvas.drawPath(path, paint)
        }
        return bitmap
    }

    fun writePng(bitmap: Bitmap, target: File) = write(bitmap, target, 100, Bitmap.CompressFormat.PNG)

    /** A smaller copy of an upright JPEG. */
    fun shrink(source: File, target: File, side: Int) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.path, bounds)
        val bitmap = BitmapFactory.decodeFile(source.path, sampled(maxOf(bounds.outWidth, bounds.outHeight), side)) ?: throw IOException("this isn't a picture")
        write(fit(bitmap, side, 0f), target, 90)
    }

    private fun sampled(longest: Int, side: Int) = BitmapFactory.Options().apply {
        inSampleSize = 1
        while (longest / (inSampleSize * 2) >= side) inSampleSize *= 2
    }

    private fun turn(input: InputStream): Float = try {
        when (ExifInterface(input).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
    } catch (_: IOException) {
        // No EXIF in this kind of picture.
        0f
    }

    private fun fit(bitmap: Bitmap, side: Int, degrees: Float): Bitmap {
        val scale = (side.toFloat() / maxOf(bitmap.width, bitmap.height)).coerceAtMost(1f)
        if (scale == 1f && degrees == 0f) return bitmap
        val change = Matrix().apply {
            postScale(scale, scale)
            postRotate(degrees)
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, change, true)
    }

    /** A QR code as a PNG large enough to print. */
    fun write(code: QrCode, target: File) {
        val scale = (1200 / code.side).coerceAtLeast(4)
        val width = code.side * scale
        val bitmap = Bitmap.createBitmap(code.pixels(scale), width, width, Bitmap.Config.ARGB_8888)
        target.outputStream().use { if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) throw IOException("the picture can't be stored") }
    }

    /** The text of the QR code in an upright JPEG, or null. */
    fun readQr(source: File): String? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.path, bounds)
        // A code that fills the picture reads best small, one in a corner of a page needs detail.
        for (side in listOf(1000, 2000, LONGEST_SIDE)) {
            val bitmap = BitmapFactory.decodeFile(source.path, sampled(maxOf(bounds.outWidth, bounds.outHeight), side)) ?: return null
            val pixels = IntArray(bitmap.width * bitmap.height).also { bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height) }
            QrCode.read(bitmap.width, bitmap.height, pixels)?.let { return it }
        }
        return null
    }

    /** Written under another name first, so a cut-short file is never taken for a picture. */
    private fun write(bitmap: Bitmap, target: File, quality: Int, format: Bitmap.CompressFormat = Bitmap.CompressFormat.JPEG) {
        val partial = File(target.path + ".partial")
        partial.outputStream().use { if (!bitmap.compress(format, quality, it)) throw IOException("the picture can't be stored") }
        if (!partial.renameTo(target)) throw IOException("the picture can't be stored")
    }
}
