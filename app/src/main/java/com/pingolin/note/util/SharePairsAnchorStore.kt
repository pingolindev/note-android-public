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

import android.content.Context
import android.content.SharedPreferences
import com.pingolin.note.collab.SharePairsAnchor
import org.json.JSONObject

/**
 * The anchor for Note's share seals: per account and item (a note or a notebook), the lowest
 * content-key generation at which this phone saw a share seal whose ML-DSA half verified
 * under the sender's pinned ML-DSA key. From it on, a seal of that item without its half is
 * refused as one whose signature fails
 * ([com.pingolin.note.collab.AnchoredShareSealChecker], [com.pingolin.note.collab.AnchoredShareSealOpener]);
 * below it, the Ed25519 half decides, as before. It only goes down and comes from nothing but a
 * verified half.
 *
 * Kept trust, like the pins and the generation floors, in its own encrypted preferences file, one
 * JSON map per account (`pairs_from:<canonical account id>`, item ids canonical): a logout and the
 * same account's next sign-in keep it, an erasure removes it ([AccountTrustTidy]). Logged out,
 * nothing is required and nothing kept. A map that can't be read requires nothing, as on a phone
 * that never saw a half, and says so in the log.
 */
class SharePairsAnchorStore internal constructor(
    /** Opens the store's file. Tests pass plain preferences: the encrypted ones need the Android
     *  Keystore, which Robolectric doesn't have. */
    private val openPrefs: () -> SharedPreferences,
    private val sessionManager: SessionManager,
) : SharePairsAnchor {

    constructor(context: Context, sessionManager: SessionManager) :
        this({ SecurePrefs.open(context, "note_share_pairs_from") }, sessionManager)

    private val prefs: SharedPreferences by lazy { openPrefs() }

    private fun keyFor(account: String) = "$KEY:$account"

    private fun account(): String? = AccountIds.canonical(sessionManager.getUserId())

    @Synchronized
    private fun anchors(account: String): MutableMap<String, Long> = try {
        val raw = prefs.getString(keyFor(account), null)
        if (raw == null) {
            mutableMapOf()
        } else {
            val json = JSONObject(raw)
            json.keys().asSequence()
                .mapNotNull { k -> json.optLong(k, -1L).takeIf { it >= 0 }?.let { k to it } }
                .toMap(mutableMapOf())
        }
    } catch (e: Exception) {
        android.util.Log.w(TAG, "The ML-DSA anchors couldn't be read: ${e.javaClass.simpleName}")
        mutableMapOf()
    }

    override fun halfRequired(itemId: String, generation: Long): Boolean {
        val account = account() ?: return false
        val item = AccountIds.canonical(itemId) ?: return false
        val from = anchors(account)[item] ?: return false
        return generation >= from
    }

    @Synchronized
    override fun noteVerifiedHalf(itemId: String, generation: Long) {
        if (generation < 0) return
        val account = account() ?: return
        val item = AccountIds.canonical(itemId) ?: return
        val all = anchors(account)
        val from = all[item]
        if (from != null && from <= generation) return
        all[item] = generation
        try {
            prefs.edit().putString(keyFor(account), JSONObject(all as Map<*, *>).toString()).apply()
        } catch (e: Exception) {
            android.util.Log.w(TAG, "An ML-DSA anchor wasn't saved: ${e.javaClass.simpleName}")
        }
    }

    /** [accountId]'s erasure: its map goes, under every spelling of the id. Throws when the file can't
     *  be written, and then nothing is removed. */
    @Synchronized
    fun forget(accountId: String) {
        val id = AccountIds.parse(accountId)
        val keys = prefs.all.keys.filter { it.startsWith("$KEY:") && AccountIds.same(it.substringAfter(':'), id) }
        if (keys.isEmpty()) return
        val edit = prefs.edit()
        keys.forEach { edit.remove(it) }
        if (!edit.commit()) throw IllegalStateException("The ML-DSA anchors couldn't be cleared")
    }

    private companion object {
        const val KEY = "pairs_from"
        const val TAG = "SharePairsAnchors"
    }
}
