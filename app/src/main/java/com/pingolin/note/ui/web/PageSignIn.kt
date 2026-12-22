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

package com.pingolin.note.ui.web

import com.pingolin.note.BuildConfig
import com.pingolin.note.util.AccessTokenExpiry
import com.pingolin.note.util.TokenAuthenticator.RefreshOutcome

/**
 * The page going for the account site's sign-in page, and what the app does instead.
 *
 * The page goes to the account site's `/login` when it takes the session to
 * be over: its own logout(), or a session ended elsewhere that its minute
 * re-check saw before the app did (a JSON 401 wipes the page, which
 * reloads, and its boot sends it there). The account site's origin is shown
 * in the app ([ShellNavigation]), so without this that page renders inside
 * the app and stays on screen with the app still signed in until a
 * relaunch.
 *
 * So a main-frame navigation to it is cancelled, on screen and parked, and the app runs its own
 * check ([sessionCheck], the one the iOS app runs on a return to the foreground):
 *  - refused: the session is over (the one refresher has cleared it), and the app's own sign-in
 *    shows;
 *  - alive: the page is given the session again and loads afresh, at most [RELOAD_LIMIT] times
 *    in [RELOAD_WINDOW_MS];
 *  - no answer within [CHECK_LIMIT_MS], or a page that keeps going there on a live session: the
 *    retry screen, whose Sign out still works.
 * The same rule as note-ios WebShellView (pageWentForSignIn, isAccountSiteSignIn).
 */
internal object PageSignIn {

    /** Reloads after the page went there on a live session, at most this many... */
    const val RELOAD_LIMIT = 2

    /** ...within this long. */
    const val RELOAD_WINDOW_MS = 60_000L

    /** How long the app's check may take before it counts as no answer. */
    const val CHECK_LIMIT_MS = 20_000L

    /** A stored token with more than this left is asked about; closer to its end it is refreshed. */
    const val FRESH_FOR_SECONDS = 120L

    /** What the shell does once its check has an outcome. */
    enum class Step {
        /** The session is over: the app's sign-in. */
        SIGNED_OUT,

        /** The session is alive: the page gets it again and loads afresh. */
        RELOAD,

        /** Nothing was learnt, or the page keeps going there on a live session: the retry screen. */
        RETRY,
    }

    /** What one `GET /auth/me` with the stored token said about the session. */
    enum class Probe {
        ALIVE,

        /** The auth server's JSON 401: this token isn't taken. */
        UNAUTHORIZED,

        /** Anything else: no network, a 5xx, an edge's page. */
        NO_ANSWER,
    }

    /**
     * Whether a navigation is to the account site's sign-in page: `/login` on the account site's
     * own origin ([accountBase]: same scheme, host and port), with any query or fragment (the page
     * adds `redirect=`). [scheme], [host], [port] and [path] as the WebView's request gives them
     * (port -1 when none).
     */
    fun isAccountSiteSignIn(
        scheme: String?,
        host: String?,
        port: Int,
        path: String?,
        accountBase: String = BuildConfig.ACCOUNT_BASE_URL,
    ): Boolean {
        val web = scheme?.lowercase() ?: return false
        if (web != "http" && web != "https") return false
        val account = ShellNavigation.originOfUrl(accountBase) ?: return false
        if (ShellNavigation.origin(web, host, port) != account) return false
        var p = path?.lowercase() ?: return false
        while (p.length > 1 && p.endsWith("/")) p = p.dropLast(1)
        return p == "/login"
    }

    /** Whether [token] has more than [FRESH_FOR_SECONDS] left; false when its expiry can't be read. */
    fun isFresh(token: String?, nowSeconds: Long): Boolean =
        AccessTokenExpiry.expiresAt(token)?.let { it - nowSeconds > FRESH_FOR_SECONDS } ?: false

    /**
     * The app's check: a token near its end is refreshed ([refresh], the one refresher); a fresh
     * one is asked about ([probe]), and a refusal of it goes through the refresher, whose answer
     * stands. Alive is [RefreshOutcome.REFRESHED].
     */
    fun sessionCheck(fresh: Boolean, probe: () -> Probe, refresh: () -> RefreshOutcome): RefreshOutcome {
        if (!fresh) return refresh()
        return when (probe()) {
            Probe.ALIVE -> RefreshOutcome.REFRESHED
            Probe.UNAUTHORIZED -> refresh()
            Probe.NO_ANSWER -> RefreshOutcome.UNREACHABLE
        }
    }

    /**
     * The rule. [ended] answers whether the session the check ran under is over (a refusal the
     * refresher didn't act on, as when another sign-in landed meanwhile, is no answer).
     * [reloadsLately] counts the reloads in the last [RELOAD_WINDOW_MS].
     */
    fun step(outcome: RefreshOutcome, ended: () -> Boolean, reloadsLately: Int): Step = when (outcome) {
        RefreshOutcome.REFUSED -> if (ended()) Step.SIGNED_OUT else Step.RETRY
        RefreshOutcome.REFRESHED -> if (reloadsLately < RELOAD_LIMIT) Step.RELOAD else Step.RETRY
        RefreshOutcome.UNREACHABLE -> Step.RETRY
    }
}
