package com.arvindbhosale.pdfcraft.data

import com.arvindbhosale.pdfcraft.core.ScanFilter
import java.io.File
import java.io.IOException
import java.util.UUID
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** One photographed page: the picture as taken, and what to do to it. */
data class ScanPage(val id: String, val source: File, val filter: ScanFilter = ScanFilter.Original, val quarterTurns: Int = 0)

/**
 * The scan being edited, kept on disk: Android may end the app while the camera is in front, and
 * the pages already taken must still be there afterwards.
 */
class ScanDraft(private val folder: File) {
    private val index = File(folder, "pages.json")

    fun load(): List<ScanPage> = try {
        val saved = JSONArray(index.readText())
        List(saved.length()) { saved.getJSONObject(it) }.mapNotNull { page ->
            val source = File(folder, page.getString("file"))
            val filter = ScanFilter.entries.find { it.argument == page.getString("filter") } ?: ScanFilter.Original
            if (source.isFile) ScanPage(page.getString("id"), source, filter, page.getInt("turns")) else null
        }
    } catch (_: IOException) {
        emptyList()
    } catch (_: JSONException) {
        emptyList()
    }

    fun save(pages: List<ScanPage>) {
        folder.mkdirs()
        val json = JSONArray()
        for (page in pages) {
            json.put(JSONObject().put("id", page.id).put("file", page.source.name).put("filter", page.filter.argument).put("turns", page.quarterTurns))
        }
        val partial = File(folder, "pages.json.partial")
        partial.writeText(json.toString())
        if (!partial.renameTo(index)) throw IOException("could not store the scan")
    }

    /** A new page whose picture `write` puts in the file it is given. */
    fun newPage(write: (File) -> Unit): ScanPage {
        folder.mkdirs()
        val id = UUID.randomUUID().toString()
        val source = File(folder, "$id.jpg")
        try {
            write(source)
        } catch (e: Exception) {
            source.delete()
            throw e
        }
        return ScanPage(id, source)
    }

    fun clear() {
        folder.deleteRecursively()
    }
}
