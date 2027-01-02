package com.arvindbhosale.pdfcraft.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Draw
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.RotateRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.arvindbhosale.pdfcraft.NameStyle
import com.arvindbhosale.pdfcraft.R
import com.arvindbhosale.pdfcraft.core.SignatureCut
import com.arvindbhosale.pdfcraft.data.Area
import com.arvindbhosale.pdfcraft.data.Drawing
import com.arvindbhosale.pdfcraft.data.InkPoint
import com.arvindbhosale.pdfcraft.data.Signature
import com.arvindbhosale.pdfcraft.data.Signatures
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/** Longer than any name, and short enough to stay legible across a page. */
private const val MAX_NAME = 60

/** The smallest frame around a signature, in parts of the photo. */
private const val MIN_FRAME = 0.04f

private val BLACK = Color.Black

/** The signatures kept, the ways to add one, and the ink of the one in use. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SignatureTray(signatures: Signatures, busy: Boolean, actions: SignActions) {
    var drawing by rememberSaveable { mutableStateOf(false) }
    var typing by rememberSaveable { mutableStateOf(false) }
    var removing by rememberSaveable { mutableStateOf<String?>(null) }
    if (signatures.all.isNotEmpty()) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            signatures.all.forEachIndexed { i, signature ->
                val chosen = signature.id == signatures.chosenId
                val label = stringResource(R.string.signature_number, i + 1)
                val shape = RoundedCornerShape(8.dp)
                SignatureMark(
                    signature, actions.picture,
                    Modifier.size(112.dp, 56.dp).background(Color.White, shape)
                        .border(if (chosen) 3.dp else 1.dp, if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, shape)
                        .selectable(chosen, enabled = !busy, role = Role.RadioButton) { actions.choose(signature.id.takeIf { !chosen }) }
                        .semantics { contentDescription = label }.padding(8.dp),
                )
            }
        }
        signatures.chosen?.let { chosen ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                    if (chosen.inked) Colours(INKS.dropLast(1), chosen.color) { actions.color(chosen.id, it) }
                    if (chosen.inked && chosen.drawing == null) FilterChip(chosen.color == null, { actions.color(chosen.id, null) }, { Text(stringResource(R.string.own_colour)) })
                }
                IconAction(Icons.Default.Delete, stringResource(R.string.remove_signature), enabled = !busy) { removing = chosen.id }
            }
        }
    }
    Text(stringResource(R.string.add_signature), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelLarge)
    // In two rows where one is too short: a choice past the edge would not be found.
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AddChip(Icons.Default.Draw, stringResource(R.string.signature_draw), busy) { drawing = true }
        AddChip(Icons.Default.PhotoLibrary, stringResource(R.string.signature_import), busy, actions.choosePicture)
        AddChip(Icons.Default.PhotoCamera, stringResource(R.string.signature_photo), busy, actions.photograph)
        AddChip(Icons.Default.Keyboard, stringResource(R.string.signature_type), busy) { typing = true }
    }
    if (drawing) {
        DrawDialog(onDismiss = { drawing = false }) {
            drawing = false
            actions.addDrawing(it)
        }
    }
    if (typing) {
        TypeDialog(actions.typed, onDismiss = { typing = false }) { text, style ->
            typing = false
            actions.addTyped(text, style)
        }
    }
    removing?.let { id ->
        ConfirmDialog(
            stringResource(R.string.remove_signature_title), stringResource(R.string.remove_signature_text), stringResource(R.string.remove_certificate), onDismiss = { removing = null },
            onConfirm = {
                removing = null
                actions.remove(id)
            },
        )
    }
}

@Composable
private fun AddChip(icon: ImageVector, label: String, busy: Boolean, onClick: () -> Unit) =
    AssistChip(onClick, { Text(label) }, enabled = !busy, leadingIcon = { Icon(icon, contentDescription = null, Modifier.size(18.dp)) })

/** A signature as large as fits, in the middle, as the PDF core places it. */
@Composable
internal fun SignatureMark(signature: Signature, load: suspend (Signature) -> ImageBitmap?, modifier: Modifier) {
    val drawing = signature.drawing
    if (drawing != null) {
        Canvas(modifier) {
            val scale = minOf(size.width / (drawing.width + Drawing.INK_WIDTH), size.height / (drawing.height + Drawing.INK_WIDTH))
            val left = size.width / 2 - (drawing.left + drawing.width / 2) * scale
            val top = size.height / 2 - (drawing.top + drawing.height / 2) * scale
            drawing.strokes.forEach { stroke(it, scale, left, top, signature.color?.let(::Color) ?: BLACK) }
        }
        return
    }
    var picture by remember(signature.id) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(signature.id) { picture = load(signature) }
    Box(modifier, contentAlignment = Alignment.Center) {
        picture?.let { Image(it, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit, colorFilter = signature.color?.let { c -> ColorFilter.tint(Color(c)) }) }
    }
}

