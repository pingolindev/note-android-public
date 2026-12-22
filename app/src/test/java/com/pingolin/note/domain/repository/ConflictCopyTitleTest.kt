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

package com.pingolin.note.domain.repository

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.pingolin.note.R
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The title of the note that keeps this phone's edit after a version conflict is written into the
 * note in the language the app shows, in the words Note web and Note for iPhone write for that
 * language.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class ConflictCopyTitleTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    /** A note titled "Groceries", and a note with no title, in each language. */
    private val words = mapOf(
        "values" to ("Groceries (conflict copy)" to "Conflict copy"),
        "values-fr" to ("Groceries (copie en conflit)" to "Copie en conflit"),
        "values-de" to ("Groceries (Konfliktkopie)" to "Konfliktkopie"),
        "values-es" to ("Groceries (copia en conflicto)" to "Copia en conflicto"),
        "values-ja" to ("Groceries（競合コピー）" to "競合コピー"),
        "values-ko" to ("Groceries (충돌 사본)" to "충돌 사본"),
        "values-pt" to ("Groceries (cópia em conflito)" to "Cópia em conflito"),
        "values-b+zh+Hans" to ("Groceries（冲突副本）" to "冲突副本"),
    )

    private fun read(folder: String): Map<String, String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/$folder/strings.xml"))
        val nodes = doc.getElementsByTagName("string")
        return (0 until nodes.length).associate { i ->
            val e = nodes.item(i) as org.w3c.dom.Element
            e.getAttribute("name") to e.textContent
        }
    }

    @Test
    fun `in English the title keeps its words and gains the mark`() {
        assertEquals("Groceries (conflict copy)", NoteRepository.conflictCopyTitle(context, "Groceries"))
        assertEquals("Conflict copy", NoteRepository.conflictCopyTitle(context, ""))
        assertEquals("Conflict copy", NoteRepository.conflictCopyTitle(context, "   "))
    }

    @Test
    fun `a title with a percent sign is written as it is`() {
        assertEquals("100% done (conflict copy)", NoteRepository.conflictCopyTitle(context, "100% done"))
    }

    @Test
    fun `each language writes the words Note web and Note for iPhone write`() {
        for ((folder, expected) in words) {
            val strings = read(folder)
            assertEquals(folder, expected.first, String.format(strings.getValue("conflict_copy_title"), "Groceries"))
            assertEquals(folder, expected.second, strings.getValue("conflict_copy_untitled"))
        }
    }

    /** DEV builds package French; a PROD build once French is on its list (build.gradle.kts LANGUAGES_PROD). */
    @Test
    @Config(qualifiers = "fr-rCA")
    fun `in French, wherever the build packages French`() {
        val packaged = context.getString(R.string.ui_language) == "fr"
        if (com.pingolin.note.BuildConfig.ENVIRONMENT == "DEV") assertTrue("DEV builds package French", packaged)
        else assumeTrue("this PROD build packages no French yet", packaged)
        assertEquals("Épicerie (copie en conflit)", NoteRepository.conflictCopyTitle(context, "Épicerie"))
        assertEquals("Copie en conflit", NoteRepository.conflictCopyTitle(context, ""))
    }
}
