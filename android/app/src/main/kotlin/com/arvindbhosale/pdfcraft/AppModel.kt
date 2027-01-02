package com.arvindbhosale.pdfcraft

import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.Uri
import android.provider.OpenableColumns
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.arvindbhosale.pdfcraft.backup.Authorization
import com.arvindbhosale.pdfcraft.backup.BackupPlan
import com.arvindbhosale.pdfcraft.backup.DriveClient
import com.arvindbhosale.pdfcraft.backup.DriveException
import com.arvindbhosale.pdfcraft.backup.GoogleAccount
import com.arvindbhosale.pdfcraft.core.CompressQuality
import com.arvindbhosale.pdfcraft.core.CoreException
import com.arvindbhosale.pdfcraft.core.ImageFormat
import com.arvindbhosale.pdfcraft.core.PaperSize
import com.arvindbhosale.pdfcraft.core.PdfCore
import com.arvindbhosale.pdfcraft.core.PdfInfo
import com.arvindbhosale.pdfcraft.core.QrCode
import com.arvindbhosale.pdfcraft.core.ScanFilter
import com.arvindbhosale.pdfcraft.core.SignatureCut
import com.arvindbhosale.pdfcraft.data.Area
import com.arvindbhosale.pdfcraft.data.BackupState
import com.arvindbhosale.pdfcraft.data.Certificate
import com.arvindbhosale.pdfcraft.data.Document
import com.arvindbhosale.pdfcraft.data.Drawing
import com.arvindbhosale.pdfcraft.data.Library
import com.arvindbhosale.pdfcraft.data.PageEdit
import com.arvindbhosale.pdfcraft.data.Paragraph
import com.arvindbhosale.pdfcraft.data.Place
import com.arvindbhosale.pdfcraft.data.PlacedPage
import com.arvindbhosale.pdfcraft.data.ScanDraft
import com.arvindbhosale.pdfcraft.data.ScanPage
import com.arvindbhosale.pdfcraft.data.Shelf
import com.arvindbhosale.pdfcraft.data.Signature
import com.arvindbhosale.pdfcraft.data.SignatureStore
import com.arvindbhosale.pdfcraft.data.Signatures
import com.arvindbhosale.pdfcraft.data.SortOrder
import com.arvindbhosale.pdfcraft.ui.fileSize
import com.arvindbhosale.pdfcraft.update.Release
import com.arvindbhosale.pdfcraft.update.UpdateState
import com.arvindbhosale.pdfcraft.update.Updates
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Text for the person, resolved where it is shown. */
class Message(@param:StringRes val text: Int, vararg val details: String)

/** What the app can do with a PDF, besides showing and sharing it. */
enum class Tool { Sign, Edit, Merge, Split, Pages, Compress, Protect, Unprotect }

/** A PDF on screen. `library` is null for a file another app sent, until it is added. */
class OpenDocument(val file: File, val name: String, val library: Document?, val cache: File) {
    var info by mutableStateOf<PdfInfo?>(null)
    var password: String? = null
    var asksPassword by mutableStateOf(false)
    var passwordWrong by mutableStateOf(false)
    var editing by mutableStateOf(Editing())
}

/** Changes to a document's pages, not saved yet. */
class Editing {
    /** All that were asked for, in order. */
    var edits by mutableStateOf<List<PageEdit>>(emptyList())

    /** Those made in `result`, which is null while there are none. */
    var applied by mutableStateOf<List<PageEdit>>(emptyList())

    /** The latest copies, oldest first, each with the changes in it: the next change is added to one, and undo returns to one. */
    val copies = mutableListOf<Pair<List<PageEdit>, File>>()
    val result get() = copies.lastOrNull { it.first == applied }?.second
    var work: Job? = null
}

sealed interface Screen {
    data object Home : Screen
    data object Scan : Screen
    data object Backup : Screen
    data class Viewer(val document: OpenDocument) : Screen

    /** Choosing the document for a tool, or the documents to merge. */
    data class Choose(val tool: Tool) : Screen

    /** `fromViewer`: going back shows the document again. */
    data class UseTool(val tool: Tool, val document: OpenDocument, val fromViewer: Boolean, val page: Int = 0) : Screen
    data object CreateQr : Screen
}

/** A photo a signature is being taken from, in a folder of its own. */
class SignatureImport(val photo: File) {
    val folder: File get() = photo.parentFile!!
}

/** Something ready to go to another app. */
data class Outgoing(val files: List<File>, val mimeType: String)

class AppModel(app: Application) : AndroidViewModel(app) {
    private val context: Context get() = getApplication()
    private val core = PdfCore(File(app.applicationInfo.nativeLibraryDir, "libpdfcraft_mobile.so"))
    private val library = Library(File(app.filesDir, "documents"))
    private val draft = ScanDraft(File(app.filesDir, "scan"))
    private val signatureStore = SignatureStore(File(app.filesDir, "signature"))
    private val thumbnails = File(app.cacheDir, "thumbnails")
    private val looks = File(app.cacheDir, "looks")
    private val shared = File(app.cacheDir, "shared")
    private val opened = File(app.cacheDir, "opened")
    private val updates = Updates(File(app.cacheDir, "update"))
    private val settings = app.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** Everything in the library, the trash too. Null until it is read. */
    var documents by mutableStateOf<List<Document>?>(null)
        private set
    var folders by mutableStateOf<List<String>>(emptyList())
        private set
    var shelf by mutableStateOf(Shelf())
    var toolsTab by mutableStateOf(false)
    var sort by mutableStateOf(SortOrder.entries.firstOrNull { it.name == settings.getString(SORT, null) } ?: SortOrder.Newest)
        private set
    var grid by mutableStateOf(settings.getBoolean(GRID, false))
        private set

