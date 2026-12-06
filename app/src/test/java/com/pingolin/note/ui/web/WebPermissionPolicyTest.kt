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

import android.webkit.PermissionRequest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebPermissionPolicyTest {
    private val note = "https://note.pingolindev.com"
    private val mic = arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE)

    @Test
    fun theNotePageGetsTheMicrophone() {
        // WebView passes the origin as a Uri, with a trailing slash.
        assertTrue(WebPermissionPolicy.grantsMicrophone("https://note.pingolindev.com/", mic, note))
        assertTrue(WebPermissionPolicy.grantsMicrophone("https://note.pingolindev.com", mic, note))
    }

    @Test
    fun noOtherOriginGetsIt() {
        assertFalse(WebPermissionPolicy.grantsMicrophone("https://account.pingolindev.com/", mic, note))
        assertFalse(WebPermissionPolicy.grantsMicrophone("https://note.pingolindev.com.evil.example/", mic, note))
        assertFalse(WebPermissionPolicy.grantsMicrophone("http://note.pingolindev.com/", mic, note))
    }

    @Test
    fun nothingButTheMicrophone() {
        assertFalse(WebPermissionPolicy.grantsMicrophone(note, arrayOf(PermissionRequest.RESOURCE_VIDEO_CAPTURE), note))
        assertFalse(
            WebPermissionPolicy.grantsMicrophone(
                note, arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE, PermissionRequest.RESOURCE_VIDEO_CAPTURE), note,
            ),
        )
        assertFalse(WebPermissionPolicy.grantsMicrophone(note, arrayOf(PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID), note))
        assertFalse(WebPermissionPolicy.grantsMicrophone(note, emptyArray(), note))
    }
}
