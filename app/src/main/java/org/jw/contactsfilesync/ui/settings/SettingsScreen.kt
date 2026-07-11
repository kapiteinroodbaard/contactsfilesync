package org.jw.contactsfilesync.ui.settings

import android.net.Uri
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
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import org.jw.contactsfilesync.AppContainer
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

    val folderLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri: Uri? ->
        if (uri != null) {
            container.folderRepository.persistPermission(uri)
            scope.launch { container.settings.setFolderUri(uri.toString()) }
        }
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
