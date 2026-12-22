package com.arvindbhosale.pdfcraft.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.coerceAtMost
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.arvindbhosale.pdfcraft.R
import com.arvindbhosale.pdfcraft.core.PageSize
import com.arvindbhosale.pdfcraft.data.Certificate
import com.arvindbhosale.pdfcraft.data.Drawing
import com.arvindbhosale.pdfcraft.data.InkPoint
import com.arvindbhosale.pdfcraft.data.Place
import java.text.DateFormat
import java.util.Date

class SignActions(
    val back: () -> Unit,
    val saveDrawing: (Drawing) -> Unit,
    val createCertificate: (name: String, password: String) -> Unit,
    /** Choose a certificate file on the phone. */
    val importCertificate: () -> Unit,
    /** Keep the certificate file somewhere outside the app. */
    val exportCertificate: () -> Unit,
    val removeCertificate: () -> Unit,
    /** Signs with the certificate when there is a password for it, else with the drawing alone. */
    val sign: (page: Int, place: Place, drawing: Drawing?, certificatePassword: String?) -> Unit,
    /** A page drawn this many pixels wide, or null when it can't be. */
    val page: suspend (Int, Int) -> ImageBitmap?,
)

/** Shorter passwords are refused by the PDF core too. */
private const val MIN_PASSWORD = 8

/** A digital signature shows the drawing beside the signer's name and the date. */
private const val DIGITAL_RATIO = 3f
private const val INK_WIDTH = 0.01f
private const val STEP = 0.05f

