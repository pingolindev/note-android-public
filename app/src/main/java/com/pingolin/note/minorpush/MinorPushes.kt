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

package com.pingolin.note.minorpush

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.pingolin.note.util.SessionManager
import java.time.Instant

/**
 * The app's own notifications for a minor whose device is in
 * Vermont, for the parts that post them: the push receivers, the
 * reminder alarm, the boot restore and the sync worker. Reads only
 * what the phone keeps ([SessionManager]); never asks the network.
 */
object MinorPushes {

    /** The time now; the tests set it. */
    internal var clock: () -> Instant = Instant::now

    /** A minor's account whose device's last answer is "in Vermont". */
    fun vermontMinor(sessionManager: SessionManager): Boolean =
        sessionManager.isMinorAccount() && sessionManager.getVermontAnswer() == true

    /** What happens to a notification of [kind] the app would post now. */
    fun verdict(
        sessionManager: SessionManager,
        kind: VermontRule.Kind,
        holdable: Boolean = false,
        now: Instant = clock(),
    ): VermontRule.Verdict =
        VermontRule.verdict(vermontMinor(sessionManager), kind, sessionManager.getMinorKindsOn(), now, holdable)

    /**
     * A "shared with you" notice from a push: the usual Shared notes switch, and
     * for a Vermont minor the `shared_notes` kind and never at night (dropped:
     * the inbox shows it at the next open).
     */
    fun mayShowShare(sessionManager: SessionManager): Boolean =
        sessionManager.areShareNotificationsEnabled() &&
            verdict(sessionManager, VermontRule.Kind.SHARED_NOTES) == VermontRule.Verdict.SHOW

    /** A reminder notice from a push: the usual Reminders switch, and the same rule with `reminders`. */
    fun mayShowReminderPush(sessionManager: SessionManager): Boolean =
        sessionManager.areReminderNotificationsEnabled() &&
            verdict(sessionManager, VermontRule.Kind.REMINDERS) == VermontRule.Verdict.SHOW

    /**
     * The device's own answer for the page inside the app
     * (`vermont` in `window.__pingolinDevice`): a minor's
     * last answer, never known being not in Vermont. Nothing
     * for anyone else, and the page then reads the server's.
     */
    fun shellVermont(sessionManager: SessionManager): Boolean? =
        if (sessionManager.isMinorAccount()) sessionManager.getVermontAnswer() ?: false else null

    /** What a push registration says about Vermont now ([VermontRule.report]). */
    fun registrationVermont(sessionManager: SessionManager): Boolean? =
        VermontRule.report(sessionManager.isMinorAccount(), sessionManager.getVermontAnswer(), sessionManager.getVermontReported())

    /** A registration that said [sent] went through. */
    fun registered(sessionManager: SessionManager, sent: Boolean?) {
        if (sent != null) sessionManager.setVermontReported(sent)
    }

    /** A reminder due at night waits for 06:01 or the next app open. */
    fun holdReminder(context: Context, sessionManager: SessionManager, noteId: String) {
        sessionManager.setMinorHeldReminders(sessionManager.getMinorHeldReminders() + noteId)
        scheduleRelease(context)
    }

    /** The pinned notes' restore after a reboot, at night, waits for 06:01 or the next app open. */
    fun holdPinned(context: Context, sessionManager: SessionManager) {
        sessionManager.setMinorPinnedHeld(true)
        scheduleRelease(context)
    }

    /** Anything held to show at 06:01 or at the next open. */
    fun anythingHeld(sessionManager: SessionManager): Boolean =
        sessionManager.getMinorHeldReminders().isNotEmpty() || sessionManager.isMinorPinnedHeld()

    /**
     * 06:01, or the app opened: what was held shows now. A reminder still
     * needs its kind on (turned off meanwhile: not shown); [opened] says the
     * minor is using the app, where night doesn't hold it any longer.
     * [repostPinned] puts the pinned notes back.
     */
    fun release(context: Context, sessionManager: SessionManager, opened: Boolean, repostPinned: (Context) -> Unit) {
        val reminders = sessionManager.getMinorHeldReminders()
        val pinned = sessionManager.isMinorPinnedHeld()
        if (reminders.isEmpty() && !pinned) return
        sessionManager.setMinorHeldReminders(emptySet())
        sessionManager.setMinorPinnedHeld(false)
        cancelRelease(context)
        for (noteId in reminders) {
            context.sendBroadcast(com.pingolin.note.receiver.ReminderReceiver.releasedIntent(context, noteId, opened))
        }
        if (pinned) repostPinned(context)
    }

    /** One alarm at the next 06:01 in Vermont ([MinorPushReleaseReceiver]). */
    fun scheduleRelease(context: Context, now: Instant = clock()) {
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return
        val at = VermontRule.nextRelease(now).toEpochMilli()
        val pending = releaseIntent(context)
        runCatching {
            if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()) {
                alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
            } else {
                alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
            }
        }
    }

    fun cancelRelease(context: Context) {
        runCatching { context.getSystemService(AlarmManager::class.java)?.cancel(releaseIntent(context)) }
    }

    private fun releaseIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context,
        RELEASE_REQUEST,
        Intent(context, MinorPushReleaseReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private const val RELEASE_REQUEST = 0x601
}
