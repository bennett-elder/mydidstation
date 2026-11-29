package com.willingtocode.mydidstation

import android.app.AlarmManager
import android.app.Application
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The punctual poll's clock and its grant.
 *
 * What is worth pinning is not that AlarmManager was called: it is that the time the countdown
 * reads is the time the alarm was set for, and that "allowed" means the platform's answer and
 * not the manifest's.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PollAlarmTest {

    private lateinit var context: Context
    private lateinit var manager: AlarmManager

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences(Settings.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        manager = context.getSystemService(AlarmManager::class.java)
    }

    @Test
    fun `arming records when the poll is due`() {
        val before = System.currentTimeMillis()
        PollAlarm.arm(context)
        val at = Settings(context).nextPollAt()
        assertTrue("no time was recorded", at > 0L)
        assertTrue("the time is in the past", at > before)
        assertTrue(at <= before + PollAlarm.INTERVAL_SECONDS * 1000L + 1_000L)
    }

    @Test
    fun `arming again replaces the pending time`() {
        PollAlarm.arm(context, afterSeconds = 600)
        val first = Settings(context).nextPollAt()
        PollAlarm.arm(context, afterSeconds = 60)
        val second = Settings(context).nextPollAt()
        assertTrue("the new time did not replace the old", second < first)
    }

    @Test
    fun `cancelling clears the recorded time`() {
        PollAlarm.arm(context)
        PollAlarm.cancel(context)
        assertEquals(0L, Settings(context).nextPollAt())
    }

    @Test
    fun `the countdown reads the alarm for the punctual cadence`() {
        val settings = Settings(context)
        settings.setBackgroundCadence(BackgroundCadence.AsOftenAsAllowed)
        settings.setNextPollAt(9_000L)
        assertEquals(9_000L, SyncWorker.nextRunMillis(context, lastPollAt = 1_000L))
    }

    @Test
    fun `the countdown is unknown until an alarm is armed`() {
        Settings(context).setBackgroundCadence(BackgroundCadence.AsOftenAsAllowed)
        assertEquals(null, SyncWorker.nextRunMillis(context, lastPollAt = 1_000L))
    }

    @Test
    fun `the platform's answer is the one that counts`() {
        // Robolectric has no setter for the grant, so this pins that the wrapper adds no policy
        // of its own; the API-30 test below pins the version gate, which is the part we wrote.
        assertEquals(manager.canScheduleExactAlarms(), ExactAlarms.allowed(context))
    }

    @Test
    @Config(sdk = [30])
    fun `before the grant existed an alarm is always exact`() {
        assertTrue(ExactAlarms.allowed(context))
    }

    @Test
    fun `the next poll is measured from the start of the pass`() {
        // A six-minute walk leaves three minutes of wait, not nine.
        val started = 1_000_000L
        val now = started + 360_000L

        assertEquals(started + 540_000L, PollAlarm.dueAt(started, now))
    }

    @Test
    fun `a pass that outlasted the interval waits only the floor`() {
        // Fourteen minutes of walking is already past the nine it promised, so the only thing
        // between the passes is the floor that stops this from becoming a loop.
        val started = 1_000_000L
        val now = started + 840_000L

        assertEquals(now + PollAlarm.FLOOR_SECONDS * 1000L, PollAlarm.dueAt(started, now))
    }

    @Test
    fun `arming from a pass records the time that arithmetic gives`() {
        val started = System.currentTimeMillis() - 120_000L
        val expected = started + PollAlarm.INTERVAL_SECONDS * 1000L

        PollAlarm.armFrom(context, started)

        val at = Settings(context).nextPollAt()
        assertTrue(
            "armed at $at, expected about $expected",
            kotlin.math.abs(at - expected) < 2_000L,
        )
    }
}
