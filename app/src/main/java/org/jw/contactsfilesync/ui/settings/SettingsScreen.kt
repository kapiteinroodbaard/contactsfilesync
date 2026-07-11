package org.jw.contactsfilesync.ui.settings

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jw.contactsfilesync.AppContainer
import org.jw.contactsfilesync.data.contacts.AccountBucket
import org.jw.contactsfilesync.data.prefs.SettingsRepository
import org.jw.contactsfilesync.sync.SyncScheduler

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(container: AppContainer, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val interval by container.settings.intervalMinutes.collectAsStateWithLifecycle(
        SettingsRepository.DEFAULT_INTERVAL_MINUTES,
    )
    val includePhotos by container.settings.includePhotos.collectAsStateWithLifecycle(true)
    val propagateDeletions by container.settings.propagateDeletions.collectAsStateWithLifecycle(true)
    val folderUri by container.settings.folderUri.collectAsStateWithLifecycle(null)
    val enabledAccounts by container.settings.enabledAccounts.collectAsStateWithLifecycle(null)

    val folderLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri: Uri? ->
        if (uri != null) {
            container.folderRepository.persistPermission(uri)
            scope.launch { container.settings.setFolderUri(uri.toString()) }
        }
    }

    var showAccounts by remember { mutableStateOf(false) }
    var accounts by remember { mutableStateOf<List<AccountBucket>?>(null) }
    var pending by remember { mutableStateOf<AccountBucket?>(null) }
    var deleting by remember { mutableStateOf(false) }

    var showFilter by remember { mutableStateOf(false) }
    var filterAccounts by remember { mutableStateOf<List<AccountBucket>?>(null) }
    var filterChecked by remember { mutableStateOf<Set<String>>(emptySet()) }

    LaunchedEffect(showFilter) {
        if (showFilter) {
            val list = withContext(Dispatchers.IO) { container.contactsRepository.listAccounts() }
            filterAccounts = list
            filterChecked = enabledAccounts ?: list.map { it.key }.toSet()
        }
    }

    if (showFilter) {
        AlertDialog(
            onDismissRequest = { showFilter = false },
            title = { Text("Accounts to sync") },
            text = {
                val list = filterAccounts
                when {
                    list == null -> Text("Loading accounts…")
                    list.isEmpty() -> Text("No contacts found on this phone.")
                    else -> Column {
                        Text(
                            "Only contacts in the checked accounts are exported to files. " +
                                "Contacts in unchecked accounts are ignored (existing files are left as-is).",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(8.dp))
                        list.forEach { acc ->
                            val isChecked = acc.key in filterChecked
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        filterChecked =
                                            if (isChecked) filterChecked - acc.key else filterChecked + acc.key
                                    }
                                    .padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(checked = isChecked, onCheckedChange = null)
                                Column(Modifier.weight(1f).padding(start = 8.dp)) {
                                    Text(acc.label, style = MaterialTheme.typography.bodyLarge)
                                    Text(
                                        acc.subtitle,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = filterAccounts != null,
                    onClick = {
                        val list = filterAccounts
                        if (list != null) {
                            val allKeys = list.map { it.key }.toSet()
                            // All checked → store null so future new accounts also sync.
                            val toStore = if (filterChecked == allKeys) null else filterChecked
                            scope.launch {
                                container.settings.setEnabledAccounts(toStore)
                                SyncScheduler.syncNow(context)
                            }
                        }
                        showFilter = false
                    },
                ) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { showFilter = false }) { Text("Cancel") } },
        )
    }

    LaunchedEffect(showAccounts) {
        if (showAccounts && accounts == null) {
            accounts = withContext(Dispatchers.IO) { container.contactsRepository.listAccounts() }
        }
    }

    if (showAccounts) {
        AlertDialog(
            onDismissRequest = { showAccounts = false },
            title = { Text("Delete contacts by account") },
            text = {
                val list = accounts
                when {
                    list == null -> Text("Loading accounts…")
                    list.isEmpty() -> Text("No contacts found on this phone.")
                    else -> Column {
                        Text(
                            "Pick an account to delete all its contacts from this phone and remove " +
                                "their files from every synced device.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(8.dp))
                        list.forEach { acc ->
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable { showAccounts = false; pending = acc }
                                    .padding(vertical = 12.dp),
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(acc.label, style = MaterialTheme.typography.bodyLarge)
                                    Text(
                                        acc.subtitle,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showAccounts = false }) { Text("Close") } },
        )
    }

    pending?.let { acc ->
        AlertDialog(
            onDismissRequest = { if (!deleting) pending = null },
            title = { Text("Delete ${acc.count} contact(s)?") },
            text = {
                Text(
                    buildString {
                        append("This deletes all ${acc.count} contact(s) in \"${acc.label}\" from ")
                        append("this phone and removes their files from every synced device.")
                        if (acc.isCloud) {
                            append(" This is a cloud account, so they will also be removed from ")
                            append("its servers and any other device signed into it.")
                        }
                        append(" This cannot be undone.")
                    },
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !deleting,
                    onClick = {
                        deleting = true
                        scope.launch {
                            val n = container.syncEngine.deleteAccountEverywhere(acc.type, acc.name)
                            deleting = false
                            pending = null
                            accounts = null // force reload next time the picker opens
                            val msg = when {
                                n < 0 -> "Select the sync folder first — nothing was deleted."
                                n == 0 -> "No contacts were deleted."
                                else -> "Deleted $n contact(s) everywhere."
                            }
                            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                        }
                    },
                ) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(enabled = !deleting, onClick = { pending = null }) { Text("Cancel") }
            },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .verticalScroll(rememberScrollState()),
        ) {
            SectionHeader("Sync frequency")
            SettingsRepository.INTERVAL_OPTIONS.forEach { minutes ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .selectable(
                            selected = interval == minutes,
                            onClick = {
                                scope.launch {
                                    container.settings.setIntervalMinutes(minutes)
                                    SyncScheduler.schedulePeriodic(context, minutes)
                                }
                            },
                        )
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = interval == minutes, onClick = null)
                    Text(intervalLabel(minutes), Modifier.padding(start = 12.dp))
                }
            }

            HorizontalDivider()
            SectionHeader("Options")
            ToggleRow(
                title = "Include contact photos",
                subtitle = "Embed photos in each vCard file.",
                checked = includePhotos,
                onCheckedChange = { scope.launch { container.settings.setIncludePhotos(it) } },
            )
            ToggleRow(
                title = "Propagate deletions",
                subtitle = "Deleting on one device deletes everywhere. Turn off to never auto-delete.",
                checked = propagateDeletions,
                onCheckedChange = { scope.launch { container.settings.setPropagateDeletions(it) } },
            )

            HorizontalDivider()
            SectionHeader("Sync folder")
            Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
                Text(
                    folderUri?.let { Uri.decode(it) } ?: "No folder selected",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedButton(onClick = { folderLauncher.launch(null) }) {
                    Text(if (folderUri == null) "Choose folder" else "Change folder")
                }
            }

            HorizontalDivider()
            SectionHeader("Synced accounts")
            Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
                Text(
                    if (enabledAccounts == null) {
                        "Syncing contacts from all accounts."
                    } else {
                        "Syncing contacts from ${enabledAccounts!!.size} selected account(s)."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedButton(onClick = { showFilter = true }) { Text("Choose accounts…") }
            }

            HorizontalDivider()
            SectionHeader("Danger zone")
            Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
                Text(
                    "Delete all contacts in a chosen account and remove their files from every " +
                        "synced device.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = { showAccounts = true },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) { Text("Delete contacts by account…") }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun SectionHeader(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(start = 20.dp, top = 16.dp, bottom = 4.dp),
    )
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

private fun intervalLabel(minutes: Long): String = when {
    minutes <= SettingsRepository.MANUAL_ONLY -> "Manual only"
    minutes < 60 -> "Every $minutes minutes"
    minutes == 60L -> "Every hour"
    minutes % 60L == 0L -> "Every ${minutes / 60} hours"
    else -> "Every $minutes minutes"
}
