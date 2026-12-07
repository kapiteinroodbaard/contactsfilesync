package org.jw.contactsfilesync.data.model

/**
 * A device-independent representation of a single (aggregate) contact.
 *
 * This is the pivot between [org.jw.contactsfilesync.data.contacts.ContactsRepository]
 * (ContactsContract) and [org.jw.contactsfilesync.data.vcard.VCardCodec] (vCard 4.0 file).
 * Identity is the [uid] only — never the display name — so contacts with identical or
 * similar names are handled correctly.
 */
data class ContactRecord(
    val uid: String,
    val displayName: String?,
    val prefix: String? = null,
    val given: String? = null,
    val middle: String? = null,
    val family: String? = null,
    val suffix: String? = null,
    val phoneticGiven: String? = null,
    val phoneticMiddle: String? = null,
    val phoneticFamily: String? = null,
    val nickname: String? = null,
    val organization: String? = null,
    val department: String? = null,
    val jobTitle: String? = null,
    val phones: List<TypedValue> = emptyList(),
    val emails: List<TypedValue> = emptyList(),
    val addresses: List<PostalAddress> = emptyList(),
    val websites: List<TypedValue> = emptyList(),
    val events: List<EventDate> = emptyList(),
    val notes: List<String> = emptyList(),
    /** Contact labels (ContactsContract groups), identified across devices by title. */
    val labels: List<String> = emptyList(),
    val photo: ContactPhoto? = null,
)

/** A value that carries an Android ContactsContract type + optional custom label. */
data class TypedValue(
    val value: String,
    val type: Int,
    val label: String? = null,
)

data class PostalAddress(
    val formatted: String? = null,
    val street: String? = null,
    val poBox: String? = null,
    val neighborhood: String? = null,
    val city: String? = null,
    val region: String? = null,
    val postcode: String? = null,
    val country: String? = null,
    val type: Int = 1, // StructuredPostal.TYPE_HOME
    val label: String? = null,
)

data class EventDate(
    val value: String,
    val type: Int = 3, // Event.TYPE_BIRTHDAY
    val label: String? = null,
)

data class ContactPhoto(
    val bytes: ByteArray,
    val mimeType: String = "image/jpeg",
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ContactPhoto) return false
        return mimeType == other.mimeType && bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int = 31 * bytes.contentHashCode() + mimeType.hashCode()
}
