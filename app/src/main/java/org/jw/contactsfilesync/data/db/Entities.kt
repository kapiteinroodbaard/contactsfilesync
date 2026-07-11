package org.jw.contactsfilesync.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * The record of what the app last synced for one contact. This table — not the phone
 * and not the folder — is the arbiter of "has anything changed since last time".
 */
@Entity(
    tableName = "contact_mapping",
    indices = [Index(value = ["androidContactId"]), Index(value = ["lastFileDocId"])],
)
data class ContactMapping(
    @PrimaryKey val uid: String,
    /** Android aggregate Contacts._ID (can change on re-aggregation; re-resolved by lookupKey). */
    val androidContactId: Long?,
    val lookupKey: String?,
    /** Contacts.CONTACT_LAST_UPDATED_TIMESTAMP recorded at last export. */
    val lastPhoneUpdatedTs: Long = 0,
    /** SAF document id of the contact's file, if present. */
    val lastFileDocId: String? = null,
    val lastFileModified: Long = 0,
    val lastFileSize: Long = 0,
    /** SHA-256 of the normalized vCard we last wrote/read; breaks export↔import loops. */
    val lastContentHash: String? = null,
    /** True once the contact has been deleted on both sides (kept briefly to avoid resurrection). */
    val deletedTombstone: Boolean = false,
    val lastSyncedAt: Long = 0,
)

@Entity(tableName = "sync_event")
data class SyncEvent(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestamp: Long,
    /** One of SyncEventType names. */
    val type: String,
    val uid: String? = null,
    val message: String,
)

enum class SyncEventType { EXPORT, IMPORT, DELETE_PHONE, DELETE_FILE, CONFLICT, INFO, ERROR }

/** A Syncthing conflict file (`<uid>.sync-conflict-*.vcf`) awaiting manual resolution. */
@Entity(tableName = "conflict_entry")
data class ConflictEntry(
    @PrimaryKey val docId: String,
    val fileName: String,
    val uid: String?,
    val modified: Long,
    val firstSeen: Long,
)
