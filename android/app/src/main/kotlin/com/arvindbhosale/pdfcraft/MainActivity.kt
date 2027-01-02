package com.arvindbhosale.pdfcraft

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import androidx.core.net.toUri
import com.arvindbhosale.pdfcraft.backup.DriveClient
import com.arvindbhosale.pdfcraft.backup.GoogleAccount
import com.arvindbhosale.pdfcraft.core.PdfInfo
import com.arvindbhosale.pdfcraft.data.Library
import com.arvindbhosale.pdfcraft.ui.BackupActions
import com.arvindbhosale.pdfcraft.ui.BackupScreen
import com.arvindbhosale.pdfcraft.ui.ChooseScreen
import com.arvindbhosale.pdfcraft.ui.ConfirmDialog
import com.arvindbhosale.pdfcraft.ui.EditActions
import com.arvindbhosale.pdfcraft.ui.EditScreen
import com.arvindbhosale.pdfcraft.ui.HomeActions
import com.arvindbhosale.pdfcraft.ui.HomeScreen
import com.arvindbhosale.pdfcraft.ui.HomeState
import com.arvindbhosale.pdfcraft.ui.ImportActions
import com.arvindbhosale.pdfcraft.ui.PdfCraftTheme
import com.arvindbhosale.pdfcraft.ui.ScanActions
import com.arvindbhosale.pdfcraft.ui.ScanScreen
import com.arvindbhosale.pdfcraft.ui.PasswordDialog
import com.arvindbhosale.pdfcraft.ui.QrScreen
import com.arvindbhosale.pdfcraft.ui.ScannedDialog
import com.arvindbhosale.pdfcraft.ui.ShareChoice
import com.arvindbhosale.pdfcraft.ui.SignActions
import com.arvindbhosale.pdfcraft.ui.SignScreen
import com.arvindbhosale.pdfcraft.ui.SignatureImportScreen
import com.arvindbhosale.pdfcraft.ui.ToolActions
import com.arvindbhosale.pdfcraft.ui.ToolScreen
import com.arvindbhosale.pdfcraft.ui.ViewerActions
import com.arvindbhosale.pdfcraft.ui.ViewerScreen
import com.arvindbhosale.pdfcraft.update.UpdateState
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import java.io.File
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val model: AppModel by viewModels()

    private val account by lazy { GoogleAccount(this) }

    /** Google's scanner can't run on this phone: offer the plain camera and the gallery. */
    private var plainCapture by mutableStateOf(false)
    private var photo: File? = null

    /** The photo being taken is of a signature, not a page. */
    private var photoOfSignature = false
    private var copySource: File? = null

    private val scanner = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        val pages = GmsDocumentScanningResult.fromActivityResultIntent(result.data)?.pages.orEmpty()
        if (pages.isNotEmpty()) model.addPages(pages.map { it.imageUri })
    }
    private val camera = registerForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        val file = photo
        photo = null
        if (taken && file != null) Uri.fromFile(file).let { if (photoOfSignature) model.importSignature(it) else model.addPages(listOf(it)) }
    }
    private val gallery = registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { if (it.isNotEmpty()) model.addPages(it) }
    private val importFiles = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) model.importFiles(it) }
    private val qrPicture = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { it?.let(model::readQr) }
    private val signaturePicture = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { it?.let(model::importSignature) }
    private val saveCopy = registerForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { target ->
        val source = copySource
        copySource = null
        if (target != null && source != null) model.saveCopy(source, target)
    }
    private val saveCertificate = registerForActivityResult(ActivityResultContracts.CreateDocument("application/x-pkcs12")) { it?.let(model::saveCertificate) }

    /** A certificate file chosen, waiting for its password. */
    private var certificateFile by mutableStateOf<Uri?>(null)

    // Any file: phones rarely know the type of a .p12.
    private val openCertificate = registerForActivityResult(ActivityResultContracts.OpenDocument()) { certificateFile = it }
    private val consent = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { model.consentAnswered(it.data) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // The app may have been ended while the camera or a file chooser was in front.
        photo = savedInstanceState?.getString(PHOTO)?.let(::File)
        photoOfSignature = savedInstanceState?.getBoolean(PHOTO_OF_SIGNATURE) == true
        copySource = savedInstanceState?.getString(COPY)?.let(::File)
        model.account = account
        if (savedInstanceState == null) receive(intent)
        setContent { PdfCraftTheme { App() } }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(PHOTO, photo?.path)
        outState.putBoolean(PHOTO_OF_SIGNATURE, photoOfSignature)
        outState.putString(COPY, copySource?.path)
    }

    override fun onDestroy() {
        // A new copy of this screen may already have put its own there.
        if (model.account === account) model.account = null
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receive(intent)
    }

    private fun receive(intent: Intent) {
        if (intent.action == Intent.ACTION_SEND_MULTIPLE || intent.action == Intent.ACTION_SEND && intent.type?.startsWith("image/") == true) {
            val sent = IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                ?: listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            sent.filter { it.scheme == "content" }.takeIf { it.isNotEmpty() }?.let(model::importFiles)
            return
        }
        val uri = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            else -> null
        }
        // Only what another app hands over: a file: address could name this app's own files.
        if (uri?.scheme == "content") model.viewPdf(uri)
    }

    private fun startScan() {
        val options = GmsDocumentScannerOptions.Builder()
            .setGalleryImportAllowed(true)
            .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
            .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
            .build()
        GmsDocumentScanning.getClient(options).getStartScanIntent(this)
            .addOnSuccessListener { scanner.launch(IntentSenderRequest.Builder(it).build()) }
            .addOnFailureListener { plainCapture = true }
    }

    private fun scanQr() {
        val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
        GmsBarcodeScanning.getClient(this, options).startScan()
            .addOnSuccessListener { code -> code.rawValue?.let { model.scannedCode = it } ?: run { model.message = Message(R.string.qr_not_found) } }
            .addOnFailureListener { model.message = Message(R.string.qr_scanner_unavailable) }
    }

    /** Android asks the person to confirm, and the first time to allow this app to install updates. */
    private fun install(apk: File) {
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uriOf(apk), "application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            model.message = Message(R.string.update_failed, getString(R.string.no_installer))
        }
    }

    private fun openLink(link: Uri) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, link).addCategory(Intent.CATEGORY_BROWSABLE))
        } catch (_: ActivityNotFoundException) {
            model.message = Message(R.string.no_browser)
        }
    }

    private fun takePhoto(signature: Boolean) {
        photoOfSignature = signature
        val file = File(cacheDir, "camera/${System.currentTimeMillis()}.jpg").apply { parentFile?.mkdirs() }
        photo = file
        try {
            camera.launch(uriOf(file))
        } catch (_: ActivityNotFoundException) {
            photo = null
            model.message = Message(R.string.no_camera_app)
        }
    }

    private fun uriOf(file: File): Uri = FileProvider.getUriForFile(this, "$packageName.files", file)

    private fun copyOut(file: File, name: String) {
        copySource = file
        saveCopy.launch("$name.pdf")
    }

    private fun send(outgoing: Outgoing) {
        val uris = ArrayList(outgoing.files.map(::uriOf))
        val intent = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.first())
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        }
        // The clip carries the permission to read every file, not only the first.
        intent.clipData = ClipData.newRawUri(null, uris.first()).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
        intent.setType(outgoing.mimeType).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(intent, null))
    }

    private fun share(file: File, name: String, choice: ShareChoice, password: String? = null) =
        if (choice.format == null) model.sharePdf(file, name) else model.shareImages(file, name, choice.format, choice.page, password)

    @Composable
    private fun App() {
        LaunchedEffect(model.outgoing) {
            model.outgoing?.let {
                model.outgoing = null
                send(it)
            }
        }
        LaunchedEffect(model.consent) {
            model.consent?.let {
                model.consent = null
                consent.launch(IntentSenderRequest.Builder(it.screen).build())
            }
        }
        // Keeps the library's place while a document or a tool is open.
        val places = rememberSaveableStateHolder()
        Box(Modifier.fillMaxSize()) {
            val import = model.signatureImport
            if (import != null) ImportSignature(import) else when (val screen = model.screen) {
                Screen.Home -> places.SaveableStateProvider("home") { Home() }
                Screen.Scan -> Scan()
                Screen.Backup -> Backup()
                is Screen.Viewer -> Viewer(screen.document)
                is Screen.Choose -> Choose(screen.tool)
                // Where the signature was put outlasts importing another.
                is Screen.UseTool -> if (screen.tool != Tool.Sign) UseTool(screen) else places.SaveableStateProvider("sign ${screen.document.cache.name} ${screen.page}") { UseTool(screen) }
                Screen.CreateQr -> {
                    BackHandler(onBack = model::goHome)
                    QrScreen(share = { model.shareQr(it) }, back = model::goHome)
                }
            }
            if (model.busy) LinearProgressIndicator(Modifier.align(Alignment.TopCenter).safeDrawingPadding().fillMaxWidth())
        }
        model.message?.let { message ->
            val close = { model.message = null }
            AlertDialog(
                onDismissRequest = close,
                text = { Text(stringResource(message.text, *message.details)) },
                confirmButton = { TextButton(onClick = close) { Text(stringResource(R.string.ok)) } },
            )
        }
        model.scannedCode?.let { text ->
            val link = remember(text) { text.trim().toUri().takeIf { it.scheme?.lowercase() in listOf("http", "https") && !it.host.isNullOrEmpty() } }
            val close = { model.scannedCode = null }
            ScannedDialog(
                text, open = link?.let { { openLink(it) } }, close = close,
                copy = {
                    getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(null, text))
                    close()
                },
            )
        }
        if (plainCapture) PlainCapture()
    }

    @Composable
    private fun PlainCapture() {
        val choose = { action: () -> Unit ->
            plainCapture = false
            action()
        }
        AlertDialog(
            onDismissRequest = { plainCapture = false },
            title = { Text(stringResource(R.string.scanner_unavailable_title)) },
            text = { Text(stringResource(R.string.scanner_unavailable_text)) },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    TextButton(onClick = { choose { takePhoto(signature = false) } }) { Text(stringResource(R.string.take_photo)) }
                    TextButton(onClick = { choose { gallery.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) } }) { Text(stringResource(R.string.choose_pictures)) }
                    TextButton(onClick = { plainCapture = false }) { Text(stringResource(R.string.cancel)) }
                }
            },
        )
    }

    @Composable
    private fun Home() = HomeScreen(
        HomeState(model.documents, model.folders, model.shelf, model.sort, model.grid, model.backedUp, model.update, BuildConfig.VERSION_NAME, model.toolsTab),
        remember {
            HomeActions(
                scan = ::startScan,
                importFiles = { importFiles.launch(arrayOf("application/pdf", "image/*")) },
                backup = model::openBackup,
                show = { model.shelf = it },
                showTools = { model.toolsTab = it },
                arrange = model::arrange,
                open = { model.openDocument(it) },
                share = { document, choice -> share(document.file, document.name, choice) },
                sharePdfs = { model.sharePdfs(it) },
                saveCopy = { copyOut(it.file, it.name) },
                rename = { document, name -> model.rename(document, name) },
                setFavourite = { ids, on -> model.setFavourite(ids, on) },
                changeTags = { ids, add, remove -> model.changeTags(ids, add, remove) },
                renameTag = model::renameTag,
                move = { ids, folder -> model.move(ids, folder) },
                addFolder = { model.addFolder(it) },
                renameFolder = model::renameFolder,
                trash = { model.trash(it) },
                putBack = { model.putBack(it) },
                delete = { model.delete(it) },
                merge = { documents, name -> model.merge(documents, name) },
                tool = model::chooseFor,
                toolFor = { tool, document -> model.startTool(tool, document) },
                scanQr = ::scanQr,
                readQr = { qrPicture.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) },
                createQr = model::openQrMaker,
                checkForUpdate = { model.checkForUpdate() },
                downloadUpdate = model::downloadUpdate,
                installUpdate = { (model.update as? UpdateState.Ready)?.let { install(it.apk) } },
                thumbnail = { model.thumbnail(it).toImage() },
            )
        },
    )

    @Composable
    private fun Choose(tool: Tool) {
        BackHandler(onBack = model::goHome)
        ChooseScreen(
            tool, model.documents.orEmpty(), { model.thumbnail(it).toImage() }, onChoose = { model.startTool(tool, it) }, onMerge = { documents, name -> model.merge(documents, name) },
            back = model::goHome,
        )
    }

    @Composable
    private fun UseTool(screen: Screen.UseTool) {
        val document = screen.document
        val info = document.info
        if (screen.tool == Tool.Edit && info != null && info.pages.isNotEmpty()) return Edit(screen, info)
        if (screen.tool == Tool.Sign && info != null && info.pages.isNotEmpty()) return Sign(screen, info)
        BackHandler { model.leaveTool(screen) }
        ToolScreen(
            screen.tool, document.name, remember(document) { document.file.length() }, document.info, document.asksPassword, document.passwordWrong, model.busy,
            remember(screen) {
                ToolActions(
                    back = { model.leaveTool(screen) },
                    submitPassword = { model.submitPassword(document, it) },
                    split = { model.split(document, it) },
                    arrange = { model.arrangePages(document, it) },
                    compress = { model.compress(document, it) },
                    protect = { model.protect(document, it) },
                    unprotect = { model.unprotect(document) },
                    page = { page, width -> model.page(document, page, width).toImage() },
                )
            },
        )
    }

    @Composable
    private fun Edit(screen: Screen.UseTool, info: PdfInfo) {
        val document = screen.document
        var askDiscard by rememberSaveable { mutableStateOf(false) }
        val leave = { if (document.editing.edits.isEmpty()) model.leaveTool(screen) else askDiscard = true }
        BackHandler(onBack = leave)
        EditScreen(
            document.name, info.pages, screen.page, document.editing.edits, document.editing.applied, model.busy,
            remember(screen) {
                EditActions(
                    back = leave,
                    add = { model.addEdit(document, it) },
                    undo = { model.undoEdit(document) },
                    save = { model.saveEdits(document) },
                    page = { page, width -> model.editedPage(document, page, width).toImage() },
                    paragraphs = { model.paragraphs(document, it) },
                )
            },
        )
        if (askDiscard) {
            ConfirmDialog(
                stringResource(R.string.discard_edits_title), stringResource(R.string.discard_edits_text), stringResource(R.string.discard), onDismiss = { askDiscard = false },
                onConfirm = {
                    askDiscard = false
                    model.leaveTool(screen)
                },
            )
        }
    }

    @Composable
    private fun Scan() {
        var askDiscard by rememberSaveable { mutableStateOf(false) }
        BackHandler { askDiscard = true }
        val today = remember { DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date()) }
        ScanScreen(
            model.scan, stringResource(R.string.scan_name, today), model.busy, askDiscard, { askDiscard = it },
            remember {
                ScanActions(
                    addPages = ::startScan,
                    setFilter = { page, filter -> model.changePage(page) { it.copy(filter = filter) } },
                    useEverywhere = model::useLookEverywhere,
                    turn = { page -> model.changePage(page) { it.copy(quarterTurns = (it.quarterTurns + 1) % 4) } },
                    remove = model::removePage,
                    save = { name, paper -> model.saveScan(name, paper) },
                    discard = model::discardScan,
                    preview = { page, filter, side -> model.preview(page, filter, side).toImage() },
                )
            },
        )
    }

    @Composable
    private fun Viewer(document: OpenDocument) {
        BackHandler(onBack = model::goHome)
        ViewerScreen(
            document.name, document.info?.pages, document.info?.mayCopy != false, document.info?.encrypted == true, document.info?.signatures.orEmpty(), document.asksPassword, document.passwordWrong,
            remember(document) {
                ViewerActions(
                    back = model::goHome,
                    share = { share(document.file, document.name, it, document.password) },
                    saveCopy = { copyOut(document.file, document.name) },
                    addToLibrary = if (document.library == null) ({ model.addToLibrary(document) }) else null,
                    tool = { tool, page -> model.startTool(tool, document, page) },
                    submitPassword = { model.submitPassword(document, it) },
                    page = { page, width -> model.page(document, page, width).toImage() },
                )
            },
        )
    }

    @Composable
    private fun Sign(screen: Screen.UseTool, info: PdfInfo) {
        val document = screen.document
        BackHandler { model.leaveTool(screen) }
        SignScreen(
            info.pages, screen.page, info.signatures.isNotEmpty(), model.signatures, model.certificate, model.busy,
            remember(screen) {
                SignActions(
                    back = { model.leaveTool(screen) },
                    addDrawing = model::addSignature,
                    photograph = { takePhoto(signature = true) },
                    choosePicture = { signaturePicture.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) },
                    typed = { text, style -> model.typedName(text, style).asImageBitmap() },
                    addTyped = { text, style -> model.addTypedSignature(text, style) },
                    choose = model::chooseSignature,
                    color = model::colorSignature,
                    remove = model::removeSignature,
                    picture = { it.picture.toImage() },
                    createCertificate = { name, password -> model.createCertificate(name, password) },
                    importCertificate = { openCertificate.launch(arrayOf("*/*")) },
                    exportCertificate = { saveCertificate.launch("${model.certificate?.name?.let(Library::cleanName) ?: "certificate"}.p12") },
                    removeCertificate = model::removeCertificate,
                    sign = { on, place, signature, password -> model.sign(document, on, place, signature, password) },
                    page = { on, width -> model.page(document, on, width).toImage() },
                )
            },
        )
        certificateFile?.let { file ->
            PasswordDialog(
                wrong = false, title = stringResource(R.string.certificate_password_title), onDismiss = { certificateFile = null },
                onConfirm = {
                    certificateFile = null
                    model.importCertificate(file, it)
                },
            )
        }
    }

    @Composable
    private fun ImportSignature(from: SignatureImport) {
        BackHandler { model.endImport(from) }
        SignatureImportScreen(
            model.busy,
            remember(from) {
                ImportActions(
                    photo = { turn -> withContext(Dispatchers.IO) { Pictures.turned(from.photo, turn, 1200)?.asImageBitmap() } },
                    cut = { turn, frame, strength, keep -> model.cutSignature(from, turn, frame, strength, keep) },
                    picture = { it.picture.toImage() },
                    use = { cut, keep -> model.useImported(from, cut, keep) },
                    cancel = { model.endImport(from) },
                )
            },
        )
    }

    @Composable
    private fun Backup() {
        BackHandler(onBack = model::goHome)
        BackupScreen(
            model.backup, DriveClient.FOLDER_NAME,
            remember {
                BackupActions(
                    back = model::goHome,
                    signIn = { model.runBackup(AppModel.BackupTask.Connect) },
                    backUp = { model.runBackup(AppModel.BackupTask.Upload) },
                    restore = { model.runBackup(AppModel.BackupTask.Restore) },
                    setAutomatic = model::setAutomaticBackup,
                    disconnect = model::disconnect,
                )
            },
        )
    }

    private companion object {
        const val PHOTO = "photo"
        const val PHOTO_OF_SIGNATURE = "photoOfSignature"
        const val COPY = "copySource"
    }
}

private suspend fun File?.toImage(): ImageBitmap? {
    val file = this ?: return null
    return withContext(Dispatchers.IO) { BitmapFactory.decodeFile(file.path)?.asImageBitmap() }
}
