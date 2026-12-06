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
package com.pingolin.note.domain.repository

import com.pingolin.note.collab.AccountStatementVerifier
import com.pingolin.note.data.remote.api.NoteApi
import com.pingolin.note.data.remote.dto.ApiResponse
import com.pingolin.note.data.remote.dto.PublicKeyLookupEntry
import com.pingolin.note.data.remote.dto.PublicKeyLookupRequest
import com.pingolin.note.data.remote.dto.PublicKeyLookupResponse
import com.pingolin.note.util.SenderKeyPinStore
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response

/**
 * The contacts' ML-DSA pin pass: asks with include_mldsa only about contacts pinned
 * here with no ML-DSA key yet, each at most hourly; takes an answer only for the account asked
 * about under that address; verifies with the PINNED signing key; reports a changed key and a
 * refusal without failing; a lookup that fails waits for the next refresh.
 */
class ContactMlDsaPinPassTest {
    private val me = "00000000-0000-4000-8000-00000000000e"
    private val bob = "11111111-2222-4333-8444-555555555555"
    private val carol = "ca501ca5-0000-4000-8000-00000000ca51"
    private val eve = "e7e7e7e7-0000-4000-8000-0000000000e7"
    private val api = mockk<NoteApi>()
    private val pins = mockk<SenderKeyPinStore>()
    private val verifier = mockk<AccountStatementVerifier>()
    private var clock = 1_000_000L

    private fun entry(userId: String, email: String) = PublicKeyLookupEntry(
        email = email, userId = userId, sharingPublicKey = "aa".repeat(32), signingPublicKey = "bb".repeat(32),
        kemPublicKey = "cc", mldsaPublicKey = "dd".repeat(1952), pqKeysSignature = "ee", pqKeysMldsaSignature = "ff",
    )

    private fun pass(): ContactMlDsaPinPass {
        coEvery { api.lookupPublicKeys(any()) } returns Response.success(ApiResponse(success = true, data = PublicKeyLookupResponse(
            listOf(entry(bob, "bob@x.test"), entry(carol, "carol@x.test"), entry(eve, "mallory@x.test")))))
        every { pins.getPinned(any(), me) } returns SenderKeyPinStore.PinRecord("bb".repeat(32), "aa".repeat(32), 1L)
        val verify = slot<(String) -> Boolean>()
        every { pins.pinMldsa(any(), any(), any(), any(), capture(verify), me, any()) } answers {
            if (verify.captured("bb".repeat(32))) SenderKeyPinStore.MlDsaPinState.NewPinning else throw IllegalStateException("does not verify")
        }
        every { verifier.verifies(any(), any(), any(), any(), any(), any(), any()) } returns true
        return ContactMlDsaPinPass(api, pins, verifier) { clock }
    }

    @Test
    fun `asks about pinned contacts with no key, and pins only the account asked about under that address`() = runTest {
        val p = pass()
        val outcome = p.run(listOf(bob to "bob@x.test", carol.uppercase() to "carol@x.test", eve to "eve@x.test", bob to "bob@x.test"), me)
        assertEquals(listOf(bob, carol, eve), outcome.asked)
        assertEquals(listOf(bob, carol), outcome.pinned)
        coVerify { api.lookupPublicKeys(PublicKeyLookupRequest(listOf("bob@x.test", "carol@x.test", "eve@x.test"), includeMldsa = true)) }
        io.mockk.verify { verifier.verifies(bob, "aa".repeat(32), "bb".repeat(32), "cc", "dd".repeat(1952), "ee", "ff") }
    }

    @Test
    fun `asks nothing about the unpinned or those with a key, and each contact at most hourly`() = runTest {
        val p = pass()
        every { pins.getPinned(bob, me) } returns null
        every { pins.getPinned(carol, me) } returns SenderKeyPinStore.PinRecord("bb".repeat(32), "aa".repeat(32), 1L, "dd".repeat(1952))
        assertTrue(p.run(listOf(bob to "bob@x.test", carol to "carol@x.test"), me).asked.isEmpty())
        coVerify(exactly = 0) { api.lookupPublicKeys(any()) }

        every { pins.getPinned(bob, me) } returns SenderKeyPinStore.PinRecord("bb".repeat(32), "aa".repeat(32), 1L)
        assertEquals(listOf(bob), p.run(listOf(bob to "bob@x.test"), me).asked)
        assertTrue(p.run(listOf(bob to "bob@x.test"), me).asked.isEmpty())
        clock += ContactMlDsaPinPass.ASK_INTERVAL_MS
        assertEquals(listOf(bob), p.run(listOf(bob to "bob@x.test"), me).asked)
    }

    @Test
    fun `a statement that does not verify is refused, a changed key reported, and a failed lookup waits`() = runTest {
        val p = pass()
        every { verifier.verifies(carol, any(), any(), any(), any(), any(), any()) } returns false
        every { pins.pinMldsa(bob, any(), any(), any(), any(), me, any()) } returns SenderKeyPinStore.MlDsaPinState.Changed
        val outcome = p.run(listOf(bob to "bob@x.test", carol to "carol@x.test"), me)
        assertEquals(listOf(bob), outcome.changed)
        assertEquals(listOf(carol), outcome.refused)

        val offline = ContactMlDsaPinPass(api, pins, verifier) { clock }
        coEvery { api.lookupPublicKeys(any()) } throws java.io.IOException("offline")
        val o = offline.run(listOf(bob to "bob@x.test"), me)
        assertEquals(listOf(bob), o.asked)
        assertTrue(o.pinned.isEmpty() && o.refused.isEmpty())
    }
}
