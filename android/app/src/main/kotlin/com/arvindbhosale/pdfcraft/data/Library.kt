package com.arvindbhosale.pdfcraft.data

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONArray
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
    /** The folder it is in, by name, or null for none. */
    val folder: String? = null,
    /** In alphabetical order. */
    val tags: List<String> = emptyList(),
    val favourite: Boolean = false,
    /** When it was put in the trash, or null. */
    val trashedAt: Long? = null,
)

/** The app's documents: `<id>.pdf` beside `<id>.json`, which holds its name and how it is filed. */
class Library(private val folder: File) {
    init {
        folder.mkdirs()
        // Left by a copy that was cut short.
        folder.listFiles { f -> f.name.endsWith(PARTIAL) }?.forEach { it.delete() }
    }

    fun list(): List<Document> = folder.listFiles { f -> f.extension == "json" }.orEmpty().mapNotNull(::read).sortedByDescending { it.addedAt }

    fun find(id: String): Document? = read(record(id))

    /** Take over the finished PDF at `source` (moved, not copied). */
    fun add(
        source: File, name: String, pages: Int, id: String = UUID.randomUUID().toString(), addedAt: Long = System.currentTimeMillis(),
        inFolder: String? = null, tags: List<String> = emptyList(), favourite: Boolean = false,
    ): Document {
        require(ID.matches(id)) { "not a document id" }
        val target = File(folder, "$id.pdf")
        val document = Document(id, cleanName(name), addedAt, source.length(), md5(source), pages, target, inFolder?.let(::cleanLabel), cleanTags(tags), favourite)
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

    /** Every change to a record reads it first, so two at once must wait for each other. */
    @Synchronized
    private fun change(ids: Collection<String>, how: (Document) -> Document) = ids.forEach { id -> find(id)?.let { old -> how(old).takeIf { it != old }?.let(::write) } }

    fun rename(id: String, name: String) = change(listOf(id)) { it.copy(name = cleanName(name)) }

    fun setFavourite(ids: Collection<String>, favourite: Boolean) = change(ids) { it.copy(favourite = favourite) }

    fun changeTags(ids: Collection<String>, add: Collection<String>, remove: Collection<String>) = change(ids) { it.copy(tags = cleanTags(it.tags - remove.toSet() + add)) }

    /** `to` is null to take the tag off every document. */
    fun renameTag(tag: String, to: String?) = change(list().map { it.id }) { if (tag in it.tags) it.copy(tags = cleanTags(it.tags - tag + listOfNotNull(to))) else it }

    // ── Folders ─────────────────────────────────────────────────────────────────────────────

    /** Empty folders are listed in a file of their own; one with documents is also known from them. */
    fun folders(documents: List<Document> = list()): List<String> =
        (lines(FOLDERS) + documents.filter { it.trashedAt == null }.mapNotNull { it.folder }).distinct().sortedWith(BY_NAME)

    @Synchronized
    fun addFolder(name: String): String? = cleanLabel(name)?.also { writeLines(FOLDERS, (lines(FOLDERS) + it).distinct()) }

    /** Null puts them outside every folder. */
    fun move(ids: Collection<String>, to: String?) {
        val target = to?.let { addFolder(it) }
        change(ids) { it.copy(folder = target) }
    }

    /** `to` is null to remove the folder; its documents stay. Renaming to a folder that exists joins the two. */
    @Synchronized
    fun renameFolder(name: String, to: String?) {
        move(list().filter { it.folder == name }.map { it.id }, to)
        writeLines(FOLDERS, lines(FOLDERS) - name)
        // An empty folder has no document to carry its new name.
        to?.let(::addFolder)
    }

    // ── Trash ───────────────────────────────────────────────────────────────────────────────

    fun trash(ids: Collection<String>, now: Long = System.currentTimeMillis()) = change(ids) { it.copy(trashedAt = it.trashedAt ?: now) }

    fun putBack(ids: Collection<String>) = change(ids) { it.copy(trashedAt = null) }

    /** Remove documents for good. They are remembered as deleted, so that a backup doesn't bring them back. */
    @Synchronized
    fun delete(ids: Collection<String>) {
        if (ids.isEmpty()) return
        writeLines(DELETED, (lines(DELETED) + ids).distinct())
        for (id in ids) {
            // The record first: a PDF without one is only wasted space, a record without a PDF is a broken entry.
            record(id).delete()
            File(folder, "$id.pdf").delete()
        }
    }

    /** Empty the trash of what was put there before `time`, and say which documents went. */
    fun deleteTrashedBefore(time: Long): List<String> = list().filter { it.trashedAt != null && it.trashedAt < time }.map { it.id }.also(::delete)

    fun deleted(): Set<String> = lines(DELETED).toSet()

    // ── Files ───────────────────────────────────────────────────────────────────────────────

    private fun lines(name: String): List<String> = try {
        File(folder, name).readLines().filter { it.isNotEmpty() }
    } catch (_: IOException) {
        emptyList()
    }

    private fun writeLines(name: String, lines: List<String>) = store(name, lines.joinToString("\n"))

    private fun store(name: String, text: String) {
        val partial = File(folder, name + PARTIAL)
        partial.writeText(text)
        if (!partial.renameTo(File(folder, name))) throw IOException("could not store the document")
    }

    private fun record(id: String) = File(folder, "$id.json")

    private fun read(record: File): Document? = try {
        val json = JSONObject(record.readText())
        val id = record.nameWithoutExtension
        File(folder, "$id.pdf").takeIf { it.isFile }?.let { pdf ->
            // Records from the first version have only the first four.
            val tags = json.optJSONArray("tags")
            Document(
                id, json.getString("name"), json.getLong("addedAt"), pdf.length(), json.getString("md5"), json.getInt("pages"), pdf,
                folder = json.optString("folder").ifEmpty { null },
                tags = List(tags?.length() ?: 0) { tags!!.getString(it) },
                favourite = json.optBoolean("favourite"),
                trashedAt = json.optLong("trashedAt").takeIf { it > 0 },
            )
        }
    } catch (_: IOException) {
        null
    } catch (_: JSONException) {
        null
    }

    private fun write(document: Document) {
        val json = JSONObject().put("name", document.name).put("addedAt", document.addedAt).put("md5", document.md5).put("pages", document.pages)
        document.folder?.let { json.put("folder", it) }
        if (document.tags.isNotEmpty()) json.put("tags", JSONArray(document.tags))
        if (document.favourite) json.put("favourite", true)
        document.trashedAt?.let { json.put("trashedAt", it) }
        store("${document.id}.json", json.toString())
    }

    companion object {
        private const val PARTIAL = ".partial"
        private const val FOLDERS = "folders"
        private const val DELETED = "deleted"

        /** Drive keeps at most 124 bytes for a property with its name, and 30 properties for a file. */
        private const val LABEL_BYTES = 100
        const val MAX_TAGS = 10
        const val TRASH_DAYS = 30
        val BY_NAME: Comparator<String> = compareBy(String.CASE_INSENSITIVE_ORDER) { it }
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
                .trimStart('.', ' ').take(120).trim()
            return clean.ifEmpty { "Document" }
        }

        /** The name of a folder or a tag, or null when nothing is left of it. */
        fun cleanLabel(name: String): String? {
            val clean = StringBuilder()
            var bytes = 0
            for (point in name.map { if (it.isISOControl()) ' ' else it }.joinToString("").trim().codePoints().toArray()) {
                val next = String(Character.toChars(point))
                bytes += next.toByteArray().size
                if (bytes > LABEL_BYTES) break
                clean.append(next)
            }
            return clean.toString().trim().ifEmpty { null }
        }

        fun cleanTags(tags: Collection<String>): List<String> = tags.mapNotNull(::cleanLabel).distinct().take(MAX_TAGS).sortedWith(BY_NAME)
    }
}
