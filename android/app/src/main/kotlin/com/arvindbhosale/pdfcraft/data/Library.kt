package com.arvindbhosale.pdfcraft.data

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONException
import org.json.JSONObject

/** A PDF kept by the app. `md5` is what Google Drive reports for the same bytes. */
data class Document(
    val id: String,
    val name: String,
    val addedAt: Long,
    val size: Long,
    val md5: String,
    /** 0 when the pages can't be counted without a password. */
    val pages: Int,
    val file: File,
)

/** The app's documents: `<id>.pdf` beside `<id>.json`, which holds the name shown for it. */
class Library(private val folder: File) {
    init {
        folder.mkdirs()
        // Left by a copy that was cut short.
        folder.listFiles { f -> f.name.endsWith(PARTIAL) }?.forEach { it.delete() }
    }

    fun list(): List<Document> = folder.listFiles { f -> f.extension == "json" }.orEmpty().mapNotNull(::read).sortedByDescending { it.addedAt }

    fun find(id: String): Document? = read(record(id))

    /** Take over the finished PDF at `source` (moved, not copied). */
    fun add(source: File, name: String, pages: Int, id: String = UUID.randomUUID().toString(), addedAt: Long = System.currentTimeMillis()): Document {
        require(ID.matches(id)) { "not a document id" }
        val target = File(folder, "$id.pdf")
        val document = Document(id, cleanName(name), addedAt, source.length(), md5(source), pages, target)
        if (!source.renameTo(target)) {
            // The source can be on another volume.
            val partial = File(folder, "$id$PARTIAL")
            source.copyTo(partial, overwrite = true)
            if (!partial.renameTo(target)) throw IOException("could not store the document")
            source.delete()
        }
        write(document)
        return document
    }

    fun rename(id: String, name: String): Document? = find(id)?.copy(name = cleanName(name))?.also(::write)

    fun delete(id: String) {
        // The record first: a PDF without one is only wasted space, a record without a PDF is a broken entry.
        record(id).delete()
        File(folder, "$id.pdf").delete()
    }

    private fun record(id: String) = File(folder, "$id.json")

    private fun read(record: File): Document? = try {
        val json = JSONObject(record.readText())
        val id = record.nameWithoutExtension
        File(folder, "$id.pdf").takeIf { it.isFile }?.let { pdf ->
            Document(id, json.getString("name"), json.getLong("addedAt"), pdf.length(), json.getString("md5"), json.getInt("pages"), pdf)
        }
    } catch (_: IOException) {
        null
    } catch (_: JSONException) {
        null
    }

    private fun write(document: Document) {
        val json = JSONObject().put("name", document.name).put("addedAt", document.addedAt).put("md5", document.md5).put("pages", document.pages)
        val partial = File(folder, "${document.id}.json$PARTIAL")
        partial.writeText(json.toString())
        if (!partial.renameTo(record(document.id))) throw IOException("could not store the document")
    }

    companion object {
        private const val PARTIAL = ".partial"
        val ID = Regex("[0-9a-fA-F-]{36}")

        fun md5(file: File): String = file.inputStream().use { md5(it) }

        private fun md5(input: InputStream): String {
            val digest = MessageDigest.getInstance("MD5")
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        /** A name that is also a file name in the apps the document is shared with. */
        fun cleanName(name: String): String {
            val clean = name.removeSuffix(".pdf").removeSuffix(".PDF")
                .map { if (it.isISOControl() || it in "/\\:*?\"<>|") ' ' else it }.joinToString("")
                .trim().trimStart('.').take(120).trim()
            return clean.ifEmpty { "Document" }
        }
    }
}
