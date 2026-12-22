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
import com.pingolin.note.data.remote.dto.MinorDto
import io.mockk.mockk
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * One phone's checks, end to end, with the store and auth answering from
 * scripts: what holds the app, what the phone keeps (and keeps across a
 * restart), and what reaches auth.
 */
class StoreAgeEngineTest {

    private val host = mockk<Activity>(relaxed = true)
    private val user = "6c7d1c1e-3b0e-4b1f-9c51-2a7e0d6f4a10"
    private val other = "9a0c7a18-5f4b-4d7e-8f0e-1c2b3d4e5f60"
    private val day = 24L * 60 * 60 * 1000

    private class ScriptedSource(var next: StoreAsk) : StoreAgeSource {
        var asked = 0
        override val asks = true
        override suspend fun ask(host: Activity): StoreAsk {
            asked++
            return next
        }
    }

    private class ScriptedAccount(var userId: String, var minor: MinorDto?) : StoreAgeAccount {
        var readable = true
        var changes: List<SignificantChange>? = emptyList()
        var changeReads = 0
        var keeps = true
        val sent = mutableListOf<String>()
        /** Runs as the account is read: what happens meanwhile. */
        var duringRead: (() -> Unit)? = null
        override suspend fun read(): AccountRead? {
            duringRead?.invoke()
            return if (readable) AccountRead(userId, minor) else null
        }
        override suspend fun changes(): List<SignificantChange>? {
            changeReads++
            return changes
        }
        override suspend fun sendInstall(installId: String): InstallSent {
            sent += installId
            return if (keeps) InstallSent.KEPT else InstallSent.NOT_KEPT
        }
    }

    /** The marks as the files keep them; one set may outlive an engine (a restart). */
    private class MemoryMarks : StoreAgeMarks {
        var launched = true
        var last: Long? = null
        var younger: String? = null
        var change: String? = null
        var install: InstallFlag? = null
        override fun launchedBefore() = launched
        override fun markLaunched() { launched = true }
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

    private inner class Phone(
        scope: TestScope,
        answer: StoreAsk,
        minor: MinorDto? = null,
        val marks: MemoryMarks = MemoryMarks().apply { last = NOW - 400 * day },
    ) {
        val source = ScriptedSource(answer)
        val account = ScriptedAccount(user, minor)
        var signedInAs: String? = user
        var clock = NOW
        var elapsed = 1_000L
        val engine = StoreAgeEngine(
            source = source,
            account = account,
            marks = marks,
            currentUser = { signedInAs },
            background = scope,
            clock = { clock },
            elapsed = { elapsed },
        ).also { it.refresh() }

        suspend fun check(vararg triggers: Trigger) =
            engine.run(host, triggers.toSet().ifEmpty { engine.due().ifEmpty { setOf(Trigger.YEARLY) } })

        val hold get() = engine.hold.value
    }

    private fun answered(lower: Int?, supervised: Boolean = false, approvedThrough: Long? = null, installId: String? = null) =
        StoreAsk.Answered(StoreAgeAnswer(lower, supervised, approvedThrough, installId))

    private fun minor(group: String, state: String = "approved", wanted: Boolean? = null) =
        MinorDto(ageGroup = group, state = state, storeInstallWanted = wanted)

    // -- The age screen's hold --------------------------------------------------------------

    @Test
    fun `a younger store group holds the app for this account, by its id only, and shows that group`() = runTest {
        val phone = Phone(this, answered(13))
        phone.check()
        assertEquals(user, phone.marks.younger)
        assertEquals(user, phone.hold?.youngerFor)
        assertEquals(AgeGroup.FROM_13_TO_15, phone.hold?.storeGroup)
        assertEquals("an answer is an ask", NOW, phone.marks.last)
    }

