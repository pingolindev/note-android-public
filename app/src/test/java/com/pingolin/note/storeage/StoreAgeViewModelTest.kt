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

import com.pingolin.note.data.remote.api.AuthApi
import com.pingolin.note.data.remote.dto.ApiResponse
import com.pingolin.note.data.remote.dto.LowerAgeGroupRequest
import com.pingolin.note.data.remote.dto.MinorAnswer
import com.pingolin.note.data.remote.dto.MinorDto
import com.pingolin.note.data.remote.dto.ReauthStep2Response
import com.pingolin.note.data.remote.dto.SrpStep1Response
import com.pingolin.note.data.remote.dto.UserResponse
import com.pingolin.note.util.SessionManager
import io.mockk.clearAllMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkAll
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Response

/**
 * "Change this account to …": the password check,
 * the move down, `/auth/me` read again and handed to
 * the check, and each refusal in this app's words.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class StoreAgeViewModelTest {

    private val authApi = mockk<AuthApi>()
    private val sessionManager = mockk<SessionManager>()
    private val storeAgeCheck = mockk<StoreAgeCheck>(relaxed = true)

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        // The step-up's two steps answered, the server's proof checking out (as SettingsViewModelTest).
        mockkStatic(android.util.Base64::class)
        every { android.util.Base64.decode(any<String>(), any<Int>()) } answers {
            java.util.Base64.getDecoder().decode(firstArg<String>())
        }
        every { android.util.Base64.encodeToString(any<ByteArray>(), any<Int>()) } answers {
            java.util.Base64.getEncoder().encodeToString(firstArg<ByteArray>())
        }
        mockkStatic("uniffi.pingolin_mobile.Pingolin_mobileKt")
        every { uniffi.pingolin_mobile.srpVerifyServerProof(any(), any(), any(), any(), any()) } returns true
        every { sessionManager.getEmail() } returns "a@b.c"
        val b64 = { bytes: ByteArray -> java.util.Base64.getEncoder().encodeToString(bytes) }
        coEvery { authApi.reauthStep1() } returns Response.success(
            ApiResponse(
                success = true,
                data = SrpStep1Response(salt = b64(ByteArray(16) { 1 }), serverPublic = b64(byteArrayOf(2)), sessionId = "s1", bcryptSalt = null),
            ),
        )
        coEvery { authApi.reauthStep2(any()) } returns Response.success(
            ApiResponse(success = true, data = ReauthStep2Response(reauthToken = "rt", serverProof = "AAAA")),
        )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        clearAllMocks()
        unmockkAll()
    }

    private fun <T> refused(status: Int, code: String?): Response<T> {
        val json = com.google.gson.Gson().toJson(
            mapOf("success" to false, "error" to "Server words that never show.") +
                (code?.let { mapOf("error_code" to it) } ?: emptyMap()),
        )
        return Response.error(status, json.toResponseBody(null))
    }

    private fun me(minor: MinorDto?) {
        coEvery { authApi.getCurrentUser() } returns Response.success(
            ApiResponse(success = true, data = UserResponse(id = "u1", email = "a@b.c", minor = minor)),
        )
    }

    private suspend fun settled(vm: StoreAgeViewModel) =
        vm.state.first { it != StoreAgeViewModel.State.Working }

    @Test
    fun `a move down sends the group with the password check's token, then reads the account and goes on`() = runTest {
        val sent = slot<LowerAgeGroupRequest>()
        val waiting = MinorDto(ageGroup = "13_15", state = "awaiting_parent")
        coEvery { authApi.lowerAgeGroup(capture(sent)) } returns Response.success(
            ApiResponse(success = true, data = MinorAnswer(waiting)),
        )
        me(waiting)
        val vm = StoreAgeViewModel(authApi, sessionManager, storeAgeCheck)
        val password = "pa\$\$w0rd!\"'#".toCharArray()
        vm.change(AgeGroup.FROM_13_TO_15, password)

        assertEquals(StoreAgeViewModel.State.Idle, settled(vm))
        assertEquals("13_15", sent.captured.ageGroup)
        assertEquals("rt", sent.captured.reauthToken)
        coVerify(exactly = 1) { authApi.getCurrentUser() }
        verify(exactly = 1) { storeAgeCheck.accountChanged(waiting) }
        assertTrue("the password is cleared", password.all { it == '\u0000' })
    }

    @Test
    fun `younger already, the account is read and the app goes on`() = runTest {
        coEvery { authApi.lowerAgeGroup(any()) } returns refused(400, "age_group_not_lower")
        val now = MinorDto(ageGroup = "under_13", state = "awaiting_parent")
        me(now)
        val vm = StoreAgeViewModel(authApi, sessionManager, storeAgeCheck)
        vm.change(AgeGroup.FROM_13_TO_15, "pw".toCharArray())
        assertEquals(StoreAgeViewModel.State.Idle, settled(vm))
        verify(exactly = 1) { storeAgeCheck.accountChanged(now) }
    }

    @Test
    fun `the account unread after a move, the move's own answer is used`() = runTest {
        val waiting = MinorDto(ageGroup = "16_17", state = "awaiting_parent")
        coEvery { authApi.lowerAgeGroup(any()) } returns Response.success(ApiResponse(success = true, data = MinorAnswer(waiting)))
        coEvery { authApi.getCurrentUser() } throws java.io.IOException("offline")
        val vm = StoreAgeViewModel(authApi, sessionManager, storeAgeCheck)
        vm.change(AgeGroup.FROM_16_TO_17, "pw".toCharArray())
        assertEquals(StoreAgeViewModel.State.Idle, settled(vm))
        verify(exactly = 1) { storeAgeCheck.accountChanged(waiting) }
    }

    @Test
    fun `a wrong password is said as such, and nothing is moved`() = runTest {
        coEvery { authApi.reauthStep2(any()) } returns refused(401, "invalid_credentials")
        val vm = StoreAgeViewModel(authApi, sessionManager, storeAgeCheck)
        vm.change(AgeGroup.UNDER_13, "wrong".toCharArray())
        assertEquals(StoreAgeViewModel.State.Failed(StoreAgeViewModel.Refusal.WRONG_PASSWORD), settled(vm))
        coVerify(exactly = 0) { authApi.lowerAgeGroup(any()) }
        verify(exactly = 0) { storeAgeCheck.accountChanged(any()) }
    }

    @Test
    fun `someone else's account, and every other refusal, in this app's words`() = runTest {
        coEvery { authApi.lowerAgeGroup(any()) } returns refused(409, "guardian_held")
        val held = StoreAgeViewModel(authApi, sessionManager, storeAgeCheck)
        held.change(AgeGroup.FROM_13_TO_15, "pw".toCharArray())
        assertEquals(StoreAgeViewModel.State.Failed(StoreAgeViewModel.Refusal.GUARDIAN_HELD), settled(held))

        for ((status, code) in listOf(401 to "reauth_required", 400 to "age_group_invalid", 503 to null)) {
            coEvery { authApi.lowerAgeGroup(any()) } returns refused(status, code)
            val vm = StoreAgeViewModel(authApi, sessionManager, storeAgeCheck)
            vm.change(AgeGroup.FROM_13_TO_15, "pw".toCharArray())
            assertEquals("$status $code", StoreAgeViewModel.State.Failed(StoreAgeViewModel.Refusal.OTHER), settled(vm))
        }
        coEvery { authApi.lowerAgeGroup(any()) } throws java.net.SocketTimeoutException("timeout")
        val offline = StoreAgeViewModel(authApi, sessionManager, storeAgeCheck)
        offline.change(AgeGroup.FROM_13_TO_15, "pw".toCharArray())
        assertEquals(StoreAgeViewModel.State.Failed(StoreAgeViewModel.Refusal.OTHER), settled(offline))
        verify(exactly = 0) { storeAgeCheck.accountChanged(any()) }

        // Seen: the screen as it was.
        offline.seen()
        assertEquals(StoreAgeViewModel.State.Idle, offline.state.value)
    }
}
