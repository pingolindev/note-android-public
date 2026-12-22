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

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * When the app asks whether the device is in Vermont, what it keeps, and when
 * it tells the server.
 */
class VermontEngineTest {

    private val minute = 60_000L

    /** What the phone keeps, as the session keeps it. */
    private class State : VermontState {
        override var minor = false
        override var answer: Boolean? = null
        override var checkedAt = 0L
        override var reported: Boolean? = null
    }

    private class Phone {
        var minorSays: Boolean? = true
        var regionSays: Boolean? = true
        var regionAsked = 0
        var kindsRead = 0
        var registered = 0
        val state = State()
        val engine = VermontEngine(
            state = state,
            readMinor = { minorSays },
            askRegion = {
                regionAsked++
                regionSays
            },
            refreshKinds = { kindsRead++ },
            registerAgain = {
                registered++
                // The registration goes through, saying what MinorPushes.registrationVermont says.
                state.reported = VermontRule.report(state.minor, state.answer, state.reported)
            },
        )
    }

    @Test
    fun `an adult's app never asks the Worker and never sends anything`() = runTest {
        val phone = Phone().apply { minorSays = false }
        phone.engine.run(force = true, now = 1_000L)
        assertEquals(0, phone.regionAsked)
        assertEquals(0, phone.registered)
        assertFalse(phone.state.minor)
        assertNull(phone.state.answer)
    }

    @Test
    fun `a minor's app asks, keeps the answer, and tells the server by registering again`() = runTest {
        val phone = Phone()
        phone.engine.run(force = false, now = 1_000L)
        assertEquals(1, phone.regionAsked)
        assertTrue(phone.state.minor)
        assertEquals(true, phone.state.answer)
        assertEquals(1_000L, phone.state.checkedAt)
        assertEquals(1, phone.registered)
        assertEquals("the kinds it turned on are read", 1, phone.kindsRead)
    }

    @Test
    fun `the Worker at most every 30 minutes, but at a sign-in`() = runTest {
        val phone = Phone()
        phone.engine.run(force = false, now = 0L + 31 * minute)
        phone.engine.run(force = false, now = 31 * minute + 29 * minute)
        assertEquals(1, phone.regionAsked)
        phone.engine.run(force = false, now = 31 * minute + 30 * minute)
        assertEquals(2, phone.regionAsked)
        phone.engine.run(force = true, now = 31 * minute + 31 * minute)
        assertEquals(3, phone.regionAsked)
    }

    @Test
    fun `only a change is sent`() = runTest {
        val phone = Phone()
        phone.engine.run(force = true, now = 1_000L)
        phone.engine.run(force = true, now = 2_000L)
        assertEquals("the same answer: nothing more", 1, phone.registered)
        phone.regionSays = false
        phone.engine.run(force = true, now = 3_000L)
        assertEquals(2, phone.registered)
        assertEquals(false, phone.state.reported)
    }

    @Test
    fun `can't tell - the last answer stands, never known - not in Vermont`() = runTest {
        val phone = Phone()
        phone.engine.run(force = true, now = 1_000L)
        phone.regionSays = null
        phone.engine.run(force = true, now = 2_000L)
        assertEquals(true, phone.state.answer)
        assertEquals("when it was last answered", 1_000L, phone.state.checkedAt)

        val never = Phone().apply { regionSays = null }
        never.engine.run(force = true, now = 1_000L)
        assertNull(never.state.answer)
        // Never known is reported as not in Vermont.
        assertEquals(false, never.state.reported)
    }

    @Test
    fun `the account unread - what was known stands`() = runTest {
        val phone = Phone()
        phone.engine.run(force = true, now = 1_000L)
        phone.minorSays = null
        phone.engine.run(force = true, now = 2_000L)
        assertTrue(phone.state.minor)
        assertEquals(true, phone.state.answer)
    }

    @Test
    fun `no longer a minor - not in Vermont is sent once, and the Worker is no longer asked`() = runTest {
        val phone = Phone()
        phone.engine.run(force = true, now = 1_000L)
        assertEquals(true, phone.state.reported)
        phone.minorSays = false
        phone.engine.run(force = true, now = 2_000L)
        assertNull(phone.state.answer)
        assertEquals(false, phone.state.reported)
        assertEquals(2, phone.registered)
        phone.engine.run(force = true, now = 3_000L)
        assertEquals("once", 2, phone.registered)
        assertEquals(1, phone.regionAsked)
    }

    @Test
    fun `not in Vermont - the kinds aren't needed`() = runTest {
        val phone = Phone().apply { regionSays = false }
        phone.engine.run(force = true, now = 1_000L)
        assertEquals(0, phone.kindsRead)
    }
}