    /** The documents known to be in Google Drive; empty without a Google account. */
    var backedUp by mutableStateOf<Set<String>>(settings.getStringSet(BACKED_UP, null).orEmpty().toSet())
        private set
    var update by mutableStateOf<UpdateState?>(null)
        private set

    /** The text of a QR code just read. */
    var scannedCode by mutableStateOf<String?>(null)
    var screen by mutableStateOf<Screen>(Screen.Home)
        private set
    val scan = mutableStateListOf<ScanPage>()
    var signatures by mutableStateOf(Signatures())
        private set
    private val signatureLock = Mutex()
    var signatureImport by mutableStateOf<SignatureImport?>(null)
        private set
    var certificate by mutableStateOf<Certificate?>(null)
        private set
    private var tasks by mutableIntStateOf(0)
    val busy get() = tasks > 0
    var message by mutableStateOf<Message?>(null)
    var outgoing by mutableStateOf<Outgoing?>(null)
    var backup by mutableStateOf(BackupState(settings.getString(EMAIL, null), settings.getBoolean(AUTOMATIC, true)))
        private set

    /** Google's consent screen, waiting for the activity to show it. */
    var consent by mutableStateOf<Authorization.AskPerson?>(null)
    private var afterConsent: BackupTask? = null
    private val backupLock = Mutex()

    /** Everything else waits for this: it empties folders the rest of the app writes to. */
    private val setup = viewModelScope.launch {
        val pages = withContext(Dispatchers.IO) {
            // Files made for one use; a stopped app can't clean up after itself.
            listOf(opened, looks).forEach { it.deleteRecursively() }
            val old = System.currentTimeMillis() - SHARED_FOR
            listOf(shared, File(app.cacheDir, "camera")).flatMap { it.listFiles().orEmpty().asList() }.filter { it.lastModified() < old }.forEach { it.deleteRecursively() }
            library.deleteTrashedBefore(System.currentTimeMillis() - TRASHED_FOR).forEach { File(thumbnails, it).deleteRecursively() }
            draft.load()
        }
        scan += pages
        signatures = withContext(Dispatchers.IO) { signatureStore.signatures() }
        certificate = withContext(Dispatchers.IO) { signatureStore.certificate() }
        if (pages.isNotEmpty()) screen = Screen.Scan
        refresh()
    }

    private suspend fun refresh() {
        val (all, names) = withContext(Dispatchers.IO) { library.list().let { it to library.folders(it) } }
        documents = all
        folders = names
        // The folder or tag on screen can have gone.
        if (shelf.folder != null && shelf.folder !in names || shelf.tag != null && all.none { shelf.tag in it.tags }) shelf = Shelf()
    }

    /** Run `work` with the busy sign up, turning what goes wrong into a message. */
    private fun task(work: suspend () -> Unit): Job = viewModelScope.launch {
        tasks++
        try {
            setup.join()
            work()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            message = explain(e)
        } finally {
            tasks--
        }
    }

    private fun explain(e: Exception): Message = when {
        e is CoreException && e.code == "not-a-pdf" -> Message(R.string.error_not_pdf)
        e is CoreException && e.code == "not-an-image" -> Message(R.string.error_not_image)
        e is CoreException && e.notPermitted -> Message(R.string.copying_not_allowed)
        e is CoreException && e.wrongCertificatePassword -> Message(R.string.error_certificate_password)
        e is CoreException && e.code == "not-an-id" -> Message(R.string.error_not_certificate)
        e is CoreException && e.code == "id-expired" -> Message(R.string.error_certificate_expired)
        e is CoreException && e.code == "signing-not-allowed" -> Message(R.string.error_signing_not_allowed)
        e is CoreException && e.code == "change-not-allowed" -> Message(R.string.error_change_not_allowed)
        e is CoreException && e.code == "signed" -> Message(R.string.error_signed)
        e is CoreException && e.code == "no-letter" -> Message(R.string.error_no_letter, e.message.orEmpty())
        e is CoreException && e.code == "marked" -> Message(R.string.error_marked)
        e is CoreException && e.code == "whole-picture" -> Message(R.string.error_whole_picture)
        e is CoreException && e.code == "not-smaller" -> Message(R.string.error_not_smaller)
        e is CoreException && e.code == "merge-protected" -> Message(R.string.error_merge_protected, e.message.orEmpty())
        e is CoreException && e.code == "merge-not-allowed" -> Message(R.string.error_merge_not_allowed, e.message.orEmpty())
        e is CoreException && e.code == "merge-unreadable" -> Message(R.string.error_merge_unreadable, e.message.orEmpty())
        else -> Message(R.string.error_generic, e.localizedMessage ?: e.javaClass.simpleName)
    }

    // ── Library ─────────────────────────────────────────────────────────────────────────────

    fun openDocument(document: Document, password: String? = null) =
        show(OpenDocument(document.file, document.name, document, File(opened, UUID.randomUUID().toString())).also { it.password = password })

