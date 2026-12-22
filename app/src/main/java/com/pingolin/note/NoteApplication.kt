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

package com.pingolin.note

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.appcompat.app.AppCompatDelegate
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.pingolin.note.service.PinnedNoteService
import com.pingolin.note.ui.web.AuthMePrefetch
import com.pingolin.note.util.CompromisedKeyTrustProvider
import com.pingolin.note.util.CrashReporter
import com.pingolin.note.util.SessionManager
import com.pingolin.note.worker.SyncWorker
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject
import kotlinx.coroutines.launch

@HiltAndroidApp
class NoteApplication : Application(), Configuration.Provider {

    @Inject
    lateinit var crashReporter: CrashReporter

    /** Needed at process start for [applyTheme] only, see the comment there. */
    @Inject
    lateinit var sessionManager: SessionManager

    /** Asked only for the vault key v2 reading (VaultV2Writes), so built only then. */
    @Inject
    lateinit var authApi: dagger.Lazy<com.pingolin.note.data.remote.api.AuthApi>

    private val appScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)

    /** The API client's trust, for AuthMePrefetch's own connection (CompromisedKeys). */
    @Inject
    lateinit var compromisedKeyTrust: com.pingolin.note.util.CompromisedKeyTrustManager

    @Inject
    lateinit var connectivityMonitor: com.pingolin.note.util.ConnectivityMonitor

    /** Store age checks: follows the foreground and the session from process start (storeage/). */
    @Inject
    lateinit var storeAgeCheck: com.pingolin.note.storeage.StoreAgeCheck

    /** A minor's notifications on a device in Vermont (minorpush/): from process start. */
    @Inject
    lateinit var vermontCheck: com.pingolin.note.minorpush.VermontCheck

    /** Required so WorkManager can construct `@HiltWorker` workers like
     *  SyncWorker (which has an `@AssistedInject` constructor pulling
     *  SyncRepository from the Hilt graph). Without this factory
     *  WorkManager falls back to the default reflective constructor
     *  lookup and dies with NoSuchMethodException on every scheduled
     *  sync attempt. */
    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    /**
     * The process's default trust, refusing paths through compromised keys, goes in before anything asks for
     * one: the editor's WebView reads the default (CompromisedKeyTrustProvider).
     */
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        CompromisedKeyTrustProvider.install(base.noBackupFilesDir, debug = BuildConfig.DEBUG)
    }

    override fun onCreate() {
        super.onCreate()

        // Note vault key v2 (post-quantum reader): native reads under the current vault key try
        // the v2 derived from the stored root next.
        com.pingolin.note.collab.VaultV2.session = { sessionManager.getMasterKey() to sessionManager.getPqRoot() }
        // And native writes under the vault key go under v2 once every session of the account
        // reads it, as Note web decides (VaultV2Writes): a reading of GET /auth/me's pq_reads for
        // this account, asked for when the one held is missing or older than ten minutes.
        com.pingolin.note.collab.VaultV2Writes.scope = appScope
        com.pingolin.note.collab.VaultV2Writes.fetchNoteReads = {
            val me = sessionManager.getUserId()
            val r = authApi.get().getCurrentUser()
            val user = if (r.isSuccessful) r.body()?.data else null
            if (me != null && user != null && user.id.equals(me, ignoreCase = true)) user.pqReads?.note else null
        }
        if (sessionManager.isLoggedIn()) com.pingolin.note.collab.VaultV2Writes.refresh()

        // The session's post-quantum readiness, said again at each start: an update may have
        // brought a bit it has not reported yet (such as bit 32), and sign-in alone would leave a
        // long-lived session without it. Only with the root; bits only grow within a session. In
        // the background, bounded and non-fatal.
        if (sessionManager.isLoggedIn() && sessionManager.getPqRoot() != null) {
            appScope.launch {
                val reads = com.pingolin.note.collab.PqWriters.pqReadsToReport(
                    holdsRoot = true, writersOn = com.pingolin.note.collab.PqWriters.enabled(),
                )
                runCatching {
                    kotlinx.coroutines.withTimeoutOrNull(3_000L) {
                        authApi.get().reportPqReads(com.pingolin.note.data.remote.dto.PqReadsRequest(reads, "note-app"))
                    }
                }
            }
        }

        // Whole-app background detection for the app lock. When the
        // count of started activities drops to zero the app truly
        // left the foreground: clear the in-memory "lock already
        // passed" flag (see SessionManager. requiresAppLockAuth) and
        // stamp the background time for the timeout modes. A
        // per-activity onStop cannot do this, during the unlocked
        // MainActivity -> WebAppActivity handoff the outgoing
        // activity's onStop fires after the new one's onStart, and
        // treating that blip as "backgrounded" re-locks an app the
        // user is looking at.
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            private var started = 0
            override fun onActivityStarted(activity: android.app.Activity) {
                started++
            }
            override fun onActivityStopped(activity: android.app.Activity) {
                started--
                if (started == 0 && sessionManager.isAppLockEnabled()) {
                    sessionManager.clearAppLockPassed()
                    sessionManager.recordBackgroundTime()
                }
            }
            override fun onActivityCreated(a: android.app.Activity, b: android.os.Bundle?) {}
            override fun onActivityResumed(a: android.app.Activity) {}
            override fun onActivityPaused(a: android.app.Activity) {}
            override fun onActivitySaveInstanceState(a: android.app.Activity, b: android.os.Bundle) {}
            override fun onActivityDestroyed(a: android.app.Activity) {}
        })

        // Store age checks (storeage/): before any Activity starts, so the
        // first launch and every return to the foreground are seen. A libre build
        // never asks, and installs nothing.
        storeAgeCheck.install(this)
        vermontCheck.install(this)

        // startsWith, not ==: two flavor dimensions make FLAVOR "devGms"/"devLibre".
        if (BuildConfig.FLAVOR.startsWith("dev")) {
            // Dev builds only: the in-app document becomes inspectable from
            // chrome://inspect (and the DevTools protocol over adb). Page
            // state in the retained document is otherwise unreachable from
            // logcat, including in the dev-flavor RELEASE build.
            android.webkit.WebView.setWebContentsDebuggingEnabled(true)
        }

        // The night mode must be set here and not from an Activity's
        // onCreate.
        //
        // AppCompatActivity bakes the night mode into its resources in
        // attachBaseContext, reading whatever AppCompatDelegate's
        // static holds at that instant. An Activity that sets it from
        // its own onCreate has already attached with the system's
        // night mode, so when the stored theme disagrees,
        // AppCompatDelegateImpl.updateAppConfiguration sees the uiMode
        // bit change and calls ActivityCompat.recreate(), a whole
        // second MainActivity construction, ~231ms after the first and
        // ~45ms after first frame (two wm_on_create_called for one
        // token). Called from here the active-delegate set is still
        // empty (in appcompat 1.7.1, addActiveDelegate has exactly one
        // caller, AppCompatDelegateImpl.onCreate), so this cannot
        // recreate anything, it only sets the static every later
        // attachBaseContext reads.
        //
        // It also has to be process-wide for correctness: a process
        // can cold-start into WebAppActivity,
        // LockScreenCaptureActivity or the widget config, and each of
        // them must follow the user's theme too.
        applyTheme()

        // UniFFI Rust crypto SDK. Stays here: the first Activity's injection
        // needs CryptoManager on the main thread anyway, so deferring this only
        // moves the same dlopen a few hundred ms later onto the same thread.
        System.loadLibrary("pingolin_mobile")
        // SQLCipher's load and its pool cap live in SqlCipherNative,
        // which NoteDatabase.create() calls, not here: here it would be a
        // 5MB dlopen on the main thread of every launch, for a database
        // that nothing opens until the sync runs, off-Main and much later.
        // SqlCipherNative also keeps the pool cap attached to the load, so
        // the "must be set before the first OPEN" ordering cannot be
        // broken by a reorder.

        // Initialize crash reporting. Respects the user's stored opt-in
        // (CrashReporter is opt-in / disabled by default); must not force-
        // enable, which would silently revert a Settings opt-out on every
        // launch and write PREF_CRASH_REPORTING_ENABLED=true behind the
        // user's back.
        crashReporter.initialize()

        // Create notification channels early (before any notifications are posted)
        createNotificationChannels()

        // An install upgraded from a build that ran the persistent
        // capture foreground service (the widget/tile replace it) can
        // hold an orphaned ongoing notification (id 1,
        // FOREGROUND_SERVICE | NO_CLEAR) that nothing else cancels, so
        // it sticks until reboot. Cancel it and drop the dead
        // "quick_capture" channel so it stops showing in the app's
        // notification settings. No-op on fresh installs.
        runCatching {
            val nm = getSystemService(NotificationManager::class.java)
            nm.cancel(LEGACY_CAPTURE_NOTIFICATION_ID)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                nm.deleteNotificationChannel(LEGACY_CAPTURE_CHANNEL)
            }
        }

        // NO SyncWorker enqueue here. This app removes
        // WorkManagerInitializer from androidx.startup (so it can supply a
        // Hilt worker factory), which makes the first WorkManager.getInstance
        // in a process run the whole on-demand initialization inline on the
        // calling thread, here, the main thread, during Application.onCreate.
        // The periodic work is unique+KEEP and survives process death, and it
        // is re-armed off-Main from MainActivity on every entry to the main
        // screen (the path an account switch takes after the wipe cancels it)
        // and from BootReceiver after a reboot. Nothing needs it here.

        // The one refresher reads the page's cookie jar before it picks a
        // refresh token (a later pair of the session there is adopted, never
        // the session's older refresh token sent: the account portal
        // refreshes in the page). From process start, not only once the note
        // screen opens: the sync queued just below, a periodic one in a
        // process that never shows the page, and any refresh behind the app
        // lock come first. Posted to main, so CookieManager starts after this
        // onCreate, never in it; a refresh asking before then waits for it,
        // briefly (PageSessionJar).
        com.pingolin.note.util.PageSessionJar.expectInstall()
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            com.pingolin.note.ui.web.WebAppActivity.installPageSessionJar()
        }

        // Start watching connectivity so we can fire an expedited sync
        // the moment Wi-Fi/cellular comes back. Without this the user
        // sometimes waits up to 15 minutes (periodic worker tick) for
        // an edit made offline to actually push.
        connectivityMonitor.start()

        // The one API call that blocks rendering, issued before the
        // WebView can.
        //
        // (The web app's document needs no prefetch: it is served from
        // the APK, instantly, so there is no round trip to hide, see
        // WebAppAssets.)
        //
        // Gated on being signed in, because a signed-out launch goes to
        // AuthActivity and would never use it.
        if (sessionManager.isLoggedIn()) {
            // The web editor's App.tsx gates the router outlet on
            // checkAuth() resolving, so the notes list cannot
            // paint until /auth/me returns. The page already fires
            // it as early as it can, before `await initCrypto()`,
            // but that is still behind the document, the entry
            // chunk and Solid's boot: as measured, it leaves
            // at ~420ms and lands at ~730-945ms, roughly 310ms of
            // a ~780ms chain, all of it serial.
            //
            // Same request, issued here instead, overlapping the
            // provider load and both Activities. Credentialed, so
            // AuthMePrefetch keys the result to this token and
            // re-checks it before serving.
            //
            // Not with a token the cold open refreshes before the page
            // loads (expired, about to be, or unreadable: ColdOpenSession):
            // it could only 401, and an answer for it would never be
            // served, since take() checks the token.
            sessionManager.getAccessToken()
                ?.takeUnless { com.pingolin.note.util.AccessTokenExpiry.needsRefresh(it, System.currentTimeMillis() / 1000) }
                ?.let { token ->
                    AuthMePrefetch.start(BuildConfig.NOTE_API_BASE_URL, token, "PingolinNoteShell", compromisedKeyTrust.socketFactory(), com.pingolin.note.util.ScreenLanguage.tag(this))
                }
        }
    }

    private fun applyTheme() {
        when (sessionManager.getTheme()) {
            SessionManager.THEME_LIGHT ->
                AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO)
            SessionManager.THEME_DARK ->
                AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
            else ->
                AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
        }
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)

            // Canonical definition of `note_reminders`. ReminderReceiver has a
            // create-if-absent safety net for the case where an alarm beats
            // this; it must never re-create the channel, because name and
            // description are mutable through createNotificationChannel and a
            // second definition would make the label in Android's settings flip
            // between two spellings depending on which ran last.
            val reminderChannel = NotificationChannel(
                "note_reminders",
                getString(R.string.notification_channel_reminders),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = getString(R.string.notification_channel_reminders_description)
                enableVibration(true)
            }

            val syncChannel = NotificationChannel(
                "note_sync", getString(R.string.notification_channel_sync),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notification_channel_sync_description)
                setShowBadge(false)
            }

            val pinnedChannel = NotificationChannel(
                PinnedNoteService.CHANNEL_PINNED_NOTES, getString(R.string.notification_channel_pinned),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notification_channel_pinned_description)
                // Redact on the lock screen: a pinned note carries a decrypted
                // title + preview, which must stay behind the keyguard / App
                // Lock. VISIBILITY_PRIVATE shows a placeholder until unlock.
                // (An explicit public here would override the per-notification
                // VISIBILITY_PRIVATE and leak the content.)
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                setShowBadge(false)
            }

            manager.createNotificationChannels(listOf(reminderChannel, syncChannel, pinnedChannel))
        }
    }

    /**
     * The retained WebView is the only unbounded memory this process holds by
     * design, a booted SPA plus its renderer, kept so note opens are a route
     * change instead of a 2-second boot. TRIM_MEMORY_BACKGROUND is the level
     * that arrives once the process is on the LRU kill list, so nothing is on
     * screen: discard the WebView there and the next open pays one full boot,
     * which beats the process being killed outright. Deliberately NOT hooked
     * at the RUNNING_* levels, those fire while the user is looking at the
     * app, and throwing the document away mid-session would cost them a full
     * boot on their next open. discardIfUnheld is a no-op while any Activity
     * holds the WebView, which also covers a stopped-but-alive editor.
     */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_BACKGROUND) {
            com.pingolin.note.ui.web.RetainedWebView.discardIfUnheld()
        }
    }

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setMinimumLoggingLevel(android.util.Log.INFO)
            .setWorkerFactory(workerFactory)
            .build()

    private companion object {
        // Notification id + channel of the retired capture service, kept only
        // so an updated install can clean up its orphaned notification.
        const val LEGACY_CAPTURE_NOTIFICATION_ID = 1
        const val LEGACY_CAPTURE_CHANNEL = "quick_capture"
    }
}
