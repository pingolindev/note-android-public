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

import java.util.Base64

/**
 * Note vault key v2 (post-quantum): the vault key derived from the account's root, which
 * newer clients of this account wrap content keys and seal items under. A read that uses
 * this account's CURRENT vault key tries v2 right after it, as Note web does; a read
 * under a previous identity's vault key never does. A v2 open counts as the key in use,
 * never as a recovered one. A write under the current vault key goes under v2 once
 * [VaultV2Writes] allows it ([forWrite]).
 */
object VaultV2 {
    /** This account's current vault key (v1) and its root, base64, as the session holds them. */
    @Volatile
    var session: () -> Pair<String?, String?> = { null to null }

    /** v2 from a root (base64), as the SDK derives it; tests swap it. */
    @Volatile
    var derive: (String) -> ByteArray? = ::deriveWithSdk

    @Volatile
    private var cached: Pair<String, ByteArray>? = null

    /** v2 when [vaultKey] is this account's current vault key and its root is held; else null. */
    fun forCurrent(vaultKey: ByteArray): ByteArray? {
        val (currentB64, rootB64) = session()
        if (currentB64 == null || rootB64 == null) return null
        val current = decode(currentB64) ?: return null
        if (current.size != 32 || !current.contentEquals(vaultKey)) return null
        cached?.let { (root, v2) -> if (root == rootB64) return v2 }
        val v2 = derive(rootB64)?.takeIf { it.size == 32 } ?: return null
        cached = rootB64 to v2
        return v2
    }

    /**
     * The key a write under [vaultKey] goes under: v2 when [vaultKey] is this account's current
     * vault key, its v2 is held and [VaultV2Writes] allows it; else [vaultKey] itself (v1, or a
     * previous identity's key, which a write never moves). With writers off the SDK is not asked.
     */
    fun forWrite(vaultKey: ByteArray): ByteArray {
        if (!PqWriters.enabled()) return vaultKey
        val v2 = forCurrent(vaultKey) ?: return vaultKey
        return if (VaultV2Writes.allowed()) v2 else vaultKey
    }

    /** [forCurrent] for a base64 vault key, base64. */
    fun forCurrentB64(vaultKeyB64: String): String? =
        decode(vaultKeyB64)?.let(::forCurrent)?.let { Base64.getEncoder().encodeToString(it) }

    /** [open] under [vaultKey], then under v2 when [vaultKey] is the current one. */
    fun <T : Any> open(vaultKey: ByteArray, open: (ByteArray) -> T?): T? =
        open(vaultKey) ?: forCurrent(vaultKey)?.let(open)

    /** Forget the derived key (a sign-out, or another account). */
    fun forget() {
        cached = null
    }

    private fun deriveWithSdk(rootB64: String): ByteArray? = try {
        uniffi.pingolin_mobile.CryptoManager().use { m ->
            m.importPqRoot(rootB64)
            m.noteVaultKeyV2Base64()?.let(::decode)
        }
    } catch (_: Exception) {
        null
    }

    private fun decode(b64: String): ByteArray? = try {
        Base64.getDecoder().decode(b64)
    } catch (_: IllegalArgumentException) {
        null
    }
}
