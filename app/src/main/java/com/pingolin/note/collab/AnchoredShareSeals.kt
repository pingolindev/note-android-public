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
 * The anchor for Note's share seals: the lowest content-key generation, per account and item,
 * at which this phone saw a share seal whose ML-DSA half verified under the sender's pinned
 * ML-DSA key (util.SharePairsAnchorStore).
 */
interface SharePairsAnchor {
    /** Whether a seal of [itemId] at [generation] needs its ML-DSA half here. */
    fun halfRequired(itemId: String, generation: Long): Boolean

    /** A seal of [itemId] at [generation] came with a half that verified: the anchor comes down to it. */
    fun noteVerifiedHalf(itemId: String, generation: Long)
}

/** A half came and an ML-DSA key is pinned for its sender: a seal that stands had it verified. */
internal fun halfChecked(mldsaHalfHex: String?, signerMldsaHex: String?): Boolean =
    !mldsaHalfHex.isNullOrBlank() && !signerMldsaHex.isNullOrBlank()

/**
 * [inner] with the anchor: from the item's anchor on, a seal without its half is "aside" (the box
 * stands, as for a seal whose signature fails); a "same" whose half was checked lowers the anchor.
 */
class AnchoredShareSealChecker(
    private val inner: ShareSealChecker,
    private val anchors: SharePairsAnchor,
) : ShareSealChecker {
    override fun check(
        contentKey: ByteArray,
        sealBase64: String,
        signatureHex: String,
        signerHex: String,
        senderUserId: String,
        recipientUserId: String,
        itemId: String,
        generation: UInt,
        mldsaHalfHex: String?,
        signerMldsaHex: String?,
    ): String {
        if (mldsaHalfHex.isNullOrBlank() && anchors.halfRequired(itemId, generation.toLong())) return "aside"
        val verdict = inner.check(
            contentKey, sealBase64, signatureHex, signerHex, senderUserId, recipientUserId, itemId, generation,
            mldsaHalfHex, signerMldsaHex,
        )
        if (verdict == "same" && halfChecked(mldsaHalfHex, signerMldsaHex)) anchors.noteVerifiedHalf(itemId, generation.toLong())
        return verdict
    }
}

/**
 * [inner] with the anchor: from the item's anchor on, a seal alone without its half opens nothing;
 * one that opens with a checked half lowers the anchor.
 */
class AnchoredShareSealOpener(
    private val inner: ShareSealOpener,
    private val anchors: SharePairsAnchor,
) : ShareSealOpener {
    override fun canOpen(): Boolean = inner.canOpen()

    override fun open(
        sealBase64: String,
        signatureHex: String,
        signerHex: String,
        senderUserId: String,
        recipientUserId: String,
        itemId: String,
        generation: UInt,
        mldsaHalfHex: String?,
        signerMldsaHex: String?,
    ): ByteArray? {
        if (mldsaHalfHex.isNullOrBlank() && anchors.halfRequired(itemId, generation.toLong())) return null
        val key = inner.open(
            sealBase64, signatureHex, signerHex, senderUserId, recipientUserId, itemId, generation, mldsaHalfHex, signerMldsaHex,
        )
        if (key != null && halfChecked(mldsaHalfHex, signerMldsaHex)) anchors.noteVerifiedHalf(itemId, generation.toLong())
        return key
    }
}
