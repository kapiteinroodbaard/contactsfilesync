package org.jw.contactsfilesync.data.vcard

import ezvcard.Ezvcard
import ezvcard.VCard
import ezvcard.VCardVersion
import ezvcard.parameter.ImageType
import ezvcard.property.Address
import ezvcard.property.Anniversary
import ezvcard.property.Birthday
import ezvcard.property.Email
import ezvcard.property.FormattedName
import ezvcard.property.Nickname
import ezvcard.property.Note
import ezvcard.property.Organization
import ezvcard.property.Photo
import ezvcard.property.RawProperty
import ezvcard.property.StructuredName
import ezvcard.property.Telephone
import ezvcard.property.Title
import ezvcard.property.Uid
import ezvcard.property.Url
import ezvcard.util.PartialDate
import org.jw.contactsfilesync.data.model.ContactPhoto
import org.jw.contactsfilesync.data.model.ContactRecord
import org.jw.contactsfilesync.data.model.EventDate
import org.jw.contactsfilesync.data.model.PostalAddress
import org.jw.contactsfilesync.data.model.TypedValue
import java.security.MessageDigest

/**
 * Converts [ContactRecord] ⇄ vCard 4.0 text and derives a stable content hash.
 *
 * The exact Android type integers are preserved in `X-ANDROID-TYPE` / `X-ANDROID-LABEL`
 * parameters so a round trip between two instances of this app is lossless, while a
 * best-effort standard vCard `TYPE` keeps the files readable by other contact apps.
 *
 * Pure Kotlin/Java — no Android framework calls — so it is unit-testable on the JVM.
 */
object VCardCodec {

    private const val P_TYPE = "X-ANDROID-TYPE"
    private const val P_LABEL = "X-ANDROID-LABEL"
    private const val X_EVENT = "X-ANDROID-EVENT"

    // Documented, stable ContactsContract type integers (kept local to avoid an Android dep).
    private const val PHONE_HOME = 1
    private const val PHONE_MOBILE = 2
    private const val PHONE_WORK = 3
    private const val EMAIL_HOME = 1
    private const val EMAIL_WORK = 2
    private const val ADDR_HOME = 1
    private const val ADDR_WORK = 2
    private const val EVENT_ANNIVERSARY = 1
    private const val EVENT_BIRTHDAY = 3

    fun encode(record: ContactRecord): String {
        val v = VCard()
        v.version = VCardVersion.V4_0
        v.uid = Uid(record.uid)

        record.displayName?.takeIf { it.isNotBlank() }?.let { v.formattedName = FormattedName(it) }

        val hasName = listOf(record.given, record.family, record.middle, record.prefix, record.suffix)
            .any { !it.isNullOrBlank() }
        if (hasName) {
            val n = StructuredName()
            n.family = record.family
            n.given = record.given
            record.middle?.takeIf { it.isNotBlank() }?.let { n.additionalNames.add(it) }
            record.prefix?.takeIf { it.isNotBlank() }?.let { n.prefixes.add(it) }
            record.suffix?.takeIf { it.isNotBlank() }?.let { n.suffixes.add(it) }
            v.structuredName = n
        }

        record.nickname?.takeIf { it.isNotBlank() }?.let {
            val nn = Nickname()
            nn.values.add(it)
            v.addNickname(nn)
        }

        if (!record.organization.isNullOrBlank() || !record.department.isNullOrBlank()) {
            val org = Organization()
            org.values.add(record.organization ?: "")
            record.department?.takeIf { it.isNotBlank() }?.let { org.values.add(it) }
            v.organization = org
        }
        record.jobTitle?.takeIf { it.isNotBlank() }?.let { v.addTitle(Title(it)) }

        record.phones.forEach { tv ->
            val tel = Telephone(tv.value)
            standardPhoneType(tv.type)?.let { tel.types.add(it) }
            stampAndroid(tel, tv.type, tv.label)
            v.addTelephoneNumber(tel)
        }
        record.emails.forEach { tv ->
            val email = Email(tv.value)
            standardEmailType(tv.type)?.let { email.types.add(it) }
            stampAndroid(email, tv.type, tv.label)
            v.addEmail(email)
        }
        record.addresses.forEach { a ->
            val adr = Address()
            adr.poBoxes.addNullSafe(a.poBox)
            adr.streetAddresses.addNullSafe(a.street)
            adr.localities.addNullSafe(a.city)
            adr.regions.addNullSafe(a.region)
            adr.postalCodes.addNullSafe(a.postcode)
            adr.countries.addNullSafe(a.country)
            standardAddressType(a.type)?.let { adr.types.add(it) }
            stampAndroid(adr, a.type, a.label)
            v.addAddress(adr)
        }
        record.websites.forEach { tv ->
            val url = Url(tv.value)
            stampAndroid(url, tv.type, tv.label)
            v.addUrl(url)
        }
        record.events.forEach { e ->
            when (e.type) {
                EVENT_BIRTHDAY -> v.birthday = birthdayOf(e.value)
                EVENT_ANNIVERSARY -> v.anniversary = anniversaryOf(e.value)
                else -> {
                    val raw = RawProperty(X_EVENT, e.value)
                    stampAndroid(raw, e.type, e.label)
                    v.addProperty(raw)
                }
            }
        }
        record.notes.forEach { if (it.isNotBlank()) v.addNote(Note(it)) }
        // Sorted so label order never affects the content hash. Omitted when empty, so contacts
        // without labels encode exactly as before.
        normalizeLabels(record.labels).takeIf { it.isNotEmpty() }?.let {
            v.setCategories(*it.toTypedArray())
        }
        record.photo?.let { v.addPhoto(Photo(it.bytes, imageTypeOf(it.mimeType))) }

        // prodId=false keeps output deterministic (no library-version string) → stable hashing.
        // Version comes from v.version (set above); ChainingTextWriter has no version().
        return Ezvcard.write(v).prodId(false).go()
    }