    /** PDFs and pictures chosen on the phone: PDFs go into the library, pictures into a scan. */
    fun importFiles(uris: List<Uri>) = task {
        val (pictures, pdfs) = withContext(Dispatchers.IO) { uris.partition { context.contentResolver.getType(it)?.startsWith("image/") == true } }
        val folder = shelf.folder
        val added = mutableListOf<Document>()
        var failed: Exception? = null
        var failures = 0
        for (uri in pdfs) {
            try {
                added += importPdf(uri, folder)
            } catch (e: IOException) {
                // One unreadable file doesn't stop the others.
                failed = e
                failures++
            }
        }
        if (added.isNotEmpty()) {
            refresh()
            backUpIfAutomatic()
        }
        when {
            pictures.isNotEmpty() -> addPages(pictures)
            uris.size == 1 && added.isNotEmpty() -> openDocument(added.single())
        }
        failed?.let { message = if (uris.size == 1) explain(it) else Message(R.string.import_failed, "$failures", "${pdfs.size}") }
    }

    private suspend fun importPdf(uri: Uri, folder: String?): Document {
        val (file, name) = receive(uri)
        try {
            val pages = try {
                core.info(file).pages.size
            } catch (e: CoreException) {
                if (!e.needsPassword) throw e
                0
            }
            return withContext(Dispatchers.IO) { library.add(file, name, pages, inFolder = folder) }
        } finally {
            withContext(Dispatchers.IO + NonCancellable) { file.delete() }
        }
    }

    /** A PDF another app sent is only shown; adding it to the library is the person's choice. */
    fun viewPdf(uri: Uri) = task {
        val (file, name) = receive(uri)
        show(OpenDocument(file, name, null, File(opened, UUID.randomUUID().toString())))
    }

    fun addToLibrary(document: OpenDocument) = task {
        val copy = withContext(Dispatchers.IO) { document.file.copyTo(File(opened, "${UUID.randomUUID()}.pdf")) }
        val added = withContext(Dispatchers.IO) { library.add(copy, document.name, if (document.password == null) document.info?.pages?.size ?: 0 else 0) }
        refresh()
        openDocument(added)
        backUpIfAutomatic()
    }

