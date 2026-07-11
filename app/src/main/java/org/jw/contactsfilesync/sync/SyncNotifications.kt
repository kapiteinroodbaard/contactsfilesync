package org.jw.contactsfilesync.sync

import android.app.Notification
import android.content.Context
import androidx.core.app.NotificationCompat
import org.jw.contactsfilesync.R

object SyncNotifications {
    const val CHANNEL_ID = "contact_sync"
    const val NOTIFICATION_ID = 1001

    fun buildForeground(context: Context, text: String): Notification =
        NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_sync)
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText(text)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
}
