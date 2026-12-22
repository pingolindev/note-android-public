/*
 * Copyright (c) 2026 Pingolin LLC
 * This file is part of Pingolin Note.
 *
 * Pingolin Note is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Pingolin Note is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with Pingolin Note. If not, see <https://www.gnu.org/licenses/>.
 */

package com.pingolin.note.worker

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.hilt.work.HiltWorker
import androidx.work.*
import com.pingolin.note.data.local.dao.ItemDao
import com.pingolin.note.data.local.dao.ReminderDao
import com.pingolin.note.domain.QuotaExceededException
import com.pingolin.note.domain.repository.SyncRepository
import com.pingolin.note.util.plainText
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

/**
 * Pushes dirty items and pulls remote changes on a schedule. Runs under
 * WorkManager so it survives app restarts and Doze.
 */
@HiltWorker
class SyncWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val syncRepository: SyncRepository,
    private val itemDao: ItemDao,
    private val reminderDao: ReminderDao,
    private val quotaManager: com.pingolin.note.domain.repository.QuotaManager,
    private val syncStatus: com.pingolin.note.util.SyncStatus,
    private val invitationFinisher: com.pingolin.note.domain.repository.InvitationFinisher,
    /** A minor's device in Vermont: checked with the periodic sync too. */
    private val vermontCheck: dagger.Lazy<com.pingolin.note.minorpush.VermontCheck>,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        // A store age check holds the app for this account (or a parent hasn't
        // approved the latest change): no background sync while it does. Not a
        // failure; the next sync after it's lifted catches up.
        val account = runCatching { invitationFinisher.signedInAccount() }.getOrNull()
        if (com.pingolin.note.storeage.StoreAgeHolds.held(applicationContext, account)) return Result.success()
        // A minor's account: is this device in Vermont (the Worker at most every 30 minutes).
        // Bounded and never what fails the sync.
        runCatching { kotlinx.coroutines.withTimeoutOrNull(15_000L) { vermontCheck.get().fromBackground() } }
        return try {
            // Housekeep before sync. Cheap and prevents the items table
            // from accumulating soft-deleted rows forever (the user
            // empties trash from the UI but the DAO just flips
            // deleted=1) and stale reminders from filling the reminders
            // table after the user's notifications fire.
            housekeep()
            // The account this sync is for, named before it starts: the shares
            // finished after it are that account's, and only while it is still
            // the one signed in (as SyncRepository's own writes). Never what
            // fails the sync.
            val account = runCatching { invitationFinisher.signedInAccount() }.getOrNull()
            val result = syncRepository.sync()
            android.util.Log.i(TAG, "Sync complete: pushed=${result.pushed}, pulled=${result.pulled}, conflicts=${result.conflicts}")
            // A successful background sync clears any stale "couldn't reach
            // server" banner left by an earlier failed foreground refresh.
            syncStatus.clear()
            finishInvitations(account)
            Result.success()
        } catch (e: QuotaExceededException) {
            // Don't retry: quota is a deterministic server decision
            // until tier changes. Refresh QuotaManager so the next UI
            // open shows the actual remaining count (likely 0/100) and
            // the Plan card reflects reality. Also surface the system
            // notification: workers run when no foreground UI is
            // around, so the in-app Premium sheet wouldn't reach the
            // user here.
            quotaManager.refresh()
            // Not for a minor whose device is in Vermont: no kind turns this
            // one on; the app shows the limit when opened.
            if (runCatching { vermontCheck.get().vermontMinor() }.getOrDefault(false).not()) {
                showQuotaNotification(applicationContext, e.plainText(QuotaExceededException.NOTE_LIMIT_TEXT))
            }
            Result.failure()
        } catch (e: CancellationException) {
            // Worker was stopped (constraints lost, app killed, etc.). Let it
            // cancel cleanly; it's not a failure, and a returned Result is
            // ignored for a cancelled worker. Rethrow so it isn't logged as an
            // error or pointlessly retried.
            throw e
        } catch (e: Exception) {
            android.util.Log.e(TAG, "Sync failed", e)
            // Surface the failure so the list shows the cached-data banner,
            // consistent with a failed foreground refresh.
            syncStatus.markFailure()
            if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
    }

    /**
     * After a successful sync: finish the notes this account shared on their
     * own before their reader had an account, now that the reader has one
     * (InvitationFinisher; a `finish_shares` push starts the sync that gets
     * here). Never fails or retries the sync: what isn't finished now is
     * tried again after a later one.
     */
    private suspend fun finishInvitations(account: String?) {
        try {
            invitationFinisher.afterSync(account)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w(TAG, "Finishing shares failed: ${e.javaClass.simpleName}")
        }
    }

    private suspend fun housekeep() {
        val now = System.currentTimeMillis()
        try {
            // Hard-delete soft-deleted items older than 90 days. The user
            // already trashed them; we kept the rows for sync echo back
            // but no other client should still need them after 90d.
            val trashCutoff = now - TRASH_RETENTION_MS
            itemDao.purgeOldTrash(trashCutoff)

            // Drop reminders that fired or were dismissed >30 days ago.
            val reminderCutoff = now - REMINDER_RETENTION_MS
            reminderDao.purgeOldFired(reminderCutoff)
        } catch (e: Exception) {
            android.util.Log.w(TAG, "Housekeep failed; continuing with sync", e)
        }
    }

    private fun showQuotaNotification(context: Context, message: String) {
        val channelId = "quota_alerts"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                context.getString(com.pingolin.note.R.string.notification_channel_quota),
                NotificationManager.IMPORTANCE_HIGH,
            )
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }

        val notification = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(com.pingolin.note.R.drawable.ic_notification)
            .setColor(androidx.core.content.ContextCompat.getColor(context, com.pingolin.note.R.color.primary))
            .setContentTitle(context.getString(com.pingolin.note.R.string.notif_quota_title))
            .setContentText(com.pingolin.note.util.PlainLines.local(context, message))
            .setAutoCancel(true)
            .build()

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID_QUOTA, notification)
    }

    companion object {
        const val TAG = "NoteSync"
        private const val NOTIFICATION_ID_QUOTA = 9001
        private const val TRASH_RETENTION_MS = 90L * 24 * 60 * 60 * 1000
        private const val REMINDER_RETENTION_MS = 30L * 24 * 60 * 60 * 1000

        /**
         * Cancel every scheduled or in-flight sync: the periodic worker
         * (unique name [TAG]), the expedited immediate one
         * ("${TAG}_immediate") and the delayed [FINISH_LATER] one. Called by
         * the account-switch / logout wipe
         * before it clears the DB so a sync that started for the outgoing
         * account can't upsert a just-fetched page into the incoming account's
         * session. Cancellation is cooperative/async, so SyncRepository also
         * re-checks the acting user at the upsert site.
         */
        fun cancelAllSync(context: Context) {
            val wm = WorkManager.getInstance(context)
            wm.cancelUniqueWork(TAG)
            wm.cancelUniqueWork("${TAG}_immediate")
            wm.cancelUniqueWork(FINISH_LATER)
        }

        /**
         * The one delayed sync a `finish_shares` push gets when the invitation finisher's
         * once-a-minute cap refused it (InvitationFinisher): without it, the share would wait for
         * an unrelated sync, the 15-minute periodic one or later in Doze. Unique and REPLACE: one
         * at a time, set for the end of the latest minute (a later refusal only moves it later,
         * and one made at the end of this same sync's own pass replaces it rather than being
         * dropped while it still runs, as KEEP would).
         */
        const val FINISH_LATER = "${TAG}_finish_later"

        /** The delayed sync [enqueueFinishLaterSync] enqueues: [delayMs] from now, online. */
        fun finishLaterRequest(delayMs: Long): OneTimeWorkRequest =
            OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build(),
                )
                .setInitialDelay(delayMs.coerceAtLeast(0L), TimeUnit.MILLISECONDS)
                .addTag(FINISH_LATER)
                .build()

        /** Enqueue the [FINISH_LATER] sync [delayMs] from now, replacing one already set. */
        fun enqueueFinishLaterSync(context: Context, delayMs: Long) {
            WorkManager.getInstance(context)
                .enqueueUniqueWork(FINISH_LATER, ExistingWorkPolicy.REPLACE, finishLaterRequest(delayMs))
        }

        fun enqueuePeriodicSync(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val syncWork = PeriodicWorkRequestBuilder<SyncWorker>(
                15, TimeUnit.MINUTES, // Minimum periodic interval
                5, TimeUnit.MINUTES   // Flex interval
            )
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .addTag(TAG)
                .build()

            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(
                    TAG,
                    ExistingPeriodicWorkPolicy.KEEP,
                    syncWork
                )
        }

        fun enqueueImmediateSync(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val builder = OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(constraints)
                .addTag("${TAG}_immediate")

            // Android 12+ expedited path so a "reconnect → drain queue"
            // sync doesn't wait behind other deferred work. Falls back
            // to a regular OneTimeWorkRequest when the OS denies quota.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                builder.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            }

            // KEEP is required: REPLACE aborts an in-flight drain mid-batch
            // (interrupting e.g. conflict resolution) and surfaces a spurious
            // "couldn't reach server" blip, so a flurry of onAvailable callbacks
            // during Wi-Fi reattach would keep restarting the sync instead of
            // coalescing into the running one. A finished unique work doesn't
            // block KEEP, so the next trigger still syncs; the 15-min periodic
            // worker backstops anything enqueued while one was already running.
            WorkManager.getInstance(context)
                .enqueueUniqueWork(
                    "${TAG}_immediate",
                    ExistingWorkPolicy.KEEP,
                    builder.build(),
                )
        }
    }
}
