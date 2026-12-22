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
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Push at each start: a choice already made is kept, but an FCM choice whose
 * token went with a dead session (clearAuthOnly keeps the type) fetches the
 * token again, so the sign-in after it registers the device.
 */
class PushAutoRegisterTest {

    private class Tokens(val token: String) : FcmTokenProvider {
        var asked = 0
        override fun isAvailable() = true
        override suspend fun token(): String { asked++; return token }
        override suspend fun deleteToken() {}
    }

    private fun manager(session: SessionManager, tokens: FcmTokenProvider) =
        PushNotificationManager(mockk<Context>(relaxed = true), session, tokens)

    @Test
    fun `an FCM choice without its token fetches it again and saves it`() = runTest {
        val session = mockk<SessionManager>(relaxed = true)
        every { session.getPushType() } returns SessionManager.PUSH_TYPE_FCM
        every { session.getPushToken() } returns null
        val tokens = Tokens("fcm-token-2")

        val result = manager(session, tokens).autoDetectAndRegister()

        assertTrue(result is PushNotificationManager.RegistrationResult.Success)
        assertEquals("fcm-token-2", (result as PushNotificationManager.RegistrationResult.Success).token)
        assertEquals(1, tokens.asked)
        verify { session.savePushSettings(token = "fcm-token-2", type = SessionManager.PUSH_TYPE_FCM, endpoint = null) }
    }

    @Test
    fun `a choice with what it needs is left as it is`() = runTest {
        val tokens = Tokens("unused")
        val fcm = mockk<SessionManager>(relaxed = true)
        every { fcm.getPushType() } returns SessionManager.PUSH_TYPE_FCM
        every { fcm.getPushToken() } returns "fcm-token-1"
        assertNull(manager(fcm, tokens).autoDetectAndRegister())

        // UnifiedPush keeps its endpoint through clearAuthOnly: no FCM token is fetched for it.
        val up = mockk<SessionManager>(relaxed = true)
        every { up.getPushType() } returns SessionManager.PUSH_TYPE_UNIFIEDPUSH
        every { up.getPushToken() } returns null
        assertNull(manager(up, tokens).autoDetectAndRegister())
        assertEquals(0, tokens.asked)
    }
}
