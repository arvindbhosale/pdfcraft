package com.arvindbhosale.pdfcraft.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.DriveFileMove
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.RestoreFromTrash
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.arvindbhosale.pdfcraft.R
import com.arvindbhosale.pdfcraft.Tool
import com.arvindbhosale.pdfcraft.data.Document
import com.arvindbhosale.pdfcraft.data.Library
import com.arvindbhosale.pdfcraft.data.Shelf
import com.arvindbhosale.pdfcraft.data.SortOrder
import com.arvindbhosale.pdfcraft.update.UpdateState
import kotlinx.coroutines.launch

/** `documents` is null until they are read, and holds the trash too. */
data class HomeState(
    val documents: List<Document>?, val folders: List<String> = emptyList(), val shelf: Shelf = Shelf(), val sort: SortOrder = SortOrder.Newest, val grid: Boolean = false,
    val backedUp: Set<String> = emptySet(), val update: UpdateState? = null, val version: String = "", val toolsTab: Boolean = false,
)

class HomeActions(
    val scan: () -> Unit,
    val importFiles: () -> Unit,
    val backup: () -> Unit,
    val show: (Shelf) -> Unit,
    val showTools: (Boolean) -> Unit,
    val arrange: (SortOrder, Boolean) -> Unit,
    val open: (Document) -> Unit,
    val share: (Document, ShareChoice) -> Unit,
    val sharePdfs: (List<Document>) -> Unit,
    val saveCopy: (Document) -> Unit,
    val rename: (Document, String) -> Unit,
    val setFavourite: (Collection<String>, Boolean) -> Unit,
    /** Documents, tags to add, tags to take off. */
    val changeTags: (Collection<String>, Collection<String>, Collection<String>) -> Unit,
    /** To null: take the tag off every document. */
    val renameTag: (String, String?) -> Unit,
    val move: (Collection<String>, String?) -> Unit,
    val addFolder: (String) -> Unit,
    /** To null: remove the folder and keep its documents. */
    val renameFolder: (String, String?) -> Unit,
    val trash: (Collection<String>) -> Unit,
    val putBack: (Collection<String>) -> Unit,
    val delete: (Collection<String>) -> Unit,
    val merge: (List<Document>, String) -> Unit,
    val tool: (Tool) -> Unit,
    val toolFor: (Tool, Document) -> Unit,
    val scanQr: () -> Unit,
    val readQr: () -> Unit,
    val createQr: () -> Unit,
    val checkForUpdate: () -> Unit,
    val downloadUpdate: () -> Unit,
    val installUpdate: () -> Unit,
    val thumbnail: suspend (Document) -> ImageBitmap?,
)

