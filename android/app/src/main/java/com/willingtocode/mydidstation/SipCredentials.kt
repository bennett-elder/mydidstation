package com.willingtocode.mydidstation

/**
 * The credentials for one line, as the SIP stack needs them.
 *
 * Superseded: this used to say the password was deliberately never persisted. `Voice.kt` now keeps
 * the last successful read on disk, sealed, so boot can register before the account refresh
 * finishes, and re-reads one sub-account when the provider refuses the cached password. What is
 * still true is that this class holds the value in memory only; the persistence lives in
 * `writeSipCache` and `VoiceSettings.saveSipCache`, and that is the copy to reason about.
 *
 * [label] is the human name from the API, for the screen only. [codecs] is the sub-account's
 * `allowed_codecs`, which decides whether offering G.722 can do anything.
 */
data class SipCredentials(
    val host: String,
    val port: Int,
    val username: String,
    val password: String,
    val expiresSeconds: Int,
    val label: String,
    val codecs: String,
    /** True for TLS on the signalling path, which the target account uses. */
    val tls: Boolean,
) {
    val transport: String get() = if (tls) "TLS" else "UDP"

    fun problem(): String? = when {
        host.isBlank() -> "No SIP server was found. Type one, or load the servers again."
        port !in 1..65535 -> "The SIP port must be between 1 and 65535."
        username.isBlank() -> "The sub-account has no SIP username."
        password.isEmpty() -> "The sub-account has no SIP password and none was written back."
        expiresSeconds !in 60..3600 -> "Registration expiry must be 60 to 3600 seconds."
        else -> null
    }
}
