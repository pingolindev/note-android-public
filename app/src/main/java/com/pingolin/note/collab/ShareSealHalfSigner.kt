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

/**
 * Post-quantum signatures: the ML-DSA half (hex) of a share seal's signature, for a
 * request's `pq_wrap_signature_mldsa`: this account's ML-DSA signature, by the key its
 * root gives, over the digest the seal's Ed25519 half signs. The seal itself comes from
 * [NoteCrypto.sealNoteShareContentKey]. The SDK's CryptoManager.noteShareSealMldsaHalf,
 * with the root it holds; null without one, and then the seal goes with its Ed25519
 * half alone, as before.
 */
fun interface ShareSealHalfSigner {
    fun half(
        sealBase64: String,
        senderUserId: String,
        recipientUserId: String,
        itemId: String,
        generation: UInt,
        recipientKemHex: String,
    ): String?

    companion object {
        /** Signs nothing: seals go with their Ed25519 half alone. */
        val NONE = ShareSealHalfSigner { _, _, _, _, _, _ -> null }
    }
}
