package org.jw.contactsfilesync.sync

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.ContextCompat
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jw.contactsfilesync.data.contacts.ContactSummary
import org.jw.contactsfilesync.data.contacts.ContactsRepository
import org.jw.contactsfilesync.data.contacts.accountKey
import org.jw.contactsfilesync.data.files.RemoteFile
import org.jw.contactsfilesync.data.db.ConflictEntry
import org.jw.contactsfilesync.data.db.ContactMapping
import org.jw.contactsfilesync.data.db.SyncDao
import org.jw.contactsfilesync.data.db.SyncEvent
import org.jw.contactsfilesync.data.db.SyncEventType
import org.jw.contactsfilesync.data.files.FolderRepository
import org.jw.contactsfilesync.data.prefs.SettingsRepository
import org.jw.contactsfilesync.data.vcard.VCardCodec

data class SyncProgress(val phase: String, val done: Int, val total: Int)

data class SyncResult(
    val ok: Boolean,
    val exported: Int = 0,
    val imported: Int = 0,
    val deletedOnPhone: Int = 0,
    val deletedInFolder: Int = 0,
    val merged: Int = 0,
    val conflicts: Int = 0,
    val errors: Int = 0,
    val message: String,
)

/**
 * Runs one full bidirectional sync cycle. Guarded by a mutex so a periodic run and a manual
 * "Sync now" never overlap. Change detection is metadata-only; files/contacts are read only
 * when their cheap change signal (phone timestamp, file mtime+size) differs from what the
 * Room mapping recorded.
 */
