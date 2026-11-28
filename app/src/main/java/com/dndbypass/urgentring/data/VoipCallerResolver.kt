package com.dndbypass.urgentring.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import com.dndbypass.urgentring.screening.RuleFlags
import com.dndbypass.urgentring.screening.VoipCandidates
import com.dndbypass.urgentring.screening.WhatsAppCallLogic

/** Everything a WhatsApp call notification says about who is calling. */
data class VoipCallerHints(
    val title: String?,
    val personUris: List<String>,
    val personKeys: List<String>,
    val shortcutId: String?
)

/**
 * Who a WhatsApp caller is, for rule matching. [ruleNumberKey] is the normalized number whose
 * caller rule applies (null: only "All callers" can match); [countKey] is the "wa:" key the call
 * is counted under, null when the caller has neither a number nor a name. [displayName] is what
 * the alert screen shows.
 */
data class VoipCaller(val ruleNumberKey: String?, val countKey: String?, val displayName: String?)

/**
 * Turns a WhatsApp call notification's caller (a display name, sometimes a person URI or the
 * caller's WhatsApp id) into the normalized phone-number keys caller rules use. Everything is
 * read on the phone, from the notification and the system contacts; nothing is stored here.
 *
 * Order, most exact first: the WhatsApp id (it *is* the account's number), a tel: or contacts
 * URI on the call's Person, a title that is itself a number (an unsaved caller), and finally
 * the contacts that carry the title as their name — only if exactly one contact has that name,
 * and never for a "~" push name (the caller's own profile name, not the user's phone book).
 * Contact lookups need READ_CONTACTS; without it only the first three can resolve.
 */
class VoipCallerResolver(private val context: Context, private val ruleDao: CallerRuleDao) {

    suspend fun resolve(hints: VoipCallerHints): VoipCaller {
        val name = WhatsAppCallLogic.cleanName(hints.title)
        val isPushName = WhatsAppCallLogic.isPushName(hints.title)
        val candidates = candidateNumbers(hints, name)
        val rules = candidates.distinct().mapNotNull { key ->
            ruleDao.findByKey(key)?.let { key to RuleFlags(it.enabled, it.neverOverride) }
        }.toMap()
        val chosen = WhatsAppCallLogic.chooseRuleKey(candidates, rules)
        // An unsaved caller's title is their number; don't show it twice on the alert screen.
        // A "~" push name keeps its "~" so a caller-chosen "Mom" never passes for the saved contact.
        val displayName = name?.takeUnless { WhatsAppCallLogic.looksLikePhoneNumber(it) }
            ?.let { if (isPushName) "~$it" else it }
        return VoipCaller(
            ruleNumberKey = chosen,
            countKey = WhatsAppCallLogic.countKey(chosen, name, isPushName),
            displayName = displayName
        )
    }

    /**
     * Every number the caller resolves to, split into exact numbers and contact-name matches,
     * for matching a missed WhatsApp call to a family number
     * (WhatsAppMissedCallLogic.pickFamilyNumber). Same sources and rules as [resolve]: a name is
     * looked up only when nothing exact resolved, never for a "~" push name, and needs
     * READ_CONTACTS. Reads the contacts provider: call off the main thread.
     */
    fun resolveCandidates(hints: VoipCallerHints): VoipCandidates {
        val name = WhatsAppCallLogic.cleanName(hints.title)
        val exact = exactNumbers(hints)
        var nameNumbers = emptyList<String>()
        var unambiguous = false
        if (name != null && WhatsAppCallLogic.mayMatchContactByName(hints.title, exact.isNotEmpty()) &&
            hasContactsPermission()
        ) {
            val rows = runCatching {
                queryNumbers("${ContactsContract.Data.DISPLAY_NAME_PRIMARY} = ?", arrayOf(name))
            }.getOrDefault(emptyList())
            unambiguous = WhatsAppCallLogic.isUnambiguous(rows.map { it.first })
            nameNumbers = rows.map { it.second }.distinct()
        }
        return VoipCandidates(
            exactNumbers = exact,
            nameNumbers = nameNumbers,
            nameUnambiguous = unambiguous,
            isPushName = WhatsAppCallLogic.isPushName(hints.title)
        )
    }

    private fun candidateNumbers(hints: VoipCallerHints, name: String?): List<String> {
        val out = exactNumbers(hints).toMutableList()
        // Never for a "~" push name: the caller picked it, so a stranger calling as "~Mom" must
        // not get the saved contact Mom's rule (or be silenced by another contact's exclusion).
        if (name != null && WhatsAppCallLogic.mayMatchContactByName(hints.title, out.isNotEmpty()) &&
            hasContactsPermission()
        ) {
            out += numbersForContactName(name)
        }
        return out.distinct()
    }

