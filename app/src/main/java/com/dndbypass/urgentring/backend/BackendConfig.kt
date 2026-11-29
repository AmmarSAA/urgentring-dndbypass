package com.dndbypass.urgentring.backend

import android.content.Context
import android.content.SharedPreferences
import com.dndbypass.urgentring.BuildConfig

/**
 * Where the Urgent Ring server is, and this install's device token.
 *
 * Both live in app-private SharedPreferences ("backend"). data_extraction_rules.xml excludes
 * every sharedpref file from cloud backup and device transfer, so the token never leaves the
 * phone: a new phone registers again and restores its purchase.
 */
class BackendConfig private constructor(private val prefs: SharedPreferences) : TokenStore {

    /**
     * The base URL in use: BuildConfig.BACKEND_BASE_URL, or (debug builds only) the developer
     * override from the hidden developer settings. No trailing slash.
     */
    val baseUrl: String
        get() {
            val override = if (BuildConfig.DEBUG) prefs.getString(KEY_BASE_URL_OVERRIDE, null) else null
            return normalizeBaseUrl(override?.takeIf { it.isNotBlank() } ?: BuildConfig.BACKEND_BASE_URL)
        }

    /** False while the release build still points at the placeholder (the server isn't deployed yet). */
    val isConfigured: Boolean get() = isUsableBaseUrl(baseUrl)

    /** Debug builds only; blank clears the override. Changing servers forgets the old server's token. */
    fun setBaseUrlOverride(url: String) {
        if (!BuildConfig.DEBUG) return
        val before = baseUrl
        prefs.edit().apply {
            if (url.isBlank()) remove(KEY_BASE_URL_OVERRIDE) else putString(KEY_BASE_URL_OVERRIDE, url.trim())
        }.apply()
        if (baseUrl != before) clear()
    }

    val baseUrlOverride: String get() = prefs.getString(KEY_BASE_URL_OVERRIDE, null).orEmpty()

    override fun load(): DeviceRegistration? {
        val id = prefs.getString(KEY_DEVICE_ID, null) ?: return null
        val token = prefs.getString(KEY_TOKEN, null) ?: return null
        return DeviceRegistration(id, token)
    }

    override fun save(registration: DeviceRegistration) {
        prefs.edit()
            .putString(KEY_DEVICE_ID, registration.deviceId)
            .putString(KEY_TOKEN, registration.token)
            .commit()
    }

    override fun clear() {
        prefs.edit().remove(KEY_DEVICE_ID).remove(KEY_TOKEN).commit()
    }

    companion object {
        private const val PREFS = "backend"
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_TOKEN = "device_token"
        private const val KEY_BASE_URL_OVERRIDE = "base_url_override"

        /** The release placeholder's top-level domain: ".invalid" can never resolve (RFC 2606). */
        private const val PLACEHOLDER_TLD = ".invalid"

        @Volatile
        private var instance: BackendConfig? = null

        fun get(context: Context): BackendConfig = instance ?: synchronized(this) {
            instance ?: BackendConfig(
                context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            ).also { instance = it }
        }

        fun normalizeBaseUrl(url: String): String = url.trim().trimEnd('/')

        /**
         * https only (debug builds may also use plain http, for a server on the local network or
         * the emulator's 10.0.2.2), and never the ".invalid" placeholder.
         */
        fun isUsableBaseUrl(url: String, allowHttp: Boolean = BuildConfig.DEBUG): Boolean {
            val normalized = normalizeBaseUrl(url).lowercase()
            val hostPart = when {
                normalized.startsWith("https://") -> normalized.removePrefix("https://")
                allowHttp && normalized.startsWith("http://") -> normalized.removePrefix("http://")
                else -> return false
            }
            val host = hostPart.substringBefore('/').substringBefore(':')
            return host.isNotEmpty() && !host.endsWith(PLACEHOLDER_TLD)
        }
    }
}

/** Persists the device registration from POST /v1/devices. */
interface TokenStore {
    fun load(): DeviceRegistration?
    fun save(registration: DeviceRegistration)
    fun clear()
}
