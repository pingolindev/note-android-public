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

package com.pingolin.note.minorpush

import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

/**
 * A minor's notifications on a device in Vermont (9 V.S.A.
 * 2449d(a)(1)(H), 2449f(a)(5)), the app's own part: for an
 * account under 18 whose device is in Vermont, the app posts
 * nothing of a kind the minor hasn't turned on, and nothing from
 * 00:00 until 06:01 in Vermont. Pure: the tests run it as it is.
 */
object VermontRule {

    /** Vermont is wholly in this zone; no device time zone is read. */
    val ZONE: ZoneId = ZoneId.of("America/New_York")

    /** The first minute notifications may show again. */
    private val RELEASE: LocalTime = LocalTime.of(6, 1)

    /** Note's kinds, as `minor_pushes_on` names them; [OTHER] has no switch. */
    enum class Kind(val wire: String?) {
        REMINDERS("reminders"),
        SHARED_NOTES("shared_notes"),

        /** Anything else the app would post (the plan-limit notice): no kind turns it on. */
        OTHER(null),
    }

    /** What happens to one notification the app would post. */
    enum class Verdict {
        /** Posted now. */
        SHOW,

        /** Posted at 06:01 or at the next app open, whichever is first (a reminder, a re-post). */
        HOLD,

        /** Not posted. */
        DROP,
    }

    /** From 00:00 until 06:01 in Vermont: `[00:00, 06:01)` America/New_York. */
    fun night(now: Instant): Boolean = now.atZone(ZONE).toLocalTime().isBefore(RELEASE)

    /** The next 06:01 in Vermont after [now]. */
    fun nextRelease(now: Instant): Instant {
        val here = now.atZone(ZONE)
        val today = here.toLocalDate().atTime(RELEASE).atZone(ZONE).toInstant()
        return if (today.isAfter(now)) today else here.toLocalDate().plusDays(1).atTime(RELEASE).atZone(ZONE).toInstant()
    }

    /**
     * A notification of [kind] the app would post now. Anyone but a minor whose
     * device is in Vermont: [Verdict.SHOW]. For that minor: a kind not turned
     * on is never shown; at night, what the minor set or pinned themselves
     * ([holdable]: a reminder, a pinned note put back) waits for 06:01 or the
     * next open, and anything else is dropped (a push about something from
     * 02:00 is stale by 06:01; the app shows it when opened).
     */
    fun verdict(vermontMinor: Boolean, kind: Kind, kindsOn: Set<String>, now: Instant, holdable: Boolean): Verdict = when {
        !vermontMinor -> Verdict.SHOW
        kind.wire == null || kind.wire !in kindsOn -> Verdict.DROP
        night(now) -> if (holdable) Verdict.HOLD else Verdict.DROP
        else -> Verdict.SHOW
    }

    /**
     * A pinned note put back outside active use (after a reboot): the pinned
     * note stays, but at night it waits for 06:01 or the next open.
     */
    fun repost(vermontMinor: Boolean, now: Instant): Verdict =
        if (vermontMinor && night(now)) Verdict.HOLD else Verdict.SHOW

    /**
     * What a push registration says about Vermont: a minor's app
     * the last answer (never known: not in Vermont); an account no longer a
     * minor `false` once, if it ever said true; an adult's nothing.
     */
    fun report(minor: Boolean, answer: Boolean?, lastReported: Boolean?): Boolean? = when {
        minor -> answer ?: false
        lastReported == true -> false
        else -> null
    }
}
