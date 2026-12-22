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
import com.google.android.play.agesignals.AgeSignalsAccessResult
import com.google.android.play.agesignals.AgeSignalsException
import com.google.android.play.agesignals.AgeSignalsResult
import com.google.android.play.agesignals.ApplicableAgeFeaturesResult
import com.google.android.play.agesignals.model.AgeRangeSource
import com.google.android.play.agesignals.model.AgeSignalsErrorCode
import com.google.android.play.agesignals.model.AgeSignalsStatus
import com.google.android.play.agesignals.model.ApplicableAgeFeature
import com.google.android.play.agesignals.model.SignificantChangeStatus
import com.google.android.play.agesignals.testing.FakeAgeSignalsManager
import com.pingolin.note.data.remote.dto.MinorDto
import io.mockk.mockk
import java.util.Date
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Play Age Signals through Google's [FakeAgeSignalsManager]:
 * each answer Play can give, how the app reads it, and what the
 * check then does with an account (younger, the same, older,
 * each error, supervised with each significant-change status).
 */
class PlayAgeSignalsSourceTest {

    private val host = mockk<Activity>(relaxed = true)
    private val user = "6c7d1c1e-3b0e-4b1f-9c51-2a7e0d6f4a10"
    private val day = 24L * 60 * 60 * 1000

    private val mandatory = ApplicableAgeFeaturesResult.builder()
        .setFeatures(setOf(ApplicableAgeFeature.MANDATORY_SHARING)).build()

    private fun access(status: Int) = AgeSignalsAccessResult.builder().setAgeSignalsStatus(status).build()

    /** Play sharing [result] where sharing is mandatory. */
    private fun sharing(result: AgeSignalsResult) = FakeAgeSignalsManager().apply {
        setNextApplicableAgeFeaturesResult(mandatory)
        setNextAgeSignalsAccessResult(access(AgeSignalsStatus.SHARED))
        setNextAgeSignalsResult(result)
    }

    private fun range(lower: Int, upper: Int?, source: Int = AgeRangeSource.TIER_C) =
        AgeSignalsResult.builder().setAgeRangeSource(source).setAgeLower(lower).setAgeUpper(upper)

    private suspend fun ask(manager: FakeAgeSignalsManager) = PlayAgeSignalsSource.ask(manager, host)

    @Test
    fun `outside the states whose law makes sharing mandatory, nothing is asked, and it isn't an ask`() = runTest {
        val fake = FakeAgeSignalsManager().apply {
            setNextApplicableAgeFeaturesResult(ApplicableAgeFeaturesResult.builder().setFeatures(emptySet()).build())
            // Set, but must not be reached: no prompt, no request for access.
            setNextRequestAgeSignalsAccessException(AgeSignalsException(AgeSignalsErrorCode.INTERNAL_ERROR))
        }
        assertSame(StoreAsk.NotEligible, ask(fake))
    }

    @Test
    fun `not shared and verification required are no answer`() = runTest {
        for (status in listOf(AgeSignalsStatus.NOT_SHARED, AgeSignalsStatus.VERIFICATION_REQUIRED)) {
            val fake = FakeAgeSignalsManager().apply {
                setNextApplicableAgeFeaturesResult(mandatory)
                setNextAgeSignalsAccessResult(access(status))
                // Not reached.
                setNextAgeSignalsException(AgeSignalsException(AgeSignalsErrorCode.INTERNAL_ERROR))
            }
            assertSame("status $status", StoreAsk.NothingShared, ask(fake))
        }
    }

