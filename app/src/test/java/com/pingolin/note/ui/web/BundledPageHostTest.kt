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

import com.pingolin.note.ui.web.WebAppAssets.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The host the bundled page runs on, in each flavour.
 *
 * The page decides some things by its own host and nothing else: boards are
 * offered on note.pingolin.com and note.pingolindev.com (note ui
 * lib/board/offered.ts). The bundle is the site's own build with no build flag
 * that could tell prod from dev, so the prod app offers boards only because
 * its page runs at https://note.pingolin.com. Unit tests run the dev variant,
 * so the prod flavour is read from the build file.
 */
class BundledPageHostTest {

    private val build = File("build.gradle.kts").readText()

    private fun noteBase(flavour: String): String {
        val block = build.substringAfter("create(\"$flavour\") {").substringBefore("\n        }")
        val field = Regex("""buildConfigField\("String", "NOTE_API_BASE_URL", "\\"([^"\\]+)\\""\)""")
        return field.find(block)?.groupValues?.get(1) ?: error("no NOTE_API_BASE_URL in flavour $flavour")
    }

    @Test
    fun `each flavour runs the page on its own site`() {
        assertEquals("https://note.pingolin.com/", noteBase("prod"))
        assertEquals("https://note.pingolindev.com/", noteBase("dev"))
    }

    @Test
    fun `the page the app opens is the bundle, answered at that origin`() {
        for (flavour in listOf("prod", "dev")) {
            val base = noteBase(flavour)
            val host = base.substringAfter("://").trimEnd('/')
            assertTrue(flavour, WebAppAssets.isAppOrigin("https", host, -1, base))
        }
        // WebAppActivity.startUrl: the grid or `/note/<id>` on that base, which the shell answers with the bundle's page.
        assertEquals(Route.Asset("webapp/index.html"), WebAppAssets.route("GET", "/note/7d3c2a4e-58a1-4f0b-9c55-2f6b0e1d9a10"))
        assertEquals(Route.Asset("webapp/index.html"), WebAppAssets.route("GET", "/"))
        val activity = File("src/main/java/com/pingolin/note/ui/web/WebAppActivity.kt").readText()
        assertTrue(activity.contains("val base = BuildConfig.NOTE_API_BASE_URL.trimEnd('/')"))
        assertTrue(activity.contains("return if (noteId.isNullOrBlank()) \"\$base/\" else \"\$base/note/\$noteId\""))
        assertTrue(activity.contains("WebAppShellServer(\n                    context.applicationContext.assets,\n                    BuildConfig.NOTE_API_BASE_URL,\n                )"))
    }
}
