package org.jw.contactsfilesync.data.files

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract

/**
 * Metadata of one `.vcf` file in the synced folder, obtained WITHOUT opening the file.
 * [modified] + [size] are the change signal used to decide whether the file must be read.
 */
data class RemoteFile(
    val docId: String,
    val fileName: String,
    val uid: String,
    val modified: Long,
    val size: Long,
    val isConflict: Boolean,
)

/**
 * All folder I/O via the Storage Access Framework against the user-picked tree URI.
 * Filenames are stable (`<uid>.vcf`) so two devices editing the same contact write to the
 * same path, letting Syncthing produce `<uid>.sync-conflict-*.vcf` for conflicts.
 */
class FolderRepository(private val context: Context) {

    private val resolver get() = context.contentResolver

    fun persistPermission(treeUri: Uri) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching { resolver.takePersistableUriPermission(treeUri, flags) }
    }

    /** True if we still hold read/write access to [treeUri] and it resolves. */
    fun isAccessible(treeUri: Uri): Boolean {
        val held = resolver.persistedUriPermissions.any {
            it.uri == treeUri && it.isReadPermission && it.isWritePermission
        }
        if (!held) return false
        return runCatching {
            val childrenUri = childrenUri(treeUri)
            resolver.query(childrenUri, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)
                ?.use { true } ?: false
        }.getOrDefault(false)
    }

    /** One cheap cursor over the folder; opens no files. */
    fun list(treeUri: Uri): List<RemoteFile> {
        val childrenUri = childrenUri(treeUri)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_SIZE,
        )
        val out = ArrayList<RemoteFile>()
        resolver.query(childrenUri, projection, null, null, null)?.use { c ->
            val idIdx = 0
            val nameIdx = 1
            val modIdx = 2
            val sizeIdx = 3
            while (c.moveToNext()) {
                val name = c.getString(nameIdx) ?: continue
                val parsed = parseVcfName(name) ?: continue
                out += RemoteFile(
                    docId = c.getString(idIdx),
                    fileName = name,
                    uid = parsed.first,
                    modified = if (c.isNull(modIdx)) 0 else c.getLong(modIdx),
                    size = if (c.isNull(sizeIdx)) 0 else c.getLong(sizeIdx),
                    isConflict = parsed.second,
                )
            }
        }
        return out
    }

    fun read(treeUri: Uri, docId: String): String? {
        val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
        return runCatching {
            resolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
        }.getOrNull()
    }

    /**
     * Create or overwrite `<uid>.vcf` with [content]. Returns the file's document id.
     * Reuses [existingDocId] when known to avoid a lookup.
     */
    fun write(treeUri: Uri, uid: String, content: String, existingDocId: String?): String? {
        val docId = existingDocId ?: findDocId(treeUri, "$uid.vcf")
        val targetUri = if (docId != null) {
            DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
        } else {
            createVcf(treeUri, uid) ?: return null
        }
        val ok = runCatching {
            // "wt" = write + truncate, so overwrites shrink correctly.
            resolver.openOutputStream(targetUri, "wt")?.use {
                it.write(content.toByteArray(Charsets.UTF_8)); true
            } ?: false
        }.getOrDefault(false)
        return if (ok) DocumentsContract.getDocumentId(targetUri) else null
    }

    fun delete(treeUri: Uri, docId: String): Boolean {
        val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
        return runCatching { DocumentsContract.deleteDocument(resolver, uri) }.getOrDefault(false)
    }

    /** Freshly read metadata for one file (used after a write to record mtime/size). */
    fun stat(treeUri: Uri, docId: String): RemoteFile? {
        val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_SIZE,
        )
        return resolver.query(uri, projection, null, null, null)?.use { c ->
            if (!c.moveToFirst()) return null
            val name = c.getString(0) ?: return null
            val parsed = parseVcfName(name) ?: return null
            RemoteFile(
                docId = docId,
                fileName = name,
                uid = parsed.first,
                modified = if (c.isNull(1)) 0 else c.getLong(1),
                size = if (c.isNull(2)) 0 else c.getLong(2),
                isConflict = parsed.second,
            )
        }
    }

    // ---- internals ----

    private fun childrenUri(treeUri: Uri): Uri {
        val parentDocId = DocumentsContract.getTreeDocumentId(treeUri)
        return DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
    }

    private fun findDocId(treeUri: Uri, fileName: String): String? =
        list(treeUri).firstOrNull { it.fileName == fileName }?.docId

    private fun createVcf(treeUri: Uri, uid: String): Uri? {
        val parentDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
        val created = runCatching {
            // text/x-vcard maps to the .vcf extension in Android's MIME table.
            DocumentsContract.createDocument(resolver, parentUri, "text/x-vcard", uid)
        }.getOrNull() ?: return null
        // Guarantee the on-disk name is exactly "<uid>.vcf" (providers vary on extensions).
        val desired = "$uid.vcf"
        val currentName = displayName(created)
        if (currentName != null && currentName != desired) {
            val renamed = runCatching {
                DocumentsContract.renameDocument(resolver, created, desired)
            }.getOrNull()
            if (renamed != null) return renamed
        }
        return created
    }

    private fun displayName(uri: Uri): String? = runCatching {
        resolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()

    companion object {
        private const val CONFLICT_MARKER = ".sync-conflict-"

        /** Returns (uid, isConflict) for a `.vcf` file, or null if not one of ours. */
        fun parseVcfName(name: String): Pair<String, Boolean>? {
            if (!name.endsWith(".vcf", ignoreCase = true)) return null
            val base = name.dropLast(4)
            val idx = base.indexOf(CONFLICT_MARKER)
            return if (idx >= 0) base.substring(0, idx) to true
            else base to false
        }

        @Suppress("unused")
        fun fileNameFor(uid: String) = "$uid.vcf"
    }
}
