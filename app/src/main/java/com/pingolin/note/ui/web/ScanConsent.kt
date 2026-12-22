/*
 * Copyright (c) 2026 Pingolin LLC
 *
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
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.pingolin.note.R

/**
 * Consent to Google's document scanner (ePrivacy Directive Art 5(3), UK PECR reg 6).
 *
 * Google's scanner (DocumentScan, the Google Play build) reads device identifiers for Google's own diagnostics and
 * analytics, which a scan doesn't need, so the app asks before the first scan:
 *
 * - "Allow" is remembered and the scanner opens, now and from then on.
 * - "Not now" opens nothing. It is remembered as not allowed, and the next scan asks again.
 * - Settings changes it either way: the page's "Google's scanner" row (WebAppDeviceState) asks the same question.
 * - Signing out forgets it (LocalDataWiper): the answer is one person's, so the next account on the phone is asked.
 *
 * The build without Google Play services has no scanner and never asks. A Child Account under 16 is not offered the
 * scanner or its row at all: the page decides that from /auth/me (ui lib/family `googleScannerBarred`).
 */
object ScanConsent {
    private const val PREFS = "scan_consent"
    private const val KEY_ALLOWED = "google_scanner_allowed"

    /** Whether the person allowed Google's scanner (never asked: no). */
    fun allowed(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ALLOWED, false)

    /** Record the answer. */
    fun set(context: Context, allowed: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ALLOWED, allowed).apply()
    }

    /** Forget the answer, as if never asked: the next scan asks again. */
    fun forget(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_ALLOWED).apply()
    }

    /**
     * Ask, and record the answer: [onAnswer] gets true for Allow and false for Not now. Dismissed without an answer
     * (back, a tap outside), nothing is recorded and [onDismissed] runs instead.
     */
    fun ask(activity: Activity, onAnswer: (Boolean) -> Unit, onDismissed: () -> Unit) {
        var answered = false
        val answer = { allowed: Boolean ->
            answered = true
            set(activity, allowed)
            onAnswer(allowed)
        }
        MaterialAlertDialogBuilder(activity)
            .setMessage(R.string.scan_consent_message)
            .setPositiveButton(R.string.scan_consent_allow) { _, _ -> answer(true) }
            .setNegativeButton(R.string.scan_consent_not_now) { _, _ -> answer(false) }
            .setOnDismissListener { if (!answered) onDismissed() }
            .show()
    }
}
