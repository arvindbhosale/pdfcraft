package com.arvindbhosale.pdfcraft

import com.arvindbhosale.pdfcraft.core.ScanFilter
import com.arvindbhosale.pdfcraft.data.Certificate
import com.arvindbhosale.pdfcraft.data.Drawing
import com.arvindbhosale.pdfcraft.data.InkPoint
import com.arvindbhosale.pdfcraft.data.Library
import com.arvindbhosale.pdfcraft.data.Place
import com.arvindbhosale.pdfcraft.data.ScanDraft
import com.arvindbhosale.pdfcraft.data.SignatureStore
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LibraryTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun `names are safe as file names`() {
        for (name in listOf("../../etc/passwd", "a/b\\c:d", "...", "", "\u0000", "x".repeat(500), "Invoice.pdf")) {
            val clean = Library.cleanName(name)
            assertTrue(name, clean.isNotBlank() && clean.length <= 120 && !clean.startsWith(".") && clean.none { it in "/\\:" || it.isISOControl() })
        }
        assertEquals("Invoice", Library.cleanName("Invoice.pdf"))
        assertEquals("रसीद 12", Library.cleanName("रसीद 12"))
    }

    @Test
    fun `a broken entry doesn't hide the others`() {
        val folder = temporary.newFolder()
        val library = Library(folder)
        val good = library.add(temporary.newFile().apply { writeText("pdf") }, "Good", 1)
        File(folder, "broken.json").writeText("{")
        File(folder, "00000000-0000-0000-0000-000000000000.json").writeText("""{"name":"No file","addedAt":1,"md5":"","pages":1}""")
        assertEquals(listOf(good.id), Library(folder).list().map { it.id })
    }

    @Test
    fun `an unfinished scan is still there after the app is ended`() {
        val folder = File(temporary.root, "scan")
        val draft = ScanDraft(folder)
        val pages = listOf("one", "two").map { text -> draft.newPage { it.writeText(text) } }
        val edited = listOf(pages[1].copy(filter = ScanFilter.Vivid, quarterTurns = 3), pages[0])
        draft.save(edited)
        assertEquals(edited, ScanDraft(folder).load())
        draft.clear()
        assertTrue(draft.load().isEmpty())
        assertFalse(pages[0].source.exists())
    }

    @Test
    fun `a signature stays on the page and keeps its shape`() {
        for (ratio in listOf(0.2f, 1f, 3f, 20f)) for (pageRatio in listOf(0.2f, 0.7f, 5f)) for (at in listOf(0f, 0.5f, 1f)) for (width in listOf(0.12f, 0.9f)) {
            val place = Place.around(at, 1 - at, width, ratio, pageRatio)
            val case = "$ratio on $pageRatio at $at, $width wide: $place"
            assertTrue(case, place.left >= 0 && place.top >= 0 && place.left + place.width <= 1.0001f && place.top + place.height <= 1.0001f)
            assertEquals(case, ratio, place.width * pageRatio / place.height, ratio * 0.01f)
        }
    }

    @Test
    fun `the signature and certificate are kept, and a removed certificate is gone`() {
        val folder = File(temporary.root, "signature")
        val drawing = Drawing(listOf(listOf(InkPoint(0.1f, 0.2f), InkPoint(0.9f, 0.4f)), listOf(InkPoint(0.5f, 0.5f))))
        val certificate = Certificate("Asha Rao", 1_900_000_000)
        SignatureStore(folder).run {
            save(drawing)
            save(certificate, temporary.newFile().apply { writeText("locked") })
        }
        val store = SignatureStore(folder)
        assertEquals(drawing, store.drawing())
        assertEquals(certificate, store.certificate())
        store.deleteCertificate()
        assertEquals(null, SignatureStore(folder).certificate())
        assertFalse(store.certificateFile.exists())
    }
}
