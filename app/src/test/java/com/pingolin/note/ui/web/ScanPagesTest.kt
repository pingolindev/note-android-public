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

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * A scanned page shrunk for its PDF, with real image decoding (native
 * graphics). The first version read every page as "did not read"
 * (a bounds-only decode returns null by design); only the A50 showed it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScanPagesTest {
    @get:Rule val tmp = TemporaryFolder()

    private val resolver get() = ApplicationProvider.getApplicationContext<android.app.Application>().contentResolver

    private fun jpegFile(w: Int, h: Int): Uri {
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(30, 64, 255)) }
        val file = tmp.newFile("page-${w}x$h.jpg")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        return Uri.fromFile(file)
    }

    @Test
    fun aBigPageIsShrunkToItsLongSideAsAJpeg() {
        val page = ScanPages.shrink(resolver, jpegFile(3000, 4000))
        assertNotNull(page)
        assertEquals(1650, page!!.width)
        assertEquals(2200, page.height)
        val back = BitmapFactory.decodeByteArray(page.jpeg, 0, page.jpeg.size)
        assertEquals(1650, back.width)
        assertEquals(2200, back.height)
        // A JPEG: SOI first.
        assertTrue(page.jpeg[0] == 0xFF.toByte() && page.jpeg[1] == 0xD8.toByte())
    }

    @Test
    fun aSmallPageKeepsItsSize() {
        val page = ScanPages.shrink(resolver, jpegFile(800, 600))
        assertNotNull(page)
        assertEquals(800, page!!.width)
        assertEquals(600, page.height)
    }

    @Test
    fun whatIsNotAnImageIsNotAPage() {
        val file = File(tmp.root, "not-an-image.jpg").apply { writeText("words") }
        assertNull(ScanPages.shrink(resolver, Uri.fromFile(file)))
        assertNull(ScanPages.shrink(resolver, Uri.fromFile(File(tmp.root, "missing.jpg"))))
    }
}