class SyncEngine(
    private val context: Context,
    private val dao: SyncDao,
    private val contacts: ContactsRepository,
    private val folder: FolderRepository,
    private val settings: SettingsRepository,
) {
    private val mutex = Mutex()

    fun hasContactsPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) ==
            PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CONTACTS) ==
            PackageManager.PERMISSION_GRANTED

    suspend fun sync(onProgress: (SyncProgress) -> Unit = {}): SyncResult = mutex.withLock {
        val cfg = settings.snapshot()
        if (cfg.folderUri == null) return@withLock fail("No folder selected")
        if (!hasContactsPermission()) return@withLock fail("Contacts permission not granted")
        val treeUri = runCatching { Uri.parse(cfg.folderUri) }.getOrNull()
            ?: return@withLock fail("Invalid folder")
        if (!folder.isAccessible(treeUri)) return@withLock fail("Folder no longer accessible")

        var exported = 0
        var imported = 0
        var deletedPhone = 0
        var deletedFolder = 0
        var merged = 0
        var errors = 0

        // Cheap reads we need regardless — reused for both the early-out and the full cycle.
        val summaries = contacts.listSummaries()
        val remoteStart = folder.list(treeUri)
        val labelPrint = contacts.labelFingerprint()

        // Early-out: if neither contacts nor the folder changed since the last completed sync,
        // there is nothing to do. This skips the whole multi-scan cycle on idle ticks (the
        // dominant battery cost). Any add/edit/delete/merge/conflict moves the phone timestamp or
        // the folder listing, so it always changes the signature and forces a full cycle. Label
        // renames/deletions move neither, so the group table's fingerprint is folded in too.
        val signature = signature(summaries, remoteStart, labelPrint)
        if (signature == cfg.lastSyncSignature) {
            settings.recordSyncResult(now(), "No changes")
            return@withLock SyncResult(ok = true, message = "No changes")
        }

        val remoteByUid = remoteStart.filter { !it.isConflict }.associateBy { it.uid }.toMutableMap()

        // ---- Phase M: consolidate merged contacts ----
        // When two contacts are linked into one Android aggregate, that aggregate carries two of
        // our UID markers. Keep a single canonical uid (min() → every device picks the same one),
        // drop the other marker + its now-redundant file, and let Phase A re-export the surviving
        // file with the aggregate's combined data. The dropped file's deletion propagates via
        // Syncthing, so other devices converge to one merged contact too.
        val markers0 = contacts.allUidMarkers()
        val removedDups = HashSet<String>()
        run {
            val dupGroups = markers0.entries
                .groupBy({ it.value }, { it.key })
                .filter { it.value.size > 1 }
            for ((_, uids) in dupGroups) {
                val canonical = uids.minOrNull() ?: continue
                uids.filter { it != canonical }.forEach { dup ->
                    // Only drop the marker/mapping once the redundant file is truly gone — else a
                    // lingering file would be re-imported next cycle and undo the merge.
                    val rf = remoteByUid[dup]
                    val fileGone = rf == null || folder.delete(treeUri, rf.docId)
                    if (!fileGone) {
                        errors++
                        logEvent(SyncEventType.ERROR, dup, "Merge cleanup: couldn't delete file, will retry")
                        return@forEach
                    }
                    contacts.removeUidMarker(dup)
                    remoteByUid.remove(dup)
                    dao.deleteMappingByUid(dup)
                    removedDups += dup
                    merged++
                    logEvent(SyncEventType.INFO, dup, "Merged into $canonical")
                }
            }
        }

        // Markers after consolidation, derived without a second full scan.
        val markers = if (removedDups.isEmpty()) markers0 else markers0.filterKeys { it !in removedDups }
        val contactIdToUid = markers.entries.associate { (uid, cid) -> cid to uid }

        // Sync is fixed to the device-local account ("DEVICE"): it is both the only account we
        // export from and the account we import into, so contacts converge to DEVICE on every
        // device. Contacts in other accounts (Google, Signal annotations, …) are ignored.
        // One RawContacts scan yields both the device account and each contact's account keys.
        val accounts = contacts.scanAccounts()
        val deviceType = accounts.deviceType
        val deviceName = accounts.deviceName
        val deviceKey = accountKey(deviceType, deviceName)
        val contactAccounts = accounts.contactAccountKeys
        val labelTitles = contacts.labelGroups(deviceType, deviceName)

        // A renamed or deleted label changes its members' content without bumping their phone
        // timestamps, so re-read every DEVICE contact once; the content hash below still skips
        // the ones that didn't change. Also covers the first sync after labels were introduced.
        val labelsChanged = labelPrint != cfg.lastLabelFingerprint

        // Load all mappings once for the export/import lookups (avoids N+M point queries).
        val mappingByUid = dao.getAllMappings().associateBy { it.uid }

        // ---- Phase A: phone -> folder ----
        val handledUids = HashSet<String>()
        summaries.forEachIndexed { i, s ->
            onProgress(SyncProgress("Exporting contacts", i, summaries.size))
            runCatching {
                // Only export DEVICE contacts. A previously-synced contact now outside DEVICE is
                // "frozen" — not re-exported, not re-imported over, and never deleted.
                if (contactAccounts[s.contactId]?.contains(deviceKey) != true) {
                    contactIdToUid[s.contactId]?.let { handledUids += it }
                    return@runCatching
                }
                val existingUid = contactIdToUid[s.contactId]
                val uid = existingUid ?: contacts.ensureUid(s.contactId) ?: return@runCatching
                val mapping = mappingByUid[uid]
                val phoneChanged = mapping == null || mapping.lastPhoneUpdatedTs != s.lastUpdated
                if (!phoneChanged && !labelsChanged) return@runCatching
                // Only a real phone-side change claims the uid for this cycle (phone wins over a
                // concurrent file edit). An unchanged contact must stay importable in Phase B, or
                // edits arriving from other devices would never be applied.
                if (phoneChanged) handledUids += uid

                val record = contacts.readContact(s.contactId, uid, cfg.includePhotos, labelTitles)
                    ?: return@runCatching
                val hash = VCardCodec.contentHash(record)
                if (mapping?.lastContentHash == hash) {
                    // Content unchanged (e.g. re-aggregation or a just-imported edit): only
                    // refresh the recorded phone timestamp so we stop re-reading it.
                    dao.upsertMapping(
                        mapping.copy(
                            androidContactId = s.contactId,
                            lookupKey = s.lookupKey,
                            lastPhoneUpdatedTs = s.lastUpdated,
                            lastSyncedAt = now(),
                        ),
                    )
                    return@runCatching
                }
                handledUids += uid // about to overwrite the file, so Phase B must not re-import it
                val content = VCardCodec.encode(record)
                val docId = folder.write(treeUri, uid, content, mapping?.lastFileDocId)
                    ?: run { errors++; logEvent(SyncEventType.ERROR, uid, "Failed to write file"); return@runCatching }
                val stat = folder.stat(treeUri, docId)
                dao.upsertMapping(
                    ContactMapping(
                        uid = uid,
                        androidContactId = s.contactId,
                        lookupKey = s.lookupKey,
                        lastPhoneUpdatedTs = s.lastUpdated,
                        lastFileDocId = docId,
                        lastFileModified = stat?.modified ?: 0,
                        lastFileSize = stat?.size ?: content.length.toLong(),
                        lastContentHash = hash,
                        deletedTombstone = false,
                        lastSyncedAt = now(),
                    ),
                )
                exported++
                logEvent(SyncEventType.EXPORT, uid, "Exported ${record.displayName ?: uid}")
            }.onFailure { errors++; logEvent(SyncEventType.ERROR, null, it.message ?: "export error") }
        }

        // ---- Phase B: folder -> phone (skip uids the phone already reconciled this cycle) ----
        // New contacts land in the DEVICE account computed above, matching OS restores.
        val toImport = remoteByUid.values.filter { it.uid !in handledUids }
        toImport.forEachIndexed { i, rf ->
            onProgress(SyncProgress("Importing files", i, toImport.size))
            runCatching {
                val mapping = mappingByUid[rf.uid]
                val changed = mapping == null ||
                    mapping.lastFileDocId == null ||
                    mapping.lastFileModified != rf.modified ||
                    mapping.lastFileSize != rf.size
                if (!changed) return@runCatching

                val text = folder.read(treeUri, rf.docId)
                    ?: run { errors++; logEvent(SyncEventType.ERROR, rf.uid, "Failed to read file"); return@runCatching }
                val parsed = VCardCodec.decode(text, rf.uid) ?: return@runCatching
                val record = parsed.copy(uid = rf.uid)
                val hash = VCardCodec.contentHash(record)
                if (mapping?.lastContentHash == hash) {
                    // File metadata changed but content matches what we already have.
                    dao.upsertMapping(
                        mapping.copy(
                            lastFileDocId = rf.docId,
                            lastFileModified = rf.modified,
                            lastFileSize = rf.size,
                            lastSyncedAt = now(),
                        ),
                    )
                    return@runCatching
                }
                val contactId = contacts.upsert(record, cfg.includePhotos, deviceType, deviceName)
                    ?: run { errors++; logEvent(SyncEventType.ERROR, rf.uid, "Failed to write contact"); return@runCatching }
                dao.upsertMapping(
                    ContactMapping(
                        uid = rf.uid,
                        androidContactId = contactId,
                        lookupKey = null,
                        lastPhoneUpdatedTs = contacts.getLastUpdatedForContact(contactId),
                        lastFileDocId = rf.docId,
                        lastFileModified = rf.modified,
                        lastFileSize = rf.size,
                        lastContentHash = hash,
                        deletedTombstone = false,
                        lastSyncedAt = now(),
                    ),
                )
                imported++
                logEvent(SyncEventType.IMPORT, rf.uid, "Imported ${record.displayName ?: rf.uid}")
            }.onFailure { errors++; logEvent(SyncEventType.ERROR, rf.uid, it.message ?: "import error") }
        }

        // ---- Phase C: deletions (recompute both sides so this cycle's writes aren't misread) ----
        val remoteAfter = folder.list(treeUri)
        val remoteNormal = remoteAfter.filter { !it.isConflict }
        val remoteNormalUids = remoteNormal.map { it.uid }.toSet()
        val remoteDocByUid = remoteNormal.associate { it.uid to it.docId }
        val phoneUids = contacts.allUidMarkers().keys
        val mappingsAfter = dao.getAllMappings()
        val tracked = mappingsAfter.filter { !it.deletedTombstone && it.lastFileDocId != null }

        // Deletion is the only irreversible action, so it gets a safety net. A "candidate" is a
        // contact present on one side but missing on the other. We refuse to propagate deletions
        // when a whole side has vanished or a suspiciously large fraction would be wiped — the
        // usual cause is a transient glitch (folder unmounted, Syncthing resetting, a contacts
        // permission hiccup returning zero rows), not a real mass delete.
        val phoneDeleteCandidates = tracked.count { it.uid in phoneUids && it.uid !in remoteNormalUids }
        val fileDeleteCandidates = tracked.count { it.uid !in phoneUids && it.uid in remoteNormalUids }
        val trackedOnPhone = tracked.count { it.uid in phoneUids }
        val trackedOnFile = tracked.count { it.uid in remoteNormalUids }

        val blockPhoneDeletions = phoneDeleteCandidates > 0 && (
            remoteNormalUids.isEmpty() ||
                (phoneDeleteCandidates >= DELETE_SAFETY_MIN && phoneDeleteCandidates * 2 >= trackedOnPhone)
            )
        val blockFileDeletions = fileDeleteCandidates > 0 && (
            phoneUids.isEmpty() ||
                (fileDeleteCandidates >= DELETE_SAFETY_MIN && fileDeleteCandidates * 2 >= trackedOnFile)
            )
        if (blockPhoneDeletions) {
            errors++
            logEvent(
                SyncEventType.ERROR, null,
                "Safety stop: the folder is empty or incomplete — kept $phoneDeleteCandidates contact(s) " +
                    "instead of deleting them. Nothing was removed from your phone.",
            )
        }
        if (blockFileDeletions) {
            errors++
            logEvent(
                SyncEventType.ERROR, null,
                "Safety stop: contacts read as empty or incomplete — kept $fileDeleteCandidates file(s).",
            )
        }

        tracked.forEach { m ->
            val onPhone = m.uid in phoneUids
            val onFile = m.uid in remoteNormalUids
            when {
                onPhone && onFile -> Unit
                onPhone && !onFile -> {
                    // File deleted on another device → remove the contact here.
                    if (blockPhoneDeletions) return@forEach // keep mapping; retry once the folder is back
                    if (contacts.deleteByUid(m.uid)) {
                        deletedPhone++
                        logEvent(SyncEventType.DELETE_PHONE, m.uid, "Deleted contact (file removed)")
                    }
                    dao.deleteMappingByUid(m.uid)
                }
                !onPhone && onFile -> {
                    // Contact deleted on this phone → remove its file.
                    if (blockFileDeletions) return@forEach
                    val docId = remoteDocByUid[m.uid]
                    if (docId != null && folder.delete(treeUri, docId)) {
                        deletedFolder++
                        logEvent(SyncEventType.DELETE_FILE, m.uid, "Deleted file (contact removed)")
                    }
                    dao.deleteMappingByUid(m.uid)
                }
                else -> dao.deleteMappingByUid(m.uid) // gone from both sides
            }
        }

        // Prune dead tracking rows (contact gone AND file gone) so the mapping table — and the
        // "contacts synced" count derived from it — can never accumulate stale entries. This is
        // pure bookkeeping (no contact/file is touched), so it is not subject to the safety guard.
        mappingsAfter.forEach { m ->
            if (!m.deletedTombstone && m.uid !in phoneUids && m.uid !in remoteNormalUids) {
                dao.deleteMappingByUid(m.uid)
            }
        }

        // ---- Phase D: reconcile Syncthing conflict files ----
        val conflictFiles = remoteAfter.filter { it.isConflict }
        val conflictDocIds = conflictFiles.map { it.docId }.toSet()
        dao.getConflicts().forEach { if (it.docId !in conflictDocIds) dao.deleteConflict(it.docId) }
        conflictFiles.forEach { cf ->
            dao.upsertConflict(
                ConflictEntry(
                    docId = cf.docId,
                    fileName = cf.fileName,
                    uid = cf.uid,
                    modified = cf.modified,
                    firstSeen = now(),
                ),
            )
        }
        if (conflictFiles.isNotEmpty()) {
            logEvent(SyncEventType.CONFLICT, null, "${conflictFiles.size} conflict file(s) need attention")
        }

        // Honest "contacts synced" figure: this phone's contacts that are mirrored to a file,
        // recomputed from live state so it reflects reality rather than accumulated mappings.
        val syncedNow = mappingsAfter.count {
            !it.deletedTombstone && it.uid in phoneUids && it.uid in remoteNormalUids
        }
        settings.setSyncedCount(syncedNow)

        // Record the settled state so the next idle tick can early-out. Reuse remoteAfter (already
        // fresh after this cycle's writes); re-read summaries and labels once since imports/marker
        // inserts bump phone timestamps and imports may create labels.
        val labelPrintAfter = contacts.labelFingerprint()
        settings.setLastSyncSignature(
            signature(contacts.listSummaries(), remoteAfter, labelPrintAfter),
            labelPrintAfter,
        )

        // Trim old history (keep 30 days).
        dao.deleteEventsBefore(now() - 30L * 24 * 60 * 60 * 1000)

        val msg = "↑$exported ↓$imported ✕phone $deletedPhone ✕file $deletedFolder" +
            (if (merged > 0) " ⤳$merged merged" else "") +
            (if (conflictFiles.isNotEmpty()) " ⚠${conflictFiles.size}" else "") +
            (if (errors > 0) " (errors $errors)" else "")
        settings.recordSyncResult(now(), msg)
        SyncResult(
            ok = errors == 0,
            exported = exported,
            imported = imported,
            deletedOnPhone = deletedPhone,
            deletedInFolder = deletedFolder,
            merged = merged,
            conflicts = conflictFiles.size,
            errors = errors,
            message = msg,
        )
    }

    /**
     * Delete all contacts in one account. Because the user chose "delete everywhere", this also
     * removes their files so the deletion propagates via Syncthing, and clears their mappings.
     * Requires an accessible folder; returns the number of contacts deleted, or -1 if the folder
     * is unavailable (so nothing is deleted).
     */
    suspend fun deleteAccountEverywhere(accountType: String?, accountName: String?): Int = mutex.withLock {
        val cfg = settings.snapshot()
        val treeUri = cfg.folderUri?.let { runCatching { Uri.parse(it) }.getOrNull() }
        if (treeUri == null || !folder.isAccessible(treeUri)) return@withLock -1

        val docByUid = folder.list(treeUri).associateBy { it.uid }
        val result = contacts.deleteAccount(accountType, accountName)
        var filesDeleted = 0
        result.syncedUids.forEach { uid ->
            docByUid[uid]?.let { if (folder.delete(treeUri, it.docId)) filesDeleted++ }
            dao.deleteMappingByUid(uid)
        }
        logEvent(
            SyncEventType.DELETE_PHONE, null,
            "Deleted ${result.rawContactsDeleted} contact(s) from ${accountName ?: "device"}; " +
                "removed $filesDeleted file(s) everywhere",
        )
        result.rawContactsDeleted
    }

    private suspend fun fail(reason: String): SyncResult {
        settings.recordSyncResult(now(), "Skipped: $reason")
        return SyncResult(ok = false, message = reason)
    }

    private suspend fun logEvent(type: SyncEventType, uid: String?, message: String) {
        dao.insertEvent(SyncEvent(timestamp = now(), type = type.name, uid = uid, message = message))
    }

    private fun now() = System.currentTimeMillis()

    companion object {
        /** Below this many deletions we don't apply the "over half the set" bulk guard. */
        private const val DELETE_SAFETY_MIN = 5

        /**
         * Order-independent fingerprint of the phone + folder state. Any contact add/edit/delete
         * changes a `lastUpdated` (so the phone terms move); any file add/edit/delete/rename or a
         * new conflict file changes the folder terms; any label add/rename/delete changes
         * [labels]. Equal signatures ⇒ nothing to sync.
         */
        fun signature(summaries: List<ContactSummary>, files: List<RemoteFile>, labels: String = ""): String {
            val phoneSum = summaries.sumOf { it.contactId * 1_000_003L + it.lastUpdated }
            val phoneMax = summaries.maxOfOrNull { it.lastUpdated } ?: 0L
            val normal = files.filter { !it.isConflict }
            val fileSum = normal.sumOf { it.uid.hashCode().toLong() * 131L + it.modified * 31L + it.size }
            val conflicts = files.size - normal.size
            return "${summaries.size}|$phoneSum|$phoneMax|${normal.size}|$fileSum|$conflicts|$labels"
        }
    }
}
