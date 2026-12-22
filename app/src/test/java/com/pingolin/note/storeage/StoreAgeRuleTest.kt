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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** The younger-age rule, the confirm text and the significant-change check. */
class StoreAgeRuleTest {

    private fun minor(group: String, state: String = "approved") = MinorDto(ageGroup = group, state = state)
    private fun at(iso: String) = Instant.parse(iso).toEpochMilli()

    @Test
    fun `the store's group is the one holding its lower bound`() {
        val cases = mapOf(
            null to null, -1 to null,
            0 to AgeGroup.UNDER_13, 12 to AgeGroup.UNDER_13,
            13 to AgeGroup.FROM_13_TO_15, 15 to AgeGroup.FROM_13_TO_15,
            16 to AgeGroup.FROM_16_TO_17, 17 to AgeGroup.FROM_16_TO_17,
            18 to AgeGroup.ADULT, 21 to AgeGroup.ADULT,
        )
        for ((lower, group) in cases) assertEquals("lower bound $lower", group, StoreAgeRule.storeGroup(lower))
        // A custom band (Play Console allows them): 14 to 17 is still 13 to 15, the youngest it allows.
        assertEquals(AgeGroup.FROM_13_TO_15, StoreAgeRule.storeGroup(14))
    }

    @Test
    fun `an account without a minor is 18 or older, and a group this build doesn't know decides nothing`() {
        assertEquals(AgeGroup.ADULT, StoreAgeRule.accountGroup(null))
        assertEquals(AgeGroup.FROM_13_TO_15, StoreAgeRule.accountGroup(minor("13_15")))
        assertEquals(AgeGroup.UNDER_13, StoreAgeRule.accountGroup(minor("under_13", "awaiting_parent")))
        // The parent moved the account to 18 or older; "I'm 18 now" not said yet.
        assertEquals(AgeGroup.ADULT, StoreAgeRule.accountGroup(minor("18_plus")))
        assertNull(StoreAgeRule.accountGroup(minor("21_plus")))
        assertNull(StoreAgeRule.accountGroup(MinorDto(ageGroup = null, state = "approved")))
    }

    @Test
    fun `only a younger store group holds the app, the same or older is nothing`() {
        // Younger.
        assertEquals(AgeGroup.FROM_13_TO_15, StoreAgeRule.younger(AgeGroup.FROM_13_TO_15, AgeGroup.ADULT))
        assertEquals(AgeGroup.UNDER_13, StoreAgeRule.younger(AgeGroup.UNDER_13, AgeGroup.FROM_13_TO_15))
        assertEquals(AgeGroup.FROM_16_TO_17, StoreAgeRule.younger(AgeGroup.FROM_16_TO_17, AgeGroup.ADULT))
        // The same.
        for (g in AgeGroup.entries) assertNull("$g", StoreAgeRule.younger(g, g))
        // Older: a store never moves an account up.
        assertNull(StoreAgeRule.younger(AgeGroup.ADULT, AgeGroup.FROM_13_TO_15))
        assertNull(StoreAgeRule.younger(AgeGroup.FROM_16_TO_17, AgeGroup.UNDER_13))
        // No answer, or a group not known.
        assertNull(StoreAgeRule.younger(null, AgeGroup.ADULT))
        assertNull(StoreAgeRule.younger(AgeGroup.UNDER_13, null))
    }

