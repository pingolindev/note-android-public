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
import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.pingolin.note.receiver.ReminderReceiver
import com.pingolin.note.util.SessionManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Instant

/**
 * The app's own notifications for a minor whose device
 * is in Vermont: the gate as the receivers read it,
 * what a registration says, and a reminder or pinned
 * note held at night until 06:01 or the next app open.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class MinorPushesTest {

    private lateinit var context: Context
    private lateinit var session: SessionManager
    private val night = Instant.parse("2027-01-15T06:00:00Z")
    private val day = Instant.parse("2027-01-15T17:00:00Z")

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        session = SessionManager(context.getSharedPreferences("minor-pushes-test", Context.MODE_PRIVATE))
        session.saveTokens("access", "refresh")
    }

    @After
    fun tearDown() {
        MinorPushes.clock = Instant::now
    }

    private fun vermontMinor(kinds: Set<String>) {
        session.setMinorAccount(true)
        session.setVermontAnswer(true, 1L)
        session.setMinorKindsOn(kinds)
    }

    @Test
    fun `only a minor's account whose device was last in Vermont is held`() {
        assertFalse(MinorPushes.vermontMinor(session))
        session.setVermontAnswer(true, 1L)
        assertFalse("an adult's account, even so", MinorPushes.vermontMinor(session))
        session.setMinorAccount(true)
        assertTrue(MinorPushes.vermontMinor(session))
        session.setVermontAnswer(false, 2L)
        assertFalse(MinorPushes.vermontMinor(session))
    }

    @Test
    fun `push notices - the usual switch, then the kind, then never at night`() {
        MinorPushes.clock = { day }
        assertTrue("anyone else", MinorPushes.mayShowShare(session))
        vermontMinor(emptySet())
        assertFalse("shared_notes off", MinorPushes.mayShowShare(session))
        assertFalse("reminders off", MinorPushes.mayShowReminderPush(session))
        session.setMinorKindsOn(setOf("shared_notes", "reminders"))
        assertTrue(MinorPushes.mayShowShare(session))
        assertTrue(MinorPushes.mayShowReminderPush(session))
        MinorPushes.clock = { night }
        assertFalse(MinorPushes.mayShowShare(session))
        assertFalse(MinorPushes.mayShowReminderPush(session))
        // The usual switch still applies on its own.
        MinorPushes.clock = { day }
        session.setShareNotificationsEnabled(false)
        assertFalse(MinorPushes.mayShowShare(session))
    }

    @Test
    fun `a registration carries the answer for a minor and nothing for an adult, and records what it said`() {
        assertNull(MinorPushes.registrationVermont(session))
        session.setMinorAccount(true)
        assertEquals("never known", false, MinorPushes.registrationVermont(session))
        session.setVermontAnswer(true, 1L)
        assertEquals(true, MinorPushes.registrationVermont(session))
        MinorPushes.registered(session, true)
        assertEquals(true, session.getVermontReported())
        // Grown up: false, once.
        session.setMinorAccount(false)
        assertEquals(false, MinorPushes.registrationVermont(session))
        MinorPushes.registered(session, false)
        assertNull(MinorPushes.registrationVermont(session))
    }

    @Test
    fun `the page inside the app gets a minor's answer, never known as not in Vermont, and nothing for an adult`() {
        assertNull(MinorPushes.shellVermont(session))
        session.setVermontAnswer(true, 1L)
        assertNull("an adult's account, even so", MinorPushes.shellVermont(session))
        session.setMinorAccount(true)
        assertEquals(true, MinorPushes.shellVermont(session))
        session.setVermontAnswer(null, 0L)
        assertEquals(false, MinorPushes.shellVermont(session))
    }

    @Test
    fun `a reminder held at night waits for 06-01, with one alarm`() {
        vermontMinor(setOf("reminders"))
        MinorPushes.clock = { night }
        MinorPushes.holdReminder(context, session, "note-1")
        MinorPushes.holdReminder(context, session, "note-2")
        assertEquals(setOf("note-1", "note-2"), session.getMinorHeldReminders())
        val alarms = shadowOf(context.getSystemService(AlarmManager::class.java))
        assertEquals(1, alarms.scheduledAlarms.size)
        assertEquals(Instant.parse("2027-01-15T11:01:00Z").toEpochMilli(), alarms.scheduledAlarms.single().triggerAtTime)
    }

    @Test
    fun `at 06-01 or the next open, what was held shows, once`() {
        vermontMinor(setOf("reminders"))
        MinorPushes.clock = { night }
        MinorPushes.holdReminder(context, session, "note-1")
        MinorPushes.holdPinned(context, session)
        var pinnedPutBack = 0
        MinorPushes.release(context, session, opened = true) { pinnedPutBack++ }
        val sent = shadowOf(context as Application).broadcastIntents
        val reminder = sent.single { it.component?.className == ReminderReceiver::class.java.name }
        assertEquals("note-1", reminder.getStringExtra(ReminderReceiver.EXTRA_NOTE_ID))
        assertTrue("shown because the app is open", reminder.getBooleanExtra("opened", false))
        assertEquals(1, pinnedPutBack)
        assertTrue(session.getMinorHeldReminders().isEmpty())
        assertFalse(session.isMinorPinnedHeld())
        assertTrue("the alarm goes", shadowOf(context.getSystemService(AlarmManager::class.java)).scheduledAlarms.isEmpty())
        // Nothing left: a second release does nothing.
        MinorPushes.release(context, session, opened = true) { pinnedPutBack++ }
        assertEquals(1, pinnedPutBack)
    }

    @Test
    fun `the session's held items go at sign-out`() {
        vermontMinor(setOf("reminders"))
        MinorPushes.holdReminder(context, session, "note-1")
        session.clear()
        assertTrue(session.getMinorHeldReminders().isEmpty())
        assertFalse(session.isMinorAccount())
        assertNull(session.getVermontAnswer())
        assertTrue(session.getMinorKindsOn().isEmpty())
    }

    @Test
    fun `another account on the phone inherits none of it`() {
        vermontMinor(setOf("reminders", "shared_notes"))
        session.setVermontReported(true)
        session.setMinorHeldReminders(setOf("note-1"))
        session.setMinorPinnedHeld(true)
        session.setMinorPermissionAsked(setOf("reminders"))
        session.clearAccountScopedData()
        assertFalse(session.isMinorAccount())
        assertNull(session.getVermontAnswer())
        assertNull(session.getVermontReported())
        assertTrue(session.getMinorKindsOn().isEmpty())
        assertTrue(session.getMinorHeldReminders().isEmpty())
        assertFalse(session.isMinorPinnedHeld())
        assertTrue(session.getMinorPermissionAsked().isEmpty())
    }
}
