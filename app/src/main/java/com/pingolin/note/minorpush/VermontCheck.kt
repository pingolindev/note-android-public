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

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import com.pingolin.note.BuildConfig
import com.pingolin.note.data.remote.api.AuthApi
import com.pingolin.note.domain.repository.NotificationPrefsSync
import com.pingolin.note.service.PinnedNoteService
import com.pingolin.note.storeage.StoreAgeHolds
import com.pingolin.note.util.SessionManager
import com.pingolin.note.worker.PushTokenSyncWorker
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * What one check knows and keeps, behind an interface so the
 * tests answer for it. Kept on the phone: whether the
 * account is a minor, the last answer and when it was asked,
 * and what the last registration said. Never a place.
 */
interface VermontState {
    var minor: Boolean
    var answer: Boolean?
    var checkedAt: Long
    val reported: Boolean?
}

/**
 * One check: is the account a minor (`/auth/me`), and if so, is this device in
 * Vermont (the region Worker's yes or no, at most every 30 minutes). A change
 * is reported by registering push again; the registration carries the answer
 * ([VermontRule.report]). An adult's app never asks the Worker and never
 * sends anything; an account no longer a minor sends "not in Vermont" once.
 * Can't tell (offline): the last answer stands. Never known: not in Vermont.
 */
class VermontEngine(
    private val state: VermontState,
    /** `/auth/me` says a minor (true), an adult (false), or couldn't be read (null). */
    private val readMinor: suspend () -> Boolean?,
    /** The region Worker's answer, or null when it couldn't tell. */
    private val askRegion: suspend () -> Boolean?,
    /** The kinds the minor turned on, read again (`minor_pushes_on`). */
    private val refreshKinds: suspend () -> Unit,
    /** Register push again, so the server hears the answer. */
    private val registerAgain: () -> Unit,
) {
    suspend fun run(force: Boolean, now: Long) {
        val minor = readMinor() ?: state.minor
        state.minor = minor
        if (minor) {
            // Never asked, 30 minutes since, or a clock set back: ask.
            if (force || state.checkedAt == 0L || now - state.checkedAt !in 0 until CHECK_EVERY_MS) {
                askRegion()?.let { answer ->
                    state.answer = answer
                    state.checkedAt = now
                }
            }
            if (state.answer == true) refreshKinds()
        } else if (state.answer != null) {
            // No longer a minor: the answer is forgotten and no longer asked for.
            state.answer = null
            state.checkedAt = 0L
        }
        val report = VermontRule.report(minor, state.answer, state.reported)
        if (report != null && report != state.reported) registerAgain()
    }

    companion object {
        /** The region Worker is asked at most this often. */
        const val CHECK_EVERY_MS = 30L * 60 * 1000
    }
}

/**
 * When the check runs (at sign-in, at each start and return to the
 * foreground, and with the periodic sync), and what follows on this phone: a
 * held reminder or pinned note shows at the next open, and the
 * system's notification permission is asked for a Vermont minor only once a
 * kind is turned on. Runs only for a minor's account; the libre
 * build too.
 */
