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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * What holds the app in place of the notes. Built
 * from the marks the phone keeps and, for the screen
 * only, the store's group from the latest answer in
 * this process. Not a data class: nothing prints it.
 *
 * @param youngerFor the account the age screen holds (its mark), or null.
 * @param storeGroup the store's group from the latest answer, younger than the
 *   account's; null when the latest ask failed or had no answer ("Can't check
 *   right now").
 * @param account the account's `minor` as auth last said, for the confirm text.
 * @param changeWaiting the change a parent hasn't approved (its mark), or null.
 */
class StoreAgeHold(
    val youngerFor: String?,
    val storeGroup: AgeGroup?,
    val account: MinorDto?,
    val changeWaiting: String?,
)

/** What a check needs from auth, behind an interface so the tests answer for it. */
interface StoreAgeAccount {

    /** The signed-in account and its `minor` (`GET /auth/me`), or null when it couldn't be read. */
    suspend fun read(): AccountRead?

    /** Auth's significant changes (`GET /api/config`), or null when they couldn't be read. */
    suspend fun changes(): List<SignificantChange>?

    /** `PUT /api/v1/family/store-install`. Never throws. */
    suspend fun sendInstall(installId: String): InstallSent
}

class AccountRead(val userId: String, val minor: MinorDto?)

/** What auth did with a store install id. */
enum class InstallSent {
    /** Kept. */
    KEPT,

    /** Not kept (not yet, an adult's, refused) or not answered: nothing is kept on the phone either. */
    NOT_KEPT,
}

/**
 * One phone's store age checks: what is due, the ask, and what follows from
 * the answer. No Android lifecycle in it (StoreAgeCheck brings that), so the
 * tests drive it as it is. Called on one thread (the main one).
 *
 * The answer is used here and dropped: never stored, sent or logged. What may
 * leave the phone is a minor's store install id. What the phone
 * keeps is in [StoreAgeMarks].
 *
 * The rules for a hold: the age screen's mark holds the app for
 * that account until the change succeeds, a sign-out, or an answer that says
 * the same group or older; an ask that fails or brings no answer never lifts
 * it. The change mark holds it, whoever is signed in (it is the Google
 * account's consent), until Play's approval date reaches the latest change in
 * force, or the person is no longer supervised.
 */