    @Test
    fun `the same or an older store group is nothing, and lifts a hold`() = runTest {
        for ((lower, account) in listOf(13 to minor("13_15"), 18 to null, 16 to minor("13_15"), 0 to minor("under_13"))) {
            val phone = Phone(this, answered(lower), account)
            phone.check()
            assertNull("store $lower, account ${account?.ageGroup}", phone.hold)
            assertNull(phone.marks.younger)
        }
        val held = Phone(this, answered(13), marks = MemoryMarks().apply { younger = user })
        assertEquals("held from the mark at the start", user, held.hold?.youngerFor)
        held.source.next = answered(18)
        held.check()
        assertNull(held.hold)
        assertNull(held.marks.younger)
    }

    @Test
    fun `a failed ask or no answer never lifts the hold, and the screen says it can't check`() = runTest {
        val phone = Phone(this, answered(12))
        phone.check()
        assertEquals(AgeGroup.UNDER_13, phone.hold?.storeGroup)

        phone.source.next = StoreAsk.Failed
        phone.check(Trigger.RECHECK)
        assertEquals(user, phone.marks.younger)
        assertEquals(user, phone.hold?.youngerFor)
        assertNull("no fresh group: can't check", phone.hold?.storeGroup)

        phone.source.next = StoreAsk.NothingShared
        phone.clock = NOW + 60_000
        phone.check(Trigger.RECHECK)
        assertEquals(user, phone.marks.younger)
        assertNull(phone.hold?.storeGroup)
        assertEquals("no answer still counts as an ask", NOW + 60_000, phone.marks.last)

        // No law here any more, or no store to ask: still held, and no ask recorded.
        phone.source.next = StoreAsk.NotEligible
        phone.clock = NOW + 120_000
        phone.check(Trigger.RECHECK)
        assertEquals(user, phone.marks.younger)
        assertNull(phone.hold?.storeGroup)
        assertEquals(NOW + 60_000, phone.marks.last)

        // An answer again: its group shows.
        phone.source.next = answered(13)
        phone.check(Trigger.RECHECK)
        assertEquals(AgeGroup.FROM_13_TO_15, phone.hold?.storeGroup)
    }

    @Test
    fun `the account unread decides nothing, and a hold shows the store's own group`() = runTest {
        val phone = Phone(this, answered(13), marks = MemoryMarks().apply { younger = user })
        phone.account.readable = false
        phone.check(Trigger.RECHECK)
        assertEquals(user, phone.marks.younger)
        assertEquals(AgeGroup.FROM_13_TO_15, phone.hold?.storeGroup)

        val unheld = Phone(this, answered(13))
        unheld.account.readable = false
        unheld.check()
        assertNull(unheld.hold)
        assertNull(unheld.marks.younger)
    }

    @Test
    fun `an account switched during the check decides nothing`() = runTest {
        val phone = Phone(this, answered(13))
        phone.account.userId = other
        phone.check()
        assertNull(phone.hold)
        assertNull(phone.marks.younger)
    }

    @Test
    fun `the hold outlasts the process, for that account only`() = runTest {
        val marks = MemoryMarks()
        Phone(this, answered(13), marks = marks).check()
        assertEquals(user, marks.younger)

        // The process is gone; a new one starts with the same marks.
        val restarted = Phone(this, StoreAsk.Failed, marks = marks)
        assertEquals(user, restarted.hold?.youngerFor)
        assertNull("not asked yet in this process", restarted.hold?.storeGroup)

        // Someone else signed in on this phone isn't held by it.
        val switched = Phone(this, StoreAsk.Failed, marks = marks).apply { signedInAs = other; engine.refresh() }
        assertNull(switched.hold)
    }

