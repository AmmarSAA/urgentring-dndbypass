package com.dndbypass.urgentring.data

import android.content.Context
import android.os.Build
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import java.util.Locale

/**
 * Turns whatever the user typed, or whatever the carrier delivered, into one stable key
 * per caller so rules, exclusions and location-share contacts match regardless of
 * national vs. international formatting.
 *
 * Valid numbers become E.164 (e.g. "+923001234567") using the platform's bundled
 * libphonenumber, with national numbers resolved against the user's home country (SIM,
 * then network, then locale — the SIM first so roaming never re-keys numbers to the
 * visited country). Withheld / private / unknown / too-short handles normalize to
 * null and must never be treated as a real caller.
 *
 * Never use the normalized key as an SMS/WhatsApp destination — send to the raw handle
 * the call actually arrived from.
 */
object PhoneNumberNormalizer {

    private const val MIN_DIGITS = 7
    private const val CUT_CHARS = ",;pPwWxX"
    private val NANP_REGIONS = setOf("US", "CA")

    // Placeholders some carriers / dialers put in place of a real number.
    private val WITHHELD_MARKERS = setOf(
        "-1", "-2", "-3", "private", "anonymous", "unknown", "restricted", "withheld", "unavailable"
    )

    @Volatile private var cachedCountryIso: String? = null

    /** Call once from Application.onCreate, before anything normalizes or opens the database. */
    fun init(context: Context) {
        cachedCountryIso = detectCountryIso(context.applicationContext)
    }

    /** Upper-case ISO 3166 alpha-2 region used for national numbers; may be empty if unknown. */
    fun defaultCountryIso(): String = cachedCountryIso ?: localeCountryIso().orEmpty()

    /**
     * Returns the E.164 key for [rawNumber], or null for withheld/empty/invalid handles.
     * If the number can't be parsed for the device's region it falls back to a stable
     * digits-only key (with a "+1" heuristic only for US/CA), so it still matches itself.
     */
    fun normalize(rawNumber: String?): String? {
        val trimmed = rawNumber?.trim() ?: return null
        if (trimmed.isEmpty() || trimmed.lowercase(Locale.ROOT) in WITHHELD_MARKERS) return null

        // Drop pause/wait/extension suffixes: "+1 555 123 4567,,89" / "...x12" / "...;ext=3".
        val cut = trimmed.indexOfFirst { it in CUT_CHARS }
        val dialable = if (cut >= 0) trimmed.substring(0, cut) else trimmed

        val hasPlus = dialable.firstOrNull { it == '+' || Character.digit(it, 10) >= 0 } == '+'
        val digits = buildString {
            dialable.forEach { c ->
                val d = Character.digit(c, 10)
                if (d >= 0) append('0' + d)
            }
        }

        val international = when {
            hasPlus -> digits
            digits.startsWith("00") -> digits.substring(2)
            else -> null
        }
        if (international != null) {
            return if (international.length >= MIN_DIGITS) "+$international" else null
        }

        if (digits.length < MIN_DIGITS) return null
        val iso = defaultCountryIso()
        formatE164(digits, iso)?.let { return it }
        return legacyFallback(digits, iso)
    }

    /** True when the handle is withheld/private/unknown (or otherwise not a usable number). */
    fun isWithheld(rawNumber: String?): Boolean = normalize(rawNumber) == null

    /**
     * Whether two handles refer to the same phone number: normalized equality first, then
     * the platform's looser comparison (handles e.g. a national vs. international form the
     * normalizer could not resolve). Withheld/invalid handles never match anything.
     */
    fun matches(a: String?, b: String?): Boolean {
        val normalizedA = normalize(a) ?: return false
        val normalizedB = normalize(b) ?: return false
        if (normalizedA == normalizedB) return true
        if (a == null || b == null) return false
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PhoneNumberUtils.areSamePhoneNumber(a, b, defaultCountryIso())
            } else {
                PhoneNumberUtils.compare(a, b)
            }
        }.getOrDefault(false)
    }

    /**
     * Maps a key written by the pre-v4 heuristic (which put "+" in front of national
     * numbers and "+1" in front of any 10-digit number) to the current key. Used only by
     * the 3->4 database migration. Returns null if the key can't be re-normalized.
     */
    internal fun remapLegacyKey(oldKey: String): String? {
        if (oldKey == DEFAULT_RULE_KEY) return oldKey
        // No country code starts with 0, so "+0..." was a national number with its trunk
        // prefix ("0300 1234567" -> "+03001234567"); "+00..." was an international prefix.
        if (oldKey.startsWith("+0")) return normalize(oldKey.substring(1))

        val iso = defaultCountryIso()
        if (oldKey.length == 12 && oldKey.startsWith("+1") && iso !in NANP_REGIONS) {
            // A bare 10-digit national number used to get "+1" glued on. Re-read it as local
            // only when it is valid locally and not valid as a NANP number.
            val asLocal = formatE164(oldKey.substring(2), iso)
            val asNanp = formatE164(oldKey, iso)
            if (asLocal != null && asNanp == null) return asLocal
        }
        return normalize(oldKey)
    }

    private fun formatE164(number: String, iso: String): String? {
        if (iso.isEmpty()) return null
        return runCatching { PhoneNumberUtils.formatNumberToE164(number, iso) }.getOrNull()
    }

    private fun legacyFallback(digits: String, iso: String): String {
        if (iso in NANP_REGIONS) {
            if (digits.length == 10) return "+1$digits"
            if (digits.length == 11 && digits.startsWith("1")) return "+$digits"
        }
        return digits
    }

    private fun detectCountryIso(context: Context): String {
        val telephony = runCatching { context.getSystemService(TelephonyManager::class.java) }.getOrNull()
        val network = runCatching { telephony?.networkCountryIso }.getOrNull()
        val sim = runCatching { telephony?.simCountryIso }.getOrNull()
        // SIM (home country) first: the network country is the visited one while roaming, and
        // keys (including the 3->4 migration's re-keying) must not depend on where the user is.
        return listOf(sim, network, localeCountryIso())
            .firstOrNull { it != null && it.length == 2 }
            ?.uppercase(Locale.ROOT)
            .orEmpty()
    }

    private fun localeCountryIso(): String? =
        Locale.getDefault().country.takeIf { it.length == 2 }?.uppercase(Locale.ROOT)
}
