package com.arvindbhosale.pdfcraft

import com.arvindbhosale.pdfcraft.core.QrCode
import com.arvindbhosale.pdfcraft.core.ScanFilter
import com.arvindbhosale.pdfcraft.data.Certificate
import com.arvindbhosale.pdfcraft.data.Drawing
import com.arvindbhosale.pdfcraft.data.InkPoint
import com.arvindbhosale.pdfcraft.data.Library
import com.arvindbhosale.pdfcraft.data.PageOrder
import com.arvindbhosale.pdfcraft.data.Place
import com.arvindbhosale.pdfcraft.data.PlacedPage
import com.arvindbhosale.pdfcraft.data.ScanDraft
import com.arvindbhosale.pdfcraft.data.Shelf
import com.arvindbhosale.pdfcraft.data.Signature
import com.arvindbhosale.pdfcraft.data.SignatureStore
import com.arvindbhosale.pdfcraft.data.SortOrder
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

    private fun Library.add(name: String) = add(temporary.newFile().apply { writeText(name) }, name, 1)

    @Test
    fun `folders and tags are renamed and removed without losing a document`() {
        val folder = temporary.newFolder()
        val library = Library(folder)
        val (bill, letter) = library.add("Bill") to library.add("Letter")
        library.addFolder("Empty")
        library.move(listOf(bill.id), " Bills ")
        library.changeTags(listOf(bill.id, letter.id), add = listOf("home", "2026"), remove = emptyList())
        library.renameTag("2026", "last year")
        library.renameTag("home", null)
        library.renameFolder("Bills", "Paid")
        val again = Library(folder)
        assertEquals(listOf("Empty", "Paid"), again.folders())
        assertEquals("Paid" to listOf("last year"), again.find(bill.id)!!.let { it.folder to it.tags })
        again.renameFolder("Paid", null)
        again.renameFolder("Empty", "Still empty")
        assertEquals(listOf("Still empty"), again.folders())
        assertEquals(2, again.list().count { it.folder == null })
    }

    @Test
    fun `folder and tag names fit what Drive can store`() {
        for (name in listOf("x".repeat(300), "काग़ज़ात ".repeat(40), "📁".repeat(60))) {
            val label = Library.cleanLabel(name)!!
            assertTrue(name, label.toByteArray().size <= 110 && name.startsWith(label) && '\uFFFD' !in label)
            assertEquals("cleaning again changes nothing", label, Library.cleanLabel(label))
        }
        assertEquals(null, Library.cleanLabel(" \n "))
    }

    @Test
    fun `the trash gives documents back, and forgets old ones`() {
        val library = Library(temporary.newFolder())
        val (old, recent, back) = listOf("Old", "Recent", "Back").map { library.add(it) }
        library.trash(listOf(old.id), now = 1_000)
        library.trash(listOf(recent.id, back.id), now = 5_000)
        library.putBack(listOf(back.id))
        assertEquals(listOf(old.id), library.deleteTrashedBefore(2_000))
        assertEquals(listOf(null, 5_000L), listOf(back, recent).map { library.find(it.id)!!.trashedAt })
        assertFalse(old.file.exists())
        assertEquals(setOf(old.id), library.deleted())
    }

    @Test
    fun `a shelf shows what belongs on it`() {
        val library = Library(temporary.newFolder())
        val (bill, letter, note, gone) = listOf("Electricity bill", "Letter", "bill of lading", "Old bill").map { library.add(it) }
        library.move(listOf(bill.id), "Bills")
        library.changeTags(listOf(letter.id), add = listOf("Billing"), remove = emptyList())
        library.setFavourite(listOf(bill.id, note.id), true)
        library.trash(listOf(gone.id))
        fun names(shelf: Shelf) = shelf.pick(library.list(), SortOrder.Name).map { it.name }
        assertEquals(listOf("bill of lading", "Letter"), names(Shelf()))
        assertEquals(listOf("Electricity bill"), names(Shelf(folder = "Bills")))
        assertEquals(listOf("bill of lading", "Electricity bill", "Letter"), names(Shelf(everywhere = true)))
        assertEquals("search looks into folders and at tags", listOf("bill of lading", "Electricity bill", "Letter"), names(Shelf(search = "BILL ")))
        assertEquals(listOf("Electricity bill"), names(Shelf(search = "bill elec")))
        assertEquals(listOf("bill of lading", "Electricity bill"), names(Shelf(favourites = true)))
        assertEquals(listOf("Letter"), names(Shelf(tag = "Billing")))
        assertEquals(listOf("Old bill"), names(Shelf(trash = true)))
    }

    @Test
    fun `records of the first version are read`() {
        val folder = temporary.newFolder()
        val id = "00000000-0000-0000-0000-000000000001"
        File(folder, "$id.pdf").writeText("pdf")
        File(folder, "$id.json").writeText("""{"name":"Old","addedAt":7,"md5":"x","pages":2}""")
        val document = Library(folder).list().single()
        assertEquals(listOf("Old", null, emptyList<String>(), false, null), document.run { listOf(name, this.folder, tags, favourite, trashedAt) })
    }

    @Test
    fun `chosen pages move together and stop at the ends`() {
        val pages = List(5) { PlacedPage(it) }
        fun order(pages: List<PlacedPage>) = pages.map { it.page }
        assertEquals(listOf(1, 2, 0, 3, 4), order(PageOrder.shift(pages, setOf(1, 2), -1)))
        assertEquals(listOf(0, 3, 1, 2, 4), order(PageOrder.shift(pages, setOf(1, 2), 1)))
        assertEquals(order(pages), order(PageOrder.shift(pages, setOf(0, 1), -1)))
        assertEquals(order(pages), order(PageOrder.shift(pages, setOf(3, 4), 1)))
        assertEquals(listOf(1, 2, 0, 4, 3), order(PageOrder.moveTo(pages, setOf(0, 4), 2)))
        assertEquals(listOf(1, 2, 3, 4, 0), order(PageOrder.moveTo(pages, setOf(0), 4)))
        assertEquals(0, PageOrder.turn(PageOrder.turn(PageOrder.turn(PageOrder.turn(pages, setOf(2)), setOf(2)), setOf(2)), setOf(2))[2].quarterTurns)
    }

    @Test
    fun `page numbers become parts, or nothing when they are wrong`() {
        assertEquals(listOf(0..2, 4..4, 7..9), PageOrder.parse("1-3, 5; 8-", 10))
        for (wrong in listOf("", "0", "11", "3-1", "1-2-3", "a", "-4", "1 2")) assertEquals(wrong, null, PageOrder.parse(wrong, 10))
        assertEquals(listOf(0..3, 4..7, 8..9), PageOrder.every(4, 10))
        assertEquals(emptyList<IntRange>(), PageOrder.every(0, 10))
    }

    @Test
    fun `a QR code made here can be read again`() {
        for (text in listOf("https://example.com/?a=1&b=2", "नमस्ते दुनिया", "x".repeat(2000))) {
            val code = QrCode.of(text)!!
            assertEquals(text, QrCode.read(code.side * 4, code.side * 4, code.pixels(4)))
        }
        assertEquals(null, QrCode.of("x".repeat(5000)))
        assertEquals(null, QrCode.read(200, 200, IntArray(40_000) { -1 }))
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
    fun `signatures and the certificate are kept, and a removed certificate is gone`() {
        val folder = File(temporary.root, "signature")
        val drawing = Drawing(listOf(listOf(InkPoint(0.1f, 0.2f), InkPoint(0.9f, 0.4f)), listOf(InkPoint(0.5f, 0.5f))))
        val certificate = Certificate("Asha Rao", 1_900_000_000)
        // An earlier version kept one drawing, in a file of its own.
        folder.mkdirs()
        File(folder, "drawing.json").writeText(drawing.toJson().toString())
        assertEquals(drawing, SignatureStore(folder).signatures().chosen?.drawing)
        val blue = 0xFF1A4FC4.toInt()
        SignatureStore(folder).run {
            val (photo, old) = listOf("photo", "old").map { id -> Signature(id, null, picture(id).apply { writeText(id) }, 2.5f, null) }
            save(signatures().with(old).with(photo).colored("first", blue))
            save(signatures().without("old"))
            assertFalse(picture("old").exists())
            save(certificate, temporary.newFile().apply { writeText("locked") })
        }
        val store = SignatureStore(folder)
        val kept = store.signatures()
        assertEquals(listOf("photo", "first"), kept.all.map { it.id })
        assertEquals(Signature("photo", null, store.picture("photo"), 2.5f, null), kept.chosen)
        assertEquals(drawing to blue, kept.all.last().let { it.drawing to it.color })
        assertEquals("first", kept.without("photo").chosenId)
        assertEquals(certificate, store.certificate())
        store.deleteCertificate()
        assertEquals(null, SignatureStore(folder).certificate())
        assertFalse(store.certificateFile.exists())
    }
}