    @Test
    fun `the change succeeding lifts the hold, and so does a sign-out, but neither the change mark`() = runTest {
        val phone = Phone(this, answered(13))
        phone.check()
        phone.engine.accountChanged(minor("13_15", "awaiting_parent"))
        assertNull(phone.marks.younger)
        assertNull(phone.hold)

        val signedOut = Phone(this, answered(13, supervised = true, approvedThrough = NOW - 30 * day))
        signedOut.account.changes = listOf(SignificantChange("privacy-1.1", NOW - 2 * day))
        signedOut.check()
        assertEquals(user, signedOut.marks.younger)
        assertEquals("privacy-1.1", signedOut.marks.change)
        signedOut.marks.install = InstallFlag(user, kept = true)
        signedOut.signedInAs = null
        signedOut.engine.signedOut()
        assertNull(signedOut.marks.younger)
        assertNull("the install flag goes with the account", signedOut.marks.install)
        assertEquals("the change is the Google account's: it stays", "privacy-1.1", signedOut.marks.change)
        assertEquals("privacy-1.1", signedOut.hold?.changeWaiting)
        assertNull(signedOut.hold?.youngerFor)
    }

    @Test
    fun `a check that began before the change succeeded doesn't hold the account again`() = runTest {
        val phone = Phone(this, answered(13))
        phone.check()
        assertEquals(user, phone.marks.younger)
        // A recheck asks; while it reads the account, the change goes through on the screen.
        phone.account.duringRead = { phone.engine.accountChanged(minor("13_15", "awaiting_parent")) }
        phone.check(Trigger.RECHECK)
        assertNull(phone.marks.younger)
        assertNull(phone.hold)
    }

    // -- The significant change ---------------------------------------------------------------

    @Test
    fun `a supervised person whose parent hasn't approved the latest change is held by its id, signed in or not`() = runTest {
        val change = SignificantChange("privacy-1.1", NOW - 2 * day)
        val phone = Phone(this, answered(13, supervised = true, approvedThrough = NOW - 30 * day), minor("13_15"))
        phone.account.changes = listOf(change, SignificantChange("older", NOW - 40 * day))
        phone.check()
        assertEquals("privacy-1.1", phone.marks.change)
        assertEquals("privacy-1.1", phone.hold?.changeWaiting)
        assertNull("the age matches the account", phone.hold?.youngerFor)

        val signedOut = Phone(this, answered(13, supervised = true, approvedThrough = null))
        signedOut.account.changes = listOf(change)
        signedOut.signedInAs = null
        signedOut.check(Trigger.FIRST_LAUNCH)
        assertEquals("privacy-1.1", signedOut.marks.change)
    }

    @Test
    fun `the change hold lifts when the approval reaches the latest change, or the person isn't supervised`() = runTest {
        val privacy = SignificantChange("privacy-1.1", NOW - 2 * day)
        val phone = Phone(this, StoreAsk.Failed, minor("13_15"), MemoryMarks().apply { change = "privacy-1.1" })
        phone.account.changes = listOf(privacy)
        // A failure or no answer: it stays.
        phone.check(Trigger.RECHECK)
        assertEquals("privacy-1.1", phone.marks.change)
        phone.source.next = StoreAsk.NothingShared
        phone.check(Trigger.RECHECK)
        assertEquals("privacy-1.1", phone.marks.change)
        // Still before it: it stays.
        phone.source.next = answered(13, supervised = true, approvedThrough = NOW - 3 * day)
        phone.check(Trigger.RECHECK)
        assertEquals("privacy-1.1", phone.marks.change)
        // Approved through it: lifted.
        phone.source.next = answered(13, supervised = true, approvedThrough = NOW - 2 * day)
        phone.check(Trigger.RECHECK)
        assertNull(phone.marks.change)
        assertNull(phone.hold)

        val unsupervised = Phone(this, answered(18), null, MemoryMarks().apply { change = "privacy-1.1" })
        unsupervised.check(Trigger.RECHECK)
        assertNull(unsupervised.marks.change)
        assertEquals("the list isn't even needed", 0, unsupervised.account.changeReads)
    }

    @Test
    fun `the list of changes unread leaves the change mark as it was`() = runTest {
        val phone = Phone(this, answered(16, supervised = true, approvedThrough = NOW), minor("16_17"), MemoryMarks().apply { change = "privacy-1.1" })
        phone.account.changes = null
        phone.check(Trigger.RECHECK)
        assertEquals("privacy-1.1", phone.marks.change)
        val none = Phone(this, answered(16, supervised = true, approvedThrough = null), minor("16_17"))
        none.account.changes = null
        none.check()
        assertNull(none.marks.change)
    }

