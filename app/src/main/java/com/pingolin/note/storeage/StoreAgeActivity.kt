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
import android.content.DialogInterface
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.addCallback
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.pingolin.note.BuildConfig
import com.pingolin.note.R
import com.pingolin.note.data.remote.dto.MinorDto
import com.pingolin.note.databinding.ActivityStoreAgeBinding
import com.pingolin.note.domain.repository.LogoutOrchestrator
import com.pingolin.note.ui.MainActivity
import com.pingolin.note.ui.auth.AuthActivity
import com.pingolin.note.ui.web.RetainedWebView
import com.pingolin.note.util.Reauth
import com.pingolin.note.util.SessionManager
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * The screen in place of the notes while a store age check holds
 * the app, native as the check is:
 *
 *  - the store says the person is younger than the account's group: "Your
 *    Google Account says you're …", with "Change this account to …" (behind the
 *    same password check as account deletion) and "Sign out";
 *  - the store couldn't be asked, or had no answer: "Can't check right now.
 *    Try again when you're online.", with "Sign out". The hold stays;
 *  - a parent hasn't approved the latest change: that line, and nothing else
 *    (the consent is the Google account's, so no Sign out either).
 *
 * The holds are marks that outlast the process, so this shows at every open
 * until the change succeeds, a sign-out, or an answer that lifts it. It asks
 * the store again at each open and every minute while it's up, and shows the
 * group from that answer. After a change the app goes on, and Note's page
 * shows its own waiting screen when the account now waits for a parent. Never
 * a link to Google's settings, and no words about how the store knows.
 *
 * The task's only screen (started with CLEAR_TASK), so back leaves the app
 * rather than showing the notes behind it.
 */
@AndroidEntryPoint
class StoreAgeActivity : AppCompatActivity(), StoreAgeCheck.Host {

    @Inject lateinit var storeAgeCheck: StoreAgeCheck
    @Inject lateinit var sessionManager: SessionManager
    @Inject lateinit var logoutOrchestrator: dagger.Lazy<LogoutOrchestrator>

    private val viewModel: StoreAgeViewModel by viewModels()
    private lateinit var binding: ActivityStoreAgeBinding

    /** This screen has handed over to another; nothing more happens here. */
    private var left = false

    /** The ask made at this open has answered (or failed): until then, no "Can't check". */
    private val askedAtOpen = MutableStateFlow(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!sessionManager.isLoggedIn() && !storeAgeCheck.changeHeld()) {
            toSignIn()
            return
        }
        if (sessionManager.isBlockScreenshotsEnabled()) {
            window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        }
        binding = ActivityStoreAgeBinding.inflate(layoutInflater)
        setContentView(binding.root)
        ViewCompat.setOnApplyWindowInsetsListener(binding.storeAgeRoot) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        ViewCompat.setAccessibilityHeading(binding.tvStoreAgeTitle, true)
        onBackPressedDispatcher.addCallback(this) { moveTaskToBack(true) }
        binding.btnStoreAgeSignOut.setOnClickListener { confirmSignOut() }
        // Dev builds: the test answers, behind a long press on the logo (nothing on the
        // screen says it is there).
        if (BuildConfig.STORE_AGE_TEST) {
            binding.ivStoreAgeLogo.setOnLongClickListener {
                StoreAgeTestPicker.show(this, storeAgeCheck)
                true
            }
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(storeAgeCheck.hold, storeAgeCheck.checking, viewModel.state, askedAtOpen) { hold, checking, state, asked ->
                    Shown(hold, checking, state, asked)
                }.collect { render(it) }
            }
        }
        // The store is asked again at each open and every minute while this is up.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                askedAtOpen.value = false
                while (true) {
                    storeAgeCheck.recheck(this@StoreAgeActivity)
                    askedAtOpen.value = true
                    delay(RECHECK_EVERY_MS)
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                sessionManager.isLoggedInFlow.collect { signedIn ->
                    if (!signedIn && !storeAgeCheck.changeHeld()) toSignIn()
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // The app lock first: its prompt lives on the router, which comes back here.
        if (!left && sessionManager.isLoggedIn() && sessionManager.requiresAppLockAuth()) {
            left = true
            startActivity(Intent(this, MainActivity::class.java))
            finish()
        }
    }

    private class Shown(
        val hold: StoreAgeHold?,
        val checking: Boolean,
        val state: StoreAgeViewModel.State,
        val askedAtOpen: Boolean,
    )

    private fun render(shown: Shown) {
        if (left) return
        val hold = shown.hold
        if (hold == null) {
            // Nothing holds the app any more (or never did, after a restart): on to it.
            if (shown.askedAtOpen && !shown.checking) toApp() else showOnly(progress = true)
            return
        }
        val working = shown.state == StoreAgeViewModel.State.Working
        val group = hold.storeGroup
        when {
            hold.youngerFor != null && group != null -> {
                binding.tvStoreAgeTitle.setText(titleOf(group))
                binding.tvStoreAgeTitle.visibility = View.VISIBLE
                binding.tvStoreAgeText.visibility = View.VISIBLE
                binding.btnStoreAgeChange.setText(changeOf(group))
                binding.btnStoreAgeChange.visibility = View.VISIBLE
                binding.btnStoreAgeChange.isEnabled = !working
                binding.btnStoreAgeChange.setOnClickListener { confirmChange(group, hold.account) }
                binding.btnStoreAgeSignOut.visibility = View.VISIBLE
                binding.btnStoreAgeSignOut.isEnabled = !working
                binding.storeAgeProgress.visibility = if (working) View.VISIBLE else View.GONE
            }
            hold.youngerFor != null && !shown.askedAtOpen -> showOnly(progress = true)
            hold.youngerFor != null -> {
                // No fresh answer: the hold stays.
                showOnly(progress = false)
                binding.tvStoreAgeTitle.setText(R.string.store_age_cant_check)
                binding.tvStoreAgeTitle.visibility = View.VISIBLE
                binding.btnStoreAgeSignOut.visibility = View.VISIBLE
                binding.btnStoreAgeSignOut.isEnabled = true
            }
            else -> {
                // A parent hasn't approved the latest changes: that line, and nothing else.
                showOnly(progress = false)
                binding.tvStoreAgeTitle.setText(R.string.store_age_changes_waiting)
                binding.tvStoreAgeTitle.visibility = View.VISIBLE
            }
        }
        val failed = (shown.state as? StoreAgeViewModel.State.Failed)?.refusal
        if (failed != null && hold.youngerFor != null && group != null) {
            binding.tvStoreAgeError.text = when (failed) {
                StoreAgeViewModel.Refusal.WRONG_PASSWORD -> getString(R.string.line_wrong_password)
                StoreAgeViewModel.Refusal.GUARDIAN_HELD -> getString(R.string.store_age_guardian_held)
                StoreAgeViewModel.Refusal.OTHER -> getString(R.string.store_age_failed)
            }
            binding.tvStoreAgeError.visibility = View.VISIBLE
        } else {
            binding.tvStoreAgeError.visibility = View.GONE
        }
    }

    /** Everything off but the progress (while the store is asked) or nothing at all. */
    private fun showOnly(progress: Boolean) {
        binding.tvStoreAgeTitle.visibility = View.GONE
        binding.tvStoreAgeText.visibility = View.GONE
        binding.btnStoreAgeChange.visibility = View.GONE
        binding.btnStoreAgeSignOut.visibility = View.GONE
        binding.tvStoreAgeError.visibility = View.GONE
        binding.storeAgeProgress.visibility = if (progress) View.VISIBLE else View.GONE
    }

    /**
     * The confirm, with the same password check as account deletion, so someone
     * else holding the phone can't change the owner's account.
     */
    private fun confirmChange(target: AgeGroup, account: MinorDto?) {
        viewModel.seen()
        val field = TextInputEditText(this).apply {
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            // A password type set in code turns the font monospace, and the wider hint was cut short
            // in French and German.
            typeface = android.graphics.Typeface.DEFAULT
            setAutofillHints(View.AUTOFILL_HINT_PASSWORD)
        }
        val layout = TextInputLayout(this, null, com.google.android.material.R.attr.textInputOutlinedStyle).apply {
            hint = getString(R.string.store_age_password_hint)
            endIconMode = TextInputLayout.END_ICON_PASSWORD_TOGGLE
            addView(field)
        }
        val container = FrameLayout(this).apply {
            val side = dp(24)
            setPadding(side, dp(8), side, 0)
            addView(layout)
        }
        val dialog = MaterialAlertDialogBuilder(this)
            // On the builder: a dialog that carries a view drops a message set afterwards.
            .setMessage(confirmOf(StoreAgeRule.confirm(account, target)))
            .setView(container)
            .setPositiveButton(R.string.store_age_confirm_change, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            val change = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
            change.isEnabled = false
            field.doAfterTextChanged { change.isEnabled = !it.isNullOrEmpty() }
            change.setOnClickListener {
                val typed = field.text ?: return@setOnClickListener
                if (typed.isEmpty()) return@setOnClickListener
                val password = CharArray(typed.length)
                typed.getChars(0, typed.length, password, 0)
                // Wipe the field so the password doesn't linger.
                typed.clear()
                dialog.dismiss()
                viewModel.change(target, password)
            }
        }
        dialog.show()
    }

    /** The app's usual sign-out: it clears the account's data on the phone. */
    private fun confirmSignOut() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.sign_out_title)
            .setMessage(R.string.sign_out_message)
            .setPositiveButton(R.string.sign_out_confirm) { _, _ ->
                left = true
                logoutOrchestrator.get().logout()
                startActivity(
                    Intent(this, AuthActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
                )
                finish()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** Nothing holds the app now: on to it, through the router. The page boots afresh, reading the account. */
    private fun toApp() {
        if (left) return
        left = true
        RetainedWebView.discard()
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
        finish()
    }

    private fun toSignIn() {
        if (left) return
        left = true
        startActivity(
            Intent(this, AuthActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
        finish()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun titleOf(group: AgeGroup): Int = when (group) {
        AgeGroup.UNDER_13 -> R.string.store_age_title_under_13
        AgeGroup.FROM_13_TO_15 -> R.string.store_age_title_13_15
        else -> R.string.store_age_title_16_17
    }

    private fun changeOf(group: AgeGroup): Int = when (group) {
        AgeGroup.UNDER_13 -> R.string.store_age_change_under_13
        AgeGroup.FROM_13_TO_15 -> R.string.store_age_change_13_15
        else -> R.string.store_age_change_16_17
    }

    private fun confirmOf(confirm: StoreAgeRule.Confirm): Int = when (confirm) {
        StoreAgeRule.Confirm.PARENT_AND_CIRCLES -> R.string.store_age_confirm_parent_and_circles
        StoreAgeRule.Confirm.PARENT_ONLY -> R.string.store_age_confirm_parent
        StoreAgeRule.Confirm.APPROVAL_STAYS -> R.string.store_age_confirm_approval_stays
    }

    companion object {
        /** The held screen asks the store again this often while it's up. */
        const val RECHECK_EVERY_MS = 60_000L

        /** In place of the app: the task's only screen. */
        fun intent(context: Context): Intent =
            Intent(context, StoreAgeActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
    }
}