    @Test
    fun `the confirm says what the change does, by what the account is now`() {
        val c = StoreAgeRule.Confirm.PARENT_AND_CIRCLES
        // An adult.
        for (target in listOf(AgeGroup.UNDER_13, AgeGroup.FROM_13_TO_15, AgeGroup.FROM_16_TO_17)) {
            assertEquals(c, StoreAgeRule.confirm(null, target))
        }
        // Waiting for a parent already: no second sentence.
        assertEquals(StoreAgeRule.Confirm.PARENT_ONLY, StoreAgeRule.confirm(minor("16_17", "awaiting_parent"), AgeGroup.FROM_13_TO_15))
        assertEquals(StoreAgeRule.Confirm.PARENT_ONLY, StoreAgeRule.confirm(minor("13_15", "awaiting_parent"), AgeGroup.UNDER_13))
        // Approved, to under 13.
        assertEquals(c, StoreAgeRule.confirm(minor("13_15"), AgeGroup.UNDER_13))
        assertEquals(c, StoreAgeRule.confirm(minor("16_17"), AgeGroup.UNDER_13))
        // Approved, staying 13 or older: the approval stays.
        assertEquals(StoreAgeRule.Confirm.APPROVAL_STAYS, StoreAgeRule.confirm(minor("16_17"), AgeGroup.FROM_13_TO_15))
        assertEquals(StoreAgeRule.Confirm.APPROVAL_STAYS, StoreAgeRule.confirm(minor("18_plus"), AgeGroup.FROM_16_TO_17))
    }

    @Test
    fun `a supervised person waits for a parent when the latest change in force isn't approved`() {
        val changes = listOf(
            SignificantChange("privacy-1.1", at("2027-01-05T17:30:00Z")),
            SignificantChange("older", at("2026-12-20T00:00:00Z")),
        )
        val now = at("2027-01-10T12:00:00Z")
        // Not supervised: never (Play gives no status to an unsupervised account).
        assertFalse(StoreAgeRule.changesWaiting(false, null, changes, now))
        // No change in force.
        assertFalse(StoreAgeRule.changesWaiting(true, null, emptyList(), now))
        assertFalse(StoreAgeRule.changesWaiting(true, null, changes, at("2026-12-19T00:00:00Z")))
        // Nothing approved yet.
        assertTrue(StoreAgeRule.changesWaiting(true, null, changes, now))
        // Approved through the older change only.
        assertTrue(StoreAgeRule.changesWaiting(true, at("2026-12-20T00:00:00Z"), changes, now))
        assertTrue(StoreAgeRule.changesWaiting(true, at("2027-01-04T23:59:59Z"), changes, now))
        // Play's date is the day the change took effect (00:00 UTC), auth's the hour it was
        // published that day: the same day is approved.
        assertFalse(StoreAgeRule.changesWaiting(true, at("2027-01-05T00:00:00Z"), changes, now))
        assertFalse(StoreAgeRule.changesWaiting(true, at("2027-01-06T00:00:00Z"), changes, now))
        // Before the latest took effect, the older one decides.
        assertFalse(StoreAgeRule.changesWaiting(true, at("2026-12-20T00:00:00Z"), changes, at("2027-01-05T12:00:00Z")))
    }

    @Test
    fun `an install id goes to auth only in the shape auth keeps`() {
        assertNull(StoreAgeRule.sendableInstallId(null))
        assertNull(StoreAgeRule.sendableInstallId(""))
        assertNull(StoreAgeRule.sendableInstallId("   "))
        assertNull(StoreAgeRule.sendableInstallId("a b"))
        assertNull(StoreAgeRule.sendableInstallId("é"))
        assertNull(StoreAgeRule.sendableInstallId("x".repeat(201)))
        assertEquals("x".repeat(200), StoreAgeRule.sendableInstallId("x".repeat(200)))
        assertEquals("abc-123_~!", StoreAgeRule.sendableInstallId(" abc-123_~! "))
    }

    @Test
    fun `lower-age-group's answers, go on, someone else's account, or try again`() {
        assertEquals(StoreAgeViewModel.Outcome.GO_ON, StoreAgeViewModel.outcomeOf(200, null))
        // Younger already: read the account and go on.
        assertEquals(StoreAgeViewModel.Outcome.GO_ON, StoreAgeViewModel.outcomeOf(400, "age_group_not_lower"))
        assertEquals(StoreAgeViewModel.Outcome.GUARDIAN_HELD, StoreAgeViewModel.outcomeOf(409, "guardian_held"))
        for ((status, code) in listOf(400 to "age_group_invalid", 401 to "reauth_required", 500 to null, 429 to "rate_limited", 409 to null)) {
            assertEquals("$status $code", StoreAgeViewModel.Outcome.FAILED, StoreAgeViewModel.outcomeOf(status, code))
        }
    }
}
