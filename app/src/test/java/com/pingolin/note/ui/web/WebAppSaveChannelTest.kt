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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The save channel takes the note origin's main frame only, as the trust channel does: the
 * allowlist injects `pingolinSave` into every frame of the note origin, a frame of it inside
 * another page included.
 */
class WebAppSaveChannelTest {

    private val note = "https://note.pingolindev.com"

    @Test
    fun `only the note origin's main frame is taken`() {
        assertTrue(WebAppSaveChannel.accepts(note, isMainFrame = true, origin = note))
        assertFalse("a subframe", WebAppSaveChannel.accepts(note, isMainFrame = false, origin = note))
        for (other in listOf("https://account.pingolindev.com", "http://note.pingolindev.com", "https://note.pingolindev.com:8443", "https://evil.example", "")) {
            assertFalse(other, WebAppSaveChannel.accepts(other, isMainFrame = true, origin = note))
        }
    }

    @Test
    fun `the listener checks the frame before it reads the payload (read from the source)`() {
        val source = File("src/main/java/com/pingolin/note/ui/web/WebAppSaveChannel.kt").readText()
        val params = source.indexOf("_, message, sourceOrigin, isMainFrame, replyProxy ->")
        val check = source.indexOf("if (!accepts(\"\${sourceOrigin.scheme}://\${sourceOrigin.authority}\", isMainFrame, origin)) {")
        val read = source.indexOf("val payload = message.data ?: return@addWebMessageListener")
        assertTrue(params in 0 until check)
        assertTrue(check < read)
    }

    @Test
    fun `the page's file name cannot leave Downloads`() {
        assertEquals("photo.jpg", WebAppSaveChannel.safeName("photo.jpg"))
        assertEquals("_.._.._etc_passwd", WebAppSaveChannel.safeName("/../../etc/passwd"))
        assertEquals("._x", WebAppSaveChannel.safeName("..\\x"))
        assertEquals("image_297", WebAppSaveChannel.safeName("image:297"))
        assertEquals("my_file.pdf", WebAppSaveChannel.safeName("my file.pdf"))
        assertEquals("hidden", WebAppSaveChannel.safeName(".hidden"))
        assertEquals("download", WebAppSaveChannel.safeName(""))
        assertEquals(120, WebAppSaveChannel.safeName("a".repeat(300)).length)
    }

    @Test
    fun `the shell says it takes parts (read from the source)`() {
        // The page sends a file in parts only to a shell that says so
        // (lib/shellSave.ts shellSaveTakesParts); without it, a file over
        // 18 MB cannot be saved from the app.
        val marker = File("src/main/java/com/pingolin/note/ui/web/WebAppActivity.kt").readText()
        assertTrue(marker.contains("\"window.__pingolinSaveParts = 1;\""))
        val channel = File("src/main/java/com/pingolin/note/ui/web/WebAppSaveChannel.kt").readText()
        for (step in listOf("\"begin\" ->", "\"part\" ->", "\"end\" ->", "\"abort\" ->")) {
            assertTrue(step, channel.contains(step))
        }
    }

    @Test
    fun `the shell hands the page the files shared into the app (read from the source)`() {
        // The page reads a share only from a shell that says it keeps them
        // (lib/shellShared.ts shellSharesIn), through these three requests.
        val marker = File("src/main/java/com/pingolin/note/ui/web/WebAppActivity.kt").readText()
        assertTrue(marker.contains("\"window.__pingolinSharedIn = 1;\""))
        val channel = File("src/main/java/com/pingolin/note/ui/web/WebAppSaveChannel.kt").readText()
        for (step in listOf("\"shared-list\" ->", "\"shared-part\" ->", "\"shared-done\" ->")) {
            assertTrue(step, channel.contains(step))
        }
        // Note is in the share sheet for files, one and several.
        val manifest = File("src/main/AndroidManifest.xml").readText()
        for (action in listOf("android.intent.action.SEND", "android.intent.action.SEND_MULTIPLE")) {
            val filter = manifest.split("<intent-filter>").first {
                it.contains("\"$action\"") && it.contains("image/*")
            }
            for (type in listOf("image/*", "video/*", "application/pdf")) assertTrue("$action $type", filter.contains("\"$type\""))
        }
        assertTrue(manifest.contains("<action android:name=\"android.media.action.IMAGE_CAPTURE\" />"))
    }
}
