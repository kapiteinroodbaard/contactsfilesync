package org.jw.contactsfilesync.ui.conflicts

import android.net.Uri
import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jw.contactsfilesync.AppContainer
import org.jw.contactsfilesync.data.vcard.VCardCodec

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConflictsScreen(container: AppContainer, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val conflicts by container.syncDao.observeConflicts().collectAsStateWithLifecycle(emptyList())
    val folderUri by container.settings.folderUri.collectAsStateWithLifecycle(null)
    val treeUri = folderUri?.let { runCatching { Uri.parse(it) }.getOrNull() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Conflicts") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        if (conflicts.isEmpty()) {
            Column(
                Modifier.fillMaxSize().padding(padding).padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text("No conflicts", style = MaterialTheme.typography.titleMedium)
                Text(
                    "When two devices edit the same contact at once, Syncthing keeps both versions here for you to choose.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            return@Scaffold
        }

        LazyColumn(
            Modifier.padding(padding).fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(conflicts, key = { it.docId }) { c ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text(c.fileName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        Text(
                            "Modified " + DateUtils.getRelativeTimeSpanString(c.modified),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.padding(top = 12.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            OutlinedButton(
                                onClick = {
                                    if (treeUri != null) scope.launch {
                                        withContext(Dispatchers.IO) {
                                            container.folderRepository.delete(treeUri, c.docId)
                                        }
                                        container.syncDao.deleteConflict(c.docId)
                                    }
                                },
                            ) { Text("Keep phone version") }

                            Button(
                                onClick = {
                                    if (treeUri != null && c.uid != null) scope.launch {
                                        withContext(Dispatchers.IO) {
                                            val text = container.folderRepository.read(treeUri, c.docId)
                                            if (text != null) {
                                                val record = VCardCodec.decode(text, c.uid)
                                                if (record != null) {
                                                    val cfg = container.settings.snapshot()
                                                    val (accType, accName) =
                                                        container.contactsRepository.deviceAccount()
                                                    container.contactsRepository.upsert(
                                                        record.copy(uid = c.uid),
                                                        cfg.includePhotos,
                                                        accType,
                                                        accName,
                                                    )
                                                }
                                            }
                                            container.folderRepository.delete(treeUri, c.docId)
                                        }
                                        container.syncDao.deleteConflict(c.docId)
                                    }
                                },
                            ) { Text("Use this file") }
                        }
                    }
                }
            }
        }
    }
}
