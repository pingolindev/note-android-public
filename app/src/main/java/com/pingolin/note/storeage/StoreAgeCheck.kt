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
import android.app.Application
import android.content.Context
import android.os.Bundle
import com.pingolin.note.BuildConfig
import com.pingolin.note.data.remote.api.AuthApi
import com.pingolin.note.data.remote.dto.MinorDto
import com.pingolin.note.data.remote.dto.StoreInstallRequest
import com.pingolin.note.util.AccountIds
import com.pingolin.note.util.SessionManager
import dagger.hilt.android.qualifiers.ApplicationContext
import java.lang.ref.WeakReference
import java.time.OffsetDateTime
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Store age checks for this app (Texas SB 2420, California AB 1043,
 * Utah and Louisiana from 2027): when to ask the store for the
 * person's age range, and the screen that takes the place of the
 * notes when the store says younger than the account's group, or when
 * a parent hasn't approved the latest change. Those holds are marks
 * that outlast the process ([StoreAgeMarks]); while one stands,
 * background work and push wakes do nothing either ([StoreAgeHolds]).
 *
 * Asked only in the foreground, from an Activity ([Host]): never from a widget,
 * a receiver or a worker. The router ([com.pingolin.note.ui.MainActivity])
 * waits briefly for a check due at a launch or a sign-in, so the notes don't
 * show before it; a check due on a return to the foreground runs from the
 * screen in front; the held screen asks again at each open and every minute
 * while it's up. The libre build never asks ([StoreAgeSource.asks]), and then
 * none of this is installed.
 */
