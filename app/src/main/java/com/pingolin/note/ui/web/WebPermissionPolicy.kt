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

/**
 * Which of a page's permission requests the WebView may grant: the microphone,
 * to the note app's own page, for voice recordings (note-ui
 * lib/voiceRecording). Nothing else: no camera (photos come from the camera
 * app, beside the picker), no other origin, no protected media, no MIDI.
 */
object WebPermissionPolicy {
    /** True when `resources`, asked by `origin`, is the microphone alone, for `noteOrigin`. */
    fun grantsMicrophone(origin: String, resources: Array<String>, noteOrigin: String): Boolean =
        WebAppActivity.originOf(origin) == noteOrigin &&
            resources.isNotEmpty() &&
            resources.all { it == PermissionRequest.RESOURCE_AUDIO_CAPTURE }
}