    // -- The store install id ------------------------------------------------------------------

    @Test
    fun `an install id goes only when auth wants it and the store says under 18, and the phone keeps a flag only`() = runTest {
        // Wanted, under 18: sent, and kept.
        val phone = Phone(this, answered(13, supervised = true, approvedThrough = NOW, installId = "play-install-1"), minor("13_15", wanted = true))
        phone.check()
        advanceUntilIdle()
        assertEquals(listOf("play-install-1"), phone.account.sent)
        assertEquals(user, phone.marks.install?.userId)
        assertTrue(phone.marks.install!!.kept)

        // Not wanted (no approval in force, an older notice, an adult): not sent.
        for (account in listOf(minor("13_15", wanted = false), minor("13_15", "awaiting_parent"), null)) {
            val p = Phone(this, answered(13, supervised = true, approvedThrough = NOW, installId = "play-install-2"), account)
            p.check()
            advanceUntilIdle()
            assertEquals("${account?.state} ${account?.storeInstallWanted}", emptyList<String>(), p.account.sent)
        }

        // 18 or older, or an id auth wouldn't keep: not sent.
        for (answer in listOf(answered(18, installId = "play-install-3"), answered(13, installId = "has space"))) {
            val p = Phone(this, answer, minor("16_17", wanted = true))
            p.check()
            advanceUntilIdle()
            assertEquals(emptyList<String>(), p.account.sent)
        }
    }

    @Test
    fun `kept, it goes again only with the regular checks while auth wants it`() = runTest {
        val phone = Phone(
            this, answered(13, supervised = true, approvedThrough = NOW, installId = "play-install-4"), minor("13_15", wanted = true),
            MemoryMarks().apply { last = NOW - 400 * day; install = InstallFlag(user, kept = true) },
        )
        phone.check(Trigger.RECHECK)
        advanceUntilIdle()
        assertEquals("not at a recheck", emptyList<String>(), phone.account.sent)
        phone.check(Trigger.YEARLY)
        advanceUntilIdle()
        assertEquals(listOf("play-install-4"), phone.account.sent)
        phone.check(Trigger.SIGN_IN)
        advanceUntilIdle()
        assertEquals(2, phone.account.sent.size)
    }

    @Test
    fun `when auth comes to want it, one extra ask fetches it, and never again at every launch`() = runTest {
        val phone = Phone(this, answered(13, supervised = true, approvedThrough = NOW, installId = "play-install-5"), minor("13_15", wanted = true))
        phone.marks.last = NOW - day
        phone.engine.foregroundPending = false
        phone.account.keeps = false

        phone.engine.accountSeen(AccountRead(user, minor("13_15", wanted = true)))
        assertEquals(setOf(Trigger.INSTALL), phone.engine.due())
        phone.engine.run(host, phone.engine.due())
        advanceUntilIdle()
        assertEquals(listOf("play-install-5"), phone.account.sent)
        assertFalse("not kept (not yet): nothing on the phone but the flag", phone.marks.install!!.kept)
        assertEquals(1, phone.source.asked)

        // The next launch: auth still wants it, but the one extra ask was made.
        phone.engine.accountSeen(AccountRead(user, minor("13_15", wanted = true)))
        assertEquals(emptySet<Trigger>(), phone.engine.due())

        // Auth stops wanting it (the approval ended): the flag goes; wanted again, one more ask.
        phone.engine.accountSeen(AccountRead(user, minor("13_15", "awaiting_parent", wanted = false)))
        assertNull(phone.marks.install)
        phone.engine.accountSeen(AccountRead(user, minor("13_15", wanted = true)))
        assertEquals(setOf(Trigger.INSTALL), phone.engine.due())
    }

