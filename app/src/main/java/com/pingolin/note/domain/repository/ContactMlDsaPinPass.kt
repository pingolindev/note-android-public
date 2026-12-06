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
import com.pingolin.note.data.remote.dto.PublicKeyLookupRequest
import com.pingolin.note.util.AccountIds
import com.pingolin.note.util.SenderKeyPinStore

/**
 * The pass that pins contacts' ML-DSA keys (post-quantum signatures) beside the keys
 * pinned for them, after an inbox refresh.
 *
 * It asks `/users/public-keys` with include_mldsa only about contacts pinned here with no ML-DSA
 * key yet, each at most once an hour in a process (a contact who never published one would
 * otherwise be asked about on every refresh): about 10 KB of hex a contact. Each key goes through
 * [SenderKeyPinStore.pinMldsa], which takes it only beside a matching pin and only when the
 * statement verifies with the pinned signing key. Nothing here fails the refresh: a refusal or a
 * failure waits for the next one.
 */
class ContactMlDsaPinPass(
    private val noteApi: NoteApi,
    private val pinStore: SenderKeyPinStore,
    private val verifier: AccountStatementVerifier,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val asked = HashMap<String, Long>()

    data class Outcome(
        val asked: List<String> = emptyList(),
        val pinned: List<String> = emptyList(),
        val matched: List<String> = emptyList(),
        /** Another key than the one pinned: refused, the pinned key stays. */
        val changed: List<String> = emptyList(),
        val refused: List<String> = emptyList(),
    )

    /** Pins the ML-DSA keys of [contacts] (account id to the address the lookup takes) for [forAccount]. */
    suspend fun run(contacts: List<Pair<String, String>>, forAccount: String?): Outcome {
        val byId = LinkedHashMap<String, String>()
        for ((userId, email) in contacts) {
            val id = AccountIds.canonical(userId) ?: continue
            if (id in byId) continue
            val pin = runCatching { pinStore.getPinned(id, forAccount) }.getOrNull() ?: continue
            if (pin.isConflict || pin.mldsaPubHex != null) continue
            val due = synchronized(asked) { asked[id]?.let { now() - it >= ASK_INTERVAL_MS } ?: true }
            if (due) byId[id] = email
        }
        if (byId.isEmpty()) return Outcome()
        synchronized(asked) { for (id in byId.keys) asked[id] = now() }
        val pinned = mutableListOf<String>(); val matched = mutableListOf<String>()
        val changed = mutableListOf<String>(); val refused = mutableListOf<String>()
        val done = HashSet<String>()
        for (batch in byId.values.toList().chunked(LOOKUP_MAX)) {
            val askedHere = batch.map { it.lowercase() }.toSet()
            val users = try {
                noteApi.lookupPublicKeys(PublicKeyLookupRequest(batch, includeMldsa = true)).body()?.data?.users
            } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            } ?: continue
            for (u in users) {
                val id = u.userId?.let { AccountIds.canonical(it) } ?: continue
                // An address this batch asked about, and the account asked about under it; each once.
                if (id in done || u.email.lowercase() !in askedHere || !byId[id].equals(u.email, ignoreCase = true)) continue
                done += id
                val sharing = u.sharingPublicKey ?: continue
                val signing = u.signingPublicKey ?: continue
                val kem = u.kemPublicKey ?: continue
                val mldsa = u.mldsaPublicKey ?: continue
                val ed25519 = u.pqKeysSignature ?: continue
                val mldsaSignature = u.pqKeysMldsaSignature ?: continue
                try {
                    val state = pinStore.pinMldsa(id, signing, sharing, mldsa, { pinnedSigning ->
                        verifier.verifies(id, sharing, pinnedSigning, kem, mldsa, ed25519, mldsaSignature)
                    }, forAccount, kemPubHex = kem)
                    when (state) {
                        SenderKeyPinStore.MlDsaPinState.NewPinning -> pinned += id
                        SenderKeyPinStore.MlDsaPinState.Matched -> matched += id
                        SenderKeyPinStore.MlDsaPinState.Changed -> {
                            changed += id
                            android.util.Log.w(TAG, "$id's ML-DSA key differs from the one pinned; the pinned one stays")
                        }
                    }
                } catch (e: Exception) {
                    refused += id
                    android.util.Log.w(TAG, "ML-DSA key of $id not pinned (${e.javaClass.simpleName})")
                }
            }
        }
        return Outcome(byId.keys.toList(), pinned, matched, changed, refused)
    }

    companion object {
        private const val TAG = "ContactMlDsaPinPass"
        const val ASK_INTERVAL_MS = 60L * 60 * 1000
        /** At most this many addresses a lookup (the endpoint refuses more). */
        const val LOOKUP_MAX = 100
    }
}
