package org.jw.contactsfilesync.sync

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import org.jw.contactsfilesync.data.prefs.SettingsRepository
import java.util.concurrent.TimeUnit

object SyncScheduler {
    const val PERIODIC_WORK = "periodic_sync"
    const val MANUAL_WORK = "manual_sync"

    /** WorkManager's hard floor for periodic work. */
    private const val MIN_PERIODIC_MINUTES = 15L

    fun schedulePeriodic(context: Context, intervalMinutes: Long) {
        val wm = WorkManager.getInstance(context)
        if (intervalMinutes <= SettingsRepository.MANUAL_ONLY) {
            wm.cancelUniqueWork(PERIODIC_WORK)
            return
        }
        val minutes = intervalMinutes.coerceAtLeast(MIN_PERIODIC_MINUTES)
        // Pause scheduled syncs when the battery is low. ("Sync now" stays unconstrained.)
        val constraints = Constraints.Builder().setRequiresBatteryNotLow(true).build()
        val request = PeriodicWorkRequestBuilder<SyncWorker>(minutes, TimeUnit.MINUTES)
            .setConstraints(constraints)
            .build()
        wm.enqueueUniquePeriodicWork(PERIODIC_WORK, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    fun syncNow(context: Context) {
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .build()
        WorkManager.getInstance(context)
            .enqueueUniqueWork(MANUAL_WORK, ExistingWorkPolicy.KEEP, request)
    }
}
