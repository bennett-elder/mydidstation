package com.willingtocode.mydidstation

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The last check on downloaded audio: does its real length agree with the length the listing
 * reported?
 *
 * Resolution by date and caller is what stops another person's message being fetched, and this
 * is the guard on the bytes themselves. It is a plain function so it can be tested without a
 * decoder, which is the only reason it exists separately from [audioDurationMs].
 */
class AudioLengthTest {

    @Test
    fun `an unreadable length is not a mismatch`() {
        // audioDurationMs answers 0 when the platform cannot decode the file. Refusing every
        // such download would refuse good recordings for a reason that is not the guard's.
        assertTrue("listed 13, unreadable", lengthAgrees(13, 0))
        assertTrue("listed unreadable, actual 13", lengthAgrees(0, 13))
        assertTrue("both unreadable", lengthAgrees(0, 0))
    }

    @Test
    fun `a length inside the slack is kept`() {
        assertTrue("same second", lengthAgrees(13, 13))
        assertTrue("one second under", lengthAgrees(13, 12))
        assertTrue("one second over", lengthAgrees(13, 14))
        assertTrue("exactly the slack", lengthAgrees(13, 13 - LENGTH_SLACK_SECONDS))
    }

    @Test
    fun `a length outside the slack is refused`() {
        assertFalse("three seconds apart", lengthAgrees(13, 16))
        assertFalse("a much longer recording on the same slot", lengthAgrees(13, 41))
        assertFalse("a much shorter one", lengthAgrees(41, 13))
    }

    @Test
    fun `the slack is two seconds`() {
        // Pinned because it is the whole tolerance between "another recording" and "encoder
        // padding". Changing it is a decision, not a tidy-up.
        assertTrue(LENGTH_SLACK_SECONDS == 2)
    }
}
