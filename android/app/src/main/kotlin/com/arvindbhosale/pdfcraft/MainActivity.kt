package com.arvindbhosale.pdfcraft

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import com.arvindbhosale.pdfcraft.backup.DriveClient
import com.arvindbhosale.pdfcraft.backup.GoogleAccount
import com.arvindbhosale.pdfcraft.data.Library
import com.arvindbhosale.pdfcraft.ui.BackupActions
import com.arvindbhosale.pdfcraft.ui.BackupScreen
import com.arvindbhosale.pdfcraft.ui.HomeActions
import com.arvindbhosale.pdfcraft.ui.HomeScreen
import com.arvindbhosale.pdfcraft.ui.PdfCraftTheme
import com.arvindbhosale.pdfcraft.ui.ScanActions
import com.arvindbhosale.pdfcraft.ui.ScanScreen
import com.arvindbhosale.pdfcraft.ui.PasswordDialog
import com.arvindbhosale.pdfcraft.ui.ShareChoice
import com.arvindbhosale.pdfcraft.ui.SignActions
import com.arvindbhosale.pdfcraft.ui.SignScreen
import com.arvindbhosale.pdfcraft.ui.ViewerActions
import com.arvindbhosale.pdfcraft.ui.ViewerScreen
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
    private var copySource: File? = null

    private val scanner = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        val pages = GmsDocumentScanningResult.fromActivityResultIntent(result.data)?.pages.orEmpty()
        if (pages.isNotEmpty()) model.addPages(pages.map { it.imageUri })
    }
    private val camera = registerForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        val file = photo
        photo = null
        if (taken && file != null) model.addPages(listOf(Uri.fromFile(file)))
    }
    private val gallery = registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { if (it.isNotEmpty()) model.addPages(it) }
    private val openPdf = registerForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(model::importPdf) }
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
        copySource = savedInstanceState?.getString(COPY)?.let(::File)
        model.account = account
        if (savedInstanceState == null) receive(intent)
        setContent { PdfCraftTheme { App() } }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(PHOTO, photo?.path)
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

    private fun takePhoto() {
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
        Box(Modifier.fillMaxSize()) {
            when (val screen = model.screen) {
                Screen.Home -> Home()
                Screen.Scan -> Scan()
                Screen.Backup -> Backup()
                is Screen.Viewer -> Viewer(screen.document)
                is Screen.Sign -> Sign(screen.document, screen.page)
            }
            if (model.busy) LinearProgressIndicator(Modifier.align(Alignment.TopCenter).safeDrawingPadding().fillMaxWidth())
        }
        model.message?.let { message ->
            val close = { model.message = null }
            AlertDialog(
                onDismissRequest = close,
                text = { Text(stringResource(message.text, *listOfNotNull(message.detail).toTypedArray())) },
                confirmButton = { TextButton(onClick = close) { Text(stringResource(R.string.ok)) } },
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
                    TextButton(onClick = { choose(::takePhoto) }) { Text(stringResource(R.string.take_photo)) }
                    TextButton(onClick = { choose { gallery.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) } }) { Text(stringResource(R.string.choose_pictures)) }
                    TextButton(onClick = { plainCapture = false }) { Text(stringResource(R.string.cancel)) }
                }
            },
        )
    }

    @Composable
    private fun Home() = HomeScreen(
        model.documents,
        remember {
            HomeActions(
                scan = ::startScan,
                openPdf = { openPdf.launch(arrayOf("application/pdf")) },
                backup = model::openBackup,
                open = { model.openDocument(it) },
                share = { document, choice -> share(document.file, document.name, choice) },
                saveCopy = { copyOut(it.file, it.name) },
                rename = { document, name -> model.rename(document, name) },
                delete = { model.delete(it) },
                thumbnail = { model.thumbnail(it).toImage() },
            )
        },
    )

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
            document.name, document.info?.pages, document.info?.mayCopy != false, document.info?.signatures.orEmpty(), document.asksPassword, document.passwordWrong,
            remember(document) {
                ViewerActions(
                    back = model::goHome,
                    share = { share(document.file, document.name, it, document.password) },
                    saveCopy = { copyOut(document.file, document.name) },
                    addToLibrary = if (document.library == null) ({ model.addToLibrary(document) }) else null,
                    sign = { model.startSigning(document, it) },
                    submitPassword = { model.submitPassword(document, it) },
                    page = { page, width -> model.page(document, page, width).toImage() },
                )
            },
        )
    }

    @Composable
    private fun Sign(document: OpenDocument, page: Int) {
        val info = document.info ?: return
        BackHandler { model.stopSigning(document) }
        SignScreen(
            info.pages, page, info.signatures.isNotEmpty(), model.drawing, model.certificate, model.busy,
            remember(document) {
                SignActions(
                    back = { model.stopSigning(document) },
                    saveDrawing = model::saveDrawing,
                    createCertificate = { name, password -> model.createCertificate(name, password) },
                    importCertificate = { openCertificate.launch(arrayOf("*/*")) },
                    exportCertificate = { saveCertificate.launch("${model.certificate?.name?.let(Library::cleanName) ?: "certificate"}.p12") },
                    removeCertificate = model::removeCertificate,
                    sign = { on, place, drawing, password -> model.sign(document, on, place, drawing, password) },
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
        const val COPY = "copySource"
    }
}

private suspend fun File?.toImage(): ImageBitmap? {
    val file = this ?: return null
    return withContext(Dispatchers.IO) { BitmapFactory.decodeFile(file.path)?.asImageBitmap() }
}
