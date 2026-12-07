package org.jw.contactsfilesync.data.contacts

import android.content.ContentProviderOperation
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.Event
import android.provider.ContactsContract.CommonDataKinds.GroupMembership
import android.provider.ContactsContract.CommonDataKinds.Nickname
import android.provider.ContactsContract.CommonDataKinds.Note
import android.provider.ContactsContract.CommonDataKinds.Organization
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.Photo
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import android.provider.ContactsContract.CommonDataKinds.StructuredPostal
import android.provider.ContactsContract.CommonDataKinds.Website
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.Groups
import android.provider.ContactsContract.RawContacts
import org.jw.contactsfilesync.data.model.ContactPhoto
import org.jw.contactsfilesync.data.model.ContactRecord
import org.jw.contactsfilesync.data.model.EventDate
import org.jw.contactsfilesync.data.model.PostalAddress
import org.jw.contactsfilesync.data.model.TypedValue
import java.util.UUID

/** Lightweight change-detection row for one aggregate contact. */
data class ContactSummary(
    val contactId: Long,
    val lookupKey: String?,
    val lastUpdated: Long,
)

/** Result of a bulk account deletion. */
data class LocalDeleteResult(
    val rawContactsDeleted: Int,
    val syncedUids: List<String>,
)

/** Device-local account + per-contact account keys, from one RawContacts scan. */
data class AccountScan(
    val deviceType: String?,
    val deviceName: String?,
    val contactAccountKeys: Map<Long, Set<String>>,
)

/** Stable string identity for an account (type,name), safe to persist. */
fun accountKey(type: String?, name: String?): String = "${type ?: ""}${name ?: ""}"

/** One account holding contacts, with its contact count. A null [type] means device-local. */
data class AccountBucket(
    val type: String?,
    val name: String?,
    val count: Int,
) {
    val key: String get() = accountKey(type, name)

    /** Whether this is a cloud account whose deletion also removes contacts from that service. */
    val isCloud: Boolean get() = !type.isNullOrEmpty() &&
        type != ContactsRepository.ACCOUNT_TYPE &&
        type !in setOf("vnd.sec.contact.phone", "com.android.contacts")

    val label: String get() = when {
        type.isNullOrEmpty() -> "Device (local)"
        else -> name ?: type
    }

    val subtitle: String get() = when {
        type.isNullOrEmpty() -> "$count contact(s)"
        else -> "$count contact(s) · $type"
    }
}

/**
 * Reads and writes contacts through ContactsContract.
 *
 * The app's own UID is stored in a custom data row (see [UID_MIME]) on a RawContact so the
 * uid↔contact link survives DB re-aggregation and app reinstall. Contacts imported from
 * files are created under a dedicated local account this app owns.
 */
class ContactsRepository(private val context: Context) {

    private val resolver get() = context.contentResolver

    companion object {
        const val ACCOUNT_TYPE = "org.jw.contactsfilesync"
        const val ACCOUNT_NAME = "Contacts File Sync"
        const val UID_MIME = "vnd.android.cursor.item/vnd.jw.contactsfilesync.uid"

        /** Device-local account types (no sync adapter) — safe to write to. */
        private val LOCAL_ACCOUNT_TYPES = setOf(
            "vnd.sec.contact.phone", // Samsung device account
            "com.android.contacts", // AOSP local
        )

        /** Messaging/social apps that add action rows; avoid hosting our marker here. */
        private val APP_ACCOUNT_TYPES = setOf(
            "org.thoughtcrime.securesms", // Signal
            "com.whatsapp", // WhatsApp
            "com.whatsapp.w4b", // WhatsApp Business
            "org.telegram.messenger", // Telegram
            "org.telegram.messenger.beta",
            "com.viber.voip", // Viber
            "com.google.android.apps.tachyon", // Google Meet/Duo
            "com.facebook.messenger",
            "com.facebook.katana",
            "com.instagram.android",
            "com.skype.raider",
            "com.microsoft.teams",
        )

        private val MANAGED_MIMES = arrayOf(
            StructuredName.CONTENT_ITEM_TYPE,
            Nickname.CONTENT_ITEM_TYPE,
            Phone.CONTENT_ITEM_TYPE,
            Email.CONTENT_ITEM_TYPE,
            StructuredPostal.CONTENT_ITEM_TYPE,
            Organization.CONTENT_ITEM_TYPE,
            Website.CONTENT_ITEM_TYPE,
            Event.CONTENT_ITEM_TYPE,
            Note.CONTENT_ITEM_TYPE,
            Photo.CONTENT_ITEM_TYPE,
        )
    }

