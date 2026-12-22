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

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pingolin.note.data.remote.api.AuthApi
import com.pingolin.note.data.remote.dto.ApiErrors
import com.pingolin.note.data.remote.dto.LowerAgeGroupRequest
import com.pingolin.note.data.remote.dto.MinorDto
import com.pingolin.note.util.Reauth
import com.pingolin.note.util.SessionManager
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * "Change this account to …" on the age screen: the password
 * check, `POST /api/v1/family/lower-age-group`, then `/auth/me`
 * read again and handed to [StoreAgeCheck], which lets the app
 * go on when the account is no longer older than the store says.
 */
@HiltViewModel
class StoreAgeViewModel @Inject constructor(
    private val authApi: AuthApi,
    private val sessionManager: SessionManager,
    private val storeAgeCheck: StoreAgeCheck,
) : ViewModel() {

    sealed interface State {
        data object Idle : State
        data object Working : State
        data class Failed(val refusal: Refusal) : State
    }

    enum class Refusal { WRONG_PASSWORD, GUARDIAN_HELD, OTHER }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    fun change(target: AgeGroup, password: CharArray) {
        if (_state.value == State.Working) {
            password.fill('\u0000')
            return
        }
        _state.value = State.Working
        viewModelScope.launch {
            _state.value = try {
                lower(target, password)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Reauth.WrongPassword) {
                State.Failed(Refusal.WRONG_PASSWORD)
            } catch (_: Exception) {
                State.Failed(Refusal.OTHER)
            } finally {
                password.fill('\u0000')
            }
        }
    }

    /** The message was seen: back to the screen as it was. */
    fun seen() {
        if (_state.value is State.Failed) _state.value = State.Idle
    }

    private suspend fun lower(target: AgeGroup, password: CharArray): State {
        val reauthToken = Reauth.token(authApi, sessionManager, password)
        val response = authApi.lowerAgeGroup(LowerAgeGroupRequest(target.wire, reauthToken))
        val answered = if (response.isSuccessful) response.body()?.data else null
        return when (outcomeOf(response.code(), if (response.isSuccessful) null else ApiErrors.codeOf(response))) {
            Outcome.GO_ON -> {
                // Read /auth/me and go on: the waiting screen or the app.
                val now = readMinor() ?: answered?.let { Read(it.minor) } ?: return State.Failed(Refusal.OTHER)
                storeAgeCheck.accountChanged(now.minor)
                State.Idle
            }
            Outcome.GUARDIAN_HELD -> State.Failed(Refusal.GUARDIAN_HELD)
            Outcome.FAILED -> State.Failed(Refusal.OTHER)
        }
    }

    private class Read(val minor: MinorDto?)

    private suspend fun readMinor(): Read? = runCatching {
        val response = authApi.getCurrentUser()
        val user = response.body()?.data
        if (response.isSuccessful && user != null) Read(user.minor) else null
    }.getOrNull()

    enum class Outcome { GO_ON, GUARDIAN_HELD, FAILED }

    companion object {
        /**
         * What lower-age-group's answer means for the screen: 200, or 400
         * `age_group_not_lower` (younger already): read the account and go on.
         * 409 `guardian_held`: someone else holds the account. Anything else,
         * 401 `reauth_required` included: it failed, and the person may try again.
         */
        fun outcomeOf(status: Int, errorCode: String?): Outcome = when {
            status in 200..299 -> Outcome.GO_ON
            status == 400 && errorCode == "age_group_not_lower" -> Outcome.GO_ON
            status == 409 && errorCode == "guardian_held" -> Outcome.GUARDIAN_HELD
            else -> Outcome.FAILED
        }
    }
}
