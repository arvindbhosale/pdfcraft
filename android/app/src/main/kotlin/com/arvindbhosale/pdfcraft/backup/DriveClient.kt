package com.arvindbhosale.pdfcraft.backup

import com.arvindbhosale.pdfcraft.data.Document
import com.arvindbhosale.pdfcraft.data.Library
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

class DriveException(val status: Int, message: String) : IOException(message) {
    val unauthorized get() = status == 401
}

/** Bytes used in the whole Google account, of `limit`; null when Google doesn't say. */
data class DriveAccount(val email: String, val used: Long?, val limit: Long?)

/**
 * The few Google Drive calls a backup needs, with the `drive.file` permission: the app sees only
 * files it made itself, never the rest of the person's Drive.
 *
 * https://developers.google.com/workspace/drive/api/reference/rest/v3
 */
class DriveClient(private val token: String, private val api: String = "https://www.googleapis.com") {

    fun account(): DriveAccount {
        val about = get("$api/drive/v3/about?fields=user(emailAddress),storageQuota(limit,usage)")
        val quota = about.optJSONObject("storageQuota")
        return DriveAccount(
            about.getJSONObject("user").getString("emailAddress"),
            // Google sends these as text, and no limit for an account without one.
            used = quota?.optString("usage")?.toLongOrNull(),
            limit = quota?.optString("limit")?.toLongOrNull(),
        )
    }

    /** The visible Drive folder the backups go to, made on first use. */
    fun folder(): String {
        val found = list("appProperties has { key='$KIND' and value='folder' } and trashed=false", "files(id)")
        if (found.isNotEmpty()) return found.first().getString("id")
        val metadata = JSONObject().put("name", FOLDER_NAME).put("mimeType", "application/vnd.google-apps.folder").put("appProperties", JSONObject().put(KIND, "folder"))
        return send("POST", "$api/drive/v3/files?fields=id", metadata).getString("id")
    }

    fun documents(): List<RemoteDocument> =
        list("appProperties has { key='$KIND' and value='document' } and trashed=false", "files(id,name,size,md5Checksum,appProperties)").mapNotNull { file ->
            val properties = file.optJSONObject("appProperties") ?: return@mapNotNull null
            // The id becomes a file name on this phone, so only our own form of it is taken.
            val id = properties.optString("documentId").takeIf(Library.ID::matches) ?: return@mapNotNull null
            RemoteDocument(
                fileId = file.getString("id"),
                documentId = id,
                name = Library.cleanName(file.getString("name")),
                addedAt = properties.optString("addedAt").toLongOrNull() ?: 0,
                size = file.optString("size").toLongOrNull() ?: 0,
                md5 = file.optString("md5Checksum"),
                pages = properties.optString("pages").toIntOrNull() ?: 0,
                folder = Library.cleanLabel(properties.optString("folder")),
                tags = Library.cleanTags((0 until Library.MAX_TAGS).map { properties.optString("tag$it") }),
                favourite = properties.optString("favourite") == "1",
                deleted = properties.optString("deleted") == "1",
            )
        }

    /** Upload `document`, over the Drive file `replacing` if given, and check that it arrived whole. */
    fun upload(document: Document, folder: String, replacing: String? = null) {
        val metadata = describe(document, replacing == null)
        if (replacing == null) {
            val properties = metadata.getJSONObject("appProperties")
            properties.put(KIND, "document").put("documentId", document.id).put("addedAt", "${document.addedAt}").put("pages", "${document.pages}")
            metadata.put("parents", JSONArray().put(folder)).put("mimeType", PDF)
        }
        val target = if (replacing == null) "files" else "files/$replacing"
        val start = open(if (replacing == null) "POST" else "PATCH", "$api/upload/drive/v3/$target?uploadType=resumable&fields=id,md5Checksum")
        start.setRequestProperty("X-Upload-Content-Type", PDF)
        start.setRequestProperty("X-Upload-Content-Length", "${document.size}")
        val session = try {
            writeJson(start, metadata)
            check(start)
            start.getHeaderField("Location") ?: throw IOException("Google Drive gave no upload address")
        } finally {
            start.disconnect()
        }
        val put = open("PUT", session)
        val stored = try {
            put.doOutput = true
            put.setRequestProperty("Content-Type", PDF)
            put.setFixedLengthStreamingMode(document.size)
            document.file.inputStream().use { input -> put.outputStream.use { input.copyTo(it) } }
            read(put)
        } finally {
            put.disconnect()
        }
        if (stored.getString("md5Checksum") != document.md5) throw IOException("${document.name} did not arrive whole in Google Drive")
    }

