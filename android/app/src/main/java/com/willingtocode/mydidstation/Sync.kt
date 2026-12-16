package com.willingtocode.mydidstation

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

/** What one tap of the load-more control would fetch. */
data class LookBack(val days: Int, val more: Boolean)

/**
 * Attempts at one recording's audio, and the wait before each retry.
 *
 * Three, because a real account answers `data: "false"` instead of audio for a recording it
 * cannot serve at that moment and succeeds on the next request. Top level rather than in the
 * companion so a test can assert the count without the companion becoming public.
 */
internal const val VOICEMAIL_AUDIO_ATTEMPTS = 3
internal const val VOICEMAIL_AUDIO_RETRY_MS = 200L

/**
 * How many by-id fetches one ingest pass may make to fill in missing text.
 *
 * A list that reports rows with no body must not turn into a request per row on every
 * poll, so a handful per pass is the ceiling; the next pass picks up where this one
 * stopped.
 */
internal const val MAX_BODY_BACKFILL = 8

/**
 * Why a mark did or did not happen.
 *
 * A single "could not mark it" covered three unrelated causes: a message no folder lists, a
 * mailbox that could not be read, and an account that refused the move. They send a person to
 * different places, so the screen names them separately.
 */
enum class MarkOutcome {
    /** The account now has the requested state, either by the write or because it already did. */
    MARKED,

    /** Every folder answered, and none of them lists this message. */
    NOT_IN_ANY_FOLDER,

    /** A folder or the folder list would not answer, so nothing can be concluded. */
    MAILBOX_UNREADABLE,

    /** The message was found and the account would not change it. */
    REFUSED,
}


/**
 * Polling engine. One request per DID per window, a fixed overlap to catch late
 * arrivals, and dedupe delegated to the schema (DECISIONS.md D8).
 *
 * Nothing is fetched for a number until it is opened. Opening it fills the last day, so a
 * blank install shows something at once; [backfillAll] walks thirty days at a time behind
 * that on every background poll, and [lookBack] does the same step when somebody asks for it.
 */
