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

package com.pingolin.note.storeage

import android.content.Context
import androidx.core.content.edit
import com.pingolin.note.BuildConfig
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/**
 * A dev build's test answers: Google Play answers only apps it
 * installed, so a build installed any other way can't be checked
 * against a real answer. Picked behind hidden entries (seven taps on
 * Settings' version line; a long press on the hold screen's logo); the
 * gms build answers with Google's own fake. Only where
 * [BuildConfig.STORE_AGE_TEST] is true (the dev environment, both build
 * types): in prod every call here answers [OFF] and R8 drops the rest.
 *
 * This keeps a test setting, never a store's answer.
 */
enum class StoreAgeTestScenario(val label: String) {
    OFF("Off (ask Google Play)"),
    NOT_REQUIRED("No law applies here"),
    NOT_SHARED("Not shared"),
    VERIFICATION_REQUIRED("Age not verified"),
    UNDER_13("Under 13, supervised"),
    FROM_13_TO_15("13 to 15, supervised"),
    FROM_16_TO_17("16 or 17, supervised"),
    ADULT("18 or older"),
    CHANGES_WAITING("13 to 15, latest changes not approved"),
    APP_NOT_OWNED("Error: not installed by Google Play"),
    NETWORK_ERROR("Error: no network");

    companion object {
        private const val PREFS = "store_age_test"
        private const val KEY_SCENARIO = "scenario"
        private const val KEY_INSTALL = "install_id"

        fun current(context: Context): StoreAgeTestScenario {
            if (!BuildConfig.STORE_AGE_TEST) return OFF
            val name = prefs(context).getString(KEY_SCENARIO, null) ?: return OFF
            return entries.firstOrNull { it.name == name } ?: OFF
        }

        fun choose(context: Context, scenario: StoreAgeTestScenario) {
            if (!BuildConfig.STORE_AGE_TEST) return
            prefs(context).edit { putString(KEY_SCENARIO, scenario.name) }
        }

        /** The test install id: one per install, so two test phones never share one. */
        fun installId(context: Context): String {
            val p = prefs(context)
            p.getString(KEY_INSTALL, null)?.let { return it }
            val id = "dev-test-" + UUID.randomUUID().toString().take(8)
            p.edit { putString(KEY_INSTALL, id) }
            return id
        }

        private const val KEY_REGION = "region_pretend"

        /**
         * A dev build's region answer for the Vermont check (minorpush/):
         * the dev Worker alone takes `?pretend=vermont|elsewhere`. Null:
         * ask it as it is. Always null in prod.
         */
        fun regionPretend(context: Context): String? {
            if (!BuildConfig.STORE_AGE_TEST) return null
            return prefs(context).getString(KEY_REGION, null)?.takeIf { it == "vermont" || it == "elsewhere" }
        }

        fun pretendRegion(context: Context, value: String?) {
            if (!BuildConfig.STORE_AGE_TEST) return
            prefs(context).edit { if (value == null) remove(KEY_REGION) else putString(KEY_REGION, value) }
        }

        /** [CHANGES_WAITING] adds a change that took effect today, for the check to find unapproved. */
        fun changes(context: Context): List<SignificantChange> {
            if (current(context) != CHANGES_WAITING) return emptyList()
            val today = LocalDate.now(ZoneOffset.UTC).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
            return listOf(SignificantChange("dev-test", today))
        }

        private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }
}
