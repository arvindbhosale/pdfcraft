package com.arvindbhosale.pdfcraft.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoFixNormal
import androidx.compose.material.icons.filled.BorderColor
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Draw
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.Undo
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.arvindbhosale.pdfcraft.R
import com.arvindbhosale.pdfcraft.core.PageSize
import com.arvindbhosale.pdfcraft.data.Area
import com.arvindbhosale.pdfcraft.data.InkPoint
import com.arvindbhosale.pdfcraft.data.PageEdit
import com.arvindbhosale.pdfcraft.data.Paragraph
import kotlin.math.roundToInt

class EditActions(
    val back: () -> Unit,
    val add: (PageEdit) -> Unit,
    val undo: () -> Unit,
    val save: () -> Unit,
    /** A page with the changes made so far, drawn this many pixels wide, or null when it can't be. */
    val page: suspend (Int, Int) -> ImageBitmap?,
    /** The text on a page that can be changed, or null when it can't be read. */
    val paragraphs: suspend (Int) -> List<Paragraph>?,
)

private enum class Mode(@param:StringRes val title: Int, @param:StringRes val hint: Int, val icon: ImageVector) {
    Change(R.string.edit_text, R.string.edit_text_hint, Icons.Default.EditNote),
    Write(R.string.edit_write, R.string.edit_write_hint, Icons.Default.TextFields),
    Pen(R.string.edit_pen, R.string.edit_pen_hint, Icons.Default.Draw),
    Highlight(R.string.edit_highlight, R.string.edit_highlight_hint, Icons.Default.BorderColor),
    Erase(R.string.edit_erase, R.string.edit_erase_hint, Icons.Default.AutoFixNormal),
}

/** The last, white, is for writing on dark pictures. */
internal val INKS = listOf(
    0xFF000000.toInt() to R.string.colour_black, 0xFF1A4FC4.toInt() to R.string.colour_blue, 0xFFC62828.toInt() to R.string.colour_red, 0xFF1B7A33.toInt() to R.string.colour_green,
    0xFFFFFFFF.toInt() to R.string.colour_white,
)
private val MARKERS = listOf(
    0xFFFFEB3B.toInt() to R.string.colour_yellow, 0xFF8BE36B.toInt() to R.string.colour_green, 0xFFFF8AC4.toInt() to R.string.colour_pink, 0xFF6EC6FF.toInt() to R.string.colour_blue,
)
private const val MAX_ZOOM = 6f

/** Wider than this a page's picture alone would take over 30 MB. */
private const val MAX_WIDTH = 2400

/** How see-through the highlighter is while the page isn't redrawn yet. */
private const val MARKER_ALPHA = 0.4f

/** How far beside a paragraph a finger may land, in parts of the page. */
private const val REACH = 0.02f

/** Between a text and its frame. */
private val FRAME = 3.dp

/** The text being written or changed. `paragraph` is null for new text at (`x`, `y`). */
private class Draft(val paragraph: Paragraph?, val x: Float, val y: Float)

