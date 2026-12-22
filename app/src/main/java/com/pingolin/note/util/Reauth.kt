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

package com.pingolin.note.util

import com.pingolin.note.data.remote.api.AuthApi
import com.pingolin.note.data.remote.dto.ApiErrors
import com.pingolin.note.data.remote.dto.SrpStep2Request
import com.pingolin.note.ui.auth.AuthViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The password check before an account-wide change: deleting the account, and
 * moving it to a younger age group (store age checks). One check, so both ask
 * the same way and say the same things.
 *
 * Zero-knowledge SRP step-up against `/auth/reauth/srp/step1|step2`: it mirrors
 * the login handshake, but the server identifies the account from the session
 * instead of an email, so step 1 is bodyless. A wrong password fails proof
 * verification server-side and comes back 401 `invalid_credentials`.
 */
object Reauth {

    const val WRONG_PASSWORD = "Invalid password"

    /** The server refused the password itself. */
    class WrongPassword : Exception(WRONG_PASSWORD)

    /**
     * A short-lived reauth token for this session. Throws with a line in this
     * app's words ([WrongPassword] for a refused password; the server's text is
     * never shown). [password] is cleared on every path.
     */
    suspend fun token(authApi: AuthApi, sessionManager: SessionManager, password: CharArray): String {
        try {
            val email = sessionManager.getEmail()
                ?: throw Exception(AuthViewModel.REAUTH_SERVER_PROOF_REJECTED)

            val step1Response = authApi.reauthStep1()
            val step1 = step1Response.body()?.data
            if (!step1Response.isSuccessful || step1 == null) {
                throw Exception(ApiErrors.plainLine(step1Response, AuthViewModel.REAUTH_SERVER_PROOF_REJECTED))
            }

            // bcrypt preprocessing + the SRP modpow are CPU-bound; keep them off
            // the main thread exactly as the login handshake does. SrpClientSession
            // takes a String, same constraint AuthViewModel's login path lives
            // with, so the copy is made as late as possible and the caller's
            // CharArray is still cleared in the `finally` below.
            val (session, proof) = withContext(Dispatchers.Default) {
                val session = SrpClient.createSession()
                session.step1(email, String(password), step1.bcryptSalt)
                session to session.step2(step1.salt, step1.serverPublic)
            }

            val step2Response = authApi.reauthStep2(
                SrpStep2Request(
                    sessionId = step1.sessionId,
                    clientPublic = proof.clientPublic,
                    clientProof = proof.clientProof,
                    loginKey = proof.loginKey,
                )
            )
            val step2 = step2Response.body()?.data
            if (!step2Response.isSuccessful || step2 == null) {
                val refusal = ApiErrors.codeOf(step2Response)
                // A wrong password fails the proof server-side; its other 401, an
                // expired handshake, is not one.
                if (step2Response.code() == 401 && refusal == "invalid_credentials") throw WrongPassword()
                throw Exception(ApiErrors.plainLine(step2Response.code(), refusal, AuthViewModel.REAUTH_SERVER_PROOF_REJECTED))
            }
            // The reauth token is used only if the server proved it holds this
            // account's verifier: never "Invalid password" here. No M2 only
            // after the server took the login key this app sent, as at
            // sign-in.
            val proven = if (step2.serverProof.isNullOrEmpty()) {
                proof.loginKey != null
            } else {
                AuthViewModel.serverProofMatches(
                    proof.clientPublic, proof.clientProof, session.sessionKeyBase64(), step2.serverProof,
                )
            }
            if (!proven) {
                throw Exception(AuthViewModel.REAUTH_SERVER_PROOF_REJECTED)
            }
            return step2.reauthToken
        } finally {
            SrpClient.clearCharArray(password)
        }
    }
}
