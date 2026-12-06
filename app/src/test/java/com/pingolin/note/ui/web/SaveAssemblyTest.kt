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

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * A file the page hands over in parts, put together before it goes to
 * Downloads (SaveAssembly, WebAppSaveChannel; the page's lib/shellSave.ts).
 */
class SaveAssemblyTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun dir() = File(tmp.root, "shell-save")
    private fun leftovers() = dir().listFiles()?.size ?: 0

    @Test
    fun `begin, the parts in order, then end give back the file as it was`() {
        val a = SaveAssembly(dir())
        assertTrue(a.begin("s1", "video.mp4", "video/mp4", 7, 3))
        assertTrue(a.part("s1", 0, byteArrayOf(1, 2, 3)))
        assertTrue(a.part("s1", 1, byteArrayOf(4, 5)))
        assertTrue(a.part("s1", 2, byteArrayOf(6, 7)))
        val done = a.end("s1")
        assertNotNull(done)
        assertEquals("video.mp4", done!!.filename)
        assertEquals("video/mp4", done.mimeType)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 6, 7), done.file.readBytes())
        // The file is named here, not by the page.
        assertTrue(done.file.name.endsWith(".part"))
        assertFalse(done.file.name.contains("video"))
    }

    @Test
    fun `an empty file is one empty part`() {
        val a = SaveAssembly(dir())
        assertTrue(a.begin("e", "empty.txt", "text/plain", 0, 1))
        assertTrue(a.part("e", 0, ByteArray(0)))
        assertEquals(0L, a.end("e")!!.file.length())
    }

    @Test
    fun `a part out of order drops the file`() {
        val a = SaveAssembly(dir())
        assertTrue(a.begin("s", "f", "x/y", 4, 2))
        assertFalse(a.part("s", 1, byteArrayOf(1, 2)))
        assertEquals(0, leftovers())
        assertFalse("nothing left to add to", a.part("s", 0, byteArrayOf(1, 2)))
        assertNull(a.end("s"))
    }

    @Test
    fun `a part again, more bytes than said, or more parts than said drop the file`() {
        SaveAssembly(dir()).let { a ->
            assertTrue(a.begin("s", "f", "x/y", 4, 2))
            assertTrue(a.part("s", 0, byteArrayOf(1, 2)))
            assertFalse(a.part("s", 0, byteArrayOf(1, 2)))
        }
        SaveAssembly(dir()).let { a ->
            assertTrue(a.begin("s", "f", "x/y", 3, 2))
            assertTrue(a.part("s", 0, byteArrayOf(1, 2)))
            assertFalse(a.part("s", 1, byteArrayOf(3, 4)))
        }
        SaveAssembly(dir()).let { a ->
            assertTrue(a.begin("s", "f", "x/y", 4, 1))
            assertTrue(a.part("s", 0, byteArrayOf(1, 2)))
            assertFalse(a.part("s", 1, byteArrayOf(3, 4)))
        }
        assertEquals(0, leftovers())
    }

    @Test
    fun `end before every byte is there gives nothing, and keeps nothing`() {
        val a = SaveAssembly(dir())
        assertTrue(a.begin("s", "f", "x/y", 4, 2))
        assertTrue(a.part("s", 0, byteArrayOf(1, 2)))
        assertNull(a.end("s"))
        assertEquals(0, leftovers())
    }

    @Test
    fun `another save's parts are not taken, and drop this one`() {
        val a = SaveAssembly(dir())
        assertTrue(a.begin("mine", "f", "x/y", 2, 1))
        assertFalse(a.part("theirs", 0, byteArrayOf(1, 2)))
        assertNull(a.end("mine"))
    }

    @Test
    fun `a new begin drops the file still open`() {
        val a = SaveAssembly(dir())
        assertTrue(a.begin("old", "f", "x/y", 4, 2))
        assertTrue(a.part("old", 0, byteArrayOf(1, 2)))
        assertTrue(a.begin("new", "g", "x/y", 1, 1))
        assertEquals(1, leftovers())
        assertFalse(a.part("old", 1, byteArrayOf(3, 4)))
    }

    @Test
    fun `abort drops its own file only`() {
        val a = SaveAssembly(dir())
        assertTrue(a.begin("s", "f", "x/y", 2, 1))
        a.abort("other")
        assertEquals(1, leftovers())
        a.abort("s")
        assertEquals(0, leftovers())
        assertNull(a.end("s"))
    }

    @Test
    fun `begin refuses what cannot be right`() {
        val a = SaveAssembly(dir())
        assertFalse("no id", a.begin("", "f", "x/y", 1, 1))
        assertFalse("negative size", a.begin("s", "f", "x/y", -1, 1))
        assertFalse("over the limit", a.begin("s", "f", "x/y", SaveAssembly.MAX_BYTES + 1, 300))
        assertFalse("no parts", a.begin("s", "f", "x/y", 10, 0))
        assertFalse("too many parts", a.begin("s", "f", "x/y", SaveAssembly.MAX_BYTES, SaveAssembly.MAX_PARTS + 1))
        assertFalse("more parts than bytes", a.begin("s", "f", "x/y", 2, 3))
        assertEquals(0, leftovers())
    }

    @Test
    fun `files left by a save the app did not finish are cleared`() {
        dir().mkdirs()
        File(dir(), "old.part").writeBytes(byteArrayOf(1))
        SaveAssembly(dir()).clearLeftovers()
        assertEquals(0, leftovers())
    }
}
