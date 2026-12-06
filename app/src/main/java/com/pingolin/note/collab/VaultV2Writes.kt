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

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException

/**
 * Whether this app's own writes under the account's vault key go under v2 (post-quantum),
 * decided as Note web decides it (ui lib/vaultWriter.ts): writers on for this build
 * ([PqWriters]), and the account reads v2, that is every active session of it has
 * reported bit 2 (`pq_reads.note` of GET /auth/me), in a reading taken in the last ten
 * minutes. An older reading, or none, asks for a new one and the write goes under v1
 * meanwhile. One session that cannot read v2 (an older app, a script) keeps the account
 * at v1.
 */
object VaultV2Writes {
    /** `pq_reads` bit: reads Note vault key v2. */
    const val READS_VAULT_V2 = 2

    /** How long a reading is trusted. */
    const val FRESH_MS = 10 * 60 * 1000L

    /** This account's `pq_reads.note`, or null with no answer (set in NoteApplication). */
    @Volatile
    var fetchNoteReads: suspend () -> Int? = { null }

    /** Where a new reading is asked for (set in NoteApplication). */
    @Volatile
    var scope: CoroutineScope? = null

    @Volatile
    var now: () -> Long = System::currentTimeMillis

    private class Reading(val at: Long, val note: Int)

    @Volatile
    private var reading: Reading? = null

    /** Moved on by [forget], so an answer asked for before it is dropped. */
    @Volatile
    private var generation = 0

    private val asking = AtomicBoolean(false)

    /** True when a write under the current vault key may go under v2 now. */
    fun allowed(): Boolean {
        if (!PqWriters.enabled()) return false
        val r = reading
        if (r == null || now() - r.at >= FRESH_MS) {
            refresh()
            return false
        }
        return r.note and READS_VAULT_V2 != 0
    }

    /** Ask for a new reading, one at a time. */
    fun refresh() {
        val s = scope ?: return
        if (!asking.compareAndSet(false, true)) return
        val asked = generation
        val job = try {
            s.launch {
                val note = try {
                    fetchNoteReads()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                if (note != null && asked == generation) reading = Reading(now(), note)
            }
        } catch (_: Exception) {
            asking.set(false)
            return
        }
        job.invokeOnCompletion { asking.set(false) }
    }

    /** Forget the reading (a sign-out, or another account). */
    fun forget() {
        generation++
        reading = null
    }
}