private fun DrawScope.stroke(points: List<InkPoint>, scale: Float, left: Float = 0f, top: Float = 0f, color: Color = BLACK) {
    val path = Path()
    points.forEachIndexed { i, p ->
        val (x, y) = Offset(p.x * scale + left, p.y * scale + top)
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        // A dot: a line that goes nowhere, which the round ends show.
        if (points.size == 1) path.lineTo(x, y)
    }
    drawPath(path, color, style = Stroke(scale * Drawing.INK_WIDTH, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

@Composable
private fun DrawDialog(onDismiss: () -> Unit, onDone: (Drawing) -> Unit) {
    val strokes = remember { mutableStateListOf<List<InkPoint>>() }
    val drawing = Drawing(strokes.toList())
    // As wide as the screen: a signature needs room.
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxWidth().padding(12.dp), shape = RoundedCornerShape(16.dp)) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { strokes.removeAt(strokes.lastIndex) }, enabled = strokes.isNotEmpty()) { Text(stringResource(R.string.undo)) }
                    TextButton(onClick = strokes::clear, enabled = strokes.isNotEmpty()) { Text(stringResource(R.string.clear)) }
                    Box(Modifier.weight(1f))
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
                    TextButton(onClick = { onDone(drawing) }, enabled = drawing.isUsable) { Text(stringResource(R.string.use_signature)) }
                }
            }
        }
    }
}

