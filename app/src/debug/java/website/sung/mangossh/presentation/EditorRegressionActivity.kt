package website.sung.mangossh.presentation

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import website.sung.mangossh.data.vault.VaultStatus
import website.sung.mangossh.presentation.settings.BackupSettingsCallbacks
import website.sung.mangossh.presentation.settings.BackupSettingsPage
import website.sung.mangossh.presentation.settings.BackupSettingsState

/** Hosts a pending editor save for rotation tests without opening a vault or contacting a server. */
internal class EditorRegressionActivity : ComponentActivity() {
    var pending: EditorSaveOperation? = null
        private set

    private fun submit(operation: EditorSaveOperation) {
        check(operation.begin())
        pending = operation
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            var importing by rememberSaveable { mutableStateOf(true) }
            MaterialTheme {
                if (importing) {
                    SshConfigImportDialog(emptyList(), emptyList(),
                        onSave = { _, operation -> submit(operation) }, onDismiss = { importing = false })
                } else {
                    BackupSettingsPage(BackupSettingsState(VaultStatus.Ready, null), BackupSettingsCallbacks(
                        onSaveWebDav = { _, _, _, _, operation -> submit(operation) },
                        onClearWebDav = {}, onPrepareExport = { _, _, _ -> }, onWriteExport = {},
                        onImport = { _, _, _ -> }, onUpload = { _, _ -> }, onDownloadAndImport = { _, _ -> },
                        onCommit = {}, onCancel = {}, onConfirmUpload = {}, onHistory = {}, onRestore = { _, _ -> },
                        onForget = {}, onRefresh = {},
                    ))
                }
            }
        }
    }
}