/**
 * Change the pages of a document. `edits` are all the changes asked for; the first `applied` of
 * them are in the pictures `actions.page` gives, and the others are drawn over the page meanwhile.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditScreen(name: String, pages: List<PageSize>, firstPage: Int, edits: List<PageEdit>, applied: List<PageEdit>, busy: Boolean, actions: EditActions) {
    var mode by rememberSaveable { mutableStateOf(Mode.Change) }
    var page by rememberSaveable { mutableIntStateOf(firstPage.coerceIn(pages.indices)) }
    var ink by rememberSaveable { mutableIntStateOf(INKS[0].first) }
    var marker by rememberSaveable { mutableIntStateOf(MARKERS[0].first) }
    var penWidth by rememberSaveable { mutableFloatStateOf(2f) }
    var markerWidth by rememberSaveable { mutableFloatStateOf(14f) }
    var draft by remember { mutableStateOf<Draft?>(null) }
    var found by remember { mutableStateOf<List<Paragraph>?>(null) }
    val settled = edits == applied
    LaunchedEffect(page, applied, mode) {
        // Numbers of an earlier state would name the wrong text.
        found = null
        if (mode == Mode.Change) found = actions.paragraphs(page)
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { BackAction(actions.back) },
                actions = {
                    IconAction(Icons.Default.Undo, stringResource(R.string.undo), enabled = edits.isNotEmpty() && !busy, onClick = actions.undo)
                    TextButton(onClick = actions.save, enabled = edits.isNotEmpty() && !busy) { Text(stringResource(R.string.save)) }
                },
            )
        },
    ) { inset ->
        Column(Modifier.padding(inset).fillMaxSize()) {
            EditablePage(
                pages[page], page, mode, edits.filterIndexed { i, edit -> i >= applied.size && edit.page == page }, applied, found.orEmpty().takeIf { settled && !busy }, busy,
                color = if (mode == Mode.Highlight) marker else ink, lineWidth = if (mode == Mode.Highlight) markerWidth else penWidth, actions, onDraft = { draft = it },
                Modifier.weight(1f).fillMaxWidth(),
            )
            // Kept in the layout, so that the page doesn't jump with every change.
            Box(Modifier.fillMaxWidth().height(4.dp)) { if (!settled || mode == Mode.Change && found == null) LinearProgressIndicator(Modifier.fillMaxWidth()) }
            if (pages.size > 1) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                    IconAction(Icons.Default.ChevronLeft, stringResource(R.string.previous_page), enabled = page > 0) { page-- }
                    Text(stringResource(R.string.page_of, page + 1, pages.size), style = MaterialTheme.typography.labelLarge)
                    IconAction(Icons.Default.ChevronRight, stringResource(R.string.next_page), enabled = page < pages.lastIndex) { page++ }
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp).selectableGroup()) {
                for (each in Mode.entries) ModeTab(each, mode == each, Modifier.weight(1f)) { mode = each }
            }
            // The same height for every tool, so that the page stays where it is.
            Column(Modifier.fillMaxWidth().heightIn(min = 92.dp)) {
                val noText = mode == Mode.Change && settled && found?.isEmpty() == true
                Text(
                    stringResource(if (noText) R.string.edit_no_text else mode.hint), Modifier.padding(16.dp, 4.dp), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                when (mode) {
                    Mode.Pen -> LineChoices(INKS, ink, { ink = it }, penWidth, { penWidth = it }, 0.5f..12f)
                    Mode.Highlight -> LineChoices(MARKERS, marker, { marker = it }, markerWidth, { markerWidth = it }, 6f..36f)
                    else -> Unit
                }
            }
        }
    }
    draft?.let { on ->
        TextDialog(on.paragraph, ink, onDismiss = { draft = null }) { text, size, color, bold ->
            draft = null
            val old = on.paragraph
            if (old == null) {
                ink = color
                // The finger points at the middle of the line, not at its top.
                val top = (on.y - size / 2 / pages[page].height).coerceIn(0f, 1f)
                actions.add(PageEdit.Write(page, on.x, top, text, size, color, bold))
            } else {
                val newSize = size.takeIf { it != old.shownSize }
                val newColor = color.takeIf { it != old.color }
                if (text != old.text || newSize != null || newColor != null) actions.add(PageEdit.Retype(page, old.block, old.text, text, newSize, newColor))
            }
        }
    }
}

@Composable
private fun ModeTab(mode: Mode, chosen: Boolean, modifier: Modifier, onChoose: () -> Unit) {
    val color = if (chosen) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        modifier.padding(2.dp).clip(RoundedCornerShape(12.dp)).background(if (chosen) MaterialTheme.colorScheme.primary else Color.Transparent)
            .selectable(chosen, role = Role.Tab, onClick = onChoose).padding(2.dp, 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(mode.icon, contentDescription = null, tint = color)
        Text(stringResource(mode.title), color = color, style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center)
    }
}

@Composable
private fun LineChoices(colours: List<Pair<Int, Int>>, colour: Int, onColour: (Int) -> Unit, width: Float, onWidth: (Float) -> Unit, range: ClosedFloatingPointRange<Float>) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Colours(colours, colour, onColour)
        val label = stringResource(R.string.line_width)
        Slider(width, onWidth, Modifier.weight(1f).padding(start = 12.dp).semantics { contentDescription = label }, valueRange = range)
    }
}

@Composable
internal fun Colours(colours: List<Pair<Int, Int>>, chosen: Int?, onChoose: (Int) -> Unit) {
    Row {
        for ((colour, name) in colours) {
            val label = stringResource(name)
            Box(
                Modifier.size(40.dp).selectable(chosen == colour, role = Role.RadioButton) { onChoose(colour) }.semantics { contentDescription = label }.padding(4.dp)
                    .border(if (chosen == colour) 3.dp else 0.dp, if (chosen == colour) MaterialTheme.colorScheme.primary else Color.Transparent, CircleShape).padding(6.dp)
                    .background(Color(colour), CircleShape).border(1.dp, MaterialTheme.colorScheme.outline, CircleShape),
            )
        }
    }
}

/** The page under the finger. One finger uses the tool; two zoom and move the page. */
@Composable
private fun EditablePage(
    size: PageSize, index: Int, mode: Mode, waiting: List<PageEdit>, applied: List<PageEdit>, paragraphs: List<Paragraph>?, busy: Boolean, color: Int, lineWidth: Float, actions: EditActions,
    onDraft: (Draft) -> Unit, modifier: Modifier,
) {
    BoxWithConstraints(modifier.background(MaterialTheme.colorScheme.surfaceVariant).clipToBounds(), contentAlignment = Alignment.TopStart) {
        val density = LocalDensity.current
        val margin = 12.dp
        val wide = minOf(maxWidth - margin * 2, (maxHeight - margin * 2) * size.aspectRatio)
        val high = wide / size.aspectRatio
        val pixels = with(density) { wide.toPx() }
        val home = with(density) { Offset((maxWidth - wide).toPx() / 2, (maxHeight - high).toPx() / 2) }
        val view = with(density) { Size(maxWidth.toPx(), maxHeight.toPx()) }
        val paper = Size(pixels, with(density) { high.toPx() })
        // Together: a page held close in the place of one that isn't would jump aside.
        var zoom by remember(index, home) { mutableFloatStateOf(1f) }
        var moved by remember(index, home) { mutableStateOf(home) }
        var picture by remember(index) { mutableStateOf<ImageBitmap?>(null) }
        var shown by remember(index) { mutableStateOf<List<PageEdit>?>(null) }
        var failed by remember(index) { mutableStateOf(false) }
        // Sharper once the page is held close, without redrawing it at every size on the way.
        val wanted = (pixels * if (zoom > 1.5f) 2 else 1).roundToInt().coerceIn(16, MAX_WIDTH)
        LaunchedEffect(index, wanted, applied) {
            val drawn = actions.page(index, wanted)
            if (drawn != null) {
                picture = drawn
                shown = applied
            }
            failed = drawn == null
        }

        fun onPage(at: Offset) = Offset((at.x - moved.x) / (paper.width * zoom), (at.y - moved.y) / (paper.height * zoom))
        fun zoomBy(by: Float, around: Offset, pan: Offset) {
            val next = (zoom * by).coerceIn(1f, MAX_ZOOM)
            val at = around - (around - moved) * (next / zoom) + pan
            zoom = next
            // The page fills the view, or is in its middle where it is smaller.
            fun keep(v: Float, length: Float, room: Float) = if (length <= room) (room - length) / 2 else v.coerceIn(room - length, 0f)
            moved = Offset(keep(at.x, paper.width * next, view.width), keep(at.y, paper.height * next, view.height))
        }

        // What the finger is drawing now: a line's points, or the two corners of an area.
        var line by remember(index, mode) { mutableStateOf<List<InkPoint>>(emptyList()) }

        fun finish() {
            val points = line
            line = emptyList()
            when (mode) {
                Mode.Pen, Mode.Highlight -> if (points.isNotEmpty()) actions.add(PageEdit.Draw(index, points, lineWidth, color, mode == Mode.Highlight))
                Mode.Erase -> if (points.size == 2) {
                    val area = Area.between(points[0].x, points[0].y, points[1].x, points[1].y)
                    // A touch by accident erases nothing.
                    if (area.width > 0.005f && area.height > 0.003f) actions.add(PageEdit.Erase(index, area, picture?.paperAround(area) ?: Color.White.value.toInt()))
                }
                Mode.Change, Mode.Write -> Unit
            }
        }

        fun tapped(at: Offset) {
            if (at.x !in 0f..1f || at.y !in 0f..1f) return
            when (mode) {
                Mode.Change -> paragraphs?.let { Paragraph.at(it, at.x, at.y, REACH) }?.let { onDraft(Draft(it, at.x, at.y)) }
                Mode.Write -> onDraft(Draft(null, at.x, at.y))
                else -> Unit
            }
        }

        fun started(at: Offset) {
            val point = InkPoint(at.x.coerceIn(0f, 1f), at.y.coerceIn(0f, 1f))
            val on = at.x in 0f..1f && at.y in 0f..1f
            line = if (on && (mode == Mode.Pen || mode == Mode.Highlight || mode == Mode.Erase)) listOf(point) else emptyList()
        }

        fun dragged(at: Offset) {
            if (line.isEmpty()) return
            val point = InkPoint(at.x.coerceIn(0f, 1f), at.y.coerceIn(0f, 1f))
            if (mode == Mode.Erase) line = listOf(line[0], point) else if (PageEdit.worthAdding(line, point)) line = line + point
        }
        // Lambdas, not `::started`: references to a local function are equal whatever it captured,
        // so the state would keep the first one, with the tool chosen then.
        val start by rememberUpdatedState { at: Offset -> started(at) }
        val drag by rememberUpdatedState { at: Offset -> dragged(at) }
        val end by rememberUpdatedState { finish() }
        val tap by rememberUpdatedState { at: Offset -> tapped(at) }
        val place by rememberUpdatedState { at: Offset -> onPage(at) }
        val change by rememberUpdatedState { by: Float, around: Offset, pan: Offset -> zoomBy(by, around, pan) }
        val draws by rememberUpdatedState(mode == Mode.Pen || mode == Mode.Highlight || mode == Mode.Erase)
        val usable by rememberUpdatedState(!busy)
        Box(
            Modifier.fillMaxSize().pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val uses = usable
                    if (uses) start(place(down.position))
                    var still = true
                    var two = false
                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.size > 1 && !two) {
                            // A second finger: what the first began was not meant as a line.
                            two = true
                            line = emptyList()
                        }
                        if (pressed.isEmpty()) break
                        val change1 = event.changes.firstOrNull { it.id == down.id }
                        if (change1 != null && (change1.position - down.position).getDistance() > viewConfiguration.touchSlop) still = false
                        if (two || !draws) {
                            if (two || !still) change(event.calculateZoom(), event.calculateCentroid(), event.calculatePan())
                        } else if (uses && change1 != null) {
                            drag(place(change1.position))
                        }
                        event.changes.forEach { it.consume() }
                    }
                    if (uses && !two) if (draws) end() else if (still) tap(place(down.position))
                }
            },
        ) {
            Box(
                Modifier.requiredSize(wide, high).graphicsLayer {
                    transformOrigin = TransformOrigin(0f, 0f)
                    scaleX = zoom
                    scaleY = zoom
                    translationX = moved.x
                    translationY = moved.y
                }.background(Color.White),
            ) {
                val drawn = picture
                if (drawn != null) {
                    val label = stringResource(R.string.page_label, index + 1)
                    val write = stringResource(R.string.edit_write)
                    Image(
                        drawn, label, contentScale = ContentScale.FillBounds,
                        modifier = Modifier.fillMaxSize().semantics {
                            // Without a finger on the page, new text starts near its middle.
                            if (mode == Mode.Write && !busy) onClick(write) { tapped(Offset(0.1f, 0.5f)).let { true } }
                        },
                    )
                } else if (failed) {
                    Text(stringResource(R.string.page_failed, index + 1), Modifier.align(Alignment.Center), color = Color.Black)
                } else {
                    CircularProgressIndicator(Modifier.align(Alignment.Center))
                }
                if (mode == Mode.Change) {
                    for (paragraph in paragraphs.orEmpty()) {
                        Box(
                            Modifier.offset(wide * paragraph.area.left - FRAME, high * paragraph.area.top - FRAME)
                                .requiredSize(wide * paragraph.area.width + FRAME * 2, high * paragraph.area.height + FRAME * 2)
                                .border(1.dp / zoom, MaterialTheme.colorScheme.primary).semantics {
                                    contentDescription = paragraph.text
                                    role = Role.Button
                                    onClick { onDraft(Draft(paragraph, 0f, 0f)).let { true } }
                                },
                        )
                    }
                }
                // Changes made but not in the picture yet, the ones being drawn into it included.
                val missing = (shown?.let { applied.drop(it.size) }.orEmpty().filter { it.page == index }) + waiting
                Canvas(Modifier.fillMaxSize()) {
                    val point = this.size.width / size.width.coerceAtLeast(1f)
                    for (edit in missing) {
                        when (edit) {
                            is PageEdit.Draw -> line(edit.points, edit.width * point, Color(edit.color), edit.highlight)
                            is PageEdit.Erase -> area(edit.area, Color(edit.color))
                            is PageEdit.Retype, is PageEdit.Write -> Unit
                        }
                    }
                    if (mode == Mode.Erase && line.size == 2) {
                        val area = Area.between(line[0].x, line[0].y, line[1].x, line[1].y)
                        area(area, Color(0x55C62828))
                        area(area, Color(0xFFC62828), Stroke(1.dp.toPx() / zoom))
                    } else if (mode != Mode.Erase && line.isNotEmpty()) {
                        line(line, lineWidth * point, Color(color), mode == Mode.Highlight)
                    }
                }
            }
        }
    }
}