    // ---- change detection ----

    fun listSummaries(): List<ContactSummary> {
        val projection = arrayOf(
            ContactsContract.Contacts._ID,
            ContactsContract.Contacts.LOOKUP_KEY,
            ContactsContract.Contacts.CONTACT_LAST_UPDATED_TIMESTAMP,
        )
        val out = ArrayList<ContactSummary>()
        resolver.query(ContactsContract.Contacts.CONTENT_URI, projection, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                out += ContactSummary(
                    contactId = c.getLong(0),
                    lookupKey = c.getString(1),
                    lastUpdated = if (c.isNull(2)) 0 else c.getLong(2),
                )
            }
        }
        return out
    }

    /** All uid↔contactId links currently on the device, read in one query. */
    fun allUidMarkers(): Map<String, Long> {
        val out = HashMap<String, Long>()
        resolver.query(
            Data.CONTENT_URI,
            arrayOf(Data.DATA1, Data.CONTACT_ID),
            "${Data.MIMETYPE} = ?",
            arrayOf(UID_MIME),
            null,
        )?.use { c ->
            while (c.moveToNext()) {
                val uid = c.getString(0) ?: continue
                out[uid] = c.getLong(1)
            }
        }
        return out
    }

    fun getLastUpdatedForContact(contactId: Long): Long {
        resolver.query(
            ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, contactId),
            arrayOf(ContactsContract.Contacts.CONTACT_LAST_UPDATED_TIMESTAMP),
            null, null, null,
        )?.use { if (it.moveToFirst() && !it.isNull(0)) return it.getLong(0) }
        return 0
    }

    fun getUidForContact(contactId: Long): String? {
        resolver.query(
            Data.CONTENT_URI,
            arrayOf(Data.DATA1),
            "${Data.CONTACT_ID} = ? AND ${Data.MIMETYPE} = ?",
            arrayOf(contactId.toString(), UID_MIME),
            null,
        )?.use { if (it.moveToFirst()) return it.getString(0) }
        return null
    }

    /** Ensure the contact carries a UID marker; returns the uid (generating one if needed). */
    fun ensureUid(contactId: Long): String? {
        getUidForContact(contactId)?.let { return it }
        val rawContactId = pickMarkerRawContactId(contactId) ?: return null
        val uid = UUID.randomUUID().toString()
        val values = ContentValues().apply {
            put(Data.RAW_CONTACT_ID, rawContactId)
            put(Data.MIMETYPE, UID_MIME)
            put(Data.DATA1, uid)
        }
        return if (resolver.insert(Data.CONTENT_URI, values) != null) uid else null
    }

    /** Remove one UID marker data row (used when consolidating merged contacts). */
    fun removeUidMarker(uid: String): Boolean =
        resolver.delete(
            Data.CONTENT_URI,
            "${Data.MIMETYPE} = ? AND ${Data.DATA1} = ?",
            arrayOf(UID_MIME, uid),
        ) > 0

    // ---- read ----

    /**
     * Read one aggregate contact. [labelTitles] maps the sync account's label group ids to their
     * titles (see [labelGroups]); memberships in any other group (system groups, other accounts'
     * labels) are ignored.
     */
    fun readContact(
        contactId: Long,
        uid: String,
        includePhoto: Boolean,
        labelTitles: Map<Long, String> = emptyMap(),
    ): ContactRecord? {
        var displayName: String? = null
        var given: String? = null
        var family: String? = null
        var middle: String? = null
        var prefix: String? = null
        var suffix: String? = null
        var phoneticGiven: String? = null
        var phoneticMiddle: String? = null
        var phoneticFamily: String? = null
        var nickname: String? = null
        var organization: String? = null
        var department: String? = null
        var jobTitle: String? = null
        val phones = ArrayList<TypedValue>()
        val emails = ArrayList<TypedValue>()
        val addresses = ArrayList<PostalAddress>()
        val websites = ArrayList<TypedValue>()
        val events = ArrayList<EventDate>()
        val notes = ArrayList<String>()
        val labels = ArrayList<String>()

        val cursor = resolver.query(
            Data.CONTENT_URI,
            null,
            "${Data.CONTACT_ID} = ?",
            arrayOf(contactId.toString()),
            null,
        ) ?: return null

        cursor.use { c ->
            val mimeIdx = c.getColumnIndexOrThrow(Data.MIMETYPE)
            fun str(col: String): String? = c.getColumnIndex(col).let { if (it < 0 || c.isNull(it)) null else c.getString(it) }
            fun int(col: String): Int = c.getColumnIndex(col).let { if (it < 0 || c.isNull(it)) 0 else c.getInt(it) }
            while (c.moveToNext()) {
                when (c.getString(mimeIdx)) {
                    StructuredName.CONTENT_ITEM_TYPE -> {
                        displayName = str(StructuredName.DISPLAY_NAME)
                        given = str(StructuredName.GIVEN_NAME)
                        family = str(StructuredName.FAMILY_NAME)
                        middle = str(StructuredName.MIDDLE_NAME)
                        prefix = str(StructuredName.PREFIX)
                        suffix = str(StructuredName.SUFFIX)
                        phoneticGiven = str(StructuredName.PHONETIC_GIVEN_NAME)
                        phoneticMiddle = str(StructuredName.PHONETIC_MIDDLE_NAME)
                        phoneticFamily = str(StructuredName.PHONETIC_FAMILY_NAME)
                    }
                    Nickname.CONTENT_ITEM_TYPE -> nickname = str(Nickname.NAME)
                    Phone.CONTENT_ITEM_TYPE -> str(Phone.NUMBER)?.let {
                        phones += TypedValue(it, int(Phone.TYPE), str(Phone.LABEL))
                    }
                    Email.CONTENT_ITEM_TYPE -> str(Email.ADDRESS)?.let {
                        emails += TypedValue(it, int(Email.TYPE), str(Email.LABEL))
                    }
                    StructuredPostal.CONTENT_ITEM_TYPE -> addresses += PostalAddress(
                        formatted = str(StructuredPostal.FORMATTED_ADDRESS),
                        street = str(StructuredPostal.STREET),
                        poBox = str(StructuredPostal.POBOX),
                        neighborhood = str(StructuredPostal.NEIGHBORHOOD),
                        city = str(StructuredPostal.CITY),
                        region = str(StructuredPostal.REGION),
                        postcode = str(StructuredPostal.POSTCODE),
                        country = str(StructuredPostal.COUNTRY),
                        type = int(StructuredPostal.TYPE),
                        label = str(StructuredPostal.LABEL),
                    )
                    Organization.CONTENT_ITEM_TYPE -> {
                        organization = str(Organization.COMPANY)
                        department = str(Organization.DEPARTMENT)
                        jobTitle = str(Organization.TITLE)
                    }
                    Website.CONTENT_ITEM_TYPE -> str(Website.URL)?.let {
                        websites += TypedValue(it, int(Website.TYPE), str(Website.LABEL))
                    }
                    Event.CONTENT_ITEM_TYPE -> str(Event.START_DATE)?.let {
                        events += EventDate(it, int(Event.TYPE), str(Event.LABEL))
                    }
                    Note.CONTENT_ITEM_TYPE -> str(Note.NOTE)?.let { if (it.isNotBlank()) notes += it }
                    GroupMembership.CONTENT_ITEM_TYPE -> str(GroupMembership.GROUP_ROW_ID)
                        ?.toLongOrNull()?.let { labelTitles[it] }?.let { labels += it }
                }
            }
        }

        val photo = if (includePhoto) readPhoto(contactId) else null

        return ContactRecord(
            uid = uid,
            displayName = displayName,
            prefix = prefix,
            given = given,
            middle = middle,
            family = family,
            suffix = suffix,
            phoneticGiven = phoneticGiven,
            phoneticMiddle = phoneticMiddle,
            phoneticFamily = phoneticFamily,
            nickname = nickname,
            organization = organization,
            department = department,
            jobTitle = jobTitle,
            phones = phones,
            emails = emails,
            addresses = addresses,
            websites = websites,
            events = events,
            notes = notes,
            labels = labels,
            photo = photo,
        )
    }

    private fun readPhoto(contactId: Long): ContactPhoto? {
        val contactUri = ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, contactId)
        return runCatching {
            ContactsContract.Contacts.openContactPhotoInputStream(resolver, contactUri, true)
                ?.use { ContactPhoto(it.readBytes(), "image/jpeg") }
        }.getOrNull()?.takeIf { it.bytes.isNotEmpty() }
    }

    // ---- write ----

    /**
     * Create or fully rewrite the contact identified by [record].uid. New contacts are created
     * under the ([accountType], [accountName]) account. Returns its contactId.
     */
    fun upsert(record: ContactRecord, includePhoto: Boolean, accountType: String?, accountName: String?): Long? {
        val existingRawId = rawContactIdForUid(record.uid)
        val ops = ArrayList<ContentProviderOperation>()

        // Memberships must point at groups of the raw contact's own account. Missing labels are
        // created up front (outside the batch) since the data rows need their group ids.
        val (groupType, groupName) = existingRawId?.let { rawContactAccount(it) } ?: (accountType to accountName)
        val accountGroups = labelGroups(groupType, groupName)
        val labelGroupIds = resolveLabelGroups(record.labels, accountGroups, groupType, groupName)

        val rawRef: Int
        if (existingRawId != null) {
            rawRef = -1
            // Wipe managed data on the marked raw contact, then re-insert from the record.
            ops += ContentProviderOperation.newDelete(Data.CONTENT_URI)
                .withSelection(
                    "${Data.RAW_CONTACT_ID} = ? AND ${Data.MIMETYPE} IN (${MANAGED_MIMES.joinToString(",") { "?" }})",
                    (listOf(existingRawId.toString()) + MANAGED_MIMES).toTypedArray(),
                )
                .build()
            // Also drop memberships of this account's labels; system groups are left alone.
            if (accountGroups.isNotEmpty()) {
                ops += ContentProviderOperation.newDelete(Data.CONTENT_URI)
                    .withSelection(
                        "${Data.RAW_CONTACT_ID} = ? AND ${Data.MIMETYPE} = ? AND " +
                            "${GroupMembership.GROUP_ROW_ID} IN (${accountGroups.keys.joinToString(",")})",
                        arrayOf(existingRawId.toString(), GroupMembership.CONTENT_ITEM_TYPE),
                    )
                    .build()
            }
            buildDataOps(ops, record, includePhoto, labelGroupIds) { op -> op.withValue(Data.RAW_CONTACT_ID, existingRawId) }
        } else {
            rawRef = 0
            ops += ContentProviderOperation.newInsert(RawContacts.CONTENT_URI)
                .withValue(RawContacts.ACCOUNT_TYPE, accountType)
                .withValue(RawContacts.ACCOUNT_NAME, accountName)
                .build()
            ops += ContentProviderOperation.newInsert(Data.CONTENT_URI)
                .withValueBackReference(Data.RAW_CONTACT_ID, rawRef)
                .withValue(Data.MIMETYPE, UID_MIME)
                .withValue(Data.DATA1, record.uid)
                .build()
            buildDataOps(ops, record, includePhoto, labelGroupIds) { op -> op.withValueBackReference(Data.RAW_CONTACT_ID, rawRef) }
        }

        val results = runCatching { resolver.applyBatch(ContactsContract.AUTHORITY, ops) }.getOrNull()
            ?: return null

        val rawContactId = existingRawId ?: results.firstOrNull()?.uri?.let { ContentUris.parseId(it) }
        ?: return null
        return contactIdForRawContact(rawContactId)
    }

    fun deleteByUid(uid: String): Boolean {
        val rawId = rawContactIdForUid(uid) ?: return false
        val uri = ContentUris.withAppendedId(RawContacts.CONTENT_URI, rawId)
        return resolver.delete(uri, null, null) > 0
    }

    /**
     * The on-device local account to place imported contacts in — matches where the OS puts
     * restored contacts (e.g. "DEVICE" / com.android.contacts). Picks the local account holding
     * the most contacts; falls back to the classic null local account if none exists yet.
     */
    fun deviceAccount(): Pair<String?, String?> {
        val counts = HashMap<Pair<String?, String?>, Int>()
        resolver.query(
            RawContacts.CONTENT_URI,
            arrayOf(RawContacts.ACCOUNT_TYPE, RawContacts.ACCOUNT_NAME),
            "${RawContacts.DELETED} = 0",
            null,
            null,
        )?.use { c ->
            while (c.moveToNext()) {
                val type = if (c.isNull(0)) null else c.getString(0)
                val name = if (c.isNull(1)) null else c.getString(1)
                val isLocal = type.isNullOrEmpty() || type in LOCAL_ACCOUNT_TYPES
                if (isLocal) {
                    val key = type to name
                    counts[key] = (counts[key] ?: 0) + 1
                }
            }
        }
        return counts.maxByOrNull { it.value }?.key ?: (null to null)
    }

    /**
     * One `RawContacts` pass that returns both the device-local account (see [deviceAccount])
     * and each contact's set of account keys — so the sync engine scans the table once instead
     * of twice per cycle.
     */
    fun scanAccounts(): AccountScan {
        val keysByContact = HashMap<Long, MutableSet<String>>()
        val localCounts = HashMap<Pair<String?, String?>, Int>()
        resolver.query(
            RawContacts.CONTENT_URI,
            arrayOf(RawContacts.CONTACT_ID, RawContacts.ACCOUNT_TYPE, RawContacts.ACCOUNT_NAME),
            "${RawContacts.DELETED} = 0",
            null,
            null,
        )?.use { c ->
            while (c.moveToNext()) {
                val type = if (c.isNull(1)) null else c.getString(1)
                val name = if (c.isNull(2)) null else c.getString(2)
                if (!c.isNull(0)) {
                    keysByContact.getOrPut(c.getLong(0)) { HashSet() }.add(accountKey(type, name))
                }
                if (type.isNullOrEmpty() || type in LOCAL_ACCOUNT_TYPES) {
                    val key = type to name
                    localCounts[key] = (localCounts[key] ?: 0) + 1
                }
            }
        }
        val device = localCounts.maxByOrNull { it.value }?.key ?: (null to null)
        return AccountScan(device.first, device.second, keysByContact)
    }

    /** Every account that currently holds contacts, with a contact count. `null` type = device-local. */
    fun listAccounts(): List<AccountBucket> {
        val counts = LinkedHashMap<Pair<String?, String?>, Int>()
        resolver.query(
            RawContacts.CONTENT_URI,
            arrayOf(RawContacts.ACCOUNT_TYPE, RawContacts.ACCOUNT_NAME),
            "${RawContacts.DELETED} = 0",
            null,
            null,
        )?.use { c ->
            while (c.moveToNext()) {
                val type = if (c.isNull(0)) null else c.getString(0)
                val name = if (c.isNull(1)) null else c.getString(1)
                val key = type to name
                counts[key] = (counts[key] ?: 0) + 1
            }
        }
        return counts.map { (k, v) -> AccountBucket(k.first, k.second, v) }
            .sortedByDescending { it.count }
    }

    /**
     * Delete every raw contact belonging to one account. Returns how many were removed plus the
     * UIDs of any that were tracked, so the caller can also remove their files.
     */
    fun deleteAccount(type: String?, name: String?): LocalDeleteResult {
        val (accSel, accArgs) = accountSelection(type, name)

        // UIDs of our markers on those raw contacts (Data exposes the raw contact's account).
        val uids = ArrayList<String>()
        resolver.query(
            Data.CONTENT_URI,
            arrayOf(Data.DATA1),
            "${Data.MIMETYPE} = ? AND $accSel",
            arrayOf(UID_MIME, *accArgs),
            null,
        )?.use { while (it.moveToNext()) it.getString(0)?.let { u -> uids += u } }

        val deleted = resolver.delete(RawContacts.CONTENT_URI, accSel, accArgs)
        return LocalDeleteResult(deleted, uids)
    }

    /** Build a `account_type <cmp> ? AND account_name <cmp> ?` selection that handles nulls. */
    private fun accountSelection(type: String?, name: String?): Pair<String, Array<String>> {
        val args = ArrayList<String>()
        val sb = StringBuilder()
        if (type == null) sb.append("${RawContacts.ACCOUNT_TYPE} IS NULL")
        else { sb.append("${RawContacts.ACCOUNT_TYPE} = ?"); args += type }
        sb.append(" AND ")
        if (name == null) sb.append("${RawContacts.ACCOUNT_NAME} IS NULL")
        else { sb.append("${RawContacts.ACCOUNT_NAME} = ?"); args += name }
        return sb.toString() to args.toTypedArray()
    }

    fun contactIdForUid(uid: String): Long? {
        val rawId = rawContactIdForUid(uid) ?: return null
        return contactIdForRawContact(rawId)
    }

    // ---- labels ----

    /**
     * The live labels of one account: group id → title. Excludes deleted groups (a local account
     * has no sync adapter, so deleted groups linger as `deleted=1` tombstones) and system groups
     * ("My Contacts", "Starred in Android", …).
     */
    fun labelGroups(type: String?, name: String?): Map<Long, String> {
        val (accSel, accArgs) = accountSelection(type, name)
        val out = HashMap<Long, String>()
        resolver.query(
            Groups.CONTENT_URI,
            arrayOf(Groups._ID, Groups.TITLE),
            "${Groups.DELETED} = 0 AND ${Groups.SYSTEM_ID} IS NULL AND $accSel",
            accArgs,
            null,
        )?.use { c ->
            while (c.moveToNext()) {
                if (!c.isNull(1)) out[c.getLong(0)] = c.getString(1)
            }
        }
        return out
    }

    /**
     * Order-independent fingerprint of every non-system group (including tombstones). Renaming or
     * deleting a label doesn't touch its members' CONTACT_LAST_UPDATED_TIMESTAMP, so the sync
     * engine uses this to notice such changes and re-read contacts.
     */
    fun labelFingerprint(): String {
        var count = 0
        var sum = 0L
        resolver.query(
            Groups.CONTENT_URI,
            arrayOf(Groups._ID, Groups.TITLE, Groups.DELETED, Groups.ACCOUNT_TYPE, Groups.ACCOUNT_NAME),
            "${Groups.SYSTEM_ID} IS NULL",
            null,
            null,
        )?.use { c ->
            while (c.moveToNext()) {
                count++
                val row = "${c.getLong(0)}|${c.getString(1)}|${c.getInt(2)}|${c.getString(3)}|${c.getString(4)}"
                sum += row.hashCode().toLong()
            }
        }
        return "$count|$sum"
    }

    /**
     * Map label titles to group ids in the given account, creating missing groups. Duplicate
     * titles (the provider allows them) resolve to the lowest id so every device picks the same.
     */
    private fun resolveLabelGroups(
        labels: List<String>,
        existing: Map<Long, String>,
        type: String?,
        name: String?,
    ): List<Long> {
        if (labels.isEmpty()) return emptyList()
        val idByTitle = existing.entries.groupBy({ it.value }, { it.key }).mapValues { it.value.min() }
        return labels.distinct().mapNotNull { title ->
            idByTitle[title] ?: resolver.insert(
                Groups.CONTENT_URI,
                ContentValues().apply {
                    put(Groups.TITLE, title)
                    put(Groups.ACCOUNT_TYPE, type)
                    put(Groups.ACCOUNT_NAME, name)
                },
            )?.let { ContentUris.parseId(it) }
        }
    }

    private fun rawContactAccount(rawContactId: Long): Pair<String?, String?>? {
        resolver.query(
            ContentUris.withAppendedId(RawContacts.CONTENT_URI, rawContactId),
            arrayOf(RawContacts.ACCOUNT_TYPE, RawContacts.ACCOUNT_NAME),
            null, null, null,
        )?.use {
            if (it.moveToFirst()) {
                return (if (it.isNull(0)) null else it.getString(0)) to (if (it.isNull(1)) null else it.getString(1))
            }
        }
        return null
    }

    // ---- op builders ----

    private fun buildDataOps(
        ops: MutableList<ContentProviderOperation>,
        record: ContactRecord,
        includePhoto: Boolean,
        labelGroupIds: List<Long>,
        bindRaw: (ContentProviderOperation.Builder) -> ContentProviderOperation.Builder,
    ) {
        fun insert(mime: String, block: ContentProviderOperation.Builder.() -> Unit) {
            val b = ContentProviderOperation.newInsert(Data.CONTENT_URI)
            bindRaw(b).withValue(Data.MIMETYPE, mime)
            b.block()
            ops += b.build()
        }

        val hasName = listOf(record.given, record.family, record.middle, record.prefix, record.suffix,
            record.displayName).any { !it.isNullOrBlank() }
        if (hasName) insert(StructuredName.CONTENT_ITEM_TYPE) {
            withValue(StructuredName.DISPLAY_NAME, record.displayName)
            withValue(StructuredName.GIVEN_NAME, record.given)
            withValue(StructuredName.FAMILY_NAME, record.family)
            withValue(StructuredName.MIDDLE_NAME, record.middle)
            withValue(StructuredName.PREFIX, record.prefix)
            withValue(StructuredName.SUFFIX, record.suffix)
            withValue(StructuredName.PHONETIC_GIVEN_NAME, record.phoneticGiven)
            withValue(StructuredName.PHONETIC_MIDDLE_NAME, record.phoneticMiddle)
            withValue(StructuredName.PHONETIC_FAMILY_NAME, record.phoneticFamily)
        }
        record.nickname?.takeIf { it.isNotBlank() }?.let { nn ->
            insert(Nickname.CONTENT_ITEM_TYPE) { withValue(Nickname.NAME, nn) }
        }
        record.phones.forEach { p ->
            insert(Phone.CONTENT_ITEM_TYPE) {
                withValue(Phone.NUMBER, p.value)
                withValue(Phone.TYPE, p.type)
                if (p.label != null) withValue(Phone.LABEL, p.label)
            }
        }
        record.emails.forEach { e ->
            insert(Email.CONTENT_ITEM_TYPE) {
                withValue(Email.ADDRESS, e.value)
                withValue(Email.TYPE, e.type)
                if (e.label != null) withValue(Email.LABEL, e.label)
            }
        }
        record.addresses.forEach { a ->
            insert(StructuredPostal.CONTENT_ITEM_TYPE) {
                withValue(StructuredPostal.FORMATTED_ADDRESS, a.formatted)
                withValue(StructuredPostal.STREET, a.street)
                withValue(StructuredPostal.POBOX, a.poBox)
                withValue(StructuredPostal.NEIGHBORHOOD, a.neighborhood)
                withValue(StructuredPostal.CITY, a.city)
                withValue(StructuredPostal.REGION, a.region)
                withValue(StructuredPostal.POSTCODE, a.postcode)
                withValue(StructuredPostal.COUNTRY, a.country)
                withValue(StructuredPostal.TYPE, a.type)
                if (a.label != null) withValue(StructuredPostal.LABEL, a.label)
            }
        }
        if (!record.organization.isNullOrBlank() || !record.department.isNullOrBlank() ||
            !record.jobTitle.isNullOrBlank()
        ) {
            insert(Organization.CONTENT_ITEM_TYPE) {
                withValue(Organization.COMPANY, record.organization)
                withValue(Organization.DEPARTMENT, record.department)
                withValue(Organization.TITLE, record.jobTitle)
            }
        }
        record.websites.forEach { w ->
            insert(Website.CONTENT_ITEM_TYPE) {
                withValue(Website.URL, w.value)
                withValue(Website.TYPE, w.type)
                if (w.label != null) withValue(Website.LABEL, w.label)
            }
        }
        record.events.forEach { ev ->
            insert(Event.CONTENT_ITEM_TYPE) {
                withValue(Event.START_DATE, ev.value)
                withValue(Event.TYPE, ev.type)
                if (ev.label != null) withValue(Event.LABEL, ev.label)
            }
        }
        record.notes.forEach { note ->
            insert(Note.CONTENT_ITEM_TYPE) { withValue(Note.NOTE, note) }
        }
        if (includePhoto) record.photo?.let { photo ->
            insert(Photo.CONTENT_ITEM_TYPE) { withValue(Photo.PHOTO, photo.bytes) }
        }
        labelGroupIds.forEach { groupId ->
            insert(GroupMembership.CONTENT_ITEM_TYPE) { withValue(GroupMembership.GROUP_ROW_ID, groupId) }
        }
    }

    // ---- lookups ----

    /**
     * Choose which RawContact of an aggregate should carry our UID marker. We prefer a raw
     * contact in a writable, well-behaved account so the marker survives and so import-updates
     * don't rewrite fields on a raw contact owned by another app's sync adapter (Signal,
     * WhatsApp, …). Preference: our account > device-local > Google > generic > messaging apps.
     */
    private fun pickMarkerRawContactId(contactId: Long): Long? {
        var bestId: Long? = null
        var bestScore = Int.MIN_VALUE
        resolver.query(
            RawContacts.CONTENT_URI,
            arrayOf(RawContacts._ID, RawContacts.ACCOUNT_TYPE),
            "${RawContacts.CONTACT_ID} = ?",
            arrayOf(contactId.toString()),
            null,
        )?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val score = accountScore(if (c.isNull(1)) null else c.getString(1))
                if (score > bestScore) {
                    bestScore = score
                    bestId = id
                } else if (score == bestScore) {
                    val current = bestId
                    if (current != null && id < current) bestId = id // deterministic tie-break
                }
            }
        }
        return bestId
    }

    private fun accountScore(type: String?): Int = when {
        type == ACCOUNT_TYPE -> 5 // our own local account — fully controlled
        type.isNullOrEmpty() -> 4 // device-local: no sync adapter to strip/revert
        type in LOCAL_ACCOUNT_TYPES -> 4
        type == "com.google" -> 3 // well-behaved, preserves & syncs custom rows
        type in APP_ACCOUNT_TYPES -> 0 // messaging/social apps: avoid
        else -> 2 // unknown general account (Exchange, carrier, …)
    }

    private fun rawContactIdForUid(uid: String): Long? {
        resolver.query(
            Data.CONTENT_URI,
            arrayOf(Data.RAW_CONTACT_ID),
            "${Data.MIMETYPE} = ? AND ${Data.DATA1} = ?",
            arrayOf(UID_MIME, uid),
            null,
        )?.use { if (it.moveToFirst()) return it.getLong(0) }
        return null
    }

    private fun contactIdForRawContact(rawContactId: Long): Long? {
        resolver.query(
            ContentUris.withAppendedId(RawContacts.CONTENT_URI, rawContactId),
            arrayOf(RawContacts.CONTACT_ID),
            null, null, null,
        )?.use { if (it.moveToFirst()) return it.getLong(0) }
        return null
    }
}