class StoreAgeEngine(
    private val source: StoreAgeSource,
    private val account: StoreAgeAccount,
    private val marks: StoreAgeMarks,
    /** The signed-in account's id, or null when signed out. */
    private val currentUser: () -> String?,
    /** Where a store install id is sent from, so a check never waits on it. */
    private val background: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    private val elapsed: () -> Long = android.os.SystemClock::elapsedRealtime,
    /** A dev build's test change (StoreAgeTestScenario); empty otherwise. */
    private val testChanges: () -> List<SignificantChange> = { emptyList() },
) {

    private val _hold = MutableStateFlow<StoreAgeHold?>(null)
    val hold: StateFlow<StoreAgeHold?> = _hold.asStateFlow()

    /** A launch or return to the foreground not yet looked at (T3, T4). True at process start. */
    var foregroundPending = true

    /** A sign-in went through and hasn't been checked yet (T2). */
    var signInPending = false

    /** A dev build's test answer was picked: asked at once. */
    var testPending = false

    /** The held screen asks again (at each open, and every minute while it's up). */
    var recheckPending = false

    /** Auth now wants this install's store id and none was asked for: one extra ask. */
    var installPending = false

    /** T1's ask in this process, for T2 to take within 10 minutes. */
    private class HeldAsk(val ask: StoreAsk, val askedAt: Long, val elapsedAt: Long)

    private var firstLaunchAsk: HeldAsk? = null

    /** The store's group from the latest answer, younger than the held account's; in memory only. */
    private var freshGroup: AgeGroup? = null
    private var lastAccount: MinorDto? = null

    private var knownChanges: List<SignificantChange>? = null
    private var changesReadAt = 0L

    /** Moves on at each change of the account or session: a check that began before decides no age. */
    private var epoch = 0

    fun due(): Set<Trigger> {
        val due = StoreAgeSchedule.due(
            firstLaunch = !marks.launchedBefore(),
            signInPending = signInPending,
            foreground = foregroundPending,
            signedIn = currentUser() != null,
            lastAsk = marks.lastAsk(),
            changes = knownChanges,
            now = clock(),
        ).toMutableSet()
        if (testPending) due += Trigger.TEST
        if (recheckPending) due += Trigger.RECHECK
        if (installPending && currentUser() != null) due += Trigger.INSTALL
        return due
    }

    /**
     * What the first screen waits for before the notes: everything due, but
     * the open's check of an install never answered (no ask time recorded),
     * which runs beside the notes. Outside the states whose law applies that
     * check comes at every open, and a launch must not wait on it each time.
     */
    fun dueAtEntry(): Boolean {
        val due = due()
        return due.any { it != Trigger.YEARLY } || (Trigger.YEARLY in due && marks.lastAsk() != null)
    }

    /** The hold now, from the marks: called when the session or the marks change. */
    fun refresh() {
        val user = currentUser()
        val younger = marks.youngerHold()?.takeIf { it == user }
        val change = marks.changeHold()
        if (younger == null) freshGroup = null
        _hold.value = if (younger == null && change == null) {
            null
        } else {
            StoreAgeHold(younger, freshGroup.takeIf { younger != null }, lastAccount, change)
        }
    }

    /** Run one check for [triggers], asking from [host]. */
    suspend fun run(host: Activity, triggers: Set<Trigger>) {
        if (triggers.isEmpty()) return
        // Whatever is in hand is taken by this one ask.
        foregroundPending = false
        if (Trigger.SIGN_IN in triggers) signInPending = false
        if (Trigger.TEST in triggers) testPending = false
        if (Trigger.RECHECK in triggers) recheckPending = false
        if (Trigger.INSTALL in triggers) installPending = false
        val user = currentUser()
        val startedAt = epoch

        val firstLaunch = Trigger.FIRST_LAUNCH in triggers
        // T2 takes T1's answer when T1 asked in this process under 10 minutes ago.
        val reused = firstLaunchAsk
            ?.takeIf { !firstLaunch && Trigger.SIGN_IN in triggers && fresh(triggers) }
            ?.takeIf { StoreAgeSchedule.reuseFirstLaunch(it.elapsedAt, elapsed()) }
        val askedAt: Long
        val ask: StoreAsk
        if (reused != null) {
            ask = reused.ask
            askedAt = reused.askedAt
        } else {
            ask = source.ask(host)
            askedAt = clock()
        }
        if (firstLaunch) {
            marks.markLaunched()
            if (ask !is StoreAsk.Failed) firstLaunchAsk = HeldAsk(ask, askedAt, elapsed())
        }

        when (ask) {
            // Failed, or no answer: every hold stays, and the screen says it can't check.
            StoreAsk.Failed -> freshGroup = null
            StoreAsk.NothingShared -> {
                marks.recordAsk(askedAt)
                freshGroup = null
                if (Trigger.INSTALL in triggers && user != null) askedForInstall(user)
            }
            // Not an ask: no time recorded, so the next open checks again.
            StoreAsk.NotEligible -> {
                freshGroup = null
                if (Trigger.INSTALL in triggers && user != null) askedForInstall(user)
            }
            is StoreAsk.Answered -> {
                marks.recordAsk(askedAt)
                decide(ask.answer, user, triggers, startedAt)
            }
        }
        refresh()
    }

    /** No trigger here wants an ask of its own (a test, a held screen's recheck). */
    private fun fresh(triggers: Set<Trigger>) = Trigger.TEST !in triggers && Trigger.RECHECK !in triggers

    private suspend fun decide(answer: StoreAgeAnswer, user: String?, triggers: Set<Trigger>, startedAt: Int) {
        // The significant change: the Google account's consent, whoever is signed in.
        if (!answer.supervised) {
            marks.releaseChange()
        } else {
            val changes = changesForCheck()
            if (changes != null) {
                val latest = StoreAgeRule.latestInForce(changes, clock())
                if (latest != null && StoreAgeRule.changesWaiting(true, answer.changesApprovedThrough, changes, clock())) {
                    marks.holdChange(latest.id.ifEmpty { "change" })
                } else {
                    marks.releaseChange()
                }
            }
            // The list unread: the mark stays as it is.
        }

        // The age: signed in only (signed out, the sign-in decides).
        if (user == null) return
        val store = StoreAgeRule.storeGroup(answer.ageLower)
        val read = account.read()
        // The account changed (or the session ended) while this asked: what it read is old.
        if (epoch != startedAt) return
        if (read == null || read.userId != user || currentUser() != user) {
            // The account unread: nothing is decided. A hold stays, showing the store's own group.
            freshGroup = store?.takeIf { it != AgeGroup.ADULT }
            return
        }
        lastAccount = read.minor
        val accountGroup = StoreAgeRule.accountGroup(read.minor)
        val younger = StoreAgeRule.younger(store, accountGroup)
        when {
            younger != null -> {
                marks.holdYounger(user)
                freshGroup = younger
            }
            // The same or older: the mark goes. A store never moves an account up.
            store != null && accountGroup != null -> {
                marks.releaseYounger()
                freshGroup = null
            }
            // No age in the answer, or a group this build doesn't know: a hold stays.
            else -> freshGroup = null
        }
        install(read, user, store, answer.installId, triggers)
    }

    /**
     * A minor's store install id: sent when auth says it wants one
     * (`store_install_wanted`) and the store says under 18, if this install has
     * no "kept" flag yet, and again with the regular checks (T1 to T3) while
     * auth wants it. The phone keeps only the flag, never the id.
     */
    private fun install(read: AccountRead, user: String, store: AgeGroup?, rawId: String?, triggers: Set<Trigger>) {
        if (read.minor?.storeInstallWanted != true) {
            marks.installFlag()?.takeIf { it.userId == user }?.let { marks.clearInstallFlag() }
            return
        }
        val flag = marks.installFlag()?.takeIf { it.userId == user }
        val id = StoreAgeRule.sendableInstallId(rawId)?.takeIf { store != null && store != AgeGroup.ADULT }
        if (id == null) {
            if (Trigger.INSTALL in triggers) askedForInstall(user)
            return
        }
        val regular = triggers.any { it == Trigger.FIRST_LAUNCH || it == Trigger.SIGN_IN || it == Trigger.YEARLY }
        if (flag?.kept == true && !regular) return
        background.launch {
            val sent = account.sendInstall(id)
            if (sent == InstallSent.KEPT) {
                marks.setInstallFlag(InstallFlag(user, kept = true))
            } else if (flag == null) {
                // Not kept ("not yet", or not answered): no extra ask for it again; the
                // regular checks send it while auth wants it.
                marks.setInstallFlag(InstallFlag(user, kept = false))
            }
        }
    }

    private fun askedForInstall(user: String) {
        if (marks.installFlag()?.takeIf { it.userId == user } == null) marks.setInstallFlag(InstallFlag(user, kept = false))
    }

    /**
     * What auth said of the signed-in account outside a check (at a launch or a
     * return to the foreground): when it now wants this install's store id and
     * none was asked for, one extra ask is due; when it no longer
     * wants one, the flag goes, so a later "wanted" asks once again.
     */
    fun accountSeen(read: AccountRead) {
        val user = currentUser() ?: return
        if (read.userId != user) return
        lastAccount = read.minor
        val flag = marks.installFlag()?.takeIf { it.userId == user }
        if (read.minor?.storeInstallWanted == true) {
            if (flag == null) installPending = true
        } else if (flag != null) {
            marks.clearInstallFlag()
        }
    }

    /**
     * The account changed on the age screen: the change succeeded (200, or
     * younger already), so the mark goes; [minor] is what auth says now.
     */
    fun accountChanged(minor: MinorDto?) {
        epoch++
        lastAccount = minor
        marks.releaseYounger()
        freshGroup = null
        refresh()
    }

    /** The session ended: the age screen's mark and the install flag go with the account. The change mark stays. */
    fun signedOut() {
        epoch++
        marks.releaseYounger()
        marks.clearInstallFlag()
        freshGroup = null
        lastAccount = null
        signInPending = false
        installPending = false
        refresh()
    }

    /**
     * Read auth's significant changes when the copy held is older than six
     * hours (at a launch or return to the foreground, for T4). True when read.
     */
    suspend fun refreshChangesIfStale(): Boolean {
        if (knownChanges != null && elapsed() - changesReadAt < CHANGES_FRESH_MS) return false
        val read = account.changes() ?: return false
        knownChanges = read
        changesReadAt = elapsed()
        return true
    }

    /** The changes a check decides on: the copy held while fresh, else read now; null when none is known. */
    private suspend fun changesForCheck(): List<SignificantChange>? {
        refreshChangesIfStale()
        return knownChanges?.let { it + testChanges() }
    }

    companion object {
        const val CHANGES_FRESH_MS = 6L * 60 * 60 * 1000
    }
}
