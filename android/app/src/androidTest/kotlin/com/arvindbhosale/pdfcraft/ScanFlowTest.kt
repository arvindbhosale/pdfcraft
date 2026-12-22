package com.arvindbhosale.pdfcraft

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.arvindbhosale.pdfcraft.core.CoreException
import com.arvindbhosale.pdfcraft.core.ImageFormat
import com.arvindbhosale.pdfcraft.core.PaperSize
import com.arvindbhosale.pdfcraft.core.PdfCore
import com.arvindbhosale.pdfcraft.core.ScanFilter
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
        val target = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir") ?: return
        File(target).mkdirs()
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

    @Test
    fun aScanIsFilteredSavedAndListed() {
        rule.onNodeWithText("Scan").assertExists()
        screenshot("1-home-empty")
        val model = ViewModelProvider(rule.activity)[AppModel::class.java]
        val pictures = listOf(photo("a.jpg", 1500, 2000), photo("b.jpg", 1500, 2000))
        rule.runOnUiThread { model.addPages(pictures.map(Uri::fromFile)) }
        rule.waitUntilExactlyOneExists(hasContentDescription("Page 1 of 2"), WAIT)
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
        rule.waitUntilExactlyOneExists(hasContentDescription("Page 1"), WAIT)
        screenshot("4-viewer")

        rule.onNodeWithContentDescription("Share").performClick()
        rule.onNodeWithText("JPEG pictures").performClick()
        rule.onNodeWithText("Page 1 only").assertExists()
        screenshot("5-share")
        rule.onNodeWithText("Cancel").performClick()

        rule.onNodeWithContentDescription("Back").performClick()
        rule.waitUntilExactlyOneExists(hasText("Test scan"), WAIT)
        rule.onNodeWithText("2 pages", substring = true).assertExists()
        Thread.sleep(2_000)
        screenshot("6-home")
        rule.onNodeWithContentDescription("Google backup").performClick()
        rule.onNodeWithText("Sign in with Google").assertExists()
        screenshot("7-backup")
    }

    private companion object {
        const val WAIT = 30_000L
    }
}
