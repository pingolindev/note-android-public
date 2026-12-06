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
 * Seals alone (post-quantum): a share's content key from its X-Wing seal when the share carries
 * no classical box, if the seal verifies under `signerHex` (the sender's pinned key, or at a
 * first contact the directory's key for this owner) and opens with the root this device holds,
 * or a restored earlier one. Null for anything else. The SDK's CryptoManager.openNoteShareSeal;
 * Note web's openNoteShareXWingSeal.
 */
interface ShareSealOpener {
    /** Whether this device opens such shares (it holds the account root), and so asks for them. */
    fun canOpen(): Boolean

    fun open(
        sealBase64: String,
        signatureHex: String,
        signerHex: String,
        senderUserId: String,
        recipientUserId: String,
        itemId: String,
        generation: UInt,
        /** The seal signature's ML-DSA half and the sender's pinned ML-DSA key ([ShareSealChecker]). */
        mldsaHalfHex: String?,
        signerMldsaHex: String?,
    ): ByteArray?

    companion object {
        /** Opens nothing and asks for nothing. */
        val NONE = object : ShareSealOpener {
            override fun canOpen() = false
            override fun open(
                sealBase64: String, signatureHex: String, signerHex: String, senderUserId: String,
                recipientUserId: String, itemId: String, generation: UInt, mldsaHalfHex: String?, signerMldsaHex: String?,
            ): ByteArray? = null
        }
    }
}
