package org.jw.contactsfilesync.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

/** Immutable snapshot of settings the sync worker needs. */
data class SyncSettings(
    val folderUri: String?,
    val intervalMinutes: Long,
    val includePhotos: Boolean,
    val propagateDeletions: Boolean,
    /** Account keys allowed to export. null = all accounts (default). */
    val enabledAccounts: Set<String>?,
)

class SettingsRepository(private val context: Context) {

    private object Keys {
        val FOLDER_URI = stringPreferencesKey("folder_uri")
        val INTERVAL_MINUTES = longPreferencesKey("interval_minutes")
        val INCLUDE_PHOTOS = booleanPreferencesKey("include_photos")
        val PROPAGATE_DELETIONS = booleanPreferencesKey("propagate_deletions")
        val ONBOARDING_COMPLETE = booleanPreferencesKey("onboarding_complete")
        val LAST_SYNC_AT = longPreferencesKey("last_sync_at")
        val LAST_SYNC_RESULT = stringPreferencesKey("last_sync_result")
        val SYNCED_COUNT = intPreferencesKey("synced_count")
        val ENABLED_ACCOUNTS = stringSetPreferencesKey("enabled_accounts")
    }

    companion object {
        const val DEFAULT_INTERVAL_MINUTES = 60L
        const val MANUAL_ONLY = 0L

        /** Selectable intervals (minutes). 0 = manual only. 15 is WorkManager's floor. */
        val INTERVAL_OPTIONS = listOf(15L, 30L, 60L, 120L, 360L, 720L, 1440L, MANUAL_ONLY)
    }

    val folderUri: Flow<String?> = context.dataStore.data.map { it[Keys.FOLDER_URI] }
    val intervalMinutes: Flow<Long> =
        context.dataStore.data.map { it[Keys.INTERVAL_MINUTES] ?: DEFAULT_INTERVAL_MINUTES }
    val includePhotos: Flow<Boolean> =
        context.dataStore.data.map { it[Keys.INCLUDE_PHOTOS] ?: true }
    val propagateDeletions: Flow<Boolean> =
        context.dataStore.data.map { it[Keys.PROPAGATE_DELETIONS] ?: true }
    val onboardingComplete: Flow<Boolean> =
        context.dataStore.data.map { it[Keys.ONBOARDING_COMPLETE] ?: false }
    val lastSyncAt: Flow<Long> = context.dataStore.data.map { it[Keys.LAST_SYNC_AT] ?: 0L }
    val lastSyncResult: Flow<String?> = context.dataStore.data.map { it[Keys.LAST_SYNC_RESULT] }

    /** Number of this phone's contacts currently mirrored to a file, as of the last sync. */
    val syncedCount: Flow<Int> = context.dataStore.data.map { it[Keys.SYNCED_COUNT] ?: 0 }

    /** Account keys allowed to sync; null = all accounts (default). */
    val enabledAccounts: Flow<Set<String>?> =
        context.dataStore.data.map { it[Keys.ENABLED_ACCOUNTS] }

    suspend fun snapshot(): SyncSettings {
        val prefs = context.dataStore.data.first()
        return SyncSettings(
            folderUri = prefs[Keys.FOLDER_URI],
            intervalMinutes = prefs[Keys.INTERVAL_MINUTES] ?: DEFAULT_INTERVAL_MINUTES,
            includePhotos = prefs[Keys.INCLUDE_PHOTOS] ?: true,
            propagateDeletions = prefs[Keys.PROPAGATE_DELETIONS] ?: true,
            enabledAccounts = prefs[Keys.ENABLED_ACCOUNTS],
        )
    }

    suspend fun setFolderUri(uri: String?) = context.dataStore.edit { prefs ->
        if (uri == null) prefs.remove(Keys.FOLDER_URI) else prefs[Keys.FOLDER_URI] = uri
    }

    suspend fun setIntervalMinutes(minutes: Long) =
        context.dataStore.edit { it[Keys.INTERVAL_MINUTES] = minutes }

    suspend fun setIncludePhotos(value: Boolean) =
        context.dataStore.edit { it[Keys.INCLUDE_PHOTOS] = value }

    suspend fun setPropagateDeletions(value: Boolean) =
        context.dataStore.edit { it[Keys.PROPAGATE_DELETIONS] = value }

    suspend fun setOnboardingComplete(value: Boolean) =
        context.dataStore.edit { it[Keys.ONBOARDING_COMPLETE] = value }

    suspend fun recordSyncResult(timestamp: Long, result: String) = context.dataStore.edit {
        it[Keys.LAST_SYNC_AT] = timestamp
        it[Keys.LAST_SYNC_RESULT] = result
    }

    suspend fun setSyncedCount(count: Int) =
        context.dataStore.edit { it[Keys.SYNCED_COUNT] = count }

    /** null clears the allowlist (sync all accounts, including any added later). */
    suspend fun setEnabledAccounts(accounts: Set<String>?) = context.dataStore.edit { prefs ->
        if (accounts == null) prefs.remove(Keys.ENABLED_ACCOUNTS) else prefs[Keys.ENABLED_ACCOUNTS] = accounts
    }
}