@Singleton
class VermontCheck @Inject constructor(
    @ApplicationContext private val context: Context,
    private val sessionManager: SessionManager,
    private val authApi: dagger.Lazy<AuthApi>,
    private val okHttp: dagger.Lazy<OkHttpClient>,
    private val prefsSync: dagger.Lazy<NotificationPrefsSync>,
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private var running: Job? = null

    /** When the account was last read outside a sign-in (elapsed time), at most every 30 minutes. */
    private var readAt: Long? = null

    private var started = 0
    private var installed = false

    private val _shellAnswer = MutableStateFlow<Boolean?>(null)

    /** The device's answer the page reads ([MinorPushes.shellVermont]); the open page is told when it changes. */
    val shellAnswer: StateFlow<Boolean?> = _shellAnswer.asStateFlow()

    private val _kindTurnedOn = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** The page turned a kind on: the screen showing it reads the kinds again and asks for the system's permission. */
    val kindTurnedOn: SharedFlow<Unit> = _kindTurnedOn.asSharedFlow()

    /**
     * A message the page posted on the shell's
     * `pingolinNudge` channel: `'notifications'` after a
     * PUT that turned a kind on succeeded. True when it was
     * that one; any other message is the page's `'sync'`.
     */
    fun pageMessage(data: String?): Boolean {
        if (data != PAGE_TURNED_KIND_ON) return false
        _kindTurnedOn.tryEmit(Unit)
        return true
    }

    private val state = object : VermontState {
        override var minor: Boolean
            get() = sessionManager.isMinorAccount()
            set(value) = sessionManager.setMinorAccount(value)
        override var answer: Boolean?
            get() = sessionManager.getVermontAnswer()
            set(value) = sessionManager.setVermontAnswer(value, checkedAt)
        override var checkedAt: Long
            get() = sessionManager.getVermontCheckedAt()
            set(value) = sessionManager.setVermontAnswer(answer, value)
        override val reported: Boolean?
            get() = sessionManager.getVermontReported()
    }

    private val engine = VermontEngine(
        state = state,
        readMinor = ::readMinor,
        askRegion = ::askRegion,
        refreshKinds = { runCatching { prefsSync.get().refresh() } },
        registerAgain = {
            sessionManager.setPushTokenSynced(false)
            PushTokenSyncWorker.schedule(context)
        },
    )

    /** From the Application, once: follows the foreground. */
    fun install(app: Application) {
        if (installed) return
        installed = true
        _shellAnswer.value = MinorPushes.shellVermont(sessionManager)
        // A session's end: nothing it held waits for 06:01 any longer (sign-out clears what was kept).
        scope.launch {
            sessionManager.isLoggedInFlow.collect { signedIn ->
                if (!signedIn) MinorPushes.cancelRelease(context)
                _shellAnswer.value = MinorPushes.shellVermont(sessionManager)
            }
        }
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                if (started++ == 0) onForeground()
            }
            override fun onActivityStopped(activity: Activity) {
                if (started > 0) started--
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    /** A sign-in went through: check now. */
    fun signedIn() {
        readAt = null
        start(force = true)
    }

    /** A dev build's region answer was picked: check now. */
    fun testNow() {
        if (!BuildConfig.STORE_AGE_TEST) return
        readAt = null
        start(force = true)
    }

    /** With the periodic sync (at most every 30 minutes for the Worker). */
    suspend fun fromBackground() = check(force = false)

    /** A minor whose device's last answer is "in Vermont". */
    fun vermontMinor(): Boolean = MinorPushes.vermontMinor(sessionManager)

    /**
     * Whether the usual notification-permission ask may run (not for a Vermont
     * minor: only when a kind is turned on). Waits briefly for a check under
     * way, so a sign-in's first answer counts.
     */
    suspend fun mayAskPermission(waitMs: Long = 5_000L): Boolean {
        running?.let { job -> withTimeoutOrNull(waitMs) { job.join() } }
        return !vermontMinor()
    }

    /**
     * The kinds just turned on that still need the system's permission, for a
     * Vermont minor: each is asked for once. Marked as asked here.
     */
    fun kindsAskingPermission(granted: Boolean): Set<String> {
        if (granted || !vermontMinor()) return emptySet()
        val asked = sessionManager.getMinorPermissionAsked()
        val wanted = sessionManager.getMinorKindsOn() - asked
        if (wanted.isNotEmpty()) sessionManager.setMinorPermissionAsked(asked + wanted)
        return wanted
    }

    private fun onForeground() {
        // The app is open: what was held at night shows now.
        if (sessionManager.isLoggedIn()) {
            MinorPushes.release(context, sessionManager, opened = true) { ctx ->
                if (!StoreAgeHolds.held(ctx, sessionManager.getUserId())) PinnedNoteService.refreshAllPinned(ctx)
            }
        }
        start(force = false)
    }

    private fun start(force: Boolean) {
        if (!sessionManager.isLoggedIn()) return
        running = scope.launch { check(force) }
    }

    private suspend fun check(force: Boolean) = lock.withLock {
        if (!sessionManager.isLoggedIn()) return@withLock
        val now = SystemClock.elapsedRealtime()
        // The account at most every 30 minutes, but at a sign-in.
        if (!force && readAt?.let { now - it < READ_EVERY_MS } == true) return@withLock
        readAt = now
        runCatching { engine.run(force, System.currentTimeMillis()) }
        _shellAnswer.value = MinorPushes.shellVermont(sessionManager)
    }

    private suspend fun readMinor(): Boolean? = runCatching {
        val response = authApi.get().getCurrentUser()
        val user = response.body()?.data
        if (response.isSuccessful && user != null) user.minor != null else null
    }.getOrNull()

    /** One yes or no from the region Worker; no credentials and no phone model sent. */
    private suspend fun askRegion(): Boolean? = kotlinx.coroutines.withContext(Dispatchers.IO) { askRegionNow() }

    private fun askRegionNow(): Boolean? = runCatching {
        // Dev builds may ask the dev Worker to pretend (StoreAgeTestScenario.regionPretend).
        val pretend = com.pingolin.note.storeage.StoreAgeTestScenario.regionPretend(context)
        val url = if (pretend != null) "${BuildConfig.REGION_URL}?pretend=$pretend" else BuildConfig.REGION_URL
        val request = Request.Builder()
            .url(url)
            .header("Cache-Control", "no-store")
            .header("X-Pingolin-Anon", "1")
            .get()
            .build()
        okHttp.get().newCall(request).execute().use { response ->
            if (!response.isSuccessful) return@use null
            val body = response.body.string()
            val json = com.google.gson.JsonParser.parseString(body).asJsonObject
            json.get("vermont")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean
        }
    }.getOrNull()

    companion object {
        /** The account is read outside a sign-in at most this often, like the Worker. */
        private const val READ_EVERY_MS = 30L * 60 * 1000

        /** What the page posts on `pingolinNudge` after it turned a kind on (note/ui lib/vermont.ts). */
        const val PAGE_TURNED_KIND_ON = "notifications"
    }
}
