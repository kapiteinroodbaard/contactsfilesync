package org.jw.contactsfilesync.sync

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.jw.contactsfilesync.ContactsFileSyncApp

/**
 * Re-establishes the periodic sync after a reboot or an app update. WorkManager normally
 * restores its own jobs, but this guarantees scheduling even if that restoration is skipped.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> reschedule(context)
        }
    }

    private fun reschedule(context: Context) {
        val pending = goAsync()
        val container = (context.applicationContext as ContactsFileSyncApp).container
        CoroutineScope(Dispatchers.Default).launch {
            try {
                val cfg = container.settings.snapshot()
                if (cfg.folderUri != null) {
                    SyncScheduler.schedulePeriodic(context, cfg.intervalMinutes)
                }
            } finally {
                pending.finish()
            }
        }
    }
}
