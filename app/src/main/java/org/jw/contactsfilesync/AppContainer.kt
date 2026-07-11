package org.jw.contactsfilesync

import android.content.Context
import org.jw.contactsfilesync.data.contacts.ContactsRepository
import org.jw.contactsfilesync.data.db.AppDatabase
import org.jw.contactsfilesync.data.db.SyncDao
import org.jw.contactsfilesync.data.files.FolderRepository
import org.jw.contactsfilesync.data.prefs.SettingsRepository
import org.jw.contactsfilesync.sync.SyncEngine

/**
 * Tiny hand-rolled dependency graph. Deliberately not Hilt: with no compiler available in
 * this environment, manual wiring removes a whole class of annotation-processor failure
 * modes while staying just as testable (every dependency is constructor-injected).
 */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    val database: AppDatabase by lazy { AppDatabase.get(appContext) }
    val syncDao: SyncDao by lazy { database.syncDao() }
    val settings: SettingsRepository by lazy { SettingsRepository(appContext) }
    val contactsRepository: ContactsRepository by lazy { ContactsRepository(appContext) }
    val folderRepository: FolderRepository by lazy { FolderRepository(appContext) }
    val syncEngine: SyncEngine by lazy {
        SyncEngine(appContext, syncDao, contactsRepository, folderRepository, settings)
    }
}
