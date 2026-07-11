package org.jw.contactsfilesync.ui.history

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.jw.contactsfilesync.AppContainer
import org.jw.contactsfilesync.data.db.SyncEventType

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(container: AppContainer, onBack: () -> Unit) {
    val events by container.syncDao.observeRecentEvents(200).collectAsStateWithLifecycle(emptyList())

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("History") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        if (events.isEmpty()) {
            Column(Modifier.fillMaxSize().padding(padding).padding(32.dp)) {
                Text("No sync activity yet.", style = MaterialTheme.typography.bodyMedium)
            }
            return@Scaffold
        }
        LazyColumn(Modifier.padding(padding).fillMaxSize()) {
            items(events, key = { it.id }) { e ->
                Row(Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
                    Text(
                        badge(e.type),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = color(e.type),
                        modifier = Modifier.width(64.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Column {
                        Text(e.message, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            DateUtils.getRelativeTimeSpanString(e.timestamp).toString(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                HorizontalDivider()
            }
        }
    }
}

@Composable
private fun color(type: String) = when (type) {
    SyncEventType.ERROR.name -> MaterialTheme.colorScheme.error
    SyncEventType.CONFLICT.name -> MaterialTheme.colorScheme.tertiary
    else -> MaterialTheme.colorScheme.primary
}

private fun badge(type: String): String = when (type) {
    SyncEventType.EXPORT.name -> "EXPORT"
    SyncEventType.IMPORT.name -> "IMPORT"
    SyncEventType.DELETE_PHONE.name -> "DEL ✕"
    SyncEventType.DELETE_FILE.name -> "DEL ✕"
    SyncEventType.CONFLICT.name -> "CONFLICT"
    SyncEventType.ERROR.name -> "ERROR"
    else -> "INFO"
}
