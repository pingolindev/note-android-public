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
package com.pingolin.note.ui.settings

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "Open source licenses" from the page's About row.
 *
 * The page's About row opens DeviceSettingsSheet, which hosts SettingsFragment
 * over the web page, outside MainActivity's navigation graph. The licences row
 * asked for a NavController there and the app crashed ("does not have a
 * NavController set", A50): in the app, About is reached only that
 * way, so the licences could not be opened at all. Where there is no
 * NavController the row now starts MainActivity at the licences.
 */
class LicensesOpenFromTheSheetTest {
    private fun read(path: String) = File("src/main/java/com/pingolin/note/ui/$path").readText()

    @Test
    fun `the About sheet hosts the settings screen outside the graph`() {
        val sheet = read("dialogs/DeviceSettingsSheet.kt")
        assertTrue(sheet.contains("SettingsFragment::class.java"))
        assertTrue(sheet.contains("WebAppDeviceState.SECTION_ABOUT"))
    }

    @Test
    fun `the licences row does not assume a NavController`() {
        val click = read("settings/SettingsFragment.kt")
            .substringAfter("binding.btnOpenSourceLicenses.setOnClickListener {")
            .substringBefore("binding.btnLogout")
        assertFalse(
            "an unguarded findNavController() throws in the sheet",
            click.contains("findNavController().navigate"),
        )
        assertTrue(click.contains("runCatching { findNavController() }.getOrNull()"))
        assertTrue(click.contains("nav.navigate(R.id.action_settings_to_licenses)"))
        assertTrue(click.contains("MainActivity.EXTRA_OPEN_LICENSES, true"))
    }

    @Test
    fun `MainActivity opens the licences when asked, and leaves on back`() {
        val main = read("MainActivity.kt")
        assertTrue(main.contains("const val EXTRA_OPEN_LICENSES = \"open_native_licenses\""))
        assertTrue(
            "the request is handled like a settings request (no route to the page)",
            main.contains("openNativeSettings = openLicenses || intent?.getBooleanExtra(EXTRA_OPEN_SETTINGS, false) == true"),
        )
        val nav = main.substringAfter("private fun setupNavigation()").substringBefore("private fun routeToWeb()")
        assertTrue(nav.contains("if (licences) R.id.licensesFragment else R.id.settingsFragment"))
        assertTrue("back from it leaves", nav.contains("popUpTo(R.id.routerHostFragment) { inclusive = true }"))
    }
}
