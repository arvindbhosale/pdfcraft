package com.arvindbhosale.pdfcraft.core

import java.io.File
import java.io.IOException
import kotlin.concurrent.thread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject

/** Why the PDF core refused, by the code it prints (`apps/pdfcraft-mobile/src/main.rs`). */
class CoreException(val code: String, message: String) : IOException(message) {
    val needsPassword get() = code == "needs-password"
    val wrongPassword get() = code == "wrong-password"
    val notPermitted get() = code == "not-permitted"
}

/** A page's size in points. */
data class PageSize(val width: Float, val height: Float) {
    /** Kept within what can be laid out: a damaged file can claim a page a point wide and a mile high. */
    val aspectRatio: Float get() = (width / height).takeIf { it.isFinite() }?.coerceIn(0.05f, 20f) ?: 0.7f
}

data class PdfInfo(val pages: List<PageSize>, val encrypted: Boolean, val mayCopy: Boolean)

enum class ImageFormat(val argument: String, val extension: String, val mimeType: String) {
    Jpeg("jpeg", "jpg", "image/jpeg"),
    Png("png", "png", "image/png"),
}

/** The looks a scan can be given; `argument` is the core's name for it. */
enum class ScanFilter(val argument: String) {
    Original("original"),
    Clean("clean"),
    Vivid("vivid"),
    Vibrant("vibrant"),
    Contrast("contrast"),
    Brighten("brighten"),
    Greyscale("greyscale"),
    BlackWhite("bw");

    /** Black and white has hard edges, which JPEG would smear. */
    val extension get() = if (this == BlackWhite) "png" else "jpg"
}

enum class PaperSize(val argument: String) { A4("a4"), Letter("letter"), Fit("fit") }

/**
 * Runs PdfCraft's PDF core, a program inside the APK, once per request. A PDF that crashes it or
 * uses up its memory costs that request, not the app.
 */
class PdfCore(private val program: File) {
    /** Each request holds whole pages in memory, so only two run at a time. */
    private val slots = Semaphore(2)

    suspend fun info(pdf: File, password: String? = null): PdfInfo {
        val result = run(listOf("info", pdf.path), password)
        val pages = result.getJSONArray("pages")
        return PdfInfo(
            pages = List(pages.length()) { i -> pages.getJSONArray(i).let { PageSize(it.getDouble(0).toFloat(), it.getDouble(1).toFloat()) } },
            encrypted = result.getBoolean("encrypted"),
            mayCopy = result.getBoolean("mayCopy"),
        )
    }

    /** Draw one page to be looked at, `width` pixels wide. */
    suspend fun renderPage(pdf: File, page: Int, width: Int, folder: File, password: String? = null): File {
        val prefix = File(folder, "w$width-").path
        return files(run(listOf("render", pdf.path, "--out", prefix, "--pages", "$page", "--width", "$width", "--quality", "88"), password)).first()
    }

    /** Write pages as pictures to give away. Refused when the document forbids copying. */
    suspend fun exportPages(pdf: File, pages: IntRange, format: ImageFormat, folder: File, name: String, password: String? = null): List<File> {
        val drawn = files(
            run(
                listOf(
                    "render", pdf.path, "--out", File(folder, "export-").path, "--pages", "${pages.first}-${pages.last}",
                    "--dpi", "200", "--format", format.argument, "--export",
                ),
                password,
            ),
        )
        return drawn.mapIndexed { i, file ->
            val target = File(folder, if (drawn.size == 1) "$name.${format.extension}" else "$name - page ${pages.first + i + 1}.${format.extension}")
            if (!file.renameTo(target)) throw IOException("could not name ${target.name}")
            target
        }
    }

    suspend fun filter(image: File, out: File, filter: ScanFilter, quarterTurns: Int) {
        run(listOf("filter", image.path, "--out", out.path, "--filter", filter.argument, "--turn", "${quarterTurns.mod(4)}"))
    }

    suspend fun createPdf(images: List<File>, out: File, paper: PaperSize) {
        run(listOf("create", "--out", out.path, "--page", paper.argument) + images.map { it.path })
    }

    private fun files(result: JSONObject): List<File> {
        val files = result.getJSONArray("files")
        return List(files.length()) { File(files.getJSONObject(it).getString("path")) }
    }

    private suspend fun run(arguments: List<String>, password: String? = null): JSONObject = slots.withPermit {
        val command = listOf(program.path) + arguments + if (password != null) listOf("--password-stdin") else emptyList()
        val process = withContext(Dispatchers.IO) { ProcessBuilder(command).start() }
        try {
            // Interruptible, so leaving a screen stops the page it was still drawing.
            runInterruptible(Dispatchers.IO) { talk(process, password) }
        } catch (e: CancellationException) {
            throw e
        } finally {
            process.destroy()
        }
    }

    private fun talk(process: Process, password: String?): JSONObject {
        var failure = ""
        // Read both at once: a full pipe on one would block the program while we wait on the other.
        val errors = thread { failure = runCatching { process.errorStream.bufferedReader().readText() }.getOrDefault("") }
        try {
            process.outputStream.use { input -> password?.let { input.write(it.toByteArray()) } }
        } catch (_: IOException) {
            // The program already ended; its exit status says why.
        }
        // Not a blocking read here: on Android only waiting for the program can be interrupted.
        var output = ""
        val results = thread { output = runCatching { process.inputStream.bufferedReader().readText() }.getOrDefault("") }
        val status = process.waitFor()
        results.join()
        errors.join()
        if (status == 0) return parse(output) ?: throw CoreException("crashed", "The PDF core gave no result.")
        val reported = parse(failure.lineSequence().lastOrNull { it.startsWith("{") }.orEmpty())
        throw CoreException(reported?.optString("error") ?: "crashed", reported?.optString("message") ?: "The PDF core stopped (status $status).")
    }

    private fun parse(text: String): JSONObject? = try {
        JSONObject(text)
    } catch (_: JSONException) {
        null
    }
}
