package org.jw.contactsfilesync.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface SyncDao {

    // ---- contact_mapping ----

    @Query("SELECT * FROM contact_mapping")
    suspend fun getAllMappings(): List<ContactMapping>

    @Query("SELECT * FROM contact_mapping WHERE deletedTombstone = 0")
    suspend fun getActiveMappings(): List<ContactMapping>

    @Query("SELECT * FROM contact_mapping WHERE uid = :uid LIMIT 1")
    suspend fun getMappingByUid(uid: String): ContactMapping?

    @Query("SELECT * FROM contact_mapping WHERE androidContactId = :contactId LIMIT 1")
    suspend fun getMappingByContactId(contactId: Long): ContactMapping?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMapping(mapping: ContactMapping)

    @Query("DELETE FROM contact_mapping WHERE uid = :uid")
    suspend fun deleteMappingByUid(uid: String)

    @Query("SELECT COUNT(*) FROM contact_mapping WHERE deletedTombstone = 0")
    fun observeSyncedCount(): Flow<Int>

    // ---- sync_event ----

    @Insert
    suspend fun insertEvent(event: SyncEvent)

    @Query("SELECT * FROM sync_event ORDER BY timestamp DESC LIMIT :limit")
    fun observeRecentEvents(limit: Int): Flow<List<SyncEvent>>

    @Query("DELETE FROM sync_event WHERE timestamp < :cutoff")
    suspend fun deleteEventsBefore(cutoff: Long)

    // ---- conflict_entry ----

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertConflict(conflict: ConflictEntry)

    @Query("SELECT * FROM conflict_entry ORDER BY modified DESC")
    fun observeConflicts(): Flow<List<ConflictEntry>>

    @Query("SELECT * FROM conflict_entry")
    suspend fun getConflicts(): List<ConflictEntry>

    @Query("DELETE FROM conflict_entry WHERE docId = :docId")
    suspend fun deleteConflict(docId: String)

    @Query("SELECT COUNT(*) FROM conflict_entry")
    fun observeConflictCount(): Flow<Int>
}