/** The dialog that is open, with what it is about. */
private sealed interface Asking {
    data class Share(val document: Document) : Asking
    data class Rename(val document: Document) : Asking
    data class Tools(val document: Document) : Asking
    data class Tags(val documents: List<Document>) : Asking
    data class Move(val documents: List<Document>) : Asking
    data class Merge(val documents: List<Document>) : Asking
    data class Delete(val documents: List<Document>) : Asking
    data class RenameFolder(val name: String) : Asking
    data class RemoveFolder(val name: String) : Asking
    data object NewFolder : Asking
    data object Arrange : Asking
    data object ManageTags : Asking
    data object About : Asking
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(state: HomeState, actions: HomeActions) {
    val shelf = state.shelf
    val all = state.documents.orEmpty()
    val shown = remember(state.documents, shelf, state.sort) { shelf.pick(all, state.sort) }
    var asked by remember { mutableStateOf<Asking?>(null) }
    var chosen by rememberSaveable { mutableStateOf<List<String>?>(null) }
    var searching by rememberSaveable { mutableStateOf(false) }
    val picked = chosen?.toSet()?.let { ids -> shown.filter { it.id in ids } }
    val stopChoosing = { chosen = null }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val trashed = stringResource(R.string.moved_to_trash)
    val undo = stringResource(R.string.undo)

    fun trash(documents: List<Document>) {
        val ids = documents.map { it.id }
        actions.trash(ids)
        stopChoosing()
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            if (snackbar.showSnackbar(trashed.format(ids.size), undo, duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) actions.putBack(ids)
        }
    }

    val choosing = picked != null && !state.toolsTab
    // The innermost of these that is on goes first.
    BackHandler(state.toolsTab) { actions.showTools(false) }
    BackHandler(!state.toolsTab && (shelf != Shelf() || searching)) {
        searching = false
        actions.show(Shelf())
    }
    BackHandler(choosing, stopChoosing)

    Scaffold(
        topBar = {
            when {
                state.toolsTab -> TopAppBar(title = { Text(stringResource(R.string.pdf_tools)) })
                picked != null && choosing -> ChoosingBar(picked, shown, shelf.trash, { chosen = it }, { asked = it }, ::trash, actions)
                searching -> SearchBar(shelf.search, { actions.show(shelf.copy(search = it)) }) {
                    searching = false
                    actions.show(shelf.copy(search = ""))
                }
                else -> LibraryBar(shelf, shown, actions, { asked = it }, { chosen = emptyList() }, { searching = true })
            }
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(!state.toolsTab, { actions.showTools(false) }, { Icon(Icons.Default.Description, null) }, label = { Text(stringResource(R.string.library)) })
                NavigationBarItem(state.toolsTab, { actions.showTools(true) }, { Icon(Icons.Default.Build, null) }, label = { Text(stringResource(R.string.tools)) })
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
        floatingActionButton = {
            if (!state.toolsTab && !choosing && !shelf.trash) {
                ExtendedFloatingActionButton(
                    text = { Text(stringResource(R.string.scan)) },
                    // The button hides its text from screen readers and leaves its name to the icon.
                    icon = { Icon(Icons.Default.DocumentScanner, contentDescription = stringResource(R.string.scan)) },
                    onClick = actions.scan,
                )
            }
        },
    ) { inset ->
        when {
            state.toolsTab -> ToolList(Modifier.padding(inset), actions)
            state.documents == null -> Unit
            // A folder opens at its top, however far the library was scrolled.
            else -> key(shelf.folder, shelf.trash) { LibraryGrid(state, shown, picked, Modifier.padding(inset), { chosen = it }, { asked = it }, { trash(listOf(it)) }, actions) }
        }
    }
    asked?.let { Dialogs(it, state, actions, open = { next -> asked = next }) { done -> asked = null; if (done) stopChoosing() } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LibraryBar(shelf: Shelf, shown: List<Document>, actions: HomeActions, ask: (Asking) -> Unit, choose: () -> Unit, search: () -> Unit) {
    val title = if (shelf.trash) stringResource(R.string.trash) else shelf.folder ?: stringResource(R.string.app_name)
    TopAppBar(
        title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        navigationIcon = { if (shelf.trash || shelf.folder != null) BackAction { actions.show(Shelf()) } },
        actions = {
            IconAction(Icons.Default.Search, stringResource(R.string.search), onClick = search)
            if (shelf.trash) {
                IconAction(Icons.Default.DeleteForever, stringResource(R.string.empty_trash), enabled = shown.isNotEmpty()) { ask(Asking.Delete(shown)) }
                return@TopAppBar
            }
            IconAction(Icons.Default.FileOpen, stringResource(R.string.import_files), onClick = actions.importFiles)
            IconAction(Icons.Default.CloudUpload, stringResource(R.string.google_backup), onClick = actions.backup)
            MoreMenu(stringResource(R.string.more)) {
                listOfNotNull(
                    MenuItem(stringResource(R.string.select), choose).takeIf { shown.isNotEmpty() },
                    MenuItem(stringResource(R.string.new_folder)) { ask(Asking.NewFolder) },
                    MenuItem(stringResource(R.string.sort_and_view)) { ask(Asking.Arrange) },
                    MenuItem(stringResource(R.string.manage_tags)) { ask(Asking.ManageTags) },
                    MenuItem(stringResource(R.string.trash)) { actions.show(Shelf(trash = true)) },
                    MenuItem(stringResource(R.string.about)) { ask(Asking.About) },
                )
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChoosingBar(
    picked: List<Document>, shown: List<Document>, inTrash: Boolean, choose: (List<String>?) -> Unit, ask: (Asking) -> Unit, trash: (List<Document>) -> Unit, actions: HomeActions,
) {
    val any = picked.isNotEmpty()
    val ids = picked.map { it.id }
    TopAppBar(
        title = { Text("${picked.size}") },
        navigationIcon = { IconAction(Icons.Default.Close, stringResource(R.string.stop_selecting)) { choose(null) } },
        actions = {
            IconAction(Icons.Default.SelectAll, stringResource(R.string.select_all)) { choose(if (picked.size == shown.size) emptyList() else shown.map { it.id }) }
            if (inTrash) {
                IconAction(Icons.Default.RestoreFromTrash, stringResource(R.string.put_back), enabled = any) {
                    actions.putBack(ids)
                    choose(null)
                }
                IconAction(Icons.Default.DeleteForever, stringResource(R.string.delete_forever), enabled = any) { ask(Asking.Delete(picked)) }
                return@TopAppBar
            }
            IconAction(Icons.Default.Share, stringResource(R.string.share), enabled = any) {
                actions.sharePdfs(picked)
                choose(null)
            }
            IconAction(Icons.Default.DriveFileMove, stringResource(R.string.move_to_folder), enabled = any) { ask(Asking.Move(picked)) }
            IconAction(Icons.Default.Delete, stringResource(R.string.delete), enabled = any) { trash(picked) }
            if (any) {
                MoreMenu(stringResource(R.string.more)) {
                    val favourite = picked.any { !it.favourite }
                    listOfNotNull(
                        MenuItem(stringResource(if (favourite) R.string.add_favourite else R.string.remove_favourite)) {
                            actions.setFavourite(ids, favourite)
                            choose(null)
                        },
                        MenuItem(stringResource(R.string.tags)) { ask(Asking.Tags(picked)) },
                        MenuItem(stringResource(R.string.tool_merge)) { ask(Asking.Merge(picked)) }.takeIf { picked.size > 1 },
                    )
                }
            }
        },
    )
}

@Composable
private fun LibraryGrid(
    state: HomeState, shown: List<Document>, picked: List<Document>?, modifier: Modifier, choose: (List<String>?) -> Unit, ask: (Asking) -> Unit, trash: (Document) -> Unit,
    actions: HomeActions,
) {
    val shelf = state.shelf
    val kept = remember(state.documents) { state.documents.orEmpty().filter { it.trashedAt == null } }
    val tags = remember(kept) { kept.flatMap { it.tags }.distinct().sortedWith(Library.BY_NAME) }
    val counts = remember(kept) { kept.groupingBy { it.folder }.eachCount() }
    val folders = if (shelf.isTop && picked == null) state.folders else emptyList()
    val ids = picked?.mapTo(HashSet()) { it.id }
    val space = if (state.grid) 12.dp else 0.dp
    val whole: (androidx.compose.foundation.lazy.grid.LazyGridItemSpanScope.() -> GridItemSpan) = { GridItemSpan(maxLineSpan) }
    val filtered = !shelf.trash && (tags.isNotEmpty() || kept.any { it.favourite })
    val grid = rememberLazyGridState()
    // The grid keeps its first item in place, so what appears above it (the first folder, an update) would stay out of sight.
    val above = Triple(state.update != null, filtered, folders)
    val atTop = remember(above) { Snapshot.withoutReadObservation { grid.firstVisibleItemIndex == 0 && grid.firstVisibleItemScrollOffset == 0 } }
    LaunchedEffect(above) { if (atTop) grid.scrollToItem(0) }
    LazyVerticalGrid(
        if (state.grid) GridCells.Adaptive(150.dp) else GridCells.Fixed(1), modifier.fillMaxSize(), grid,
        // The last row must scroll clear of the Scan button.
        contentPadding = PaddingValues(start = space, end = space, bottom = 96.dp), horizontalArrangement = Arrangement.spacedBy(space), verticalArrangement = Arrangement.spacedBy(space),
    ) {
        if (state.update != null && picked == null) item("update", whole) { UpdateCard(state.update, actions) }
        if (filtered) item("filters", whole) { Filters(shelf, tags, actions) }
        if (shelf.trash) item("trash", whole) { Hint(stringResource(R.string.trash_text, Library.TRASH_DAYS)) }
        if (folders.isNotEmpty()) {
            item("folders", whole) { Heading(stringResource(R.string.folders)) }
            items(folders, key = { "folder $it" }) { name ->
                FolderItem(name, counts[name] ?: 0, state.grid, { actions.show(Shelf(folder = name)) }) {
                    MoreMenu(stringResource(R.string.more_for, name)) {
                        listOf(
                            MenuItem(stringResource(R.string.rename)) { ask(Asking.RenameFolder(name)) },
                            MenuItem(stringResource(R.string.remove_folder)) { ask(Asking.RemoveFolder(name)) },
                        )
                    }
                }
            }
        }
        if (shown.isEmpty()) {
            item("empty", whole) { Empty(shelf, anywhere = kept.isNotEmpty()) }
        } else {
            item("documents", whole) { Heading(pluralStringResource(R.plurals.document_count, shown.size, shown.size)) }
        }
        items(shown, key = { it.id }) { document ->
            val toggle = { choose(picked.orEmpty().map { it.id }.let { if (document.id in it) it - document.id else it + document.id }) }
            DocumentItem(
                document, state.grid, onClick = { if (picked != null) toggle() else if (!shelf.trash) actions.open(document) }, actions.thumbnail,
                onLongClick = toggle, chosen = ids?.contains(document.id), backedUp = document.id in state.backedUp,
            ) {
                MoreMenu(stringResource(R.string.more_for, document.name)) { if (shelf.trash) trashMenu(document, ask, actions) else documentMenu(document, ask, trash, actions) }
            }
        }
    }
}

@Composable
private fun trashMenu(document: Document, ask: (Asking) -> Unit, actions: HomeActions) = listOf(
    MenuItem(stringResource(R.string.put_back)) { actions.putBack(listOf(document.id)) },
    MenuItem(stringResource(R.string.delete_forever)) { ask(Asking.Delete(listOf(document))) },
)

@Composable
private fun documentMenu(document: Document, ask: (Asking) -> Unit, trash: (Document) -> Unit, actions: HomeActions) = listOf(
    MenuItem(stringResource(R.string.share)) { ask(Asking.Share(document)) },
    MenuItem(stringResource(if (document.favourite) R.string.remove_favourite else R.string.add_favourite)) { actions.setFavourite(listOf(document.id), !document.favourite) },
    MenuItem(stringResource(R.string.tags)) { ask(Asking.Tags(listOf(document))) },
    MenuItem(stringResource(R.string.move_to_folder)) { ask(Asking.Move(listOf(document))) },
    MenuItem(stringResource(R.string.pdf_tools)) { ask(Asking.Tools(document)) },
    MenuItem(stringResource(R.string.save_copy)) { actions.saveCopy(document) },
    MenuItem(stringResource(R.string.rename)) { ask(Asking.Rename(document)) },
    MenuItem(stringResource(R.string.delete)) { trash(document) },
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Filters(shelf: Shelf, tags: List<String>, actions: HomeActions) {
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        item { FilterChip(shelf.favourites, { actions.show(shelf.copy(favourites = !shelf.favourites)) }, { Text(stringResource(R.string.favourites)) }) }
        items(tags) { tag -> FilterChip(shelf.tag == tag, { actions.show(shelf.copy(tag = tag.takeIf { shelf.tag != it })) }, { Text(tag) }) }
    }
}

@Composable
private fun Heading(text: String) = Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(16.dp, 12.dp, 16.dp, 4.dp))

@Composable
private fun Hint(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp, 8.dp))

@Composable
private fun UpdateCard(update: UpdateState, actions: HomeActions) {
    Card(Modifier.fillMaxWidth().padding(12.dp)) {
        Row(Modifier.padding(start = 16.dp, top = 8.dp, end = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            val version = update.release.versionName
            val text = when (update) {
                is UpdateState.Available -> stringResource(R.string.update_available, version, fileSize(update.release.size))
                is UpdateState.Downloading -> stringResource(R.string.update_downloading, version)
                is UpdateState.Ready -> stringResource(R.string.update_ready, version)
            }
            Text(text, Modifier.weight(1f).padding(vertical = 8.dp))
            when (update) {
                is UpdateState.Available -> TextButton(actions.downloadUpdate) { Text(stringResource(R.string.download)) }
                is UpdateState.Ready -> TextButton(actions.installUpdate) { Text(stringResource(R.string.install)) }
                is UpdateState.Downloading -> Unit
            }
        }
        if (update is UpdateState.Downloading) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}

/** `anywhere`: there are documents, only not here. */
@Composable
private fun Empty(shelf: Shelf, anywhere: Boolean) {
    val (title, text) = when {
        shelf.trash && shelf.search.isBlank() -> R.string.trash_empty to null
        shelf.search.isNotBlank() || shelf.favourites || shelf.tag != null -> R.string.nothing_found to null
        shelf.folder != null -> R.string.folder_empty to R.string.folder_empty_text
        // Every document is in a folder, and those are listed above.
        anywhere -> return
        else -> R.string.library_empty_title to R.string.library_empty_text
    }
    Column(Modifier.fillMaxWidth().padding(32.dp, 72.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(Icons.Default.Description, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(64.dp))
        Spacer(Modifier.height(16.dp))
        Text(stringResource(title), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        if (text != null) Text(stringResource(text), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp))
    }
}

/** `close(true)` also ends choosing documents, which the dialog has dealt with. */
@Composable
private fun Dialogs(asked: Asking, state: HomeState, actions: HomeActions, open: (Asking) -> Unit, close: (Boolean) -> Unit) {
    val dismiss = { close(false) }
    fun done(action: () -> Unit) {
        close(true)
        action()
    }
    when (asked) {
        is Asking.Share -> asked.document.let { document ->
            ShareDialog(document.name, document.pages, currentPage = null, picturesAllowed = document.pages > 0, onDismiss = dismiss, onShare = { done { actions.share(document, it) } })
        }
        is Asking.Rename -> NameDialog(stringResource(R.string.rename), asked.document.name, { done { actions.rename(asked.document, it) } }, dismiss)
        is Asking.Tools -> ChoiceDialog(
            asked.document.name,
            Tool.entries.filter { it != Tool.Merge && (it != Tool.Unprotect || asked.document.pages == 0) }.map { tool -> MenuItem(stringResource(tool.title)) { done { actions.toolFor(tool, asked.document) } } },
            dismiss,
        )
        is Asking.Tags -> TagsDialog(asked.documents, state.documents.orEmpty(), { add, remove -> done { actions.changeTags(asked.documents.map { it.id }, add, remove) } }, dismiss)
        is Asking.Move -> MoveDialog(asked.documents, state.folders, { done { actions.move(asked.documents.map { it.id }, it) } }, dismiss)
        is Asking.Merge -> MergeDialog(asked.documents, { documents, name -> done { actions.merge(documents, name) } }, dismiss)
        is Asking.Delete -> ConfirmDialog(
            asked.documents.singleOrNull()?.let { stringResource(R.string.delete_title, it.name) } ?: pluralStringResource(R.plurals.delete_many_title, asked.documents.size, asked.documents.size),
            stringResource(R.string.delete_text), stringResource(R.string.delete_forever), { done { actions.delete(asked.documents.map { it.id }) } }, dismiss,
        )
        is Asking.NewFolder -> NameDialog(stringResource(R.string.new_folder), "", { done { actions.addFolder(it) } }, dismiss)
        is Asking.RenameFolder -> NameDialog(stringResource(R.string.rename), asked.name, { done { actions.renameFolder(asked.name, it) } }, dismiss)
        is Asking.RemoveFolder -> ConfirmDialog(
            stringResource(R.string.remove_folder_title, asked.name), stringResource(R.string.remove_folder_text), stringResource(R.string.remove_folder),
            { done { actions.renameFolder(asked.name, null) } }, dismiss,
        )
        is Asking.Arrange -> ArrangeDialog(state.sort, state.grid, { sort, grid -> done { actions.arrange(sort, grid) } }, dismiss)
        is Asking.ManageTags -> ManageTagsDialog(state.documents.orEmpty(), actions.renameTag, dismiss)
        is Asking.About -> ConfirmDialog(
            stringResource(R.string.app_name), stringResource(R.string.about_text, state.version), stringResource(R.string.check_for_update), { done(actions.checkForUpdate) }, dismiss,
            stringResource(R.string.close),
        )
    }
}
