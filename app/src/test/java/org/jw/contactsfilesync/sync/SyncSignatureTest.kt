package org.jw.contactsfilesync.sync

import org.jw.contactsfilesync.data.contacts.ContactSummary
import org.jw.contactsfilesync.data.files.RemoteFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class SyncSignatureTest {

    private fun contact(id: Long, updated: Long) = ContactSummary(id, "lk$id", updated)
    private fun file(uid: String, mod: Long, size: Long, conflict: Boolean = false) =
        RemoteFile("doc-$uid", "$uid.vcf", uid, mod, size, conflict)

    private val contacts = listOf(contact(1, 1000), contact(2, 2000), contact(3, 3000))
    private val files = listOf(file("a", 10, 100), file("b", 20, 200))

    @Test
    fun sameStateSameSignature() {
        assertEquals(SyncEngine.signature(contacts, files), SyncEngine.signature(contacts, files))
    }

    @Test
    fun orderIndependent() {
        assertEquals(
            SyncEngine.signature(contacts, files),
            SyncEngine.signature(contacts.reversed(), files.reversed()),
        )
    }

    @Test
    fun contactEditChangesSignature() {
        val edited = listOf(contact(1, 1000), contact(2, 2999), contact(3, 3000)) // ts changed
        assertNotEquals(SyncEngine.signature(contacts, files), SyncEngine.signature(edited, files))
    }

    @Test
    fun contactAddOrRemoveChangesSignature() {
        val added = contacts + contact(4, 4000)
        assertNotEquals(SyncEngine.signature(contacts, files), SyncEngine.signature(added, files))
        assertNotEquals(SyncEngine.signature(contacts, files), SyncEngine.signature(contacts.dropLast(1), files))
    }

    @Test
    fun fileChangeChangesSignature() {
        val newMtime = listOf(file("a", 11, 100), file("b", 20, 200))
        val newSize = listOf(file("a", 10, 101), file("b", 20, 200))
        val added = files + file("c", 30, 300)
        assertNotEquals(SyncEngine.signature(contacts, files), SyncEngine.signature(contacts, newMtime))
        assertNotEquals(SyncEngine.signature(contacts, files), SyncEngine.signature(contacts, newSize))
        assertNotEquals(SyncEngine.signature(contacts, files), SyncEngine.signature(contacts, added))
    }

    @Test
    fun labelChangeChangesSignature() {
        // Label renames/deletions don't move contact timestamps; only the label term catches them.
        assertNotEquals(
            SyncEngine.signature(contacts, files, "2|100"),
            SyncEngine.signature(contacts, files, "2|101"),
        )
    }

    @Test
    fun newConflictFileChangesSignature() {
        val withConflict = files + file("a", 10, 100, conflict = true)
        assertNotEquals(SyncEngine.signature(contacts, files), SyncEngine.signature(contacts, withConflict))
    }
}