    @Test
    fun `a shared range is read as its lower bound, with the install id and approvals`() = runTest {
        val approved = Date(NOW - 3 * day)
        val answer = ask(
            sharing(
                range(13, 15, AgeRangeSource.TIER_B)
                    .setSignificantChangeStatus(SignificantChangeStatus.APPROVED)
                    .setSignificantChangeApprovalDate(approved)
                    .setInstallId("play-install-1")
                    .build(),
            ),
        ) as StoreAsk.Answered
        assertEquals(13, answer.answer.ageLower)
        assertTrue(answer.answer.supervised)
        assertEquals(approved.time, answer.answer.changesApprovedThrough)
        assertEquals("play-install-1", answer.answer.installId)

        val adult = ask(sharing(range(18, null).build())) as StoreAsk.Answered
        assertEquals(18, adult.answer.ageLower)
        assertFalse(adult.answer.supervised)
        assertNull(adult.answer.installId)
    }

    @Test
    fun `each significant-change status means supervised, none, or unspecified, means not`() = runTest {
        for (status in listOf(SignificantChangeStatus.APPROVED, SignificantChangeStatus.PENDING, SignificantChangeStatus.DECLINED)) {
            val a = ask(sharing(range(13, 15, AgeRangeSource.TIER_B).setSignificantChangeStatus(status).build())) as StoreAsk.Answered
            assertTrue("status $status", a.answer.supervised)
        }
        for (status in listOf(null, SignificantChangeStatus.UNSPECIFIED)) {
            val a = ask(sharing(range(13, 15).setSignificantChangeStatus(status).build())) as StoreAsk.Answered
            assertFalse("status $status", a.answer.supervised)
        }
    }

    @Test
    fun `each error - no answer for this install is no ask, a passing one fails`() = runTest {
        val noAnswerHere = listOf(
            AgeSignalsErrorCode.API_NOT_AVAILABLE,
            AgeSignalsErrorCode.PLAY_STORE_NOT_FOUND,
            AgeSignalsErrorCode.PLAY_SERVICES_NOT_FOUND,
            AgeSignalsErrorCode.APP_NOT_OWNED,
            AgeSignalsErrorCode.SDK_VERSION_OUTDATED,
            AgeSignalsErrorCode.DEVICE_NOT_SUPPORTED,
        )
        val passing = listOf(
            AgeSignalsErrorCode.NETWORK_ERROR,
            AgeSignalsErrorCode.CANNOT_BIND_TO_SERVICE,
            AgeSignalsErrorCode.PLAY_STORE_VERSION_OUTDATED,
            AgeSignalsErrorCode.PLAY_SERVICES_VERSION_OUTDATED,
            AgeSignalsErrorCode.CLIENT_TRANSIENT_ERROR,
            AgeSignalsErrorCode.INTERNAL_ERROR,
            -12345,
        )
        // At each of the three calls.
        val at: List<(FakeAgeSignalsManager, AgeSignalsException) -> Unit> = listOf(
            { f, e -> f.setNextApplicableAgeFeaturesException(e) },
            { f, e ->
                f.setNextApplicableAgeFeaturesResult(mandatory)
                f.setNextRequestAgeSignalsAccessException(e)
            },
            { f, e ->
                f.setNextApplicableAgeFeaturesResult(mandatory)
                f.setNextAgeSignalsAccessResult(access(AgeSignalsStatus.SHARED))
                f.setNextAgeSignalsException(e)
            },
        )
        for ((call, setUp) in at.withIndex()) {
            for (code in noAnswerHere) {
                val fake = FakeAgeSignalsManager().also { setUp(it, AgeSignalsException(code)) }
                assertSame("call $call, error $code", StoreAsk.NotEligible, ask(fake))
            }
            for (code in passing) {
                val fake = FakeAgeSignalsManager().also { setUp(it, AgeSignalsException(code)) }
                assertSame("call $call, error $code", StoreAsk.Failed, ask(fake))
            }
        }
        // Anything else thrown (an unconfigured fake throws IllegalStateException): asks again.
        assertSame(StoreAsk.Failed, ask(FakeAgeSignalsManager()))
    }

    // -- Through the check, with an account -----------------------------------------------------

