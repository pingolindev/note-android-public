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

import android.app.DownloadManager
import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.util.Log
import android.webkit.WebView
import android.widget.Toast
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.OutputStream

/**
 * The shell side of the page's `shellSave()`: an origin-scoped
 * WebMessageListener named `pingolinSave` that writes a file the web app
 * hands over into the device's Downloads.
 *
 * Exists because the WebView's other exits are all dead ends for a `blob:`
 * URL: `<a download>` is inert (no download UI) and DownloadManager cannot
 * fetch the scheme. Without it, attachment Download and the backup export
 * would silently do nothing in the app. The page decrypts the file and posts
 * it here, in one of two ways (lib/shellSave.ts in the page):
 *
 * - In parts (`begin`, `part` after `part`, `end`, each answered through the
 *   listener's reply proxy before the page sends the next): [SaveAssembly]
 *   puts the file together in the cache, and `end` writes it into Downloads
 *   and answers whether that worked. One part is on the bridge at a time, so a
 *   100 MB video never crosses as one 133 MB string. The page takes this way
 *   when the shell marker sets `window.__pingolinSaveParts`.
 * - One message, `{filename, mimeType, dataBase64}`, unanswered: the page's
 *   way before parts, kept for it, and capped there at 18 MB.
 *
 * The same channel hands the page the files shared into the app
 * (`shared-list`, `shared-part`, `shared-done`), which MainActivity kept in
 * [SharedInStore]; the marker's `window.__pingolinSharedIn` says so.
 *
 * Messages are handled one at a time, in the order the page posted them.
 *
 * Captures the application context only, deliberately. The listener is
 * registered per-WebView (a once-per-WebView latch, exactly like the
 * document-start scripts) and the WebView outlives every Activity; a
 * listener holding an Activity would be the same leak the retained-client
 * rules exist to prevent, with a dead-Activity Toast crash on top.
 *
 * `addWebMessageListener`'s origin allowlist is the security boundary: only
 * documents on our origin get the injected object, so the account portal and
 * any external page the WebView ever shows cannot reach this. And only the
 * main frame's message is taken ([accepts], as KeptWebTrustChannel takes
 * its): the allowlist injects the object into every frame of our origin, a
 * frame of it inside another page included. The payload is
 * data the page could already read (its own decrypted attachment), so the
 * channel adds no new exposure; the filename is still sanitised because it
 * becomes a real filesystem/MediaStore name on our side of the boundary.
 */
class WebAppSaveChannel(context: Context) {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val assembly = SaveAssembly(File(appContext.cacheDir, "shell-save"))
    private val sharedIn = SharedInStore(File(appContext.filesDir, "shared-in"))
    private val inbox = Channel<Pair<String, JavaScriptReplyProxy>>(Channel.UNLIMITED)

