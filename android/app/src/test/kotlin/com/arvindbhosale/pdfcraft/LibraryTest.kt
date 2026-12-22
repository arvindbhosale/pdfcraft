package com.arvindbhosale.pdfcraft

import com.arvindbhosale.pdfcraft.core.ScanFilter
import com.arvindbhosale.pdfcraft.data.Library
import com.arvindbhosale.pdfcraft.data.ScanDraft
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
}