    private class Account(val userId: String, val minor: MinorDto?, val changes: List<SignificantChange>) : StoreAgeAccount {
        val sent = mutableListOf<String>()
        override suspend fun read() = AccountRead(userId, minor)
        override suspend fun changes() = changes
        override suspend fun sendInstall(installId: String): InstallSent {
            sent += installId
            return InstallSent.KEPT
        }
    }

    private class Marks : StoreAgeMarks {
        var last: Long? = null
        var younger: String? = null
        var change: String? = null
        var install: InstallFlag? = null
        override fun launchedBefore() = true
        override fun markLaunched() {}
        override fun lastAsk() = last
        override fun recordAsk(at: Long) { last = at }
        override fun youngerHold() = younger
        override fun holdYounger(userId: String) { younger = userId }
        override fun releaseYounger() { younger = null }
        override fun changeHold() = change
        override fun holdChange(changeId: String) { change = changeId }
        override fun releaseChange() { change = null }
        override fun installFlag() = install
        override fun setInstallFlag(flag: InstallFlag) { install = flag }
        override fun clearInstallFlag() { install = null }
    }

    private class Checked(val hold: StoreAgeHold?, val sent: List<String>, val marks: Marks)

    private suspend fun TestScope.check(
        fake: FakeAgeSignalsManager,
        minor: MinorDto?,
        changes: List<SignificantChange> = emptyList(),
    ): Checked {
        val account = Account(user, minor, changes)
        val marks = Marks()
        val source = object : StoreAgeSource {
            override val asks = true
            override suspend fun ask(host: Activity) = PlayAgeSignalsSource.ask(fake, host)
        }
        val engine = StoreAgeEngine(source, account, marks, { user }, this, clock = { NOW }, elapsed = { 1L })
        engine.run(host, setOf(Trigger.YEARLY))
        advanceUntilIdle()
        return Checked(engine.hold.value, account.sent, marks)
    }

    private fun supervised(lower: Int, upper: Int, status: Int = SignificantChangeStatus.APPROVED, approved: Long = NOW) =
        range(lower, upper, AgeRangeSource.TIER_B)
            .setSignificantChangeStatus(status)
            .setSignificantChangeApprovalDate(Date(approved))
            .setInstallId("play-install-7")
            .build()

    private fun minor(group: String, state: String = "approved", wanted: Boolean = true) =
        MinorDto(ageGroup = group, state = state, storeInstallWanted = wanted)

    @Test
    fun `younger than the account - held, in place of the notes, by the account's id`() = runTest {
        val adult = check(sharing(supervised(13, 15)), minor = null)
        assertEquals(AgeGroup.FROM_13_TO_15, adult.hold?.storeGroup)
        assertEquals(user, adult.marks.younger)
        assertEquals("an adult's install id isn't sent", emptyList<String>(), adult.sent)

        val olderMinor = check(sharing(supervised(0, 12)), minor("13_15"))
        assertEquals(AgeGroup.UNDER_13, olderMinor.hold?.storeGroup)
        assertEquals("a minor's is, once auth wants it", listOf("play-install-7"), olderMinor.sent)
    }

    @Test
    fun `the same as the account - nothing, and a minor's install id is sent when auth wants it`() = runTest {
        val same = check(sharing(supervised(16, 17)), minor("16_17"))
        assertNull(same.hold)
        assertEquals(listOf("play-install-7"), same.sent)
        assertTrue(same.marks.install!!.kept)

        val notYet = check(sharing(supervised(16, 17)), minor("16_17", wanted = false))
        assertEquals(emptyList<String>(), notYet.sent)

        val adult = check(sharing(range(18, null).build()), minor = null)
        assertNull(adult.hold)
        assertEquals(emptyList<String>(), adult.sent)
    }

    @Test
    fun `older than the account - nothing, never a move up`() = runTest {
        val older = check(sharing(range(18, null, AgeRangeSource.TIER_D).build()), minor("13_15"))
        assertNull(older.hold)
        assertNull(older.marks.younger)
        assertEquals("18 or older is not under 18", emptyList<String>(), older.sent)
    }

