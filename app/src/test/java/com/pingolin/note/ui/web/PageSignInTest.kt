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

import com.pingolin.note.ui.web.PageSignIn.Probe
import com.pingolin.note.ui.web.PageSignIn.Step
import com.pingolin.note.util.TokenAuthenticator.RefreshOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Base64

/**
 * The page going for the account site's sign-in (its own logout(), or a session ended elsewhere
 * that its re-check saw first): the app asks the auth server itself and shows its own sign-in,
 * never that page inside the app. The same cases as note-ios PageSignInTests.
 */
class PageSignInTest {

    private val dev = "https://account.pingolindev.com/"
    private val prod = "https://account.pingolin.com/"

    /** The URL as the WebView hands it over: android.net.Uri's scheme, host, port (-1 for none) and path. */
    private fun signIn(url: String, base: String = dev): Boolean {
        val uri = java.net.URI(url)
        return PageSignIn.isAccountSiteSignIn(uri.scheme, uri.host, uri.port, uri.path, base)
    }

    @Test
    fun `the account site's sign-in page is recognised, and nothing else is`() {
        for ((url, expected) in listOf(
            "https://account.pingolindev.com/login" to true,
            "https://account.pingolindev.com/login?redirect=https%3A%2F%2Fnote.pingolindev.com%2F" to true,
            "https://account.pingolindev.com/login#top" to true,
            "https://account.pingolindev.com/login/" to true,
            "https://ACCOUNT.pingolindev.com/Login" to true,
            "https://account.pingolindev.com:443/login" to true,
            "https://account.pingolindev.com/" to false,
            "https://account.pingolindev.com/family" to false,
            "https://account.pingolindev.com/login-help" to false,
            "https://account.pingolindev.com/loginx" to false,
            "https://account.pingolindev.com/settings/login" to false,
            "https://note.pingolindev.com/login" to false,
            "https://track.pingolindev.com/login" to false,
            "http://account.pingolindev.com/login" to false,
            "https://account.pingolindev.com:8443/login" to false,
            "https://account.pingolindev.com.example.net/login" to false,
            "https://evilaccount.pingolindev.com/login" to false,
            "https://account-pingolindev.com/login" to false,
            "https://xn--accunt-6ve.pingolindev.com/login" to false,
            "https://account.pingolin.com/login" to false,
        )) {
            assertEquals(url, expected, signIn(url))
        }
    }

    @Test
    fun `prod's account site in a prod build, never dev's, and a port is part of the origin`() {
        assertTrue(signIn("https://account.pingolin.com/login?redirect=x", prod))
        assertFalse(signIn("https://account.pingolindev.com/login", prod))
        assertTrue(signIn("http://localhost:3001/login", "http://localhost:3001"))
        assertFalse(signIn("http://localhost:3000/login", "http://localhost:3001"))
        assertFalse("not http(s)", PageSignIn.isAccountSiteSignIn("pingolin-signout", "go", -1, "/login", dev))
        assertFalse("no path", PageSignIn.isAccountSiteSignIn("https", "account.pingolindev.com", -1, null, dev))
        assertFalse("no host", PageSignIn.isAccountSiteSignIn("https", null, -1, "/login", dev))
    }

    /**
     * Refused: the session ends here. Alive: the page loads again, twice a minute at most. Nothing
     * learnt, or a refusal that ended nothing: the retry screen.
     */
    @Test
    fun `what the app does with its own check`() {
        var asked = 0
        val ends = { asked++; true }
        val endsNothing = { asked++; false }
        assertEquals(Step.SIGNED_OUT, PageSignIn.step(RefreshOutcome.REFUSED, ends, reloadsLately = 0))
        assertEquals(1, asked)
        assertEquals(Step.RETRY, PageSignIn.step(RefreshOutcome.REFUSED, endsNothing, reloadsLately = 0))
        assertEquals(2, asked)
        asked = 0
        assertEquals(Step.RELOAD, PageSignIn.step(RefreshOutcome.REFRESHED, ends, reloadsLately = 0))
        assertEquals(Step.RELOAD, PageSignIn.step(RefreshOutcome.REFRESHED, ends, reloadsLately = 1))
        assertEquals(Step.RETRY, PageSignIn.step(RefreshOutcome.REFRESHED, ends, reloadsLately = 2))
        assertEquals(Step.RETRY, PageSignIn.step(RefreshOutcome.UNREACHABLE, ends, reloadsLately = 0))
        assertEquals("only a refusal asks whether the session ended", 0, asked)
        assertEquals(2, PageSignIn.RELOAD_LIMIT)
        assertEquals(60_000L, PageSignIn.RELOAD_WINDOW_MS)
        assertEquals(20_000L, PageSignIn.CHECK_LIMIT_MS)
    }

