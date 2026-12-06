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
 * Post-quantum writers: whether this build seals share content keys to recipients' X-Wing
 * keys beside the classical sealed boxes. Dev builds only, until writers are turned on for
 * the store builds. A seal only ever goes beside a classical box, so readers that do not
 * know seals are unaffected either way.
 */
object PqWriters {
    var enabled: () -> Boolean = { com.pingolin.note.BuildConfig.ENVIRONMENT == "DEV" }

    /** Readiness bit 32: every signature this client sends
     *  carries its ML-DSA half. */
    const val WRITES_PAIRS = 32

    /**
     * The readiness this session reports: with the account root, 1 | 2 | 16, and 32 where this build
     * writes seals, since every share seal it sends then carries its ML-DSA half (the fan-out, the
     * finisher and the rotator pass ShareSealHalfSigner's; the bundled page seals as Note web does);
     * without the root, nothing.
     */
    fun pqReadsToReport(holdsRoot: Boolean, writersOn: Boolean): Int =
        if (!holdsRoot) 0 else (1 or 2 or 16) or (if (writersOn) WRITES_PAIRS else 0)
}
