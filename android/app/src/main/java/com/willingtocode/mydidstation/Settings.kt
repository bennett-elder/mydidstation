package com.willingtocode.mydidstation

import android.content.Context
import org.json.JSONObject

/**
 * The two answers the API layer needs, and nothing else.
 *
 * An interface so [VoipMs] never needs a [Context], which is what makes the API layer
 * testable.
 */
interface ApiSettings {
    fun credentials(): Pair<String, String>?

    fun endpoint(): String
}

/**
 * The part a screen is allowed to write.
 *
 * Kept apart from [ApiSettings] so that reading an account and replacing one are different
 * capabilities: the voice engine only ever needs to read, and only the settings screen ever
 * writes. It also gives the call side a way to share this app's single sealed blob instead of
 * keeping a second copy of the same secret.
 */
interface WritableApiSettings : ApiSettings {
    fun saveCredentials(email: String, password: String)

    fun setEndpoint(url: String)

    /** The account's name for the screen. Never the password. */
    fun email(): String
}

/**
 * Everything the app remembers, split in two.
 *
 * The API credentials are one sealed blob, read and written through [SecretBox]. Nothing
 * else stored here is secret, so it sits in the same preference file and can be read by
 * the settings screen and the poll worker without touching the Keystore. That split is
 * why constructing this class cannot fail: no key is created until a credential is
 * actually read or written.
 */
/**
 * How often the app polls in the background.
 *
 * Two shapes rather than one number with a floor, because the mechanisms differ: WorkManager's
 * periodic floor is 15 minutes and belongs to WorkManager, while an alarm's floor is Android's Doze
 * limit of about 9 minutes per app, which is when a wake-up may be delivered and not how often a
 * poll actually happens. The cheap path stays the default and the backstop.
 */
sealed interface BackgroundCadence {

    data class Minutes(val minutes: Int) : BackgroundCadence

    /** As often as Android allows: an alarm the platform wakes us for, instead of a job. */
    data object AsOftenAsAllowed : BackgroundCadence

    fun encode(): String = when (this) {
        is Minutes -> minutes.toString()
        AsOftenAsAllowed -> AS_OFTEN
    }

    companion object {
        /** WorkManager's floor for periodic work. */
        const val MINUTES_FLOOR = 15

        private const val AS_OFTEN = "as-often-as-allowed"

        fun decode(text: String): BackgroundCadence = when (text) {
            AS_OFTEN -> AsOftenAsAllowed
            else -> Minutes((text.toIntOrNull() ?: MINUTES_FLOOR).coerceAtLeast(MINUTES_FLOOR))
        }
    }
}

