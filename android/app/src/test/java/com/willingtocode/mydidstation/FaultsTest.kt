package com.willingtocode.mydidstation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException

/** The sentence a screen shows for a fault. */
class FaultsTest {

    @Test
    fun `a 521 is named as an outage, not a raw http error`() {
        val text = humanFailure(IOException("HTTP 521 from getSubAccounts"))
        assertTrue("should mention the code: $text", text.contains("521"))
        assertTrue("should name the outage: $text", text.contains("down"))
    }

    @Test
    fun `any 5xx is an outage`() {
        assertTrue(humanFailure(IOException("HTTP 503 from getDIDsInfo")).contains("down"))
        assertTrue(humanFailure(IOException("HTTP 522 from getCDR")).contains("down"))
    }

    @Test
    fun `a 429 is a rate limit, with a way forward`() {
        assertTrue(humanFailure(IOException("HTTP 429 from getSMS")).contains("limiting"))
    }

    @Test
    fun `a 4xx is a refusal`() {
        assertTrue(humanFailure(IOException("HTTP 401 from getSMS")).contains("refused"))
    }

    @Test
    fun `a timeout is named separately`() {
        assertTrue(humanFailure(SocketTimeoutException("timed out")).contains("answer"))
    }

    @Test
    fun `a plain fault keeps its message from the log`() {
        assertEquals("some failure", humanFailure(IOException("some failure")))
    }

    @Test
    fun `the method name is never surfaced to a person`() {
        assertFalse(humanFailure(IOException("HTTP 521 from getSubAccounts")).contains("getSubAccounts"))
    }
}