@Singleton
class StoreAgeCheck @Inject constructor(
    @ApplicationContext private val context: Context,
    private val source: StoreAgeSource,
    private val authApi: dagger.Lazy<AuthApi>,
    private val sessionManager: SessionManager,
) {

    /** A screen the store may be asked from when it comes to the front. */
    interface Host

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val marks = FileStoreAgeMarks.of(context)

    private val accountApi = AuthAccount(authApi)

    private val engine = StoreAgeEngine(
        source = source,
        account = accountApi,
        marks = marks,
        currentUser = { if (sessionManager.isLoggedIn()) sessionManager.getUserId() else null },
        background = scope,
        testChanges = { StoreAgeTestScenario.changes(context) },
    )

    /** When the account was last read outside a check (elapsed time), for `store_install_wanted`. */
    private var accountReadAt: Long? = null

    /** What holds the app in place of the notes; null: nothing. */
    val hold: StateFlow<StoreAgeHold?> get() = engine.hold

    private val _checking = MutableStateFlow(false)

    /** A check is running now. */
    val checking: StateFlow<Boolean> = _checking.asStateFlow()

    private var running: Job? = null
    private var resumed: WeakReference<Activity>? = null
    private var started = 0
    private var sawFirstStart = false
    private var installed = false

    /** From the Application, once: follows the app's foreground and the session. */
    fun install(app: Application) {
        if (!source.asks || installed) return
        installed = true
        engine.refresh()
        app.registerActivityLifecycleCallbacks(callbacks)
        scope.launch {
            sessionManager.isLoggedInFlow.collect { signedIn ->
                // A session's end (a sign-out, a refused refresh) lets go of what was the account's.
                if (signedIn) engine.refresh() else engine.signedOut()
            }
        }
        scope.launch {
            var before: Boolean? = null
            engine.hold.map { it != null }.distinctUntilChanged().collect { held ->
                if (before != null || held) outsideTheApp(app, held)
                before = held
            }
        }
    }

    /**
     * What shows of the app outside its screens follows the hold: while it
     * holds, the widgets show the app's name only and the pinned notes in the
     * shade leave it; once it ends, the widgets show the notes again and the
     * pinned notes it took away come back. A hold ends in the foreground (a
     * check from a screen, the app in use) or at a sign-out, where nothing
     * is put back.
     */
    private fun outsideTheApp(context: Context, held: Boolean) {
        runCatching { com.pingolin.note.widget.WidgetUpdateHelper.notifyDataChanged(context) }
        if (held) {
            if (com.pingolin.note.service.PinnedNoteService.hideAllPinned(context)) {
                sessionManager.setPinnedHiddenForStoreAge(true)
            }
        } else if (sessionManager.isLoggedIn() && sessionManager.isPinnedHiddenForStoreAge()) {
            sessionManager.setPinnedHiddenForStoreAge(false)
            com.pingolin.note.service.PinnedNoteService.refreshAllPinned(context)
        }
    }

    /** Something holds the app now: the age screen's mark for this account, or a change waiting. */
    fun holds(): Boolean = engine.hold.value != null

    /** A parent hasn't approved the latest change: held whoever is signed in, or nobody. */
    fun changeHeld(): Boolean = source.asks && marks.changeHold() != null

    /**
     * The held screen asks again, from [host] (at each open, and every minute
     * while it's up), and waits for that ask's answer. A check already running
     * is waited for first, then this one runs.
     */
    suspend fun recheck(host: Activity) {
        if (!source.asks) return
        engine.recheckPending = true
        while (engine.recheckPending) {
            val job = start(host) ?: return
            job.join()
        }
    }

    /** A sign-in went through (T2): the router checks before the notes open. */
    fun signedIn() {
        if (source.asks) engine.signInPending = true
    }

    /** A check the router waits for is due: the first launch, a sign-in, a year since the last ask, a change. */
    fun dueAtEntry(): Boolean = source.asks && engine.dueAtEntry()

    /**
     * Run the check due now from [host] and wait for it, at most [waitMs]. A
     * check that takes longer goes on; its hold, if any, is shown when it ends.
     */
    suspend fun checkFrom(host: Activity, waitMs: Long) {
        withTimeoutOrNull(waitMs) {
            // A check that comes due while another ends (a sign-in during the
            // first launch's ask) is waited for too. Each run takes its triggers,
            // so this ends.
            while (true) {
                val job = start(host) ?: break
                job.join()
            }
        }
    }

    /** Start the check due now from [host], if one is; true when one is running. */
    fun startIfDue(host: Activity): Boolean = start(host) != null

    /** The change on the age screen succeeded: [minor] is what auth says now. The mark goes. */
    fun accountChanged(minor: MinorDto?) = engine.accountChanged(minor)

    /** A dev build's test answer was picked: ask now, from [host]. */
    fun testNow(host: Activity) {
        if (!BuildConfig.STORE_AGE_TEST || !source.asks) return
        engine.testPending = true
        start(host)
    }

    private fun start(host: Activity): Job? {
        running?.takeIf { it.isActive }?.let { return it }
        if (host.isFinishing || host.isDestroyed) return null
        val due = engine.due()
        if (due.isEmpty()) return null
        _checking.value = true
        val job = scope.launch {
            try {
                engine.run(host, due)
            } finally {
                _checking.value = false
            }
        }
        running = job
        // Something may have come due meanwhile (a sign-in during the ask).
        job.invokeOnCompletion { scope.launch { resumedHost()?.let { start(it) } } }
        return job
    }

    private fun resumedHost(): Activity? =
        resumed?.get()?.takeIf { it is Host && !it.isFinishing && !it.isDestroyed }

    /**
     * At a launch or a return to the foreground: auth's list of changes (T4),
     * and the account, at most every 30 minutes, for whether auth now wants
     * this install's store id (`store_install_wanted`). What comes due runs from
     * the screen in front.
     */
    private fun lookAtAuth() {
        if (!sessionManager.isLoggedIn()) return
        scope.launch {
            var due = engine.refreshChangesIfStale()
            val now = android.os.SystemClock.elapsedRealtime()
            if (accountReadAt?.let { now - it < ACCOUNT_READ_EVERY_MS } != true) {
                accountApi.read()?.let { read ->
                    accountReadAt = now
                    engine.accountSeen(read)
                    due = true
                }
            }
            if (due) resumedHost()?.let { start(it) }
        }
    }

    private val callbacks = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityStarted(activity: Activity) {
            if (started++ == 0) {
                // The process start is the first foreground; each later return is another.
                if (sawFirstStart) engine.foregroundPending = true else sawFirstStart = true
                lookAtAuth()
            }
        }

        override fun onActivityStopped(activity: Activity) {
            if (started > 0) started--
        }

        override fun onActivityResumed(activity: Activity) {
            resumed = WeakReference(activity)
            if (activity is Host) start(activity)
        }

        override fun onActivityPaused(activity: Activity) {
            if (resumed?.get() === activity) resumed = null
        }

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
        override fun onActivityDestroyed(activity: Activity) {}
    }

    /**
     * What a check reads from auth, through the app's own client. Off the main
     * thread: the first call builds the client, which a launch must not wait on.
     */
    private class AuthAccount(private val authApi: dagger.Lazy<AuthApi>) : StoreAgeAccount {

        override suspend fun read(): AccountRead? = withContext(Dispatchers.IO) {
            runCatching {
                val response = authApi.get().getCurrentUser()
                val user = response.body()?.data
                if (!response.isSuccessful || user == null) {
                    null
                } else {
                    AccountIds.canonical(user.id)?.let { AccountRead(it, user.minor) }
                }
            }.getOrNull()
        }

        override suspend fun changes(): List<SignificantChange>? = withContext(Dispatchers.IO) {
            runCatching {
                val response = authApi.get().getAuthConfig()
                val body = response.body()
                if (!response.isSuccessful || body == null) {
                    null
                } else {
                    body.significantChanges.orEmpty().mapNotNull { change ->
                        val at = change.effectiveAt
                            ?.let { runCatching { OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull() }
                            ?: return@mapNotNull null
                        SignificantChange(change.id.orEmpty(), at)
                    }
                }
            }.getOrNull()
        }

        override suspend fun sendInstall(installId: String): InstallSent = withContext(Dispatchers.IO) {
            // Best effort: anything but "kept" leaves nothing on the phone, and a later check sends it again.
            runCatching {
                val response = authApi.get().storeInstall(StoreInstallRequest(PLATFORM, installId))
                if (response.isSuccessful && response.body()?.data?.kept == true) InstallSent.KEPT else InstallSent.NOT_KEPT
            }.getOrDefault(InstallSent.NOT_KEPT)
        }
    }

    private companion object {
        /** The store an Android build asks. */
        const val PLATFORM = "google"

        /** The account is read outside a check at most this often. */
        const val ACCOUNT_READ_EVERY_MS = 30L * 60 * 1000
    }
}
