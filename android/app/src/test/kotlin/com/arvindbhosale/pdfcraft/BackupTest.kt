package com.arvindbhosale.pdfcraft

import com.arvindbhosale.pdfcraft.backup.BackupPlan
import com.arvindbhosale.pdfcraft.backup.DriveClient
import com.arvindbhosale.pdfcraft.backup.DriveException
import com.arvindbhosale.pdfcraft.data.Document
import com.arvindbhosale.pdfcraft.data.Library
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The backup against a small stand-in for Google Drive that keeps files in memory. */
class BackupTest {
    @get:Rule val temporary = TemporaryFolder()

    private class Stored(val metadata: JSONObject, var bytes: ByteArray = ByteArray(0))

    private val files = LinkedHashMap<String, Stored>()
    private var damage = false
    private lateinit var server: HttpServer
    private lateinit var library: Library
    private lateinit var drive: DriveClient

    @Before
    fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange -> exchange.use(::answer) }
        server.start()
        library = Library(temporary.newFolder("library"))
        drive = DriveClient("good", "http://127.0.0.1:${server.address.port}")
    }

    @After fun stop() = server.stop(0)

    private fun answer(exchange: HttpExchange) {
        val method = exchange.requestHeaders.getFirst("X-HTTP-Method-Override") ?: exchange.requestMethod
        val path = exchange.requestURI.path
        val query = exchange.requestURI.query.orEmpty()
        val body = exchange.requestBody.readBytes()
        val id = path.substringAfterLast('/')
        fun reply(status: Int, bytes: ByteArray) {
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.write(bytes)
        }
        fun reply(json: JSONObject, status: Int = 200) = reply(status, json.toString().toByteArray())
        when {
            exchange.requestHeaders.getFirst("Authorization") != "Bearer good" ->
                reply(JSONObject().put("error", JSONObject().put("message", "Invalid Credentials")), 401)
            path == "/session" -> {
                val stored = files.getValue(query)
                stored.bytes = if (damage) body.copyOf(body.size - 1) else body
                reply(JSONObject().put("id", query).put("md5Checksum", md5(stored.bytes)))
            }
            path.startsWith("/upload/") -> {
                val target = if (method == "PATCH") id.also { merge(it, body) } else create(body)
                exchange.responseHeaders.add("Location", "http://127.0.0.1:${server.address.port}/session?$target")
                reply(200, ByteArray(0))
            }
            method == "POST" -> reply(JSONObject().put("id", create(body)))
            method == "PATCH" -> reply(JSONObject().put("id", id.also { merge(it, body) }))
            "alt=media" in query -> reply(200, files.getValue(id).bytes)
            else -> {
                val kind = Regex("value='(\\w+)'").find(query)!!.groupValues[1]
                val found = files.filterValues { it.metadata.getJSONObject("appProperties").getString("pdfcraft") == kind }.map { (key, stored) ->
                    JSONObject(stored.metadata.toString()).put("id", key).put("size", "${stored.bytes.size}").put("md5Checksum", md5(stored.bytes))
                }
                // One file a page, so the client has to follow the page tokens.
                val at = Regex("pageToken=(\\d+)").find(query)?.groupValues?.get(1)?.toInt() ?: 0
                val page = JSONObject().put("files", JSONArray(found.drop(at).take(1)))
                if (at + 1 < found.size) page.put("nextPageToken", "${at + 1}")
                reply(page)
            }
        }
    }

    private fun create(body: ByteArray): String = "file${files.size}".also { files[it] = Stored(JSONObject(String(body))) }

    private fun merge(id: String, body: ByteArray) = JSONObject(String(body)).let { change -> change.keySet().forEach { files.getValue(id).metadata.put(it, change.get(it)) } }

    private fun md5(bytes: ByteArray) = Library.md5(temporary.newFile().apply { writeBytes(bytes) })

    private fun document(name: String, content: String): Document = library.add(temporary.newFile().apply { writeText(content) }, name, 3)

    private fun plan(from: Library = library) = BackupPlan.between(from.list(), drive.documents())

    @Test
    fun `documents reach Drive once and come back whole on another phone`() {
        val one = document("Résumé & notes", "first")
        val two = document("Bill", "second")
        val folder = drive.folder()
        plan().upload.forEach { drive.upload(it, folder) }
        assertEquals("the folder is found again, not made twice", folder, drive.folder())
        assertEquals(0, plan().pending)

        val otherPhone = Library(temporary.newFolder("other"))
        val restore = plan(otherPhone).restore
        for (remote in restore) {
            val file = temporary.newFile()
            drive.download(remote, file)
            otherPhone.add(file, remote.name, remote.pages, remote.documentId, remote.addedAt)
        }
        val shown = { d: Document -> listOf(d.id, d.name, d.addedAt, d.md5, d.pages) }
        assertEquals(setOf(shown(one), shown(two)), otherPhone.list().map(shown).toSet())
        assertArrayEquals(one.file.readBytes(), otherPhone.find(one.id)!!.file.readBytes())
    }

    @Test
    fun `a renamed document is renamed in Drive and a deleted one stays there`() {
        val kept = document("Old name", "a")
        val deleted = document("Gone", "b")
        val folder = drive.folder()
        plan().upload.forEach { drive.upload(it, folder) }

        library.rename(kept.id, "New name")
        library.delete(deleted.id)
        val plan = plan()
        assertEquals(listOf(kept.id), plan.rename.map { it.first.id })
        assertTrue(plan.upload.isEmpty())
        plan.rename.forEach { (document, copy) -> drive.rename(copy.fileId, document.name) }

        val after = plan()
        assertEquals(0, after.pending)
        assertEquals(listOf(deleted.id), after.restore.map { it.documentId })
    }

    @Test
    fun `a damaged upload is reported and sent again next time`() {
        document("Contract", "twelve bytes")
        val folder = drive.folder()
        damage = true
        assertThrows(IOException::class.java) { drive.upload(plan().upload.single(), folder) }
        damage = false
        val (document, copy) = plan().replace.single()
        drive.upload(document, folder, replacing = copy.fileId)
        assertEquals(0, plan().pending)
        assertEquals(1, drive.documents().size)
    }

    @Test
    fun `an ended sign-in is told apart from other failures`() {
        val stale = DriveClient("stale", "http://127.0.0.1:${server.address.port}")
        assertTrue(assertThrows(DriveException::class.java) { stale.documents() }.unauthorized)
    }

    @Test
    fun `a Drive file can't choose where it is stored on the phone`() {
        val properties = JSONObject().put("pdfcraft", "document").put("documentId", "../../databases/x")
        files["evil"] = Stored(JSONObject().put("name", "x.pdf").put("appProperties", properties))
        assertTrue(drive.documents().isEmpty())
    }
}
