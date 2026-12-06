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
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException

/**
 * Files shared into the app, kept until the page has them (SharedInStore;
 * MainActivity keeps them, WebAppSaveChannel hands them to the page's
 * lib/shellShared.ts).
 */
class SharedInStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun dir() = File(tmp.root, "shared-in")
    private fun bytesOf(n: Int, seed: Int = 3) = ByteArray(n) { ((it * 7 + seed) and 0xff).toByte() }
    private fun src(name: String?, type: String?, bytes: ByteArray) =
        SharedInStore.Source(name, type) { ByteArrayInputStream(bytes) }

    @Test
    fun `what was shared is kept, listed, and read back in parts byte for byte`() {
        val store = SharedInStore(dir())
        val video = bytesOf(2 * SharedInStore.PART_BYTES + 12345)
        val photo = bytesOf(1000, 9)
        val batch = store.keep(listOf(src("clip.mp4", "video/mp4", video), src("photo.jpg", "image/jpeg", photo)))
        assertNotNull(batch)
        assertTrue(Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$").matches(batch!!))
        val list = store.list(batch)!!
        assertEquals(listOf("clip.mp4", "photo.jpg"), list.map { it.name })
        assertEquals(listOf("video/mp4", "image/jpeg"), list.map { it.type })
        assertEquals(listOf(video.size.toLong(), 1000L), list.map { it.size })
        val back = (0 until 3).map { store.part(batch, 0, it)!! }.reduce { a, b -> a + b }
        assertArrayEquals(video, back)
        assertNull("no part past the end", store.part(batch, 0, 3))
        assertNull(store.part(batch, 0, -1))
        assertArrayEquals(photo, store.part(batch, 1, 0))
        assertNull("no such file", store.part(batch, 2, 0))
    }

    @Test
    fun `an empty file is one empty part`() {
        val store = SharedInStore(dir())
        val batch = store.keep(listOf(src("empty.txt", "text/plain", ByteArray(0))))!!
        assertEquals(0, store.part(batch, 0, 0)!!.size)
        assertNull(store.part(batch, 0, 1))
    }

    @Test
    fun `a file it cannot keep is still listed, with why`() {
        val store = SharedInStore(dir(), maxFileBytes = 100, maxTotalBytes = 250, maxFiles = 6)
        val batch = store.keep(listOf(
            src("big.mov", "video/quicktime", bytesOf(101)),
            src("a.jpg", "image/jpeg", bytesOf(100)),
            SharedInStore.Source("gone.pdf", "application/pdf") { throw IOException("revoked") },
            src("b.jpg", "image/jpeg", bytesOf(100)),
            src("c.jpg", "image/jpeg", bytesOf(60)),
            src("d.jpg", "image/jpeg", bytesOf(10, 5)),
            src("e.jpg", "image/jpeg", bytesOf(10)),
        ))!!
        val list = store.list(batch)!!
        assertEquals(
            listOf("too-large", null, "unreadable", null, "too-many", null, "too-many"),
            list.map { it.skipped },
        )
        assertEquals(listOf("big.mov", "a.jpg", "gone.pdf", "b.jpg", "c.jpg", "d.jpg", "e.jpg"), list.map { it.name })
        assertNull("nothing to read of a file not kept", store.part(batch, 0, 0))
        assertArrayEquals(bytesOf(100), store.part(batch, 1, 0))
        assertArrayEquals(bytesOf(10, 5), store.part(batch, 5, 0))
        // Only what was kept is on disk, besides the list.
        assertEquals(setOf("1", "3", "5", "manifest.json"), File(dir(), batch).list()!!.toSet())
    }

    @Test
    fun `an id the store did not make reaches nothing`() {
        val store = SharedInStore(dir())
        val batch = store.keep(listOf(src("a", "x/y", bytesOf(10))))!!
        File(tmp.root, "secret").writeText("private")
        for (bad in listOf("../secret", "..", "", batch.uppercase(), "$batch/..", "$batch/0")) {
            assertNull(bad, store.list(bad))
            assertNull(bad, store.part(bad, 0, 0))
            store.done(bad)
        }
        assertTrue(File(tmp.root, "secret").exists())
        assertNotNull(store.list(batch))
    }

    @Test
    fun `once the page has the files, the copy goes`() {
        val store = SharedInStore(dir())
        val batch = store.keep(listOf(src("a", "x/y", bytesOf(10))))!!
        store.done(batch)
        assertNull(store.list(batch))
        assertFalse(File(dir(), batch).exists())
    }

    @Test
    fun `a batch no page claimed goes after the limit, a fresh one stays`() {
        val store = SharedInStore(dir())
        val old = store.keep(listOf(src("a", "x/y", bytesOf(10))))!!
        val now = System.currentTimeMillis()
        File(dir(), old).setLastModified(now - SharedInStore.MAX_AGE_MS - 60_000)
        val fresh = store.keep(listOf(src("b", "x/y", bytesOf(10))))!!
        assertNull(store.list(old))
        assertNotNull(store.list(fresh))
    }

    @Test
    fun `names lose their folders, and a type that is not one is a generic file`() {
        assertEquals("b.jpg", SharedInStore.cleanName("../../a/b.jpg", 0))
        assertEquals("c.pdf", SharedInStore.cleanName("x\\c.pdf", 0))
        assertEquals("file 3", SharedInStore.cleanName(null, 2))
        assertEquals("file 1", SharedInStore.cleanName("   ", 0))
        assertEquals(200, SharedInStore.cleanName("a".repeat(300), 0).length)
        val store = SharedInStore(dir())
        val batch = store.keep(listOf(src("a", "not a type", bytesOf(1)), src("b", null, bytesOf(1))))!!
        assertEquals(listOf("application/octet-stream", "application/octet-stream"), store.list(batch)!!.map { it.type })
    }

    @Test
    fun `nothing shared is no batch`() {
        assertNull(SharedInStore(dir()).keep(emptyList()))
    }
}
