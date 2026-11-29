package com.willingtocode.mydidstation

import android.content.Context
import android.os.BatteryManager
import android.os.PowerManager
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

/**
 * Background poll. Foreground refreshes call Sync directly instead of waiting.
 *
 * Two background shapes: the periodic work here, whose floor WorkManager sets at 15 minutes,
 * and a punctual one where [PollAlarm] fires a one-shot copy of this worker. A one-shot run
 * arms the next alarm itself, on success and on failure, so one bad poll costs an interval
 * rather than the schedule.
 */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val container = (applicationContext as App).container
        val punctual = container.settings.backgroundCadence() == BackgroundCadence.AsOftenAsAllowed
        // The first start of this pass, which survives an interruption. A dozing device stops and
        // restarts a long walk, and measuring the next poll from the restart would let the clock
        // drift out by the length of every attempt.
        val now = System.currentTimeMillis()
        val startedAt = container.settings.passStartedAt().takeIf { it > 0L }
            ?: now.also { container.settings.setPassStartedAt(it) }
        Log.i(TAG, "poll starting, punctual=$punctual, idle=${isIdle()}, charging=${isCharging()}")
        return try {
            // Nothing to poll yet, but the punctual clock still has to be left running: the
            // credentials can be added later without reopening this worker's code path.
            if (container.settings.credentials() == null) {
                Log.i(TAG, "no credentials yet, so there is nothing to poll")
                container.settings.setPassStartedAt(0L)
                return Result.success()
            }
            val added = container.sync.refreshAll()
            // Recorded before the fill, because this timestamp is the end of the poll. It used to
            // be written after the history fill, which made last_poll_at describe how long the
            // fill happened to take rather than when the messages were last read.
            container.settings.setLastPollAt(System.currentTimeMillis())
            Log.i(TAG, "poll took ${System.currentTimeMillis() - now} ms, $added new")
            // The fill is catch-up work, and it is what used to push this worker past
            // JobScheduler's ten-minute limit, where it was stopped and the whole walk then
            // repeated on the restart. It runs only while the device is awake, which is also when
            // it can finish.
            if (isIdle()) {
                Log.i(TAG, "device is idle, so the history fill waits for a poll that runs awake")
            } else {
                val filledAt = System.currentTimeMillis()
                val older = container.sync.backfillAll()
                Log.i(TAG, "fill took ${System.currentTimeMillis() - filledAt} ms, $older older")
            }
            container.settings.setPassStartedAt(0L)
            Result.success()
        } catch (e: CancellationException) {
            // The start is left in place: this pass did not finish, and the next attempt measures
            // from the same instant.
            throw e
        } catch (fault: Exception) {
            Log.w(TAG, "poll failed", fault)
            container.settings.setPassStartedAt(0L)
            // WorkManager's own retry would poll again on its backoff, ignoring the interval the
            // person chose. On the punctual path the alarm is the clock, so it decides.
            if (punctual) Result.failure() else Result.retry()
        } finally {
            // Measured from the start of the walk, so a six-minute walk leaves three minutes of
            // wait rather than nine.
            if (punctual) PollAlarm.armFrom(applicationContext, startedAt)
        }
    }

    /** Deep idle, which is what makes the history fill a bad idea. Not the same as screen off. */
    private fun isIdle(): Boolean =
        applicationContext.getSystemService(PowerManager::class.java)?.isDeviceIdleMode == true

    /** Charging keeps the device out of Doze, and it is worth knowing in the log either way. */
    private fun isCharging(): Boolean =
        applicationContext.getSystemService(BatteryManager::class.java)?.isCharging == true

    companion object {
        private const val TAG = "SyncWorker"
        private const val WORK_NAME = "mydidstation-poll"

        /** WorkManager's floor for periodic work. */
        const val MIN_BACKGROUND_MINUTES = BackgroundCadence.MINUTES_FLOOR.toLong()

        fun schedule(context: Context, rearm: Boolean = false) {
            val settings = Settings(context)
            val cadence = settings.backgroundCadence()
            if (cadence is BackgroundCadence.AsOftenAsAllowed) {
                // The periodic job belongs to the cheap path. Leaving it up would poll twice, at
                // an interval nobody chose, while the alarm is the one that is supposed to fire.
                WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
                // Unconditional, because a pending alarm is not something that can be asked
                // about: a grant revocation deletes it and a reboot clears it, and the stored
                // time would otherwise keep saying one was there.
                PollAlarm.arm(context)
                return
            }
            PollAlarm.cancel(context)
            val minutes = (cadence as? BackgroundCadence.Minutes)?.minutes
                ?.toLong()
                ?.coerceAtLeast(MIN_BACKGROUND_MINUTES)
                ?: MIN_BACKGROUND_MINUTES
            val request = PeriodicWorkRequestBuilder<SyncWorker>(minutes, TimeUnit.MINUTES).build()
            // UPDATE keeps the existing schedule, which is what an app start wants.
            // A deliberate interval change needs CANCEL_AND_REENQUEUE, or the new
            // number would not apply until the old period ran out.
            val policy = if (rearm) {
                ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE
            } else {
                ExistingPeriodicWorkPolicy.UPDATE
            }
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK_NAME, policy, request)
        }

        /**
         * When the periodic worker is next due, for the countdown in the UI.
         *
         * WorkManager reports [Long.MAX_VALUE] until a periodic job has run at
         * least once, so that is treated as unknown. Until then the estimate is
         * the last poll plus one interval, which is what the schedule will settle
         * into anyway. The punctual path has no periodic job, so it reports the time the alarm
         * was set for, which is the only thing that knows.
         */
        fun nextRunMillis(context: Context, lastPollAt: Long): Long? {
            val settings = Settings(context)
            val cadence = settings.backgroundCadence()
            if (cadence is BackgroundCadence.AsOftenAsAllowed) {
                return settings.nextPollAt().takeIf { it > 0L }
            }
            val scheduled = try {
                WorkManager.getInstance(context)
                    .getWorkInfosForUniqueWork(WORK_NAME)
                    .get()
                    .firstOrNull()
                    ?.nextScheduleTimeMillis
            } catch (_: Exception) {
                null
            }
            if (scheduled != null && scheduled > 0L && scheduled != Long.MAX_VALUE) return scheduled
            val minutes = (cadence as? BackgroundCadence.Minutes)?.minutes
                ?.toLong()
                ?.coerceAtLeast(MIN_BACKGROUND_MINUTES)
                ?: MIN_BACKGROUND_MINUTES
            return lastPollAt.takeIf { it > 0L }?.plus(TimeUnit.MINUTES.toMillis(minutes))
        }
    }
}