@Composable
private fun TypeDialog(render: suspend (String, NameStyle) -> ImageBitmap?, onDismiss: () -> Unit, onDone: (String, NameStyle) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    var style by rememberSaveable { mutableStateOf(NameStyle.Script) }
    val name = text.trim()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.type_signature)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(text, { text = it.replace('\n', ' ').take(MAX_NAME) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.your_name)) }, singleLine = true)
                if (name.isNotEmpty()) {
                    NameStyle.entries.forEachIndexed { i, each ->
                        var picture by remember { mutableStateOf<ImageBitmap?>(null) }
                        LaunchedEffect(name) { picture = render(name, each) }
                        val label = stringResource(R.string.style_number, i + 1)
                        val shape = RoundedCornerShape(8.dp)
                        Box(
                            Modifier.fillMaxWidth().height(64.dp).background(Color.White, shape)
                                .border(if (style == each) 3.dp else 1.dp, if (style == each) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, shape)
                                .selectable(style == each, role = Role.RadioButton) { style = each }.semantics { contentDescription = label }.padding(12.dp),
                            contentAlignment = Alignment.Center,
                        ) { picture?.let { Image(it, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) } }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onDone(name, style) }, enabled = name.isNotEmpty()) { Text(stringResource(R.string.use_signature)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

class ImportActions(
    /** The photo turned this many quarters clockwise. */
    val photo: suspend (Int) -> ImageBitmap?,
    /** What would be taken: turn, frame (null to look for the signature), strength of faint ink, and whether the picture stays as it is. */
    val cut: suspend (Int, Area?, Int, Boolean) -> SignatureCut?,
    val picture: suspend (SignatureCut) -> ImageBitmap?,
    val use: (SignatureCut, Boolean) -> Unit,
    val cancel: () -> Unit,
)

/** All that decides what is taken from a photo. */
private data class CutChoice(val turn: Int, val frame: Area?, val strength: Int, val keep: Boolean)

/** Take a signature from a photo: it is found and freed from the paper, and the person can correct how. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SignatureImportScreen(busy: Boolean, actions: ImportActions) {
    var choice by remember { mutableStateOf(CutChoice(0, null, 50, false)) }
    var moving by remember { mutableStateOf(false) }
    var photo by remember { mutableStateOf<Pair<Int, ImageBitmap>?>(null) }
    var cut by remember { mutableStateOf<SignatureCut?>(null) }
    var result by remember { mutableStateOf<ImageBitmap?>(null) }
    /** The choice that `cut` answers. */
    var answered by remember { mutableStateOf<CutChoice?>(null) }
    LaunchedEffect(choice.turn, choice.frame == null) {
        // Until the first answer the photo can still turn by itself.
        if (choice.frame != null) actions.photo(choice.turn)?.let { photo = choice.turn to it }
    }
    LaunchedEffect(choice, moving) {
        if (moving || choice == answered) return@LaunchedEffect
        // A slider gives many values on its way.
        if (answered != null) delay(250)
        val wanted = choice
        val found = actions.cut(wanted.turn, wanted.frame, wanted.strength, wanted.keep)
        cut = found
        result = found?.let { actions.picture(it) }
        // The frame that was found is the one to go on with; it gives the same answer.
        if (found != null && wanted.frame == null) choice = wanted.copy(turn = found.turn, frame = found.frame)
        // One that failed is not tried again by itself.
        answered = choice
    }
    val settled = answered == choice && !moving
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.import_signature)) },
                navigationIcon = { IconAction(Icons.Default.Close, stringResource(R.string.cancel), onClick = actions.cancel) },
                actions = {
                    IconAction(Icons.Default.RotateRight, stringResource(R.string.turn_photo), enabled = choice.frame != null && !busy) {
                        // The frame turns with the photo.
                        choice = choice.copy(turn = (choice.turn + 1) % 4, frame = choice.frame?.let { Area(1 - it.bottom, it.left, 1 - it.top, it.right) })
                    }
                    Button(onClick = { cut?.let { actions.use(it, choice.keep) } }, enabled = settled && cut?.picture != null && !busy, modifier = Modifier.padding(end = 8.dp)) {
                        Text(stringResource(R.string.use_signature))
                    }
                },
            )
        },
    ) { inset ->
        Column(Modifier.padding(inset).fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
                val shown = photo
                val frame = choice.frame
                if (shown != null && shown.first == choice.turn && frame != null) {
                    FramedPhoto(shown.second, frame, onMoving = { moving = it }) { choice = choice.copy(frame = it) }
                } else if (!settled || frame != null) {
                    CircularProgressIndicator()
                }
            }
            Box(Modifier.fillMaxWidth().height(4.dp)) { if (!settled) LinearProgressIndicator(Modifier.fillMaxWidth()) }
            Column(Modifier.fillMaxWidth().padding(16.dp, 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.import_signature_text), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                val shape = RoundedCornerShape(8.dp)
                Box(Modifier.fillMaxWidth().height(96.dp).background(Color.White, shape).border(1.dp, Color.Gray, shape).padding(8.dp), contentAlignment = Alignment.Center) {
                    val picture = result
                    if (picture != null) {
                        Image(picture, stringResource(R.string.signature_result), Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                    } else if (settled) {
                        Text(stringResource(R.string.no_ink), color = Color.Black, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                Row(
                    Modifier.fillMaxWidth().toggleable(!choice.keep, enabled = choice.frame != null, role = Role.Switch) { choice = choice.copy(keep = !it) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.remove_paper), Modifier.weight(1f))
                    Switch(!choice.keep, null)
                }
                if (!choice.keep) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val label = stringResource(R.string.faint_ink)
                        Text(label, Modifier.padding(end = 12.dp))
                        Slider(
                            choice.strength.toFloat(), { choice = choice.copy(strength = it.roundToInt()) }, Modifier.weight(1f).semantics { contentDescription = label },
                            enabled = choice.frame != null, valueRange = 0f..100f,
                        )
                    }
                }
                TextButton(onClick = { choice = choice.copy(frame = Area(0f, 0f, 1f, 1f)) }, enabled = choice.frame != null) { Text(stringResource(R.string.whole_photo)) }
            }
        }
    }
}

