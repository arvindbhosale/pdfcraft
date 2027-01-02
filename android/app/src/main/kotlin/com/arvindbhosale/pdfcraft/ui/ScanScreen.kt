package com.arvindbhosale.pdfcraft.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddAPhoto
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.RotateRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.arvindbhosale.pdfcraft.R
import com.arvindbhosale.pdfcraft.core.PaperSize
import com.arvindbhosale.pdfcraft.core.ScanFilter
import com.arvindbhosale.pdfcraft.data.ScanPage

class ScanActions(
    val addPages: () -> Unit,
    val setFilter: (Int, ScanFilter) -> Unit,
    val useEverywhere: (ScanFilter) -> Unit,
    val turn: (Int) -> Unit,
    val remove: (Int) -> Unit,
    val save: (String, PaperSize) -> Unit,
    val discard: () -> Unit,
    /** The page with a look applied, its longest side about this many pixels. */
    val preview: suspend (ScanPage, ScanFilter, Int) -> ImageBitmap?,
)

private const val PREVIEW_SIDE = 2000
private const val SAMPLE_SIDE = 240

@Composable
private fun filterName(filter: ScanFilter) = stringResource(
    when (filter) {
        ScanFilter.Original -> R.string.filter_original
        ScanFilter.Clean -> R.string.filter_clean
        ScanFilter.Vivid -> R.string.filter_vivid
        ScanFilter.SharpBlack -> R.string.filter_sharp_black
        ScanFilter.SoftTone -> R.string.filter_soft
        ScanFilter.Vibrant -> R.string.filter_vibrant
        ScanFilter.Contrast -> R.string.filter_contrast
        ScanFilter.Brighten -> R.string.filter_brighten
        ScanFilter.FaintText -> R.string.filter_faint
        ScanFilter.Greyscale -> R.string.filter_greyscale
        ScanFilter.ContrastBw -> R.string.filter_contrast_bw
        ScanFilter.BlackWhite -> R.string.filter_bw
    },
)