    // The WhatsApp id, a tel: or contacts URI on the call's Person, and a title that is a number.
    private fun exactNumbers(hints: VoipCallerHints): List<String> {
        val out = mutableListOf<String>()
        (hints.personKeys + listOfNotNull(hints.shortcutId)).forEach { id ->
            WhatsAppCallLogic.numberFromJid(id)?.let { PhoneNumberNormalizer.normalize(it) }?.let(out::add)
        }
        hints.personUris.forEach { raw ->
            val uri = runCatching { Uri.parse(raw) }.getOrNull() ?: return@forEach
            when (uri.scheme) {
                "tel" -> PhoneNumberNormalizer.normalize(uri.schemeSpecificPart)?.let(out::add)
                "content" -> if (hasContactsPermission()) out += numbersForContactUri(uri)
            }
        }
        if (WhatsAppCallLogic.looksLikePhoneNumber(hints.title)) {
            PhoneNumberNormalizer.normalize(hints.title)?.let(out::add)
        }
        return out.distinct()
    }

    private fun hasContactsPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    // A Person URI from the contacts provider (a lookup or contact URI) -> that contact's numbers.
    private fun numbersForContactUri(uri: Uri): List<String> = runCatching {
        if (uri.authority != ContactsContract.AUTHORITY) return emptyList()
        val contactUri = ContactsContract.Contacts.lookupContact(context.contentResolver, uri) ?: uri
        val contactId = context.contentResolver.query(
            contactUri, arrayOf(ContactsContract.Contacts._ID), null, null, null
        )?.use { if (it.moveToFirst()) it.getLong(0) else null } ?: return emptyList()
        queryNumbers("${ContactsContract.Data.CONTACT_ID} = ?", arrayOf(contactId.toString()))
            .map { it.second }
    }.getOrDefault(emptyList())

    // Contacts whose display name equals the WhatsApp title (WhatsApp shows the phone-book name
    // for saved contacts). Ignored when more than one contact shares the name.
    private fun numbersForContactName(name: String): List<String> = runCatching {
        val rows = queryNumbers("${ContactsContract.Data.DISPLAY_NAME_PRIMARY} = ?", arrayOf(name))
        if (!WhatsAppCallLogic.isUnambiguous(rows.map { it.first })) emptyList() else rows.map { it.second }
    }.getOrDefault(emptyList())

    /**
     * (contact id, normalized number) rows matching [selection], WhatsApp's own synced rows (whose
     * data is the account's WhatsApp id, i.e. exactly the number that is calling) first, then
     * mobile numbers, then the rest.
     */
    private fun queryNumbers(selection: String, args: Array<String>): List<Pair<Long, String>> {
        val phoneType = ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE
        val mimeTypes = listOf(phoneType) + WHATSAPP_MIME_TYPES
        val fullSelection = "($selection) AND ${ContactsContract.Data.MIMETYPE} IN (${mimeTypes.joinToString { "?" }})"
        val ranked = mutableListOf<Triple<Int, Long, String>>()
        context.contentResolver.query(
            ContactsContract.Data.CONTENT_URI,
            arrayOf(
                ContactsContract.Data.CONTACT_ID,
                ContactsContract.Data.MIMETYPE,
                ContactsContract.Data.DATA1,
                ContactsContract.CommonDataKinds.Phone.TYPE
            ),
            fullSelection,
            args + mimeTypes,
            null
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val contactId = cursor.getLong(0)
                val mimeType = cursor.getString(1)
                val data = cursor.getString(2)
                val (rank, number) = if (mimeType == phoneType) {
                    val mobile = !cursor.isNull(3) &&
                        cursor.getInt(3) == ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE
                    (if (mobile) 1 else 2) to data
                } else {
                    0 to WhatsAppCallLogic.numberFromJid(data)
                }
                PhoneNumberNormalizer.normalize(number)?.let { ranked += Triple(rank, contactId, it) }
            }
        }
        return ranked.sortedBy { it.first }.map { it.second to it.third }
    }

    private companion object {
        // Data rows WhatsApp adds to synced contacts ("Message / Voice call / Video call +92 300 …").
        val WHATSAPP_MIME_TYPES = listOf(
            "vnd.android.cursor.item/vnd.com.whatsapp.profile",
            "vnd.android.cursor.item/vnd.com.whatsapp.voip.call",
            "vnd.android.cursor.item/vnd.com.whatsapp.video.call",
            "vnd.android.cursor.item/vnd.com.whatsapp.w4b.profile",
            "vnd.android.cursor.item/vnd.com.whatsapp.w4b.voip.call",
            "vnd.android.cursor.item/vnd.com.whatsapp.w4b.video.call"
        )
    }
}
