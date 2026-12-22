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

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.pingolin.note.R
import java.io.File
import java.security.MessageDigest
import javax.xml.parsers.DocumentBuilderFactory
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The page shows the language the app's own screens are in. The app sends its strings' own tag
 * (`window.__pingolinDevice.language` = R.string.ui_language); which page language each tag gives is
 * Note web's shellLanguage.vectors.json (note ui/src/lib/i18n, copied here byte for byte: when the
 * page's copy changes, copy it again and pin its new SHA-256).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class ShellLanguageVectorsTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private val file = File("src/test/resources/i18n/shellLanguage.vectors.json")

    /** The tag the app may send, and the language the page then shows. */
    private val cases: List<Pair<String, String>> by lazy {
        val array = JSONObject(file.readText()).getJSONArray("cases")
        (0 until array.length()).map { array.getJSONObject(it).let { c -> c.getString("shell") to c.getString("page") } }
    }
    private val page: Map<String, String> by lazy { cases.toMap() }

    /** Each strings folder and the page language its screens are in. */
    private val folders = mapOf(
        "values" to "en",
        "values-fr" to "fr",
        "values-de" to "de",
        "values-es" to "es",
        "values-ja" to "ja",
        "values-ko" to "ko",
        "values-pt" to "pt",
        "values-b+zh+Hans" to "zh",
    )

    private fun uiLanguage(folder: String): String =
        DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/$folder/ui_language.xml"))
            .getElementsByTagName("string").item(0).textContent

    /** A device language as a resource qualifier; null for what no device sends ("", "fr_CA"). */
    private fun qualifier(tag: String): String? =
        tag.takeIf { it.matches(Regex("[a-z]{2,3}(-[A-Za-z0-9]{2,8})*")) }?.let { "b+" + it.replace('-', '+') }

    @Test
    fun `the vectors are Note web's, byte for byte`() {
        val sum = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
        assertEquals("76b53a2e54da92c06053242ef4d515565468a3372e52ffdf226db886f76c0fff", sum)
        assertEquals(34, cases.size)
    }

    @Test
    fun `the tag each strings folder sends gives the page in that folder's language`() {
        for ((folder, language) in folders) {
            val tag = uiLanguage(folder)
            assertEquals("$folder sends '$tag'", language, page[tag])
        }
    }

    /**
     * With all eight languages packaged (DEV builds; build.gradle.kts LANGUAGES_DEV), a phone set to any
     * vector's language shows its screens, and so the page, in the language the page gives that tag:
     * Android's own choice of folder (Traditional Chinese, Latin American Spanish, Portugal) agrees with
     * the page. A PROD build may package fewer (LANGUAGES_PROD), and then skips this.
     */
    @Test
    fun `a phone in each vector's language gets the page the vectors give that language`() {
        val packaged = folders.all { (folder, _) ->
            val tag = uiLanguage(folder)
            RuntimeEnvironment.setQualifiers(qualifier(tag)!!)
            context.getString(R.string.ui_language) == tag
        }
        if (com.pingolin.note.BuildConfig.ENVIRONMENT == "DEV") assertTrue("DEV builds package all eight", packaged)
        else assumeTrue("this PROD build packages fewer languages", packaged)
        var checked = 0
        for ((tag, expected) in cases) {
            val q = qualifier(tag) ?: continue
            RuntimeEnvironment.setQualifiers(q)
            val sent = context.getString(R.string.ui_language)
            assertEquals("a phone in '$tag' sends '$sent'", expected, page[sent])
            checked++
        }
        assertEquals(32, checked)
    }
}
