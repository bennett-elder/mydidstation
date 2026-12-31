package com.willingtocode.mydidstation

import android.app.Application
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * What survives a restart.
 *
 * The regression this covers: `refreshAccount` set the list but never wrote the cache, so
 * every launch found nothing saved and read the account again. That put two slow calls in
 * front of a screen that already knew what to show.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class VoiceCacheTest {

    private lateinit var server: MockWebServer
    private lateinit var app: Application
    private lateinit var settings: VoiceSettings

    /**
     * A pass-through box.
     *
     * The real one needs the Android Keystore, which Robolectric does not provide, and this
     * test is about the number cache rather than about the credentials.
     */
    private class PlainBox : SecretBox {
        override fun seal(purpose: String, plain: String) = "$purpose|$plain"

        override fun open(purpose: String, sealed: String): Unsealed =
            if (sealed.startsWith("$purpose|")) {
                Unsealed.Ok(sealed.removePrefix("$purpose|"))
            } else {
                Unsealed.Unreadable
            }
    }

    @Before
    fun start() {
        app = RuntimeEnvironment.getApplication()
        server = MockWebServer()
        server.start()
        settings = VoiceSettings(app, PlainBox())
        settings.saveApi("user@example.com", "secret")
        settings.setEndpoint(server.url("/rest.php").toString())
    }

    @After
    fun stop() {
        server.shutdown()
    }

    private fun reply(body: String) {
        server.enqueue(MockResponse().setResponseCode(200).setBody(body))
    }

    private fun awaitDids(pathfinder: Voice): List<Did> {
        repeat(100) {
            if (pathfinder.dids.value.isNotEmpty()) return pathfinder.dids.value
            Thread.sleep(100)
        }
        return pathfinder.dids.value
    }

    private fun awaitActiveLines(pathfinder: Voice): List<Line> {
        repeat(100) {
            if (pathfinder.activeLines.value.isNotEmpty()) return pathfinder.activeLines.value
            Thread.sleep(100)
        }
        return pathfinder.activeLines.value
    }

    private val accountsBody =
        """{"status":"success","accounts":[{"id":"99785","account":"100000_VoIP","username":"VoIP","password":"voip@house"}]}"""

    private val didsBody =
        """{"status":"success","dids":[{"did":"5551234567","description":"MIAMI, FL","note":"Home line","routing":"account:100000_VoIP","voicemail":"","dialtime":"60","pop":"16"}]}"""

    private val serversBody =
        """{"status":"success","servers":[{"server_name":"Mock POP 1","server_hostname":"10.0.2.2","server_pop":"1","server_recommended":"yes"},{"server_name":"Mock POP 16","server_hostname":"10.0.2.2","server_pop":"16","server_recommended":"no"}]}"""

    @Test
    fun `a read writes the list to disk and the next launch starts from it`() {
        reply(accountsBody)
        reply(serversBody)
        reply(didsBody)

        val first = Voice(app, settings)
        first.refreshAccount()
        assertEquals(1, awaitDids(first).size)

        assertFalse("the read did not reach the disk", settings.didCache.isBlank())
        assertTrue("the freshness stamp was not written", first.checkedAt.value > 0L)
        assertEquals(first.checkedAt.value, settings.checkedAt)

        // A new instance is what a restart gives you.
        val reads = server.requestCount
        val second = Voice(app, settings)
        assertEquals("the saved list should fill the screen", 1, second.dids.value.size)
        assertEquals("5551234567", second.dids.value.first().number)
        assertEquals("account:100000_VoIP", second.dids.value.first().routing)
        assertEquals("the pop survives the cache", "16", second.dids.value.first().pop)
        assertEquals("the note survives the cache", "Home line", second.dids.value.first().note)
        assertEquals("the description survives the cache", "MIAMI, FL", second.dids.value.first().description)

        // Nothing is chosen here, so starting up has nothing to restore and nothing to read.
        second.startUp()
        Thread.sleep(500)
        assertEquals("launching made a network read", reads, server.requestCount)
    }

    @Test
    fun `an api outage restores the saved lines from the sip cache`() {
        // The phone has answered a line before, so the SIP credentials are on disk and
        // the line choice was made.
        settings.linesConfirmed = true
        settings.enabledLines = setOf("100000_voip")
        settings.saveSipCache(
            """[{"account":"100000_VoIP","subId":"99785","host":"10.0.2.2","port":5060,"username":"100000_VoIP","password":"voip@house","expires":3600,"label":"Office","codecs":"ulaw","tls":false}]""",
        )

        // Every read answers 521, the way the real API has been during an outage: the web
        // piece is down while the SIP registrar stays up.
        server.enqueue(MockResponse().setResponseCode(521))
        server.enqueue(MockResponse().setResponseCode(521))
        server.enqueue(MockResponse().setResponseCode(521))

        val voice = Voice(app, settings)
        voice.refreshAccount()

        // The reads all failed, but the saved credentials are enough to start the line:
        // a phone must ring through an API outage, not go quiet because the account could
        // not be listed.
        assertEquals(1, awaitActiveLines(voice).size)
    }

    @Test
    fun `a saved list is what the launch path uses instead of reading again`() {
        reply(accountsBody)
        reply(serversBody)
        reply(didsBody)

        val first = Voice(app, settings)
        first.refreshAccount()
        assertEquals(1, awaitDids(first).size)

        val reads = server.requestCount
        val restarted = Voice(app, settings)
        restarted.startUp()
        Thread.sleep(500)
        assertTrue("the list was read again at launch", server.requestCount == reads)
    }
}
