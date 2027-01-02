package com.arvindbhosale.pdfcraft.core

import com.arvindbhosale.pdfcraft.data.Area
import com.arvindbhosale.pdfcraft.data.Certificate
import com.arvindbhosale.pdfcraft.data.PageEdit
import com.arvindbhosale.pdfcraft.data.Paragraph
import com.arvindbhosale.pdfcraft.data.Place
import com.arvindbhosale.pdfcraft.data.PlacedPage
import com.arvindbhosale.pdfcraft.data.Signature
import com.arvindbhosale.pdfcraft.data.parts
import java.io.File
import java.io.IOException
import kotlin.concurrent.thread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Why the PDF core refused, by the code it prints (`apps/pdfcraft-mobile/src/main.rs`). */
class CoreException(val code: String, message: String) : IOException(message) {
    val needsPassword get() = code == "needs-password"
    val wrongPassword get() = code == "wrong-password"
    val wrongCertificatePassword get() = code == "wrong-id-password"
    val notPermitted get() = code == "not-permitted"
}

/** A page's size in points. */
data class PageSize(val width: Float, val height: Float) {
    /** Kept within what can be laid out: a damaged file can claim a page a point wide and a mile high. */
    val aspectRatio: Float get() = (width / height).takeIf { it.isFinite() }?.coerceIn(0.05f, 20f) ?: 0.7f
}

/** A digital signature in a document. `intact` is false when what was signed has been changed. */
data class DigitalSignature(val signer: String?, val intact: Boolean)

data class PdfInfo(val pages: List<PageSize>, val encrypted: Boolean, val mayCopy: Boolean, val signatures: List<DigitalSignature> = emptyList())

enum class ImageFormat(val argument: String, val extension: String, val mimeType: String) {
    Jpeg("jpeg", "jpg", "image/jpeg"),
    Png("png", "png", "image/png"),
}

/** The looks a scan can be given; `argument` is the core's name for it. */
enum class ScanFilter(val argument: String) {
    Original("original"),
    Clean("clean"),
    Vivid("vivid"),
    SharpBlack("sharp-black"),
    SoftTone("soft"),
    Vibrant("vibrant"),
    Contrast("contrast"),
    Brighten("brighten"),
    FaintText("faint"),
    Greyscale("greyscale"),
    ContrastBw("contrast-bw"),
    BlackWhite("bw");

    /** Black and white has hard edges, which JPEG would smear. */
    val extension get() = if (this == BlackWhite) "png" else "jpg"
}

/** What was taken from `frame` of a photo turned `turn` quarters clockwise. `picture` is null when there is no ink. */
class SignatureCut(val turn: Int, val frame: Area, val picture: File?, val ratio: Float)

enum class PaperSize(val argument: String) { A4("a4"), Letter("letter"), Fit("fit") }

