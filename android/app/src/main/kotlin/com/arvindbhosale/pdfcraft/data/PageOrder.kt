package com.arvindbhosale.pdfcraft.data

/** A page of the original (from 0), and how often it is turned to the right. */
data class PlacedPage(val page: Int, val quarterTurns: Int = 0)

/** The pages of a document while they are rearranged. */
object PageOrder {
    /** `chosen` one place earlier (`by` -1) or later (1), as a group: none passes another chosen page. */
    fun shift(pages: List<PlacedPage>, chosen: Set<Int>, by: Int): List<PlacedPage> {
        val out = pages.toMutableList()
        for (from in if (by < 0) out.indices else out.indices.reversed()) {
            val to = from + by
            if (out[from].page in chosen && to in out.indices && out[to].page !in chosen) out[from] = out[to].also { out[to] = out[from] }
        }
        return out
    }

    /** `chosen` together, the first of them at `position` (from 0). */
    fun moveTo(pages: List<PlacedPage>, chosen: Set<Int>, position: Int): List<PlacedPage> {
        val (moving, rest) = pages.partition { it.page in chosen }
        val at = position.coerceIn(0, rest.size)
        return rest.take(at) + moving + rest.drop(at)
    }

    fun turn(pages: List<PlacedPage>, chosen: Set<Int>) = pages.map { if (it.page in chosen) it.copy(quarterTurns = (it.quarterTurns + 1) % 4) else it }

    fun remove(pages: List<PlacedPage>, chosen: Set<Int>) = pages.filter { it.page !in chosen }

    /** Parts of `size` pages each; the last can be shorter. */
    fun every(size: Int, count: Int): List<IntRange> = if (size < 1) emptyList() else (0 until count step size).map { it..minOf(it + size, count) - 1 }

    /** `1-3, 5, 8-` as parts counted from 0, or null when it isn't that or leaves the document. */
    fun parse(text: String, count: Int): List<IntRange>? {
        val parts = text.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }.map { part ->
            val ends = part.split('-', '–').map { it.trim() }
            val first = ends[0].toIntOrNull() ?: return null
            val last = when {
                ends.size == 1 -> first
                ends.size > 2 -> return null
                ends[1].isEmpty() -> count
                else -> ends[1].toIntOrNull() ?: return null
            }
            if (first < 1 || last > count || first > last) return null
            first - 1..last - 1
        }
        return parts.ifEmpty { null }
    }
}
