package com.willingtocode.mydidstation

import android.content.Context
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
        return try {
            // Nothing to poll yet, but the punctual clock still has to be left running: the
            // credentials can be added later without reopening this worker's code path.
            if (container.settings.credentials() == null) return Result.success()
            container.sync.refreshAll()
            // One step further back, on the poll's own clock. This is the non-interactive fill:
            // thirty days per number per pass, so a pass stays short and history keeps growing.
            container.sync.backfillAll()
            container.settings.setLastPollAt(System.currentTimeMillis())
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // WorkManager's own retry would poll again on its backoff, ignoring the interval the
            // person chose. On the punctual path the alarm is the clock, so it decides.
            if (punctual) Result.failure() else Result.retry()
        } finally {
            if (punctual) PollAlarm.arm(applicationContext)
        }
    }

    companion object {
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

