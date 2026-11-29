package com.willingtocode.mydidstation

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Whose turn it is to walk the numbers.
 *
 * The rule this pins down: a pass that started later owns the walk, the one before it stands
 * down at its next boundary, and a caller that never took a turn is never told to stop.
 */
class PassTurnTest {

    @Test
    fun `a pass stops once a newer one takes the turn`() {
        val turn = PassTurn()
        val first = turn.take()
        val second = turn.take()

        assertFalse("the earlier pass has to give way", turn.holds(first))
        assertTrue("the newest pass owns the walk", turn.holds(second))
    }

    @Test
    fun `a caller with no turn never stands down`() {
        val turn = PassTurn()
        turn.take()

        assertTrue(
            "a one-off refresh from a screen is not part of a walk",
            turn.holds(null),
        )
    }

    @Test
    fun `the same turn keeps holding until somebody else takes one`() {
        val turn = PassTurn()
        val mine = turn.take()

        assertTrue(turn.holds(mine))
        assertTrue(turn.holds(mine))
    }
}
