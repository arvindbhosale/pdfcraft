package com.arvindbhosale.pdfcraft.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowForward
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.LowPriority
import androidx.compose.material.icons.filled.RotateRight
import androidx.compose.material.icons.filled.Undo
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomAppBar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.arvindbhosale.pdfcraft.R
import com.arvindbhosale.pdfcraft.data.PageOrder
import com.arvindbhosale.pdfcraft.data.PlacedPage

private const val PAGE_PIXELS = 300

/** All pages at a glance: tap to choose some, then move, turn or remove them. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PagesScreen(name: String, count: Int, busy: Boolean, actions: ToolActions) {
    // Every step, so that each can be undone; the last is what is shown.
    var steps by remember(count) { mutableStateOf(listOf(List(count) { PlacedPage(it) })) }
    var chosen by remember(count) { mutableStateOf(emptySet<Int>()) }
    var placing by remember { mutableStateOf(false) }
    val pages = steps.last()
    val any = chosen.isNotEmpty()

    fun change(next: List<PlacedPage>) {
        if (next != pages) steps = steps + listOf(next)
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { BackAction(actions.back) },
                actions = {
                    IconAction(Icons.Default.Undo, stringResource(R.string.undo), enabled = steps.size > 1) {
                        steps = steps.dropLast(1)
                        chosen = emptySet()
                    }
                    TextButton(onClick = { actions.arrange(pages) }, enabled = !busy && pages != steps.first()) { Text(stringResource(R.string.save)) }
                },
            )
        },
        bottomBar = {
            BottomAppBar(actions = {
                IconAction(Icons.Default.ArrowBack, stringResource(R.string.move_earlier), any) { change(PageOrder.shift(pages, chosen, -1)) }
                IconAction(Icons.Default.ArrowForward, stringResource(R.string.move_later), any) { change(PageOrder.shift(pages, chosen, 1)) }
                IconAction(Icons.Default.LowPriority, stringResource(R.string.move_to), any) { placing = true }
                IconAction(Icons.Default.RotateRight, stringResource(R.string.turn_page), any) { change(PageOrder.turn(pages, chosen)) }
                // A document needs a page.
                IconAction(Icons.Default.Delete, stringResource(R.string.remove_page), any && chosen.size < pages.size) {
                    change(PageOrder.remove(pages, chosen))
                    chosen = emptySet()
                }
            })
        },
    ) { inset ->
        Column(Modifier.padding(inset)) {
            Text(stringResource(R.string.pages_hint), Modifier.padding(16.dp, 0.dp, 16.dp, 8.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            LazyVerticalGrid(
                GridCells.Adaptive(104.dp), contentPadding = PaddingValues(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                itemsIndexed(pages, key = { _, it -> it.page }) { i, placed ->
                    PageCell(i, placed, placed.page in chosen, actions.page) { chosen = if (it) chosen + placed.page else chosen - placed.page }
                }
            }
        }
    }
    if (placing) {
        PositionDialog(pages.size, { placing = false }) {
            placing = false
            change(PageOrder.moveTo(pages, chosen, it - 1))
        }
    }
}

@Composable
private fun PageCell(index: Int, placed: PlacedPage, chosen: Boolean, load: suspend (Int, Int) -> ImageBitmap?, onChoose: (Boolean) -> Unit) {
    val loaded by produceState<Pair<Boolean, ImageBitmap?>>(false to null, placed.page) { value = true to load(placed.page, PAGE_PIXELS) }
    val label = stringResource(R.string.page_label, index + 1)
    Column(
        Modifier.clip(RoundedCornerShape(8.dp)).background(if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant)
            .toggleable(chosen, role = Role.Checkbox, onValueChange = onChoose).semantics(mergeDescendants = true) { contentDescription = label }.padding(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f), contentAlignment = Alignment.Center) {
            val (tried, picture) = loaded
            when {
                picture != null -> Image(picture, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().rotate(placed.quarterTurns * 90f))
                !tried -> CircularProgressIndicator()
            }
        }
        val now = "${index + 1}"
        Text(
            if (index == placed.page) now else stringResource(R.string.page_was, now, placed.page + 1), style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 4.dp),
            color = if (chosen) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun PositionDialog(count: Int, onDismiss: () -> Unit, onMove: (Int) -> Unit) {
    var text by remember { mutableStateOf("") }
    val position = text.toIntOrNull()?.takeIf { it in 1..count }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.move_to)) },
        text = {
            OutlinedTextField(
                text, { text = it.filter(Char::isDigit).take(6) }, label = { Text(stringResource(R.string.position, count)) }, singleLine = true, isError = text.isNotEmpty() && position == null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
        },
        confirmButton = { TextButton(onClick = { position?.let(onMove) }, enabled = position != null) { Text(stringResource(R.string.move)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