class Sync(
    private val store: Store,
    private val api: VoipMs,
    private val notifier: Notifier,
) {

    /** Records every number the account reports, returning how many are usable. */
    suspend fun discoverDids(): Int = withContext(Dispatchers.IO) {
        val started = System.currentTimeMillis()
        val found = api.discoverDids()
        Log.i(TAG, "discover took ${System.currentTimeMillis() - started} ms")
        found.forEach {
            store.putDid(it.did, hidden = !it.smsEnabled, mailbox = it.mailbox)
        }
        found.count { it.smsEnabled }
    }

    /**
     * Refreshes one mailbox's recordings over the same 30-day window the text path uses.
     *
     * The bound is not a preference. Asking for the mailbox's whole history is what
     * produces the Cloudflare 522 this project already hit with 90-day text windows, so
     * `MAX_RANGE_SECONDS` is reused rather than a second number being invented here.
     * Recordings older than the window need a load-more, which does not exist yet.
     */
    suspend fun refreshVoicemails(mailbox: String): Int = withContext(Dispatchers.IO) {
        val window = Windows.first(System.currentTimeMillis() / 1000)
        val found = api.voicemails(mailbox, fromSec = window.from, toSec = window.to)
        found.forEach {
            store.putVoicemail(
                mailbox = it.mailbox.ifBlank { mailbox },
                messageNum = it.messageNum,
                folder = it.folder,
                date = it.date,
                callerId = it.callerId,
                duration = it.duration,
                urgent = it.urgent,
                listened = it.listened,
            )
        }
        // Only the first fill sets the floor. A later refresh must not claim the mailbox
        // is covered further back than it is, and it must not move the floor forward
        // either, or a load-more would be undone by an ordinary refresh.
        if (store.voicemailWindowStart(mailbox) == 0L) store.setVoicemailWindowStart(mailbox, window.from)
        reconcile(mailbox, window.from, window.to, found)
        found.size
    }

    /**
     * Removes rows inside the window the server no longer reports.
     *
     * A recording that moved folder, or was deleted, leaves a row behind otherwise. The
     * window is what makes this safe: anything older than what was just fetched is never a
     * candidate, so a reconciled refresh cannot erase history it did not ask about.
     */
    private fun reconcile(mailbox: String, from: Long, to: Long, found: List<VoiceMailInfo>) {
        store.reconcileVoicemails(
            mailbox = mailbox,
            fromDate = api.apiDate(from),
            toDate = api.apiDate(to),
            seen = found.map { it.folder to it.messageNum }.toSet(),
        )
    }

    /** What the next tap of load-more would pull for this mailbox, so the label is honest. */
    suspend fun voicemailLookBackPlan(mailbox: String): LookBack = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis() / 1000
        Windows.lookBackPlan(now, Windows.covered(store.voicemailWindowStart(mailbox), now))
    }

    /** Pulls exactly the window [voicemailLookBackPlan] described. Returns rows fetched. */
    suspend fun voicemailLookBack(mailbox: String): Int = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis() / 1000
        val covered = Windows.covered(store.voicemailWindowStart(mailbox), now)
        val window = Windows.lookBackSpan(now, covered) ?: return@withContext 0
        val found = api.voicemails(mailbox, fromSec = window.from, toSec = window.to)
        found.forEach {
            store.putVoicemail(
                mailbox = it.mailbox.ifBlank { mailbox },
                messageNum = it.messageNum,
                folder = it.folder,
                date = it.date,
                callerId = it.callerId,
                duration = it.duration,
                urgent = it.urgent,
                listened = it.listened,
            )
        }
        store.setVoicemailWindowStart(mailbox, window.from)
        reconcile(mailbox, window.from, window.to, found)
        found.size
    }

    /**
     * The file for one recording, downloading only when the cache has lost it.
     *
     * A cache miss is not a failure. The OS evicts this directory whenever it wants the
     * space back, so playback re-fetches rather than telling the user their copy is gone.
     */
    /** What a sweep of the folders concluded about one message. */
    private sealed interface Where {
        /** The folder that lists it, and the number it uses there. */
        data class Listed(val folder: String, val number: Int) : Where

        /** Every folder answered and none of them lists this message. */
        data object Gone : Where

        /** The folders could not be trusted to answer, so nothing is concluded. */
        data object Unreadable : Where
    }

    /**
     * The folder and number a live listing reports for one message.
     *
     * A slot number cannot identify a message. The provider reuses numbers after a deletion:
     * measured on 2026-11-29, number 69 held a recording from the 19th at 17:12 and a new one
     * that evening, so a number read from an older listing can name somebody else's message now.
     * Two voicemails never share a timestamp and a caller, so date and caller are the identity
     * and the number that comes back is used only for the call that immediately follows.
     *
     * Each folder is asked on its own, without dates: `folder` together with `date_from` and
     * `date_to` answered with no rows for INBOX while `folder` alone listed 69, and the newest
     * message was in Old rather than the INBOX the date-range listing had reported for it.
     *
     * An empty answer is not proof of absence. On the evening of 2026-11-29 a mailbox that held
     * 69 messages answered `folder INBOX` with no rows at all while the API was returning `522`s
     * and timing out, so folders that all answer empty are reported as unreadable rather than as
     * a message that no longer exists.
     *
     * These three are every folder there is. No API call creates a voicemail folder and the portal
     * offers no way to add one, checked 2026-11-29. A message moves between them on its own,
     * `listened` through Old and `urgent` through Urgent.
     *
     * That is an assumption resting on the API reference and the portal rather than a fact the app
     * verifies, so before answering that no folder has the message, the mailbox is asked which
     * folders it has and any name not already tried is swept. The cost is one read, paid only when
     * the three known names have already failed to carry it.
     */
    private suspend fun resolveVoiceMail(row: VoiceMailRow): Where {
        val known = listOf(row.folder, "Old", "Urgent").distinct()
        var failed = 0
        var sawRows = false

        suspend fun look(folder: String): Pair<String, Int>? {
            val scoped = runCatching { api.voicemails(row.mailbox, folder = folder) }.getOrNull()
            if (scoped == null) {
                // One stalled read is enough. Asking the remaining folders would add another
                // minute of waiting each on an API that is already not answering.
                failed++
                return null
            }
            if (scoped.isNotEmpty()) sawRows = true
            val same = scoped.firstOrNull {
                it.date == row.date && it.callerId == row.callerId
            }
            Log.i(TAG, "folder $folder lists ${scoped.size} rows, match=${same?.messageNum}")
            return same?.let { folder to it.messageNum }
        }

        for (folder in known) {
            look(folder)?.let { return Where.Listed(it.first, it.second) }
            if (failed > 0) return Where.Unreadable
        }

        val more = runCatching { api.voicemailFolders(row.mailbox) }.getOrNull()
            ?: return Where.Unreadable
        for (folder in more.distinct() - known.toSet()) {
            look(folder)?.let { return Where.Listed(it.first, it.second) }
            if (failed > 0) return Where.Unreadable
        }
        return if (!sawRows) Where.Unreadable else Where.Gone
    }

    /**
     * Tells the account that a recording was heard, or that it was not after all.
     *
     * The number the row was drawn with is never written to, not even first. A reused slot
     * would make that a successful write against a different message, marking somebody else's
     * recording with nothing on screen to show it, so the message is resolved by date and caller
     * before anything is sent. A message no folder lists is reported as unmarked, not guessed.
     *
     * The local flag is written under the row's own key, which is what the store holds, while
     * the account is told the key the live listing gave.
     */
    suspend fun markVoicemailListened(row: VoiceMailRow, listened: Boolean): MarkOutcome =
        withContext(Dispatchers.IO) {
            val found = resolveVoiceMail(row)
            if (found !is Where.Listed) {
                Log.w(TAG, "cannot resolve ${row.mailbox} ${row.date}: $found")
                return@withContext if (found == Where.Gone) {
                    MarkOutcome.NOT_IN_ANY_FOLDER
                } else {
                    MarkOutcome.MAILBOX_UNREADABLE
                }
            }
            try {
                api.markVoicemailListened(row.mailbox, found.folder, found.number, listened)
                store.setVoicemailListened(row.mailbox, row.folder, row.messageNum, listened)
                Log.i(TAG, "marked ${row.mailbox}/${found.folder}/${found.number} $listened")
                MarkOutcome.MARKED
            } catch (e: CancellationException) {
                throw e
            } catch (already: ApiException) {
                // The flag is a move: `listened=yes` puts the message in Old and `listened=no`
                // puts it back in INBOX, so a message already in that folder answers
                // `error_moving_msg` because there is nothing to move. Measured 2026-11-29 on a
                // message in Old: the requested state already held and the write was not a
                // failure, so the flag is recorded locally and the screen stays quiet.
                val alreadyThere = (listened && found.folder == "Old") ||
                    (!listened && found.folder == "INBOX")
                if (already.status != "error_moving_msg" || !alreadyThere) {
                    Log.w(TAG, "marking ${row.mailbox}/${found.folder} failed: ${already.status}")
                    return@withContext MarkOutcome.REFUSED
                }
                store.setVoicemailListened(row.mailbox, row.folder, row.messageNum, listened)
                Log.i(TAG, "${row.mailbox}/${found.folder} is already $listened")
                MarkOutcome.MARKED
            } catch (fault: Exception) {
                Log.w(TAG, "marking ${row.mailbox}/${found.folder} failed", fault)
                MarkOutcome.REFUSED
            }
        }

    /**
     * The audio for one recording, downloaded once and kept under the message's own identity.
     *
     * The number a listing reports is a slot the provider reuses after a deletion, so it is
     * resolved again against the folder immediately before the bytes are asked for. What comes
     * back is then checked against the length the list reported, because a reused slot fetches
     * another person's message and playing that is worse than saying nothing.
     */
    suspend fun voicemailAudioFile(cache: VoicemailCache, row: VoiceMailRow): File =
        withContext(Dispatchers.IO) {
            cache.existing(row.mailbox, row.date, row.callerId)?.let { return@withContext it }
            // The number is resolved against the live folders before the bytes are asked for,
            // because a slot read from an older listing can name another message now. A message
            // the folders do not list is refused rather than fetched blind, and a mailbox that
            // would not answer is told apart from one that answered without it.
            val found = resolveVoiceMail(row)
            if (found !is Where.Listed) throw IOException(
                if (found == Where.Gone) {
                    "this recording is not in any mailbox folder now, so its audio cannot be fetched"
                } else {
                    "the mailbox could not be read just now, so this recording cannot be fetched"
                },
            )
            val bytes = downloadAudio(row.mailbox, found.folder, found.number)
            val file = cache.write(row.mailbox, row.date, row.callerId, bytes)
            val listed = secondsOf(row.duration)
            val actual = audioDurationMs(file) / 1000
            if (!lengthAgrees(listed, actual)) {
                file.delete()
                throw IOException(
                    "that recording does not match its audio (listed ${row.duration}, " +
                        "audio ${actual}s)",
                )
            }
            file
        }

    /** "00:01:20" as seconds, or 0 when it is not that shape. */
    private fun secondsOf(duration: String): Int {
        val parts = duration.trim().split(":").mapNotNull { it.toIntOrNull() }
        if (parts.size != 3) return 0
        return parts[0] * 3600 + parts[1] * 60 + parts[2]
    }

    /**
     * Downloads the audio, retrying the answer that is worth retrying.
     *
     * The API answers `data: "false"` for a recording it cannot serve at that moment, and
     * the same request a moment later works, which was measured on a real account rather
     * than assumed. Three attempts with a short wait turns that into an invisible delay.
     * A wrong identity is not retried: it fails as a plain error and no amount of waiting
     * changes it.
     */
    private suspend fun downloadAudio(mailbox: String, folder: String, messageNum: Int): ByteArray {
        var last: AudioUnavailable? = null
        repeat(VOICEMAIL_AUDIO_ATTEMPTS) { attempt ->
            try {
                return api.voicemailAudio(mailbox, folder, messageNum)
            } catch (e: AudioUnavailable) {
                last = e
                if (attempt < VOICEMAIL_AUDIO_ATTEMPTS - 1) {
                    delay(VOICEMAIL_AUDIO_RETRY_MS * (attempt + 1))
                }
            }
        }
        throw AudioUnavailable(
            "${last?.message ?: "no audio"} (gave up after $VOICEMAIL_AUDIO_ATTEMPTS attempts)",
        )
    }

    /**
     * Refreshes the mailbox list. One call: getVoicemails is the only method that
     * enumerates mailboxes, and a mailbox exists independently of any number.
     *
     * Messages are not fetched here. Opening a mailbox does that, the same way opening a
     * number is what fetches its texts (D8).
     */
    suspend fun refreshMailboxes(discover: Boolean = true): Int = withContext(Dispatchers.IO) {
        // The number-to-mailbox mapping comes from getDIDsInfo, which discovery already
        // reads, and nothing else refreshes it. Doing that here is what keeps a mailbox's
        // "N numbers" honest without making the user go through Settings after the account
        // is reconfigured, and it costs one request.
        if (discover) discoverDids()
        // Read before writing, because the comparison is the whole notification rule.
        val was = store.mailboxes().associate { it.mailbox to it.newCount }
        val found = api.mailboxes()
        found.forEach {
            store.putMailbox(
                mailbox = it.mailbox,
                name = it.name,
                newCount = it.newCount,
                urgent = it.urgent,
                transcription = it.transcription,
            )
        }
        risers(was, found).forEach { notifier.newVoicemail(it.mailbox, it.name, it.newCount) }
        found.size
    }

    /** Returns the number of messages that were new to us. */
    suspend fun refreshDid(
        did: String,
        verify: Boolean = true,
        owner: Int? = null,
    ): Int = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis() / 1000
        val cursor = store.windowEnd(did)
        val added = if (cursor == 0L) {
            firstSync(did, now, verify, owner)
        } else {
            poll(did, cursor, now, verify, owner)
        }
        store.setWindowEnd(did, now)
        added
    }

    /**
     * [refreshDid], with a failure logged and turned into zero instead of thrown.
     *
     * For the places where one number must not stop the others, or where the screen has nothing
     * useful to say. Those places used to drop the exception outright, which is how a number
     * whose sync failed looked like "refreshes are slow": its cursors stayed at zero, so every
     * refresh repeated the whole first window, and neither logcat nor the screen said why.
     */
    suspend fun refreshDidOrLog(did: String, verify: Boolean = true, owner: Int? = null): Int = try {
        refreshDid(did, verify, owner)
    } catch (e: CancellationException) {
        throw e
    } catch (fault: Exception) {
        Log.w(TAG, "refresh of $did failed", fault)
        0
    }

    /**
     * First look at a number, triggered by opening it. One window, stored read
     * because it predates the app and should not arrive as a badge.
     */
    private suspend fun firstSync(did: String, now: Long, verify: Boolean, owner: Int?): Int {
        val window = Windows.first(now)
        val added = ingest(
            did,
            fetchWindow(did, window.from, window.to),
            false,
            verify = verify,
            owner = owner,
        )
        store.setHistoryStart(did, window.from)
        return added
    }

    /** Steady state: one window that starts just before the last one ended. */
    private suspend fun poll(
        did: String,
        cursor: Long,
        now: Long,
        verify: Boolean,
        owner: Int?,
    ): Int {
        val window = Windows.steady(now, cursor)
        val fresh = mutableListOf<RemoteMsg>()
        val added = ingest(
            did,
            fetchWindow(did, window.from, window.to),
            true,
            fresh,
            verify = verify,
            owner = owner,
        )
        notifyNew(did, fresh)
        return added
    }

    /**
     * One notification per conversation, carrying the newest text and how many
     * arrived. The thread screen suppresses its own, so reading is not noisy.
     */
    private fun notifyNew(did: String, fresh: List<RemoteMsg>) {
        fresh.filter { it.incoming }.groupBy { it.contact }.forEach { (contact, messages) ->
            // The id breaks the tie when several messages share a second, which
            // the API does for anything arriving together.
            val newest = messages.maxWithOrNull(compareBy({ it.sentAt }, { it.remoteId }))
                ?: return@forEach
            // How stale the newest one is at the moment it is handed over. This is the latency a
            // person actually feels, from the provider's timestamp to the notification, and it is
            // the number a doze check is about.
            val ageSeconds = System.currentTimeMillis() / 1000 - newest.sentAt
            Log.i(TAG, "$contact on $did: ${messages.size} new, newest ${ageSeconds}s old")
            notifier.newIncoming(did, contact, newest.body, messages.size)
        }
    }

    /** True while a backfill step is running, so the screen can say one thing at a time. */
    private val _backfilling = MutableStateFlow(false)
    val backfilling: StateFlow<Boolean> = _backfilling

    /** True for a whole pass, refresh or backfill, so the strip can spin while it waits. */
    private val _working = MutableStateFlow(false)
    val working: StateFlow<Boolean> = _working

    /**
     * Whose turn it is to walk the numbers.
     *
     * Every refresh takes a turn when it starts, and a pass stops at its next boundary once
     * another pass has taken a newer one. That is what lets a pull take over from a background
     * refresh instead of running beside it, and it stops between two numbers rather than in the
     * middle of a request.
     *
     * Backfill never takes a turn and never checks one. A pull cannot redo a fill, so
     * interrupting one would throw away the only copy of that work.
     */
    private val turn = PassTurn()

    /** How many passes are running, so the strip keeps its spinner while any of them is. */
    private val activePasses = AtomicInteger(0)

    /** Null means this caller is not part of a walk and never stands down. */
    private fun stillOwner(owner: Int?): Boolean = turn.holds(owner)

    private fun beginPass() {
        activePasses.incrementAndGet()
        _working.value = true
    }

    private fun endPass() {
        _working.value = activePasses.decrementAndGet() > 0
    }

    /**
     * How far back the automatic fill has reached, or null once it is at the floor.
     *
     * Read by the status strip, so "backfilling" is a fact from the store rather than a guess
     * about work that might be running.
     */
    suspend fun backfillOldestMillis(): Long? = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis() / 1000
        val floor = now - Windows.LOOKBACK_FLOOR_SECONDS
        val covered = store.enabledDids().map { coveredFrom(it, now) }
        if (covered.isEmpty() || covered.all { it <= floor }) return@withContext null
        covered.min() * 1000L
    }

    /** What the next tap of load-more would pull, so the label can say how much. */
    suspend fun lookBackPlan(did: String): LookBack = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis() / 1000
        Windows.lookBackPlan(now, coveredFrom(did, now))
    }

    /** Pulls exactly the window [lookBackPlan] described. Returns new rows. */
    suspend fun lookBack(did: String, verify: Boolean = true): Int = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis() / 1000
        val window = Windows.lookBackSpan(now, coveredFrom(did, now)) ?: return@withContext 0
        val added = ingest(did, fetchWindow(did, window.from, window.to), false, verify = verify)
        store.setHistoryStart(did, window.from)
        added
    }

    /**
     * Oldest instant this number is known to be filled back to. A DID migrated
     * from version 1 has no record, so it is treated as the initial window.
     */
    private fun coveredFrom(did: String, now: Long): Long =
        Windows.covered(store.historyStart(did), now)

    /**
     * Stores a window's messages. [fresh] collects the ones that were new and
     * incoming, which is what a notification is for; older history and the first
     * look at a number pass null because they must not buzz.
     */
    private suspend fun ingest(
        did: String,
        messages: List<RemoteMsg>,
        unread: Boolean,
        fresh: MutableList<RemoteMsg>? = null,
        verify: Boolean = true,
        owner: Int? = null,
    ): Int {
        var added = 0
        for (message in messages) {
            val isNew = store.upsertRemote(
                did = did,
                contact = message.contact,
                remoteId = message.remoteId,
                incoming = message.incoming,
                body = message.body,
                media = message.media,
                sentAt = message.sentAt,
                unread = unread && message.incoming,
                carrierStatus = message.carrierStatus,
            )
            if (isNew) {
                added++
                if (message.incoming) fresh?.add(message)
            }
        }
        // The body sweep is one request per message, so it belongs to the background poll, not
        // to the pull that is waiting behind it. Measured 2026-11-28: 216 unchecked messages
        // made an interactive refresh look like a hang.
        if (verify) verifyBodies(did, owner)
        return added
    }

    /**
     * Confirms incoming bodies against the by-id call, once each.
     *
     * The list can return a body with its non-ASCII characters removed, and leaves no mark:
     * a message that was one emoji arrives empty and one that was text plus an emoji arrives
     * as the text alone. Nothing in the stored row says which, so the only reliable check is
     * to ask for the message by id, and the only affordable rule is to ask once per message.
     * `body_checked` records that, so the sweep drains rather than running forever.
     */
    private suspend fun verifyBodies(did: String, owner: Int?) {
        for (id in store.uncheckedIncoming(did, MAX_BODY_BACKFILL)) {
            // A newer pass owns the walk now, and it will not do this sweep itself, so there is
            // nothing to be gained by finishing it here: the next background pass resumes where
            // this one stopped, because a checked body is recorded as it is checked.
            if (!stillOwner(owner)) {
                Log.i(TAG, "body checks stood down for $did, a newer pass is running")
                return
            }
            val full = try {
                api.message(id)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Leave it unchecked: a network failure says nothing about the body.
                continue
            }
            // No answer means the id is not on the server any more, which is still an answer
            // about this row, so it is not asked again.
            if (full != null && full.body.isNotBlank()) {
                store.replaceBody(did, id, full.body)
            }
            store.markBodyChecked(did, id)
        }
    }

    /**
     * One window, halved while the API reports more rows than PAGE_LIMIT will
     * return. Without this a busy window silently loses its overflow, because
     * the cursor still advances past it. from and to are whole days on the
     * wire, so a window one day wide cannot be narrowed any further.
     */
    private suspend fun fetchWindow(
        did: String,
        from: Long,
        to: Long,
        depth: Int = 0,
    ): List<RemoteMsg> {
        val batch = api.fetchMessages(did, from, to, PAGE_LIMIT)
        if (batch.size < PAGE_LIMIT || depth >= MAX_SPLIT_DEPTH) return batch
        if (from >= to || api.sameApiDay(from, to)) return batch
        val (left, right) = Windows.halves(from, to)
        return fetchWindow(did, left.from, left.to, depth + 1) +
            fetchWindow(did, right.from, right.to, depth + 1)
    }

    suspend fun refreshAll(verify: Boolean = true): Int = withContext(Dispatchers.IO) {
        // Taking the walk is what makes a newer pass take over: the older one reads a different
        // owner at its next boundary and stops there. Nothing is cancelled mid-request, so the
        // work a pass already stored stays stored.
        val mine = turn.take()
        beginPass()
        try {
            refreshAllOrThrow(verify, mine)
        } finally {
            endPass()
        }
    }

    private suspend fun refreshAllOrThrow(verify: Boolean, mine: Int): Int {
        val started = System.currentTimeMillis()
        // Discovery belongs here, once, before the numbers are walked: a number added or removed
        // in the portal has to be in the list this pass uses. `refreshMailboxes` used to repeat
        // it a few lines later, which cost a request per pass for nothing.
        discoverDids()
        var added = 0
        for (did in store.enabledDids()) {
            if (!stillOwner(mine)) {
                Log.i(
                    TAG,
                    "a newer pass took over, so this one stopped before $did after $added new",
                )
                return added
            }
            val one = System.currentTimeMillis()
            added += refreshDidOrLog(did, verify, mine)
            Log.i(TAG, "$did took ${System.currentTimeMillis() - one} ms")
        }
        val mailboxes = System.currentTimeMillis()
        // Voicemail polls on the same cadence and in the same pass as texts. The count
        // comes from the mailbox list, which is one request for the whole account, so this
        // does not fetch recordings or even a message list in the background.
        try {
            refreshMailboxes(discover = false)
        } catch (e: CancellationException) {
            throw e
        } catch (fault: Exception) {
            // Same reasoning as above: a failed voicemail poll must not cost the text poll.
            Log.w(TAG, "refresh of the mailboxes failed", fault)
        }
        Log.i(
            TAG,
            "pass took ${System.currentTimeMillis() - started} ms " +
                "(mailboxes ${System.currentTimeMillis() - mailboxes} ms)",
        )
        return added
    }

    /**
     * One thirty-day step behind each number, for the fill that happens on its own.
     *
     * Called from the background poll rather than from a pull: this is the work that makes the
     * history grow over time, and one step per number per pass keeps a pass short. The load-more
     * control runs the same step when somebody wants it sooner.
     */
    suspend fun backfillAll(): Int = withContext(Dispatchers.IO) {
        _backfilling.value = true
        val started = System.currentTimeMillis()
        try {
            val dids = store.enabledDids()
            var added = 0
            for (did in dids) {
                added += try {
                    lookBack(did, verify = true)
                } catch (e: CancellationException) {
                    throw e
                } catch (fault: Exception) {
                    Log.w(TAG, "backfill of $did failed", fault)
                    0
                }
            }
            // Logged like a pass, because a silent fill is what made a doze measurement read as
            // one long poll when it was really three walks with fills in between.
            Log.i(
                TAG,
                "fill of ${dids.size} number(s) took ${System.currentTimeMillis() - started} ms, " +
                    "$added older",
            )
            added
        } finally {
            _backfilling.value = false
        }
    }

    /**
     * The mailboxes whose new count went up since the last poll.
     *
     * A count that fell is somebody reading their voicemail, which is not news. An
     * unchanged count is not news either. Only a rise is, and comparing against what was
     * stored is what keeps a recording from buzzing on every poll forever.
     */
    internal fun risers(before: Map<String, Int>, after: List<MailboxInfo>): List<MailboxInfo> =
        after.filter { (before[it.mailbox] ?: 0) < it.newCount }

    /**
     * Delivers a message the UI has already shown as pending. The API returns the
     * new id, which becomes that row's remote_id, so the next poll dedupes onto it
     * instead of inserting a second copy. A failure removes the pending row and
     * rethrows, so the thread never keeps a message that was never sent.
     */
    suspend fun deliver(did: String, contact: String, body: String, pendingId: Long) =
        deliverPending(did, pendingId) { api.sendSms(did, contact, body) }

    /**
     * Sends one picture, the same way a text is sent.
     *
     * Same contract as [deliver] because the same things can go wrong: the row is already on
     * screen, the API may refuse, and no id may come back. Sharing [deliverPending] is what
     * keeps the two from drifting apart, since a picture that is left pending after a refusal
     * looks exactly like a text that is.
     */
    suspend fun deliverMms(
        did: String,
        contact: String,
        caption: String,
        jpeg: ByteArray,
        pendingId: Long,
    ) = deliverPending(did, pendingId) { api.sendMms(did, contact, caption, jpeg) }

    /**
     * Confirms or removes a row that is already on screen, then refreshes the number.
     *
     * [send] returns the id the API gave the message, or null when it gave none.
     */
    private suspend fun deliverPending(
        did: String,
        pendingId: Long,
        send: suspend () -> Long?,
    ) = withContext(Dispatchers.IO) {
        try {
            val remoteId = send()
            if (remoteId != null) {
                store.confirmPending(pendingId, remoteId)
            } else {
                // No id came back, so this row cannot be matched to the real message.
                // Drop it and let the next poll bring that one in.
                store.deleteMessage(pendingId)
            }
            // The refresh below is a convenience: the row is already confirmed and the
            // server already has the message. Letting its failure reach the catch would
            // delete a message that was sent, put the draft back, and invite a second send
            // that costs money. The next poll fills the thread in anyway.
            try {
                refreshDid(did)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Left to the next poll.
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            store.deleteMessage(pendingId)
            throw e
        }
    }

    private companion object {
        const val PAGE_LIMIT = 100
        const val MAX_SPLIT_DEPTH = 3

        /** Logcat tag for the poll; the voice engine logs under its own. */
        const val TAG = "Sync"
    }
}
