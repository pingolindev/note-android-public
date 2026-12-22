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

package com.pingolin.note.di

import com.pingolin.note.storeage.PlayAgeSignalsSource
import com.pingolin.note.storeage.StoreAgeSource
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * GMS half of the store age binding: Google Play answers. The libre copy at
 * `src/libre/java/com/pingolin/note/di/StoreAgeModule.kt` binds a source that
 * never asks; exactly one of the two is on a variant's compile path.
 */
@Module
@InstallIn(SingletonComponent::class)
object StoreAgeModule {

    @Provides
    @Singleton
    fun provideStoreAgeSource(impl: PlayAgeSignalsSource): StoreAgeSource = impl
}
