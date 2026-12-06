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

import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.util.Base64

/**
 * Note vault key v2, the native reader: a read under this account's current vault key
 * tries v2 right after it; a previous identity's vault key never does; v2 comes from
 * the stored root, derived once per root.
 */
class VaultV2Test {
    private val v1 = ByteArray(32) { 1 }
    private val v2 = ByteArray(32) { 2 }
    private val previous = ByteArray(32) { 3 }
    private val b64 = { b: ByteArray -> Base64.getEncoder().encodeToString(b) }
    private var derived = 0
    private val wasSession = VaultV2.session
    private val wasDerive = VaultV2.derive

    @Before
    fun setUp() {
        VaultV2.forget()
        VaultV2.session = { b64(v1) to "root-a" }
        VaultV2.derive = { root -> derived++; if (root == "root-a") v2 else ByteArray(32) { 9 } }
    }

    @After
    fun tearDown() {
        VaultV2.session = wasSession
        VaultV2.derive = wasDerive
        VaultV2.forget()
    }

    @Test
    fun `a read under the current vault key tries v2 next`() {
        val tried = mutableListOf<List<Byte>>()
        val opened = VaultV2.open(v1) { k -> tried += k.toList(); if (k.contentEquals(v2)) "note" else null }
        assertEquals("note", opened)
        assertEquals(listOf(v1.toList(), v2.toList()), tried)
    }

    @Test
    fun `what opens under the current key never asks for v2`() {
        assertEquals("note", VaultV2.open(v1) { "note" })
        assertEquals(0, derived)
    }

    @Test
    fun `a previous identity's vault key never tries v2`() {
        val tried = mutableListOf<List<Byte>>()
        assertNull(VaultV2.open(previous) { k -> tried += k.toList(); null })
        assertEquals(listOf(previous.toList()), tried)
        assertEquals(0, derived)
    }

    @Test
    fun `no root, no vault key or no derivation means no v2`() {
        VaultV2.session = { b64(v1) to null }
        assertNull(VaultV2.forCurrent(v1))
        VaultV2.session = { null to "root-a" }
        assertNull(VaultV2.forCurrent(v1))
        VaultV2.session = { "not base64!" to "root-a" }
        assertNull(VaultV2.forCurrent(v1))
        VaultV2.session = { b64(v1) to "root-a" }
        VaultV2.derive = { null }
        assertNull(VaultV2.forCurrent(v1))
    }

    @Test
    fun `v2 is derived once per root, again for another root, and after a sign-out`() {
        assertArrayEquals(v2, VaultV2.forCurrent(v1))
        assertArrayEquals(v2, VaultV2.forCurrent(v1))
        assertEquals(1, derived)
        VaultV2.session = { b64(v1) to "root-b" }
        assertArrayEquals(ByteArray(32) { 9 }, VaultV2.forCurrent(v1))
        assertEquals(2, derived)
        VaultV2.forget()
        VaultV2.forCurrent(v1)
        assertEquals(3, derived)
    }

    @Test
    fun `the base64 form, for the SDK's legacy-note decrypt`() {
        assertEquals(b64(v2), VaultV2.forCurrentB64(b64(v1)))
        assertNull(VaultV2.forCurrentB64(b64(previous)))
    }

    @Test
    fun `a write goes under v2 only for the current key, with writers on and the account reading v2`() = runTest {
        val wasEnabled = PqWriters.enabled
        val wasFetch = VaultV2Writes.fetchNoteReads
        val wasScope = VaultV2Writes.scope
        try {
            PqWriters.enabled = { true }
            VaultV2Writes.forget()
            VaultV2Writes.scope = this
            VaultV2Writes.fetchNoteReads = { 3 }
            // No reading yet: the key given, and one is asked for.
            assertArrayEquals(v1, VaultV2.forWrite(v1))
            advanceUntilIdle()
            assertArrayEquals(v2, VaultV2.forWrite(v1))
            // A previous identity's key never moves.
            assertArrayEquals(previous, VaultV2.forWrite(previous))
            // Writers off: the key given, and the SDK is not asked.
            PqWriters.enabled = { false }
            VaultV2.forget()
            val before = derived
            assertArrayEquals(v1, VaultV2.forWrite(v1))
            assertEquals(before, derived)
        } finally {
            PqWriters.enabled = wasEnabled
            VaultV2Writes.fetchNoteReads = wasFetch
            VaultV2Writes.scope = wasScope
            VaultV2Writes.forget()
        }
    }
}
