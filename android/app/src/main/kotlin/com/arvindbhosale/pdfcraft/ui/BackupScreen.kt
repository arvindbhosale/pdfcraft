package com.arvindbhosale.pdfcraft.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.arvindbhosale.pdfcraft.R
import com.arvindbhosale.pdfcraft.data.BackupState

class BackupActions(
    val back: () -> Unit,
    val signIn: () -> Unit,
    val backUp: () -> Unit,
    val restore: () -> Unit,
    val setAutomatic: (Boolean) -> Unit,
    val disconnect: () -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupScreen(state: BackupState, folder: String, actions: BackupActions) {
    var leaving by rememberSaveable { mutableStateOf(false) }
    Scaffold(topBar = { TopAppBar(title = { Text(stringResource(R.string.google_backup)) }, navigationIcon = { BackAction(actions.back) }) }) { inset ->
        Column(Modifier.padding(inset).fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp)) {
            Icon(Icons.Default.CloudUpload, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(48.dp))
            Spacer(Modifier.height(16.dp))
            if (state.email == null) {
                Text(stringResource(R.string.backup_intro), style = MaterialTheme.typography.titleMedium)
                Note(stringResource(R.string.backup_privacy))
                Spacer(Modifier.height(24.dp))
                Button(onClick = actions.signIn, enabled = !state.running) { Text(stringResource(R.string.sign_in_google)) }
            } else {
                Connected(state, state.email, folder, actions) { leaving = true }
            }
            if (state.running) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 24.dp))
        }
    }
    if (leaving) {
        ConfirmDialog(
            stringResource(R.string.sign_out_title), stringResource(R.string.sign_out_text), stringResource(R.string.disconnect), onDismiss = { leaving = false },
            onConfirm = {
                leaving = false
                actions.disconnect()
            },
        )
    }
}

@Composable
private fun Note(text: String) =
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))

@Composable
private fun Connected(state: BackupState, email: String, folder: String, actions: BackupActions, leave: () -> Unit) {
    Text(stringResource(R.string.signed_in_as, email), style = MaterialTheme.typography.titleMedium)
    Note(stringResource(R.string.backup_where, folder))
    if (state.used != null) {
        Note(if (state.limit != null) stringResource(R.string.drive_space, fileSize(state.used), fileSize(state.limit)) else stringResource(R.string.drive_space_unlimited, fileSize(state.used)))
    }
    if (state.pending != null) {
        val status = if (state.pending == 0) stringResource(R.string.backup_up_to_date) else pluralStringResource(R.plurals.backup_pending, state.pending, state.pending)
        Text(status, modifier = Modifier.padding(top = 24.dp))
    }
    Button(onClick = actions.backUp, enabled = !state.running && state.pending != 0, modifier = Modifier.padding(top = 12.dp)) { Text(stringResource(R.string.backup_now)) }
    if (state.restorable > 0) {
        OutlinedButton(onClick = actions.restore, enabled = !state.running, modifier = Modifier.padding(top = 8.dp)) {
            Text(pluralStringResource(R.plurals.restore_documents, state.restorable, state.restorable))
        }
    }
    Row(
        Modifier.fillMaxWidth().padding(top = 16.dp).toggleable(state.automatic, role = Role.Switch, onValueChange = actions.setAutomatic).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 16.dp)) {
            Text(stringResource(R.string.backup_automatic))
            Text(stringResource(R.string.backup_automatic_text), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = state.automatic, onCheckedChange = null)
    }
    TextButton(onClick = leave, enabled = !state.running, modifier = Modifier.padding(top = 8.dp)) { Text(stringResource(R.string.sign_out)) }
}
