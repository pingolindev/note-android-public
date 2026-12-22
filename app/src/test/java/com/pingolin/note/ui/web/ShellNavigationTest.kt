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
import com.pingolin.note.ui.web.ShellNavigation.Where
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Which pages the shell shows itself ([ShellNavigation]).
 *
 * A note's links are target=_blank. Loaded in place, a tapped link in a shared
 * note would put the sharer's page in the app's own frame, next to its cookies,
 * its storage and its hooks. Only the note origin, the account portal's and
 * Track web's are the app's.
 */
class ShellNavigationTest {

    private val inApp = setOf("https://note.pingolindev.com", "https://account.pingolindev.com", "https://track.pingolindev.com")

    private fun where(url: String, mainFrame: Boolean = true): Where {
        val uri = java.net.URI(url)
        return ShellNavigation.decide(uri.scheme, uri.host, uri.port, mainFrame, inApp)
    }

    @Test
    fun `the note origin and the account portal's are shown in the app`() {
        for (url in listOf(
            "https://note.pingolindev.com/",
            "https://note.pingolindev.com/notes/7f3a?x=1#ck=abc",
            "https://NOTE.pingolindev.com/notes",
            "https://note.pingolindev.com:443/",
            "https://account.pingolindev.com/login?return=https%3A%2F%2Fnote.pingolindev.com",
            "https://account.pingolindev.com/settings/recovery-email",
            // The account deletion's erasure chain: Track web's route, carrying the receipt.
            "https://track.pingolindev.com/forget-account#r=eyJ2IjoxfQ.c2ln",
        )) {
            assertEquals(url, Where.IN_APP, where(url))
        }
    }

    @Test
    fun `any other http(s) page in the main frame opens outside the app`() {
        for (url in listOf(
            "https://sharer.example/landing",
            "http://note.pingolindev.com/",
            "https://note.pingolindev.com:8443/",
            "https://note.pingolindev.com.evil.example/",
            "https://evil.example/?next=https://note.pingolindev.com",
            "https://pingolindev.com/",
            "https://www.pingolindev.com/help",
            "https://api-auth.pingolindev.com/api/v1/auth/me",
            "https://track.pingolindev.com.evil.example/forget-account",
            "http://track.pingolindev.com/forget-account",
            "https://note.pingolin.com/",
            "HTTPS://evil.example/",
        )) {
            assertEquals(url, Where.OUTSIDE, where(url))
        }
        // userinfo is not the host: Chromium's URL, as the request carries it, names evil.example.
        assertEquals(Where.OUTSIDE, where("https://note.pingolindev.com@evil.example/"))
        assertEquals("no host", Where.OUTSIDE, ShellNavigation.decide("https", null, -1, true, inApp))
    }

    @Test
    fun `subframes and other schemes are not this rule's`() {
        assertEquals(Where.UNTOUCHED, where("https://challenges.cloudflare.com/turnstile", mainFrame = false))
        assertEquals(Where.UNTOUCHED, where("https://sharer.example/", mainFrame = false))
        for (other in listOf("pingolin-close", "pingolin-settings", "about", "data", "blob", "mailto", "intent", "javascript", null)) {
            assertEquals("$other", Where.UNTOUCHED, ShellNavigation.decide(other, "evil.example", -1, true, inApp))
        }
    }

    @Test
    fun `this build's three origins are the configured ones, normalised`() {
        assertEquals(
            setOf(
                ShellNavigation.originOfUrl(BuildConfig.NOTE_API_BASE_URL),
                ShellNavigation.originOfUrl(BuildConfig.ACCOUNT_BASE_URL),
                ShellNavigation.originOfUrl(BuildConfig.TRACK_WEB_BASE_URL),
            ),
            ShellNavigation.inAppOrigins,
        )
        assertEquals(3, ShellNavigation.inAppOrigins.size)
        // The erasure chain's hosts (account erasureChain.ts CHAIN_HOSTS): this build is dev.
        assertEquals("https://track.pingolindev.com", ShellNavigation.originOfUrl(BuildConfig.TRACK_WEB_BASE_URL))
        assertTrue(ShellNavigation.inAppOrigins.all { it.startsWith("https://") && !it.endsWith("/") })
        assertEquals("https://note.pingolindev.com", ShellNavigation.originOfUrl("https://note.pingolindev.com/"))
        assertEquals("https://account.pingolin.com", ShellNavigation.originOfUrl("https://ACCOUNT.pingolin.com:443/x"))
        assertEquals("http://10.0.2.2:8080", ShellNavigation.originOfUrl("http://10.0.2.2:8080/"))
        assertEquals(null, ShellNavigation.originOfUrl("pingolin-close:"))
    }

