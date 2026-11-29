package com.willingtocode.mydidstation

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager

/**
 * Tag for everything the punctual clock says.
 *
 * Shared by [PollAlarm] and [PollReceiver] so one grep answers "what did the clock do" without
 * also matching the sync pass it set off.
 */
internal const val POLL_TAG = "PollAlarm"

/**
 * The wake-up the punctual poll needs.
 *
 * WorkManager's periodic floor is 15 minutes, and it belongs to WorkManager rather than to
 * Android. An alarm is the only way under it, and Doze limits `setExactAndAllowWhileIdle` to
 * about one per 9 minutes per app. Missed intervals do not queue up, so the alarm is re-armed
 * from the poll rather than repeated.
 *
 * The alarm fires [PollReceiver], which enqueues a one-shot [SyncWorker] rather than polling in
 * the receiver: a receiver has seconds, and a poll has a network round trip per number.
 */
internal object PollAlarm {

    /** The gap the setting promises, from the start of one pass to the start of the next. */
    const val INTERVAL_SECONDS = 9 * 60

    /**
     * The shortest wait after a pass that outlasted [INTERVAL_SECONDS].
     *
     * Without it, "due at once" would be a loop: an account slow enough to overrun every walk would
     * start another the moment the last one ended.
     */
    const val FLOOR_SECONDS = 60

    private const val REQUEST = 7301

    /**
     * When the next poll is due, measured from the start of the pass that just finished.
     *
     * The nine minutes is a gap between passes, not a wait after one. A walk of six minutes leaves
     * three minutes of wait, and a walk that overran the interval is due at once, held off by
     * [FLOOR_SECONDS]. Arming from the end of the walk instead is what turned a 7-minute walk into
     * a 16-minute cadence when this was measured on 2026-11-28.
     */
    internal fun dueAt(startedAt: Long, now: Long): Long =
        maxOf(startedAt + INTERVAL_SECONDS * 1000L, now + FLOOR_SECONDS * 1000L)

    /** Arms the next poll at [afterSeconds] from now, replacing any pending one. */
    fun arm(context: Context, afterSeconds: Int = INTERVAL_SECONDS) {
        set(context, System.currentTimeMillis() + afterSeconds * 1000L, "in ${afterSeconds}s")
    }

    /** Arms from [startedAt], the moment the pass that just finished began. */
    fun armFrom(context: Context, startedAt: Long) {
        val now = System.currentTimeMillis()
        set(context, dueAt(startedAt, now), "after a pass of ${(now - startedAt) / 1000}s")
    }

    private fun set(context: Context, at: Long, why: String) {
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        val pending = pending(context)
        // Exact needs the grant, and the getter for it exists only from Android 12. Without the
        // grant this is the inexact form, which still runs in Doze but may be deferred.
        val exact = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && manager.canScheduleExactAlarms()
        Log.i(POLL_TAG, "arming the poll $why, exact=$exact")
        val refused = runCatching {
            if (exact) {
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
            } else {
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
            }
        }.exceptionOrNull()
        if (refused != null) {
            Log.w(POLL_TAG, "the poll alarm was refused, so the countdown is cleared", refused)
        }
        Settings(context).setNextPollAt(if (refused == null) at else 0L)
    }

    /**
     * Arms a poll, replacing any pending one.
     *
     * There is no query for "is my alarm still there": revoking the exact-alarm grant deletes a
     * pending exact alarm ([dumpsys alarm] records `exact_alarm_permission_revoked`), and a
     * reboot clears them all. So arming is unconditional everywhere it is called, and the
     * stored time is a record for the countdown rather than a claim that an alarm exists.
     */
    fun cancel(context: Context) {
        Log.i(POLL_TAG, "cancelling the poll alarm")
        val manager = context.getSystemService(AlarmManager::class.java)
        val pending = pending(context)
        manager?.cancel(pending)
        pending.cancel()
        Settings(context).setNextPollAt(0L)
    }

    private fun pending(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context,
        REQUEST,
        Intent(context, PollReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
}

/** One poll, as work rather than inline, because a receiver cannot wait for the network. */
internal class PollReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        // The tick, and whether the work behind it was accepted. `enqueueUniqueWork` reports
        // success even when `KEEP` drops the request because a poll is still running, so the
        // running state has to be read before the enqueue for this line to mean anything.
        Log.i(POLL_TAG, "poll alarm fired")
        val manager = WorkManager.getInstance(context)
        val alreadyRunning = runCatching {
            manager.getWorkInfosForUniqueWork(ONE_SHOT).get().count { !it.state.isFinished }
        }.getOrDefault(0)
        val work = OneTimeWorkRequestBuilder<SyncWorker>().build()
        val queued = runCatching {
            manager.enqueueUniqueWork(ONE_SHOT, ExistingWorkPolicy.KEEP, work)
        }.isSuccess
        if (alreadyRunning > 0) {
            Log.i(POLL_TAG, "$alreadyRunning poll(s) still unfinished, so KEEP dropped this tick")
        } else {
            Log.i(POLL_TAG, if (queued) "one-shot poll queued" else "could not queue the poll")
        }
        // A poll that cannot even be queued still has to leave a clock behind it, or the
        // punctual cadence stops at the first failure and never restarts.
        if (!queued) PollAlarm.arm(context)
    }

    private companion object {
        const val ONE_SHOT = "mydidstation-poll-now"
    }
}
