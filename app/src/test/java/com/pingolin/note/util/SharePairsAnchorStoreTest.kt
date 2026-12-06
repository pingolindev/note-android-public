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
 */package com.pingolin.note.util

import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The per-item ML-DSA anchor for Note's share seals, over plain preferences: nothing required
 * until a verified half, then from its generation on; it only goes down; one account's anchors are
 * not another's; logged out nothing is kept; an erasure removes them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class SharePairsAnchorStoreTest {

    private val me = "00000000-0000-4000-8000-00000000000e"
    private val other = "00000000-0000-4000-8000-00000000000f"
    private val item = "1a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d"
    private var signedIn: String? = me

    private lateinit var prefs: SharedPreferences
    private val session = mockk<SessionManager>()

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        prefs = context.getSharedPreferences("pairs_from_test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        every { session.getUserId() } answers { signedIn }
    }

    private fun store() = SharePairsAnchorStore({ prefs }, session)

    @Test
    fun `nothing is required until a half is seen, then from that generation on, for any spelling of the item`() {
        val s = store()
        assertFalse(s.halfRequired(item, 9))
        s.noteVerifiedHalf(item, 3)
        assertFalse(s.halfRequired(item, 2))
        assertTrue(s.halfRequired(item, 3))
        assertTrue(s.halfRequired(item.uppercase(), 9))
        assertTrue("a new store over the same file reads it", store().halfRequired(item, 4))
    }

    @Test
    fun `the anchor only goes down`() {
        val s = store()
        s.noteVerifiedHalf(item, 3)
        s.noteVerifiedHalf(item, 7)
        assertTrue(s.halfRequired(item, 3))
        s.noteVerifiedHalf(item, 1)
        assertTrue(s.halfRequired(item, 1))
        assertFalse(s.halfRequired(item, 0))
    }

    @Test
    fun `another account's anchors are not this one's, and logged out nothing is required or kept`() {
        val s = store()
        s.noteVerifiedHalf(item, 2)
        signedIn = other
        assertFalse(s.halfRequired(item, 5))
        signedIn = null
        s.noteVerifiedHalf(item, 0)
        assertFalse(s.halfRequired(item, 5))
        signedIn = me
        assertTrue(s.halfRequired(item, 2))
    }

    @Test
    fun `an erasure removes that account's anchors only`() {
        val s = store()
        s.noteVerifiedHalf(item, 2)
        signedIn = other
        s.noteVerifiedHalf(item, 4)
        s.forget(me)
        assertTrue(s.halfRequired(item, 4))
        signedIn = me
        assertFalse(s.halfRequired(item, 9))
    }

    @Test
    fun `a map that can't be read requires nothing`() {
        prefs.edit().putString("pairs_from:$me", "not json").commit()
        assertFalse(store().halfRequired(item, 9))
    }
}
