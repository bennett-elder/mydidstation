package com.willingtocode.mydidstation

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/** A response whose `status` was a word instead of `success`. */

/**
 * A sub-account, as `getSubAccounts` reports it.
 *
 * The provider returns the SIP password here in the clear. That is their API, not this
 * app's choice, and it is why [SipCredentials] is never written to disk: the value
 * arrives over TLS, is held in memory for the session, and is fetched again when it is
 * needed rather than stored.
 *
 * `account` is the SIP username (`100000_VoIP`), which is not the same as `id` or
 * `description`. Using the description as a username is the kind of mistake that
 * produces a 403 that looks like a wrong password.
 */
data class SubAccount(
    val id: String,
    val account: String,
    val description: String,
    val password: String?,
    val authType: String,
    val deviceType: String,
    val callerId: String,
    val lockInternational: String,
    val internationalRoute: String,
    /**
     * Route code for Canada, which `getSubAccounts` reports and `setSubAccount` requires.
     *
     * Omitting it makes the provider answer `invalid_canada_routing` and reject the whole
     * request, so every write this app attempted on 2026-11-09 was refused before this
     * field was carried through. The API documents it as optional, which is wrong.
     */
    val canadaRouting: String,
    val musicOnHold: String,
    val allowedCodecs: String,
    val dtmfMode: String,
    val nat: String,
    val rtpTimeout: String,
    val rtpHoldTimeout: String,
    val sipTraffic: Boolean,
    val maxExpiry: Int,
    val protocol: String,
    /** 0 is the account default, 1 E164, 2 NANPA. Decides whether a number needs a plus. */
    val dialingMode: String,
) {
    val label: String get() = description.ifBlank { account }

    val codecList: List<String>
        get() = allowedCodecs.split(';').map { it.trim() }.filter { it.isNotEmpty() }
}

/** One POP from `getServersInfo`. */
data class ServerPop(
    val name: String,
    val hostname: String,
    val pop: String,
    val recommended: Boolean,
)

/**
 * What the provider last saw, from `getRegistrationStatus`.
 *
 * It is a second opinion about our own registration, and the only way to learn the
 * server hostname the account is actually expected to use: a sub-account does not name
 * one, because it is global and any POP will do.
 */
data class RegistrationStatus(
    val registered: Boolean,
    val serverHostname: String?,
    val transport: String?,
    val registerIp: String?,
    val registerPort: String?,
    /**
     * The POP the registration is actually held on, as `server_pop` in the registrations row.
     *
     * Compare it with a number's own [Did.pop] to know whether calls will ring: a registration
     * on another POP is granted and then silent.
     */
    val serverPop: String? = null,
)

/**
 * One call as the provider recorded it.
 *
 * [logs] is the valuable part: it is the provider's own account of where the call went
 * and why it stopped, which is the only way to tell a routing failure from a media one
 * after the fact.
 */
data class CallRecord(
    val date: String,
    val destination: String,
    val disposition: String,
    val description: String,
    val seconds: Int,
    val logs: String,
    /**
     * The sub-account this leg belongs to, as the provider reports it.
     *
     * This is what makes the history filterable per number: a DID routes to a sub-account,
     * and the CDR row names that sub-account. Parsing it is cheaper and truer than keeping
     * a second, local list of which line placed what.
     */
    val account: String = "",
    /** Who the provider says was on the far end, for a call we did not place. */
    val callerId: String = "",
    /**
     * The provider's `uniqueid` for this leg.
     *
     * Without it a record was only ever a description of a call, never the call itself: two
     * reads could not be reconciled, so the same call could be stored twice and a call that
     * grew a duration after it ended could not be corrected. This is the key the store uses.
     */
    val id: String = "",
)

/**
 * The four REST functions this phase needs, and no more.
 *
 * The vendor's API cannot place a call; it can only describe the account and change it.
 * Three of these describe: the sub-account list including its SIP credentials, the POP
 * list, and the provider's own view of the registration. `setSubAccount` is included
 * because it is the only way to write back a generated password or turn on G.722, and it
 * is used narrowly for those two things.
 */
/**
 * One phone number, as `getDIDsInfo` reports it.
 *
 * [routing] is what decides whether a call to this number can reach us at all: it reads
 * `account:<sub-account>`, or `vm:<mailbox>`, or `fwd:<number>`, or `sys:...`. Only the
 * first kind rings a sub-account that this app can register.
 */
data class Did(
    val number: String,
    val description: String,
    /**
     * The DID's note, as `note` in `getDIDsInfo`.
     *
     * This is the field the web portal labels "Note" and it is user-editable, unlike
     * [description], which is the number's assigned city/rate-center and cannot be edited.
     * When a person has filled it in, it is the better name to show and the better seed for
     * the local rename field; when it is blank the description is the fallback.
     */
    val note: String = "",
    val routing: String,
    val voicemail: String,
    val dialtime: Int,
    /**
     * The POP the number is assigned to, as `server_pop` in `getDIDsInfo`.
     *
     * Delivery enters through this POP, so a client registered on another one answers the
     * REGISTER and then never rings. This is the fact the automatic server choice and the
     * mismatch warning are built on, not the nearest city or the recommended POP.
     */
    val pop: String = "",
) {
    /** The sub-account this DID rings, or null when it routes somewhere else. */
    val routedAccount: String?
        get() = routing.substringAfter("account:", "").takeIf { routing.startsWith("account:") && it.isNotBlank() }
}