    /** The name and the filing of a document. A property is taken off a file by sending null. */
    private fun describe(document: Document, new: Boolean): JSONObject {
        val filing = mapOf("folder" to document.folder, "favourite" to "1".takeIf { document.favourite }) +
            (0 until Library.MAX_TAGS).associate { "tag$it" to document.tags.getOrNull(it) }
        val properties = JSONObject()
        for ((name, value) in filing) if (value != null || !new) properties.put(name, value ?: JSONObject.NULL)
        return JSONObject().put("name", "${document.name}.pdf").put("appProperties", properties)
    }

    fun update(fileId: String, document: Document) {
        send("PATCH", "$api/drive/v3/files/$fileId?fields=id", describe(document, new = false))
    }

    fun markDeleted(fileId: String) {
        send("PATCH", "$api/drive/v3/files/$fileId?fields=id", JSONObject().put("appProperties", JSONObject().put("deleted", "1")))
    }

    fun download(document: RemoteDocument, target: File) {
        val connection = open("GET", "$api/drive/v3/files/${document.fileId}?alt=media")
        try {
            check(connection)
            connection.inputStream.use { input -> target.outputStream().use { input.copyTo(it) } }
        } finally {
            connection.disconnect()
        }
        if (Library.md5(target) != document.md5) throw IOException("${document.name} did not arrive whole from Google Drive")
    }

    private fun list(query: String, fields: String): List<JSONObject> {
        val found = mutableListOf<JSONObject>()
        var page: String? = null
        do {
            val url = "$api/drive/v3/files?pageSize=200&orderBy=createdTime&q=${encode(query)}&fields=${encode("nextPageToken,$fields")}" +
                page?.let { "&pageToken=${encode(it)}" }.orEmpty()
            val result = get(url)
            val files = result.getJSONArray("files")
            repeat(files.length()) { found += files.getJSONObject(it) }
            page = result.optString("nextPageToken").ifEmpty { null }
        } while (page != null)
        return found
    }

    private fun get(url: String): JSONObject = open("GET", url).let { connection ->
        try {
            read(connection)
        } finally {
            connection.disconnect()
        }
    }

    private fun send(method: String, url: String, body: JSONObject): JSONObject = open(method, url).let { connection ->
        try {
            writeJson(connection, body)
            read(connection)
        } finally {
            connection.disconnect()
        }
    }

    private fun open(method: String, url: String): HttpURLConnection {
        val connection = URL(url).openConnection() as HttpURLConnection
        // HttpURLConnection has no PATCH outside Android; Google takes it as an overridden POST.
        connection.requestMethod = if (method == "PATCH") "POST" else method
        if (method == "PATCH") connection.setRequestProperty("X-HTTP-Method-Override", method)
        connection.connectTimeout = 20_000
        connection.readTimeout = 60_000
        connection.setRequestProperty("Authorization", "Bearer $token")
        return connection
    }

    private fun writeJson(connection: HttpURLConnection, body: JSONObject) {
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
        connection.outputStream.use { it.write(body.toString().toByteArray()) }
    }

    private fun read(connection: HttpURLConnection): JSONObject {
        check(connection)
        val text = connection.inputStream.bufferedReader().use { it.readText() }
        return try {
            JSONObject(text)
        } catch (e: JSONException) {
            throw IOException("Google Drive's answer could not be read", e)
        }
    }

    private fun check(connection: HttpURLConnection) {
        val status = connection.responseCode
        if (status in 200..299) return
        val text = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
        val message = try {
            JSONObject(text).getJSONObject("error").getString("message")
        } catch (_: JSONException) {
            "Google Drive answered with status $status"
        }
        throw DriveException(status, message)
    }

    private fun encode(text: String) = URLEncoder.encode(text, "UTF-8")

    companion object {
        const val SCOPE = "https://www.googleapis.com/auth/drive.file"
        const val FOLDER_NAME = "PDF Craft backup"
        private const val KIND = "pdfcraft"
        private const val PDF = "application/pdf"
    }
}
