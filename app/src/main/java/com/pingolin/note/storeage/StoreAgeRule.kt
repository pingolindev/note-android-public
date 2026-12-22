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

import com.pingolin.note.data.remote.dto.MinorDto
import java.time.Instant
import java.time.ZoneOffset

/**
 * An age group, youngest first, as auth names them (`minor.age_group`, the
 * lower-age-group route). The order is the rule: a group is younger than every
 * group after it.
 */
enum class AgeGroup(val wire: String) {
    UNDER_13("under_13"),
    FROM_13_TO_15("13_15"),
    FROM_16_TO_17("16_17"),
    ADULT("18_plus");

    fun youngerThan(other: AgeGroup): Boolean = ordinal < other.ordinal

    companion object {
        fun fromWire(value: String?): AgeGroup? = entries.firstOrNull { it.wire == value }
    }
}

/**
 * What to show when the store's answer and the account's
 * group are put side by side. Pure: the tests run it as
 * it is, and nothing here keeps or logs what it is given.
 *
 * The rule of the store age checks: the younger age applies, a store never moves
 * anyone up, and the store's answer never leaves the phone.
 */
object StoreAgeRule {

    /**
     * The store's group, from its answer's lower bound: below 13, 13 to 15,
     * 16 or 17, 18 or more. A region with other bands still falls in the group
     * holding its lower bound, the youngest the answer allows. Null: no age.
     */
    fun storeGroup(ageLower: Int?): AgeGroup? = when {
        ageLower == null || ageLower < 0 -> null
        ageLower < 13 -> AgeGroup.UNDER_13
        ageLower < 16 -> AgeGroup.FROM_13_TO_15
        ageLower < 18 -> AgeGroup.FROM_16_TO_17
        else -> AgeGroup.ADULT
    }

    /**
     * The account's group: `/auth/me` `minor` null is 18 or older (an adult, or
     * an account from before age groups). Null when auth names a group this
     * build doesn't know: then nothing is decided.
     */
    fun accountGroup(minor: MinorDto?): AgeGroup? =
        if (minor == null) AgeGroup.ADULT else AgeGroup.fromWire(minor.ageGroup)

    /**
     * The store's group when it is younger than the account's, else null. The
     * same or older is nothing: a store never moves an account up, and the app
     * never suggests it.
     */
    fun younger(store: AgeGroup?, account: AgeGroup?): AgeGroup? =
        if (store != null && account != null && store.youngerThan(account)) store else null

    /** The confirm under "Change this account to …", by what the account is now. */
    enum class Confirm {
        /** An adult, or an approved minor moving to under 13: a parent approves, the circles go. */
        PARENT_AND_CIRCLES,

        /** Waiting for a parent already. */
        PARENT_ONLY,

        /** Approved, and staying 13 or older: the approval stays. */
        APPROVAL_STAYS,
    }

    fun confirm(account: MinorDto?, target: AgeGroup): Confirm = when {
        account == null -> Confirm.PARENT_AND_CIRCLES
        account.state == MinorDto.STATE_AWAITING_PARENT -> Confirm.PARENT_ONLY
        target == AgeGroup.UNDER_13 -> Confirm.PARENT_AND_CIRCLES
        else -> Confirm.APPROVAL_STAYS
    }

    /**
     * Whether a parent still has to approve the latest change in force (the
     * Android significant-change check): only for a supervised user,
     * when the date Google Play gives for the latest approved change is before
     * that change took effect. Play counts every change dated before its
     * approval date as approved.
     *
     * Days, not instants: Play Console takes a change as a date ("Effective
     * from", 00:00 UTC) while auth's list may carry the time it was published
     * that day, so both are read as UTC dates.
     */
    fun changesWaiting(
        supervised: Boolean,
        approvedThrough: Long?,
        changes: List<SignificantChange>,
        now: Long,
    ): Boolean {
        if (!supervised) return false
        val latest = latestInForce(changes, now) ?: return false
        if (approvedThrough == null) return true
        return utcDay(approvedThrough) < utcDay(latest.effectiveAt)
    }

    /** The latest change that has taken effect by [now], or null. */
    fun latestInForce(changes: List<SignificantChange>, now: Long): SignificantChange? =
        changes.filter { it.effectiveAt <= now }.maxByOrNull { it.effectiveAt }

    private fun utcDay(millis: Long) = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()

    /**
     * A store install id as auth keeps one (1 to 200 printable characters); else
     * it isn't sent.
     */
    fun sendableInstallId(id: String?): String? =
        id?.trim()?.takeIf { it.length in 1..200 && it.all { c -> c in '!'..'~' } }
}

/** One of auth's significant changes (`GET /api/config` `significantChanges`). */
class SignificantChange(val id: String, val effectiveAt: Long)
