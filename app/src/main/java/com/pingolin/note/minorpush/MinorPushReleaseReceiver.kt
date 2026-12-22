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

package com.pingolin.note.minorpush

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.pingolin.note.service.PinnedNoteService
import com.pingolin.note.storeage.StoreAgeHolds
import com.pingolin.note.util.SessionManager
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

/**
 * 06:01 in Vermont: the reminders that came due at night,
 * and a pinned-note restore held since a reboot, show now,
 * unless the app was opened first and showed them then.
 * Not exported: only the app's own alarm reaches it.
 */
class MinorPushReleaseReceiver : BroadcastReceiver() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Deps {
        fun sessionManager(): SessionManager
    }

    override fun onReceive(context: Context, intent: Intent) {
        val sessionManager = EntryPointAccessors.fromApplication(context.applicationContext, Deps::class.java)
            .sessionManager()
        if (!sessionManager.isLoggedIn()) return
        MinorPushes.release(context, sessionManager, opened = false) { ctx ->
            // A store age check holding the app keeps the shade empty too.
            if (!StoreAgeHolds.held(ctx, sessionManager.getUserId())) PinnedNoteService.refreshAllPinned(ctx)
        }
    }
}
