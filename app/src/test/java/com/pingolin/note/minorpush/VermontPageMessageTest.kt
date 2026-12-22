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

import io.mockk.mockk
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The page inside the app posts `'notifications'` on `pingolinNudge` after
 * it turned a kind on (note/ui lib/vermont.ts askShellForNotifications):
 * that message, and only that one, makes the shell ask for the system's
 * permission. Every other message stays the page's sync nudge.
 */
class VermontPageMessageTest {

    private fun check() = VermontCheck(mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true))

    @Test
    fun `the page's word is the one note-ui posts`() {
        assertEquals("notifications", VermontCheck.PAGE_TURNED_KIND_ON)
    }

    @Test
    fun `'notifications' reaches the screen showing the page, and nothing else does`() = runTest(UnconfinedTestDispatcher()) {
        val vermont = check()
        val heard = async { withTimeoutOrNull(1_000) { vermont.kindTurnedOn.first() } }
        assertFalse(vermont.pageMessage("sync"))
        assertFalse(vermont.pageMessage(null))
        assertFalse(vermont.pageMessage("Notifications"))
        assertTrue(vermont.pageMessage("notifications"))
        assertNotNull(heard.await())
    }

    @Test
    fun `a sync message makes no ask`() = runTest(UnconfinedTestDispatcher()) {
        val vermont = check()
        val heard = async { withTimeoutOrNull(200) { vermont.kindTurnedOn.first() } }
        vermont.pageMessage("sync")
        assertNull(heard.await())
    }
}