/** How far pictures may be reduced; `argument` is the core's name for it. */
enum class CompressQuality(val argument: String) { Smallest("screen"), Sharp("print") }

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
        val signatures = result.getJSONArray("signatures")
        return PdfInfo(
            pages = List(pages.length()) { i -> pages.getJSONArray(i).let { PageSize(it.getDouble(0).toFloat(), it.getDouble(1).toFloat()) } },
            encrypted = result.getBoolean("encrypted"),
            mayCopy = result.getBoolean("mayCopy"),
            signatures = List(signatures.length()) { i ->
                signatures.getJSONObject(i).let { DigitalSignature(if (it.isNull("signer")) null else it.getString("signer"), it.getBoolean("intact")) }
            },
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
                    "--dpi", "300", "--quality", "93", "--format", format.argument, "--export",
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

    /** `preview` keeps black and white at the picture's size, smoothed as a screen would show it. */
    suspend fun filter(image: File, out: File, filter: ScanFilter, quarterTurns: Int, preview: Boolean = false) {
        val arguments = listOf("filter", image.path, "--out", out.path, "--filter", filter.argument, "--turn", "${quarterTurns.mod(4)}")
        run(if (preview) arguments + "--preview" else arguments)
    }

    suspend fun createPdf(images: List<File>, out: File, paper: PaperSize) {
        run(listOf("create", "--out", out.path, "--page", paper.argument) + images.map { it.path })
    }

    /**
     * Write a signed copy of `pdf`: a digital signature with `certificate`, or without one the
     * signature alone on the page. In a digital signature a drawing has to be black.
     */
    suspend fun sign(
        pdf: File, out: File, page: Int, place: Place, signature: Signature?, password: String? = null, certificate: File? = null, certificatePassword: String? = null,
    ) {
        val request = JSONObject()
            .put("page", page)
            .put("place", JSONArray(listOf(place.left, place.top, place.width, place.height).map { it.toDouble() }))
            .putOpt("strokes", signature?.drawing?.toJson())
            .putOpt("color", signature?.color?.let(::parts))
            .putOpt("password", password)
            .putOpt("idPassword", certificatePassword)
        val files = listOf("--id" to certificate, "--image" to signature?.picture).flatMap { (name, file) -> if (file == null) emptyList() else listOf(name, file.path) }
        request(listOf("sign", pdf.path, "--out", out.path) + files, request)
    }

    /**
     * Take the signature out of `photo`, leaving the paper, into the PNG `out`. Without a `frame`
     * the signature is looked for, and turned upright. `strength` is how faint ink may be, 0 to 100;
     * `keep` leaves what is in the frame as it is.
     */
    suspend fun cutSignature(photo: File, out: File, turn: Int = 0, frame: Area? = null, strength: Int = 50, keep: Boolean = false): SignatureCut {
        val request = JSONObject().put("turn", turn).putOpt("frame", frame?.toJson()).put("sensitivity", strength).put("keep", keep)
        val result = request(listOf("signature", photo.path, "--out", out.path), request)
        val edges = result.getJSONArray("frame").let { f -> List(4) { f.getDouble(it).toFloat() } }
        val found = result.has("path")
        return SignatureCut(
            result.getInt("turn"), Area(edges[0], edges[1], edges[2], edges[3]), if (found) out else null, if (found) result.getInt("width").toFloat() / result.getInt("height") else 1f,
        )
    }

    /** Make the person's own certificate, with its key, in a file only `password` opens. */
    suspend fun createCertificate(name: String, password: String, out: File): Certificate =
        certificate(request(listOf("new-id", "--out", out.path), JSONObject().put("name", name).put("idPassword", password)))

    /** Whose certificate `file` holds. Fails when `password` doesn't open it. */
    suspend fun readCertificate(file: File, password: String): Certificate =
        certificate(request(listOf("show-id", file.path), JSONObject().put("idPassword", password)))

    /** The files' pages in one new document; `names` become its bookmarks. */
    suspend fun merge(pdfs: List<File>, names: List<String>, out: File) {
        request(listOf("merge", "--out", out.path) + pdfs.map { it.path }, JSONObject().put("names", JSONArray(names)))
    }

    /** A new document in `folder` for each part. */
    suspend fun split(pdf: File, parts: List<IntRange>, folder: File, password: String?): List<File> = files(
        request(
            listOf("split", pdf.path, "--out", File(folder, "part-").path),
            JSONObject().put("parts", JSONArray(parts.map { JSONArray(listOf(it.first, it.last)) })).putOpt("password", password),
        ),
    )

    /** A copy with these pages, in this order. It keeps the document's password. */
    suspend fun arrange(pdf: File, pages: List<PlacedPage>, out: File, password: String?) {
        val order = JSONArray(pages.map { JSONArray(listOf(it.page, it.quarterTurns)) })
        request(listOf("pages", pdf.path, "--out", out.path), JSONObject().put("pages", order).putOpt("password", password))
    }

    /** A smaller copy; fails with `not-smaller` when there is nothing to gain. It keeps the document's password. */
    suspend fun compress(pdf: File, quality: CompressQuality, out: File, password: String?) {
        request(listOf("compress", pdf.path, "--out", out.path, "--quality", quality.argument), JSONObject().putOpt("password", password))
    }

    suspend fun protect(pdf: File, newPassword: String, out: File, password: String?) {
        request(listOf("protect", pdf.path, "--out", out.path), JSONObject().put("newPassword", newPassword).putOpt("password", password))
    }

    suspend fun unprotect(pdf: File, out: File, password: String?) {
        request(listOf("unprotect", pdf.path, "--out", out.path), JSONObject().putOpt("password", password))
    }

    /** A copy with these changes made, in order. It keeps the document's password. */
    suspend fun edit(pdf: File, edits: List<PageEdit>, out: File, password: String?) {
        request(listOf("edit", pdf.path, "--out", out.path), JSONObject().put("changes", JSONArray(edits.map { it.toJson() })).putOpt("password", password))
    }

    /** The text on `page` that can be changed. */
    suspend fun paragraphs(pdf: File, page: Int, password: String?): List<Paragraph> {
        val found = request(listOf("text", pdf.path, "--page", "$page"), JSONObject().putOpt("password", password)).getJSONArray("paragraphs")
        return List(found.length()) { Paragraph.fromJson(found.getJSONObject(it)) }
    }

    private fun certificate(result: JSONObject) = Certificate(result.getString("name"), result.getLong("expires"))

    private fun files(result: JSONObject): List<File> {
        val files = result.getJSONArray("files")
        return List(files.length()) { File(files.getJSONObject(it).getString("path")) }
    }

    private suspend fun run(arguments: List<String>, password: String? = null): JSONObject =
        start(arguments + if (password != null) listOf("--password-stdin") else emptyList(), password)

    private suspend fun request(arguments: List<String>, request: JSONObject): JSONObject = start(arguments, request.toString())

    /** `input` goes through a pipe: a command line, where passwords would show, can be read by others. */
    private suspend fun start(arguments: List<String>, input: String?): JSONObject = slots.withPermit {
        val command = listOf(program.path) + arguments
        val process = withContext(Dispatchers.IO) { ProcessBuilder(command).start() }
        try {
            // Interruptible, so leaving a screen stops the page it was still drawing.
            runInterruptible(Dispatchers.IO) { talk(process, input) }
        } catch (e: CancellationException) {
            throw e
        } finally {
            process.destroy()
        }
    }

    private fun talk(process: Process, input: String?): JSONObject {
        var failure = ""
        // Read both at once: a full pipe on one would block the program while we wait on the other.
        val errors = thread { failure = runCatching { process.errorStream.bufferedReader().readText() }.getOrDefault("") }
        try {
            process.outputStream.use { pipe -> input?.let { pipe.write(it.toByteArray()) } }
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