    /** @return true when the listener is registered; the caller latches on that. */
    fun register(web: WebView, origin: String): Boolean {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            Log.w(TAG, "WebMessageListener unsupported; in-app save stays disabled")
            return false
        }
        // The one consumer: messages are handled in the order they came.
        scope.launch {
            assembly.clearLeftovers()
            for ((payload, reply) in inbox) {
                try {
                    handle(payload, reply)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Log.w(TAG, "save message failed", e)
                }
            }
        }
        WebViewCompat.addWebMessageListener(web, "pingolinSave", setOf(origin)) {
                _, message, sourceOrigin, isMainFrame, replyProxy ->
            if (!accepts("${sourceOrigin.scheme}://${sourceOrigin.authority}", isMainFrame, origin)) {
                Log.w(TAG, "message refused: not the note origin's main frame")
                return@addWebMessageListener
            }
            val payload = message.data ?: return@addWebMessageListener
            // Entry log at WARN (R8 strips i/d): "did the page's postMessage
            // actually cross the bridge" is the question every dead-save
            // debug session starts with. Not for every part of a file in
            // parts: its begin and end say it.
            if (!payload.startsWith(PART_PREFIX)) Log.w(TAG, "message received: ${payload.length} chars")
            inbox.trySend(payload to replyProxy)
        }
        // WARN, not INFO: R8 strips Log.i in release, and this line is the
        // only shell-side proof the listener exists when diagnosing a dead
        // Download (the page's fallback is deliberately silent).
        Log.w(TAG, "save channel registered for $origin")
        return true
    }

    private suspend fun handle(payload: String, reply: JavaScriptReplyProxy) {
        val obj = runCatching { JSONObject(payload) }.getOrNull()
        if (obj == null) {
            Log.w(TAG, "message refused: not JSON")
            return
        }
        val op = obj.optString("op")
        if (op.isEmpty()) {
            // One message, unanswered: nothing tells the page, so say it here.
            runCatching { saveWhole(obj) }.onFailure {
                Log.w(TAG, "shell save failed", it)
                toast(appContext.getString(com.pingolin.note.R.string.save_failed))
            }
            return
        }
        val id = obj.optString("id")
        when (op) {
            "begin" -> {
                val size = obj.optLong("size", -1)
                val parts = obj.optInt("parts", 0)
                val mime = obj.optString("mimeType").ifBlank { "application/octet-stream" }
                val ok = assembly.begin(id, safeName(obj.optString("filename")), mime, size, parts)
                Log.w(TAG, "save in parts: $size B in $parts parts, ${if (ok) "taken" else "refused"}")
                answer(reply, id, op, null, ok)
            }
            "part" -> {
                val index = obj.optInt("index", -1)
                val bytes = runCatching { Base64.decode(obj.optString("dataBase64"), Base64.DEFAULT) }.getOrNull()
                val ok = bytes != null && assembly.part(id, index, bytes)
                if (!ok) Log.w(TAG, "save in parts: part $index refused")
                answer(reply, id, op, index, ok)
            }
            "end" -> {
                val done = assembly.end(id)
                val ok = done != null && runCatching {
                    done.file.inputStream().use { input ->
                        writeToDownloads(done.filename, done.mimeType, done.size) { input.copyTo(it) }
                    }
                }.onFailure { Log.w(TAG, "shell save failed", it) }.isSuccess
                done?.file?.delete()
                // The page says a failure in the note; the shell says the save.
                if (ok && done != null) {
                    Log.w(TAG, "saved ${done.filename} (${done.size} B) to Downloads")
                    toast(appContext.getString(com.pingolin.note.R.string.save_done, done.filename))
                } else {
                    Log.w(TAG, "save in parts: not saved")
                }
                answer(reply, id, op, null, ok)
            }
            "abort" -> assembly.abort(id)
            // Files shared into the app, read by the page (lib/shellShared.ts).
            "shared-list" -> {
                val entries = sharedIn.list(id)
                Log.w(TAG, "shared files: ${entries?.size ?: "no such batch"}")
                answer(reply, id, op, null, entries != null) { m ->
                    val files = JSONArray()
                    entries?.forEach { e ->
                        files.put(JSONObject().put("name", e.name).put("type", e.type).put("size", e.size)
                            .apply { if (e.skipped != null) put("skipped", e.skipped) })
                    }
                    m.put("files", files)
                }
            }
            "shared-part" -> {
                val file = obj.optInt("file", -1)
                val index = obj.optInt("index", -1)
                val bytes = sharedIn.part(id, file, index)
                answer(reply, id, op, index, bytes != null) { m ->
                    m.put("file", file)
                    if (bytes != null) m.put("dataBase64", Base64.encodeToString(bytes, Base64.NO_WRAP))
                }
            }
            "shared-done" -> {
                sharedIn.done(id)
                Log.w(TAG, "shared files: handed to the page")
                answer(reply, id, op, null, true)
            }
            // A document scan (DocumentScanBroker), answered with the PDF's
            // batch, read like a share. Not on the one consumer: the person
            // may scan for minutes, and a save meanwhile must not wait.
            "scan" -> scope.launch {
                val result = DocumentScanBroker.scan()
                Log.w(TAG, "scan: ${result::class.simpleName}")
                answer(reply, id, op, null, result is ScanResult.Scanned) { m ->
                    when (result) {
                        is ScanResult.Scanned -> m.put("shared", result.batch)
                        ScanResult.Cancelled -> m.put("cancelled", true)
                        ScanResult.Failed -> Unit
                    }
                }
            }
            else -> Log.w(TAG, "message refused: unknown step")
        }
    }

    /** The answer to one request, on the page's `pingolinSave.onmessage`. */
    private suspend fun answer(
        reply: JavaScriptReplyProxy,
        id: String,
        op: String,
        index: Int?,
        ok: Boolean,
        more: (JSONObject) -> Unit = {},
    ) {
        val message = JSONObject().put("id", id).put("op", op).put("ok", ok)
        if (index != null) message.put("index", index)
        more(message)
        withContext(Dispatchers.Main) {
            // A page that has gone since asked: nobody to answer.
            runCatching { reply.postMessage(message.toString()) }
        }
    }

    private suspend fun saveWhole(obj: JSONObject) {
        val filename = safeName(obj.optString("filename"))
        val mime = obj.optString("mimeType").ifBlank { "application/octet-stream" }
        val bytes = Base64.decode(obj.getString("dataBase64"), Base64.DEFAULT)
        writeToDownloads(filename, mime, bytes.size.toLong()) { it.write(bytes) }
        Log.w(TAG, "saved $filename (${bytes.size} B) to Downloads")
        toast(appContext.getString(com.pingolin.note.R.string.save_done, filename))
    }

    /** Write a file into Downloads; [write] fills it. Throws when it could not. */
    private fun writeToDownloads(filename: String, mime: String, size: Long, write: (OutputStream) -> Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, filename)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val resolver = appContext.contentResolver
            val uri = resolver.insert(
                MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                values,
            ) ?: error("MediaStore refused the insert")
            try {
                resolver.openOutputStream(uri)?.use(write)
                    ?: error("no output stream for $uri")
            } catch (e: Throwable) {
                // A half-written file must not stay in Downloads.
                runCatching { resolver.delete(uri, null, null) }
                throw e
            }
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } else {
            // API 26-28: MediaStore.Downloads does not exist yet. Write into
            // the app's external files and hand the entry to DownloadManager
            // so it appears in the system Downloads UI.
            val dir = appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                ?: error("no external files dir")
            val out = File(dir, filename)
            out.outputStream().use(write)
            @Suppress("DEPRECATION")
            (appContext.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager)
                .addCompletedDownload(
                    filename, filename, true, mime, out.absolutePath, size, true,
                )
        }
    }

    private suspend fun toast(text: String) = withContext(Dispatchers.Main) {
        Toast.makeText(appContext, text, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val TAG = "WebAppSaveChannel"

        /** How the page's JSON for a part starts (lib/shellChannel.ts writes `op` first). */
        private const val PART_PREFIX = "{\"op\":\"part\""

        /**
         * The page names the file; WE put that name on the filesystem. Strip
         * separators and traversal so a hostile-looking name cannot escape
         * Downloads, and cap the length MediaStore would reject anyway.
         */
        internal fun safeName(raw: String): String = raw.ifBlank { "download" }
            // Colon included: the emulated-FAT volume rejects it, so a name
            // like "image:297" (a documentsui id that ended up as a filename)
            // makes the MediaStore insert throw.
            .replace(Regex("[/\\\\: ]"), "_")
            .removePrefix(".")
            .take(120)
            .ifBlank { "download" }

        /** Whether a message to save from [sourceOrigin] is taken: only the [origin]'s (the note
         *  origin's) main frame, as the trust channel takes its. */
        internal fun accepts(sourceOrigin: String, isMainFrame: Boolean, origin: String): Boolean =
            isMainFrame && sourceOrigin == origin
    }
}
