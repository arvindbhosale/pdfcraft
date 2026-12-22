package com.arvindbhosale.pdfcraft

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import java.io.File
import java.io.IOException
import java.io.InputStream

/** Pictures on their way into a scan. */
object Pictures {
    /** Enough for a sheet of paper at about 350 dpi; more only makes the PDF heavier. */
    private const val LONGEST_SIDE = 4096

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

    /** Written under another name first, so a cut-short file is never taken for a picture. */
    private fun write(bitmap: Bitmap, target: File, quality: Int) {
        val partial = File(target.path + ".partial")
        partial.outputStream().use { if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, it)) throw IOException("the picture can't be stored") }
        if (!partial.renameTo(target)) throw IOException("the picture can't be stored")
    }
}
