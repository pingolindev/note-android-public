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

package com.pingolin.note.util

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.pingolin.note.ui.settings.deletionNoticeText
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The lines the view models say in English and the screens show in the reader's language: in the
 * English resources each comes out as the very line the logic compared, so the two can't drift, and
 * a line with a number is rebuilt from its number.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class PlainLinesTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `every known line's English resource is the line itself`() {
        val wrong = PlainLines.lines.filter { (line, res) -> context.getString(res) != line }.keys
        assertEquals("resources that no longer say their line: $wrong", emptySet<String>(), wrong)
        assertEquals(30, PlainLines.lines.size)
    }

    @Test
    fun `a line with a number is rebuilt from it, the same in English`() {
        for (line in listOf(
            "Too many attempts. Try again in 1m 5s.",
            "Too many attempts. Try again in 42s.",
            "Invalid email or password (2 attempts left)",
            "Your 3 App Store subscriptions are still running. Apple will keep charging you until you cancel them " +
                "yourself: open Settings, tap your name, then Subscriptions.",
        )) {
            assertEquals(line, PlainLines.local(context, line))
        }
        // One try left: the plural's own form.
        assertEquals(
            "That code isn't right. Please try again. (1 attempt left)",
            PlainLines.local(context, "That code isn't right. Please try again. (1 attempts left)"),
        )
    }

    @Test
    fun `a deletion notice is shown paragraph by paragraph`() {
        for ((appStore, failed, erasure) in listOf(
            Triple(1, 0, "completed"), Triple(3, 1, "queued"), Triple(0, 1, "failed"), Triple(0, 0, "queued"),
        )) {
            val notice = deletionNoticeText(appStore, failed, erasure)
            assertEquals("$appStore/$failed/$erasure", notice, PlainLines.local(context, notice))
        }
    }

    @Test
    fun `a line this app doesn't know shows as it is`() {
        assertEquals("Something only the server says", PlainLines.local(context, "Something only the server says"))
    }
}
