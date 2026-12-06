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

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.UUID

/**
 * Files shared into the app from another app, kept until the page has them.
 *
 * Android only lends a shared file: the right to read it lasts as long as the
 * share. So MainActivity copies each one here as it arrives, under a batch id,
 * and opens `/new#shared=<id>` (WebAppActivity.newNoteUrl). The page reads
 * the files through [WebAppSaveChannel] (`shared-list`, `shared-part`,
 * `shared-done`; the page's lib/shellShared.ts), seals and uploads them into a
 * new note as it does a pick, and the batch is deleted. A batch no page
 * claimed is deleted after [MAX_AGE_MS].
 *
 * A file it does not keep is still listed, with why (`too-large`,
 * `too-many`, `unreadable`), so the note can say so rather than drop it
 * silently. In filesDir/shared-in, which the FileProvider does not expose.
 * Plain file work with no Android types, so its rules have their own tests.
 */
internal class SharedInStore(
    private val dir: File,
    private val maxFileBytes: Long = MAX_FILE_BYTES,
    private val maxTotalBytes: Long = MAX_TOTAL_BYTES,
    private val maxFiles: Int = MAX_FILES,
) {

    /** One shared file: its name and type as the sharing app gave them. */
    class Source(val name: String?, val type: String?, val open: () -> InputStream?)

    data class Entry(val name: String, val type: String, val size: Long, val skipped: String? = null)

    /** Copy what was shared; the batch id, or null when nothing was shared or kept. */
    fun keep(sources: List<Source>, nowMs: Long = System.currentTimeMillis()): String? {
        if (sources.isEmpty()) return null
        clearStale(nowMs)
        val batch = UUID.randomUUID().toString()
        val home = File(dir, batch)
        if (!home.mkdirs()) return null
        val entries = mutableListOf<Entry>()
        var total = 0L
        for ((n, source) in sources.withIndex()) {
            val name = cleanName(source.name, n)
            val type = source.type?.takeIf { TYPE.matches(it) } ?: "application/octet-stream"
            if (n >= maxFiles) {
                entries += Entry(name, type, 0, "too-many")
                continue
            }
            // A file is stored under its place in the list, never under a name
            // the sharing app chose.
            val out = File(home, entries.size.toString())
            val room = maxTotalBytes - total
            val size = runCatching { copyCapped(source.open, out, minOf(maxFileBytes, room)) }.getOrNull()
            when {
                size == null -> {
                    out.delete()
                    entries += Entry(name, type, 0, "unreadable")
                }
                size < 0 -> {
                    out.delete()
                    // Over the upload limit, or past what one share may hold.
                    entries += Entry(name, type, 0, if (room < maxFileBytes) "too-many" else "too-large")
                }
                else -> {
                    total += size
                    entries += Entry(name, type, size)
                }
            }
        }
        val manifest = JSONArray()
        for (e in entries) {
            manifest.put(JSONObject().put("name", e.name).put("type", e.type).put("size", e.size)
                .apply { if (e.skipped != null) put("skipped", e.skipped) })
        }
        if (!runCatching { File(home, MANIFEST).writeText(manifest.toString()) }.isSuccess) {
            home.deleteRecursively()
            return null
        }
        return batch
    }

    /** What a batch holds, or null when there is no such batch. */
    fun list(batch: String): List<Entry>? {
        val home = homeOf(batch) ?: return null
        val text = runCatching { File(home, MANIFEST).readText() }.getOrNull() ?: return null
        val arr = runCatching { JSONArray(text) }.getOrNull() ?: return null
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Entry(o.optString("name"), o.optString("type"), o.optLong("size"), o.optString("skipped").ifEmpty { null })
        }
    }

    /** Part [index] of file [file] ([PART_BYTES] at a time), or null when there is no such part. */
    fun part(batch: String, file: Int, index: Int): ByteArray? {
        val entry = list(batch)?.getOrNull(file) ?: return null
        if (entry.skipped != null || index < 0) return null
        val parts = maxOf(1L, (entry.size + PART_BYTES - 1) / PART_BYTES)
        if (index >= parts) return null
        val f = File(homeOf(batch), file.toString())
        if (f.length() != entry.size) return null
        val start = index.toLong() * PART_BYTES
        val length = minOf(PART_BYTES.toLong(), entry.size - start).toInt()
        return runCatching {
            RandomAccessFile(f, "r").use { r ->
                ByteArray(length).also { buf ->
                    r.seek(start)
                    r.readFully(buf)
                }
            }
        }.getOrNull()
    }

    /** The page has the files: the copy goes. */
    fun done(batch: String) {
        homeOf(batch)?.deleteRecursively()
    }

    /** Batches no page claimed, older than [MAX_AGE_MS]. */
    fun clearStale(nowMs: Long = System.currentTimeMillis()) {
        dir.listFiles()?.forEach { if (nowMs - it.lastModified() > MAX_AGE_MS) it.deleteRecursively() }
    }

    /** The batch's folder, for an id as [keep] makes them only. */
    private fun homeOf(batch: String): File? =
        if (BATCH.matches(batch)) File(dir, batch).takeIf { it.isDirectory } else null

    /**
     * Copy at most [cap] bytes; the count copied, -1 when the file is bigger
     * than [cap] (nothing kept), or an exception when it cannot be read.
     */
    private fun copyCapped(open: () -> InputStream?, out: File, cap: Long): Long {
        val input = open() ?: error("no stream")
        input.use { src ->
            out.outputStream().use { dst ->
                val buf = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val n = src.read(buf)
                    if (n < 0) return total
                    total += n
                    if (total > cap) return -1
                    dst.write(buf, 0, n)
                }
            }
        }
    }

    companion object {
        /** One part of a file the page reads, as the page asks for them (SHARED_PART_BYTES). */
        const val PART_BYTES = 2 * 1024 * 1024
        /** As the page's upload limit (MAX_FILE_SIZE). */
        const val MAX_FILE_BYTES = 100L * 1024 * 1024
        const val MAX_TOTAL_BYTES = 512L * 1024 * 1024
        const val MAX_FILES = 20
        /** A share is read within seconds; one the page never asked for goes after this. */
        const val MAX_AGE_MS = 6L * 60 * 60 * 1000
        private const val MANIFEST = "manifest.json"
        private val BATCH = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
        private val TYPE = Regex("^[a-zA-Z0-9.+-]+/[a-zA-Z0-9.+*-]+$")

        /** The sharing app's name for a file: no folders, not too long. */
        internal fun cleanName(raw: String?, n: Int): String =
            raw?.substringAfterLast('/')?.substringAfterLast('\\')?.trim()?.take(200)?.ifBlank { null }
                ?: "file ${n + 1}"
    }
}
