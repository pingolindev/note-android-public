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

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import com.pingolin.note.data.remote.api.NoteApi
import com.pingolin.note.ui.MainActivity
import com.pingolin.note.util.SessionManager
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.unifiedpush.android.connector.data.PushMessage
import java.util.Locale

/**
 * The note server's push for a card given to someone on a board
 * (`{"type":"tickle","kind":"board_card","refId":<the note>}`, note-workers' Kind::BoardCard)
 * through the tickle handler and the UnifiedPush receiver; the FCM service has the same test in
 * testGms. The notice is the app's own words and opens the note the push names, and only an
 * id-shaped `refId` ever reaches the page. The "Shared notes" switch and a Vermont minor's
 * `shared_notes` kind gate it, as they gate a share notice.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class BoardCardPushRoutingTest {

    private lateinit var context: Context
    private val sessionManager = mockk<SessionManager>(relaxed = true)
    private val noteApi = mockk<NoteApi>(relaxed = true)
    private val identityRecheck = mockk<com.pingolin.note.domain.repository.IdentityRecheck>(relaxed = true)
    private val deps = object : NoteUnifiedPushReceiver.Deps {
        override fun sessionManager() = sessionManager
        override fun identityRecheck() = identityRecheck
    }

    private val board = "3f2c8f4e-9a51-4b8e-8d2a-6c1e0b7d5a90"
    private val otherBoard = "9a0c7a18-5f4b-4d7e-8f0e-1c2b3d4e5f60"
    private val notice = "A card was assigned to you" to "Tap to open the board"

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        every { sessionManager.isLoggedIn() } returns true
        every { sessionManager.areShareNotificationsEnabled() } returns true
    }

    private fun dispatched(refId: String) = """{"type":"tickle","kind":"board_card","refId":"$refId"}"""

    private fun unifiedPush(refId: String = board) = NoteUnifiedPushReceiver().apply { depsForTest = deps }
        .onMessage(context, PushMessage(dispatched(refId).toByteArray(), true), "default")

    private fun handler() = NoteTickleHandler(context, sessionManager, noteApi, identityRecheck)

    private val tray get() = shadowOf(context.getSystemService(NotificationManager::class.java)).allNotifications

    private fun posted(): List<Pair<String?, String?>> = tray.map {
        it.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() to
            it.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
    }

    /** The note a notice's tap opens (MainActivity's deep link), or null for the app's home. */
    private fun opens(notification: Notification): String? =
        shadowOf(notification.contentIntent).savedIntent.getStringExtra(MainActivity.EXTRA_OPEN_NOTE_ID)

    @Test
    fun `tickle handler - a board card push posts the notice, which opens the note`() = runTest {
        handler().handle("board_card", "tickle", board)
        assertEquals(listOf(notice), posted())
        assertEquals(board, opens(tray.single()))
    }

    @Test
    fun `unifiedpush - the dispatcher's board_card payload posts the notice, which opens the note`() {
        unifiedPush()
        assertEquals(listOf(notice), posted())
        assertEquals(board, opens(tray.single()))
    }

    /** One entry a board: a second card on the same board replaces it, another board's stands beside it,
     *  and each opens its own board (PendingIntents that differ only in extras would be one). */
    @Test
    fun `one entry a board, each opening its own board`() = runTest {
        unifiedPush(board)
        unifiedPush(board.uppercase())
        assertEquals(1, tray.size)
        handler().handle("board_card", "tickle", otherBoard)
        assertEquals(2, tray.size)
        assertEquals(setOf(board, otherBoard), tray.map { opens(it) }.toSet())
    }

    /** The push is the server's word: a refId that is not an id never reaches the page's address. */
    @Test
    fun `a refId that is not a note id opens the app, not a page`() {
        unifiedPush("../settings")
        assertEquals(listOf(notice), posted())
        assertNull(opens(tray.single()))
        assertNull(BoardCardNotice.noteId("$board/../x"))
        assertNull(BoardCardNotice.noteId(null))
        assertEquals(board, BoardCardNotice.noteId(" ${board.uppercase()} "))
    }

    @Test
    fun `the Shared notes switch gates it`() = runTest {
        every { sessionManager.areShareNotificationsEnabled() } returns false
        handler().handle("board_card", "tickle", board)
        unifiedPush()
        assertEquals(emptyList<Pair<String?, String?>>(), posted())
    }

    /** A minor whose device is in Vermont: only with `shared_notes` on. */
    @Test
    fun `a Vermont minor gets it only with shared notes on`() = runTest {
        every { sessionManager.isMinorAccount() } returns true
        every { sessionManager.getVermontAnswer() } returns true
        every { sessionManager.getMinorKindsOn() } returns setOf("reminders")
        handler().handle("board_card", "tickle", board)
        unifiedPush()
        assertEquals(emptyList<Pair<String?, String?>>(), posted())
        every { sessionManager.getVermontAnswer() } returns false
        unifiedPush()
        assertEquals(listOf(notice), posted())
    }

    @Test
    fun `nothing while signed out`() = runTest {
        every { sessionManager.isLoggedIn() } returns false
        handler().handle("board_card", "tickle", board)
        assertEquals(emptyList<Pair<String?, String?>>(), posted())
    }

    /** While a store age check holds the app for this account, a push wakes nothing. */
    @Test
    fun `nothing while a store age check holds the app`() = runTest {
        val account = "0a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d"
        every { sessionManager.getUserId() } returns account
        val marks = com.pingolin.note.storeage.FileStoreAgeMarks.of(context)
        marks.holdYounger(account)
        try {
            handler().handle("board_card", "tickle", board)
            unifiedPush()
            assertEquals(emptyList<Pair<String?, String?>>(), posted())
        } finally {
            marks.releaseYounger()
        }
    }

    /** The words are the app's, in the language the phone shows. */
    @Test
    fun `the notice speaks the phone's language`() {
        val config = Configuration(context.resources.configuration).apply { setLocale(Locale.GERMAN) }
        val german = context.createConfigurationContext(config)
        assertEquals("Dir wurde eine Karte zugewiesen", german.getString(com.pingolin.note.R.string.notif_board_card_title))
        assertEquals("Tippe, um das Board zu öffnen", german.getString(com.pingolin.note.R.string.notif_board_card_text))
    }
}
