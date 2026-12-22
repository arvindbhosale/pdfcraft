package com.arvindbhosale.pdfcraft.data

import java.io.File
import java.io.IOException
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Whose certificate it is, and when it ends (seconds since 1970). */
data class Certificate(val name: String, val expires: Long)

/** A point of a drawing, in widths of the pad it was drawn on, y down. */
data class InkPoint(val x: Float, val y: Float)

/** A signature drawn with a finger. */
data class Drawing(val strokes: List<List<InkPoint>>) {
    val left = strokes.flatten().minOfOrNull { it.x } ?: 0f
    val top = strokes.flatten().minOfOrNull { it.y } ?: 0f
    val width = (strokes.flatten().maxOfOrNull { it.x } ?: 0f) - left
    val height = (strokes.flatten().maxOfOrNull { it.y } ?: 0f) - top

    /** A touch by accident is not a signature. */
    val isUsable get() = maxOf(width, height) > 0.05f

    /** Width by height, kept from being a hairline: a signature can be one straight line. */
    val ratio get() = maxOf(width, 0.05f) / maxOf(height, 0.05f)

    fun toJson() = JSONArray(strokes.map { stroke -> JSONArray(stroke.map { JSONArray(listOf(it.x.toDouble(), it.y.toDouble())) }) })

    companion object {
        fun fromJson(json: JSONArray) = Drawing(
            List(json.length()) { i ->
                val stroke = json.getJSONArray(i)
                List(stroke.length()) { j -> stroke.getJSONArray(j).let { InkPoint(it.getDouble(0).toFloat(), it.getDouble(1).toFloat()) } }
            },
        )
    }
}

/** A rectangle on a page, in parts of the page's width and height from its top left. */
data class Place(val left: Float, val top: Float, val width: Float, val height: Float) {
    companion object {
        /**
         * The place around (`x`, `y`) that is `width` of the page wide and has the shape `ratio`
         * (width by height), made smaller or moved as needed to lie on the page.
         */
        fun around(x: Float, y: Float, width: Float, ratio: Float, pageRatio: Float): Place {
            val shape = pageRatio / ratio
            val wide = minOf(width, 1f, 1f / shape)
            val high = minOf(wide * shape, 1f)
            return Place((x - wide / 2).coerceIn(0f, 1f - wide), (y - high / 2).coerceIn(0f, 1f - high), wide, high)
        }
    }
}

/**
 * The person's own signature: the drawing, and the certificate file, which stays locked with
 * their password. Neither leaves the phone with a backup.
 */
class SignatureStore(private val folder: File) {
    val certificateFile = File(folder, "certificate.p12")
    private val about = File(folder, "certificate.json")
    private val ink = File(folder, "drawing.json")

    fun drawing(): Drawing? = read(ink) { Drawing.fromJson(JSONArray(it)) }

    fun save(drawing: Drawing) = write(ink, drawing.toJson().toString())

    fun certificate(): Certificate? = if (!certificateFile.isFile) null else read(about) { text -> JSONObject(text).let { Certificate(it.getString("name"), it.getLong("expires")) } }

    /** Take over the certificate file at `source`. */
    fun save(certificate: Certificate, source: File) {
        folder.mkdirs()
        val partial = File(folder, "certificate.partial")
        source.copyTo(partial, overwrite = true)
        source.delete()
        if (!partial.renameTo(certificateFile)) throw IOException("could not store the certificate")
        write(about, JSONObject().put("name", certificate.name).put("expires", certificate.expires).toString())
    }

    fun deleteCertificate() {
        about.delete()
        certificateFile.delete()
    }

    private fun write(file: File, text: String) {
        folder.mkdirs()
        val partial = File(folder, "${file.name}.partial")
        partial.writeText(text)
        if (!partial.renameTo(file)) throw IOException("could not store the signature")
    }

    private fun <T> read(file: File, parse: (String) -> T): T? = try {
        parse(file.readText())
    } catch (_: IOException) {
        null
    } catch (_: JSONException) {
        null
    }
}