/** `alreadySigned`: the document holds a digital signature, which ink would break. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SignScreen(pages: List<PageSize>, firstPage: Int, alreadySigned: Boolean, drawing: Drawing?, certificate: Certificate?, busy: Boolean, actions: SignActions) {
    var digital by rememberSaveable { mutableStateOf(alreadySigned) }
    var page by rememberSaveable { mutableIntStateOf(firstPage) }
    var x by rememberSaveable { mutableFloatStateOf(0.7f) }
    var y by rememberSaveable { mutableFloatStateOf(0.85f) }
    var width by rememberSaveable { mutableFloatStateOf(0.35f) }
    var drawingNow by rememberSaveable { mutableStateOf(false) }
    var askPassword by rememberSaveable { mutableStateOf(false) }
    val ratio = if (digital) DIGITAL_RATIO else drawing?.ratio
    val place = ratio?.let { Place.around(x, y, width, it, pages[page].aspectRatio) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.sign)) },
                navigationIcon = { BackAction(actions.back) },
                actions = {
                    Button(
                        onClick = { if (digital) askPassword = true else place?.let { actions.sign(page, it, drawing, null) } },
                        enabled = !busy && place != null && (!digital || certificate != null),
                        modifier = Modifier.padding(end = 8.dp),
                    ) { Text(stringResource(R.string.save)) }
                },
            )
        },
    ) { inset ->
        Column(Modifier.padding(inset).fillMaxSize()) {
            PageWithSignature(
                pages[page], page, place, drawing, certificate?.name.takeIf { digital }, { moved, movedY -> x = moved; y = movedY }, actions,
                Modifier.weight(1f).fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant).padding(12.dp),
            )
            if (pages.size > 1) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                    IconAction(Icons.Default.ChevronLeft, stringResource(R.string.previous_page), enabled = page > 0) { page-- }
                    Text(stringResource(R.string.page_of, page + 1, pages.size), style = MaterialTheme.typography.labelLarge)
                    IconAction(Icons.Default.ChevronRight, stringResource(R.string.next_page), enabled = page < pages.lastIndex) { page++ }
                }
            }
            Column(Modifier.fillMaxWidth().heightIn(max = 340.dp).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(!digital, { digital = false }, { Text(stringResource(R.string.sign_drawn)) }, enabled = !alreadySigned)
                    FilterChip(digital, { digital = true }, { Text(stringResource(R.string.sign_digital)) })
                }
                Note(stringResource(if (alreadySigned) R.string.sign_only_digital else if (digital) R.string.sign_digital_text else R.string.sign_drawn_text))
                if (digital) CertificateChoice(certificate, busy, actions)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(onClick = { drawingNow = true }) { Text(stringResource(if (drawing == null) R.string.draw_signature else R.string.draw_again)) }
                    if (place != null) {
                        val size = stringResource(R.string.signature_size)
                        Slider(width, { width = it }, Modifier.weight(1f).semantics { contentDescription = size }, valueRange = 0.12f..0.9f)
                    }
                }
            }
        }
    }
    if (drawingNow) {
        DrawDialog(onDismiss = { drawingNow = false }) {
            drawingNow = false
            actions.saveDrawing(it)
        }
    }
    if (askPassword && place != null) {
        PasswordDialog(
            wrong = false, title = stringResource(R.string.certificate_password_title), confirm = stringResource(R.string.sign), onDismiss = { askPassword = false },
            onConfirm = {
                askPassword = false
                actions.sign(page, place, drawing, it)
            },
        )
    }
}

@Composable
private fun Note(text: String) =
    Text(text, Modifier.padding(vertical = 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)

@Composable
private fun CertificateChoice(certificate: Certificate?, busy: Boolean, actions: SignActions) {
    var creating by rememberSaveable { mutableStateOf(false) }
    var removing by rememberSaveable { mutableStateOf(false) }
    if (certificate == null) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { creating = true }, enabled = !busy) { Text(stringResource(R.string.create_certificate)) }
            OutlinedButton(onClick = actions.importCertificate, enabled = !busy) { Text(stringResource(R.string.import_certificate)) }
        }
    } else {
        val expires = remember(certificate) { DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(certificate.expires * 1000)) }
        Text(stringResource(R.string.certificate_of, certificate.name, expires), style = MaterialTheme.typography.bodyMedium)
        Row {
            TextButton(onClick = actions.exportCertificate) { Text(stringResource(R.string.export_certificate)) }
            TextButton(onClick = { removing = true }) { Text(stringResource(R.string.remove_certificate)) }
        }
    }
    if (creating) {
        CreateCertificateDialog(onDismiss = { creating = false }) { name, password ->
            creating = false
            actions.createCertificate(name, password)
        }
    }
    if (removing) {
        ConfirmDialog(
            stringResource(R.string.remove_certificate_title), stringResource(R.string.remove_certificate_text), stringResource(R.string.remove_certificate),
            onDismiss = { removing = false },
            onConfirm = {
                removing = false
                actions.removeCertificate()
            },
        )
    }
}

@Composable
private fun CreateCertificateDialog(onDismiss: () -> Unit, onCreate: (String, String) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    // Not saveable: a password has no place in the state Android stores for a stopped app.
    var password by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    val ready = name.isNotBlank() && password.length >= MIN_PASSWORD && password == again
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.create_certificate)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.create_certificate_text), style = MaterialTheme.typography.bodyMedium)
                NameField(name, { name = it }, onDone = { })
                PasswordField(password, { password = it }, stringResource(R.string.password), stringResource(R.string.password_length, MIN_PASSWORD))
                PasswordField(
                    again, { again = it }, stringResource(R.string.password_again),
                    if (again.isNotEmpty() && again != password) stringResource(R.string.password_differs) else null, isError = again.isNotEmpty() && again != password,
                )
            }
        },
        confirmButton = { TextButton(onClick = { onCreate(name.trim(), password) }, enabled = ready) { Text(stringResource(R.string.create)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** The page with the signature on it, which follows a drag and jumps to a tap. */
@Composable
private fun PageWithSignature(
    size: PageSize, index: Int, place: Place?, drawing: Drawing?, signer: String?, onMove: (Float, Float) -> Unit, actions: SignActions, modifier: Modifier,
) {
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val wide = minOf(maxWidth, maxHeight * size.aspectRatio)
        val high = wide / size.aspectRatio
        val pixels = with(LocalDensity.current) { maxWidth.roundToPx() }
        var picture by remember(index) { mutableStateOf<ImageBitmap?>(null) }
        LaunchedEffect(index, pixels) { picture = actions.page(index, pixels) }
        val at by rememberUpdatedState(place)
        val move by rememberUpdatedState(onMove)
        val moveBy = { dx: Float, dy: Float -> at?.let { move(it.left + it.width / 2 + dx, it.top + it.height / 2 + dy) } }
        Box(
            Modifier.size(wide, high).background(Color.White)
                .pointerInput(Unit) { detectTapGestures { move(it.x / this.size.width, it.y / this.size.height) } }
                .pointerInput(Unit) {
                    detectDragGestures { change, by ->
                        change.consume()
                        moveBy(by.x / this.size.width, by.y / this.size.height)
                    }
                },
        ) {
            val drawn = picture
            if (drawn == null) {
                CircularProgressIndicator(Modifier.align(Alignment.Center))
            } else {
                Image(drawn, stringResource(R.string.page_label, index + 1), contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
            }
            if (place != null) {
                val label = stringResource(R.string.signature_place)
                val moves = listOf(
                    stringResource(R.string.move_up) to Offset(0f, -STEP), stringResource(R.string.move_down) to Offset(0f, STEP),
                    stringResource(R.string.move_left) to Offset(-STEP, 0f), stringResource(R.string.move_right) to Offset(STEP, 0f),
                ).map { (name, by) -> CustomAccessibilityAction(name) { moveBy(by.x, by.y) != null } }
                SignaturePreview(
                    drawing, signer,
                    Modifier.offset(wide * place.left, high * place.top).size(wide * place.width, high * place.height)
                        .border(1.dp, MaterialTheme.colorScheme.primary).semantics {
                            contentDescription = label
                            customActions = moves
                        },
                )
            }
        }
    }
}

