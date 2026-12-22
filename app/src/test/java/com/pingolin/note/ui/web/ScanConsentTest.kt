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

import android.content.DialogInterface
import android.os.Looper
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.pingolin.note.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/** Consent before Google's document scanner. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class ScanConsentTest {

    private fun activity(): AppCompatActivity {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        controller.get().setTheme(R.style.Theme_PingolinNote)
        return controller.setup().get()
    }

    private fun asked(activity: AppCompatActivity): Pair<AlertDialog, () -> Pair<Boolean?, Boolean>> {
        var answer: Boolean? = null
        var dismissed = false
        ScanConsent.ask(activity, onAnswer = { answer = it }, onDismissed = { dismissed = true })
        shadowOf(Looper.getMainLooper()).idle()
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        return dialog to { answer to dismissed }
    }

    @Test
    fun `the question has its words, with Allow and Not now`() {
        val activity = activity()
        assertEquals(
            "Scanning uses Google's scanner, which sends Google details about your phone and the scan, " +
                "not the pages. Allow it?",
            activity.getString(R.string.scan_consent_message),
        )
        assertEquals("Allow", activity.getString(R.string.scan_consent_allow))
        assertEquals("Not now", activity.getString(R.string.scan_consent_not_now))
    }

    @Test
    fun `never asked is not allowed, and Allow is remembered`() {
        val activity = activity()
        assertFalse(ScanConsent.allowed(activity))
        val (dialog, result) = asked(activity)
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(true to false, result())
        assertTrue(ScanConsent.allowed(activity))
    }

    @Test
    fun `Not now is remembered as not allowed, and Settings can change it either way`() {
        val activity = activity()
        ScanConsent.set(activity, true)
        val (dialog, result) = asked(activity)
        dialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(false to false, result())
        assertFalse(ScanConsent.allowed(activity))
        ScanConsent.set(activity, true)
        assertTrue(ScanConsent.allowed(activity))
    }

    @Test
    fun `forgetting an answer is as if never asked`() {
        val activity = activity()
        ScanConsent.set(activity, true)
        ScanConsent.forget(activity)
        assertFalse(ScanConsent.allowed(activity))
        ScanConsent.set(activity, false)
        ScanConsent.forget(activity)
        assertFalse(ScanConsent.allowed(activity))
        assertFalse(activity.getSharedPreferences("scan_consent", android.content.Context.MODE_PRIVATE).contains("google_scanner_allowed"))
    }

    @Test
    fun `no answer records nothing`() {
        val activity = activity()
        val (dialog, result) = asked(activity)
        dialog.cancel()
        shadowOf(Looper.getMainLooper()).idle()
        val (answer, dismissed) = result()
        assertNull(answer)
        assertTrue(dismissed)
        assertFalse(ScanConsent.allowed(activity))
    }

    @Test
    fun `the scanner opens only once allowed, and only from one place`() {
        val src = java.io.File("src/main/java/com/pingolin/note/ui/web/WebAppActivity.kt").readText()
        val starter = src.substringAfter("private val scanStarter: () -> Boolean = starter@{").substringBefore("\n    }\n")
        assertTrue("asks before it opens", starter.indexOf("ScanConsent.allowed(this)") in 0 until starter.indexOf("openScanner()"))
        assertTrue("Not now is a cancelled scan", starter.contains("else DocumentScanBroker.finish(ScanResult.Cancelled)"))
        assertEquals("DocumentScan.start is called from openScanner alone", 1, Regex("""DocumentScan\.start\(""").findAll(src).count())
        val opener = src.substringAfter("private fun openScanner() {").substringBefore("\n    }\n")
        assertTrue(opener.contains("DocumentScan.start("))
    }
}
