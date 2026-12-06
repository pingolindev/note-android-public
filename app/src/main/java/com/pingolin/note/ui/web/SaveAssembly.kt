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

import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/**
 * A file the page hands over in parts (`begin`, `part` after `part`, `end`;
 * the page's lib/shellSave.ts), put together in the app's cache before
 * [WebAppSaveChannel] moves it into Downloads.
 *
 * One file at a time: a new `begin` drops the one still open, as does any
 * step out of order. The parts go into a file named here, never by the page.
 * Plain file work with no Android types, so its rules have their own tests.
 * All calls come from the channel's one consumer, in the order the page
 * posted them.
 */
internal class SaveAssembly(private val dir: File) {

    /** A file being put together, or finished by [end]. */
    class Open internal constructor(
        val id: String,
        val filename: String,
        val mimeType: String,
        val size: Long,
        val parts: Int,
        val file: File,
    ) {
        internal var next = 0
        internal var written = 0L
    }

    private var open: Open? = null

    /** Files left by a save the app did not live to finish. */
    fun clearLeftovers() {
        dir.listFiles()?.forEach { it.delete() }
    }

    fun begin(id: String, filename: String, mimeType: String, size: Long, parts: Int): Boolean {
        drop()
        if (id.isBlank() || size !in 0..MAX_BYTES || parts !in 1..MAX_PARTS) return false
        // Each part carries something, except the one part of an empty file.
        if (parts > maxOf(1L, size)) return false
        if (!dir.isDirectory && !dir.mkdirs()) return false
        val file = File(dir, "${UUID.randomUUID()}.part")
        if (!file.createNewFile()) return false
        open = Open(id, filename, mimeType, size, parts, file)
        return true
    }

    /** False drops the file: a part out of order, too many bytes, a write that failed. */
    fun part(id: String, index: Int, bytes: ByteArray): Boolean {
        val o = open ?: return false
        if (o.id != id || index != o.next || index >= o.parts || o.written + bytes.size > o.size) {
            drop()
            return false
        }
        val wrote = runCatching { FileOutputStream(o.file, true).use { it.write(bytes) } }.isSuccess
        if (!wrote) {
            drop()
            return false
        }
        o.next++
        o.written += bytes.size
        return true
    }

    /**
     * The finished file, every part in and every byte there, or null (and
     * nothing kept). The caller deletes [Open.file] once it has moved it.
     */
    fun end(id: String): Open? {
        val o = open ?: return null
        open = null
        if (o.id != id || o.next != o.parts || o.written != o.size || o.file.length() != o.size) {
            o.file.delete()
            return null
        }
        return o
    }

    fun abort(id: String) {
        if (open?.id == id) drop()
    }

    private fun drop() {
        open?.file?.delete()
        open = null
    }

    companion object {
        /** As the page's SHELL_SAVE_PARTS_MAX_BYTES. */
        const val MAX_BYTES = 512L * 1024 * 1024

        /** 512 MB in the page's 2 MB parts is 256; room for smaller parts. */
        const val MAX_PARTS = 4096
    }
}
