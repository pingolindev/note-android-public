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

package com.pingolin.note.storeage

import android.app.Activity

/**
 * Where the store's age answer comes from, behind an interface so `src/main`
 * never names Google Play. `src/gms` binds Play Age Signals; `src/libre` binds
 * one that never asks (a libre build has no store to ask). Bound in each
 * flavour's `di/StoreAgeModule.kt`.
 */
interface StoreAgeSource {

    /** False for a build that never asks a store: then nothing is scheduled at all. */
    val asks: Boolean

    /** Ask the store, from [host] in the foreground. Never throws. */
    suspend fun ask(host: Activity): StoreAsk
}

/** How one ask went. */
sealed interface StoreAsk {

    /** The store shared an answer. */
    class Answered(val answer: StoreAgeAnswer) : StoreAsk

    /**
     * The store was asked and shares nothing: the person isn't sharing, or
     * their age isn't verified. Counts as an ask.
     */
    data object NothingShared : StoreAsk

    /**
     * No ask ran: no law that makes the store share applies here, or the
     * store can't answer for this install or phone (not installed by the
     * store, no store at all). Not an ask: nothing is recorded, and the next
     * open checks again, so a state whose law starts later is seen at once.
     */
    data object NotEligible : StoreAsk

    /** The ask didn't get through (a network or service hiccup): the next trigger asks again. */
    data object Failed : StoreAsk
}

/**
 * The store's answer, held in memory for the length of one check and
 * dropped: never stored, sent or logged. Deliberately not a data
 * class, so no toString can print it into a log or a crash report.
 *
 * @param ageLower the lower bound of the shared range, or null for none.
 * @param supervised the person's account is supervised where significant
 *   changes need a parent (Google: a significant-change status).
 * @param changesApprovedThrough the effective date of the latest change a
 *   parent approved, in epoch milliseconds, or null.
 * @param installId the store's id for this install of a supervised user, kept
 *   by auth only to act on a parent's withdrawal.
 */
class StoreAgeAnswer(
    val ageLower: Int?,
    val supervised: Boolean,
    val changesApprovedThrough: Long?,
    val installId: String?,
)
