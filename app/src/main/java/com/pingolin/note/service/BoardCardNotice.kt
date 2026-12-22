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

package com.pingolin.note.service

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.pingolin.note.R
import com.pingolin.note.minorpush.MinorPushes
import com.pingolin.note.ui.MainActivity
import com.pingolin.note.util.SessionManager

/**
 * "A card was assigned to you": someone gave this person a card on a board in a note shared with
 * them, or in their own note (the page's boards; the server's kind "board_card"). One place for
 * the three push paths (NoteFirebaseMessagingService, NoteUnifiedPushReceiver, NoteTickleHandler).
 *
 * The push names the note by its id and says nothing else: which card, its words and who gave it
 * stay in the note. The words shown are the app's own, and a tap opens the note. Like a share
 * notice it sits behind the device-local "Shared notes" switch and, for a minor whose device is in
 * Vermont, the `shared_notes` kind ([MinorPushes.mayShowShare]): the server sends it under the
 * same `shared_notes_push` preference. One entry a board in the tray: another card on the same
 * board replaces it.
 */
internal object BoardCardNotice {
    const val KIND = "board_card"

    private const val CHANNEL_ID = "note_reminders"
    private const val NOTIFICATION_ID = 9_003
    private const val TAG_PREFIX = "board-card-"

    private val NOTE_ID = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

    /** The note a push names, when it names one as an id: anything else opens the app, never a page. */
    fun noteId(refId: String?): String? = refId?.trim()?.takeIf { NOTE_ID.matches(it) }?.lowercase()

    /** The tray entry's tag: one a board. */
    fun tag(noteId: String?): String = TAG_PREFIX + (noteId ?: "app")

    /** Show the notice for a push that named [refId], when this device and account may show it. */
    fun deliver(context: Context, sessionManager: SessionManager, refId: String?) {
        if (!sessionManager.isLoggedIn()) return
        if (!MinorPushes.mayShowShare(sessionManager)) return
        val noteId = noteId(refId)
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (noteId != null) putExtra(MainActivity.EXTRA_OPEN_NOTE_ID, noteId)
        }
        // A request code of its own for each board: PendingIntents that differ only in their extras
        // are one, so with a shared code a tap on an older board's notice would open the newest board.
        val pending = PendingIntent.getActivity(
            context, tag(noteId).hashCode(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle(context.getString(R.string.notif_board_card_title))
            .setContentText(context.getString(R.string.notif_board_card_text))
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(ContextCompat.getColor(context, R.color.primary))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(pending)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(tag(noteId), NOTIFICATION_ID, notification)
        } catch (_: SecurityException) {
            // POST_NOTIFICATIONS not granted.
        }
    }
}
