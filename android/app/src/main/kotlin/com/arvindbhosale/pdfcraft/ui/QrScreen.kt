package com.arvindbhosale.pdfcraft.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.arvindbhosale.pdfcraft.R
import com.arvindbhosale.pdfcraft.core.QrCode

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QrScreen(share: (QrCode) -> Unit, back: () -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    val code = remember(text) { QrCode.of(text.trim()) }
    val tooLong = text.isNotBlank() && code == null
    Scaffold(topBar = { TopAppBar(title = { Text(stringResource(R.string.qr_create)) }, navigationIcon = { BackAction(back) }) }) { inset ->
        Column(Modifier.padding(inset).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            OutlinedTextField(
                text, { text = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.qr_text)) }, isError = tooLong, maxLines = 6,
                supportingText = if (tooLong) ({ Text(stringResource(R.string.qr_too_long)) }) else null,
            )
            if (code != null) {
                val label = stringResource(R.string.qr_code)
                Canvas(Modifier.padding(top = 24.dp).widthIn(max = 320.dp).fillMaxWidth().aspectRatio(1f).background(Color.White).semantics { contentDescription = label }) {
                    val square = size.width / code.side
                    // A little larger than a square, or the seams between them would show.
                    for (y in 0 until code.side) for (x in 0 until code.side) if (code.isDark(x, y)) drawRect(Color.Black, Offset(x * square, y * square), Size(square + 0.5f, square + 0.5f))
                }
                Button(onClick = { share(code) }, Modifier.padding(top = 24.dp)) { Text(stringResource(R.string.share)) }
            }
        }
    }
}

/** What a QR code said. A link is only opened when the person asks, after seeing where it goes. */
@Composable
fun ScannedDialog(text: String, open: (() -> Unit)?, copy: () -> Unit, close: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.qr_code)) },
        text = { SelectionContainer { Text(text, Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) } },
        confirmButton = {
            TextButton(onClick = copy) { Text(stringResource(R.string.copy)) }
            if (open != null) TextButton(onClick = open) { Text(stringResource(R.string.open_link)) }
        },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.close)) } },
    )
}
