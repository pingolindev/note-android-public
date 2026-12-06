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

import com.pingolin.note.collab.NoteCrypto
import com.pingolin.note.collab.PqWriters
import com.pingolin.note.data.remote.api.NoteApi
import com.pingolin.note.data.remote.dto.ApiResponse
import com.pingolin.note.data.remote.dto.PublicKeyLookupEntry
import com.pingolin.note.data.remote.dto.PublicKeyLookupResponse
import com.pingolin.note.data.remote.dto.ShareNoteRequest
import com.pingolin.note.util.KeptWebTrustStore
import com.pingolin.note.util.SenderKeyPinStore
import com.pingolin.note.util.SessionManager
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response

/**
 * Post-quantum writers: a note fanned out to a notebook's people carries, beside each signed box,
 * the same key sealed to the recipient's listed X-Wing key, when this account's pins hold a signing
 * key for them naming the sharing key the box goes to.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class NotebookShareFanOutSealTest {
    private val me = "0e000000-0000-4000-8000-0000000000e1"
    private val zoe = "2b2b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d"
    private val note = "33333333-3333-4333-8333-333333333333"
    private val sharing = "cc".repeat(32)
    private val signing = "dd".repeat(32)
    private val kem = "a1".repeat(1216)
    private val statement = "b2".repeat(64)
    private val key = ByteArray(32) { 7 }

    private val noteApi = mockk<NoteApi>()
    private val noteCrypto = mockk<NoteCrypto>()
    private val sessionManager = mockk<SessionManager>()
    private val pinStore = mockk<SenderKeyPinStore>()
    private val keptTrust = mockk<KeptWebTrustStore>()
    private val sent = mutableListOf<ShareNoteRequest>()
    private var lookups = 0
    private val wasEnabled = PqWriters.enabled

    private val zoeRecipient = NotebookShareFanOut.Recipient(email = "zoe@example.test", permission = "edit", publicKey = sharing, userId = zoe)

    private fun fanOut() = NotebookShareFanOut(noteApi, noteCrypto, sessionManager, pinStore, mockk<NotebookRoster>(relaxed = true), keptTrust)

    @Before
    fun setUp() {
        PqWriters.enabled = { true }
        val b64 = { bytes: ByteArray -> android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP) }
        every { sessionManager.getUserId() } returns me
        every { sessionManager.getSharingPrivateKey() } returns b64(ByteArray(32) { 1 })
        every { sessionManager.getSigningPrivateKey() } returns b64(ByteArray(32) { 2 })
        every { noteCrypto.sealForRecipient(any(), any()) } returns "box"
        every { noteCrypto.deriveSharingPublicKey(any()) } returns "ab".repeat(32)
        every { noteCrypto.signNoteShareWrap(any(), any(), any(), any(), any(), any()) } returns "ef".repeat(64)
        every { noteCrypto.sealNoteShareContentKey(any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) } returns ("seal" to "seal-sig")
        every { pinStore.allowSealToRecipient(any(), any(), any()) } returns true
        // No X-Wing key pinned for anyone here unless a test says so.
        every { pinStore.allowSealToKem(any(), any(), any()) } returns true
        every { pinStore.peekPinned(zoe, me) } returns SenderKeyPinStore.PinRecord(signing, sharing, 0L)
        every { keptTrust.pins(me) } returns KeptWebTrustStore.Pins.Absent
        coEvery { noteApi.lookupPublicKeys(any()) } answers {
            lookups++
            Response.success(ApiResponse(success = true, data = PublicKeyLookupResponse(listOf(
                PublicKeyLookupEntry("zoe@example.test", zoe, sharing, signing, kem, statement),
            ))))
        }
        coEvery { noteApi.shareNote(note, any()) } answers {
            sent += secondArg<ShareNoteRequest>()
            Response.success(ApiResponse(success = true, data = Unit))
        }
    }

    @After
    fun tearDown() {
        PqWriters.enabled = wasEnabled
    }

    @Test
    fun `a pinned recipient's share carries a seal to their listed X-Wing key, checked under the pinned keys`() = runTest {
        assertTrue(fanOut().shareToRecipient(note, key, zoeRecipient, 3))

        val request = sent.single()
        assertEquals("box", request.wrappedKey)
        assertEquals("ef".repeat(64), request.wrapSignature)
        assertEquals("seal", request.pqWrappedKey)
        assertEquals("seal-sig", request.pqWrapSignature)
        verify { noteCrypto.sealNoteShareContentKey(key, note, 3u, me, zoe, sharing, signing, kem, statement, any()) }
    }

    /** The seal's signature goes as a pair: the ML-DSA half the SDK makes, beside the seal. */
    @Test
    fun `a seal goes with its signature's ML-DSA half when the SDK makes one`() = runTest {
        val asked = mutableListOf<List<Any>>()
        val signer = com.pingolin.note.collab.ShareSealHalfSigner { seal, sender, recipient, item, generation, kemHex ->
            asked += listOf(seal, sender, recipient, item, generation, kemHex)
            "dd".repeat(3309)
        }
        val withHalves = NotebookShareFanOut(noteApi, noteCrypto, sessionManager, pinStore, mockk<NotebookRoster>(relaxed = true), keptTrust, signer)
        assertTrue(withHalves.shareToRecipient(note, key, zoeRecipient, 3))

        assertEquals("dd".repeat(3309), sent.single().pqWrapSignatureMldsa)
        assertEquals(listOf(listOf<Any>("seal", me, zoe, note, 3u, kem)), asked)

        // Without a half from the SDK (no root here), the seal goes with its Ed25519 half alone.
        sent.clear()
        assertTrue(fanOut().shareToRecipient(note, key, zoeRecipient, 3))
        assertNull(sent.single().pqWrapSignatureMldsa)
        assertEquals("seal", sent.single().pqWrappedKey)
    }

    @Test
    fun `the page's kept pin decides over the app's own pin`() = runTest {
        // A kept pin naming another sharing key: no seal, though the app's own pin matches.
        every { keptTrust.pins(me) } returns KeptWebTrustStore.Pins.Held(mapOf(zoe to KeptWebTrustStore.Pin("ee".repeat(32), signing, false)))
        assertTrue(fanOut().shareToRecipient(note, key, zoeRecipient, 3))
        assertNull(sent.single().pqWrappedKey)

        // A kept pin naming this sharing key: sealed, under the kept signing key.
        sent.clear()
        val keptSigning = "12".repeat(32)
        every { keptTrust.pins(me) } returns KeptWebTrustStore.Pins.Held(mapOf(zoe to KeptWebTrustStore.Pin(sharing, keptSigning, false)))
        assertTrue(fanOut().shareToRecipient(note, key, zoeRecipient, 3))
        assertEquals("seal", sent.single().pqWrappedKey)
        verify { noteCrypto.sealNoteShareContentKey(any(), any(), any(), any(), any(), any(), keptSigning, any(), any(), any()) }
    }

    @Test
    fun `no seal without a pin, with pins that can't be read, without a listing, or with writers off - the box still goes`() = runTest {
        every { pinStore.peekPinned(zoe, me) } returns null
        assertTrue(fanOut().shareToRecipient(note, key, zoeRecipient, 3))

        every { pinStore.peekPinned(zoe, me) } returns SenderKeyPinStore.PinRecord(signing, sharing, 0L)
        every { keptTrust.pins(me) } returns KeptWebTrustStore.Pins.Unreadable
        assertTrue(fanOut().shareToRecipient(note, key, zoeRecipient, 3))

        every { keptTrust.pins(me) } returns KeptWebTrustStore.Pins.Absent
        coEvery { noteApi.lookupPublicKeys(any()) } throws java.io.IOException("offline")
        assertTrue(fanOut().shareToRecipient(note, key, zoeRecipient, 3))

        PqWriters.enabled = { false }
        assertTrue(fanOut().shareToRecipient(note, key, zoeRecipient, 3))

        assertEquals(4, sent.size)
        assertTrue(sent.all { it.wrappedKey == "box" && it.pqWrappedKey == null && it.pqWrapSignature == null })
        verify(exactly = 0) { noteCrypto.sealNoteShareContentKey(any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    /** The account's key statements: once the recipient's pair-signed statement named another
     *  X-Wing key here, the listed one gets no seal; the box goes alone. */
    @Test
    fun `a listed X-Wing key other than the one pinned from their statement gets no seal`() = runTest {
        every { pinStore.allowSealToKem(zoe, kem, any()) } returns false
        assertTrue(fanOut().shareToRecipient(note, key, zoeRecipient, 3))
        assertEquals("box", sent.single().wrappedKey)
        assertNull(sent.single().pqWrappedKey)
        verify(exactly = 0) { noteCrypto.sealNoteShareContentKey(any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a listing that names another account seals nothing`() = runTest {
        coEvery { noteApi.lookupPublicKeys(any()) } returns Response.success(ApiResponse(success = true, data = PublicKeyLookupResponse(listOf(
            PublicKeyLookupEntry("zoe@example.test", "5f2b8e2a-3c1d-4e5f-9a6b-7c8d9e0f1a2b", sharing, signing, kem, statement),
        ))))
        assertTrue(fanOut().shareToRecipient(note, key, zoeRecipient, 3))
        assertNull(sent.single().pqWrappedKey)
    }

    @Test
    fun `one fan-out asks the directory once for the same person`() = runTest {
        val f = fanOut()
        repeat(3) { assertTrue(f.shareToRecipient(note, key, zoeRecipient, 3)) }
        assertEquals(1, lookups)
        assertEquals(3, sent.count { it.pqWrappedKey == "seal" })
    }
}
