package com.arvindbhosale.pdfcraft.data

import kotlin.math.abs
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject

/** An area of a page, in parts of its width and height from its top left. */
data class Area(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top

    fun toJson() = JSONArray(listOf(left, top, right, bottom).map(::short))

    /** How far a point is from it; 0 inside. */
    fun distance(x: Float, y: Float) = maxOf(left - x, x - right, top - y, y - bottom, 0f)

    companion object {
        /** The area between two corners, kept on the page. */
        fun between(x1: Float, y1: Float, x2: Float, y2: Float): Area {
            fun on(v: Float) = v.coerceIn(0f, 1f)
            return Area(on(minOf(x1, x2)), on(minOf(y1, y2)), on(maxOf(x1, x2)), on(maxOf(y1, y2)))
        }
    }
}

/** Text on a page that can be changed. `block` is the PDF core's number for it, until the next change. */
data class Paragraph(val block: Int, val text: String, val size: Float, val color: Int, val area: Area) {
    companion object {
        fun fromJson(json: JSONObject): Paragraph {
            val color = json.getJSONArray("color").let { c -> List(3) { (c.getDouble(it) * 255).roundToInt().coerceIn(0, 255) } }
            val rect = json.getJSONArray("rect").let { r -> List(4) { r.getDouble(it).toFloat() } }
            return Paragraph(
                json.getInt("block"), json.getString("text"), json.getDouble("size").toFloat(), opaque(color[0], color[1], color[2]), Area(rect[0], rect[1], rect[2], rect[3]),
            )
        }

        /** The one touched, or the nearest within a finger's reach (`slack`, in parts of the page). */
        fun at(all: List<Paragraph>, x: Float, y: Float, slack: Float): Paragraph? =
            all.filter { it.area.distance(x, y) <= slack }.minWithOrNull(compareBy({ it.area.distance(x, y) }, { it.area.width * it.area.height }))
    }
}

/** One change to a page, as the PDF core takes it (`apps/pdfcraft-mobile/src/edit.rs`). Colours are opaque ARGB. */
sealed interface PageEdit {
    val page: Int

    fun toJson(): JSONObject

    /** New text whose first line starts at (`x`, `y`). */
    data class Write(override val page: Int, val x: Float, val y: Float, val text: String, val size: Float, val color: Int, val bold: Boolean) : PageEdit {
        override fun toJson() = json("write").put("at", JSONArray(listOf(short(x), short(y)))).put("text", text).put("size", short(size)).put("color", parts(color)).put("bold", bold)
    }

    /** Other words for a paragraph; none removes it. A null size or colour stays what it is. */
    data class Retype(override val page: Int, val block: Int, val was: String, val text: String, val size: Float?, val color: Int?) : PageEdit {
        override fun toJson() = json("retype").put("block", block).put("was", was).put("text", text).putOpt("size", size?.let(::short)).putOpt("color", color?.let(::parts))
    }

    /** A line drawn with a finger, `width` points wide. */
    data class Draw(override val page: Int, val points: List<InkPoint>, val width: Float, val color: Int, val highlight: Boolean) : PageEdit {
        override fun toJson() = json("draw").put("strokes", JSONArray(listOf(JSONArray(points.map { JSONArray(listOf(short(it.x), short(it.y))) }))))
            .put("width", short(width)).put("color", parts(color)).put("highlight", highlight)
    }

    /** What is in `area` leaves the file; `color` takes its place. */
    data class Erase(override val page: Int, val area: Area, val color: Int) : PageEdit {
        override fun toJson() = json("erase").put("rect", area.toJson()).put("color", parts(color))
    }

    fun json(type: String): JSONObject = JSONObject().put("page", page).put("type", type)

    companion object {
        /** Points closer together than this add nothing to a line. */
        private const val STEP = 0.0015f

        fun worthAdding(points: List<InkPoint>, next: InkPoint) = points.last().let { abs(it.x - next.x) + abs(it.y - next.y) >= STEP }

        /** The usual colour among these pixels: the paper's, along the edge of an erased area. */
        fun paper(pixels: List<Int>): Int {
            if (pixels.isEmpty()) return opaque(255, 255, 255)
            fun middle(shift: Int) = pixels.map { it shr shift and 0xFF }.sorted()[pixels.size / 2]
            return opaque(middle(16), middle(8), middle(0))
        }
    }
}

private fun opaque(red: Int, green: Int, blue: Int) = 0xFF shl 24 or (red shl 16) or (green shl 8) or blue

/** Red, green and blue from 0 to 1, as the PDF core takes a colour. */
internal fun parts(color: Int) = JSONArray(listOf(16, 8, 0).map { short((color shr it and 0xFF) / 255f) })

/** Enough digits for a page, and a request with many points stays small. */
private fun short(value: Float) = Math.round(value * 10_000.0) / 10_000.0
