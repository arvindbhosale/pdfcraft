package com.arvindbhosale.pdfcraft.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.arvindbhosale.pdfcraft.R
import com.arvindbhosale.pdfcraft.data.Document
import com.arvindbhosale.pdfcraft.data.Library
import com.arvindbhosale.pdfcraft.data.SortOrder

/** The search field in place of the top bar. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchBar(text: String, onChange: (String) -> Unit, close: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    TopAppBar(
        title = {
            TextField(
                text, onChange, Modifier.fillMaxWidth().focusRequester(focus), placeholder = { Text(stringResource(R.string.search_hint)) }, singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                colors = TextFieldDefaults.colors(focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent),
            )
        },
        navigationIcon = { BackAction(close) },
    )
}

/** Pick one of a few actions. */
@Composable
fun ChoiceDialog(title: String, items: List<MenuItem>, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                for (item in items) Text(item.label, Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = item.action).padding(vertical = 14.dp))
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun NewLabel(label: String, onAdd: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    val add = {
        Library.cleanLabel(text)?.let(onAdd)
        text = ""
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            text, { text = it }, Modifier.weight(1f), label = { Text(label) }, singleLine = true, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { add() }),
        )
        IconAction(Icons.Default.Add, stringResource(R.string.add), enabled = text.isNotBlank(), onClick = add)
    }
}

/** Tags of `documents`: ticked when all have it, in between when some do. Untouched ones stay as they are. */
@Composable
fun TagsDialog(documents: List<Document>, all: List<Document>, onSave: (add: Set<String>, remove: Set<String>) -> Unit, onDismiss: () -> Unit) {
    var add by remember { mutableStateOf(emptySet<String>()) }
    var remove by remember { mutableStateOf(emptySet<String>()) }
    val known = remember(all) { all.flatMap { it.tags }.toSet() }
    val tags = (known + add).sortedWith(Library.BY_NAME)
    val tooMany = documents.any { (it.tags - remove + add).distinct().size > Library.MAX_TAGS }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.tags)) },
        text = {
            Column {
                NewLabel(stringResource(R.string.new_tag)) {
                    add = add + it
                    remove = remove - it
                }
                if (tooMany) Text(stringResource(R.string.too_many_tags, Library.MAX_TAGS), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                    for (tag in tags) {
                        val with = documents.count { tag in it.tags }
                        val state = when {
                            tag in add || tag !in remove && with == documents.size -> ToggleableState.On
                            tag in remove || with == 0 -> ToggleableState.Off
                            else -> ToggleableState.Indeterminate
                        }
                        val toggle = {
                            if (state == ToggleableState.On) {
                                add = add - tag
                                remove = remove + tag
                            } else {
                                add = add + tag
                                remove = remove - tag
                            }
                        }
                        Row(Modifier.fillMaxWidth().triStateToggleable(state, role = Role.Checkbox, onClick = toggle).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            TriStateCheckbox(state, onClick = null, Modifier.padding(end = 12.dp))
                            Text(tag)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(add, remove) }, enabled = !tooMany) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
fun MoveDialog(documents: List<Document>, folders: List<String>, onMove: (String?) -> Unit, onDismiss: () -> Unit) {
    val now = documents.map { it.folder }.distinct()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.move_to_folder)) },
        text = {
            Column {
                NewLabel(stringResource(R.string.new_folder), onMove)
                Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()).padding(top = 8.dp)) {
                    for (folder in listOf(null) + folders) ChoiceRow(folder ?: stringResource(R.string.no_folder), now == listOf(folder)) { onMove(folder) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
fun ArrangeDialog(sort: SortOrder, grid: Boolean, onSave: (SortOrder, Boolean) -> Unit, onDismiss: () -> Unit) {
    var newSort by rememberSaveable { mutableStateOf(sort) }
    var newGrid by rememberSaveable { mutableStateOf(grid) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.sort_and_view)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                for (order in SortOrder.entries) {
                    val label = when (order) {
                        SortOrder.Newest -> R.string.sort_newest
                        SortOrder.Oldest -> R.string.sort_oldest
                        SortOrder.Name -> R.string.sort_name
                        SortOrder.Largest -> R.string.sort_largest
                    }
                    ChoiceRow(stringResource(label), newSort == order) { newSort = order }
                }
                Text(stringResource(R.string.view), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp))
                ChoiceRow(stringResource(R.string.view_list), !newGrid) { newGrid = false }
                ChoiceRow(stringResource(R.string.view_grid), newGrid) { newGrid = true }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(newSort, newGrid) }) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
fun ManageTagsDialog(documents: List<Document>, onRename: (String, String?) -> Unit, onDismiss: () -> Unit) {
    var renaming by rememberSaveable { mutableStateOf<String?>(null) }
    var removing by rememberSaveable { mutableStateOf<String?>(null) }
    val tags = remember(documents) { documents.flatMap { it.tags }.groupingBy { it }.eachCount().toSortedMap(Library.BY_NAME.thenBy { it }) }
    val rename = renaming
    val remove = removing
    when {
        rename != null -> NameDialog(stringResource(R.string.rename), rename, {
            onRename(rename, it)
            renaming = null
        }, { renaming = null })
        remove != null -> ConfirmDialog(stringResource(R.string.remove_tag_title, remove), stringResource(R.string.remove_tag_text), stringResource(R.string.remove), {
            onRename(remove, null)
            removing = null
        }, { removing = null })
        else -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.manage_tags)) },
            text = {
                if (tags.isEmpty()) Text(stringResource(R.string.no_tags))
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    for ((tag, count) in tags) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("$tag ($count)", Modifier.weight(1f))
                            IconAction(Icons.Default.Edit, stringResource(R.string.rename_what, tag)) { renaming = tag }
                            IconAction(Icons.Default.Delete, stringResource(R.string.remove_what, tag)) { removing = tag }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
        )
    }
}

/** The name of the merged document, and the order of its parts. */
@Composable
fun MergeDialog(documents: List<Document>, onMerge: (List<Document>, String) -> Unit, onDismiss: () -> Unit) {
    var order by remember { mutableStateOf(documents) }
    val suggested = stringResource(R.string.merged_name, documents.first().name.take(90))
    var name by rememberSaveable { mutableStateOf(suggested) }
    val merge = { if (name.isNotBlank()) onMerge(order, name) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.tool_merge)) },
        text = {
            Column {
                NameField(name, { name = it }, merge)
                LazyColumn(Modifier.heightIn(max = 320.dp).padding(top = 8.dp)) {
                    itemsIndexed(order, key = { _, it -> it.id }) { i, document ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("${i + 1}. ${document.name}", Modifier.weight(1f).padding(vertical = 14.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (i > 0) {
                                IconAction(Icons.Default.ArrowUpward, stringResource(R.string.earlier_what, document.name)) {
                                    order = order.toMutableList().also { it.add(i - 1, it.removeAt(i)) }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = merge, enabled = name.isNotBlank()) { Text(stringResource(R.string.merge)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
