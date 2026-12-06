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

import kotlinx.coroutines.CompletableDeferred
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What a scan gave: a PDF kept like a shared file (its batch), or nothing. */
internal sealed class ScanResult {
    data class Scanned(val batch: String) : ScanResult()
    object Cancelled : ScanResult()
    object Failed : ScanResult()
}

/**
 * The page's scan requests (WebAppSaveChannel, op "scan"), handed to the
 * WebAppActivity in front, which opens the scanner (DocumentScan).
 *
 * The channel lives with the retained WebView and can outlive any activity,
 * so it never holds one: the activity in front registers a [starter], and the
 * answer is kept here. An activity made again while the scanner was open (the
 * scanner's result goes to the new one) still finishes the same scan.
 */
internal object DocumentScanBroker {
    /** Opens the scanner in the activity in front; false when none can. */
    @Volatile var starter: (() -> Boolean)? = null

    private val lock = Any()
    private var pending: CompletableDeferred<ScanResult>? = null

    /** One scan at a time; its result, once the person is done. */
    suspend fun scan(): ScanResult {
        val waiting = synchronized(lock) {
            if (pending != null) return ScanResult.Failed
            CompletableDeferred<ScanResult>().also { pending = it }
        }
        if (starter?.invoke() != true) finish(ScanResult.Failed)
        return waiting.await()
    }

    /** The scanner's answer; nothing when no scan is waiting. */
    fun finish(result: ScanResult) {
        val waiting = synchronized(lock) { pending.also { pending = null } }
        waiting?.complete(result)
    }

    /** "Scan 2026-11-27 10.05.pdf" */
    fun fileName(at: Date): String =
        "Scan ${SimpleDateFormat("yyyy-MM-dd HH.mm", Locale.US).format(at)}.pdf"
}
