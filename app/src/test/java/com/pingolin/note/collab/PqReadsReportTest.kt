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
 */package com.pingolin.note.collab

import org.junit.Assert.assertEquals
import org.junit.Test

/** What a Note session reports (post-quantum readiness, bit 32 included). */
class PqReadsReportTest {

    @Test
    fun `with the root a build that writes seals reports 1, 2, 16 and 32`() {
        assertEquals(1 or 2 or 16 or 32, PqWriters.pqReadsToReport(holdsRoot = true, writersOn = true))
    }

    @Test
    fun `a build that writes no seals leaves 32 out`() {
        assertEquals(19, PqWriters.pqReadsToReport(holdsRoot = true, writersOn = false))
    }

    @Test
    fun `without the root nothing is reported`() {
        assertEquals(0, PqWriters.pqReadsToReport(holdsRoot = false, writersOn = true))
    }
}
