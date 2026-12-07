package org.jw.contactsfilesync.data.vcard

import org.jw.contactsfilesync.data.model.ContactPhoto
import org.jw.contactsfilesync.data.model.ContactRecord
import org.jw.contactsfilesync.data.model.EventDate
import org.jw.contactsfilesync.data.model.PostalAddress
import org.jw.contactsfilesync.data.model.TypedValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VCardCodecTest {

    private fun sample(uid: String) = ContactRecord(
        uid = uid,
        displayName = "María O'Brien-Núñez",
        given = "María",
        family = "O'Brien-Núñez",
        middle = "Luz",
        nickname = "Mari",
        organization = "Acme, Inc.",
        department = "R&D",
        jobTitle = "Engineer",
        phones = listOf(
            TypedValue("+3212345678", 2), // mobile
            TypedValue("+3298765432", 3), // work
            TypedValue("+321111", 0, "WhatsApp"), // custom label
        ),
        emails = listOf(TypedValue("maria@example.com", 1)),
        addresses = listOf(
            PostalAddress(street = "Rue de la Loi 1", city = "Brussels", postcode = "1000", country = "Belgium", type = 2),
        ),
        websites = listOf(TypedValue("https://example.com", 7)),
        events = listOf(EventDate("1990-05-01", 3)),
        notes = listOf("Line one\nLine two; with, punctuation"),
        photo = ContactPhoto(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8), "image/jpeg"),
    )

    @Test
    fun roundTripPreservesCoreFields() {
        val original = sample("11111111-1111-1111-1111-111111111111")
        val text = VCardCodec.encode(original)
        val decoded = VCardCodec.decode(text, fallbackUid = "unused")
        assertNotNull(decoded)
        decoded!!
        assertEquals(original.uid, decoded.uid)
        assertEquals(original.displayName, decoded.displayName)
        assertEquals(original.given, decoded.given)
        assertEquals(original.family, decoded.family)
        assertEquals(original.nickname, decoded.nickname)
        assertEquals(original.organization, decoded.organization)
        assertEquals(original.jobTitle, decoded.jobTitle)
        assertEquals(original.phones.size, decoded.phones.size)
        assertEquals("+3212345678", decoded.phones[0].value)
        assertEquals(2, decoded.phones[0].type) // exact Android type preserved
        assertEquals("WhatsApp", decoded.phones[2].label) // custom label preserved
        assertEquals("maria@example.com", decoded.emails.first().value)
        assertEquals("Brussels", decoded.addresses.first().city)
        assertEquals("1990-05-01", decoded.events.first().value)
        assertTrue(decoded.notes.first().contains("Line two"))
        assertTrue(decoded.photo!!.bytes.contentEquals(original.photo!!.bytes))
    }

    @Test
    fun contentHashIsStableAndUidIndependentOfName() {
        val a = sample("aaaaaaaa-0000-0000-0000-000000000000")
        val b = sample("bbbbbbbb-0000-0000-0000-000000000000") // identical name, different uid

        assertEquals(VCardCodec.contentHash(a), VCardCodec.contentHash(a)) // deterministic
        assertNotEquals(VCardCodec.contentHash(a), VCardCodec.contentHash(b)) // uid distinguishes
    }

    @Test
    fun labelsRoundTripSortedAndOrderIndependent() {
        val base = sample("dddddddd-0000-0000-0000-000000000000")
        val labeled = base.copy(labels = listOf("Werk", "Familie, ruim", "Werk", " "))
        val text = VCardCodec.encode(labeled)
        assertTrue(text.contains("CATEGORIES:"))

        val decoded = VCardCodec.decode(text, fallbackUid = "unused")!!
        assertEquals(listOf("Familie, ruim", "Werk"), decoded.labels) // comma inside a label survives
        assertEquals(
            VCardCodec.contentHash(labeled),
            VCardCodec.contentHash(base.copy(labels = listOf("Familie, ruim", "Werk"))),
        )
        assertNotEquals(VCardCodec.contentHash(base), VCardCodec.contentHash(labeled))
    }

    @Test
    fun noLabelsEncodesWithoutCategories() {
        // Unlabeled contacts must encode exactly as before labels existed (no mass re-export).
        assertTrue(!VCardCodec.encode(sample("eeeeeeee-0000-0000-0000-000000000000")).contains("CATEGORIES"))
    }

    @Test
    fun editingContentChangesHash() {
        val base = sample("cccccccc-0000-0000-0000-000000000000")
        val edited = base.copy(jobTitle = "Senior Engineer")
        assertNotEquals(VCardCodec.contentHash(base), VCardCodec.contentHash(edited))
    }
}
