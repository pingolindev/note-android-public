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
import com.pingolin.note.R
import com.pingolin.note.data.remote.dto.ApiErrors
import com.pingolin.note.domain.QuotaExceededException
import com.pingolin.note.ui.auth.AuthViewModel
import com.pingolin.note.ui.settings.SettingsViewModel

/**
 * This app's own lines in the reader's language, where they are shown.
 *
 * The view models and helpers say what happened in this app's English lines ([ApiErrors],
 * [UNREACHABLE_TEXT], the sign-in's and the deletion's), and their logic and tests compare those
 * lines. The screen that shows one passes it through [local], which gives each known line its
 * string resource and builds the few that carry a number. Paragraphs (a deletion's notice joins
 * several with a blank line) are translated one by one. A line this app doesn't know (none should
 * reach a screen) shows as it is. PlainLinesTest holds each English line equal to its resource's
 * English, so neither can change alone.
 */
object PlainLines {

    /** Each known English line and its resource. */
    internal val lines: Map<String, Int> by lazy {
        mapOf(
            ApiErrors.PLAN_LIMIT to R.string.line_plan_limit,
            ApiErrors.TOO_MANY to R.string.line_too_many,
            ApiErrors.TROUBLE to R.string.line_trouble,
            ApiErrors.NOT_ALLOWED to R.string.line_not_allowed,
            ApiErrors.GONE to R.string.line_gone,
            UNREACHABLE_TEXT to R.string.line_unreachable,
            Reauth.WRONG_PASSWORD to R.string.line_wrong_password,
            AuthViewModel.COULD_NOT_SIGN_IN to R.string.line_could_not_sign_in,
            AuthViewModel.COULD_NOT_RESEND to R.string.line_could_not_resend,
            AuthViewModel.INVALID_CREDENTIALS to R.string.line_invalid_credentials,
            AuthViewModel.EMAIL_NOT_VERIFIED to R.string.line_email_not_verified,
            AuthViewModel.TWO_STEP_WRONG_CODE to R.string.line_two_step_wrong_code,
            AuthViewModel.TWO_STEP_CODE_JUST_USED to R.string.line_two_step_code_just_used,
            AuthViewModel.TWO_STEP_TOO_MANY to R.string.line_two_step_too_many,
            AuthViewModel.TWO_STEP_ENDED to R.string.line_two_step_ended,
            AuthViewModel.REAUTH_SERVER_PROOF_REJECTED to R.string.line_reauth_rejected,
            AuthViewModel.ENTER_EMAIL_AND_PASSWORD to R.string.line_enter_email_and_password,
            AuthViewModel.SIGN_IN_TIMED_OUT to R.string.line_sign_in_timed_out,
            AuthViewModel.UNSYNCED_OTHER_ACCOUNT to R.string.line_unsynced_other_account,
            AuthViewModel.SWITCH_SYNC_FAILED to R.string.line_switch_sync_failed,
            SettingsViewModel.UNSPENT_CREDIT_TEXT to R.string.line_unspent_credit,
            SettingsViewModel.COULD_NOT_DELETE to R.string.line_could_not_delete,
            QuotaExceededException.NOTE_LIMIT_TEXT to R.string.line_note_limit,
            com.pingolin.note.ui.settings.DELETED_TEXT to R.string.line_account_deleted,
            com.pingolin.note.ui.settings.APP_STORE_ONE_TEXT to R.string.line_app_store_one,
            com.pingolin.note.ui.settings.CANCEL_FAILED_TOO_TEXT to R.string.line_cancel_failed_too,
            com.pingolin.note.ui.settings.CANCEL_FAILED_TEXT to R.string.line_cancel_failed,
            com.pingolin.note.ui.settings.ERASURE_QUEUED_TEXT to R.string.line_erasure_queued,
            com.pingolin.note.ui.settings.ERASURE_FAILED_TEXT to R.string.line_erasure_failed,
            com.pingolin.note.ui.settings.SUBSCRIPTION_ATTENTION_TEXT to R.string.line_subscription_attention,
        )
    }

    /** "Too many attempts. Try again in 1m 5s." / "...in 5s." (AuthViewModel's rate limit). */
    private val wait = Regex("""^Too many attempts\. Try again in (?:(\d+)m )?(\d+)s\.$""")

    /** "<line> (2 attempts left)" (AuthViewModel, the last tries before the limit). */
    private val attemptsLeft = Regex("""^(.*) \((\d+) attempts left\)$""", RegexOption.DOT_MATCHES_ALL)

    /** The deletion notice's paragraph for two or more App Store subscriptions. */
    private val appStoreMany = Regex(
        """^Your (\d+) App Store subscriptions are still running\. Apple will keep charging you until you """ +
            """cancel them yourself: open Settings, tap your name, then Subscriptions\.$""",
    )

    /** [text] in the reader's language: each paragraph a known line or one with a number, else as it is. */
    fun local(context: Context, text: String): String =
        text.split("\n\n").joinToString("\n\n") { paragraph(context, it) }

    private fun paragraph(context: Context, line: String): String {
        lines[line]?.let { return context.getString(it) }
        wait.matchEntire(line)?.let { m ->
            val seconds = m.groupValues[2].toInt()
            val minutes = m.groupValues[1].toIntOrNull()
            return if (minutes != null) {
                context.getString(R.string.line_wait_minutes_seconds, minutes, seconds)
            } else {
                context.getString(R.string.line_wait_seconds, seconds)
            }
        }
        attemptsLeft.matchEntire(line)?.let { m ->
            val left = m.groupValues[2].toInt()
            return context.resources.getQuantityString(R.plurals.line_attempts_left, left, left, paragraph(context, m.groupValues[1]))
        }
        appStoreMany.matchEntire(line)?.let { m ->
            return context.getString(R.string.line_app_store_many, m.groupValues[1].toInt())
        }
        return line
    }
}
