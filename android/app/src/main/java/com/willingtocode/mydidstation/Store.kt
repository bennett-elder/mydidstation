package com.willingtocode.mydidstation

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.File

/** One row per DID, with the counts the main list shows. */
data class DidRow(
    val did: String,
    val total: Int,
    val unread: Int,
    val lastAt: Long,
    val opened: Boolean,
)

/** One row per conversation inside a DID. */
data class ConvRow(
    val id: Long,
    val contact: String,
    val preview: String,
    val unread: Int,
    val lastAt: Long,
)

data class MsgRow(
    val id: Long,
    val incoming: Boolean,
    val body: String,
    val media: List<String>,
    val sentAt: Long,
    val unread: Boolean,
    val pending: Boolean,
    val carrierStatus: String,
)

/** One row per voicemail mailbox, with the counts the mailbox list shows. */
data class MailboxRow(
    val mailbox: String,
    val name: String,
    val newCount: Int,
    val urgent: Int,
    val transcription: Boolean,
    val dids: Int,
)

/** One recording. `date` is a date only, because that is all the API sends. */
data class VoiceMailRow(
    val mailbox: String,
    val messageNum: Int,
    val folder: String,
    val date: String,
    val callerId: String,
    val duration: String,
    val urgent: Boolean,
    val listened: Boolean,
    val transcript: String,
)

/**
 * Raw SQLite, explicit schema, forward-only migrations, no destructive fallback
 * (DECISIONS.md D3, ARCHITECTURE-LESSONS.md 1.7). Dedupe lives in the schema via
 * UNIQUE(did, remote_id), not in application code (1.5).
 */
class Store(context: Context) : SQLiteOpenHelper(context, NAME, null, VERSION) {