    /** Parse vCard text. [fallbackUid] is used when the file carries no UID. */
    fun decode(text: String, fallbackUid: String): ContactRecord? {
        val v = Ezvcard.parse(text).first() ?: return null
        val uid = v.uid?.value?.takeIf { it.isNotBlank() } ?: fallbackUid

        val n = v.structuredName
        val org = v.organization?.values ?: emptyList()

        val events = buildList {
            v.birthday?.let { add(EventDate(dateText(it.partialDate, it.text), EVENT_BIRTHDAY)) }
            v.anniversary?.let { add(EventDate(dateText(it.partialDate, it.text), EVENT_ANNIVERSARY)) }
            v.getExtendedProperties(X_EVENT).forEach {
                add(EventDate(it.value ?: "", readAndroidType(it, default = 2), readAndroidLabel(it)))
            }
        }

        return ContactRecord(
            uid = uid,
            displayName = v.formattedName?.value,
            prefix = n?.prefixes?.firstOrNull(),
            given = n?.given,
            middle = n?.additionalNames?.firstOrNull(),
            family = n?.family,
            suffix = n?.suffixes?.firstOrNull(),
            nickname = v.nickname?.values?.firstOrNull(),
            organization = org.getOrNull(0)?.takeIf { it.isNotBlank() },
            department = org.getOrNull(1),
            jobTitle = v.titles.firstOrNull()?.value,
            phones = v.telephoneNumbers.map {
                TypedValue(it.text ?: "", readAndroidType(it, PHONE_MOBILE), readAndroidLabel(it))
            }.filter { it.value.isNotBlank() },
            emails = v.emails.map {
                TypedValue(it.value ?: "", readAndroidType(it, EMAIL_HOME), readAndroidLabel(it))
            }.filter { it.value.isNotBlank() },
            addresses = v.addresses.map { adr ->
                PostalAddress(
                    street = adr.streetAddress,
                    poBox = adr.poBox,
                    city = adr.locality,
                    region = adr.region,
                    postcode = adr.postalCode,
                    country = adr.country,
                    type = readAndroidType(adr, ADDR_HOME),
                    label = readAndroidLabel(adr),
                )
            },
            websites = v.urls.map {
                TypedValue(it.value ?: "", readAndroidType(it, 7), readAndroidLabel(it))
            }.filter { it.value.isNotBlank() },
            events = events,
            notes = v.notes.mapNotNull { it.value }.filter { it.isNotBlank() },
            labels = normalizeLabels(v.categoriesList.flatMap { it.values }),
            photo = v.photos.firstOrNull()?.let { p ->
                p.data?.let { ContactPhoto(it, mimeOf(p.contentType)) }
            },
        )
    }

    fun contentHash(record: ContactRecord): String = sha256(encode(record))

    fun sha256(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    /** Labels are matched by exact title: drop blanks and duplicates, sort for determinism. */
    fun normalizeLabels(labels: List<String>): List<String> =
        labels.filter { it.isNotBlank() }.distinct().sorted()

    // ---- helpers ----

    private fun stampAndroid(prop: ezvcard.property.VCardProperty, type: Int, label: String?) {
        prop.setParameter(P_TYPE, type.toString())
        if (!label.isNullOrBlank()) prop.setParameter(P_LABEL, label)
    }

    private fun readAndroidType(prop: ezvcard.property.VCardProperty, default: Int): Int =
        prop.getParameter(P_TYPE)?.toIntOrNull() ?: default

    private fun readAndroidLabel(prop: ezvcard.property.VCardProperty): String? =
        prop.getParameter(P_LABEL)

    private fun MutableList<String>.addNullSafe(value: String?) {
        if (!value.isNullOrBlank()) add(value)
    }

    private fun standardPhoneType(type: Int) = when (type) {
        PHONE_HOME -> ezvcard.parameter.TelephoneType.HOME
        PHONE_MOBILE -> ezvcard.parameter.TelephoneType.CELL
        PHONE_WORK -> ezvcard.parameter.TelephoneType.WORK
        else -> null
    }

    private fun standardEmailType(type: Int) = when (type) {
        EMAIL_HOME -> ezvcard.parameter.EmailType.HOME
        EMAIL_WORK -> ezvcard.parameter.EmailType.WORK
        else -> null
    }

    private fun standardAddressType(type: Int) = when (type) {
        ADDR_HOME -> ezvcard.parameter.AddressType.HOME
        ADDR_WORK -> ezvcard.parameter.AddressType.WORK
        else -> null
    }

    // Store dates as vCard text so Android's exact START_DATE string round-trips unchanged
    // (Android accepts both "yyyy-MM-dd" and "--MM-dd"; PartialDate reformatting could drift).
    private fun birthdayOf(value: String): Birthday = Birthday(value)

    private fun anniversaryOf(value: String): Anniversary = Anniversary(value)

    private fun dateText(partial: PartialDate?, text: String?): String =
        text ?: partial?.toString() ?: ""

    private fun imageTypeOf(mime: String): ImageType = when (mime.lowercase()) {
        "image/png" -> ImageType.PNG
        "image/gif" -> ImageType.GIF
        else -> ImageType.JPEG
    }

    private fun mimeOf(type: ImageType?): String = type?.mediaType ?: "image/jpeg"
}