    private suspend fun receive(uri: Uri): Pair<File, String> = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        opened.mkdirs()
        val file = File(opened, "${UUID.randomUUID()}.pdf")
        val input = resolver.openInputStream(uri) ?: throw IOException("the file can't be opened")
        input.use { from -> file.outputStream().use { from.copyTo(it) } }
        // Not every app gives a name; the end of the address is then the best there is.
        file to Library.cleanName(name ?: uri.lastPathSegment?.substringAfterLast('/').orEmpty())
    }

    /** Change how documents are filed, show it, and let the backup follow. */
    private fun organise(change: () -> Unit) = task {
        withContext(Dispatchers.IO) { change() }
        refresh()
        backUpIfAutomatic()
    }

    fun rename(document: Document, name: String) = organise { library.rename(document.id, name) }

    fun setFavourite(ids: Collection<String>, favourite: Boolean) = organise { library.setFavourite(ids, favourite) }

    fun changeTags(ids: Collection<String>, add: Collection<String>, remove: Collection<String>) = organise { library.changeTags(ids, add, remove) }

    /** `to` is null to take the tag off every document. */
    fun renameTag(tag: String, to: String?) {
        if (shelf.tag == tag) shelf = shelf.copy(tag = to?.let(Library::cleanLabel))
        organise { library.renameTag(tag, to) }
    }

    fun move(ids: Collection<String>, folder: String?) = organise { library.move(ids, folder) }

    fun addFolder(name: String) = organise { library.addFolder(name) }

    /** `to` is null to remove the folder and keep its documents. */
    fun renameFolder(name: String, to: String?) {
        if (shelf.folder == name) shelf = Shelf(folder = to?.let(Library::cleanLabel))
        organise { library.renameFolder(name, to) }
    }

    fun trash(ids: Collection<String>) = organise { library.trash(ids) }

    fun putBack(ids: Collection<String>) = organise { library.putBack(ids) }

    fun delete(ids: Collection<String>) = organise {
        library.delete(ids)
        ids.forEach { File(thumbnails, it).deleteRecursively() }
    }

    fun arrange(sort: SortOrder, grid: Boolean) {
        this.sort = sort
        this.grid = grid
        settings.edit {
            putString(SORT, sort.name)
            putBoolean(GRID, grid)
        }
    }

    /** The first page, small, or null when it can't be drawn (a protected or damaged document). */
    suspend fun thumbnail(document: Document): File? = withContext(Dispatchers.IO) {
        val folder = File(thumbnails, document.id)
        folder.listFiles()?.firstOrNull() ?: try {
            folder.mkdirs()
            core.renderPage(document.file, 0, THUMBNAIL_WIDTH, folder)
        } catch (_: IOException) {
            null
        }
    }

    // ── Viewer ──────────────────────────────────────────────────────────────────────────────

    private fun show(document: OpenDocument) {
        leaveViewer()
        screen = Screen.Viewer(document)
        load(document)
    }

    fun submitPassword(document: OpenDocument, password: String) {
        document.password = password
        load(document)
    }

    private fun load(document: OpenDocument) = task {
        try {
            document.info = core.info(document.file, document.password)
            document.asksPassword = false
        } catch (e: CoreException) {
            if (!e.needsPassword && !e.wrongPassword) {
                goHome()
                throw e
            }
            document.asksPassword = true
            document.passwordWrong = e.wrongPassword
        }
    }

    suspend fun page(document: OpenDocument, page: Int, width: Int): File? = try {
        withContext(Dispatchers.IO) { document.cache.mkdirs() }
        val drawn = File(document.cache, "w$width-$page.jpg")
        if (drawn.isFile) drawn else core.renderPage(document.file, page, width, document.cache, document.password)
    } catch (_: IOException) {
        null
    }

    /** Page pictures of a protected document must not outlive the screen that showed them. */
    private fun leaveViewer() {
        val document = when (val left = screen) {
            is Screen.Viewer -> left.document
            is Screen.UseTool -> left.document
            else -> return
        }
        viewModelScope.launch(Dispatchers.IO) {
            document.cache.deleteRecursively()
            if (document.library == null) document.file.delete()
        }
    }

    fun goHome() {
        leaveViewer()
        screen = Screen.Home
    }

    // ── Tools ───────────────────────────────────────────────────────────────────────────────

    fun chooseFor(tool: Tool) {
        screen = Screen.Choose(tool)
    }

    fun startTool(tool: Tool, document: Document) = OpenDocument(document.file, document.name, document, File(opened, UUID.randomUUID().toString())).let {
        leaveViewer()
        screen = Screen.UseTool(tool, it, fromViewer = false)
        load(it)
    }

    fun startTool(tool: Tool, document: OpenDocument, page: Int) {
        screen = Screen.UseTool(tool, document, fromViewer = true, page)
    }

    fun leaveTool(tool: Screen.UseTool) {
        tool.document.editing.work?.cancel()
        tool.document.editing = Editing()
        if (tool.fromViewer) screen = Screen.Viewer(tool.document) else goHome()
    }

    /** Make a new document with `write` and show it. `password` is what the new one opens with. */
    private suspend fun make(name: String, folder: String?, password: String?, write: suspend (File) -> Unit): Document {
        withContext(Dispatchers.IO) { opened.mkdirs() }
        val file = File(opened, "${UUID.randomUUID()}.pdf")
        try {
            write(file)
            val pages = if (password == null) core.info(file).pages.size else 0
            val made = withContext(Dispatchers.IO) { library.add(file, name, pages, inFolder = folder) }
            refresh()
            openDocument(made, password)
            backUpIfAutomatic()
            return made
        } finally {
            withContext(Dispatchers.IO + NonCancellable) { file.delete() }
        }
    }

    /** The password a changed copy still has: a document opened with one keeps it. */
    private fun keptPassword(document: OpenDocument) = document.password.takeIf { document.info?.encrypted == true }

    fun merge(documents: List<Document>, name: String) = task {
        make(name, documents.map { it.folder }.distinct().singleOrNull(), null) { out -> core.merge(documents.map { it.file }, documents.map { it.name }, out) }
    }

    fun split(document: OpenDocument, parts: List<IntRange>) = task {
        val work = File(opened, UUID.randomUUID().toString())
        try {
            withContext(Dispatchers.IO) { work.mkdirs() }
            val files = core.split(document.file, parts, work, document.password)
            withContext(Dispatchers.IO) {
                // The first part is the newest, so that the parts are listed in order.
                val now = System.currentTimeMillis()
                files.zip(parts).forEachIndexed { i, (file, part) ->
                    val pages = if (part.first == part.last) "${part.first + 1}" else "${part.first + 1}-${part.last + 1}"
                    val name = context.getString(R.string.split_name, document.name.take(NAME_ROOM), pages)
                    library.add(file, name, part.count(), addedAt = now - i, inFolder = document.library?.folder)
                }
            }
            toolsTab = false
            shelf = Shelf(folder = document.library?.folder)
            goHome()
            refresh()
            message = Message(R.string.split_done, "${files.size}")
            backUpIfAutomatic()
        } finally {
            withContext(Dispatchers.IO + NonCancellable) { work.deleteRecursively() }
        }
    }

    fun arrangePages(document: OpenDocument, pages: List<PlacedPage>) = task {
        val name = context.getString(R.string.pages_name, document.name.take(NAME_ROOM))
        make(name, document.library?.folder, keptPassword(document)) { core.arrange(document.file, pages, it, document.password) }
    }

    fun addEdit(document: OpenDocument, edit: PageEdit) {
        document.editing.edits += edit
        applyEdits(document)
    }

    fun undoEdit(document: OpenDocument) {
        document.editing.edits = document.editing.edits.dropLast(1)
        applyEdits(document)
    }

    /**
     * Make the changes: on top of the copy that has the most of them, or of the original. What is
     * asked for meanwhile waits and is then done together.
     */
    private fun applyEdits(document: OpenDocument) {
        val editing = document.editing
        if (editing.work?.isActive == true) return
        editing.work = viewModelScope.launch {
            while (editing.edits != editing.applied) {
                val edits = editing.edits
                try {
                    if (edits.isNotEmpty() && editing.copies.none { it.first == edits }) {
                        val base = editing.copies.filter { (made, _) -> made.size < edits.size && edits.subList(0, made.size) == made }.maxByOrNull { it.first.size }
                        val copy = File(document.cache, "edited-${UUID.randomUUID()}.pdf")
                        withContext(Dispatchers.IO) { document.cache.mkdirs() }
                        core.edit(base?.second ?: document.file, edits.drop(base?.first?.size ?: 0), copy, document.password)
                        editing.copies += edits to copy
                    }
                    editing.applied = edits
                    val old = editing.copies.dropLast(KEPT_COPIES).filter { it.first != edits }
                    editing.copies -= old.toSet()
                    withContext(Dispatchers.IO) {
                        for ((_, file) in old) {
                            file.delete()
                            drawnFrom(document, file).deleteRecursively()
                        }
                    }
                } catch (e: IOException) {
                    // Back to what is known to work.
                    editing.edits = editing.applied
                    message = explain(e)
                }
            }
        }
    }

    private fun drawnFrom(document: OpenDocument, edited: File) = File(document.cache, edited.nameWithoutExtension)

    /** A page as the changes made so far leave it. */
    suspend fun editedPage(document: OpenDocument, page: Int, width: Int): File? {
        val edited = document.editing.result ?: return page(document, page, width)
        return try {
            val folder = drawnFrom(document, edited)
            val drawn = File(folder, "w$width-$page.jpg")
            withContext(Dispatchers.IO) { folder.mkdirs() }
            if (drawn.isFile) drawn else core.renderPage(edited, page, width, folder, document.password)
        } catch (_: IOException) {
            null
        }
    }

    suspend fun paragraphs(document: OpenDocument, page: Int): List<Paragraph>? {
        val file = document.editing.result ?: document.file
        return try {
            core.paragraphs(file, page, document.password)
        } catch (e: IOException) {
            // A file just replaced by the next change is read again after it.
            if (file == (document.editing.result ?: document.file)) message = explain(e)
            null
        }
    }

    fun saveEdits(document: OpenDocument) = task {
        val editing = document.editing
        val wanted = editing.edits
        editing.work?.join()
        // One that failed was reported and taken back; the person decides what to do without it.
        val edited = editing.result.takeIf { editing.edits == wanted && editing.applied == wanted } ?: return@task
        val name = context.getString(R.string.edited_name, document.name.take(NAME_ROOM))
        make(name, document.library?.folder, keptPassword(document)) { out -> withContext(Dispatchers.IO) { edited.copyTo(out, overwrite = true) } }
    }

    fun compress(document: OpenDocument, quality: CompressQuality) = task {
        val name = context.getString(R.string.compressed_name, document.name.take(NAME_ROOM))
        val before = document.file.length()
        val made = make(name, document.library?.folder, keptPassword(document)) { core.compress(document.file, quality, it, document.password) }
        message = Message(R.string.compressed, fileSize(before), fileSize(made.size))
    }

    fun protect(document: OpenDocument, newPassword: String) = task {
        val name = context.getString(R.string.protected_name, document.name.take(NAME_ROOM))
        make(name, document.library?.folder, newPassword) { core.protect(document.file, newPassword, it, document.password) }
    }

    fun unprotect(document: OpenDocument) = task {
        val name = context.getString(R.string.unprotected_name, document.name.take(NAME_ROOM))
        make(name, document.library?.folder, null) { core.unprotect(document.file, it, document.password) }
    }

    // ── QR codes ────────────────────────────────────────────────────────────────────────────

    fun openQrMaker() {
        screen = Screen.CreateQr
    }

    fun shareQr(code: QrCode) = task {
        val file = withContext(Dispatchers.IO) { File(shareFolder(), "QR code.png").also { Pictures.write(code, it) } }
        outgoing = Outgoing(listOf(file), ImageFormat.Png.mimeType)
    }

    fun readQr(picture: Uri) = task {
        val text = withContext(Dispatchers.IO) {
            val file = File(opened.apply { mkdirs() }, "${UUID.randomUUID()}.jpg")
            try {
                Pictures.toUprightJpeg(context, picture, file)
                Pictures.readQr(file)
            } finally {
                file.delete()
            }
        }
        if (text != null) scannedCode = text else message = Message(R.string.qr_not_found)
    }

    // ── Signing ─────────────────────────────────────────────────────────────────────────────

    private fun changeSignatures(changed: Signatures) {
        signatures = changed
        // Changes can come faster than they are stored; each time the latest is.
        task { signatureLock.withLock { signatures.let { withContext(Dispatchers.IO) { signatureStore.save(it) } } } }
    }

    fun addSignature(drawn: Drawing) = changeSignatures(signatures.with(Signature(UUID.randomUUID().toString(), drawn, null, drawn.ratio, BLACK)))

    /** `write` makes the picture, in the file it is given. */
    private suspend fun addSignature(ratio: Float, color: Int?, inked: Boolean, write: (File) -> Unit) = signatureLock.withLock {
        val id = UUID.randomUUID().toString()
        val picture = signatureStore.picture(id)
        withContext(Dispatchers.IO) {
            picture.parentFile?.mkdirs()
            write(picture)
        }
        val added = signatures.with(Signature(id, null, picture, ratio, color, inked))
        signatures = added
        withContext(Dispatchers.IO) { signatureStore.save(added) }
    }

    /** Null chooses none: a digital signature can do without. */
    fun chooseSignature(id: String?) = changeSignatures(signatures.copy(chosenId = id))

    fun colorSignature(id: String, color: Int?) = changeSignatures(signatures.colored(id, color))

    fun removeSignature(id: String) = changeSignatures(signatures.without(id))

    suspend fun typedName(text: String, style: NameStyle): Bitmap = withContext(Dispatchers.Default) { Pictures.name(text, style) }

    fun addTypedSignature(text: String, style: NameStyle) = task {
        val name = typedName(text, style)
        addSignature(name.width.toFloat() / name.height, BLACK, inked = true) { Pictures.writePng(name, it) }
    }

    fun importSignature(uri: Uri) = task {
        val photo = File(File(opened, UUID.randomUUID().toString()), "photo")
        withContext(Dispatchers.IO) {
            photo.parentFile?.mkdirs()
            Pictures.toSignaturePhoto(context, uri, photo)
        }
        signatureImport = SignatureImport(photo)
    }

    /** What the signature would be with this frame; see `PdfCore.cutSignature`. Null when it fails, which is then shown. */
    suspend fun cutSignature(from: SignatureImport, turn: Int, frame: Area?, strength: Int, keep: Boolean): SignatureCut? = try {
        core.cutSignature(from.photo, File(from.folder, "${UUID.randomUUID()}.png"), turn, frame, strength, keep)
    } catch (e: IOException) {
        message = explain(e)
        null
    }

    fun useImported(from: SignatureImport, cut: SignatureCut, keep: Boolean) = task {
        val picture = cut.picture ?: return@task
        addSignature(cut.ratio, null, inked = !keep) { picture.copyTo(it, overwrite = true) }
        endImport(from)
    }

    fun endImport(from: SignatureImport) {
        signatureImport = null
        viewModelScope.launch(Dispatchers.IO) { from.folder.deleteRecursively() }
    }

    fun createCertificate(name: String, password: String) = task {
        opened.mkdirs()
        val file = File(opened, "${UUID.randomUUID()}.p12")
        keep(core.createCertificate(name, password, file), file)
    }

    fun importCertificate(uri: Uri, password: String) = task {
        val (file, _) = receive(uri)
        try {
            keep(core.readCertificate(file, password), file)
        } finally {
            withContext(Dispatchers.IO + NonCancellable) { file.delete() }
        }
    }

    private suspend fun keep(made: Certificate, file: File) {
        withContext(Dispatchers.IO) { signatureStore.save(made, file) }
        certificate = made
    }

    fun removeCertificate() {
        certificate = null
        task { withContext(Dispatchers.IO) { signatureStore.deleteCertificate() } }
    }

    fun saveCertificate(target: Uri) = saveCopy(signatureStore.certificateFile, target)

    /** Without a certificate password the signature alone is put on the page. The signed copy is a new document. */
    fun sign(document: OpenDocument, page: Int, place: Place, signature: Signature?, certificatePassword: String?) = task {
        withContext(Dispatchers.IO) { opened.mkdirs() }
        val file = File(opened, "${UUID.randomUUID()}.pdf")
        val picture = File(opened, "${UUID.randomUUID()}.png")
        try {
            val drawing = signature?.drawing
            val color = signature?.color ?: BLACK
            val used = if (certificatePassword != null && drawing != null && color != BLACK) {
                withContext(Dispatchers.IO) { Pictures.writePng(Pictures.drawn(drawing, color), picture) }
                signature.copy(drawing = null, picture = picture)
            } else {
                signature
            }
            core.sign(
                document.file, file, page, place, used, document.password, signatureStore.certificateFile.takeIf { certificatePassword != null }, certificatePassword,
            )
            val name = context.getString(R.string.signed_name, document.name)
            val pages = if (document.password == null) document.info?.pages?.size ?: 0 else 0
            val signed = withContext(Dispatchers.IO) { library.add(file, name, pages, inFolder = document.library?.folder) }
            refresh()
            openDocument(signed, document.password)
            backUpIfAutomatic()
        } finally {
            withContext(Dispatchers.IO + NonCancellable) {
                file.delete()
                picture.delete()
            }
        }
    }

    // ── Sharing ─────────────────────────────────────────────────────────────────────────────

    private fun shareFolder() = File(shared, UUID.randomUUID().toString()).also { it.mkdirs() }

    fun sharePdf(file: File, name: String) = task {
        val copy = withContext(Dispatchers.IO) { file.copyTo(File(shareFolder(), "$name.pdf")) }
        outgoing = Outgoing(listOf(copy), PDF)
    }

    fun sharePdfs(documents: List<Document>) = task {
        val copies = withContext(Dispatchers.IO) {
            val folder = shareFolder()
            // Two documents can have the same name; two files in a folder can't.
            val used = HashSet<String>()
            documents.map { document ->
                val name = generateSequence(1) { it + 1 }.map { if (it == 1) document.name else "${document.name} ($it)" }.first { used.add(it.lowercase()) }
                document.file.copyTo(File(folder, "$name.pdf"))
            }
        }
        outgoing = Outgoing(copies, PDF)
    }

    /** `page` is null for all of them. */
    fun shareImages(file: File, name: String, format: ImageFormat, page: Int?, password: String?) = task {
        val pages = page?.let { it..it } ?: core.info(file, password).pages.indices
        val folder = withContext(Dispatchers.IO) { shareFolder() }
        try {
            outgoing = Outgoing(core.exportPages(file, pages, format, folder, name, password), format.mimeType)
        } catch (e: Exception) {
            folder.deleteRecursively()
            throw e
        }
    }

    fun saveCopy(file: File, target: Uri) = task {
        withContext(Dispatchers.IO) {
            val output = context.contentResolver.openOutputStream(target, "wt") ?: throw IOException("the file can't be written")
            output.use { to -> file.inputStream().use { it.copyTo(to) } }
        }
        message = Message(R.string.copy_saved)
    }

    // ── Scan ────────────────────────────────────────────────────────────────────────────────

    /** Take in pictures from the scanner, the camera or the gallery. */
    fun addPages(pictures: List<Uri>) = task {
        val pages = withContext(Dispatchers.IO) { pictures.map { uri -> draft.newPage { Pictures.toUprightJpeg(context, uri, it) } } }
        if (pages.isEmpty()) return@task
        // Most scans are of paper, which looks best cleaned up; the picture as taken is one tap away.
        scan += pages.map { it.copy(filter = ScanFilter.Clean) }
        saveDraft()
        leaveViewer()
        screen = Screen.Scan
    }

    fun changePage(index: Int, change: (ScanPage) -> ScanPage) {
        val page = scan.getOrNull(index) ?: return
        scan[index] = change(page)
        task { saveDraft() }
    }

    fun useLookEverywhere(filter: ScanFilter) {
        scan.replaceAll { it.copy(filter = filter) }
        task { saveDraft() }
    }

    fun removePage(index: Int) {
        val page = scan.getOrNull(index) ?: return
        scan.removeAt(index)
        if (scan.isEmpty()) return discardScan()
        task {
            saveDraft()
            withContext(Dispatchers.IO) { page.source.delete() }
        }
    }

    fun discardScan() {
        scan.clear()
        screen = Screen.Home
        viewModelScope.launch(Dispatchers.IO) {
            draft.clear()
            looks.deleteRecursively()
        }
    }

    private suspend fun saveDraft() {
        val pages = scan.toList()
        withContext(Dispatchers.IO) { draft.save(pages) }
    }

    /** `page` with its look applied, small enough to try looks quickly. */
    suspend fun preview(page: ScanPage, filter: ScanFilter, side: Int): File? = try {
        val small = File(looks, "${page.id}-$side.jpg")
        withContext(Dispatchers.IO) {
            looks.mkdirs()
            if (!small.isFile) Pictures.shrink(page.source, small, side)
        }
        val out = File(looks, "${page.id}-$side-${filter.argument}-${page.quarterTurns.mod(4)}.${filter.extension}")
        if (!out.isFile) {
            // Finished under another name, so a cancelled one is never mistaken for a picture.
            val partial = File(looks, "${UUID.randomUUID()}.${filter.extension}")
            core.filter(small, partial, filter, page.quarterTurns, preview = true)
            partial.renameTo(out)
        }
        out
    } catch (_: IOException) {
        null
    }

    fun saveScan(name: String, paper: PaperSize) = task {
        val pages = scan.toList()
        val work = File(looks, "save-${UUID.randomUUID()}")
        try {
            withContext(Dispatchers.IO) { work.mkdirs() }
            val pictures = pages.mapIndexed { i, page ->
                if (page.filter == ScanFilter.Original && page.quarterTurns.mod(4) == 0) return@mapIndexed page.source
                File(work, "$i.${page.filter.extension}").also { core.filter(page.source, it, page.filter, page.quarterTurns) }
            }
            val pdf = File(work, "scan.pdf")
            core.createPdf(pictures, pdf, paper)
            val document = withContext(Dispatchers.IO) { library.add(pdf, name, pages.size, inFolder = shelf.folder) }
            scan.clear()
            withContext(Dispatchers.IO) { draft.clear() }
            refresh()
            openDocument(document)
            backUpIfAutomatic()
        } finally {
            withContext(Dispatchers.IO + NonCancellable) { work.deleteRecursively() }
        }
    }

    // ── Backup ──────────────────────────────────────────────────────────────────────────────

    enum class BackupTask { Connect, Check, Upload, Restore }

    /** Set by the activity while it is on screen: Google's sign-in works only from one. */
    var account: GoogleAccount? = null
    private var waiting: Job? = null

    fun openBackup() {
        leaveViewer()
        screen = Screen.Backup
        if (backup.email != null) runBackup(BackupTask.Check)
    }

    fun setAutomaticBackup(on: Boolean) {
        settings.edit { putBoolean(AUTOMATIC, on) }
        backup = backup.copy(automatic = on)
        if (on) backUpIfAutomatic()
    }

    private fun backUpIfAutomatic() {
        if (backup.email == null || !backup.automatic) return
        // Several changes in a row become one backup.
        waiting?.cancel()
        waiting = viewModelScope.launch {
            delay(AUTOMATIC_DELAY)
            runBackup(BackupTask.Upload, quiet = true)
        }
    }

    /** `quiet` never interrupts: without consent, or offline, it leaves the documents for next time. */
    fun runBackup(task: BackupTask, quiet: Boolean = false) {
        viewModelScope.launch {
            backupLock.withLock {
                val account = account ?: return@withLock
                backup = backup.copy(running = true)
                try {
                    when (val answer = account.authorize(backup.email)) {
                        is Authorization.Granted -> transfer(account, answer.token, task)
                        is Authorization.AskPerson -> if (!quiet) {
                            afterConsent = task
                            consent = answer
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (!quiet) message = explainBackup(e)
                } finally {
                    backup = backup.copy(running = false)
                    refresh()
                }
            }
        }
    }

    /** The person came back from Google's consent screen. */
    fun consentAnswered(data: Intent?) {
        val task = afterConsent ?: BackupTask.Connect
        afterConsent = null
        val account = account ?: return
        viewModelScope.launch {
            backupLock.withLock {
                backup = backup.copy(running = true)
                try {
                    (account.answer(data) as? Authorization.Granted)?.let { transfer(account, it.token, task) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Closing the consent screen is an answer, not a problem.
                    if ((e as? ApiException)?.statusCode != CommonStatusCodes.CANCELED) message = explainBackup(e)
                } finally {
                    backup = backup.copy(running = false)
                    refresh()
                }
            }
        }
    }

    private suspend fun transfer(account: GoogleAccount, token: String, task: BackupTask) = withContext(Dispatchers.IO) {
        try {
            transferWith(DriveClient(token), task)
        } catch (e: DriveException) {
            if (!e.unauthorized) throw e
            // A cached token Google has since ended: get a fresh one, once.
            account.discard(token)
            val fresh = account.authorize(backup.email) as? Authorization.Granted ?: throw e
            transferWith(DriveClient(fresh.token), task)
        }
    }

    private suspend fun transferWith(drive: DriveClient, task: BackupTask) {
        val about = drive.account()
        if (task == BackupTask.Connect) settings.edit { putString(EMAIL, about.email) }
        withContext(Dispatchers.Main) {
            backup = backup.copy(email = if (task == BackupTask.Connect) about.email else backup.email, used = about.used, limit = about.limit)
        }
        fun plan() = BackupPlan.between(library.list(), drive.documents(), library.deleted())
        val plan = plan()
        // A first sign-in only looks: on a new phone the person may want to restore, not upload.
        if (task == BackupTask.Upload && plan.pending > 0) {
            val folder = drive.folder()
            plan.upload.forEach { drive.upload(it, folder) }
            plan.replace.forEach { (document, copy) -> drive.upload(document, folder, replacing = copy.fileId) }
            plan.describe.forEach { (document, copy) -> drive.update(copy.fileId, document) }
            plan.markDeleted.forEach { drive.markDeleted(it.fileId) }
        }
        if (task == BackupTask.Restore) {
            opened.mkdirs()
            for (remote in plan.restore) {
                val file = File(opened, "${UUID.randomUUID()}.pdf")
                try {
                    drive.download(remote, file)
                    library.add(file, remote.name, remote.pages, remote.documentId, remote.addedAt, remote.folder, remote.tags, remote.favourite)
                } finally {
                    file.delete()
                }
            }
        }
        val left = plan()
        settings.edit { putStringSet(BACKED_UP, left.safe) }
        withContext(Dispatchers.Main) {
            backup = backup.copy(pending = left.pending, restorable = left.restore.size)
            backedUp = left.safe
        }
    }

    fun disconnect() {
        val email = backup.email ?: return
        viewModelScope.launch {
            waiting?.cancel()
            backupLock.withLock {
                settings.edit {
                    remove(EMAIL)
                    remove(BACKED_UP)
                }
                backedUp = emptySet()
                backup = BackupState(automatic = backup.automatic)
                try {
                    account?.disconnect(email)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    message = explainBackup(e)
                }
            }
        }
    }

    private fun explainBackup(e: Exception): Message = when {
        // Google's sign-in reports an app it doesn't know with either of these.
        e is ApiException && (e.statusCode == CommonStatusCodes.DEVELOPER_ERROR || e.message.orEmpty().contains(UNREGISTERED)) -> Message(R.string.error_not_registered)
        e is ApiException && e.statusCode == CommonStatusCodes.NETWORK_ERROR -> Message(R.string.error_offline)
        e is ApiException -> Message(R.string.error_sign_in, e.localizedMessage)
        e is DriveException && e.status == 403 && "has not been used" in e.message.orEmpty() -> Message(R.string.error_drive_off)
        e is DriveException && e.status == 403 && "storage quota" in e.message.orEmpty() -> Message(R.string.error_drive_full)
        e is UnknownHostException || e is ConnectException || e is SocketTimeoutException -> Message(R.string.error_offline)
        else -> explain(e)
    }

    // ── Updates ─────────────────────────────────────────────────────────────────────────────

    init {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { updates.clean(BuildConfig.VERSION_CODE) }
            // A build made on a computer has no place in the releases.
            if (!BuildConfig.DEBUG) lookForUpdate(asked = false)
        }
    }

    /** `asked` says so when there is nothing new, or no connection; otherwise it stays quiet. */
    private suspend fun lookForUpdate(asked: Boolean) {
        if (update is UpdateState.Downloading) return
        try {
            val release = withContext(Dispatchers.IO) { updates.newerThan(BuildConfig.VERSION_CODE) }
            if (release == null) {
                update = null
                if (asked) message = Message(R.string.update_none)
                return
            }
            val apk = withContext(Dispatchers.IO) { updates.downloaded(release) }
            update = if (apk != null) UpdateState.Ready(release, apk) else UpdateState.Available(release)
            // Mobile data is the person's to spend.
            val network = context.getSystemService(ConnectivityManager::class.java)
            if (apk == null && !network.isActiveNetworkMetered) download(release)
        } catch (e: IOException) {
            if (asked) message = if (e is UnknownHostException || e is ConnectException || e is SocketTimeoutException) Message(R.string.update_offline) else explain(e)
        }
    }

    fun checkForUpdate() = task { lookForUpdate(asked = true) }

    fun downloadUpdate() {
        val release = (update as? UpdateState.Available)?.release ?: return
        viewModelScope.launch {
            try {
                download(release)
            } catch (e: IOException) {
                message = Message(R.string.update_failed, e.localizedMessage ?: e.javaClass.simpleName)
            }
        }
    }

    private suspend fun download(release: Release) {
        update = UpdateState.Downloading(release)
        try {
            update = UpdateState.Ready(release, withContext(Dispatchers.IO) { updates.download(release) })
        } finally {
            if (update is UpdateState.Downloading) update = UpdateState.Available(release)
        }
    }

    private companion object {
        const val PDF = "application/pdf"
        const val EMAIL = "googleEmail"
        const val AUTOMATIC = "automaticBackup"
        const val BACKED_UP = "backedUp"
        const val SORT = "sort"
        const val GRID = "grid"
        const val UNREGISTERED = "28444"
        const val THUMBNAIL_WIDTH = 240
        const val AUTOMATIC_DELAY = 3_000L

        /** The other app may still be reading: copies made for sharing are kept for a day. */
        const val SHARED_FOR = 24 * 60 * 60 * 1000L
        const val TRASHED_FOR = Library.TRASH_DAYS * 24 * 60 * 60 * 1000L

        /** Copies of an edited document kept for undo; each can be as large as the document. */
        const val KEPT_COPIES = 5
        const val BLACK = 0xFF shl 24

        /** Leaves room for what a tool adds to a name. */
        const val NAME_ROOM = 90
    }
}