    private val lock = Any()

    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE did (
                 did TEXT PRIMARY KEY,
                 enabled INTEGER NOT NULL DEFAULT 0,
                 hidden INTEGER NOT NULL DEFAULT 0,
                 window_end INTEGER NOT NULL DEFAULT 0,
                 history_start INTEGER NOT NULL DEFAULT 0,
                 last_remote_id INTEGER,
                 mailbox TEXT NOT NULL DEFAULT ''
               )"""
        )
        db.execSQL(
            """CREATE TABLE conversation (
                 id INTEGER PRIMARY KEY AUTOINCREMENT,
                 did TEXT NOT NULL REFERENCES did(did) ON DELETE CASCADE,
                 contact TEXT NOT NULL,
                 UNIQUE(did, contact)
               )"""
        )
        db.execSQL(
            """CREATE TABLE message (
                 id INTEGER PRIMARY KEY AUTOINCREMENT,
                 conversation_id INTEGER NOT NULL REFERENCES conversation(id) ON DELETE CASCADE,
                 did TEXT NOT NULL,
                 remote_id INTEGER,
                 contact TEXT NOT NULL,
                 incoming INTEGER NOT NULL,
                 body TEXT NOT NULL DEFAULT '',
                 media1 TEXT NOT NULL DEFAULT '',
                 media2 TEXT NOT NULL DEFAULT '',
                 media3 TEXT NOT NULL DEFAULT '',
                 sent_at INTEGER NOT NULL,
                 unread INTEGER NOT NULL DEFAULT 0,
                 pending INTEGER NOT NULL DEFAULT 0,
                 carrier_status TEXT NOT NULL DEFAULT '',
                 body_checked INTEGER NOT NULL DEFAULT 0,
                 UNIQUE(did, remote_id)
               )"""
        )
        db.execSQL("CREATE INDEX message_conv ON message(conversation_id, sent_at)")
        db.execSQL("CREATE INDEX message_did ON message(did, sent_at)")
        createVoicemailTables(db)
        createVoicemailWindowTable(db)
    }

    /**
     * The voicemail tables, in one place so the fresh-install schema and the migration
     * cannot drift apart.
     */
    /**
     * How far back each mailbox has been filled.
     *
     * A mailbox's coverage cannot be read off the messages it holds: a box with nothing
     * in the last 30 days has no rows at all, and inferring "we have seen nothing" from
     * that would hide load-more on exactly the sparse mailbox that needs it. This mirrors
     * `did.history_start`, which exists for the same reason.
     */
    private fun createVoicemailWindowTable(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE voicemail_window (
                 mailbox TEXT PRIMARY KEY,
                 start INTEGER NOT NULL DEFAULT 0
               )"""
        )
    }

    private fun createVoicemailTables(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE mailbox (
                 mailbox TEXT PRIMARY KEY,
                 name TEXT NOT NULL DEFAULT '',
                 transcription INTEGER NOT NULL DEFAULT 0,
                 new_count INTEGER NOT NULL DEFAULT 0,
                 urgent_count INTEGER NOT NULL DEFAULT 0
               )"""
        )
        createVoicemailTable(db)
        db.execSQL("CREATE INDEX voicemail_mailbox ON voicemail(mailbox, folder)")
    }

    /**
     * One recording per mailbox, folder and number.
     *
     * The API numbers messages per folder, so (mailbox, message_num) was the wrong key: two
     * folders holding the same number are two different recordings and one silently replaced
     * the other. The folder belongs in the key because the audio call is addressed by it.
     */
    private fun createVoicemailTable(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE voicemail (
                 mailbox TEXT NOT NULL,
                 message_num INTEGER NOT NULL,
                 folder TEXT NOT NULL DEFAULT 'INBOX',
                 date TEXT NOT NULL DEFAULT '',
                 callerid TEXT NOT NULL DEFAULT '',
                 duration TEXT NOT NULL DEFAULT '',
                 urgent INTEGER NOT NULL DEFAULT 0,
                 listened INTEGER NOT NULL DEFAULT 0,
                 transcript TEXT NOT NULL DEFAULT '',
                 PRIMARY KEY (mailbox, folder, message_num)
               )"""
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Forward-only. Never drop user data; add migrations as versions grow.
        // Blocks test oldVersion rather than a running counter, so a database
        // several versions behind still runs every step in order.
        if (oldVersion < 2) {
            // v2 fetches nothing for a number until you open it, so each DID has
            // to remember how far back it has been filled. Zero means "not known
            // yet", and the first look-back treats that as the initial window.
            db.execSQL("ALTER TABLE did ADD COLUMN history_start INTEGER NOT NULL DEFAULT 0")
        }
        if (oldVersion < 3) {
            // v3 shows an outgoing message the moment you send it, so a row needs
            // to be able to say "not confirmed by the API yet".
            db.execSQL("ALTER TABLE message ADD COLUMN pending INTEGER NOT NULL DEFAULT 0")
        }
        if (oldVersion < 4) {
            // v4 keeps what the carrier says about the last leg. The poll already
            // fetches it; ignoring it meant a message marked undelivered looked
            // exactly like a delivered one.
            db.execSQL("ALTER TABLE message ADD COLUMN carrier_status TEXT NOT NULL DEFAULT ''")
        }
        if (oldVersion < 5) {
            // v5 records numbers the account cannot message on. They are kept
            // rather than deleted, because deleting a DID cascades to its
            // conversations and messages, and a number can be re-enabled later.
            db.execSQL("ALTER TABLE did ADD COLUMN hidden INTEGER NOT NULL DEFAULT 0")
        }
        if (oldVersion < 6) {
            // v6 holds voicemail, which the API keys by mailbox rather than by DID:
            // several numbers can point at one box, and a box can exist with no number
            // pointing at it. The column on `did` is reference only, kept so a mailbox
            // row can say how many numbers feed it.
            db.execSQL("ALTER TABLE did ADD COLUMN mailbox TEXT NOT NULL DEFAULT ''")
            createVoicemailTables(db)
        }
        if (oldVersion < 7) {
            // v7 remembers how far back each mailbox has been filled, so load-more can
            // step past the window even when the box returned nothing inside it.
            createVoicemailWindowTable(db)
        }
        if (oldVersion < 8) {
            // v8 puts the folder in the key. SQLite cannot alter a primary key, so the table
            // is rebuilt: rename, create the new shape, copy, drop, and recreate the index
            // under its old name once the renamed table has taken its own away. Every row
            // survives, and the copy cannot break the stricter new key because the old one
            // allowed fewer duplicates, not more.
            db.execSQL("ALTER TABLE voicemail RENAME TO voicemail_v7")
            createVoicemailTable(db)
            db.execSQL(
                """INSERT INTO voicemail (mailbox, folder, message_num, date, callerid,
                                         duration, urgent, listened, transcript)
                   SELECT mailbox, folder, message_num, date, callerid, duration, urgent,
                          listened, transcript
                     FROM voicemail_v7"""
            )
            db.execSQL("DROP TABLE voicemail_v7")
            db.execSQL("CREATE INDEX IF NOT EXISTS voicemail_mailbox ON voicemail(mailbox, folder)")
        }
        if (oldVersion < 9) {
            // v9 records whether an incoming message's body has been confirmed against the
            // by-id call. The list can return a body with its non-ASCII characters removed,
            // which is invisible to any check on the text itself: "hello" with an emoji
            // arrives as "hello ". So each incoming message is confirmed once and the column
            // remembers that, instead of the app asking again on every poll.
            db.execSQL("ALTER TABLE message ADD COLUMN body_checked INTEGER NOT NULL DEFAULT 0")
        }
        if (oldVersion < 10) {
            // v10 clears every verification flag. v9 accepted the first row of a by-id answer
            // without checking which message it described, so any row verified under that
            // rule may hold another message's text — and because it was marked checked, no
            // later pass would look at it again. One re-check each repairs the damage.
            db.execSQL("UPDATE message SET body_checked = 0")
        }
        if (oldVersion < 11) {
            // v11 removes the country code the API puts in front of a short code contact,
            // and repairs the conversations already keyed with it.
            rekeyShortCodes(db)
        }
    }

    /** One conversation whose contact still carries the country code. */
    private data class StaleContact(
        val id: Long,
        val did: String,
        val from: String,
        val to: String,
    )

    /**
     * v11: a short code has no country code in front of it.
     *
     * The API reports a five or six digit sender as a NANP number, so the code `89866`
     * arrived as `189866`, and was stored, shown, and replied to as a destination that does
     * not exist. The carrier answered `malformed-invalid-to-number`.
     *
     * Two shapes need repairing. A conversation keyed `189866` with nothing beside it is
     * renamed. A conversation keyed `189866` that also has a `89866` neighbour is merged
     * into the neighbour, because the user has replied to both spellings at different times
     * and the history belongs in one place.
     *
     * The rule itself is frozen in [Migrations.stripCountryCodeV11]: a migration has to keep
     * doing what it did on the day it shipped, even after the live rule learns something new.
     */
    private fun rekeyShortCodes(db: SQLiteDatabase) {
        val stale = mutableListOf<StaleContact>()
        db.rawQuery("SELECT id, did, contact FROM conversation WHERE contact LIKE '1%'", null)
            .use { c ->
                while (c.moveToNext()) {
                    val contact = c.getString(2)
                    val fixed = Migrations.stripCountryCodeV11(contact)
                    if (fixed != contact) {
                        stale.add(StaleContact(c.getLong(0), c.getString(1), contact, fixed))
                    }
                }
            }
        for (row in stale) {
            val existing = db.rawQuery(
                "SELECT id FROM conversation WHERE did = ? AND contact = ?",
                arrayOf(row.did, row.to),
            ).use { if (it.moveToFirst()) it.getLong(0) else null }
            if (existing == null) {
                db.execSQL(
                    "UPDATE conversation SET contact = ? WHERE id = ?",
                    arrayOf<Any>(row.to, row.id),
                )
            } else {
                // Messages move before the old conversation goes: the foreign key from
                // message to conversation cascades on delete, so deleting first would take
                // the history with it.
                db.execSQL(
                    "UPDATE message SET conversation_id = ? WHERE conversation_id = ?",
                    arrayOf<Any>(existing, row.id),
                )
                db.execSQL("DELETE FROM conversation WHERE id = ?", arrayOf<Any>(row.id))
            }
            db.execSQL(
                "UPDATE message SET contact = ? WHERE did = ? AND contact = ?",
                arrayOf<Any>(row.to, row.did, row.from),
            )
        }
    }

    /**
     * Record a discovered number. A number the account cannot message on is kept
     * but marked hidden, so it disappears from the list without losing whatever
     * history it already had, and it comes back if SMS is enabled again.
     */
    fun putDid(did: String, hidden: Boolean = false, mailbox: String = "") = synchronized(lock) {
        val flag = if (hidden) 1 else 0
        val values = ContentValues().apply {
            put("did", did)
            put("enabled", 0)
            put("hidden", flag)
            put("mailbox", mailbox)
        }
        writableDatabase.insertWithOnConflict("did", null, values, SQLiteDatabase.CONFLICT_IGNORE)
        // Existing rows must not lose their enrolled state, but the rest can change as the
        // account is reconfigured, so patch those columns alone. The mailbox is patched
        // even when empty: the API is the authority on where a number routes.
        val patch = ContentValues().apply {
            put("hidden", flag)
            put("mailbox", mailbox)
        }
        writableDatabase.update("did", patch, "did = ?", arrayOf(did))
    }

    /** Records a mailbox and the counts getVoicemails reports for it. */
    fun putMailbox(
        mailbox: String,
        name: String,
        newCount: Int,
        urgent: Int,
        transcription: Boolean,
    ) = synchronized(lock) {
        val values = ContentValues().apply {
            put("mailbox", mailbox)
            put("name", name)
            put("new_count", newCount)
            put("urgent_count", urgent)
            put("transcription", if (transcription) 1 else 0)
        }
        writableDatabase.insertWithOnConflict(
            "mailbox", null, values, SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    /** Which mailbox a number is routed to. Several may share one, and none may exist. */
    fun setDidMailbox(did: String, mailbox: String) = synchronized(lock) {
        val values = ContentValues().apply { put("mailbox", mailbox) }
        writableDatabase.update("did", values, "did = ?", arrayOf(did))
    }

    /** Records one recording, keyed by mailbox and message number. */
    fun putVoicemail(
        mailbox: String,
        messageNum: Int,
        folder: String,
        date: String,
        callerId: String,
        duration: String,
        urgent: Boolean,
        listened: Boolean,
    ) = synchronized(lock) {
        val values = ContentValues().apply {
            put("mailbox", mailbox)
            put("message_num", messageNum)
            put("folder", folder)
            put("date", date)
            put("callerid", callerId)
            put("duration", duration)
            put("urgent", if (urgent) 1 else 0)
            put("listened", if (listened) 1 else 0)
        }
        // Insert, and on a known recording update only the columns the server owns. REPLACE
        // would delete the row and reinsert it, which silently emptied `transcript` on every
        // refresh, and it is not what a refresh means.
        val db = writableDatabase
        val inserted = db.insertWithOnConflict(
            "voicemail", null, values, SQLiteDatabase.CONFLICT_IGNORE,
        )
        if (inserted == -1L) {
            db.update(
                "voicemail",
                values,
                "mailbox = ? AND folder = ? AND message_num = ?",
                arrayOf(mailbox, folder, messageNum.toString()),
            )
        }
    }

    /**
     * Drops rows inside a fetched window that the server no longer reports.
     *
     * A recording that moves between folders is a different key now, and one deleted on the
     * server simply stops appearing; both leave a stale row behind unless the window is
     * reconciled. Only rows dated inside the window are candidates, so history outside the
     * fetched range is never touched. Returns how many went.
     */
    fun reconcileVoicemails(
        mailbox: String,
        fromDate: String,
        toDate: String,
        seen: Set<Pair<String, Int>>,
    ): Int = synchronized(lock) {
        val stale = mutableListOf<Pair<String, Int>>()
        readableDatabase.rawQuery(
            """SELECT folder, message_num FROM voicemail
                WHERE mailbox = ? AND date BETWEEN ? AND ?""",
            arrayOf(mailbox, fromDate, toDate),
        ).use { c ->
            while (c.moveToNext()) {
                val key = c.getString(0) to c.getInt(1)
                if (key !in seen) stale += key
            }
        }
        stale.forEach {
            writableDatabase.delete(
                "voicemail",
                "mailbox = ? AND folder = ? AND message_num = ?",
                arrayOf(mailbox, it.first, it.second.toString()),
            )
        }
        stale.size
    }

    /**
     * Fills in a body the list did not carry.
     *
     * Used once per incoming message, because the list can strip non-ASCII characters from a
     * body without leaving any trace that it did. Only ever fills a blank column, so a repeat
     * call cannot replace text with nothing.
     */
    fun updateBody(did: String, remoteId: Long, body: String) = synchronized(lock) {
        if (body.isBlank()) return@synchronized
        val values = ContentValues().apply { put("body", body) }
        writableDatabase.update(
            "message",
            values,
            "did = ? AND remote_id = ? AND (body IS NULL OR body = '')",
            arrayOf(did, remoteId.toString()),
        )
    }

    /** Replaces a body outright, for when the by-id call is the better copy. */
    fun replaceBody(did: String, remoteId: Long, body: String) = synchronized(lock) {
        if (body.isBlank()) return@synchronized
        val values = ContentValues().apply { put("body", body) }
        writableDatabase.update(
            "message",
            values,
            "did = ? AND remote_id = ?",
            arrayOf(did, remoteId.toString()),
        )
    }

    /** Notes that this message's body has been confirmed against the by-id call. */
    fun markBodyChecked(did: String, remoteId: Long) = synchronized(lock) {
        val values = ContentValues().apply { put("body_checked", 1) }
        writableDatabase.update(
            "message",
            values,
            "did = ? AND remote_id = ?",
            arrayOf(did, remoteId.toString()),
        )
    }

    /**
     * Incoming messages whose body has never been confirmed, newest first.
     *
     * The by-id check is worth one request per message and no more, so the sweep works
     * through these a few at a time and the column stops it coming back to the same row.
     */
    fun uncheckedIncoming(did: String, limit: Int): List<Long> = synchronized(lock) {
        val out = mutableListOf<Long>()
        readableDatabase.rawQuery(
            """SELECT remote_id FROM message
                WHERE did = ? AND incoming = 1 AND body_checked = 0 AND remote_id IS NOT NULL
                ORDER BY sent_at DESC LIMIT ?""",
            arrayOf(did, limit.toString()),
        ).use { c ->
            while (c.moveToNext()) out.add(c.getLong(0))
        }
        out
    }

    /** Stores a transcript against the exact recording it belongs to. */
    fun setVoicemailTranscript(
        mailbox: String,
        folder: String,
        messageNum: Int,
        text: String,
    ) = synchronized(lock) {
        val values = ContentValues().apply { put("transcript", text) }
        writableDatabase.update(
            "voicemail",
            values,
            "mailbox = ? AND folder = ? AND message_num = ?",
            arrayOf(mailbox, folder, messageNum.toString()),
        )
    }

    /** One mailbox's recordings, newest first. The API gives a date and no time. */
    /**
     * Sets the listened flag on one recording.
     *
     * Only the flag. The provider moves a message between INBOX and Old when it is marked, and
     * that move is the server's to make: it arrives with the next fetch rather than being invented
     * here, which keeps the row's identity honest.
     */
    fun setVoicemailListened(
        mailbox: String,
        folder: String,
        messageNum: Int,
        listened: Boolean,
    ) = synchronized(lock) {
        val values = ContentValues().apply { put("listened", if (listened) 1 else 0) }
        writableDatabase.update(
            "voicemail",
            values,
            "mailbox = ? AND folder = ? AND message_num = ?",
            arrayOf(mailbox, folder, messageNum.toString()),
        )
    }

    fun voicemails(mailbox: String): List<VoiceMailRow> = synchronized(lock) {
        val sql = """
            SELECT mailbox, message_num, folder, date, callerid, duration, urgent,
                   listened, transcript
              FROM voicemail
             WHERE mailbox = ?
             ORDER BY date DESC, message_num DESC
        """
        val out = mutableListOf<VoiceMailRow>()
        readableDatabase.rawQuery(sql, arrayOf(mailbox)).use { c ->
            while (c.moveToNext()) {
                out.add(
                    VoiceMailRow(
                        mailbox = c.getString(0),
                        messageNum = c.getInt(1),
                        folder = c.getString(2),
                        date = c.getString(3),
                        callerId = c.getString(4),
                        duration = c.getString(5),
                        urgent = c.getInt(6) == 1,
                        listened = c.getInt(7) == 1,
                        transcript = c.getString(8),
                    )
                )
            }
        }
        out
    }

    /** Mailboxes for the voicemail tab, busiest first, with how many numbers feed each. */
    fun mailboxes(): List<MailboxRow> = synchronized(lock) {
        val sql = """
            SELECT b.mailbox, b.name, b.new_count, b.urgent_count, b.transcription,
                   (SELECT COUNT(*) FROM did d WHERE d.mailbox = b.mailbox) AS dids
              FROM mailbox b
             ORDER BY b.new_count DESC, b.mailbox ASC
        """
        val out = mutableListOf<MailboxRow>()
        readableDatabase.rawQuery(sql, null).use { c ->
            while (c.moveToNext()) {
                out.add(
                    MailboxRow(
                        mailbox = c.getString(0),
                        name = c.getString(1),
                        newCount = c.getInt(2),
                        urgent = c.getInt(3),
                        transcription = c.getInt(4) == 1,
                        dids = c.getInt(5),
                    )
                )
            }
        }
        out
    }

    /** Opening a number enrols it: from here it is polled and its counts shown. */
    fun markOpened(did: String) = synchronized(lock) {
        val values = ContentValues().apply { put("enabled", 1) }
        writableDatabase.update("did", values, "did = ?", arrayOf(did))
    }

    fun enabledDids(): List<String> = synchronized(lock) {
        val out = mutableListOf<String>()
        readableDatabase.rawQuery(
            "SELECT did FROM did WHERE enabled = 1 AND hidden = 0 ORDER BY did", null,
        ).use { c -> while (c.moveToNext()) out.add(c.getString(0)) }
        out
    }

    /**
     * The numbers whose voicemail lands in [mailbox].
     *
     * The routing is the provider's, read during discovery and stored on the `did` row, so this
     * is a local read rather than another request. Empty means nothing is routed there, which is
     * a normal state after the account is rearranged in the portal.
     */
    fun didsInMailbox(mailbox: String): List<String> = synchronized(lock) {
        val out = mutableListOf<String>()
        readableDatabase.rawQuery(
            "SELECT did FROM did WHERE mailbox = ? ORDER BY did",
            arrayOf(mailbox),
        ).use { c -> while (c.moveToNext()) out.add(c.getString(0)) }
        out
    }

    fun didsWithCounts(): List<DidRow> = synchronized(lock) {
        val sql = """
            SELECT d.did,
                   (SELECT COUNT(*) FROM message m WHERE m.did = d.did) AS total,
                   (SELECT COUNT(*) FROM message m WHERE m.did = d.did AND m.unread = 1) AS unread,
                   (SELECT COALESCE(MAX(m.sent_at), 0) FROM message m WHERE m.did = d.did) AS last_at,
                   d.enabled AS opened
              FROM did d
             WHERE d.hidden = 0
             ORDER BY last_at DESC, d.did ASC
        """
        val out = mutableListOf<DidRow>()
        readableDatabase.rawQuery(sql, null).use { c ->
            while (c.moveToNext()) {
                out.add(
                    DidRow(
                        did = c.getString(0),
                        total = c.getInt(1),
                        unread = c.getInt(2),
                        lastAt = c.getLong(3),
                        opened = c.getInt(4) == 1,
                    )
                )
            }
        }
        out
    }

    /** How many messages are stored, for the reset row to say what it will delete. */
    fun messageCount(): Int = synchronized(lock) {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM message", null).use {
            if (it.moveToFirst()) it.getInt(0) else 0
        }
    }

    /**
     * Bytes the message store occupies on disk, including its write-ahead log.
     *
     * One file plus two sidecars, and the log can be the largest of the three while a poll is
     * writing. Stored text is cheap next to audio, which is why the Storage rows are counted
     * separately rather than added up.
     */
    fun databaseSizeBytes(): Long = synchronized(lock) {
        val main = File(readableDatabase.path)
        main.length() + File("${main.path}-wal").length() + File("${main.path}-shm").length()
    }

    /**
     * Empties the message store and forgets how far each number was filled.
     *
     * Credentials, chosen numbers and every other setting live elsewhere and are untouched, so
     * this is the reset that does not cost a login. The next open does a fresh first window and
     * the fill starts again from there.
     */
    fun clearMessages() = synchronized(lock) {
        writableDatabase.beginTransaction()
        try {
            writableDatabase.delete("message", null, null)
            writableDatabase.delete("conversation", null, null)
            writableDatabase.execSQL(
                "UPDATE did SET window_end = 0, history_start = 0, last_remote_id = NULL",
            )
            writableDatabase.setTransactionSuccessful()
        } finally {
            writableDatabase.endTransaction()
        }
    }

    fun windowEnd(did: String): Long = synchronized(lock) {
        readableDatabase.rawQuery("SELECT window_end FROM did WHERE did = ?", arrayOf(did)).use {
            if (it.moveToFirst()) it.getLong(0) else 0L
        }
    }

    fun setWindowEnd(did: String, end: Long) = synchronized(lock) {
        val values = ContentValues().apply { put("window_end", end) }
        writableDatabase.update("did", values, "did = ?", arrayOf(did))
    }

    /** Oldest instant this DID has been filled back to. Zero means not known. */
    fun historyStart(did: String): Long = synchronized(lock) {
        readableDatabase.rawQuery("SELECT history_start FROM did WHERE did = ?", arrayOf(did)).use {
            if (it.moveToFirst()) it.getLong(0) else 0L
        }
    }

    fun setHistoryStart(did: String, start: Long) = synchronized(lock) {
        val values = ContentValues().apply { put("history_start", start) }
        writableDatabase.update("did", values, "did = ?", arrayOf(did))
    }

    /** How far back this mailbox has been filled. Zero means never filled. */
    fun voicemailWindowStart(mailbox: String): Long = synchronized(lock) {
        readableDatabase
            .rawQuery("SELECT start FROM voicemail_window WHERE mailbox = ?", arrayOf(mailbox))
            .use { if (it.moveToFirst()) it.getLong(0) else 0L }
    }

    fun setVoicemailWindowStart(mailbox: String, start: Long) = synchronized(lock) {
        val values = ContentValues().apply {
            put("mailbox", mailbox)
            put("start", start)
        }
        writableDatabase.insertWithOnConflict(
            "voicemail_window",
            null,
            values,
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    fun conversationId(did: String, contact: String): Long = synchronized(lock) {
        readableDatabase.rawQuery(
            "SELECT id FROM conversation WHERE did = ? AND contact = ?",
            arrayOf(did, contact),
        ).use { c -> if (c.moveToFirst()) c.getLong(0) else 0L }
    }

    /** Create the conversation row if it is missing; used when composing. */
    fun ensureConversation(did: String, contact: String): Long = synchronized(lock) {
        ensureConversation(writableDatabase, did, contact)
    }

    private fun ensureConversation(db: SQLiteDatabase, did: String, contact: String): Long {
        val existing = db.rawQuery(
            "SELECT id FROM conversation WHERE did = ? AND contact = ?",
            arrayOf(did, contact),
        ).use { c -> if (c.moveToFirst()) c.getLong(0) else 0L }
        if (existing != 0L) return existing
        val values = ContentValues().apply {
            put("did", did)
            put("contact", contact)
        }
        return db.insert("conversation", null, values)
    }

    /**
     * Insert one API message, or refresh its carrier status if we already have it.
     * Returns true if the row was new (dedupe via UNIQUE(did, remote_id)).
     */
    fun upsertRemote(
        did: String,
        contact: String,
        remoteId: Long?,
        incoming: Boolean,
        body: String,
        media: List<String>,
        sentAt: Long,
        unread: Boolean,
        carrierStatus: String,
    ): Boolean = synchronized(lock) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val convId = ensureConversation(db, did, contact)
            val values = ContentValues().apply {
                put("conversation_id", convId)
                put("did", did)
                if (remoteId != null) put("remote_id", remoteId)
                put("contact", contact)
                put("incoming", if (incoming) 1 else 0)
                put("body", body)
                put("media1", media.getOrNull(0) ?: "")
                put("media2", media.getOrNull(1) ?: "")
                put("media3", media.getOrNull(2) ?: "")
                put("sent_at", sentAt)
                put("unread", if (unread) 1 else 0)
                put("carrier_status", carrierStatus)
            }
            val row = db.insertWithOnConflict(
                "message", null, values, SQLiteDatabase.CONFLICT_IGNORE,
            )
            if (row == -1L && remoteId != null) {
                // The row exists, but the status moves over time: queued becomes
                // undelivered or delivered. Refresh only that column, so a repeat
                // poll cannot undo anything else, such as a read flag.
                val patch = ContentValues().apply { put("carrier_status", carrierStatus) }
                db.update(
                    "message", patch, "did = ? AND remote_id = ?",
                    arrayOf(did, remoteId.toString()),
                )
                // A picture sent from this app starts life as a pending row with no media,
                // because the file is local until the server has it. The server's copy is
                // the row the poll brings back, so the attachment columns are filled when
                // they are empty. Only when they are empty: a stored URL is not replaced by
                // a later answer, which keeps a repeat poll from churning the row.
                if (media.isNotEmpty()) {
                    val fill = ContentValues().apply {
                        put("media1", media.getOrNull(0) ?: "")
                        put("media2", media.getOrNull(1) ?: "")
                        put("media3", media.getOrNull(2) ?: "")
                    }
                    db.update(
                        "message", fill,
                        "did = ? AND remote_id = ? AND media1 = '' AND media2 = '' AND media3 = ''",
                        arrayOf(did, remoteId.toString()),
                    )
                }
            }
            db.setTransactionSuccessful()
            row != -1L
        } finally {
            db.endTransaction()
        }
    }

    fun conversations(did: String): List<ConvRow> = synchronized(lock) {
        val sql = """
            SELECT c.id, c.contact,
                   COALESCE((SELECT body FROM message m2 WHERE m2.conversation_id = c.id
                              ORDER BY m2.sent_at DESC LIMIT 1), '') AS preview,
                   (SELECT COUNT(*) FROM message m3 WHERE m3.conversation_id = c.id
                     AND m3.unread = 1) AS unread,
                   COALESCE((SELECT MAX(m4.sent_at) FROM message m4
                              WHERE m4.conversation_id = c.id), 0) AS last_at
              FROM conversation c
             WHERE c.did = ?
             ORDER BY last_at DESC, c.contact ASC
        """
        val out = mutableListOf<ConvRow>()
        readableDatabase.rawQuery(sql, arrayOf(did)).use { c ->
            while (c.moveToNext()) {
                out.add(
                    ConvRow(
                        id = c.getLong(0),
                        contact = c.getString(1),
                        preview = c.getString(2),
                        unread = c.getInt(3),
                        lastAt = c.getLong(4),
                    )
                )
            }
        }
        out
    }

    fun messages(conversationId: Long): List<MsgRow> = synchronized(lock) {
        val out = mutableListOf<MsgRow>()
        readableDatabase.rawQuery(
            """SELECT id, incoming, body, media1, media2, media3, sent_at, unread, pending, carrier_status
                 FROM message WHERE conversation_id = ? ORDER BY sent_at ASC, id ASC""",
            arrayOf(conversationId.toString()),
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    MsgRow(
                        id = c.getLong(0),
                        incoming = c.getInt(1) == 1,
                        body = c.getString(2),
                        media = listOf(c.getString(3), c.getString(4), c.getString(5))
                            .filter { it.isNotEmpty() },
                        sentAt = c.getLong(6),
                        unread = c.getInt(7) == 1,
                        pending = c.getInt(8) == 1,
                        carrierStatus = c.getString(9),
                    )
                )
            }
        }
        out
    }

    fun markConversationRead(conversationId: Long) = synchronized(lock) {
        writableDatabase.execSQL(
            "UPDATE message SET unread = 0 WHERE conversation_id = ?",
            arrayOf(conversationId),
        )
    }

    /**
     * An outgoing message, stored before the API has seen it, so the thread can
     * show it immediately. Returns the row id to confirm or delete later.
     */
    fun insertPending(did: String, contact: String, body: String, sentAt: Long): Long =
        synchronized(lock) {
            val db = writableDatabase
            db.beginTransaction()
            try {
                val convId = ensureConversation(db, did, contact)
                val values = ContentValues().apply {
                    put("conversation_id", convId)
                    put("did", did)
                    put("contact", contact)
                    put("incoming", 0)
                    put("body", body)
                    put("sent_at", sentAt)
                    put("unread", 0)
                    put("pending", 1)
                }
                val id = db.insert("message", null, values)
                db.setTransactionSuccessful()
                id
            } finally {
                db.endTransaction()
            }
        }

    /**
     * The API accepted the message and returned its id. Writing that id means the
     * next poll's upsert collides with this row instead of adding a second copy.
     */
    fun confirmPending(id: Long, remoteId: Long) = synchronized(lock) {
        val values = ContentValues().apply {
            put("remote_id", remoteId)
            put("pending", 0)
        }
        writableDatabase.update("message", values, "id = ?", arrayOf(id.toString()))
    }

    fun deleteMessage(id: Long) = synchronized(lock) {
        writableDatabase.delete("message", "id = ?", arrayOf(id.toString()))
    }

    /** A send that never finished should not sit there saying it is sending. */
    fun dropStalePending(olderThan: Long) = synchronized(lock) {
        writableDatabase.delete("message", "pending = 1 AND sent_at < ?", arrayOf(olderThan.toString()))
    }

    private companion object {
        const val NAME = "mydidstation.db"
        const val VERSION = 11
    }
}