/** `askDiscard` is raised by the system's Back too, so it lives with the caller. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScanScreen(pages: List<ScanPage>, suggestedName: String, busy: Boolean, askDiscard: Boolean, setAskDiscard: (Boolean) -> Unit, actions: ScanActions) {
    var chosen by rememberSaveable { mutableIntStateOf(0) }
    var saving by rememberSaveable { mutableStateOf(false) }
    val index = chosen.coerceIn(0, (pages.size - 1).coerceAtLeast(0))
    val page = pages.getOrNull(index) ?: return
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.new_scan)) },
                navigationIcon = { BackAction { setAskDiscard(true) } },
                actions = {
                    IconAction(Icons.Default.RotateRight, stringResource(R.string.turn_page)) { actions.turn(index) }
                    IconAction(Icons.Default.Delete, stringResource(R.string.remove_page)) { actions.remove(index) }
                    IconAction(Icons.Default.AddAPhoto, stringResource(R.string.add_pages), onClick = actions.addPages)
                },
            )
        },
    ) { inset ->
        Column(Modifier.padding(inset).fillMaxSize()) {
            Preview(page, index, pages.size, actions, Modifier.weight(1f))
            if (pages.size > 1) PageStrip(pages, index, actions) { chosen = it }
            Looks(page, actions) { actions.setFilter(index, it) }
            Row(Modifier.fillMaxWidth().padding(16.dp, 4.dp, 16.dp, 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    if (pages.any { it.filter != page.filter }) {
                        TextButton(onClick = { actions.useEverywhere(page.filter) }) { Text(stringResource(R.string.apply_to_all)) }
                    }
                }
                Button(onClick = { saving = true }, enabled = !busy) { Text(stringResource(R.string.save_scan)) }
            }
        }
    }
    if (saving) {
        SaveDialog(suggestedName, onDismiss = { saving = false }) { name, paper ->
            saving = false
            actions.save(name, paper)
        }
    }
    if (askDiscard) {
        ConfirmDialog(
            stringResource(R.string.discard_scan_title), stringResource(R.string.discard_scan_text), stringResource(R.string.discard),
            onDismiss = { setAskDiscard(false) },
            onConfirm = {
                setAskDiscard(false)
                actions.discard()
            },
        )
    }
}

@Composable
private fun Preview(page: ScanPage, index: Int, count: Int, actions: ScanActions, modifier: Modifier) {
    // The last picture stays while the next look is worked out, instead of a flash of nothing.
    val picture by produceState<Pair<ScanPage, ImageBitmap?>?>(null, page) { value = page to actions.preview(page, page.filter, PREVIEW_SIDE) }
    val shown = picture
    Box(modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant).padding(12.dp), contentAlignment = Alignment.Center) {
        val label = stringResource(R.string.page_of, index + 1, count)
        val drawn = shown?.second?.takeIf { shown.first.id == page.id }
        if (drawn != null) Image(drawn, contentDescription = label, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        if (shown?.first != page) CircularProgressIndicator()
        if (count > 1) {
            Text(
                label, style = MaterialTheme.typography.labelMedium, color = Color.White,
                modifier = Modifier.align(Alignment.BottomCenter).background(Color(0xB3000000), RoundedCornerShape(12.dp)).padding(12.dp, 4.dp),
            )
        }
    }
}

@Composable
private fun Sample(picture: ImageBitmap?, chosen: Boolean, modifier: Modifier) {
    val shape = RoundedCornerShape(8.dp)
    val edge = if (chosen) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, shape) else Modifier.border(1.dp, MaterialTheme.colorScheme.outline, shape)
    Box(modifier.clip(shape).background(MaterialTheme.colorScheme.surfaceVariant).then(edge)) {
        if (picture != null) Image(picture, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().padding(if (chosen) 3.dp else 1.dp))
    }
}

@Composable
private fun PageStrip(pages: List<ScanPage>, chosen: Int, actions: ScanActions, choose: (Int) -> Unit) {
    LazyRow(contentPadding = PaddingValues(16.dp, 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        itemsIndexed(pages, key = { _, page -> page.id }) { i, page ->
            val picture by produceState<ImageBitmap?>(null, page) { value = actions.preview(page, page.filter, SAMPLE_SIDE) }
            val label = stringResource(R.string.page_label, i + 1)
            Sample(picture, i == chosen, Modifier.size(48.dp, 64.dp).selectable(i == chosen, role = Role.Tab) { choose(i) }.semantics { contentDescription = label })
        }
    }
}

@Composable
private fun Looks(page: ScanPage, actions: ScanActions, choose: (ScanFilter) -> Unit) {
    LazyRow(contentPadding = PaddingValues(16.dp, 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        items(ScanFilter.entries, key = { it.argument }) { filter ->
            val picture by produceState<ImageBitmap?>(null, page.id, page.quarterTurns) { value = actions.preview(page, filter, SAMPLE_SIDE) }
            val chosen = filter == page.filter
            Column(
                Modifier.width(76.dp).selectable(chosen, role = Role.RadioButton) { choose(filter) },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Sample(picture, chosen, Modifier.fillMaxWidth().height(76.dp))
                Text(
                    filterName(filter), style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center, maxLines = 2,
                    color = if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun SaveDialog(suggestedName: String, onDismiss: () -> Unit, onSave: (String, PaperSize) -> Unit) {
    var name by rememberSaveable { mutableStateOf(suggestedName) }
    var paper by rememberSaveable { mutableStateOf(PaperSize.A4) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.save_scan)) },
        text = {
            Column {
                NameField(name, { name = it }, onDone = { if (name.isNotBlank()) onSave(name, paper) })
                Text(stringResource(R.string.paper_size), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 16.dp))
                ChoiceRow(stringResource(R.string.paper_a4), paper == PaperSize.A4) { paper = PaperSize.A4 }
                ChoiceRow(stringResource(R.string.paper_letter), paper == PaperSize.Letter) { paper = PaperSize.Letter }
                ChoiceRow(stringResource(R.string.paper_fit), paper == PaperSize.Fit) { paper = PaperSize.Fit }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(name, paper) }, enabled = name.isNotBlank()) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