class Settings(
    private val context: Context,
    private val box: SecretBox = KeystoreBox(),
) : WritableApiSettings {

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * Deletes the preference file an earlier version left behind.
     *
     * The old EncryptedSharedPreferences ciphertext cannot be opened without the key that
     * library owned, so the file goes and the credentials get asked for once. This used to
     * run in the constructor: a side effect in construction, on whatever thread first
     * touched the settings, where an I/O fault would have stopped the app from starting.
     * It is idempotent and safe to call on every launch.
     */
    fun migrateLegacy() {
        runCatching { context.deleteSharedPreferences(LEGACY_PREFS) }
    }

    /** Both halves or neither: they are one blob, not two independent values. */
    override fun saveCredentials(email: String, password: String) = save(email, password)

    fun save(email: String, password: String) {
        val payload = JSONObject()
            .put(FIELD_EMAIL, email.trim())
            .put(FIELD_PASSWORD, password)
            .toString()
        // commit, not apply: a credential the user just typed should be on disk before
        // the call returns, and this runs off the main thread. apply would leave a
        // window in which a kill loses the value the user believes is saved.
        prefs.edit()
            .putString(KEY_CREDENTIALS, box.seal(PURPOSE, payload))
            // The person has just typed a working pair, so the notice about a dropped one
            // has served its purpose.
            .remove(KEY_CREDENTIALS_DROPPED)
            .commit()
    }

    override fun credentials(): Pair<String, String>? {
        val sealed = prefs.getString(KEY_CREDENTIALS, null) ?: return null
        // Only Unreadable justifies deleting the value. Unavailable means the Keystore did
        // not answer, and the value may be perfectly good on the next poll.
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

    /**
     * Drops a value that is confirmed unreadable, so it is not retried on every poll. Only
     * call this when the box said the value itself is bad.
     */
    private fun forget(): Pair<String, String>? {
        prefs.edit()
            .remove(KEY_CREDENTIALS)
            // Recorded so the credentials screen can say why the person is being asked again,
            // rather than looking as if the app forgot for no reason.
            .putBoolean(KEY_CREDENTIALS_DROPPED, true)
            .apply()
        return null
    }

    override fun email(): String {
        val sealed = prefs.getString(KEY_CREDENTIALS, null) ?: return ""
        val opened = box.open(PURPOSE, sealed)
        if (opened !is Unsealed.Ok) return ""
        return runCatching { JSONObject(opened.value).optString(FIELD_EMAIL) }.getOrDefault("")
    }

    /** When the background poll last finished, so the UI can estimate the next one. */
    fun lastPollAt(): Long = prefs.getLong(KEY_LAST_POLL, 0L)

    fun setLastPollAt(millis: Long) {
        prefs.edit().putLong(KEY_LAST_POLL, millis).apply()
    }

    /**
     * When the pass that is running first started, or 0 when none is.
     *
     * Written when a worker begins with no value and cleared when it reaches a result, so an
     * interruption that restarts the walk still measures the next poll from the first start rather
     * than from the restart. A dozing device restarts a long pass often, and measuring from the
     * restart would push the clock out again every time.
     */
    fun passStartedAt(): Long = prefs.getLong(KEY_PASS_STARTED, 0L)

    fun setPassStartedAt(millis: Long) {
        prefs.edit().putLong(KEY_PASS_STARTED, millis).apply()
    }

    /** API base URL. Overridable so the app can be pointed at a local mock. */
    override fun endpoint(): String =
        prefs.getString(KEY_ENDPOINT, null)?.takeIf { it.isNotBlank() } ?: DEFAULT_ENDPOINT

    override fun setEndpoint(url: String) {
        val trimmed = url.trim()
        if (trimmed.isEmpty() || trimmed == DEFAULT_ENDPOINT) {
            prefs.edit().remove(KEY_ENDPOINT).apply()
        } else {
            prefs.edit().putString(KEY_ENDPOINT, trimmed).apply()
        }
    }

    /** True when the endpoint has been pointed somewhere other than VoIP.ms. */
    fun usingCustomEndpoint(): Boolean =
        prefs.getString(KEY_ENDPOINT, null)?.takeIf { it.isNotBlank() } != null

    /** Seconds between polls while a number is on screen. Zero turns it off. */
    fun foregroundSeconds(): Int = prefs.getInt(KEY_FOREGROUND_SECONDS, DEFAULT_FOREGROUND_SECONDS)

    fun setForegroundSeconds(seconds: Int) {
        prefs.edit().putInt(KEY_FOREGROUND_SECONDS, seconds).apply()
    }

    /** How often the app polls in the background. WorkManager refuses anything under 15. */
    fun backgroundCadence(): BackgroundCadence {
        val stored = prefs.getString(KEY_BACKGROUND_CADENCE, null)
        if (stored != null) return BackgroundCadence.decode(stored)
        // Installs from before the cadence existed stored a number. Read it once and write the
        // new form, so a phone that chose 30 stays on 30 instead of falling back to the default.
        val minutes = prefs.getInt(KEY_BACKGROUND_MINUTES, DEFAULT_BACKGROUND_MINUTES)
            .coerceAtLeast(BackgroundCadence.MINUTES_FLOOR)
        val migrated = BackgroundCadence.Minutes(minutes)
        prefs.edit().putString(KEY_BACKGROUND_CADENCE, migrated.encode()).apply()
        return migrated
    }

    fun setBackgroundCadence(cadence: BackgroundCadence) {
        val stored = when (cadence) {
            is BackgroundCadence.Minutes ->
                BackgroundCadence.Minutes(maxOf(BackgroundCadence.MINUTES_FLOOR, cadence.minutes))
            BackgroundCadence.AsOftenAsAllowed -> cadence
        }
        prefs.edit().putString(KEY_BACKGROUND_CADENCE, stored.encode()).apply()
    }

    /** When the punctual poll is next due, or 0 when no alarm is armed. */
    fun nextPollAt(): Long = prefs.getLong(KEY_NEXT_POLL_AT, 0L)

    fun setNextPollAt(at: Long) {
        prefs.edit().putLong(KEY_NEXT_POLL_AT, at).apply()
    }

    /** Whether a poll that finds new messages is allowed to notify. */
    fun notificationsEnabled(): Boolean = prefs.getBoolean(KEY_NOTIFY, true)

    fun setNotificationsEnabled(on: Boolean) {
        prefs.edit().putBoolean(KEY_NOTIFY, on).apply()
    }

    /** Whether a new voicemail recording is allowed to notify. Independent of texts and calls. */
    fun voicemailNotificationsEnabled(): Boolean = prefs.getBoolean(KEY_NOTIFY_VOICEMAIL, true)

    fun setVoicemailNotificationsEnabled(on: Boolean) {
        prefs.edit().putBoolean(KEY_NOTIFY_VOICEMAIL, on).apply()
    }

    /**
     * Whether an incoming call is allowed to ring and show the call screen.
     *
     * Independent of the OS permission and of the text/voicemail toggles. Off means the phone
     * does not ring, no incoming-call dialog appears and the microphone is not asked for at
     * startup, because the point is a phone that does not announce calls at all. Outbound
     * calls are unaffected. Default on, because a phone that rings is the expected behavior.
     */
    fun incomingCallNotificationsEnabled(): Boolean = prefs.getBoolean(KEY_NOTIFY_CALLS, true)

    fun setIncomingCallNotificationsEnabled(on: Boolean) {
        prefs.edit().putBoolean(KEY_NOTIFY_CALLS, on).apply()
    }

    /** True once the permission has been asked for, so the prompt does not nag. */
    fun notifyAsked(): Boolean = prefs.getBoolean(KEY_NOTIFY_ASKED, false)

    fun setNotifyAsked() {
        prefs.edit().putBoolean(KEY_NOTIFY_ASKED, true).apply()
    }

    /**
     * Whether the app hides itself from screenshots, screen recordings and the recents card.
     *
     * On by default: the settings screen shows which account is configured, and a message list
     * says who wrote what. The switch exists so a person can capture a message when they want
     * to, which is the only reason this is not simply always on.
     */
    fun blockScreenshots(): Boolean = prefs.getBoolean(KEY_BLOCK_SCREENSHOTS, true)

    fun setBlockScreenshots(block: Boolean) {
        prefs.edit().putBoolean(KEY_BLOCK_SCREENSHOTS, block).apply()
    }

    /**
     * True when a stored credential was dropped because it could not be opened.
     *
     * Read once by the credentials screen so it can say why the person is being asked again,
     * instead of looking as though the app forgot for no reason. [save] clears it.
     */
    fun credentialsDropped(): Boolean = prefs.getBoolean(KEY_CREDENTIALS_DROPPED, false)

    internal companion object {
        const val PREFS = "settings"

        /** Where the encrypted file lived before this class stopped using that library. */
        const val LEGACY_PREFS = "secure"

        const val KEY_CREDENTIALS = "credentials"

        /** Authenticated alongside the blob, so it cannot be opened as some other value. */
        private const val PURPOSE = "credentials"

        private const val FIELD_EMAIL = "email"
        private const val FIELD_PASSWORD = "password"
        private const val KEY_LAST_POLL = "last_poll_at"
        private const val KEY_PASS_STARTED = "pass_started_at"
        private const val KEY_ENDPOINT = "api_endpoint"
        private const val KEY_FOREGROUND_SECONDS = "foreground_seconds"
        private const val KEY_BACKGROUND_MINUTES = "background_minutes"
        private const val KEY_BACKGROUND_CADENCE = "background_cadence"
        private const val KEY_NEXT_POLL_AT = "next_poll_at"
        private const val KEY_NOTIFY = "notify_incoming"
        const val KEY_NOTIFY_VOICEMAIL = "notify_voicemail"
        const val KEY_NOTIFY_CALLS = "notify_calls"

        private const val KEY_NOTIFY_ASKED = "notify_permission_asked"
        private const val KEY_BLOCK_SCREENSHOTS = "block_screenshots"
        private const val KEY_CREDENTIALS_DROPPED = "credentials_dropped"

        const val DEFAULT_ENDPOINT = "https://voip.ms/api/v1/rest.php"
        private const val DEFAULT_FOREGROUND_SECONDS = 60
        private const val DEFAULT_BACKGROUND_MINUTES = 15
    }
}