/** About how it will look: a digital signature adds the signer's name, and the date when it is made. */
@Composable
private fun SignaturePreview(drawing: Drawing?, signer: String?, modifier: Modifier) {
    BoxWithConstraints(modifier) {
        val textSize = with(LocalDensity.current) { (maxHeight / 6).coerceAtMost(16.dp).toSp() }
        Row {
            if (drawing != null) Canvas(Modifier.weight(1f).fillMaxHeight()) { ink(drawing) }
            if (signer != null) {
                Text(
                    stringResource(R.string.signed_by, signer), Modifier.weight(1f).padding(2.dp), color = Color.Black, fontSize = textSize,
                    lineHeight = textSize * 1.2f,
                )
            }
        }
    }
}

/** The drawing as large as fits, in the middle, as the PDF core places it. */
private fun DrawScope.ink(drawing: Drawing) {
    val scale = minOf(size.width / (drawing.width + INK_WIDTH), size.height / (drawing.height + INK_WIDTH))
    val left = size.width / 2 - (drawing.left + drawing.width / 2) * scale
    val top = size.height / 2 - (drawing.top + drawing.height / 2) * scale
    drawing.strokes.forEach { stroke(it, scale, left, top) }
}

private fun DrawScope.stroke(points: List<InkPoint>, scale: Float, left: Float = 0f, top: Float = 0f) {
    val path = Path()
    points.forEachIndexed { i, p ->
        val (x, y) = Offset(p.x * scale + left, p.y * scale + top)
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        // A dot: a line that goes nowhere, which the round ends show.
        if (points.size == 1) path.lineTo(x, y)
    }
    drawPath(path, Color.Black, style = Stroke(scale * INK_WIDTH, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

@Composable
private fun DrawDialog(onDismiss: () -> Unit, onDone: (Drawing) -> Unit) {
    val strokes = remember { mutableStateListOf<List<InkPoint>>() }
    val drawing = Drawing(strokes.toList())
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(16.dp)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.draw_signature), style = MaterialTheme.typography.titleLarge)
                val label = stringResource(R.string.draw_here)
                Canvas(
                    Modifier.fillMaxWidth().aspectRatio(1.6f).background(Color.White, RoundedCornerShape(8.dp)).border(1.dp, Color.Gray, RoundedCornerShape(8.dp))
                        .semantics { contentDescription = label }
                        .pointerInput(Unit) {
                            fun point(at: Offset) = InkPoint((at.x / size.width).coerceIn(0f, 1f), at.y.coerceIn(0f, size.height.toFloat()) / size.width)
                            awaitEachGesture {
                                val down = awaitFirstDown()
                                down.consume()
                                strokes += listOf(point(down.position))
                                val index = strokes.lastIndex
                                while (true) {
                                    val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                    change.consume()
                                    // Clear can't be pressed meanwhile, but the pad can be left.
                                    val before = strokes.getOrNull(index) ?: break
                                    val next = point(change.position)
                                    if (next != before.last()) strokes[index] = before + next
                                    if (!change.pressed) break
                                }
                            }
                        },
                ) {
                    drawLine(Color.LightGray, Offset(size.width * 0.08f, size.height * 0.75f), Offset(size.width * 0.92f, size.height * 0.75f), 1.dp.toPx())
                    strokes.forEach { stroke(it, size.width) }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
                    TextButton(onClick = strokes::clear, enabled = strokes.isNotEmpty()) { Text(stringResource(R.string.clear)) }
                    TextButton(onClick = { onDone(drawing) }, enabled = drawing.isUsable) { Text(stringResource(R.string.use_signature)) }
                }
            }
        }
    }
}
