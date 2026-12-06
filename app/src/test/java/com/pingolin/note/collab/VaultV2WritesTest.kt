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

package com.pingolin.note.collab

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Note vault key v2 writes (post-quantum): native writes go under v2 only with writers on
 * and a reading, under ten minutes old, of the account reading v2 (`pq_reads.note` bit 2),
 * as Note web decides (ui lib/vaultWriter.ts).
 */
class VaultV2WritesTest {
    private val wasEnabled = PqWriters.enabled
    private val wasFetch = VaultV2Writes.fetchNoteReads
    private val wasScope = VaultV2Writes.scope
    private val wasNow = VaultV2Writes.now
    private var clock = 1_000_000L
    private var asked = 0
    private var answer: Int? = 3

    @Before
    fun setUp() {
        VaultV2Writes.forget()
        PqWriters.enabled = { true }
        VaultV2Writes.now = { clock }
        VaultV2Writes.fetchNoteReads = { asked++; answer }
    }

    @After
    fun tearDown() {
        PqWriters.enabled = wasEnabled
        VaultV2Writes.fetchNoteReads = wasFetch
        VaultV2Writes.scope = wasScope
        VaultV2Writes.now = wasNow
        VaultV2Writes.forget()
    }

    @Test
    fun `with writers off nothing is asked and writes stay under v1`() = runTest {
        PqWriters.enabled = { false }
        VaultV2Writes.scope = this
        assertFalse(VaultV2Writes.allowed())
        advanceUntilIdle()
        assertEquals(0, asked)
    }

    @Test
    fun `with no reading the write stays under v1 and one reading is asked for, then v2`() = runTest {
        VaultV2Writes.scope = this
        assertFalse(VaultV2Writes.allowed())
        assertFalse(VaultV2Writes.allowed())
        advanceUntilIdle()
        assertEquals(1, asked)
        assertTrue(VaultV2Writes.allowed())
        assertEquals(1, asked)
    }

    @Test
    fun `an account with a session that does not read v2 stays at v1`() = runTest {
        answer = 1
        VaultV2Writes.scope = this
        VaultV2Writes.allowed()
        advanceUntilIdle()
        assertFalse(VaultV2Writes.allowed())
        assertEquals(1, asked)
    }

    @Test
    fun `a reading ten minutes old is asked for again, and the write is under v1 meanwhile`() = runTest {
        VaultV2Writes.scope = this
        VaultV2Writes.allowed()
        advanceUntilIdle()
        assertTrue(VaultV2Writes.allowed())

        clock += VaultV2Writes.FRESH_MS
        answer = 1
        assertFalse(VaultV2Writes.allowed())
        advanceUntilIdle()
        assertEquals(2, asked)
        assertFalse(VaultV2Writes.allowed())
    }

    @Test
    fun `an answer asked for before a sign-out is dropped`() = runTest {
        val held = CompletableDeferred<Unit>()
        VaultV2Writes.fetchNoteReads = { asked++; held.await(); 3 }
        VaultV2Writes.scope = this
        VaultV2Writes.allowed()
        runCurrent()
        VaultV2Writes.forget()
        held.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, asked)

        VaultV2Writes.fetchNoteReads = { asked++; 3 }
        assertFalse(VaultV2Writes.allowed())
        advanceUntilIdle()
        assertEquals(2, asked)
        assertTrue(VaultV2Writes.allowed())
    }

    @Test
    fun `no answer, or a failed one, keeps the write under v1 and the next write asks again`() = runTest {
        answer = null
        VaultV2Writes.scope = this
        VaultV2Writes.allowed()
        advanceUntilIdle()
        VaultV2Writes.fetchNoteReads = { asked++; throw java.io.IOException("no network") }
        assertFalse(VaultV2Writes.allowed())
        advanceUntilIdle()
        assertFalse(VaultV2Writes.allowed())
        advanceUntilIdle()
        assertEquals(3, asked)
    }

    @Test
    fun `the me reply carries the account's reads, and one from an older server none`() {
        val gson = com.google.gson.Gson()
        val type = com.pingolin.note.data.remote.dto.UserResponse::class.java
        val me = gson.fromJson("""{"id":"u-1","email":"a@example.com","pq_reads":{"track":1,"note":3}}""", type)
        assertEquals(3, me.pqReads?.note)
        assertEquals(1, me.pqReads?.track)
        val older = gson.fromJson("""{"id":"u-1","email":"a@example.com"}""", type)
        assertEquals(null, older.pqReads)
    }
}

