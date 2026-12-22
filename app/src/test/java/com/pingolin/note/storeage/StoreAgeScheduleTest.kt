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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the app asks the store: T1 to T4 (StoreAgeSchedule). */
class StoreAgeScheduleTest {

    private val day = 24L * 60 * 60 * 1000
    private val now = 1_800_000_000_000L

    private fun due(
        firstLaunch: Boolean = false,
        signInPending: Boolean = false,
        foreground: Boolean = false,
        signedIn: Boolean = true,
        lastAsk: Long? = now - day,
        changes: List<SignificantChange>? = emptyList(),
    ) = StoreAgeSchedule.due(firstLaunch, signInPending, foreground, signedIn, lastAsk, changes, now)

    @Test
    fun `T1, the first launch after install, asks signed in or not`() {
        assertEquals(setOf(Trigger.FIRST_LAUNCH), due(firstLaunch = true, signedIn = false))
        assertEquals(setOf(Trigger.FIRST_LAUNCH), due(firstLaunch = true, signedIn = true))
        assertEquals(emptySet<Trigger>(), due(firstLaunch = false, signedIn = false, foreground = true, lastAsk = null))
    }

    @Test
    fun `T2, a sign-in, asks once signed in`() {
        assertEquals(setOf(Trigger.SIGN_IN), due(signInPending = true))
        // The session ended before the check: nothing to check against.
        assertEquals(emptySet<Trigger>(), due(signInPending = true, signedIn = false))
    }

    @Test
    fun `T3 asks on a launch or a return to the foreground, signed in, a year after the last ask`() {
        // 364 days: not yet. 365: yes.
        assertEquals(emptySet<Trigger>(), due(foreground = true, lastAsk = now - 364 * day))
        assertEquals(setOf(Trigger.YEARLY), due(foreground = true, lastAsk = now - 365 * day))
        // No ask kept (never asked, or a hold cleared it): yes.
        assertEquals(setOf(Trigger.YEARLY), due(foreground = true, lastAsk = null))
        // Not on moving between screens, and not signed out.
        assertEquals(emptySet<Trigger>(), due(foreground = false, lastAsk = null))
        assertEquals(emptySet<Trigger>(), due(foreground = true, lastAsk = null, signedIn = false))
    }

    @Test
    fun `a last ask in the future is a clock set back, past a day of slack it counts as none`() {
        assertFalse(StoreAgeSchedule.yearlyDue(now + day / 2, now))
        assertTrue(StoreAgeSchedule.yearlyDue(now + 2 * day, now))
    }

    @Test
    fun `T4 asks on the first launch on or after a change took effect`() {
        val change = SignificantChange("privacy-1.1", now - day)
        // Took effect after the last ask: yes.
        assertEquals(setOf(Trigger.CHANGE), due(foreground = true, lastAsk = now - 3 * day, changes = listOf(change)))
        // Asked since it took effect: no.
        assertEquals(emptySet<Trigger>(), due(foreground = true, lastAsk = now - day / 2, changes = listOf(change)))
        // Not in effect yet (filed ahead in Play Console): no.
        assertEquals(
            emptySet<Trigger>(),
            due(foreground = true, lastAsk = now - 3 * day, changes = listOf(SignificantChange("later", now + day))),
        )
        // The list not read yet: not due on its account (the read comes, then it is looked at).
        assertEquals(emptySet<Trigger>(), due(foreground = true, lastAsk = now - 3 * day, changes = null))
        // Only on a launch or a return to the foreground.
        assertEquals(emptySet<Trigger>(), due(foreground = false, lastAsk = now - 3 * day, changes = listOf(change)))
    }

    @Test
    fun `one ask can serve several triggers`() {
        assertEquals(
            setOf(Trigger.FIRST_LAUNCH, Trigger.SIGN_IN, Trigger.YEARLY),
            due(firstLaunch = true, signInPending = true, foreground = true, lastAsk = null),
        )
    }

    @Test
    fun `T2 takes T1's answer only within 10 minutes in the same process`() {
        val asked = 5_000L
        assertTrue(StoreAgeSchedule.reuseFirstLaunch(asked, asked))
        assertTrue(StoreAgeSchedule.reuseFirstLaunch(asked, asked + 10 * 60 * 1000 - 1))
        assertFalse(StoreAgeSchedule.reuseFirstLaunch(asked, asked + 10 * 60 * 1000))
        assertFalse(StoreAgeSchedule.reuseFirstLaunch(null, asked))
        assertFalse(StoreAgeSchedule.reuseFirstLaunch(asked, asked - 1))
    }
}
