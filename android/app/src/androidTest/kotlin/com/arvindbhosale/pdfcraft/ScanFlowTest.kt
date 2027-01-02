package com.arvindbhosale.pdfcraft

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipe
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.arvindbhosale.pdfcraft.core.CompressQuality
import com.arvindbhosale.pdfcraft.core.CoreException
import com.arvindbhosale.pdfcraft.core.DigitalSignature
import com.arvindbhosale.pdfcraft.core.ImageFormat
import com.arvindbhosale.pdfcraft.core.PaperSize
import com.arvindbhosale.pdfcraft.core.PdfCore
import com.arvindbhosale.pdfcraft.core.ScanFilter
import com.arvindbhosale.pdfcraft.data.Drawing
import com.arvindbhosale.pdfcraft.data.InkPoint
import com.arvindbhosale.pdfcraft.data.Place
import com.arvindbhosale.pdfcraft.data.Signature
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * The app on a real Android system: the PDF core runs from the installed APK, and a scan goes
 * from pictures to a shared file. Google's scanner screen itself needs a camera and is left out;
 * the pictures enter where it hands them over.
 */
@OptIn(ExperimentalTestApi::class)
class ScanFlowTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val folder = File(context.cacheDir, "test")

    @Before
    fun clean() {
        folder.deleteRecursively()
        folder.mkdirs()
    }

    /** A photographed page: grey paper darkening to one side, dark lines, a red stamp. */
    private fun photo(name: String, width: Int, height: Int): File {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        for (x in 0 until width) {
            val light = 215 - 90 * x / width
            paint.color = Color.rgb(light, light - 6, light - 25)
            canvas.drawRect(x.toFloat(), 0f, x + 1f, height.toFloat(), paint)
        }
        paint.color = Color.rgb(45, 45, 60)
        paint.textSize = width / 18f
        repeat(12) { canvas.drawText("Line ${it + 1} of a page to scan", width * 0.1f, height * (0.1f + it * 0.055f), paint) }
        paint.color = Color.rgb(170, 60, 55)
        canvas.drawCircle(width * 0.7f, height * 0.85f, width * 0.09f, paint)
        return File(folder, name).also { file -> file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) } }
    }

    private fun screenshot(name: String) {
        rule.waitForIdle()
        // Asked of Android, which creates it: on Android 8 the app can't make this folder itself.
        val target = File(context.externalMediaDirs.first(), "shots").apply { mkdirs() }
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: rule.onRoot().captureToImage().asAndroidBitmap()
        File(target, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun theCoreMakesFiltersAndExportsPages() = runBlocking {
        val core = PdfCore(File(context.applicationInfo.nativeLibraryDir, "libpdfcraft_mobile.so"))
        val pictures = ScanFilter.entries.map { filter ->
            File(folder, "${filter.argument}.${filter.extension}").also { core.filter(photo("page.jpg", 900, 1200), it, filter, 0) }
        }
        val pdf = File(folder, "all.pdf")
        core.createPdf(pictures, pdf, PaperSize.A4)
        assertEquals(ScanFilter.entries.size, core.info(pdf).pages.size)
        for (format in ImageFormat.entries) {
            val pages = core.exportPages(pdf, 1..2, format, folder, "Out")
            assertEquals(listOf("Out - page 2.${format.extension}", "Out - page 3.${format.extension}"), pages.map { it.name })
            assertTrue(pages.all { android.graphics.BitmapFactory.decodeFile(it.path) != null })
        }
        val junk = File(folder, "junk.pdf").apply { writeText("no") }
        val failure = assertThrows(CoreException::class.java) { runBlocking { core.info(junk) } }
        assertEquals("not-a-pdf", failure.code)
    }

    /** The cryptography is built for each processor type, so it is tried on the device itself. */
    @Test
    fun aCertificateMadeOnThePhoneSigns() = runBlocking {
        val core = PdfCore(File(context.applicationInfo.nativeLibraryDir, "libpdfcraft_mobile.so"))
        val (plain, signed, id) = listOf("plain.pdf", "signed.pdf", "me.p12").map { File(folder, it) }
        core.createPdf(listOf(photo("page.jpg", 900, 1200)), plain, PaperSize.A4)
        assertEquals("Asha Rao", core.createCertificate("Asha Rao", "long enough", id).name)
        core.sign(plain, signed, 0, Place(0.5f, 0.8f, 0.4f, 0.1f), Signature("drawn", SIGNATURE, null, SIGNATURE.ratio, null), certificate = id, certificatePassword = "long enough")
        assertEquals(listOf(DigitalSignature("Asha Rao", true)), core.info(signed).signatures)
    }

    @Test
    fun aScanIsFilteredSavedAndListed() {
        rule.onNodeWithContentDescription("Scan").assertExists()
        screenshot("1-home-empty")
        val model = ViewModelProvider(rule.activity)[AppModel::class.java]
        val pictures = listOf(photo("a.jpg", 1500, 2000), photo("b.jpg", 1500, 2000))
        rule.runOnUiThread { model.addPages(pictures.map(Uri::fromFile)) }
        rule.waitUntilExactlyOneExists(hasContentDescription("Page 1 of 2"), WAIT)
        // The opening look, and then others.
        assertTrue(model.scan.all { it.filter == ScanFilter.Clean })
        rule.onNodeWithText("Vivid").performClick()
        rule.waitUntil(WAIT) { model.scan.first().filter == ScanFilter.Vivid }
        rule.waitForIdle()
        Thread.sleep(3_000)
        screenshot("2-scan-vivid")
        rule.onNodeWithText("Clean").performClick()
        Thread.sleep(3_000)
        screenshot("3-scan-clean")

        rule.onNodeWithText("Save as PDF").performClick()
        rule.onNodeWithText("Name").performTextReplacement("Test scan")
        rule.onNodeWithText("Save").performClick()
        // The scan has a "Page 1" too, so wait for a button only the viewer has.
        rule.waitUntilExactlyOneExists(hasContentDescription("Sign") and isEnabled(), WAIT)
        rule.waitUntilExactlyOneExists(hasContentDescription("Page 1"), WAIT)
        screenshot("4-viewer")

        // Signing makes a new document and shows it.
        val open = model.screen
        rule.runOnUiThread { model.addSignature(SIGNATURE) }
        rule.onNodeWithContentDescription("Sign").performClick()
        rule.onNodeWithText("Digital signature").performClick()
        rule.onNodeWithText("Create certificate").assertExists()
        screenshot("4a-sign-digital")
        rule.onNodeWithText("Signature").performClick()
        Thread.sleep(2_000)
        screenshot("4b-sign-drawn")
        rule.onNodeWithText("Save").performClick()
        rule.waitUntil(WAIT) { model.screen is Screen.Viewer && model.screen != open }
        rule.waitUntilExactlyOneExists(hasText("Test scan (signed)"), WAIT)
        rule.waitUntilExactlyOneExists(hasContentDescription("Page 1"), WAIT)
        screenshot("4c-signed")

        rule.onNodeWithContentDescription("Share").performClick()
        rule.onNodeWithText("JPEG pictures").performClick()
        rule.onNodeWithText("Page 1 only").assertExists()
        screenshot("5-share")
        rule.onNodeWithText("Cancel").performClick()

        rule.onNodeWithContentDescription("Back").performClick()
        rule.waitUntilExactlyOneExists(hasText("Test scan"), WAIT)
        rule.onNodeWithText("Test scan (signed)").assertExists()
        Thread.sleep(2_000)
        screenshot("6-home")
        rule.onNodeWithContentDescription("Google backup").performClick()
        rule.onNodeWithText("Sign in with Google").assertExists()
        screenshot("7-backup")
    }

    /** Import, file and rearrange documents, with the tools working on the installed core. */
    @Test
    fun importedDocumentsAreFiledAndPutThroughTheTools() {
        val model = ViewModelProvider(rule.activity)[AppModel::class.java]
        val core = PdfCore(File(context.applicationInfo.nativeLibraryDir, "libpdfcraft_mobile.so"))
        val pdfs = listOf("Timetable" to 3, "Syllabus" to 2).map { (name, pages) ->
            File(folder, "$name.pdf").also { runBlocking { core.createPdf(List(pages) { photo("page.jpg", 900, 1200) }, it, PaperSize.A4) } }
        }
        fun named(name: String) = model.documents.orEmpty().firstOrNull { it.name == name }
        fun await(name: String) = rule.waitUntil(WAIT) { named(name) != null && !model.busy }
        rule.runOnUiThread { model.importFiles(pdfs.map(Uri::fromFile)) }
        await("Timetable")

        rule.onNodeWithContentDescription("More for Timetable").performClick()
        rule.onNodeWithText("Move to folder").performClick()
        rule.onNodeWithText("New folder").performTextReplacement("College")
        rule.onNodeWithContentDescription("Add").performClick()
        rule.waitUntil(WAIT) { named("Timetable")?.folder == "College" }
        rule.onNodeWithText("College").performClick()
        rule.waitUntilExactlyOneExists(hasText("Timetable"), WAIT)
        rule.onNodeWithText("Syllabus").assertDoesNotExist()
        screenshot("8-folder")
        rule.onNodeWithContentDescription("Back").performClick()
        Thread.sleep(2_000)
        screenshot("9-library")

        rule.onNodeWithText("Tools").performClick()
        screenshot("10-tools")
        rule.onNodeWithText("Arrange pages").performClick()
        rule.onNodeWithText("Timetable").performClick()
        rule.waitUntilExactlyOneExists(hasContentDescription("Page 3"), WAIT)
        rule.onNodeWithContentDescription("Page 1").performClick()
        rule.onNodeWithContentDescription("Remove page").performClick()
        rule.onNodeWithContentDescription("Page 2").performClick()
        rule.onNodeWithContentDescription("Turn page").performClick()
        Thread.sleep(2_000)
        screenshot("11-pages")
        rule.onNodeWithText("Save").performClick()
        await("Timetable (arranged)")
        assertEquals(2 to "College", named("Timetable (arranged)")!!.let { it.pages to it.folder })

        rule.runOnUiThread { model.merge(listOf(named("Timetable")!!, named("Syllabus")!!), "Merged") }
        await("Merged")
        assertEquals(5, named("Merged")!!.pages)
        rule.runOnUiThread { model.protect((model.screen as Screen.Viewer).document, "secret") }
        await("Merged (locked)")
        rule.waitUntil(WAIT) { (model.screen as? Screen.Viewer)?.document?.info?.encrypted == true }
        rule.runOnUiThread { model.compress((model.screen as Screen.Viewer).document, CompressQuality.Smallest) }
        rule.waitUntil(WAIT) { model.message != null && !model.busy }
        screenshot("12-smaller")
        rule.onNodeWithText("OK").performClick()

        val ids = model.documents.orEmpty().map { it.id }
        rule.runOnUiThread {
            model.goHome()
            model.trash(ids)
        }
        rule.waitUntil(WAIT) { model.documents.orEmpty().all { it.trashedAt != null } }
        rule.runOnUiThread { model.delete(ids) }
        rule.waitUntil(WAIT) { model.documents.orEmpty().isEmpty() }
    }

    /** From the Tools tab: a signature is typed, drawn, and taken from a photo of paper, which then signs the page. */
    @Test
    fun aSignatureIsImportedAndPutOnAPage() {
        val model = ViewModelProvider(rule.activity)[AppModel::class.java]
        val core = PdfCore(File(context.applicationInfo.nativeLibraryDir, "libpdfcraft_mobile.so"))
        val form = File(folder, "Form.pdf").also { runBlocking { core.createPdf(listOf(photo("form.jpg", 900, 1200)), it, PaperSize.A4) } }
        rule.runOnUiThread { model.importFiles(listOf(Uri.fromFile(form))) }
        rule.waitUntil(WAIT) { (model.screen as? Screen.Viewer)?.document?.info != null && !model.busy }
        rule.runOnUiThread {
            model.goHome()
            model.signatures.all.forEach { model.removeSignature(it.id) }
        }
        rule.onNodeWithText("Tools").performClick()
        rule.onNodeWithText("Sign PDF").performClick()
        rule.onNodeWithText("Form").performClick()
        rule.waitUntilExactlyOneExists(hasText("Type") and isEnabled(), WAIT)
        screenshot("16-sign-empty")

        rule.onNodeWithText("Type").performScrollTo().performClick()
        rule.onNode(hasSetTextAction()).performTextInput("आशा Rao")
        Thread.sleep(1_000)
        screenshot("17-sign-type")
        rule.onNodeWithText("Use").performClick()
        rule.waitUntil(WAIT) { model.signatures.all.size == 1 && !model.busy }
        rule.onNodeWithText("Draw").performScrollTo().performClick()
        rule.onNodeWithContentDescription("Draw your signature here", substring = true).performTouchInput { swipe(percentOffset(0.1f, 0.6f), percentOffset(0.9f, 0.3f)) }
        rule.onNodeWithText("Use").performClick()
        rule.waitUntil(WAIT) { model.signatures.all.size == 2 && !model.busy }

        rule.runOnUiThread { model.importSignature(Uri.fromFile(signedPaper())) }
        rule.waitUntilExactlyOneExists(hasText("Use") and isEnabled(), WAIT)
        rule.waitUntilExactlyOneExists(hasContentDescription("Photo with a frame", substring = true), WAIT)
        screenshot("18-sign-import")
        // A corner follows the finger, and the signature is taken anew.
        rule.onNodeWithContentDescription("Photo with a frame", substring = true).performTouchInput { swipe(percentOffset(0.5f, 0.5f), percentOffset(0.52f, 0.52f)) }
        rule.waitUntilExactlyOneExists(hasText("Use") and isEnabled(), WAIT)
        rule.onNodeWithText("Use").performClick()
        rule.waitUntil(WAIT) { model.signatures.all.size == 3 && model.signatureImport == null && !model.busy }
        val taken = model.signatures.chosen!!
        val picture = android.graphics.BitmapFactory.decodeFile(taken.picture!!.path)
        assertEquals("the paper is gone", 0, Color.alpha(picture.getPixel(0, 0)))
        assertTrue("trimmed to the ink: ${taken.ratio}", taken.ratio > 1.5f)
        rule.onNodeWithContentDescription("Blue").performScrollTo().performClick()
        rule.waitUntil(WAIT) { model.signatures.chosen?.color != null && !model.busy }
        Thread.sleep(1_000)
        screenshot("19-sign-place")

        rule.onNodeWithText("Save").performClick()
        rule.waitUntil(WAIT) { (model.screen as? Screen.Viewer)?.document?.info != null && !model.busy }
        val signed = (model.screen as Screen.Viewer).document
        assertEquals("Form (signed)", signed.name)
        val page = android.graphics.BitmapFactory.decodeFile(runBlocking { core.renderPage(signed.file, 0, 600, folder) }.path)
        val blue = (0 until page.width * page.height).count { page.getPixel(it % page.width, it / page.width).let { c -> Color.blue(c) > Color.red(c) + 80 } }
        assertTrue("only $blue blue pixels", blue > 100)
        Thread.sleep(1_000)
        screenshot("20-signed-with-photo")
    }

    /** A signature in dark ink on a shadowed sheet. */
    private fun signedPaper(): File {
        val bitmap = Bitmap.createBitmap(1600, 1200, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        for (x in 0 until 1600) {
            val light = 225 - 70 * x / 1600
            paint.color = Color.rgb(light, light - 4, light - 18)
            canvas.drawRect(x.toFloat(), 0f, x + 1f, 1200f, paint)
        }
        paint.color = Color.rgb(35, 35, 45)
        paint.textSize = 220f
        paint.typeface = android.graphics.Typeface.create("cursive", android.graphics.Typeface.NORMAL)
        canvas.drawText("Asha Rao", 350f, 650f, paint)
        return File(folder, "paper.jpg").also { file -> file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) } }
    }

    /** Write on a scan, change what was written while zoomed in, erase, undo, and save a copy. */
    @Test
    fun aPageIsEditedAndSavedAsACopy() {
        val model = ViewModelProvider(rule.activity)[AppModel::class.java]
        val core = PdfCore(File(context.applicationInfo.nativeLibraryDir, "libpdfcraft_mobile.so"))
        val scan = File(folder, "Notice.pdf").also { runBlocking { core.createPdf(listOf(photo("notice.jpg", 900, 1200)), it, PaperSize.A4) } }
        rule.runOnUiThread { model.importFiles(listOf(Uri.fromFile(scan))) }
        rule.waitUntil(WAIT) { (model.screen as? Screen.Viewer)?.document?.info != null && !model.busy }
        rule.runOnUiThread { model.startTool(Tool.Edit, (model.screen as Screen.Viewer).document, 0) }
        val editing = (model.screen as Screen.UseTool).document.editing
        val page = rule.onNodeWithContentDescription("Page 1")
        fun settle(count: Int) = try {
            rule.waitUntil(WAIT) { editing.edits.size == count && editing.applied == editing.edits }
        } catch (e: ComposeTimeoutException) {
            // The device is gone by the time anyone reads this.
            val state = "wanted $count changes; asked for ${editing.edits}, made ${editing.applied.size}, working: ${editing.work?.isActive}, message: ${model.message?.let { context.getString(it.text, *it.details) }}, busy: ${model.busy}"
            throw AssertionError("$state, page at ${page.fetchSemanticsNode().boundsInRoot}, chosen: ${rule.onAllNodes(isSelected()).fetchSemanticsNodes().map { it.config }}", e)
        }
        rule.waitUntilExactlyOneExists(hasContentDescription("Page 1"), WAIT)
        rule.waitUntilExactlyOneExists(hasText("There is no text to change", substring = true), WAIT)

        rule.onNodeWithText("Add text").performClick()
        page.performTouchInput { click(percentOffset(0.35f, 0.5f)) }
        rule.onNode(hasSetTextAction() and hasText("Text")).performTextInput("Written here")
        rule.onNodeWithText("OK").performClick()
        settle(1)
        rule.onNodeWithText("Edit text").performClick()
        rule.waitUntilExactlyOneExists(hasContentDescription("Written here"), WAIT)
        screenshot("13-edit")
        page.performTouchInput { pinch(center - Offset(40f, 40f), center - Offset(120f, 120f), center + Offset(40f, 40f), center + Offset(120f, 120f)) }
        rule.onNodeWithContentDescription("Written here").performClick()
        rule.onNode(hasSetTextAction() and hasText("Written here")).performTextReplacement("Changed later")
        rule.onNodeWithText("OK").performClick()
        settle(2)

        rule.onNodeWithText("Erase").performClick()
        page.performTouchInput { swipe(percentOffset(0.45f, 0.45f), percentOffset(0.6f, 0.55f)) }
        settle(3)
        screenshot("14-erased")
        rule.onNodeWithContentDescription("Undo").performClick()
        settle(2)
        rule.onNodeWithText("Pen").performClick()
        page.performTouchInput { swipe(percentOffset(0.45f, 0.6f), percentOffset(0.6f, 0.62f)) }
        settle(3)
        rule.onNodeWithText("Save").performClick()
        rule.waitUntil(WAIT) { (model.screen as? Screen.Viewer)?.document?.info != null && !model.busy }
        val saved = (model.screen as Screen.Viewer).document
        assertEquals("Notice (edited)", saved.name)
        assertEquals(listOf("Changed later"), runBlocking { core.paragraphs(saved.file, 0, null) }.map { it.text })
        Thread.sleep(2_000)
        screenshot("15-edited")
    }

    private companion object {
        const val WAIT = 30_000L
        val SIGNATURE = Drawing(listOf(listOf(InkPoint(0.1f, 0.3f), InkPoint(0.3f, 0.1f), InkPoint(0.5f, 0.3f), InkPoint(0.9f, 0.1f))))
    }
}
