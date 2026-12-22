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

package com.pingolin.note.storeage

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import com.pingolin.note.R
import com.pingolin.note.service.PinnedNoteService
import com.pingolin.note.util.SessionManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What a store age check's hold takes out of the shade: the pinned notes
 * showing there and nothing else, and the mark that puts them back at its end
 * belongs to the account.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class StoreAgeOutsideTheAppTest {

    private lateinit var context: Context
    private lateinit var nm: NotificationManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(PinnedNoteService.CHANNEL_PINNED_NOTES, "Pinned", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel("note_reminders", "Reminders", NotificationManager.IMPORTANCE_HIGH))
    }

    private fun post(id: Int, channel: String) = nm.notify(
        id,
        NotificationCompat.Builder(context, channel).setSmallIcon(R.drawable.ic_notification).setContentTitle("n$id").build(),
    )

    @Test
    fun `the hold takes only the pinned notes out of the shade, and says whether any was there`() {
        assertFalse("nothing showing: nothing to put back", PinnedNoteService.hideAllPinned(context))

        post(1001, PinnedNoteService.CHANNEL_PINNED_NOTES)
        post(1002, PinnedNoteService.CHANNEL_PINNED_NOTES)
        post(42, "note_reminders")
        assertTrue(PinnedNoteService.hideAllPinned(context))
        assertEquals(listOf(42), nm.activeNotifications.map { it.id })
    }

    @Test
    fun `the mark that puts them back is the account's`() {
        val session = SessionManager(context.getSharedPreferences("outside-the-app-test", Context.MODE_PRIVATE))
        session.saveTokens("access", "refresh")
        session.setPinnedHiddenForStoreAge(true)
        session.clearAccountScopedData()
        assertFalse("another account on the phone", session.isPinnedHiddenForStoreAge())

        session.setPinnedHiddenForStoreAge(true)
        session.clear()
        assertFalse("a sign-out", session.isPinnedHiddenForStoreAge())
    }
}