class VoiceApi(
    private val settings: ApiSettings,
    /**
     * Where a slow call says so.
     *
     * The gap between "restoring the chosen numbers" and the first REGISTER is 16 s on one
     * profile sign-in and 26 s on another, and nothing in that path reported its duration, so
     * the difference could not be attributed to the provider or to the phone being idle.
     */
    private val log: (String) -> Unit = {},
) {

    /**
     * Reads are capped generously on purpose.
     *
     * Measured on 2026-11-09: a bare request to the endpoint took 9.97 s from a working
     * network, and a `setSubAccount` took 54 s. At a 30 s ceiling, `getDIDsInfo` was being
     * killed mid-flight and reported as `timeout`, which looked like a dead button.
     */
    private val http = OkHttpClient.Builder()
        .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .callTimeout(HTTP_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()

    /**
     * Writes get their own client and their own ceiling.
     *
     * `setSubAccount` rewrites the sub-account and is the slowest call the API has. At the
     * read timeout it timed out twice in a row on 2026-11-09 and the change had to be made
     * in the portal instead. The product app carries the same split for uploads for the
     * same reason.
     */
    private val writes = OkHttpClient.Builder()
        .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .writeTimeout(WRITE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(WRITE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .callTimeout(WRITE_CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()

    suspend fun subAccounts(): List<SubAccount> {
        val json = call("getSubAccounts")
        val rows = json.optJSONArray("accounts") ?: return emptyList()
        val out = mutableListOf<SubAccount>()
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            val id = row.optString("id").trim()
            val account = row.optString("account").trim()
            if (id.isEmpty() || account.isEmpty()) continue
            out += SubAccount(
                id = id,
                account = account,
                description = row.optString("description").trim(),
                password = row.optString("password").takeIf { it.isNotBlank() },
                authType = row.optString("auth_type").trim(),
                deviceType = row.optString("device_type").trim(),
                callerId = row.optString("callerid_number").trim(),
                lockInternational = row.optString("lock_international").trim(),
                internationalRoute = row.optString("international_route").trim(),
                canadaRouting = row.optString("canada_routing").trim()
                    .ifBlank { row.optString("canada_route").trim() },
                musicOnHold = row.optString("music_on_hold").trim(),
                allowedCodecs = row.optString("allowed_codecs").trim(),
                dtmfMode = row.optString("dtmf_mode").trim(),
                nat = row.optString("nat").trim(),
                rtpTimeout = row.optString("rtp_timeout").trim(),
                rtpHoldTimeout = row.optString("rtp_hold_timeout").trim(),
                sipTraffic = parseFlag(row.optString("sip_traffic")),
                maxExpiry = row.optString("max_expiry").trim().toIntOrNull() ?: 300,
                protocol = row.optString("protocol").trim(),
                dialingMode = row.optString("dialing_mode").trim(),
            )
        }
        return out
    }

    suspend fun dids(): List<Did> {
        val json = call("getDIDsInfo")
        val rows = json.optJSONArray("dids") ?: return emptyList()
        val out = mutableListOf<Did>()
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            val number = row.optString("did").trim()
            if (number.isEmpty()) continue
            out += Did(
                number = number,
                description = row.optString("description").trim(),
                note = row.optString("note").trim(),
                routing = row.optString("routing").trim(),
                voicemail = row.optString("voicemail").trim(),
                dialtime = row.optString("dialtime").trim().toIntOrNull() ?: 0,
                pop = row.optString("pop").trim(),
            )
        }
        return out
    }

    suspend fun servers(): List<ServerPop> {
        val json = call("getServersInfo")
        val rows = json.optJSONArray("servers") ?: return emptyList()
        val out = mutableListOf<ServerPop>()
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            val hostname = row.optString("server_hostname").trim()
            if (hostname.isEmpty()) continue
            out += ServerPop(
                name = row.optString("server_name").trim(),
                hostname = hostname,
                pop = row.optString("server_pop").trim(),
                recommended = row.optString("server_recommended").trim().equals("yes", true),
            )
        }
        return out
    }

    suspend fun registrationStatus(account: String): RegistrationStatus {
        val json = call("getRegistrationStatus", "account" to account)
        val rows = json.optJSONArray("registrations")
        val first = if (rows != null && rows.length() > 0) rows.optJSONObject(0) else null
        return RegistrationStatus(
            registered = json.optString("registered").equals("yes", true),
            serverHostname = first?.optString("server_hostname")?.trim()?.takeIf { it.isNotEmpty() },
            transport = first?.optString("register_transport")?.trim()?.takeIf { it.isNotEmpty() },
            registerIp = first?.optString("register_ip")?.trim()?.takeIf { it.isNotEmpty() },
            registerPort = first?.optString("register_port")?.trim()?.takeIf { it.isNotEmpty() },
            serverPop = first?.optString("server_pop")?.trim()?.takeIf { it.isNotEmpty() },
        )
    }

    /** Writes the documented fields back. Callers build the list in [Provisioning]. */
    suspend fun setSubAccount(params: List<Pair<String, String>>): Boolean {
        val json = callWith(writes, "setSubAccount", *params.toTypedArray())
        return json.optString("status") == "success"
    }

    /**
     * Moves a number to another POP, so its incoming calls land on the edge we register on.
     *
     * This is the write that makes the warning actionable: instead of telling the user the
     * number's POP and the registrar disagree, the app can move the number to follow the
     * line. It is deliberately scoped to the one field the UI owns.
     */
    suspend fun setDidPop(did: String, pop: String): Boolean {
        val json = callWith(writes, "setDIDPOP", "did" to did, "pop" to pop)
        return json.optString("status") == "success"
    }

    /**
     * Moves a number to another destination: a line (`account:<sub-account>`), a voicemail
     * (`vm:<mailbox>`), or another documented target.
     *
     * The provider's `routing` field decides where a call to this DID goes. Writing it from
     * the Numbers page is how a number is pointed at a line or a mailbox without the portal.
     */
    suspend fun setDidRouting(did: String, routing: String): Boolean {
        val json = callWith(writes, "setDIDRouting", "did" to did, "routing" to routing)
        return json.optString("status") == "success"
    }

    /**
     * Today's calls, including failed ones, from `getCDR`.
     *
     * Asked with every disposition enabled because the calls this app makes are usually
     * failures at this stage, and a record that only lists answered calls would be empty
     * exactly when it is needed.
     */
    suspend fun callRecords(fromDate: String, toDate: String): List<CallRecord> {
        val json = call(
            "getCDR",
            "date_from" to fromDate,
            "date_to" to toDate,
            "answered" to "1",
            "noanswer" to "1",
            "busy" to "1",
            "failed" to "1",
            "timezone" to API_TIMEZONE,
        )
        val rows = json.optJSONArray("cdr") ?: return emptyList()
        val out = mutableListOf<CallRecord>()
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            out += CallRecord(
                date = row.optString("date").trim(),
                destination = row.optString("destination").trim(),
                disposition = row.optString("disposition").trim(),
                description = row.optString("description").trim(),
                seconds = row.optString("seconds").trim().toIntOrNull() ?: 0,
                logs = row.optString("call_logs").trim(),
                account = row.optString("account").trim(),
                callerId = row.optString("callerid").trim(),
                id = row.optString("uniqueid").trim(),
            )
        }
        return out
    }

    private suspend fun call(method: String, vararg params: Pair<String, String>): JSONObject =
        callWith(http, method, *params)

    private suspend fun callWith(
        client: OkHttpClient,
        method: String,
        vararg params: Pair<String, String>,
    ): JSONObject =
        withContext(Dispatchers.IO) {
            val startedAt = System.currentTimeMillis()
            try {
                callTimed(client, method, params)
            } finally {
                log("$method took ${System.currentTimeMillis() - startedAt} ms")
            }
        }

    private suspend fun callTimed(
        client: OkHttpClient,
        method: String,
        params: Array<out Pair<String, String>>,
    ): JSONObject =
        withContext(Dispatchers.IO) {
            val credentials = settings.credentials() ?: throw IllegalStateException("Not configured")
            val form = MultipartBody.Builder().setType(MultipartBody.FORM).apply {
                addFormDataPart("api_username", credentials.first)
                addFormDataPart("api_password", credentials.second)
                addFormDataPart("method", method)
                params.forEach { (key, value) -> addFormDataPart(key, value) }
            }.build()
            val request = Request.Builder().url(settings.endpoint()).post(form).build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw IOException("HTTP ${response.code} from $method")
                val json = JSONObject(response.body.string())
                val status = json.optString("status")
                if (status != "success") throw ApiException(status)
                json
            }
        }

    /** VoIP.ms reports booleans as 1/0, and sometimes as words. */
    private fun parseFlag(value: String): Boolean {
        val text = value.trim().lowercase()
        return text == "1" || text == "yes" || text == "true"
    }

    // Internal rather than private: the timezone the API reports in is also the timezone the
    // call list has to name when it says which dates it asked about.
    internal companion object {
        const val HTTP_TIMEOUT_SECONDS = 90L
        const val CONNECT_TIMEOUT_SECONDS = 15L
        const val READ_TIMEOUT_SECONDS = 60L
        const val WRITE_TIMEOUT_SECONDS = 120L
        const val WRITE_CALL_TIMEOUT_SECONDS = 180L

        /** The API reports call times in this offset unless told otherwise. */
        const val API_TIMEZONE = "-5"
    }
}