    /** Both clients, read from the source: on screen a page that isn't the app's opens in the
     *  browser, after the app's own schemes and in place of the plain "load it"; parked, it is
     *  only cancelled. */
    @Test
    fun `the activity opens other pages outside, and the parked WebView cancels them (read from the source)`() {
        val activity = File("src/main/java/com/pingolin/note/ui/web/WebAppActivity.kt").readText()
        val override = activity.indexOf("override fun shouldOverrideUrlLoading(v: WebView, req: WebResourceRequest): Boolean {")
        val settings = activity.indexOf("if (req.url.scheme == SETTINGS_SCHEME) {", override)
        val decide = activity.indexOf(
            "if (ShellNavigation.decide(req.url.scheme, req.url.host, req.url.port, req.isForMainFrame) ==\n" +
                "                    ShellNavigation.Where.OUTSIDE\n" +
                "                ) {\n" +
                "                    openOutside(req.url)\n" +
                "                    return true\n" +
                "                }\n" +
                "                return false\n" +
                "            }",
            override,
        )
        assertTrue(override in 0 until settings)
        assertTrue(settings < decide)
        assertTrue(activity.contains("startActivity(Intent(Intent.ACTION_VIEW, url).addCategory(Intent.CATEGORY_BROWSABLE))"))
        val retained = File("src/main/java/com/pingolin/note/ui/web/RetainedWebView.kt").readText()
        // The account site's sign-in is cancelled first (PageSignInTest), then this rule.
        assertTrue(
            retained.contains(
                "            return ShellNavigation.decide(req.url.scheme, req.url.host, req.url.port, req.isForMainFrame) ==\n" +
                    "                ShellNavigation.Where.OUTSIDE\n" +
                    "        }",
            ),
        )
        assertTrue("nothing opened while parked", !retained.contains("startActivity("))
    }

    /**
     * The report screen's helpline is a `tel:` and an `sms:` link, which the WebView can't load:
     * a person's tap hands them to the dialer or the messaging app, the number filled in, never called
     * or sent; anything else with those schemes is dropped, and every other scheme is left as it was.
     */
    @Test
    fun `a tapped phone link fills the dialer in, and a text link the messaging app with its text`() {
        fun phone(url: String) = ShellNavigation.phone(url, isMainFrame = true, hasGesture = true)
        assertEquals(ShellNavigation.Phone.Dial("1-800-668-6868"), phone("tel:1-800-668-6868"))
        assertEquals(ShellNavigation.Phone.Dial("+44 800 1111"), phone("tel:+44%20800%201111"))
        assertEquals(ShellNavigation.Phone.Dial("116111"), phone("TEL:116111"))
        // Both platforms' forms of the text: ?&body= (what the page writes) and ?body=.
        assertEquals(ShellNavigation.Phone.Text("686868", "PARLER"), phone("sms:686868?&body=PARLER"))
        assertEquals(ShellNavigation.Phone.Text("686868", "TALK"), phone("sms:686868?body=TALK"))
        assertEquals(ShellNavigation.Phone.Text("85258", "HELLO THERE"), phone("sms:85258?&body=HELLO%20THERE"))
        assertEquals("a + stays a +", ShellNavigation.Phone.Text("+1 686868", "A+B"), phone("sms:+1%20686868?body=A+B"))
        assertEquals(ShellNavigation.Phone.Text("686868", null), phone("sms:686868"))
        assertEquals(ShellNavigation.Phone.Text("686868", null), phone("sms:686868?&body="))
    }

