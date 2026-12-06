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
 * Post-quantum reader: what a share's X-Wing seal (`pq_wrapped_key`, `pq_wrap_signature`,
 * served beside the classical box) says about the content key that box opened to: "same",
 * "another" (a tampered row: refuse the share like a bad signature) or "aside" (anything
 * missing, no root here, or it does not verify or open; the box stands). The SDK's
 * CryptoManager.checkNoteShareSeal, with the root it holds; Note web's
 * checkNoteShareXWingSeal.
 */
fun interface ShareSealChecker {
    fun check(
        contentKey: ByteArray,
        sealBase64: String,
        signatureHex: String,
        signerHex: String,
        senderUserId: String,
        recipientUserId: String,
        itemId: String,
        generation: UInt,
        /** The seal signature's ML-DSA half, as served; null when the sender made none. */
        mldsaHalfHex: String?,
        /** The sender's ML-DSA key as this app pinned it; null when none is pinned. */
        signerMldsaHex: String?,
    ): String

    companion object {
        /** Checks nothing: every seal is set aside. */
        val NONE = ShareSealChecker { _, _, _, _, _, _, _, _, _, _ -> "aside" }
    }
}
