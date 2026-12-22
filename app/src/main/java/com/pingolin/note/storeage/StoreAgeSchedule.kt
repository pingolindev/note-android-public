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

/** Why the store is asked. */
enum class Trigger {
    /** T1: the first launch after install, signed in or not. */
    FIRST_LAUNCH,

    /** T2: a sign-in (not a token refresh). */
    SIGN_IN,

    /** T3: a launch or a return to the foreground, signed in, a year after the last ask. */
    YEARLY,

    /** T4: the first launch on or after a significant change took effect. */
    CHANGE,

    /** A dev build's test answer, picked in Settings: asked at once. */
    TEST,

    /** The held screen asks again: at each open, and every minute while it's up. */
    RECHECK,

    /** Auth now wants this install's store id (`store_install_wanted`): the one extra ask for it. */
    INSTALL,
}

/**
 * When the app asks the store. Pure: the phone keeps only the time of the last
 * ask and the "launched before" mark ([StoreAgeMarks]); what is due is worked
 * out from those, the session and the moment.
 */
object StoreAgeSchedule {

    /** T3: at most once in 12 months otherwise (Utah 13-76-202(2)(a)). */
    const val YEAR_MS = 365L * 24 * 60 * 60 * 1000

    /** T2 takes T1's answer when T1 asked in this process less than this long ago. */
    const val REUSE_MS = 10L * 60 * 1000

    /**
     * A last ask further ahead than this is a clock that was set back: it
     * counts as no ask, or a year's wait could become many.
     */
    const val CLOCK_SLACK_MS = 24L * 60 * 60 * 1000

    /** T3 is due: no ask kept, or the last one was 365 days ago or more. */
    fun yearlyDue(lastAsk: Long?, now: Long): Boolean =
        lastAsk == null || lastAsk > now + CLOCK_SLACK_MS || now - lastAsk >= YEAR_MS

    /** T4 is due: a change took effect after the last ask, and by now. */
    fun changeDue(lastAsk: Long?, changes: List<SignificantChange>, now: Long): Boolean =
        lastAsk != null && changes.any { it.effectiveAt > lastAsk && it.effectiveAt <= now }

    /**
     * What is due now.
     *
     * @param firstLaunch the "launched before" mark is not there yet (T1).
     * @param signInPending a sign-in went through and hasn't been checked (T2).
     * @param foreground a launch or a return to the foreground that hasn't been
     *   looked at yet: T3 and T4 are asked only then, never as the person moves
     *   between screens.
     * @param changes auth's significant changes, or null while unknown.
     */
    fun due(
        firstLaunch: Boolean,
        signInPending: Boolean,
        foreground: Boolean,
        signedIn: Boolean,
        lastAsk: Long?,
        changes: List<SignificantChange>?,
        now: Long,
    ): Set<Trigger> = buildSet {
        if (firstLaunch) add(Trigger.FIRST_LAUNCH)
        if (signInPending && signedIn) add(Trigger.SIGN_IN)
        if (foreground && signedIn) {
            if (yearlyDue(lastAsk, now)) add(Trigger.YEARLY)
            if (changes != null && changeDue(lastAsk, changes, now)) add(Trigger.CHANGE)
        }
    }

    /**
     * T2 takes T1's answer instead of asking again: T1 asked in this app
     * process (elapsed time, which a clock change can't move) under 10 minutes
     * ago.
     */
    fun reuseFirstLaunch(firstLaunchAskedAt: Long?, nowElapsed: Long): Boolean =
        firstLaunchAskedAt != null && nowElapsed - firstLaunchAskedAt in 0 until REUSE_MS
}