private fun DrawScope.area(area: Area, color: Color, border: Stroke? = null) {
    val (at, over) = Offset(area.left * size.width, area.top * size.height) to Size(area.width * size.width, area.height * size.height)
    if (border == null) drawRect(color, at, over) else drawRect(color, at, over, style = border)
}

private fun DrawScope.line(points: List<InkPoint>, width: Float, color: Color, highlight: Boolean) {
    val path = Path()
    points.forEachIndexed { i, p ->
        val (x, y) = Offset(p.x * size.width, p.y * size.height)
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        // A dot: a line that goes nowhere, which the round ends show.
        if (points.size == 1) path.lineTo(x, y)
    }
    drawPath(path, color, if (highlight) MARKER_ALPHA else 1f, Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

/** The colour of the paper just outside `area`, which then looks as if nothing had been there. */
private fun ImageBitmap.paperAround(area: Area): Int {
    val left = (area.left * width).toInt().coerceIn(0, width - 1)
    val right = (area.right * width).toInt().coerceIn(left, width - 1)
    val top = (area.top * height).toInt().coerceIn(0, height - 1)
    val bottom = (area.bottom * height).toInt().coerceIn(top, height - 1)
    val across = IntSize(right - left + 1, 1)
    val down = IntSize(1, bottom - top + 1)
    val edges = listOf(IntSize(left, top) to across, IntSize(left, bottom) to across, IntSize(left, top) to down, IntSize(right, top) to down)
    return PageEdit.paper(
        edges.flatMap { (at, size) ->
            IntArray(size.width * size.height).also { readPixels(it, at.width, at.height, size.width, size.height) }.asList()
        },
    )
}

/** A size as the dialog shows it: sizes in a document can have many digits. */
private val Paragraph.shownSize get() = (size * 10).roundToInt() / 10f

@Composable
private fun TextDialog(old: Paragraph?, ink: Int, onDismiss: () -> Unit, onDone: (String, Float, Int, Boolean) -> Unit) {
    var text by rememberSaveable { mutableStateOf(old?.text.orEmpty()) }
    var sizeText by rememberSaveable { mutableStateOf((old?.shownSize ?: 14f).toString().removeSuffix(".0")) }
    var color by rememberSaveable { mutableIntStateOf(old?.color ?: ink) }
    var bold by rememberSaveable { mutableStateOf(false) }
    val size = sizeText.replace(',', '.').toFloatOrNull()?.takeIf { it in 1f..400f }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (old == null) R.string.edit_write else R.string.edit_text)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.text)) }, maxLines = 8)
                OutlinedTextField(
                    sizeText, { sizeText = it.take(6) }, label = { Text(stringResource(R.string.text_size)) }, singleLine = true, isError = size == null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                )
                // The document's own colour can be one that isn't offered; it stays unless another is chosen.
                Colours(INKS, color) { color = it }
                if (old == null) {
                    Row(Modifier.fillMaxWidth().toggleable(bold, role = Role.Checkbox) { bold = it }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(bold, null, Modifier.padding(end = 12.dp))
                        Text(stringResource(R.string.bold))
                    }
                } else {
                    TextButton(onClick = { onDone("", old.shownSize, old.color, false) }) { Text(stringResource(R.string.remove_text)) }
                }
            }
        },
        confirmButton = { TextButton(onClick = { size?.let { onDone(text, it, color, bold) } }, enabled = size != null && text.isNotBlank()) { Text(stringResource(R.string.ok)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