    @Test
    fun `only a tap in the page, on a plain number, is handed out`() {
        assertEquals("a script or a redirect", ShellNavigation.Phone.Refuse, ShellNavigation.phone("tel:116111", isMainFrame = true, hasGesture = false))
        assertEquals("a subframe", ShellNavigation.Phone.Refuse, ShellNavigation.phone("sms:686868?body=TALK", isMainFrame = false, hasGesture = true))
        for (url in listOf(
            "tel:*2767*3855%23", // a code the dialer would run
            "tel:%2A%2306%23",
            "tel:123;ext=4",
            "tel:",
            "tel:call-me",
            "sms:%",
            "sms:+()",
            "tel:" + "1".repeat(33),
        )) {
            assertEquals(url, ShellNavigation.Phone.Refuse, ShellNavigation.phone(url, isMainFrame = true, hasGesture = true))
        }
    }

    @Test
    fun `every other scheme is left as it was`() {
        for (url in listOf(
            "https://note.pingolindev.com/", "http://example.com/", "mailto:help@support.pingolin.com",
            "intent://scan/#Intent;scheme=zxing;end", "javascript:alert(1)", "data:text/html,x", "about:blank",
            "pingolin-settings://open", "telnet://example.com", "smsto:686868", "tel",
        )) {
            assertEquals(url, null, ShellNavigation.phone(url, isMainFrame = true, hasGesture = true))
        }
    }

    @Test
    fun `the activity hands phone links out, and the parked WebView drops them (read from the source)`() {
        val activity = File("src/main/java/com/pingolin/note/ui/web/WebAppActivity.kt").readText()
        val override = activity.indexOf("override fun shouldOverrideUrlLoading(v: WebView, req: WebResourceRequest): Boolean {")
        val phone = activity.indexOf(
            "ShellNavigation.phone(req.url.toString(), req.isForMainFrame, req.hasGesture())?.let {\n" +
                "                    handOut(it)\n" +
                "                    return true\n" +
                "                }",
            override,
        )
        val decide = activity.indexOf("if (ShellNavigation.decide(", override)
        assertTrue("before the http(s) rule", phone in (override + 1) until decide)
        assertTrue(activity.contains("is ShellNavigation.Phone.Dial -> Intent(Intent.ACTION_DIAL, Uri.fromParts(\"tel\", phone.number, null))"))
        assertTrue(activity.contains("Intent.ACTION_SENDTO,"))
        assertTrue(activity.contains(".apply { phone.body?.let { putExtra(\"sms_body\", it) } }"))
        assertEquals("never a call placed by the app", -1, activity.indexOf("ACTION_CALL"))
        val retained = File("src/main/java/com/pingolin/note/ui/web/RetainedWebView.kt").readText()
        assertTrue(retained.contains("if (ShellNavigation.phone(req.url.toString(), req.isForMainFrame, req.hasGesture()) != null) return true"))
    }

    /**
     * A mail link (a link in a note, Settings' report address), which the WebView can't load: left
     * to it, the app's page gives way to an error page. A person's tap begins a message in the mail
     * app with the addresses, subject and body; nothing else the link carries is passed on.
     */
    @Test
    fun `a tapped mail link begins a message, with its addresses, subject and body only`() {
        fun mail(url: String) = ShellNavigation.mail(url, isMainFrame = true, hasGesture = true)
        assertEquals(ShellNavigation.Mail.Compose("someone@example.com", null, null), mail("mailto:someone@example.com"))
        assertEquals(ShellNavigation.Mail.Compose("someone@example.com", null, null), mail("MAILTO:someone@example.com"))
        assertEquals("a + stays a +", ShellNavigation.Mail.Compose("first+tag@example.com", null, null), mail("mailto:first+tag@example.com"))
        assertEquals(
            ShellNavigation.Mail.Compose("a@example.com,b@example.com", "Hi there", "Line one\nline two"),
            mail("mailto:a@example.com,b@example.com?subject=Hi%20there&body=Line%20one%0Aline%20two"),
        )
        assertEquals(ShellNavigation.Mail.Compose("a@example.com", "Hi", null), mail("mailto:a%40example.com?Subject=Hi&body="))
        assertEquals(
            "an attachment or a header the link names is not passed on",
            ShellNavigation.Mail.Compose("a@example.com", null, "x"),
            mail("mailto:a@example.com?attach=file:///sdcard/secret.txt&attachment=/data/x&bcc=c@example.com&body=x"),
        )
    }

