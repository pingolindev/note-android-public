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
import android.os.Build
import java.util.Locale

/**
 * The phone's region: the country of the phone's own language settings ("CA" for Français
 * (Canada) or English (Canada)), as Track for Android reads it (Locale country). The page uses it
 * to name the helpline of the person's country on the report screen, and the browser's languages
 * where there is none.
 *
 * Taken from the system's languages, not the app's: with a language set for this app alone
 * (Android 13 and later), the app's locale can be a bare "fr" with no country, and the region
 * would be lost. The first of the phone's languages that names a country decides.
 */
object DeviceRegion {

    /** The region for this phone, or null when none of its languages names a country. */
    fun of(context: Context): String? = from(systemLocales(context), Locale.getDefault())

    /**
     * The first of [system] that names a country (two letters, as ISO 3166 has them; a UN M.49 area
     * such as es-419's "419" is not a country), else [app]'s, else null.
     */
    fun from(system: List<Locale>, app: Locale): String? =
        (system + app).firstNotNullOfOrNull { country(it) }

    private fun country(locale: Locale): String? =
        locale.country.takeIf { it.length == 2 && it.all { c -> c in 'A'..'Z' } }

    /** The phone's languages, ignoring a language set for this app alone. */
    private fun systemLocales(context: Context): List<Locale> {
        val list = if (Build.VERSION.SDK_INT >= 33) {
            context.getSystemService(android.app.LocaleManager::class.java)?.systemLocales
        } else {
            null
        } ?: android.content.res.Resources.getSystem().configuration.locales
        return (0 until list.size()).map { list.get(it) }
    }
}
