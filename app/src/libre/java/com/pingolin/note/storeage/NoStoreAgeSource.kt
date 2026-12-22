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
import javax.inject.Inject

/**
 * The libre build has no store to ask: it never asks,
 * so no check is scheduled and nothing is shown.
 */
class NoStoreAgeSource @Inject constructor() : StoreAgeSource {

    override val asks: Boolean = false

    override suspend fun ask(host: Activity): StoreAsk = StoreAsk.NotEligible
}
