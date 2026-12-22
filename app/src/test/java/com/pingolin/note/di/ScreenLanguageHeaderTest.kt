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

package com.pingolin.note.di

import android.content.Context
import com.pingolin.note.R
import com.pingolin.note.util.CircuitBreakerInterceptor
import com.pingolin.note.util.CompromisedKeyTrustManager
import com.pingolin.note.util.RateLimitInterceptor
import com.pingolin.note.util.SessionManager
import io.mockk.every
import io.mockk.mockk
import okhttp3.ConnectionPool
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.io.File
import java.security.KeyStore
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * Auth and Note write their emails in the language the app's screens show, which the one API client
 * sends as Pingolin-Language (ScreenLanguage): to our own hosts only, never on an anonymous report,
 * and never over a language a caller set. Accept-Language is left alone: auth never reads it.
 */
class ScreenLanguageHeaderTest {

    private lateinit var server: MockWebServer
    private var screens = "zh-Hans"
    private val context = mockk<Context>(relaxed = true).also {
        every { it.getString(R.string.ui_language) } answers { screens }
    }
    private val session = mockk<SessionManager>(relaxed = true).also { every { it.getAccessToken() } returns "token" }

    private fun platformTrust(): X509TrustManager =
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            .apply { init(null as KeyStore?) }.trustManagers.filterIsInstance<X509TrustManager>().first()

    private fun client(apiHosts: Set<String>) = AppModule.provideOkHttpClient(
        session, mockk(relaxed = true), CircuitBreakerInterceptor(), RateLimitInterceptor(), ConnectionPool(), apiHosts,
        CompromisedKeyTrustManager(platformTrust(), { chain, _, _ -> chain.toList() }, emptySet()),
        context,
    )

    private fun send(apiHosts: Set<String>, build: Request.Builder.() -> Unit = {}): okhttp3.mockwebserver.RecordedRequest {
        server.enqueue(MockResponse().setResponseCode(204))
        client(apiHosts).newCall(Request.Builder().url(server.url("/api/v1/auth/me")).apply(build).build()).execute().close()
        return server.takeRequest()
    }

    @Before fun start() { server = MockWebServer().apply { start() } }
    @After fun stop() { server.shutdown() }

    @Test
    fun `our own hosts hear the language the screens show, as it is at each request`() {
        assertEquals("zh-Hans", send(setOf(server.hostName)).getHeader("Pingolin-Language"))
        screens = "fr"
        assertEquals("fr", send(setOf(server.hostName)).getHeader("Pingolin-Language"))
    }

    @Test
    fun `Accept-Language is left alone`() {
        assertNull(send(setOf(server.hostName)).getHeader("Accept-Language"))
        assertEquals("fr-CA", send(setOf(server.hostName)) { header("Accept-Language", "fr-CA") }.getHeader("Accept-Language"))
    }

    @Test
    fun `another host hears none`() {
        assertNull(send(emptySet()).getHeader("Pingolin-Language"))
    }

    @Test
    fun `an anonymous report says no language`() {
        val sent = send(setOf(server.hostName)) { header("X-Pingolin-Anon", "1") }
        assertNull(sent.getHeader("Pingolin-Language"))
        assertNull(sent.getHeader("X-Pingolin-Anon"))
        assertNull(sent.getHeader("Authorization"))
    }

    @Test
    fun `a language a caller set is kept`() {
        assertEquals("de", send(setOf(server.hostName)) { header("Pingolin-Language", "de") }.getHeader("Pingolin-Language"))
    }

    @Test
    fun `the prefetch of the page's account says the same language`() {
        val prefetch = File("src/main/java/com/pingolin/note/ui/web/AuthMePrefetch.kt").readText()
        assertEquals(1, Regex("""setRequestProperty\(com\.pingolin\.note\.util\.ScreenLanguage\.HEADER, language\)""").findAll(prefetch).count())
    }
}
