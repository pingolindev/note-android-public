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

package com.pingolin.note.util

import android.content.Context
import com.pingolin.note.R

/**
 * The language the app's own screens show: the tag of the strings folder Android picked for them
 * (each folder's ui_language: en, fr, de, es, ja, ko, pt, zh-Hans), which is not always the phone's
 * language (a language the app does not ship shows English). The page gets it as
 * `window.__pingolinDevice.language`, and auth and Note in the header [HEADER], so the emails they
 * send are in the language the app speaks. Auth records the language from this header alone, never
 * from Accept-Language (the WebView's own, from the phone's languages), which the app leaves alone;
 * the page sends the same header on its own requests.
 */
object ScreenLanguage {
    const val HEADER = "Pingolin-Language"

    /** Read on each use: the screens change language with the phone's or the app's own setting. */
    fun tag(context: Context): String = context.getString(R.string.ui_language)
}
