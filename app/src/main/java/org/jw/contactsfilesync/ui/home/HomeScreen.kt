package org.jw.contactsfilesync.ui.home

import android.Manifest
import android.content.pm.PackageManager
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.PauseCircle
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.flow.map
import org.jw.contactsfilesync.AppContainer
import org.jw.contactsfilesync.data.prefs.SettingsRepository
import org.jw.contactsfilesync.sync.SyncScheduler
import org.jw.contactsfilesync.ui.rememberCheckedOnResume
import org.jw.contactsfilesync.ui.rememberHibernationExempt
import org.jw.contactsfilesync.ui.rememberOpenHibernationSettings

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    container: AppContainer,
    onOpenSettings: () -> Unit,
    onOpenConflicts: () -> Unit,
    onOpenHistory: () -> Unit,
) {
    val context = LocalContext.current
    val wm = WorkManager.getInstance(context)

    val syncedCount by container.settings.syncedCount.collectAsStateWithLifecycle(0)
    val conflictCount by container.syncDao.observeConflictCount().collectAsStateWithLifecycle(0)
    val lastSyncAt by container.settings.lastSyncAt.collectAsStateWithLifecycle(0L)
    val lastResult by container.settings.lastSyncResult.collectAsStateWithLifecycle(null)
    val interval by container.settings.intervalMinutes.collectAsStateWithLifecycle(
        SettingsRepository.DEFAULT_INTERVAL_MINUTES,
    )

    val runningInfos by wm.getWorkInfosForUniqueWorkFlow(SyncScheduler.MANUAL_WORK)
        .map { list -> list.filter { it.state == WorkInfo.State.RUNNING } }
        .collectAsStateWithLifecycle(emptyList())
    val periodicRunning by wm.getWorkInfosForUniqueWorkFlow(SyncScheduler.PERIODIC_WORK)
        .map { list -> list.any { it.state == WorkInfo.State.RUNNING } }
        .collectAsStateWithLifecycle(false)
    val isSyncing = runningInfos.isNotEmpty() || periodicRunning
    val hibernationExempt = rememberHibernationExempt()
    val openHibernationSettings = rememberOpenHibernationSettings()

    // Contacts access can disappear after onboarding (auto-revoked for an unused app, or revoked
    // by hand); offer to re-grant it here instead of only logging "Skipped".
    val contactsGranted = rememberCheckedOnResume { ctx ->
        listOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS).all {
            ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED
        }
    }
    val contactsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result -> if (result.values.all { it }) SyncScheduler.syncNow(context) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Contacts File Sync") },
                actions = {
                    IconButton(onClick = onOpenHistory) {
                        Icon(Icons.Filled.History, contentDescription = "History")
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Filled.Settings, contentDescription = "Settings")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .padding(20.dp)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(20.dp)) {
                    Text("Status", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.height(8.dp))
                    if (isSyncing) {
                        Text("Syncing…", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(12.dp))
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    } else {
                        val lastText = if (lastSyncAt == 0L) "Never synced yet" else
                            "Last synced " + DateUtils.getRelativeTimeSpanString(lastSyncAt)
                        Text(lastText, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                        lastResult?.let {
                            Spacer(Modifier.height(6.dp))
                            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(scheduleText(interval), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                StatCard(Modifier.weight(1f), value = syncedCount.toString(), label = "Contacts synced")
                StatCard(Modifier.weight(1f), value = conflictCount.toString(), label = "Conflicts")
            }

            if (conflictCount > 0) {
                Card(
                    onClick = onOpenConflicts,
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                ) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.WarningAmber, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer)
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text("$conflictCount conflict file(s)", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onErrorContainer)
                            Text("Tap to resolve", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
                        }
                    }
                }
            }

            if (!contactsGranted) {
                WarningCard(
                    icon = Icons.Filled.Contacts,
                    title = "Contacts access was removed",
                    body = "Syncing is paused. Tap to grant access again.",
                    onClick = {
                        contactsLauncher.launch(
                            arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS),
                        )
                    },
                )
            }

            if (!hibernationExempt) {
                WarningCard(
                    icon = Icons.Filled.PauseCircle,
                    title = "Sync may stop silently",
                    body = "If you don't open this app for a few months, Android revokes its contacts " +
                        "access. Tap and turn off \"Manage app if unused\".",
                    onClick = openHibernationSettings,
                )
            }

            Button(
                onClick = { SyncScheduler.syncNow(context) },
                enabled = !isSyncing,
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) {
                Icon(Icons.Filled.Sync, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Sync now")
            }
        }
    }
}

@Composable
private fun WarningCard(icon: ImageVector, title: String, body: String, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer)
            Spacer(Modifier.width(12.dp))
            Column {
                Text(title, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onErrorContainer)
                Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
            }
        }
    }
}

@Composable
private fun StatCard(modifier: Modifier, value: String, label: String) {
    Card(modifier) {
        Column(Modifier.padding(20.dp)) {
            Text(value, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(4.dp))
            Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun scheduleText(interval: Long): String = when {
    interval <= SettingsRepository.MANUAL_ONLY -> "Automatic sync is off (manual only)"
    interval < 60 -> "Syncs automatically every $interval minutes"
    interval == 60L -> "Syncs automatically every hour"
    interval % 60L == 0L -> "Syncs automatically every ${interval / 60} hours"
    else -> "Syncs automatically every $interval minutes"
}
