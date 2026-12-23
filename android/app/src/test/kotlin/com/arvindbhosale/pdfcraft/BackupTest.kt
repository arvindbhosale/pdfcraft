package com.arvindbhosale.pdfcraft

import com.arvindbhosale.pdfcraft.backup.BackupPlan
import com.arvindbhosale.pdfcraft.backup.DriveAccount
import com.arvindbhosale.pdfcraft.backup.DriveClient
import com.arvindbhosale.pdfcraft.backup.DriveException
import com.arvindbhosale.pdfcraft.data.Document
import com.arvindbhosale.pdfcraft.data.Library
import java.io.File
import java.io.IOException
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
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
    private val server = MockWebServer()
    private lateinit var library: Library
    private lateinit var drive: DriveClient

    @Before
    fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = answer(request)
        }
        server.start()
        library = Library(temporary.newFolder("library"))
        drive = DriveClient("good", "http://127.0.0.1:${server.port}")
    }

    @After fun stop() = server.shutdown()

    private fun answer(request: RecordedRequest): MockResponse {
        val method = request.getHeader("X-HTTP-Method-Override") ?: request.method
        val url = request.requestUrl!!
        val path = url.encodedPath
        val query = url.query.orEmpty()
        val body = request.body.readByteArray()
        val id = path.substringAfterLast('/')
        fun reply(json: JSONObject) = MockResponse().setBody(json.toString())
        return when {
            request.getHeader("Authorization") != "Bearer good" ->
                reply(JSONObject().put("error", JSONObject().put("message", "Invalid Credentials"))).setResponseCode(401)
            path == "/session" -> {
                val stored = files.getValue(query)
                stored.bytes = if (damage) body.copyOf(body.size - 1) else body
                reply(JSONObject().put("id", query).put("md5Checksum", md5(stored.bytes)))
            }
            path.startsWith("/upload/") -> {
                val target = if (method == "PATCH") id.also { merge(it, body) } else create(body)
                MockResponse().setHeader("Location", "http://127.0.0.1:${server.port}/session?$target")
            }
            path.endsWith("/about") -> reply(
                JSONObject().put("user", JSONObject().put("emailAddress", "someone@example.com")).put("storageQuota", JSONObject().put("limit", "15000").put("usage", "1200")),
            )
            method == "POST" -> reply(JSONObject().put("id", create(body)))
            method == "PATCH" -> reply(JSONObject().put("id", id.also { merge(it, body) }))
            "alt=media" in query -> MockResponse().setBody(Buffer().write(files.getValue(id).bytes))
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

    /** As Drive does: a property sent is set, one sent as null goes, and the others stay. */
    private fun merge(id: String, body: ByteArray) {
        val (metadata, change) = files.getValue(id).metadata to JSONObject(String(body))
        for (key in change.keys()) {
            if (key != "appProperties") {
                metadata.put(key, change.get(key))
                continue
            }
            val (kept, properties) = metadata.getJSONObject(key) to change.getJSONObject(key)
            for (name in properties.keys()) if (properties.isNull(name)) kept.remove(name) else kept.put(name, properties.getString(name))
        }
    }

    private fun md5(bytes: ByteArray) = Library.md5(temporary.newFile().apply { writeBytes(bytes) })

    private fun document(name: String, content: String): Document = library.add(temporary.newFile().apply { writeText(content) }, name, 3)

    private fun plan(from: Library = library) = BackupPlan.between(from.list(), drive.documents(), from.deleted())

    @Test
    fun `documents reach Drive once and come back whole on another phone`() {
        val one = document("Résumé & notes", "first")
        val two = document("Bill", "second")
        library.move(listOf(one.id), "घर के कागज़")
        library.changeTags(listOf(one.id), add = listOf("tax", "2026"), remove = emptyList())
        library.setFavourite(listOf(one.id), true)
        val folder = drive.folder()
        plan().upload.forEach { drive.upload(it, folder) }
        assertEquals("the folder is found again, not made twice", folder, drive.folder())
        assertEquals(0, plan().pending)

        val otherPhone = Library(temporary.newFolder("other"))
        val restore = plan(otherPhone).restore
        for (remote in restore) {
            val file = temporary.newFile()
            drive.download(remote, file)
            otherPhone.add(file, remote.name, remote.pages, remote.documentId, remote.addedAt, remote.folder, remote.tags, remote.favourite)
        }
        val shown = { d: Document -> listOf(d.id, d.name, d.addedAt, d.md5, d.pages, d.folder, d.tags, d.favourite) }
        assertEquals(library.list().map(shown).toSet(), otherPhone.list().map(shown).toSet())
        assertEquals(listOf("घर के कागज़"), otherPhone.folders())
        assertEquals("nothing is left to do on either phone", 0, plan(otherPhone).pending)
        assertEquals(setOf(one.id, two.id), plan().safe)
        assertArrayEquals(one.file.readBytes(), otherPhone.find(one.id)!!.file.readBytes())
    }

    @Test
    fun `renaming and filing reach Drive, and what was taken off is taken off there`() {
        val document = document("Old name", "a")
        library.changeTags(listOf(document.id), add = listOf("one", "two"), remove = emptyList())
        library.move(listOf(document.id), "Bills")
        val folder = drive.folder()
        plan().upload.forEach { drive.upload(it, folder) }

        library.rename(document.id, "New name")
        library.changeTags(listOf(document.id), add = emptyList(), remove = listOf("one"))
        library.move(listOf(document.id), null)
        plan().describe.single().let { (changed, copy) -> drive.update(copy.fileId, changed) }
        val copy = drive.documents().single()
        assertEquals(listOf("New name", null, listOf("two")), listOf(copy.name, copy.folder, copy.tags))
        assertEquals(0, plan().pending)
    }

    @Test
    fun `a deleted document stays in Drive but no phone restores it, and the trash is left out`() {
        val (deleted, trashed) = document("Gone", "b") to document("In the trash", "c")
        val folder = drive.folder()
        plan().upload.forEach { drive.upload(it, folder) }
        library.trash(listOf(deleted.id, trashed.id))
        assertEquals("the trash is neither changed nor restored", 0, plan().run { pending + restore.size })

        library.delete(listOf(deleted.id))
        val plan = plan()
        assertTrue(plan.restore.isEmpty())
        plan.markDeleted.single().let { drive.markDeleted(it.fileId) }
        assertEquals(0, plan().pending)
        assertEquals(2, drive.documents().size)
        assertEquals(listOf(trashed.id), plan(Library(temporary.newFolder("new"))).restore.map { it.documentId })
        library.trash(listOf(document("New", "d").id))
        assertTrue("what is in the trash isn't uploaded", plan().upload.isEmpty())
    }

    @Test
    fun `the account shows whose Drive it is and how full`() = assertEquals(DriveAccount("someone@example.com", 1200, 15000), drive.account())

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
        val stale = DriveClient("stale", "http://127.0.0.1:${server.port}")
        assertTrue(assertThrows(DriveException::class.java) { stale.documents() }.unauthorized)
    }

    @Test
    fun `a Drive file can't choose where it is stored on the phone`() {
        val properties = JSONObject().put("pdfcraft", "document").put("documentId", "../../databases/x")
        files["evil"] = Stored(JSONObject().put("name", "x.pdf").put("appProperties", properties))
        assertTrue(drive.documents().isEmpty())
    }
}
