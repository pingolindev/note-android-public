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
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

/**
 * The phone's region for the page's report screen: the country of the phone's own languages,
 * which a language set for Note alone (a bare "fr") must not lose.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class DeviceRegionTest {

    @Test
    fun `the phone's first language that names a country decides, not the app's own language`() {
        // Note set to French alone, the phone in English (Canada): the region stays.
        assertEquals("CA", DeviceRegion.from(listOf(Locale.forLanguageTag("en-CA")), Locale.forLanguageTag("fr")))
        assertEquals("US", DeviceRegion.from(listOf(Locale.forLanguageTag("fr"), Locale.forLanguageTag("en-US")), Locale.forLanguageTag("fr")))
        assertEquals("FR", DeviceRegion.from(listOf(Locale.forLanguageTag("fr-FR")), Locale.forLanguageTag("fr-CA")))
    }

    @Test
    fun `an area that is no country, or no country at all, gives the app's or none`() {
        assertEquals("MX", DeviceRegion.from(listOf(Locale.forLanguageTag("es-419")), Locale.forLanguageTag("es-MX")))
        assertNull(DeviceRegion.from(listOf(Locale.forLanguageTag("es-419")), Locale.forLanguageTag("es")))
        assertNull(DeviceRegion.from(emptyList(), Locale.ROOT))
    }

    @Test
    @Config(qualifiers = "en-rCA")
    fun `on a phone the system's languages are read`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        assertEquals("CA", DeviceRegion.of(context))
    }
}