/** The photo with a frame whose corners and middle can be dragged. */
@Composable
private fun FramedPhoto(photo: ImageBitmap, frame: Area, onMoving: (Boolean) -> Unit, onFrame: (Area) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
        val ratio = photo.width.toFloat() / photo.height
        val wide = minOf(maxWidth, maxHeight * ratio)
        val reach = with(LocalDensity.current) { 32.dp.toPx() }
        val now by rememberUpdatedState(frame)
        val move by rememberUpdatedState(onFrame)
        val moving by rememberUpdatedState(onMoving)
        val label = stringResource(R.string.signature_frame)
        val line = MaterialTheme.colorScheme.primary
        Box(
            Modifier.size(wide, wide / ratio).pointerInput(photo) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val from = now
                    val at = down.position
                    fun near(edge: Float, length: Int, v: Float) = abs(edge * length - v)
                    val left = near(from.left, size.width, at.x)
                    val right = near(from.right, size.width, at.x)
                    val top = near(from.top, size.height, at.y)
                    val bottom = near(from.bottom, size.height, at.y)
                    val inside = from.distance(at.x / size.width, at.y / size.height) == 0f
                    // A corner is taken by both its edges; away from the corners the whole frame moves.
                    val corner = minOf(left, right) < reach && minOf(top, bottom) < reach
                    if (!corner && !inside) return@awaitEachGesture
                    down.consume()
                    moving(true)
                    while (true) {
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        change.consume()
                        val dx = (change.position.x - at.x) / size.width
                        val dy = (change.position.y - at.y) / size.height
                        move(if (corner) from.stretched(left < right, top < bottom, dx, dy) else from.shifted(dx, dy))
                        if (!change.pressed) break
                    }
                    moving(false)
                }
            }.semantics { contentDescription = label },
        ) {
            Image(photo, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
            Canvas(Modifier.fillMaxSize()) {
                val at = Offset(frame.left * size.width, frame.top * size.height)
                val over = Size(frame.width * size.width, frame.height * size.height)
                val shade = Color(0x80000000)
                drawRect(shade, Offset.Zero, Size(size.width, at.y))
                drawRect(shade, Offset(0f, at.y + over.height), Size(size.width, size.height - at.y - over.height))
                drawRect(shade, Offset(0f, at.y), Size(at.x, over.height))
                drawRect(shade, Offset(at.x + over.width, at.y), Size(size.width - at.x - over.width, over.height))
                drawRect(line, at, over, style = Stroke(2.dp.toPx()))
                for (x in listOf(at.x, at.x + over.width)) for (y in listOf(at.y, at.y + over.height)) drawCircle(line, 8.dp.toPx(), Offset(x, y))
            }
        }
    }
}

private fun Area.stretched(fromLeft: Boolean, fromTop: Boolean, dx: Float, dy: Float) = Area(
    if (fromLeft) (left + dx).coerceIn(0f, right - MIN_FRAME) else left, if (fromTop) (top + dy).coerceIn(0f, bottom - MIN_FRAME) else top,
    if (fromLeft) right else (right + dx).coerceIn(left + MIN_FRAME, 1f), if (fromTop) bottom else (bottom + dy).coerceIn(top + MIN_FRAME, 1f),
)

private fun Area.shifted(dx: Float, dy: Float): Area {
    val x = dx.coerceIn(-left, 1 - right)
    val y = dy.coerceIn(-top, 1 - bottom)
    return Area(left + x, top + y, right + x, bottom + y)
}
