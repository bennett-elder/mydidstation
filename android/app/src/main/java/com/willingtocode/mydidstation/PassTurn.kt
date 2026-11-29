package com.willingtocode.mydidstation

import java.util.concurrent.atomic.AtomicInteger

/**
 * Whose turn it is to walk the account's numbers.
 *
 * Every pass takes a turn when it starts, and a pass that reads a newer number than its own
 * is no longer the one that matters. That is how a pull takes over from a background pass
 * without cancelling it in the middle of a request: the older pass stops at the next number,
 * or at the next body check, and keeps everything it has already stored.
 *
 * A caller with no turn, which is a one-off refresh from a screen, passes null and is never
 * asked to stand down.
 */
internal class PassTurn {

    private val latest = AtomicInteger(0)

    /** Starts a new turn, leaving every earlier one behind. */
    fun take(): Int = latest.incrementAndGet()

    /** True while [mine] is still the turn that matters, or when there is no turn to lose. */
    fun holds(mine: Int?): Boolean = mine == null || latest.get() == mine
}
