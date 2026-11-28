package com.willingtocode.mydidstation

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager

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

    /** Android's Doze floor for an exact, allow-while-idle alarm. */
    const val INTERVAL_SECONDS = 9 * 60

    private const val REQUEST = 7301

    /** Arms the next poll at [afterSeconds] from now, replacing any pending one. */
    fun arm(context: Context, afterSeconds: Int = INTERVAL_SECONDS) {
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        val settings = Settings(context)
        val at = System.currentTimeMillis() + afterSeconds * 1000L
        val pending = pending(context)
        // Exact needs the grant, and the getter for it exists only from Android 12. Without the
        // grant this is the inexact form, which still runs in Doze but may be deferred.
        val exact = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && manager.canScheduleExactAlarms()
        val refused = runCatching {
            if (exact) {
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
            } else {
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
            }
        }.exceptionOrNull()
        settings.setNextPollAt(if (refused == null) at else 0L)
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
        val work = OneTimeWorkRequestBuilder<SyncWorker>().build()
        val queued = runCatching {
            WorkManager.getInstance(context)
                .enqueueUniqueWork(ONE_SHOT, ExistingWorkPolicy.KEEP, work)
        }.isSuccess
        // A poll that cannot even be queued still has to leave a clock behind it, or the
        // punctual cadence stops at the first failure and never restarts.
        if (!queued) PollAlarm.arm(context)
    }

    private companion object {
        const val ONE_SHOT = "mydidstation-poll-now"
    }
}
