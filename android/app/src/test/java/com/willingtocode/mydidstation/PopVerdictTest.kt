package com.willingtocode.mydidstation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The number's own POP against the POP the registration is actually on.
 *
 * This is the whole reason the feature exists: a number whose assigned POP differs from the
 * POP the registration landed on will not ring, however green the registration is. Both POPs
 * are provider facts, so nothing is inferred when either side is unknown.
 */
class PopVerdictTest {

    @Test
    fun `a match names both sides`() {
        val verdict = popVerdict("15", "15")
        assertTrue(verdict is PopVerdict.Match)
        assertEquals("this number's POP matches the registration", popVerdictLabel(verdict))
    }

    @Test
    fun `a mismatch says plainly that incoming calls will not ring`() {
        val verdict = popVerdict("16", "15")
        assertTrue(verdict is PopVerdict.Mismatch)
        assertEquals(
            "POP 15 registered, but this number enters via POP 16 — incoming calls will not ring",
            popVerdictLabel(verdict),
        )
    }

    @Test
    fun `unknown is not a match and not a warning`() {
        val unknown = popVerdict("", "15")
        assertTrue(unknown is PopVerdict.Unknown)
        assertEquals("POP not checked yet", popVerdictLabel(unknown))

        // The status check has not run (or did not name a POP). No warning, no green.
        val blankRegistered = popVerdict("15", null)
        assertTrue(blankRegistered is PopVerdict.Unknown)
    }

    @Test
    fun `a mismatch is red and only a mismatch is`() {
        val red = popVerdictColor(popVerdict("16", "15"))
        val amber = popVerdictColor(popVerdict("", "15"))
        val green = popVerdictColor(popVerdict("15", "15"))
        assertTrue(red != amber && red != green && amber != green)
    }
}