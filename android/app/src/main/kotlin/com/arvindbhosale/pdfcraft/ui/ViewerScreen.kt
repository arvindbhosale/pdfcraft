package com.arvindbhosale.pdfcraft.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Draw
import androidx.compose.material.icons.filled.LibraryAdd
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.arvindbhosale.pdfcraft.R
import com.arvindbhosale.pdfcraft.Tool
import com.arvindbhosale.pdfcraft.core.DigitalSignature
import com.arvindbhosale.pdfcraft.core.PageSize
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class ViewerActions(
    val back: () -> Unit,
    val share: (ShareChoice) -> Unit,
    val saveCopy: () -> Unit,
    /** Null for a document already in the library. */
    val addToLibrary: (() -> Unit)?,
    /** Sign, starting from this page. */
    val sign: (Int) -> Unit,
    /** Use a tool, starting from this page. */
    val tool: (Tool, Int) -> Unit,
    val submitPassword: (String) -> Unit,
    /** A page drawn this many pixels wide, or null when it can't be. */
    val page: suspend (Int, Int) -> ImageBitmap?,
)

private const val MAX_ZOOM = 5f

/** Wider than this a page's picture alone would take over 30 MB. */
private const val MAX_WIDTH = 2400

/** `pages` is null while the document is read or locked. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ViewerScreen(
    name: String, pages: List<PageSize>?, mayCopy: Boolean, encrypted: Boolean, signatures: List<DigitalSignature>, asksPassword: Boolean, passwordWrong: Boolean, actions: ViewerActions,
) {
    val list = rememberLazyListState()
    val current by remember { derivedStateOf { list.layoutInfo.visibleItemsInfo.maxByOrNull { visible(it.offset, it.size, list.layoutInfo.viewportEndOffset) }?.index ?: 0 } }
    var sharing by rememberSaveable { mutableStateOf(false) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { BackAction(actions.back) },
                actions = {
                    actions.addToLibrary?.let { IconAction(Icons.Default.LibraryAdd, stringResource(R.string.add_to_library), onClick = it) }
                    IconAction(Icons.Default.Draw, stringResource(R.string.sign), enabled = pages != null) { actions.sign(current) }
                    IconAction(Icons.Default.Share, stringResource(R.string.share)) { sharing = true }
                    MoreMenu(stringResource(R.string.more)) {
                        val tools = if (pages == null) emptyList() else Tool.entries.filter { it != Tool.Merge && (it != Tool.Unprotect || encrypted) }
                        listOf(MenuItem(stringResource(R.string.save_copy), actions.saveCopy)) + tools.map { tool -> MenuItem(stringResource(tool.title)) { actions.tool(tool, current) } }
                    }
                },
            )
        },
    ) { inset ->
        Column(Modifier.padding(inset).fillMaxSize()) {
            if (signatures.isNotEmpty()) Signatures(signatures)
            Box(Modifier.weight(1f).fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant)) {
                if (pages != null) {
                    Pages(pages, list, actions)
                    Text(
                        stringResource(R.string.page_of, current + 1, pages.size), style = MaterialTheme.typography.labelMedium, color = Color.White,
                        modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp).background(Color(0xB3000000), RoundedCornerShape(12.dp)).padding(12.dp, 4.dp),
                    )
                } else if (!asksPassword) {
                    CircularProgressIndicator(Modifier.align(Alignment.Center))
                }
            }
        }
    }
    if (asksPassword) PasswordDialog(passwordWrong, onConfirm = actions.submitPassword, onDismiss = actions.back)
    if (sharing) {
        ShareDialog(name, pages?.size ?: 0, current, picturesAllowed = pages != null && mayCopy, onDismiss = { sharing = false }, onShare = {
            sharing = false
            actions.share(it)
        })
    }
}

/** Who signed, and whether the document is still what they signed. */
@Composable
private fun Signatures(signatures: List<DigitalSignature>) {
    Column(Modifier.fillMaxWidth().heightIn(max = 120.dp).verticalScroll(rememberScrollState()).padding(16.dp, 8.dp)) {
        for (signature in signatures) {
            val signer = signature.signer ?: stringResource(R.string.unknown_signer)
            Text(
                stringResource(if (signature.intact) R.string.signature_intact else R.string.signature_broken, signer), style = MaterialTheme.typography.bodySmall,
                color = if (signature.intact) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
            )
        }
    }
}

private fun visible(offset: Int, size: Int, end: Int) = minOf(offset + size, end) - maxOf(offset, 0)

/** A column of pages that scrolls, and zooms by pinching or double tapping around that point. */
@Composable
private fun Pages(pages: List<PageSize>, list: LazyListState, actions: ViewerActions) {
    var zoom by rememberSaveable { mutableFloatStateOf(1f) }
    val across = rememberScrollState()
    val scope = rememberCoroutineScope()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val screen = maxWidth
        val screenPixels = with(LocalDensity.current) { screen.roundToPx() }

        fun zoomTo(target: Float, around: Offset) {
            val next = target.coerceIn(1f, MAX_ZOOM)
            val change = next / zoom
            if (change == 1f) return
            zoom = next
            // Keep what is under the fingers there: everything before it grew by `change`. The
            // new width is only known after layout, so the scroll waits for it.
            val down = (list.firstVisibleItemScrollOffset + around.y) * (change - 1)
            val right = (across.value + around.x) * (change - 1)
            scope.launch {
                withFrameNanos { }
                list.dispatchRawDelta(down)
                across.dispatchRawDelta(right)
            }
        }

        Box(
            Modifier.fillMaxSize()
                .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        do {
                            // Seen before the scrolling below it, which gets every one-finger move.
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (event.changes.count { it.pressed } > 1) {
                                val by = event.calculateZoom()
                                if (by != 1f) zoomTo(zoom * by, event.calculateCentroid())
                                event.changes.forEach { it.consume() }
                            }
                        } while (event.changes.any { it.pressed })
                    }
                }
                .pointerInput(Unit) { detectTapGestures(onDoubleTap = { zoomTo(if (zoom > 1.1f) 1f else 2.5f, it) }) }
                .horizontalScroll(across),
        ) {
            LazyColumn(
                Modifier.width(screen * zoom), list, contentPadding = PaddingValues(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(pages.size, key = { it }) { Page(it, pages[it], (screenPixels * zoom).toInt(), screenPixels, actions) }
            }
        }
    }
}

@Composable
private fun Page(index: Int, size: PageSize, shownWidth: Int, screenPixels: Int, actions: ViewerActions) {
    var picture by remember { mutableStateOf<ImageBitmap?>(null) }
    var failed by remember { mutableStateOf(false) }
    // Whole steps of sharpness, so a pinch doesn't redraw the page at every size on the way.
    val wanted = ((shownWidth + screenPixels - 1) / screenPixels * screenPixels).coerceAtMost(MAX_WIDTH.coerceAtLeast(screenPixels))
    LaunchedEffect(index, wanted) {
        if (picture != null) delay(250)
        val drawn = actions.page(index, wanted)
        if (drawn != null) picture = drawn else failed = picture == null
    }
    Box(Modifier.padding(horizontal = 8.dp).fillMaxWidth().aspectRatio(size.aspectRatio).background(Color.White), contentAlignment = Alignment.Center) {
        val drawn = picture
        when {
            drawn != null -> Image(drawn, stringResource(R.string.page_label, index + 1), contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
            failed -> Text(stringResource(R.string.page_failed, index + 1), color = Color.Black)
            else -> CircularProgressIndicator()
        }
    }
}