    @Test
    fun `the extra ask where no law applies isn't repeated either`() = runTest {
        val phone = Phone(this, StoreAsk.NotEligible, minor("13_15", wanted = true))
        phone.marks.last = NOW - day
        phone.engine.foregroundPending = false
        phone.engine.accountSeen(AccountRead(user, minor("13_15", wanted = true)))
        phone.engine.run(host, phone.engine.due())
        assertFalse(phone.marks.install!!.kept)
        assertEquals(NOW - day, phone.marks.last)
        phone.engine.accountSeen(AccountRead(user, minor("13_15", wanted = true)))
        assertEquals(emptySet<Trigger>(), phone.engine.due())
    }

    @Test
    fun `the extra ask with no id to give still counts, so it isn't repeated`() = runTest {
        val phone = Phone(this, StoreAsk.NothingShared, minor("13_15", wanted = true))
        phone.marks.last = NOW - day
        phone.engine.foregroundPending = false
        phone.engine.accountSeen(AccountRead(user, minor("13_15", wanted = true)))
        phone.engine.run(host, phone.engine.due())
        assertEquals(user, phone.marks.install?.userId)
        assertFalse(phone.marks.install!!.kept)
        phone.engine.accountSeen(AccountRead(user, minor("13_15", wanted = true)))
        assertEquals(emptySet<Trigger>(), phone.engine.due())

        // Another account on the phone has no flag of its own.
        phone.signedInAs = other
        phone.engine.accountSeen(AccountRead(other, minor("16_17", wanted = true)))
        assertEquals(setOf(Trigger.INSTALL), phone.engine.due())
    }

    // -- When it asks -------------------------------------------------------------------------

    @Test
    fun `T1 signed out asks and holds the answer, and a sign-in within 10 minutes takes it`() = runTest {
        val phone = Phone(this, answered(13))
        phone.marks.launched = false
        phone.marks.last = null
        phone.signedInAs = null
        assertEquals(setOf(Trigger.FIRST_LAUNCH), phone.engine.due())
        phone.engine.run(host, phone.engine.due())
        assertEquals(1, phone.source.asked)
        assertTrue(phone.marks.launched)
        assertNull("signed out, the age holds nothing", phone.hold)

        phone.signedInAs = user
        phone.engine.signInPending = true
        phone.elapsed += 9 * 60 * 1000
        assertEquals(setOf(Trigger.SIGN_IN), phone.engine.due())
        phone.engine.run(host, phone.engine.due())
        assertEquals("taken from T1", 1, phone.source.asked)
        assertEquals(AgeGroup.FROM_13_TO_15, phone.hold?.storeGroup)

        // Signed out and in again later: more than 10 minutes since T1 asked, so it asks.
        phone.signedInAs = null
        phone.engine.signedOut()
        phone.signedInAs = user
        phone.engine.signInPending = true
        phone.elapsed += 2 * 60 * 1000
        phone.engine.run(host, phone.engine.due())
        assertEquals(2, phone.source.asked)
    }

    @Test
    fun `a failed first-launch ask still marks the launch, and isn't handed to the sign-in`() = runTest {
        val phone = Phone(this, StoreAsk.Failed)
        phone.marks.launched = false
        phone.marks.last = null
        phone.signedInAs = null
        phone.engine.run(host, phone.engine.due())
        assertTrue(phone.marks.launched)
        assertNull("a failure isn't an ask", phone.marks.last)

        phone.source.next = answered(13)
        phone.signedInAs = user
        phone.engine.signInPending = true
        phone.engine.run(host, phone.engine.due())
        assertEquals(2, phone.source.asked)
        assertEquals(user, phone.marks.younger)
    }

    @Test
    fun `a held screen's recheck asks afresh, never taking an earlier answer`() = runTest {
        val phone = Phone(this, answered(13))
        phone.marks.launched = false
        phone.signedInAs = null
        phone.engine.run(host, phone.engine.due())
        phone.signedInAs = user
        phone.engine.signInPending = true
        phone.engine.recheckPending = true
        phone.engine.run(host, phone.engine.due())
        assertEquals(2, phone.source.asked)
    }

