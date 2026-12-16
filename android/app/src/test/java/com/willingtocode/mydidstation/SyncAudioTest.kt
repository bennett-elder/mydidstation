package com.willingtocode.mydidstation

import android.app.Application
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The retry around one recording's download.
 *
 * A real account answers `data: "false"` instead of audio for a recording it cannot serve
 * at that moment, and the same request a moment later works. Both halves are tested here:
 * that the second attempt is what produces the file, and that giving up says how many
 * attempts were made rather than pretending the payload was the only problem.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SyncAudioTest {

    private lateinit var server: MockWebServer

    private class FakeSettings(private val url: String) : ApiSettings {
        override fun credentials() = "user@example.com" to "secret"
        override fun endpoint() = url
    }

    @Before
    fun start() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun stop() {
        server.shutdown()
    }

    private fun sync(): Sync {
        val context = RuntimeEnvironment.getApplication()
        context.deleteDatabase("mydidstation.db")
        val api = VoipMs(FakeSettings(server.url("/rest.php").toString()))
        return Sync(Store(context), api, Notifier { _, _, _, _ -> })
    }

    private fun cache(): VoicemailCache =
        VoicemailCache(RuntimeEnvironment.getApplication().cacheDir)

    /** The word the API sends when it cannot serve the audio right now. */
    private fun notReady(): MockResponse = MockResponse().setBody(
        """{"status":"success","message":{"mailbox":"1001","folder":"INBOX",""" +
            """"message_num":7,"data":"false"}}"""
    )

    /** A folder that answers with nothing in it. */
    private fun empty(): MockResponse = MockResponse().setBody(
        """{"status":"success","messages":[]}"""
    )

    /** The folders one mailbox reports. */
    private fun folders(vararg names: String): MockResponse = MockResponse().setBody(
        names.joinToString(prefix = """{"status":"success","folders":[""", postfix = "]}") {
            """{"value":"$it","description":"$it"}"""
        }
    )

    private fun audio(): MockResponse {
        val bytes = byteArrayOf(0x49, 0x44, 0x33, 0x04)
        val encoded = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
        return MockResponse().setBody(
            """{"status":"success","message":{"mailbox":"1001","folder":"INBOX",""" +
                """"message_num":7,"data":"$encoded"}}"""
        )
    }

    /**
     * The listing the download resolves its identity against.
     *
     * The number a list reports is a slot the provider reuses, so the download asks the folder
     * for the message by date and caller first and only then fetches the audio.
     */
    private fun listing(
        number: Int,
        date: String = "2026-01-30 12:34:56",
        caller: String = "5551234567",
    ): MockResponse = MockResponse().setBody(
        """{"status":"success","messages":[{"mailbox":"1001","folder":"INBOX",""" +
            """"message_num":$number,"date":"$date",""" +
            """"callerid":"$caller","duration":"00:00:01","urgent":"no",""" +
            """"listened":"no"}]}"""
    )

    /** The row the screen would have drawn for that message. */
    private fun recorded(
        number: Int,
        date: String = "2026-01-30 12:34:56",
        caller: String = "5551234567",
    ) = VoiceMailRow(
        mailbox = "1001",
        messageNum = number,
        folder = "INBOX",
        date = date,
        callerId = caller,
        duration = "00:00:01",
        urgent = false,
        listened = false,
        transcript = "",
    )

    @Test
    fun `a recording that answers with a word is fetched on the next attempt`() = runBlocking {
        server.enqueue(listing(7))
        server.enqueue(notReady())
        server.enqueue(audio())
        val file = sync().voicemailAudioFile(cache(), recorded(7))
        assertEquals("one listing, then the audio on its second ask", 3, server.requestCount)
        assertTrue("nothing was written", file.isFile && file.length() > 0)
        assertEquals(4L, file.length())
    }

    @Test
    fun `giving up names the attempt count`() = runBlocking {
        server.enqueue(listing(7))
        repeat(VOICEMAIL_AUDIO_ATTEMPTS) { server.enqueue(notReady()) }
        val failure = runCatching { sync().voicemailAudioFile(cache(), recorded(7)) }
            .exceptionOrNull()
        assertNotNull("a recording that never arrives has to fail", failure)
        assertTrue(
            "attempt count missing from '${failure?.message}'",
            failure?.message.orEmpty().contains("gave up after ${VOICEMAIL_AUDIO_ATTEMPTS} attempts"),
        )
        assertEquals(1 + VOICEMAIL_AUDIO_ATTEMPTS, server.requestCount)
    }

    @Test
    fun `a cached recording is never fetched again`() = runBlocking {
        server.enqueue(listing(7))
        server.enqueue(audio())
        val sync = sync()
        sync.voicemailAudioFile(cache(), recorded(7))
        sync.voicemailAudioFile(cache(), recorded(7))
        assertEquals("the second tap should come off disk", 2, server.requestCount)
    }

    @Test
    fun `a reused slot is resolved to the number the folder reports now`() = runBlocking {
        // The row says 7; the folder now calls the same message 9, because a deletion reused 7
        // for something else. Asking for 7 would fetch another person's audio.
        server.enqueue(listing(9))
        server.enqueue(audio())
        sync().voicemailAudioFile(cache(), recorded(7))

        val first = server.takeRequest().body.readUtf8()
        val second = server.takeRequest().body.readUtf8()
        assertTrue("the first call should be the listing", first.contains("getVoicemailMessages"))
        assertTrue(
            "the audio should be asked for by the number the folder reported, got: $second",
            second.contains("getVoicemailMessageFile") && second.contains("\r\n\r\n9\r\n"),
        )
    }

    @Test
    fun `a message no folder lists is refused instead of fetched`() = runBlocking {
        // INBOX answers, with a message that is not this one, and the other folders are empty,
        // so the message is really gone. The slot the row carries may name somebody else's
        // message by now, so nothing should be fetched with it.
        server.enqueue(listing(9, date = "2026-01-31 08:00:00", caller = "5559998888"))
        server.enqueue(empty())
        server.enqueue(empty())
        server.enqueue(folders("INBOX", "Old", "Urgent"))
        val failure = runCatching { sync().voicemailAudioFile(cache(), recorded(7)) }
            .exceptionOrNull()

        assertNotNull("a message no folder lists cannot be fetched", failure)
        assertTrue(
            "the reason should name the folder search, got '${failure?.message}'",
            failure?.message.orEmpty().contains("not in any mailbox folder"),
        )
        assertEquals("three folders and the folder list, no audio", 4, server.requestCount)
        assertTrue(
            "a refused fetch should leave nothing behind",
            !VoicemailCache(RuntimeEnvironment.getApplication().cacheDir)
                .file("1001", "2026-01-30 12:34:56", "5551234567")
                .exists(),
        )
    }

    @Test
    fun `a folder the mailbox reports is swept before the message is called gone`() = runBlocking {
        // The three names this app knows carry nothing, and the mailbox says it has a fourth. A
        // message in it is the one case where saying "not in any folder" would be wrong.
        server.enqueue(listing(9, date = "2026-01-31 08:00:00", caller = "5559998888"))
        server.enqueue(empty())
        server.enqueue(empty())
        server.enqueue(folders("INBOX", "Old", "Urgent", "Saved"))
        server.enqueue(listing(5))
        server.enqueue(audio())
        val file = sync().voicemailAudioFile(cache(), recorded(7))

        assertTrue("the audio should arrive", file.isFile)
        val asked = generateSequence {
            server.takeRequest(50, java.util.concurrent.TimeUnit.MILLISECONDS)
        }.map { it.body.readUtf8() }.toList()
        assertTrue(
            "the mailbox should be asked for its folders",
            asked.any { it.contains("getVoicemailFolders") },
        )
        assertTrue("the fourth folder should be swept", asked.any { it.contains("\r\n\r\nSaved\r\n") })
        assertTrue(
            "the audio should come from the number that folder reports, got: ${asked.last()}",
            asked.last().contains("getVoicemailMessageFile") &&
                asked.last().contains("\r\n\r\n5\r\n"),
        )
    }

    @Test
    fun `a folder list that will not answer leaves the message unresolved`() = runBlocking {
        server.enqueue(listing(9, date = "2026-01-31 08:00:00", caller = "5559998888"))
        server.enqueue(empty())
        server.enqueue(empty())
        repeat(2) { server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START)) }
        val failure = runCatching { sync().voicemailAudioFile(cache(), recorded(7)) }
            .exceptionOrNull()

        assertNotNull("a mailbox that will not list its folders cannot resolve", failure)
        assertTrue(
            "the reason should not claim the message is gone, got '${failure?.message}'",
            failure?.message.orEmpty().contains("could not be read"),
        )
    }

    @Test
    fun `the folder list is not asked when a known folder carries the message`() = runBlocking {
        server.enqueue(listing(7))
        server.enqueue(audio())
        sync().voicemailAudioFile(cache(), recorded(7))
        val asked = generateSequence {
            server.takeRequest(50, java.util.concurrent.TimeUnit.MILLISECONDS)
        }.map { it.body.readUtf8() }.toList()

        assertEquals("one listing and the audio, nothing else", 2, asked.size)
        assertTrue(
            "the folder list is a fallback and must not cost a read on the normal path",
            asked.none { it.contains("getVoicemailFolders") },
        )
    }

    @Test
    fun `folders that all answer empty are unreadable, not proof the message is gone`() = runBlocking {
        // Measured 2026-11-29: a mailbox holding 69 messages answered `folder INBOX` with no
        // rows while the API was stalling. Saying the recording no longer exists would be a lie.
        repeat(3) { server.enqueue(empty()) }
        server.enqueue(folders("INBOX", "Old", "Urgent"))
        val failure = runCatching { sync().voicemailAudioFile(cache(), recorded(7)) }
            .exceptionOrNull()

        assertNotNull("an unreadable mailbox cannot produce audio", failure)
        assertTrue(
            "the reason should say the mailbox could not be read, got '${failure?.message}'",
            failure?.message.orEmpty().contains("could not be read"),
        )
        assertEquals("three folders and the folder list, no audio", 4, server.requestCount)
    }

    @Test
    fun `a folder that will not answer is not taken as absence`() = runBlocking {
        // A connection that dies rather than an HTTP code: a 522 is retried by the client, and
        // what is being tested is the sweep giving up on a folder that cannot be read.
        repeat(4) { server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START)) }
        val failure = runCatching { sync().voicemailAudioFile(cache(), recorded(7)) }
            .exceptionOrNull()

        assertNotNull("a stalled folder cannot produce audio", failure)
        assertTrue(
            "the reason should not claim the message is gone, got '${failure?.message}'",
            failure?.message.orEmpty().contains("could not be read"),
        )
        val asked = generateSequence {
            server.takeRequest(50, java.util.concurrent.TimeUnit.MILLISECONDS)
        }.map { it.body.readUtf8() }.toList()
        assertTrue(
            "the sweep should stop at the stalled folder, asked: $asked",
            asked.none { it.contains("\r\n\r\nOld\r\n") },
        )
    }

    @Test
    fun `marking writes the number the folder reports, never the slot the row holds`() = runBlocking {
        server.enqueue(listing(9))
        server.enqueue(MockResponse().setBody("""{"status":"success"}"""))
        val marked = sync().markVoicemailListened(recorded(7), listened = true)
        assertEquals("the mark should succeed once the message is resolved", MarkOutcome.MARKED, marked)

        val first = server.takeRequest().body.readUtf8()
        val second = server.takeRequest().body.readUtf8()
        assertTrue("the first call should be the listing", first.contains("getVoicemailMessages"))
        assertTrue(
            "the mark should carry the number the folder reported, got: $second",
            second.contains("markListenedVoicemailMessage") && second.contains("\r\n\r\n9\r\n"),
        )
        assertTrue(
            "the slot the row was drawn with must never be written, got: $second",
            !second.contains("\r\n\r\n7\r\n"),
        )
    }

    @Test
    fun `marking a message no folder lists writes nothing`() = runBlocking {
        server.enqueue(listing(9, date = "2026-01-31 08:00:00", caller = "5559998888"))
        server.enqueue(empty())
        server.enqueue(empty())
        server.enqueue(folders("INBOX", "Old", "Urgent"))
        val marked = sync().markVoicemailListened(recorded(7), listened = true)

        assertEquals("an unlisted message is reported as unmarked", MarkOutcome.NOT_IN_ANY_FOLDER, marked)
        assertEquals("three folders, the folder list, and no write at all", 4, server.requestCount)
    }

    @Test
    fun `marking finds a message in a folder the mailbox reports`() = runBlocking {
        server.enqueue(listing(9, date = "2026-01-31 08:00:00", caller = "5559998888"))
        server.enqueue(empty())
        server.enqueue(empty())
        server.enqueue(folders("INBOX", "Old", "Urgent", "Saved"))
        server.enqueue(listing(5))
        server.enqueue(MockResponse().setBody("""{"status":"success"}"""))
        val marked = sync().markVoicemailListened(recorded(7), listened = true)

        assertEquals("a message in a fourth folder is still markable", MarkOutcome.MARKED, marked)
        val asked = generateSequence {
            server.takeRequest(50, java.util.concurrent.TimeUnit.MILLISECONDS)
        }.map { it.body.readUtf8() }.toList()
        assertTrue(
            "the mark should carry the number that folder reports, got: ${asked.last()}",
            asked.last().contains("markListenedVoicemailMessage") &&
                asked.last().contains("\r\n\r\n5\r\n"),
        )
    }

    @Test
    fun `a message already in Old counts as marked`() = runBlocking {
        // The flag is a move: `listened=yes` puts the message in Old, so a message already there
        // answers `error_moving_msg` with nothing to move. Measured on the handset 2026-11-29.
        server.enqueue(empty())
        server.enqueue(listing(3))
        server.enqueue(MockResponse().setBody("""{"status":"error_moving_msg"}"""))
        val marked = sync().markVoicemailListened(recorded(7), listened = true)

        assertEquals("the requested state was already true", MarkOutcome.MARKED, marked)
        val first = server.takeRequest().body.readUtf8()
        val second = server.takeRequest().body.readUtf8()
        assertTrue("INBOX should be asked first", first.contains("getVoicemailMessages"))
        assertTrue("then the folder that holds it", second.contains("getVoicemailMessages"))
    }

    @Test
    fun `a move the provider cannot make is still a failure`() = runBlocking {
        // INBOX holds the message and `listened=yes` could not move it to Old, so the flag did
        // not take effect and the screen has to say so.
        server.enqueue(listing(9))
        server.enqueue(MockResponse().setBody("""{"status":"error_moving_msg"}"""))
        val marked = sync().markVoicemailListened(recorded(7), listened = true)

        assertEquals("a message left in INBOX was not moved", MarkOutcome.REFUSED, marked)
    }
}