    @Test
    fun `each error through the check - nothing new holds`() = runTest {
        for (code in listOf(AgeSignalsErrorCode.APP_NOT_OWNED, AgeSignalsErrorCode.NETWORK_ERROR, AgeSignalsErrorCode.DEVICE_NOT_SUPPORTED)) {
            val fake = FakeAgeSignalsManager().apply { setNextApplicableAgeFeaturesException(AgeSignalsException(code)) }
            val checked = check(fake, minor = null)
            assertNull("error $code", checked.hold)
            assertEquals("error $code", emptyList<String>(), checked.sent)
        }
    }

    @Test
    fun `supervised, with each significant-change status, against a change in force`() = runTest {
        val change = SignificantChange("privacy-1.1", NOW - 2 * day)
        // Approved through the change: on.
        val approved = check(sharing(supervised(13, 15, SignificantChangeStatus.APPROVED, NOW - 2 * day)), minor("13_15"), listOf(change))
        assertNull(approved.hold)
        // Approved through an earlier one only, PENDING or DECLINED with the same date: waits for a parent.
        for (status in listOf(SignificantChangeStatus.APPROVED, SignificantChangeStatus.PENDING, SignificantChangeStatus.DECLINED)) {
            val waiting = check(sharing(supervised(13, 15, status, NOW - 30 * day)), minor("13_15"), listOf(change))
            assertEquals("status $status", "privacy-1.1", waiting.hold?.changeWaiting)
            assertNull("status $status: the age matches", waiting.hold?.youngerFor)
        }
        // Unsupervised (no status): the change is Play's business with a parent, not this person's.
        val unsupervised = check(sharing(range(13, 15).build()), minor("13_15"), listOf(change))
        assertNull(unsupervised.hold)
    }

    @Test
    fun `a dev build's test scenarios answer as Play would`() = runTest {
        fun answered(s: StoreAgeTestScenario) = PlayAgeSignalsSource.testManager(s, "dev-test-1", NOW)!!
        assertNull(PlayAgeSignalsSource.testManager(StoreAgeTestScenario.OFF, "dev-test-1", NOW))
        assertSame(StoreAsk.NotEligible, PlayAgeSignalsSource.ask(answered(StoreAgeTestScenario.NOT_REQUIRED), host))
        assertSame(StoreAsk.NothingShared, PlayAgeSignalsSource.ask(answered(StoreAgeTestScenario.NOT_SHARED), host))
        assertSame(StoreAsk.NothingShared, PlayAgeSignalsSource.ask(answered(StoreAgeTestScenario.VERIFICATION_REQUIRED), host))
        assertSame(StoreAsk.NotEligible, PlayAgeSignalsSource.ask(answered(StoreAgeTestScenario.APP_NOT_OWNED), host))
        assertSame(StoreAsk.Failed, PlayAgeSignalsSource.ask(answered(StoreAgeTestScenario.NETWORK_ERROR), host))
        for ((scenario, lower) in mapOf(
            StoreAgeTestScenario.UNDER_13 to 0,
            StoreAgeTestScenario.FROM_13_TO_15 to 13,
            StoreAgeTestScenario.FROM_16_TO_17 to 16,
            StoreAgeTestScenario.ADULT to 18,
            StoreAgeTestScenario.CHANGES_WAITING to 13,
        )) {
            val a = PlayAgeSignalsSource.ask(answered(scenario), host) as StoreAsk.Answered
            assertEquals("$scenario", lower, a.answer.ageLower)
            assertEquals("$scenario", scenario != StoreAgeTestScenario.ADULT, a.answer.supervised)
        }
        val waiting = PlayAgeSignalsSource.ask(answered(StoreAgeTestScenario.CHANGES_WAITING), host) as StoreAsk.Answered
        assertEquals(NOW - 30 * day, waiting.answer.changesApprovedThrough)
        assertEquals("dev-test-1", waiting.answer.installId)
    }

    private companion object {
        const val NOW = 1_800_000_000_000L
    }
}