    @Test
    fun `a run takes every trigger it was for`() = runTest {
        val phone = Phone(this, StoreAsk.NothingShared)
        phone.engine.signInPending = true
        phone.engine.testPending = true
        phone.engine.recheckPending = true
        phone.engine.installPending = true
        phone.engine.run(host, phone.engine.due())
        assertFalse(phone.engine.signInPending)
        assertFalse(phone.engine.testPending)
        assertFalse(phone.engine.recheckPending)
        assertFalse(phone.engine.installPending)
        assertFalse(phone.engine.foregroundPending)
        assertEquals(emptySet<Trigger>(), phone.engine.due())
    }

    /**
     * Not eligible is not an ask: no law that makes Play share
     * applies, or Play can't answer for this install. Nothing
     * is recorded and every open checks again, so a state whose
     * law starts later is seen at the next open, not a year on.
     */
    @Test
    fun `not eligible records no ask, and the next open checks again`() = runTest {
        val phone = Phone(this, StoreAsk.NotEligible, marks = MemoryMarks())
        assertEquals(setOf(Trigger.YEARLY), phone.engine.due())
        phone.engine.run(host, phone.engine.due())
        assertNull(phone.marks.last)
        assertNull(phone.hold)
        assertEquals("not again in the same open", emptySet<Trigger>(), phone.engine.due())

        phone.engine.foregroundPending = true
        assertEquals("the next open", setOf(Trigger.YEARLY), phone.engine.due())

        // The law applies now and the store was asked: recorded, and the next open waits a year.
        phone.source.next = StoreAsk.NothingShared
        phone.engine.run(host, phone.engine.due())
        assertEquals(NOW, phone.marks.last)
        phone.engine.foregroundPending = true
        assertEquals(emptySet<Trigger>(), phone.engine.due())
        assertEquals(2, phone.source.asked)
    }

    @Test
    fun `the first screen waits for every check but an unanswered install's open check`() = runTest {
        val phone = Phone(this, StoreAsk.NotEligible, marks = MemoryMarks())
        assertEquals(setOf(Trigger.YEARLY), phone.engine.due())
        assertFalse("runs beside the notes", phone.engine.dueAtEntry())

        phone.marks.last = NOW - 400 * day
        assertTrue("a year since an ask", phone.engine.dueAtEntry())

        phone.marks.last = null
        phone.marks.launched = false
        assertTrue("the first launch", phone.engine.dueAtEntry())
        phone.marks.launched = true
        phone.engine.signInPending = true
        assertTrue("a sign-in", phone.engine.dueAtEntry())
        phone.engine.signInPending = false

        phone.marks.last = NOW - 10 * day
        phone.account.changes = listOf(SignificantChange("privacy-1.1", NOW - 2 * day))
        phone.engine.refreshChangesIfStale()
        assertTrue("a change since the last ask", phone.engine.dueAtEntry())
    }

    @Test
    fun `T4 comes due once auth's list is read and a change took effect since the last ask`() = runTest {
        val phone = Phone(this, StoreAsk.NothingShared)
        phone.marks.last = NOW - 10 * day
        phone.account.changes = listOf(SignificantChange("privacy-1.1", NOW - 2 * day))
        assertEquals(emptySet<Trigger>(), phone.engine.due())
        assertTrue(phone.engine.refreshChangesIfStale())
        assertEquals(setOf(Trigger.CHANGE), phone.engine.due())
        // Read once in six hours.
        assertFalse(phone.engine.refreshChangesIfStale())
        phone.elapsed += StoreAgeEngine.CHANGES_FRESH_MS
        assertTrue(phone.engine.refreshChangesIfStale())
        assertEquals(2, phone.account.changeReads)
    }

    private companion object {
        const val NOW = 1_800_000_000_000L
    }
}
