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

import android.app.Activity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.pingolin.note.BuildConfig

/**
 * A dev build's picker for the store's test answer ([StoreAgeTestScenario]),
 * behind hidden entries in Settings and on the hold screen. Picking one asks at
 * once, from the screen it was picked on. Dev builds only; its words are for
 * testers.
 */
object StoreAgeTestPicker {

    const val LABEL = "Store age test answer"

    fun show(activity: Activity, storeAgeCheck: StoreAgeCheck) {
        if (!BuildConfig.STORE_AGE_TEST) return
        val scenarios = StoreAgeTestScenario.entries
        val current = scenarios.indexOf(StoreAgeTestScenario.current(activity))
        MaterialAlertDialogBuilder(activity)
            .setTitle(LABEL)
            .setSingleChoiceItems(scenarios.map { it.label }.toTypedArray(), current) { dialog, which ->
                StoreAgeTestScenario.choose(activity, scenarios[which])
                dialog.dismiss()
                storeAgeCheck.testNow(activity)
            }
            .setNegativeButton("Close", null)
            .show()
    }
}
