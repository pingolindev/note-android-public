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

package com.pingolin.note.ui

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Which files a share brings in (MainActivity.sharedUrisOf): one, several, or
 * ones only in the ClipData; content:// only, and never this app's own.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class ShareIntentFilesTest {

    private val own = "com.pingolindev.note.dev"
    private val photo = Uri.parse("content://media/external/images/media/1")
    private val pdf = Uri.parse("content://com.other.app.provider/files/2")

    @Test
    fun `one file, several files, and files only in the ClipData`() {
        val one = Intent(Intent.ACTION_SEND).setType("image/jpeg").putExtra(Intent.EXTRA_STREAM, photo)
        assertEquals(listOf(photo), MainActivity.sharedUrisOf(one, own))
        val several = Intent(Intent.ACTION_SEND_MULTIPLE).setType("*/*")
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(photo, pdf, photo))
        assertEquals(listOf(photo, pdf), MainActivity.sharedUrisOf(several, own))
        val clipOnly = Intent(Intent.ACTION_SEND).setType("application/pdf").apply { clipData = ClipData.newRawUri("", pdf) }
        assertEquals(listOf(pdf), MainActivity.sharedUrisOf(clipOnly, own))
    }

    @Test
    fun `text alone, or another action, brings no files`() {
        val text = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "milk")
        assertTrue(MainActivity.sharedUrisOf(text, own).isEmpty())
        assertTrue(MainActivity.sharedUrisOf(Intent(Intent.ACTION_VIEW, photo), own).isEmpty())
        assertTrue(MainActivity.sharedUrisOf(null, own).isEmpty())
    }

    @Test
    fun `never a file path, and never this app's own provider`() {
        val mine = listOf(
            Uri.fromFile(File("/data/data/$own/shared_prefs/note_session.xml")),
            Uri.parse("content://$own.fileprovider/cache/camera/IMG_1.jpg"),
            Uri.parse("content://$own.androidx-startup/x"),
        )
        for (u in mine) {
            val i = Intent(Intent.ACTION_SEND).setType("image/jpeg").putExtra(Intent.EXTRA_STREAM, u)
            assertTrue(u.toString(), MainActivity.sharedUrisOf(i, own).isEmpty())
        }
        val mixed = Intent(Intent.ACTION_SEND_MULTIPLE).setType("image/*")
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(mine + photo))
        assertEquals(listOf(photo), MainActivity.sharedUrisOf(mixed, own))
    }
}
