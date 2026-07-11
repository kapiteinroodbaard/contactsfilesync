package org.jw.contactsfilesync.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import org.jw.contactsfilesync.ContactsFileSyncApp
import org.jw.contactsfilesync.data.db.SyncEvent
import org.jw.contactsfilesync.data.db.SyncEventType

/**
 * Runs a sync cycle as ordinary WorkManager background work.
 *
 * A contacts sync is short and local, so it deliberately does NOT start a foreground service —
 * that path (FGS type dataSync) is the main source of hard-to-diagnose crashes on Android
 * 14–16 and buys us nothing here. WorkManager already holds a wakelock and lets the worker
 * finish. Any failure is recorded to History so it can be seen in-app without a cable.
 */
class SyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    private val container get() = (applicationContext as ContactsFileSyncApp).container

    override suspend fun doWork(): Result {
        return try {
            val result = container.syncEngine.sync { progress ->
                setProgressAsync(
                    workDataOf(
                        KEY_PHASE to progress.phase,
                        KEY_DONE to progress.done,
                        KEY_TOTAL to progress.total,
                    ),
                )
            }
            val output = workDataOf(KEY_MESSAGE to result.message, KEY_OK to result.ok)
            if (result.ok) Result.success(output) else Result.failure(output)
        } catch (t: Throwable) {
            runCatching {
                container.syncDao.insertEvent(
                    SyncEvent(
                        timestamp = System.currentTimeMillis(),
                        type = SyncEventType.ERROR.name,
                        uid = null,
                        message = "Sync failed: ${t.javaClass.simpleName}: ${t.message}",
                    ),
                )
            }
            Result.failure(workDataOf(KEY_MESSAGE to (t.message ?: "sync failed")))
        }
    }

    companion object {
        const val KEY_PHASE = "phase"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        const val KEY_MESSAGE = "message"
        const val KEY_OK = "ok"
    }
}
