package com.willingtocode.mydidstation

import android.content.Context
import org.json.JSONObject

/**
 * The two answers the REST layer needs, and nothing else.
 *
 * An interface so [VoipMs] never needs a [Context], which is what lets the API layer be
 * tested against recorded responses instead of a live account.
 */


/**
 * Everything needed to register, assembled from what the API reported.
 *
 * Deliberately not persisted. The provider's API returns the sub-account password in
 * the clear, so this app receives it, uses it, and drops it when the process dies. The
 * alternative, writing it down, would mean a second copy of a secret that the provider
 * will hand over again for free.
 *
 * [label] is the human name from the API, for the screen only. [codecs] is the
 * sub-account's `allowed_codecs`, which decides whether offering G.722 can do anything.
 */

/**
 * Stored settings, split by whether they are secret.
 *
 * The API email and API password are one sealed blob, the same shape the product app
 * uses: AES-GCM with a key held by the Android Keystore, and the value authenticated
 * against its purpose so one blob cannot be opened as another. The sub-account's SIP
 * password is never stored here at all, because the API returns it on demand.
 *
 * Everything else, the chosen sub-account, a server override, the last number, is not
 * secret and sits in plain preferences where the screen can read it cheaply.
 */
class VoiceSettings(
    private val context: Context,
    private val box: SecretBox = KeystoreBox(),
    /**
     * Where the account and the endpoint live when this runs inside the app.
     *
     * One sealed blob, one endpoint, one place a secret is written. Null means this is the
     * standalone build, which kept its own; that build goes away with the module.
     */
    private val shared: WritableApiSettings? = null,
) : ApiSettings {

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun saveApi(email: String, password: String) {
        val common = shared
        if (common != null) {
            common.saveCredentials(email, password)
            return
        }
        val payload = JSONObject()
            .put(FIELD_EMAIL, email.trim())
            .put(FIELD_PASSWORD, password)
            .toString()
        // commit, not apply: a credential the user just typed should be on disk before
        // the call returns, and this runs off the main thread.
        prefs.edit().putString(KEY_API, box.seal(PURPOSE, payload)).commit()
    }

    override fun credentials(): Pair<String, String>? {
        shared?.let { return it.credentials() }
        val sealed = prefs.getString(KEY_API, null) ?: return null
        val json = when (val opened = box.open(PURPOSE, sealed)) {
            is Unsealed.Ok -> opened.value
            Unsealed.Missing, Unsealed.Unavailable -> return null
            Unsealed.Unreadable -> return forget()
        }
        val parsed = runCatching { JSONObject(json) }.getOrNull() ?: return forget()
        val email = parsed.optString(FIELD_EMAIL).takeIf { it.isNotBlank() } ?: return null
        val password = parsed.optString(FIELD_PASSWORD).takeIf { it.isNotEmpty() } ?: return null
        return email to password
    }

    private fun forget(): Pair<String, String>? {
        prefs.edit().remove(KEY_API).apply()
        return null
    }

    /**
     * Whether this build keeps the account itself.
     *
     * The merged app has one account, held by the app's Settings. A sign-out that cleared
     * only this file would appear to work and change nothing, so the page asks instead.
     */
    val ownsAccount: Boolean get() = shared == null

    /** For the screen's greeting. Never the password. */
    fun apiEmail(): String {
        // One account, so the name comes from wherever the credentials come from. Reading
        // only this file's own copy left the merged app showing a blank email over an
        // account that was signed in.
        shared?.let { return it.email() }
        val sealed = prefs.getString(KEY_API, null) ?: return ""
        val opened = box.open(PURPOSE, sealed)
        if (opened !is Unsealed.Ok) return ""
        return runCatching { JSONObject(opened.value).optString(FIELD_EMAIL) }.getOrDefault("")
    }

    fun clearApi() {
        prefs.edit().remove(KEY_API).remove(KEY_SIP_CACHE).apply()
    }

    /**
     * The per-line SIP credentials, sealed, so a boot can register without the provider.
     *
     * `SecretBox` already holds one key for the whole app, so this costs nothing but a
     * purpose string: no new Keystore entry, no second key to rotate. It is written only
     * after a successful read of the account, and cleared when the account is signed out.
     */
    fun saveSipCache(payload: String) {
        prefs.edit().putString(KEY_SIP_CACHE, box.seal(PURPOSE_SIP, payload)).commit()
    }

    fun sipCache(): String? {
        val sealed = prefs.getString(KEY_SIP_CACHE, null) ?: return null
        return when (val opened = box.open(PURPOSE_SIP, sealed)) {
            is Unsealed.Ok -> opened.value
            Unsealed.Missing, Unsealed.Unavailable -> null
            Unsealed.Unreadable -> {
                prefs.edit().remove(KEY_SIP_CACHE).apply()
                null
            }
        }
    }

    override fun endpoint(): String {
        shared?.let { return it.endpoint() }
        return prefs.getString(KEY_ENDPOINT, null)?.takeIf { it.isNotBlank() } ?: DEFAULT_ENDPOINT
    }

    /**
     * Points the app at the mock on this machine. Debug builds only, and it says so on
     * screen: a mock session that looks like a real one is how a test result gets mistaken
     * for a real one.
     *
     * Everything moves together, because a half-pointed app is the confusing state. The
     * mock speaks plain HTTP and has no SIP stack, so TLS is off and the port is 5060.
     */
    var useMock: Boolean
        get() = prefs.getBoolean(KEY_MOCK, false)
        set(value) {
            prefs.edit().putBoolean(KEY_MOCK, value).apply()
            if (value) {
                setEndpoint(MOCK_ENDPOINT)
                useTls = false
                serverPort = 5060
            } else {
                setEndpoint(DEFAULT_ENDPOINT)
                serverPort = 0
            }
        }

    fun setEndpoint(url: String) {
        shared?.let { it.setEndpoint(url); return }
        val trimmed = url.trim()
        if (trimmed.isEmpty() || trimmed == DEFAULT_ENDPOINT) {
            prefs.edit().remove(KEY_ENDPOINT).apply()
        } else {
            prefs.edit().putString(KEY_ENDPOINT, trimmed).apply()
        }
    }

    /** The sub-account the last successful preparation used, by id. */
    var selectedAccountId: String
        get() = prefs.getString(KEY_ACCOUNT, "") ?: ""
        set(value) {
            prefs.edit().putString(KEY_ACCOUNT, value).apply()
        }

    /**
     * The POP pinned per line (sub-account), keyed by lower-case SIP account name.
     *
     * A line with no pin, or an empty one, is automatic: it registers on the POP its chosen
     * numbers are assigned to when they agree, and falls back to the old order when they do
     * not. The value is a POP id rather than a hostname, because that is what `setDIDPOP`
     * writes and what the server list resolves, and two POPs can share a hostname in a way
     * two POP ids cannot.
     */
    var lineServerPins: Map<String, String>
        get() {
            val raw = prefs.getString(KEY_LINE_PINS, null) ?: return emptyMap()
            return runCatching {
                JSONObject(raw).let { obj ->
                    obj.keys().asSequence().associateWith { obj.optString(it) }
                }
            }.getOrDefault(emptyMap())
        }
        set(value) {
            val clean = value.filterValues { it.isBlank() || it.length <= 8 }
            if (clean.isEmpty()) {
                prefs.edit().remove(KEY_LINE_PINS).apply()
            } else {
                prefs.edit().putString(KEY_LINE_PINS, JSONObject(clean).toString()).apply()
            }
        }

    /**
     * Local display names for DIDs, keyed by number.
     *
     * These are names the app shows instead of [Did.description]. They are written only to this
     * device and never sent to the account: renaming a number here (even from blank to something)
     * is a privacy act, and the change stops at the phone.
     */
    var didLocalNames: Map<String, String>
        get() {
            val raw = prefs.getString(KEY_DID_NAMES, null) ?: return emptyMap()
            return runCatching {
                JSONObject(raw).let { obj ->
                    obj.keys().asSequence().associateWith { obj.optString(it) }
                }
            }.getOrDefault(emptyMap())
        }
        set(value) {
            val clean = value.filterValues { it.isNotBlank() }
            if (clean.isEmpty()) {
                prefs.edit().remove(KEY_DID_NAMES).apply()
            } else {
                prefs.edit().putString(KEY_DID_NAMES, JSONObject(clean).toString()).apply()
            }
        }

    /**
     * Local display names for sub-accounts, keyed by SIP account name (`100001_VoIP`).
     *
     * Same contract as [didLocalNames]: shown instead of [SubAccount.label] here, never written
     * to the account.
     */
    var subAccountLocalNames: Map<String, String>
        get() {
            val raw = prefs.getString(KEY_SUB_NAMES, null) ?: return emptyMap()
            return runCatching {
                JSONObject(raw).let { obj ->
                    obj.keys().asSequence().associateWith { obj.optString(it) }
                }
            }.getOrDefault(emptyMap())
        }
        set(value) {
            val clean = value.filterValues { it.isNotBlank() }
            if (clean.isEmpty()) {
                prefs.edit().remove(KEY_SUB_NAMES).apply()
            } else {
                prefs.edit().putString(KEY_SUB_NAMES, JSONObject(clean).toString()).apply()
            }
        }

    /**
     * Whether the app hides numbers behind their friendly names.
     *
     * Wherever a DID or a caller has a local name or a provider description, this app shows
     * that name and not the underlying number. A number with no name still shows its number,
     * because it is the only thing that can identify it. The same resolver is where Contacts
     * slot in later. On by default, like blocking screen capture.
     */
    var namesOnly: Boolean
        get() = prefs.getBoolean(KEY_NAMES_ONLY, true)
        set(value) {
            prefs.edit().putBoolean(KEY_NAMES_ONLY, value).apply()
        }

    /**
     * Encrypted signalling. TLS is what the target account uses, so it is the default.
     * The account's `sip_traffic` decides it too, and that is what `prepare` starts from.
     */
    var useTls: Boolean
        get() = prefs.getBoolean(KEY_TLS, true)
        set(value) {
            prefs.edit().putBoolean(KEY_TLS, value).apply()
        }

    var serverPort: Int
        get() = prefs.getInt(KEY_PORT, 0)
        set(value) {
            prefs.edit().putInt(KEY_PORT, value).apply()
        }

    /** The port to use, with the conventional default for the transport. */
    fun portFor(tls: Boolean): Int = serverPort.takeIf { it in 1..65535 } ?: if (tls) 5061 else 5060

    /**
     * How long a call rings before it is treated as missed.
     *
     * A setting rather than a constant because testing a ring means watching it, and a window
     * measured in seconds turns a test into a reflex test.
     */
    var ringSeconds: Int
        get() = prefs.getInt(KEY_RING_SECONDS, 30).coerceIn(5, 600)
        set(value) {
            prefs.edit().putInt(KEY_RING_SECONDS, value.coerceIn(5, 600)).apply()
        }

    var lastNumber: String
        get() = prefs.getString(KEY_LAST_NUMBER, "") ?: ""
        set(value) {
            prefs.edit().putString(KEY_LAST_NUMBER, value).apply()
        }

    var offerMode: String
        get() = prefs.getString(KEY_OFFER, OfferMode.PCMU.name) ?: OfferMode.PCMU.name
        set(value) {
            prefs.edit().putString(KEY_OFFER, value).apply()
        }

    /**
     * The lines this phone answers on, keyed by lower-case SIP account name.
     *
     * A line is a sub-account registration. Enabling a line registers that sub-account and
     * every number routed to it rings here; disabling it releases the registration. This is
     * the line-centric replacement for a per-number selection, because a number is not
     * guaranteed to route to a sub-account and several numbers can share one line.
     */
    var enabledLines: Set<String>
        get() = prefs.getStringSet(KEY_ENABLED_LINES, emptySet())?.toSet() ?: emptySet()
        set(value) {
            prefs.edit().putStringSet(KEY_ENABLED_LINES, value).apply()
        }

    /**
     * True once the first-run line choice has been made, which ends the Calls-tab
     * onboarding pointer. It is a gate for "has the person seen the lines page", not a
     * claim that any line is enabled.
     */
    var linesConfirmed: Boolean
        get() = prefs.getBoolean(KEY_LINES_CONFIRMED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_LINES_CONFIRMED, value).apply()
        }

    /**
     * The list of numbers from the last successful read, so the first screen after a
     * restart is populated before the API has answered.
     */
    var didCache: String
        get() = prefs.getString(KEY_DID_CACHE, "") ?: ""
        set(value) {
            prefs.edit().putString(KEY_DID_CACHE, value).apply()
        }

    /**
     * When the number list was last read from the account, or 0 for never.
     *
     * Stored, so the screen can say how stale the list is after a restart rather than
     * presenting yesterday's numbers as if they had just arrived.
     */
    var checkedAt: Long
        get() = prefs.getLong(KEY_CHECKED_AT, 0L)
        set(value) {
            prefs.edit().putLong(KEY_CHECKED_AT, value).apply()
        }

    /** When the call list was last read, or 0 for never. */
    var callsCheckedAt: Long
        get() = prefs.getLong(KEY_CALLS_CHECKED_AT, 0L)
        set(value) {
            prefs.edit().putLong(KEY_CALLS_CHECKED_AT, value).apply()
        }

    private companion object {
        const val PREFS = "pathfinder"

        /** Authenticated alongside the blob, so it cannot be opened as some other value. */
        const val PURPOSE = "voipms_api"

        /** A separate purpose, so a blob sealed for one cannot be opened as the other. */
        const val PURPOSE_SIP = "sip_lines"

        const val KEY_SIP_CACHE = "sip_lines"

        const val KEY_API = "api"
        const val FIELD_EMAIL = "email"
        const val FIELD_PASSWORD = "password"
        const val KEY_ENDPOINT = "api_endpoint"
        const val KEY_ACCOUNT = "sub_account_id"
        const val KEY_LINE_PINS = "line_server_pins"
        const val KEY_DID_NAMES = "did_local_names"
        const val KEY_SUB_NAMES = "sub_local_names"
        const val KEY_NAMES_ONLY = "names_only"
        const val KEY_PORT = "sip_port"
        const val KEY_TLS = "sip_tls"
        const val KEY_LAST_NUMBER = "last_number"
        const val KEY_OFFER = "offer_mode"
        const val KEY_ENABLED_LINES = "enabled_lines"
        const val KEY_LINES_CONFIRMED = "lines_confirmed"
        const val KEY_CHECKED_AT = "checked_at"
        const val KEY_CALLS_CHECKED_AT = "calls_checked_at"
        const val KEY_DID_CACHE = "did_cache"
        const val KEY_CONFIRMED = "numbers_confirmed"
        const val KEY_MOCK = "use_mock"
        const val KEY_RING_SECONDS = "ring_seconds"

        const val DEFAULT_ENDPOINT = "https://voip.ms/api/v1/rest.php"

        /** 10.0.2.2 is the emulator's alias for the machine running the mock. */
        const val MOCK_ENDPOINT = "http://10.0.2.2:8765/rest.php"
    }
}
