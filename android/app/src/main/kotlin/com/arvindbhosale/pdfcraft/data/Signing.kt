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
        /** How thick the ink is, in widths of the pad; the PDF core's too. */
        const val INK_WIDTH = 0.01f

        fun fromJson(json: JSONArray) = Drawing(
            List(json.length()) { i ->
                val stroke = json.getJSONArray(i)
                List(stroke.length()) { j -> stroke.getJSONArray(j).let { InkPoint(it.getDouble(0).toFloat(), it.getDouble(1).toFloat()) } }
            },
        )
    }
}

/**
 * A signature the person keeps: `drawing`, or else the picture in `picture`, taken from a photo or
 * typed. `ratio` is its width by its height. `color` is the ink's, opaque ARGB; null leaves a picture as
 * it is. `inked` is false for a picture kept with its background, which one colour would only fill.
 */
data class Signature(val id: String, val drawing: Drawing?, val picture: File?, val ratio: Float, val color: Int?, val inked: Boolean = true)

/** The signatures kept, the newest first, and the one in use. */
data class Signatures(val all: List<Signature> = emptyList(), val chosenId: String? = null) {
    val chosen get() = all.firstOrNull { it.id == chosenId }

    fun with(signature: Signature) = Signatures(listOf(signature) + all, signature.id)

    fun without(id: String) = all.filter { it.id != id }.let { left -> Signatures(left, if (chosenId == id) left.firstOrNull()?.id else chosenId) }

    fun colored(id: String, color: Int?) = copy(all = all.map { if (it.id == id) it.copy(color = color) else it })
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
 * The person's own signatures, and the certificate file, which stays locked with their
 * password. Neither leaves the phone with a backup.
 */
class SignatureStore(private val folder: File) {
    val certificateFile = File(folder, "certificate.p12")
    private val about = File(folder, "certificate.json")
    private val list = File(folder, "signatures.json")

    /** The only signature, as versions that kept just one stored it. */
    private val single = File(folder, "drawing.json")

    fun picture(id: String) = File(folder, "$id.png")

    fun signatures(): Signatures {
        if (!list.isFile) {
            val drawing = read(single) { Drawing.fromJson(JSONArray(it)) } ?: return Signatures()
            return Signatures().with(Signature("first", drawing, null, drawing.ratio, BLACK))
        }
        return read(list) { text ->
            val json = JSONObject(text)
            val all = json.getJSONArray("signatures").let { array -> List(array.length()) { signature(array.getJSONObject(it)) } }
            // One whose picture is gone can't be used.
            Signatures(all.filter { it.picture?.isFile != false }, json.optString("chosen"))
        } ?: Signatures()
    }

    private fun signature(json: JSONObject): Signature {
        val id = json.getString("id")
        val drawing = json.optJSONArray("strokes")?.let(Drawing::fromJson)
        return Signature(
            id, drawing, if (drawing == null) picture(id) else null, drawing?.ratio ?: json.getDouble("ratio").toFloat(), if (json.isNull("color")) null else json.getInt("color"),
            json.getBoolean("inked"),
        )
    }

    /** Store them, and delete the pictures of those that are gone. */
    fun save(signatures: Signatures) {
        val all = signatures.all.map {
            JSONObject().put("id", it.id).putOpt("strokes", it.drawing?.toJson()).put("ratio", it.ratio.toDouble()).putOpt("color", it.color).put("inked", it.inked)
        }
        write(list, JSONObject().put("signatures", JSONArray(all)).putOpt("chosen", signatures.chosenId).toString())
        single.delete()
        val kept = signatures.all.mapNotNull { it.picture?.name }.toSet()
        folder.listFiles { file -> file.extension == "png" && file.name !in kept }.orEmpty().forEach { it.delete() }
    }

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

    private companion object {
        const val BLACK = 0xFF shl 24
    }
}
