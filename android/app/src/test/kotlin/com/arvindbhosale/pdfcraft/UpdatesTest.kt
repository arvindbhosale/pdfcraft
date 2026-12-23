package com.arvindbhosale.pdfcraft

import com.arvindbhosale.pdfcraft.update.Updates
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Updates against a stand-in for the releases page, laid out as the release workflow leaves it. */
class UpdatesTest {
    @get:Rule val temporary = TemporaryFolder()

    private val files = HashMap<String, String>()
    private val server = MockWebServer()
    private lateinit var folder: File
    private lateinit var updates: Updates

    @Before
    fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = files[request.path]?.let { MockResponse().setBody(it) } ?: MockResponse().setResponseCode(404)
        }
        server.start()
        folder = File(temporary.root, "update")
        updates = Updates(folder, "http://127.0.0.1:${server.port}/releases")
    }

    @After fun stop() = server.shutdown()

    private fun release(code: Int, apk: String) {
        val sum = MessageDigest.getInstance("SHA-256").digest(apk.toByteArray()).joinToString("") { "%02x".format(it) }
        files["/releases/latest/download/android-update.json"] = """{"versionCode":$code,"versionName":"1.0.$code","size":${apk.length},"sha256":"$sum"}"""
        files["/releases/download/android-$code/PDF-Craft.apk"] = apk
    }

    @Test
    fun `only a newer release is an update, and it is downloaded once`() {
        assertEquals("nothing released yet", null, updates.newerThan(5))
        release(5, "five")
        assertEquals(null, updates.newerThan(5))
        val old = updates.download(updates.newerThan(4)!!)
        release(6, "six")
        val release = updates.newerThan(5)!!
        assertEquals(null, updates.downloaded(release))
        val apk = updates.download(release)
        assertEquals("six", apk.readText())
        assertEquals(apk, updates.downloaded(release))
        assertEquals("an older download is cleared away", false, old.exists())
        updates.clean(installed = 6)
        assertEquals(0, folder.listFiles()!!.size)
    }

    @Test
    fun `a download that isn't what was announced is thrown away`() {
        release(6, "six")
        val release = updates.newerThan(5)!!
        for (wrong in listOf("sax", "si", "six and more")) {
            files["/releases/download/android-6/PDF-Craft.apk"] = wrong
            assertThrows(wrong, IOException::class.java) { updates.download(release) }
            assertEquals(0, folder.listFiles()!!.size)
        }
    }
}