    @Test
    fun `only a tap in the page, on an address, begins a message`() {
        assertEquals("a script or a redirect", ShellNavigation.Mail.Refuse, ShellNavigation.mail("mailto:a@example.com", isMainFrame = true, hasGesture = false))
        assertEquals("a subframe", ShellNavigation.Mail.Refuse, ShellNavigation.mail("mailto:a@example.com", isMainFrame = false, hasGesture = true))
        for (url in listOf("mailto:", "mailto:?subject=Hi", "mailto:no-address", "mailto:%", "mailto:a%00@example.com", "mailto:" + "a".repeat(1000) + "@example.com")) {
            assertEquals(url, ShellNavigation.Mail.Refuse, ShellNavigation.mail(url, isMainFrame = true, hasGesture = true))
        }
    }

    @Test
    fun `every other scheme is left to the other rules`() {
        for (url in listOf(
            "https://note.pingolindev.com/", "http://example.com/", "tel:116111", "sms:686868",
            "intent://scan/#Intent;scheme=zxing;end", "javascript:alert(1)", "data:text/html,x", "about:blank",
            "pingolin-settings://open", "mailtox:a@example.com", "mailto",
        )) {
            assertEquals(url, null, ShellNavigation.mail(url, isMainFrame = true, hasGesture = true))
        }
    }

    @Test
    fun `the activity hands mail links out, and the parked WebView drops them (read from the source)`() {
        val activity = File("src/main/java/com/pingolin/note/ui/web/WebAppActivity.kt").readText()
        val override = activity.indexOf("override fun shouldOverrideUrlLoading(v: WebView, req: WebResourceRequest): Boolean {")
        val mail = activity.indexOf(
            "ShellNavigation.mail(req.url.toString(), req.isForMainFrame, req.hasGesture())?.let {\n" +
                "                    handOutMail(it)\n" +
                "                    return true\n" +
                "                }",
            override,
        )
        val decide = activity.indexOf("if (ShellNavigation.decide(", override)
        assertTrue("before the http(s) rule", mail in (override + 1) until decide)
        assertTrue(activity.contains("Intent.ACTION_SENDTO,\n            (\"mailto:\" + Uri.encode(compose.to, \"@,+\")"))
        val retained = File("src/main/java/com/pingolin/note/ui/web/RetainedWebView.kt").readText()
        assertTrue(retained.contains("if (ShellNavigation.mail(req.url.toString(), req.isForMainFrame, req.hasGesture()) != null) return true"))
    }

    /** The navigate hook runs through evaluateJavascript, which has no allowlist: it does nothing
     *  in another origin's document, checked first, and answers 'no-hook' so the page is loaded. */
    @Test
    fun `the route script does nothing in a document of another origin`() {
        val script = ShellNavigation.routeScript("https://note.pingolindev.com", "/note/7f3a")
        assertTrue(script, script.startsWith("(function(){if(location.origin!=="))
        val guard = script.indexOf(")return 'no-hook';")
        val hook = script.indexOf("var n=window.__pingolinNavigate;")
        assertTrue(script, guard in 0 until hook)
        assertTrue(script, script.contains("n(\"\\/note\\/7f3a\");") || script.contains("n(\"/note/7f3a\");"))
        assertTrue(script.endsWith("return 'ok';})()"))
        // A path that tries to break out stays a string.
        val hostile = ShellNavigation.routeScript("https://note.pingolindev.com", "/x\");alert(1);//")
        assertTrue(hostile, hostile.contains("\\\");alert(1);"))
        val activity = File("src/main/java/com/pingolin/note/ui/web/WebAppActivity.kt").readText()
        assertTrue(activity.contains("val js = ShellNavigation.routeScript(origin, path)\n        web.evaluateJavascript(js) { result ->"))
        assertEquals("the hook is built in one place", -1, activity.indexOf("window.__pingolinNavigate"))
    }
}

