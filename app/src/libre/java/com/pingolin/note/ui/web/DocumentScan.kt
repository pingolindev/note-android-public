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

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.net.Uri

/**
 * The libre build has no document scanner: Google's needs Google Play
 * services. The page is not told it can scan, so it offers no Scan.
 */
object DocumentScan {
    @Suppress("UNUSED_PARAMETER")
    fun isAvailable(context: Context): Boolean = false

    @Suppress("UNUSED_PARAMETER")
    fun start(activity: Activity, onReady: (IntentSender) -> Unit, onFail: (Exception) -> Unit) =
        onFail(UnsupportedOperationException("no document scanner in this build"))

    @Suppress("UNUSED_PARAMETER")
    fun pagesOf(data: Intent?): List<Uri> = emptyList()
}
