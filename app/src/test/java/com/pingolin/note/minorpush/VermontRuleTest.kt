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

import com.pingolin.note.minorpush.VermontRule.Kind
import com.pingolin.note.minorpush.VermontRule.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * The night window and the per-kind rule, at the
 * window's edges: [00:00, 06:01) America/New_York.
 */
class VermontRuleTest {

    private fun at(iso: String) = Instant.parse(iso)

    @Test
    fun `the window in winter - 00-00 to 06-00-59 held, 23-59-59 and 06-01 not`() {
        // 2027-01-15, New York on UTC-5.
        assertTrue(VermontRule.night(at("2027-01-15T05:00:00Z")))
        assertTrue(VermontRule.night(at("2027-01-15T11:00:59Z")))
        assertFalse(VermontRule.night(at("2027-01-15T04:59:59Z")))
        assertFalse(VermontRule.night(at("2027-01-15T11:01:00Z")))
    }

    @Test
    fun `the window in summer`() {
        // 2027-07-15, New York on UTC-4.
        assertTrue(VermontRule.night(at("2027-07-15T04:00:00Z")))
        assertTrue(VermontRule.night(at("2027-07-15T10:00:59Z")))
        assertFalse(VermontRule.night(at("2027-07-15T03:59:59Z")))
        assertFalse(VermontRule.night(at("2027-07-15T10:01:00Z")))
    }

    @Test
    fun `both 2027 clock changes`() {
        // 2027-03-14: 02:00 EST jumps to 03:00 EDT. Midnight is still EST (05:00Z), 06:01 is EDT (10:01Z).
        assertTrue(VermontRule.night(at("2027-03-14T05:00:00Z")))
        assertTrue(VermontRule.night(at("2027-03-14T10:00:59Z")))
        assertFalse(VermontRule.night(at("2027-03-14T10:01:00Z")))
        assertFalse(VermontRule.night(at("2027-03-14T04:59:59Z")))
        // 2027-11-07: 02:00 EDT falls back to 01:00 EST. Midnight is EDT (04:00Z), 06:01 is EST (11:01Z).
        assertTrue(VermontRule.night(at("2027-11-07T04:00:00Z")))
        assertTrue(VermontRule.night(at("2027-11-07T11:00:59Z")))
        assertFalse(VermontRule.night(at("2027-11-07T11:01:00Z")))
        assertFalse(VermontRule.night(at("2027-11-07T03:59:59Z")))
    }

    @Test
    fun `the release is the next 06-01 in Vermont`() {
        assertEquals(at("2027-01-15T11:01:00Z"), VermontRule.nextRelease(at("2027-01-15T07:30:00Z")))
        assertEquals("06:01 itself is past: the next day", at("2027-01-16T11:01:00Z"), VermontRule.nextRelease(at("2027-01-15T11:01:00Z")))
        assertEquals(at("2027-01-16T11:01:00Z"), VermontRule.nextRelease(at("2027-01-15T23:00:00Z")))
        // Across the spring change: 06:01 EDT.
        assertEquals(at("2027-03-14T10:01:00Z"), VermontRule.nextRelease(at("2027-03-14T05:30:00Z")))
    }

    @Test
    fun `anyone but a Vermont minor - always shown`() {
        val night = at("2027-01-15T06:00:00Z")
        for (kind in Kind.entries) {
            assertEquals(Verdict.SHOW, VermontRule.verdict(false, kind, emptySet(), night, holdable = true))
            assertEquals(Verdict.SHOW, VermontRule.verdict(false, kind, emptySet(), night, holdable = false))
        }
    }

    @Test
    fun `a Vermont minor - a kind off is never shown, by day or at night`() {
        val day = at("2027-01-15T17:00:00Z")
        val night = at("2027-01-15T06:00:00Z")
        for (now in listOf(day, night)) {
            assertEquals(Verdict.DROP, VermontRule.verdict(true, Kind.REMINDERS, setOf("shared_notes"), now, holdable = true))
            assertEquals(Verdict.DROP, VermontRule.verdict(true, Kind.SHARED_NOTES, setOf("reminders"), now, holdable = false))
            // No kind turns the plan-limit notice on.
            assertEquals(Verdict.DROP, VermontRule.verdict(true, Kind.OTHER, setOf("reminders", "shared_notes"), now, holdable = false))
        }
    }

    @Test
    fun `a Vermont minor - a kind on shows by day, and at night a reminder waits while a push notice is dropped`() {
        val on = setOf("reminders", "shared_notes")
        assertEquals(Verdict.SHOW, VermontRule.verdict(true, Kind.REMINDERS, on, at("2027-01-15T17:00:00Z"), holdable = true))
        assertEquals(Verdict.SHOW, VermontRule.verdict(true, Kind.SHARED_NOTES, on, at("2027-01-15T11:01:00Z"), holdable = false))
        assertEquals(Verdict.HOLD, VermontRule.verdict(true, Kind.REMINDERS, on, at("2027-01-15T06:00:00Z"), holdable = true))
        assertEquals(Verdict.DROP, VermontRule.verdict(true, Kind.SHARED_NOTES, on, at("2027-01-15T06:00:00Z"), holdable = false))
        assertEquals(Verdict.DROP, VermontRule.verdict(true, Kind.REMINDERS, on, at("2027-01-15T06:00:00Z"), holdable = false))
    }

    @Test
    fun `a pinned note put back outside active use waits at night, and only for a Vermont minor`() {
        assertEquals(Verdict.HOLD, VermontRule.repost(true, at("2027-01-15T06:00:00Z")))
        assertEquals(Verdict.SHOW, VermontRule.repost(true, at("2027-01-15T12:00:00Z")))
        assertEquals(Verdict.SHOW, VermontRule.repost(false, at("2027-01-15T06:00:00Z")))
    }

    @Test
    fun `a registration says the last answer for a minor, false once after, nothing for an adult`() {
        assertEquals(true, VermontRule.report(minor = true, answer = true, lastReported = null))
        assertEquals(false, VermontRule.report(minor = true, answer = false, lastReported = true))
        assertEquals("never known: not in Vermont", false, VermontRule.report(minor = true, answer = null, lastReported = null))
        assertEquals("no longer a minor: false once", false, VermontRule.report(minor = false, answer = null, lastReported = true))
        assertNull(VermontRule.report(minor = false, answer = null, lastReported = false))
        assertNull("an adult's app says nothing", VermontRule.report(minor = false, answer = null, lastReported = null))
    }
}