    /** A token near its end is refreshed; a fresh one is asked about, and a refusal of it goes to the refresher. */
    @Test
    fun `the check asks the auth server about a fresh token, and refreshes a token near its end`() {
        var probes = 0
        var refreshes = 0
        fun check(fresh: Boolean, probe: Probe, refresh: RefreshOutcome) =
            PageSignIn.sessionCheck(fresh, { probes++; probe }, { refreshes++; refresh })

        assertEquals(RefreshOutcome.REFUSED, check(fresh = false, Probe.ALIVE, RefreshOutcome.REFUSED))
        assertEquals("near its end: no probe", 0 to 1, probes to refreshes)

        assertEquals(RefreshOutcome.REFRESHED, check(fresh = true, Probe.ALIVE, RefreshOutcome.REFUSED))
        assertEquals("alive: no refresh", 1 to 1, probes to refreshes)

        assertEquals(RefreshOutcome.REFUSED, check(fresh = true, Probe.UNAUTHORIZED, RefreshOutcome.REFUSED))
        assertEquals(RefreshOutcome.REFRESHED, check(fresh = true, Probe.UNAUTHORIZED, RefreshOutcome.REFRESHED))
        assertEquals("a 401 goes to the refresher", 3 to 3, probes to refreshes)

        assertEquals(RefreshOutcome.UNREACHABLE, check(fresh = true, Probe.NO_ANSWER, RefreshOutcome.REFUSED))
        assertEquals("no answer: nothing more", 4 to 3, probes to refreshes)
    }

    @Test
    fun `fresh means more than two minutes left, and an unreadable token is never fresh`() {
        fun token(exp: Long): String {
            val enc = Base64.getUrlEncoder().withoutPadding()
            return enc.encodeToString("{\"alg\":\"none\"}".toByteArray()) + "." +
                enc.encodeToString("{\"exp\":$exp}".toByteArray()) + ".sig"
        }
        val now = 1_800_000_000L
        assertTrue(PageSignIn.isFresh(token(now + 121), now))
        assertFalse(PageSignIn.isFresh(token(now + 120), now))
        assertFalse(PageSignIn.isFresh(token(now - 10), now))
        assertFalse(PageSignIn.isFresh("not-a-jwt", now))
        assertFalse(PageSignIn.isFresh(null, now))
    }

    /** Where the check runs: before the account site's origin could be shown, on screen and parked. */
    @Test
    fun `the shell checks before the account site can render, on screen and parked`() {
        val match = "PageSignIn.isAccountSiteSignIn(req.url.scheme, req.url.host, req.url.port, req.url.path)"
        val activity = File("src/main/java/com/pingolin/note/ui/web/WebAppActivity.kt").readText()
        val override = activity.substringAfter("override fun shouldOverrideUrlLoading(v: WebView, req: WebResourceRequest): Boolean {")
        assertTrue(override.contains("req.isForMainFrame &&\n                    $match\n                ) {\n                    pageWentForSignIn()\n                    return true"))
        assertTrue(
            "before the origins shown in the app are decided",
            override.indexOf(match) in 0 until override.indexOf("ShellNavigation.decide("),
        )
        assertTrue("a parked page's attempt is checked at the next resume", activity.contains("if (RetainedWebView.takeWentForSignIn()) pageWentForSignIn()"))

        val parked = File("src/main/java/com/pingolin/note/ui/web/RetainedWebView.kt").readText()
            .substringAfter("override fun shouldOverrideUrlLoading(v: WebView, req: WebResourceRequest): Boolean {")
        assertTrue(parked.contains("$match\n            ) {\n"))
        assertTrue(parked.contains("                wentForSignIn = true\n                return true\n            }"))
        assertTrue(parked.indexOf(match) in 0 until parked.indexOf("ShellNavigation.decide("))
    }
}
