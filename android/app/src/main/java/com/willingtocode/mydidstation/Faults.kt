package com.willingtocode.mydidstation

/**
 * The most useful thing a thrown fault has to say.
 *
 * Shared rather than private to one class, because the log is the only diagnostic channel
 * this app has in every profile, and every part that reports a failure should say the same
 * thing about it.
 */
internal fun describe(fault: Throwable): String =
    fault.message?.takeIf { it.isNotBlank() } ?: fault.javaClass.simpleName

/**
 * The same fault, as a sentence for a screen. The log keeps [describe]; the screen gets
 * this, so an outage reads as "voip.ms's servers are down" instead of a raw
 * `HTTP 521 from getSubAccounts`.
 *
 * The HTTP code is read from the message (both API clients say `HTTP <code> from <method>`),
 * and the method name is deliberately dropped: it is a detail for the log, not the person.
 */
internal fun humanFailure(fault: Throwable): String {
    val code = httpCodeOf(fault)
    return when {
        code == 429 ->
            "voip.ms is limiting how often the app can ask; try again shortly."
        code != null && code in 500..599 ->
            "voip.ms's servers are down right now (HTTP $code). " +
                "Your registered line still rings; what could not be fetched will catch up."
        code != null && code in 400..499 ->
            "voip.ms refused the request (HTTP $code)."
        fault is java.net.SocketTimeoutException ||
            fault.message?.contains("timeout", ignoreCase = true) == true ->
            "voip.ms did not answer in time."
        fault.message?.isNotBlank() == true -> fault.message!!
        else -> fault.javaClass.simpleName
    }
}

private fun httpCodeOf(fault: Throwable): Int? =
    Regex("HTTP (\\d+)").find(fault.message.orEmpty())?.groupValues?.getOrNull(1)?.toIntOrNull()
