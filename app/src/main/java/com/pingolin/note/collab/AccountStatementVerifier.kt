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
 * Whether an account statement vouches for its ML-DSA key (post-quantum signatures): both
 * signatures verify, the Ed25519 one under the signing key PINNED here for the account and the
 * ML-DSA one under the key the statement names. The SDK's CryptoManager.verifyAccountPqKeys;
 * Note web's accountPqKeysVerify. SenderKeyPinStore pins an ML-DSA key beside a contact's
 * classical keys only when this says yes.
 */
interface AccountStatementVerifier {
    fun verifies(
        userId: String,
        sharingHex: String,
        pinnedSigningHex: String,
        kemHex: String,
        mldsaHex: String,
        pqKeysSignatureHex: String,
        pqKeysMldsaSignatureHex: String,
    ): Boolean

    companion object {
        /** Vouches for nothing. */
        val NONE = object : AccountStatementVerifier {
            override fun verifies(
                userId: String, sharingHex: String, pinnedSigningHex: String, kemHex: String,
                mldsaHex: String, pqKeysSignatureHex: String, pqKeysMldsaSignatureHex: String,
            ) = false
        }
    }
}
