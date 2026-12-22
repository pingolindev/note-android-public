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

package com.pingolin.note.ui.web

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.MediaStore
import androidx.core.content.FileProvider
import android.net.Uri
import androidx.core.net.toUri
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.widget.FrameLayout
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.ValueCallback
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import android.webkit.WebView
import android.webkit.WebViewClient
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import androidx.activity.OnBackPressedCallback
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.IntentSenderRequest
import androidx.appcompat.app.AppCompatActivity
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.pingolin.note.BuildConfig
import com.pingolin.note.R
import com.pingolin.note.util.CompromisedKeyTrustProvider
import com.pingolin.note.util.SessionManager
import dagger.hilt.android.AndroidEntryPoint
import uniffi.pingolin_mobile.CryptoManager
import javax.inject.Inject

/**
 * Hosts the Note web editor in a WebView.
 *
 * Why: CodeMirror 6 virtualises (measured flat at ~16ms/keystroke from 300 to
 * 20,000 lines on a slow phone), so the editor stays responsive on large notes.
 *
 * ## The session bridge
 *
 * Native talks to the API with `Authorization: Bearer`; the web app uses
 * cookies. They are the same credentials: the auth server puts the very JWT
 * this app already holds into the `auth_token` cookie, and `/auth/refresh`
 * accepts the refresh token from either the `X-Refresh-Token` header (mobile)
 * or the `refresh_token` cookie (web). So the bridge is just: copy what
 * [SessionManager] already has into the WebView's cookie jar. No second login,
 * no backend change.
 *
 * `COOKIE_DOMAIN` is `.pingolindev.com` / `.pingolin.com`, so one cookie also
 * authenticates `account.`, which is what lets the E2EE client-key handoff
 * (`#ck=`) complete without the user logging in again.
 */
@AndroidEntryPoint
class WebAppActivity : AppCompatActivity(), com.pingolin.note.storeage.StoreAgeCheck.Host {

    @Inject lateinit var sessionManager: SessionManager

    /** Store age checks: its screen takes this one's place when it holds the app. */
    @Inject lateinit var storeAgeCheck: com.pingolin.note.storeage.StoreAgeCheck

    /** A minor's device in Vermont: no permission ask but for a kind turned on. */
    @Inject lateinit var vermontCheck: com.pingolin.note.minorpush.VermontCheck
    @Inject lateinit var pushRegistrar: com.pingolin.note.util.PushRegistrar
    /**
     * Lazy on purpose: these five are the launch stall.
     *
     * Hilt injects fields eagerly, on the first statement of onCreate
     * (`super.onCreate` dispatches the OnContextAvailableListener), so every
     * one of these would be constructed before this activity's own body runs.
     * Between them they drag in five `EncryptedSharedPreferences` opens:
     * `logoutOrchestrator` alone reaches SyncRepository, LocalDataWiper,
     * NoteDatabase, the retired-content-key store and the pending-push store;
     * each open is two keyset unwraps through the Keystore. Measured eager
     * on a slow phone: 42 TEE `begin req` ops across the launch, ~223ms of them on
     * the main thread here, before a single line of onCreate ran.
     *
     * Every one has exactly one use site, none of them on the first frame:
     * logout is a dialog button, the rest are background warm-up. `Lazy.get()`
     * defers the construction (and therefore the Keystore work) to that site.
     * Keep them lazy; a `.get()` on the main thread here silently brings the
     * stall back.
     */
    @Inject lateinit var logoutOrchestrator: dagger.Lazy<com.pingolin.note.domain.repository.LogoutOrchestrator>
    @Inject lateinit var quotaManager: dagger.Lazy<com.pingolin.note.domain.repository.QuotaManager>
    @Inject lateinit var senderKeyPinStore: dagger.Lazy<com.pingolin.note.util.SenderKeyPinStore>
    @Inject lateinit var noteGenFloorStore: dagger.Lazy<com.pingolin.note.util.NoteGenFloorStore>
    @Inject lateinit var keptWebTrustStore: com.pingolin.note.util.KeptWebTrustStore
    @Inject lateinit var notificationPrefsSync: dagger.Lazy<com.pingolin.note.domain.repository.NotificationPrefsSync>

    @Inject lateinit var cryptoManager: CryptoManager
    @Inject lateinit var identityRecheck: dagger.Lazy<com.pingolin.note.domain.repository.IdentityRecheck>

    /** The one refresher of the stored session: a cold open on a stale token refreshes through it
     *  before the page loads ([ColdOpenSession]). Lazy, like the rest: only that open needs it. */
    @Inject lateinit var tokenAuthenticator: dagger.Lazy<com.pingolin.note.util.TokenAuthenticator>
    @Inject lateinit var okHttpClient: dagger.Lazy<okhttp3.OkHttpClient>

    /** The page load a cold open holds while its stale session is refreshed ([ColdOpenSession]). */
    private val heldLoad = HeldLoad()

    /** The sign-in this screen leaves for, once ([SignInOnce]): toNativeSignIn and the page's
     *  sign-out both ask it. */
    private val signInOnce = SignInOnce()

    /**
     * The page's API requests go out on a good session ([PageSession]): a jar refreshed in the page
     * adopted, a stale stored token refreshed through the one refresher, and the cookie jar kept up
     * with the stored token. Run on the WebView's IO thread, from shouldInterceptRequest; the main
     * thread is only ever asked to show the native sign-in.
     */
    private val pageSession: PageSession by lazy {
        shellPageSession(sessionManager, tokenAuthenticator, signIn = { runOnUiThread { toNativeSignIn() } })
    }

    private lateinit var web: WebView

    /** The screen's root: the page, and the retry screen over it when it shows ([PageSignIn]). */
    private lateinit var shellRoot: FrameLayout

    /** The app's check after the page went for the account site's sign-in is out ([PageSignIn]). */
    private var checkingPageSignIn = false

    /** When the page was loaded again after going there on a live session ([PageSignIn.Step.RELOAD]). */
    private val pageSignInReloads = ArrayDeque<Long>()

    /** The retry screen over the page, once it has shown. */
    private var retryView: android.view.View? = null

    private val shellServer: WebAppShellServer by lazy { shellServerFor(this) }

    /** elapsedRealtime when a full document load began; 0 when none is in flight. */
    private var loadStartedAt = 0L

    /** elapsedRealtime at onCreate, so the in-document route can be timed from the tap. */
    private var createdAt = 0L

    /**
     * The web page's <input type=file> callback, held while the system picker
     * is up. MUST always be answered (with null on cancel) or the WebView
     * never delivers another file chooser to this document: attachment add
     * and import would silently stop working, with no error.
     */
    private var pendingFileChooser: ValueCallback<Array<Uri>>? = null
    /** Where the camera was asked to put a photo for the open chooser: the file and its uri. */
    private var pendingCamera: Pair<java.io.File, Uri>? = null

    /**
     * The document scanner's answer (DocumentScan, gms builds): its pages are
     * shrunk and written as one PDF (ScanPages, ScanPdf), kept like a shared
     * file, and its batch handed to the waiting scan (DocumentScanBroker); off
     * the main thread and not tied to this activity, which may be gone by the
     * time that ends.
     */
    private val scanLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        if (result.resultCode != RESULT_OK) {
            DocumentScanBroker.finish(ScanResult.Cancelled)
            return@registerForActivityResult
        }
        val pages = DocumentScan.pagesOf(result.data)
        if (pages.isEmpty()) {
            DocumentScanBroker.finish(ScanResult.Failed)
            return@registerForActivityResult
        }
        val name = DocumentScanBroker.fileName(java.util.Date())
        val resolver = applicationContext.contentResolver
        val home = java.io.File(applicationContext.filesDir, "shared-in")
        kotlin.concurrent.thread(name = "scan-keep") {
            val batch = runCatching {
                // A page at a time: only one page's pixels in memory.
                val shrunk = pages.map { ScanPages.shrink(resolver, it) ?: error("a page did not read") }
                val pdf = ScanPdf.write(shrunk)
                SharedInStore(home).keep(listOf(SharedInStore.Source(name, "application/pdf") { pdf.inputStream() }))
            }.onFailure { Log.w(TAG, "scan not kept", it) }.getOrNull()
            DocumentScanBroker.finish(if (batch != null) ScanResult.Scanned(batch) else ScanResult.Failed)
        }
    }

    /**
     * Opens the scanner for the page (DocumentScanBroker.starter): any thread. Google's scanner only once the person
     * has allowed it (ScanConsent): the first scan asks, and Not now (or no answer) is a cancelled scan.
     */
    private val scanStarter: () -> Boolean = starter@{
        if (isFinishing || isDestroyed || !DocumentScan.isAvailable(this)) return@starter false
        runOnUiThread {
            if (ScanConsent.allowed(this)) {
                openScanner()
            } else {
                ScanConsent.ask(
                    this,
                    onAnswer = { allowed ->
                        if (allowed) openScanner() else DocumentScanBroker.finish(ScanResult.Cancelled)
                        refreshDeviceStateInPlace()
                    },
                    onDismissed = { DocumentScanBroker.finish(ScanResult.Cancelled) },
                )
            }
        }
        true
    }

    /** Google's scanner, allowed (scanStarter). */
    private fun openScanner() {
        DocumentScan.start(
            this,
            { sender ->
                runCatching { scanLauncher.launch(IntentSenderRequest.Builder(sender).build()) }
                    .onFailure {
                        Log.w(TAG, "scanner did not open", it)
                        DocumentScanBroker.finish(ScanResult.Failed)
                    }
            },
            { e ->
                Log.w(TAG, "scanner unavailable", e)
                DocumentScanBroker.finish(ScanResult.Failed)
            },
        )
    }

    /** The scanner's row value (WebAppDeviceState): its consent, or null where there is no scanner. */
    private fun scannerState(): Boolean? = if (DocumentScan.isAvailable(this)) ScanConsent.allowed(this) else null

    /** The page's microphone request, waiting for Android's RECORD_AUDIO answer. */
    private var pendingMic: PermissionRequest? = null

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val request = pendingMic ?: return@registerForActivityResult
        pendingMic = null
        if (granted) request.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE)) else request.deny()
    }

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val cb = pendingFileChooser
        pendingFileChooser = null
        val photo = pendingCamera
        pendingCamera = null
        if (cb == null) return@registerForActivityResult
        val data = result.data
        val clip = data?.clipData
        val uris: Array<Uri>? = when {
            result.resultCode != RESULT_OK -> null
            clip != null -> Array(clip.itemCount) { clip.getItemAt(it).uri }
            data?.data != null -> arrayOf(data.data!!)
            // The camera answers with no file: it wrote the photo where it was told.
            photo != null && photo.first.length() > 0 -> arrayOf(photo.second)
            else -> null
        }
        // A photo not taken (or not chosen) leaves nothing behind.
        if (photo != null && uris?.contains(photo.second) != true) photo.first.delete()
        cb.onReceiveValue(uris)
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        createdAt = SystemClock.elapsedRealtime()

        // Screenshot protection: secure by default, and this is the Activity
        // that actually shows the note body: without the flag the note content
        // would be capturable by screenshot and live in the recents thumbnail.
        //
        // Every other note-bearing screen sets it too (MainActivity,
        // AuthActivity, LockScreenCaptureActivity, SingleNoteConfigActivity).
        if (sessionManager.isBlockScreenshotsEnabled()) {
            window.setFlags(
                android.view.WindowManager.LayoutParams.FLAG_SECURE,
                android.view.WindowManager.LayoutParams.FLAG_SECURE,
            )
        }

        // Never open the notes without this device's keys. The page
        // cannot read a single note without the vault key, nothing
        // shared with this account opens without the sharing key, and
        // a keyless page could mint a throwaway vault key and re-key
        // notes under it. A session like that comes from a sign-in
        // whose key bootstrap failed, so the one remedy is to sign in
        // again, which derives the keys. Dropping the tokens first
        // stops the router sending the next launch straight back here.
        if (sessionManager.getMasterKey().isNullOrEmpty() || sessionManager.getSharingPrivateKey().isNullOrEmpty()) {
            Log.w(TAG, "signed in without the vault or sharing key; asking for a sign-in instead of opening keyless")
            sessionManager.clearAuthOnly()
            startActivity(
                Intent(this, com.pingolin.note.ui.auth.AuthActivity::class.java)
                    .putExtra(
                        com.pingolin.note.ui.auth.AuthActivity.EXTRA_REAUTH_REASON,
                        com.pingolin.note.ui.auth.AuthActivity.REAUTH_KEYS,
                    )
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
            )
            finish()
            return
        }

        // A store age check holds the app: its screen, never
        // the notes. Before anything is seeded or loaded.
        if (storeAgeCheck.holds()) {
            leaveForStoreAge()
            return
        }

        // The session ended (refused on a refresh, revoked from another device, signed out): the
        // native sign-in, from whatever this screen shows. MainActivity watches the same flow, but
        // it is gone once this screen is the task's root, which left a blank screen behind. At
        // STARTED: a session that ended while the app was in the background is seen at the next
        // start. Once only, with every other way here (SignInOnce). After the keyless exit above,
        // whose own clear must not race its sign-in with its reason.
        lifecycleScope.launch {
            repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                sessionManager.isLoggedInFlow.collect { loggedIn ->
                    if (!loggedIn) toNativeSignIn()
                }
            }
        }

        // A hold that comes while this screen is up (a check on a return to the foreground):
        // its screen replaces this one, and the document goes with it, as the app lock's
        // does in onStart: the notes are not kept open behind the screen.
        lifecycleScope.launch {
            repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                storeAgeCheck.hold.collect { if (it != null) leaveForStoreAge() }
            }
        }

        // A Vermont minor's page: it turned a kind on, so the
        // kinds are read again and the system's permission
        // asked; and the device's own answer reaches the open
        // page when it changes (resume pushes it too).
        lifecycleScope.launch {
            repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                launch {
                    vermontCheck.kindTurnedOn.collect {
                        withContext(kotlinx.coroutines.Dispatchers.Default) { notificationPrefsSync.get().refresh() }
                        askForKindsTurnedOn()
                    }
                }
                vermontCheck.shellAnswer.drop(1).collect { refreshDeviceStateInPlace() }
            }
        }

        // Seed before the WebView is created and loads anything, or the first
        // /api/v1/auth/me goes out unauthenticated and the app bounces to the
        // login portal. And seed a good token: a page that boots on an expired
        // one is bounced there just the same (native access tokens last 15
        // minutes). So when the page will boot on a stale stored token, it is
        // refreshed natively first, off the main thread and for at most a few
        // seconds, and every load waits for that (heldLoad); what shows
        // meanwhile is what a cold open always shows before the page paints.
        // A document already booted in this process doesn't check again.
        //
        // The one refresher reads the page's cookie jar before it picks a
        // refresh token, adopting a later pair of the session (the account
        // portal refreshes it in the page): hand it the jar now, from main,
        // which starts CookieManager here, before any refresh can ask.
        installPageSessionJar()
        val staleToken = sessionManager.getAccessToken()
        val mustRefreshFirst = ColdOpenSession.mustRefreshFirst(
            booted = RetainedWebView.isBootedOn(originOf(BuildConfig.NOTE_API_BASE_URL)),
            accessToken = staleToken,
            nowSeconds = System.currentTimeMillis() / 1000,
        )
        if (mustRefreshFirst) {
            heldLoad.hold()
            lifecycleScope.launch {
                // A later pair of the session in the page's jar is adopted
                // inside, never the session's older refresh token sent.
                val next = ColdOpenSession.settle(staleToken, { stale, waitMs ->
                    tokenAuthenticator.get().refreshSession(stale, waitMs)
                })
                when (next) {
                    // Refused: the session is over and its credentials are
                    // gone. The native sign-in, as every dead session goes,
                    // never the account portal.
                    ColdOpenSession.Next.SIGN_IN -> toNativeSignIn()
                    // Refreshed: the fresh pair. No answer in time: what is
                    // stored, and the page's own offline path.
                    ColdOpenSession.Next.LOAD -> {
                        seedSessionCookies()
                        heldLoad.release()
                    }
                }
            }
        } else {
            seedSessionCookies()
        }

        // Before any load: a service worker left on our origin must hit the
        // bundled copy too, not the network (see WebAppShellServer).
        WebAppShellServer.hookServiceWorkers(shellServer)

        // Borrowed, not built. See RetainedWebView for the measurements: a
        // WebView per tap costs 3,335ms to usable content and a second open of
        // the same note 3,201ms, because destroying the WebView throws away the
        // parsed JS and the instantiated WASM along with the document.
        //
        // `configure` runs only on first creation. Clients are set below on
        // every acquire, because they capture this Activity.
        //
        // Parked, the page keeps its timers, its once-a-minute account check
        // among them: its idle client runs the same guard (PageSession), built
        // from process-wide parts only, and with no sign-in, as there is no
        // screen. Built once per process.
        RetainedWebView.parkedSessionOnce {
            shellPageSession(sessionManager, tokenAuthenticator, signIn = {})
        }
        web = RetainedWebView.obtain(this) { w ->
            w.settings.javaScriptEnabled = true
            w.settings.domStorageEnabled = true
            // The vault key is cached in sessionStorage/localStorage per origin;
            // without DOM storage every launch would re-federate from the portal.

            // Announce the shell in the User-Agent as well as through
            // the document-start marker, because the marker is not
            // always available: `installNativeShellMarker` returns
            // false when DOCUMENT_START_SCRIPT is unsupported, and on
            // those devices the web app could not tell it is inside
            // the app at all. It would then fall back to its browser
            // CTA: an external web-checkout link for digital goods,
            // rendered inside the app, which is the exact steering
            // Play prohibits.
            //
            // The UA needs no feature support and is set before the
            // first load, so it holds on precisely the devices the
            // marker cannot reach.
            w.settings.userAgentString = "${w.settings.userAgentString} $SHELL_UA_TOKEN"
            // A WebView's default background is white. Between the WebView being
            // attached and the page painting its own background there is nothing
            // else on screen, so on the dark theme that gap is a full-screen
            // white flash waiting for a slow first paint. The launch window's
            // own background hides that gap, but a timing change could surface
            // it. @color/surface is the same value the page paints (#1a1a2e
            // night, #fafafa day), so the seam is invisible either way.
            w.setBackgroundColor(ContextCompat.getColor(w.context, R.color.surface))
        }
        // Outside the configure block on purpose: that block runs once, on
        // the first creation of the retained WebView, and this has to
        // follow a setting the user can change while the app is installed.
        applyTextZoom()
        if (BuildConfig.DEBUG) WebView.setWebContentsDebuggingEnabled(true)

        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, false)

        web.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                if (m.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                    // WARN + unconditional: R8 strips
                    // Log.d/i in release, and a page
                    // exception (a failed fetch, an
                    // unhandled rejection) would otherwise
                    // be completely invisible from logcat.
                    // A dead in-page button diagnoses as
                    // pure silence.
                    Log.w(TAG, "web console ERROR: ${m.message()} @${m.sourceId()}:${m.lineNumber()}")
                } else if (BuildConfig.DEBUG) {
                    Log.d(TAG, "web: ${m.message()}")
                }
                return true
            }

            // The microphone, for voice recordings (note-ui
            // lib/voiceRecording), to the note page only and nothing else
            // (WebPermissionPolicy). Android asks the person the first time;
            // a refusal reaches the page as one, and it says so.
            override fun onPermissionRequest(request: PermissionRequest) {
                val noteOrigin = originOf(BuildConfig.NOTE_API_BASE_URL)
                if (!WebPermissionPolicy.grantsMicrophone(request.origin.toString(), request.resources, noteOrigin)) {
                    request.deny()
                    return
                }
                val granted = ContextCompat.checkSelfPermission(
                    this@WebAppActivity, android.Manifest.permission.RECORD_AUDIO,
                ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                if (granted) {
                    request.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE))
                    return
                }
                pendingMic?.deny()
                pendingMic = request
                micPermissionLauncher.launch(android.Manifest.permission.RECORD_AUDIO)
            }

            override fun onPermissionRequestCanceled(request: PermissionRequest) {
                if (pendingMic === request) pendingMic = null
            }

            override fun onShowFileChooser(
                v: WebView,
                filePathCallback: ValueCallback<Array<Uri>>,
                fileChooserParams: FileChooserParams,
            ): Boolean {
                // A second chooser before the first resolves: answer the old
                // callback (null) rather than dropping it: an unanswered
                // callback wedges every future file input in the document.
                pendingFileChooser?.onReceiveValue(null)
                pendingFileChooser = filePathCallback
                val pick = runCatching { fileChooserParams.createIntent() }.getOrNull()
                    ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                        type = "*/*"
                        addCategory(Intent.CATEGORY_OPENABLE)
                    }
                // A photo straight from the camera, beside the picker, when
                // the page takes images (the attachment picker does).
                pendingCamera?.first?.delete()
                pendingCamera = null
                val camera = runCatching { cameraIntent(fileChooserParams.acceptTypes) }.getOrNull()
                val intent = if (camera == null) pick else {
                    Intent.createChooser(pick, null).putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(camera))
                }
                return try {
                    fileChooserLauncher.launch(intent)
                    true
                } catch (e: ActivityNotFoundException) {
                    // No document picker on this device. Contract: having
                    // taken the callback, answer it (null) and still return
                    // true so the WebView does not double-handle.
                    Log.w(TAG, "no activity to pick files", e)
                    pendingFileChooser = null
                    pendingCamera?.first?.delete()
                    pendingCamera = null
                    filePathCallback.onReceiveValue(null)
                    true
                }
            }
        }
        // A WebViewClient is required, not optional: the client-key handoff is a
        // cross-origin navigation (note -> account portal -> back with `#ck=`),
        // and the default WebView hands that to an external browser instead of
        // following it in place, which strands the app on "Redirecting...".
        web.webViewClient = object : WebViewClient() {
            /**
             * `pingolin://close`: the web app asking to be dismissed.
             *
             * The web app cannot finish an Activity, so it says so with a
             * navigation and we intercept it.
             *
             * A custom scheme rather than addJavascriptInterface: that exposes
             * a Java object to every frame and origin the WebView ever loads,
             * including the account portal we hand off to. This exposes one
             * verb, and only to a navigation we recognise.
             */
            override fun shouldOverrideUrlLoading(v: WebView, req: WebResourceRequest): Boolean {
                if (req.url.scheme == CLOSE_SCHEME) {
                    // Home mode: the page navigates itself to the grid before
                    // firing the close scheme, so the close is already done;
                    // finishing here would drop out of the app entirely.
                    if (!isTaskRoot) finish()
                    return true
                }
                if (req.url.scheme == SIGNOUT_SCHEME) {
                    // The page's "Sign out" in the shell.
                    // Confirm with the same warning native
                    // Settings shows, then run the same
                    // orchestration (flush -> push teardown
                    // -> revoke -> wipe, on an
                    // application-scoped coroutine).
                    // Without this scheme the page's
                    // sign-out would strand the shell on
                    // the in-WebView account portal with
                    // the native session still alive.
                    confirmSignOut()
                    return true
                }
                if (req.url.scheme == UPGRADE_SCHEME) {
                    com.pingolin.note.ui.dialogs.PremiumBottomSheet.show(supportFragmentManager)
                    return true
                }
                if (req.url.scheme == SETTINGS_SCHEME) {
                    val section = req.url.getQueryParameter("section")
                    // The page's "Delete account" row opens the deletion
                    // warning itself. A sheet in between would hold just
                    // that one button. Like every other section this only
                    // opens: nothing is deleted without the warning, the
                    // password and a second confirmation, all native.
                    if (section == WebAppDeviceState.SECTION_ACCOUNT) {
                        com.pingolin.note.ui.settings.DeleteAccountFlow.start(supportFragmentManager)
                        return true
                    }
                    // Google's scanner row asks its consent question again, either answer kept (ScanConsent).
                    if (section == WebAppDeviceState.SECTION_SCANNER) {
                        if (DocumentScan.isAvailable(this@WebAppActivity)) {
                            ScanConsent.ask(
                                this@WebAppActivity,
                                onAnswer = { refreshDeviceStateInPlace() },
                                onDismissed = {},
                            )
                        }
                        return true
                    }
                    // A named device group opens as a sheet over this page:
                    // the notes stay behind it and it is dismissed, not
                    // navigated away from. Starting another Activity for one
                    // toggle read as leaving the app for a second menu that
                    // also called itself Settings.
                    if (com.pingolin.note.ui.dialogs.DeviceSettingsSheet.handles(section)) {
                        com.pingolin.note.ui.dialogs.DeviceSettingsSheet.show(
                            supportFragmentManager,
                            section!!,
                        )
                        return true
                    }
                    // The page's Settings panel asked for the native settings
                    // (app lock, block screenshots, push mode; none of which
                    // can live inside the page).
                    //
                    // `?section=` targets one section, so the panel's Device
                    // rows land where the person tapped instead of at the top
                    // of a long screen. A hint only: an unknown or absent
                    // value opens the screen normally, and the scheme still
                    // cannot do anything but open: every write stays behind
                    // the native prompts.
                    startActivity(
                        Intent(this@WebAppActivity, com.pingolin.note.ui.MainActivity::class.java)
                            .putExtra(com.pingolin.note.ui.MainActivity.EXTRA_OPEN_SETTINGS, true)
                            .putExtra(
                                com.pingolin.note.ui.MainActivity.EXTRA_SETTINGS_SECTION,
                                section,
                            ),
                    )
                    return true
                }
                // A tapped tel: or sms: link (the report screen's helpline)
                // goes to the dialer or the messaging app, the number filled
                // in; any other one is dropped, never left to the WebView,
                // which can't load either (ShellNavigation.phone).
                ShellNavigation.phone(req.url.toString(), req.isForMainFrame, req.hasGesture())?.let {
                    handOut(it)
                    return true
                }
                // A tapped mailto: link (a link in a note, Settings' report
                // address) begins a message in the mail app; any other one is
                // dropped, never left to the WebView, which can't load it and
                // put an error page in the app's place (ShellNavigation.mail).
                ShellNavigation.mail(req.url.toString(), req.isForMainFrame, req.hasGesture())?.let {
                    handOutMail(it)
                    return true
                }
                // The account site's sign-in page never shows in the app: the
                // page went there taking the session to be over (its own
                // logout(), or a session ended elsewhere that its re-check saw
                // first), and the app's own check decides (PageSignIn).
                if (req.isForMainFrame &&
                    PageSignIn.isAccountSiteSignIn(req.url.scheme, req.url.host, req.url.port, req.url.path)
                ) {
                    pageWentForSignIn()
                    return true
                }
                // Only the note origin, the account portal's and Track web's
                // (the account deletion's erasure chain) are shown in the
                // app. Any other http(s) page the main frame would go to
                // (a link in a note, a shared note's above all: they render
                // target=_blank, and with no new windows that navigates this
                // frame) opens in the browser instead. Subframes and other
                // schemes are not this rule's (ShellNavigation).
                if (ShellNavigation.decide(req.url.scheme, req.url.host, req.url.port, req.isForMainFrame) ==
                    ShellNavigation.Where.OUTSIDE
                ) {
                    openOutside(req.url)
                    return true
                }
                return false
            }

            /**
             * The web app's own code comes from the APK (online or not) and
             * only API traffic reaches the network. The page is handed this
             * device's E2EE keys at document start, so it must be the code this
             * binary shipped with, not whatever the server returns at the time
             * (see [WebAppAssets] for the policy and its cost). Fetching the
             * deployed build online would hand the keys to code no store review
             * had seen.
             */
            override fun shouldInterceptRequest(
                v: WebView,
                req: WebResourceRequest,
            ): WebResourceResponse? {
                // The page's own code from the APK, then its API on a good
                // session (PageSession: a jar refreshed in the page adopted, a
                // stale stored token refreshed natively first, the jar brought
                // up to the stored one; fresh and in the jar, as nearly every
                // request is, one comparison), a refusal answered with a 503
                // while the native sign-in takes over. The parked WebView runs
                // the same (ShellRequests). Before take() below, which then
                // reads the token this left stored.
                ShellRequests.answer(req, shellServer, pageSession, parked = false)?.let { return it }
                // The page writes its notification settings: a kind a Vermont minor
                // turned on may need the system's permission (askForKindsTurnedOn).
                if (req.method.equals("PUT", ignoreCase = true) &&
                    req.url.path == "/api/v1/notifications/preferences"
                ) {
                    runOnUiThread { afterNotificationSettingsWritten() }
                }
                // The page's /auth/me, the one request the notes list cannot
                // render without, may already be in hand: NoteApplication
                // starts it alongside the launch, and this is where it lands.
                // The URL match inside take() is exact, so no other request can
                // be answered from here.
                if (req.method.equals("GET", ignoreCase = true) && !req.isForMainFrame) {
                    AuthMePrefetch.take(
                        req.url.toString(),
                        sessionManager.getAccessToken(),
                    )?.let { return it }
                }
                return null
            }

            /**
             * A document is now live on our origin, so the next open can route
             * inside it instead of loading again.
             *
             * Marked here and not next to loadUrl: a load that failed (no
             * network, a 502 from the ingress) would otherwise be recorded as
             * booted, and the next open would call a navigate hook that does not
             * exist on an error page and silently do nothing.
             *
             * The timing line is the one number to watch for this path.
             */
            override fun onPageFinished(v: WebView, url: String) {
                super.onPageFinished(v, url)
                val origin = originOf(BuildConfig.NOTE_API_BASE_URL)
                // Both directions matter. An off-origin finish (the auth
                // portal after an expiry bounce, an external link) replaces
                // our document, and isBootedOn must stop saying otherwise or
                // the next open probes a page with no navigate hook. (That
                // probe does self-heal via the no-hook fallback, but only
                // after a wasted round trip and a WARN that blames the web
                // app for something the shell did.)
                if (url.startsWith(origin)) {
                    RetainedWebView.markLoaded(origin)
                    kickOffFirstSync()
                    // Injection probe (WARN; R8 strips INFO): "object" means
                    // addWebMessageListener injected pingolinSave into this
                    // document; "undefined" means the in-app save silently
                    // falls back to the inert anchor path, exactly the state
                    // this line exists to make visible from logcat.
                    v.evaluateJavascript("typeof window.pingolinSave") {
                        Log.w(TAG, "pingolinSave in document: $it")
                    }
                } else {
                    RetainedWebView.markUnloaded()
                }
                val started = loadStartedAt
                if (started != 0L) {
                    // WARN for the same reason as above: INFO does not survive R8.
                    Log.w(TAG, "full document load: ${SystemClock.elapsedRealtime() - started}ms")
                    loadStartedAt = 0L
                }
            }

            /**
             * The renderer process died. Without this override the framework's
             * default is to kill the APP process, and the retained WebView
             * holds a renderer for the life of the process, so an OS kill of
             * the sandboxed renderer while the user is elsewhere in the app
             * would take the whole app down under them. Worse, the stale
             * holder state would otherwise claim the document is still booted:
             * evaluateJavascript on a dead renderer never invokes its
             * callback, so the fallback inside that callback can never fire.
             *
             * discard() rather than destroy(): destroy()'s teardown assumes a
             * live renderer; after a kill the only safe operations are detach
             * and destroy. recreate() re-enters onCreate, which re-obtains a
             * fresh WebView and re-navigates from the current intent.
             */
            override fun onRenderProcessGone(
                v: WebView,
                detail: android.webkit.RenderProcessGoneDetail,
            ): Boolean {
                Log.w(TAG, "renderer gone (crashed=${detail.didCrash()}); rebuilding the shell")
                RetainedWebView.discard()
                if (!isFinishing) recreate()
                return true
            }

            override fun onReceivedError(
                v: WebView,
                req: WebResourceRequest,
                err: WebResourceError,
            ) {
                if (req.isForMainFrame) {
                    Log.w(TAG, "load failed: ${req.url} -> ${err.description}")
                    // A failed main-frame load means whatever is showing is not
                    // our booted document; the next open must not route into it.
                    RetainedWebView.markUnloaded()
                }
            }
        }

        // Once per WebView, not once per Activity; these register
        // document-start scripts ON the WebView, which outlives every
        // Activity; from each onCreate they would stack a duplicate
        // per note ever opened. Latched separately, and only on
        // success: the first open can run before key bootstrap
        // finishes, and latching that failure would leave every later
        // open keyless: the web app would ask for the password until
        // the process restarted.
        // Push registration + the POST_NOTIFICATIONS ask live here,
        // not in MainActivity: that is a router and often finishes
        // within a frame, too short-lived to host a permission
        // dialog, and its lifecycleScope would die under the token
        // POST.
        maybeRequestNotificationPermission()

        // The launch-time native sync triggers live here: the page
        // syncs itself, but widgets, the reminder reconciler and the
        // pinned-note notification read Room, and without this the
        // Room mirror would only refresh on the 15-min periodic. Store
        // warm-up first: the TOFU pin + rollback-floor stores must be
        // on this account's namespace before the first sync reads
        // them. Off Main: the first WorkManager.getInstance in the
        // process runs the whole on-demand init inline on the calling
        // thread.
        //
        // The store warm-up runs inside the background launch below
        // with the rest of it. Each of these is an
        // EncryptedSharedPreferences open, and that is two keyset
        // unwraps through the Keystore apiece, measured as 6 TEE
        // `begin req` ops and ~45ms each on a slow phone. Three of them on
        // the main thread would make up most of a 223ms stall between
        // MainActivity's first frame and this activity's own setup.
        // They are only read by the sync that the same block enqueues,
        // so nothing needs them sooner.
        val uid = sessionManager.getUserId()
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.Default) {
            uid?.let {
                senderKeyPinStore.get().switchUser(it)
                noteGenFloorStore.get().switchUser(it)
            }
            // Only the periodic one here; the immediate sync runs from
            // onPageFinished; see `kickOffFirstSync`.
            com.pingolin.note.worker.SyncWorker.enqueuePeriodicSync(applicationContext)
            // .get() is the construction, and QuotaManager pulls a store of its
            // own; refresh() is off-Main internally, but the injection that
            // builds it is not.
            quotaManager.get().refresh()
        }

        RetainedWebView.onceMarker { installNativeShellMarker() }
        RetainedWebView.onceKeys { installKeyHandoff() }
        // The save channel captures the application context only: the
        // listener lives on the WebView, which outlives this Activity.
        RetainedWebView.onceSaveChannel {
            WebAppSaveChannel(applicationContext)
                .register(web, originOf(BuildConfig.NOTE_API_BASE_URL))
        }
        // The page's kept trust: its pins, floors and owners, which
        // the sign-out wipe deletes with the rest of its storage,
        // kept by the app and handed back at the same account's next
        // sign-in.
        RetainedWebView.onceTrustChannel {
            KeptWebTrustChannel.install(web, originOf(BuildConfig.NOTE_API_BASE_URL), keptWebTrustStore) {
                sessionManager.getUserId()
            }
        }
        // Page -> shell sync nudge. Every edit happens in the page, which
        // writes the server, so the native Room mirror (widgets, the reminder
        // reconciler, the pinned-note notification) would only catch up on
        // the 15-minute periodic. The page posts one message after a
        // successful mutation; the shell folds it into an immediate sync
        // (unique+KEEP, so bursts collapse), rate-limited here because the
        // listener outlives every Activity and the page saves per debounce
        // window, not per session.
        RetainedWebView.onceNudgeChannel {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
                return@onceNudgeChannel false
            }
            val appContext = applicationContext
            // The singleton, not this screen: the listener outlives every Activity.
            val vermont = vermontCheck
            WebViewCompat.addWebMessageListener(
                web, "pingolinNudge", setOf(originOf(BuildConfig.NOTE_API_BASE_URL)),
            ) { _, message, _, _, _ ->
                // 'notifications': the page turned a kind on, and the screen showing
                // it asks for the system's permission.
                if (vermont.pageMessage(message.data)) return@addWebMessageListener
                val now = SystemClock.elapsedRealtime()
                if (now - lastNudgeAt > NUDGE_MIN_INTERVAL_MS) {
                    lastNudgeAt = now
                    com.pingolin.note.worker.SyncWorker.enqueueImmediateSync(appContext)
                }
            }
            true
        }

        // Keep the web app out from under the status bar and the gesture
        // nav.
        //
        // From targetSdk 35 the system draws edge to edge and stops
        // insetting content, and a WebView knows nothing about window
        // insets, so the web app's own header renders underneath the
        // clock and the status icons. Insetting is what the page cannot
        // do for itself: it has no way to learn the bar heights from
        // inside.
        //
        // The inset is applied to a container, not to the WebView.
        // Padding the WebView directly can change nothing: the web
        // header stays under the status bar, even after a rotation that
        // forces a fresh inset dispatch. Padding a parent moves the
        // WebView by layout instead, which does not depend on the
        // WebView honouring its own padding.
        //
        // This is invisible below SDK 35: there the system still
        // insets content itself, so the web app looks correct with no
        // listener at all. Verify edge-to-edge changes on an SDK 35+
        // device.
        val root = FrameLayout(this).apply {
            addView(
                web,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                ),
            )
        }
        setContentView(root)
        shellRoot = root

        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime(),
            )
            Log.i(TAG, "insets: top=${bars.top} bottom=${bars.bottom} l=${bars.left} r=${bars.right}")
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        // The listener is registered after the view is attached, so ask for a
        // dispatch rather than waiting for one that may already have happened.
        ViewCompat.requestApplyInsets(root)

        // Back should walk the web app's history first; only leave when there is
        // nothing left to go back to.
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // Web history is only for the cross-origin excursions: the
                // account-portal key handoff is the one this exists for. On
                // our own origin, in-document routing pushes one history entry
                // per note ever opened in this process (the retained WebView's
                // back-forward list is never cleared while it lives), so a
                // plain canGoBack() walk would show the previous note instead
                // of the list.
                val origin = originOf(BuildConfig.NOTE_API_BASE_URL)
                val ours = web.url?.startsWith(origin) == true
                if (!ours && web.canGoBack()) {
                    web.goBack()
                    return
                }
                if (ours) {
                    // The page decides. A URL check cannot: card taps open the
                    // note modal state-locally and location stays "/", so the
                    // path looks like home even with a note open.
                    // __pingolinBack closes whatever is open (modal, panels, a
                    // non-home route) and returns true, or returns false when
                    // there is nothing left; only then does the shell leave. A
                    // page without the hook evaluates to false, so back leaves
                    // the shell.
                    web.evaluateJavascript(
                        "window.__pingolinBack ? window.__pingolinBack() : false",
                    ) { result ->
                        if (result != "true" && !isFinishing) finish()
                    }
                    return
                }
                finish()
            }
        })

        // Through heldLoad: on a cold open whose session is being refreshed,
        // this waits for it (and reads the intent then, so a newer one wins).
        if (savedInstanceState == null) heldLoad.run { navigateTo(urlFor(intent)) }

        // Hand each "identities" nudge to the page, which opens its
        // own earlier identities (this shell has no bridge op for
        // them) under its own limits. Only while visible: a page that
        // comes back re-checks on its own visibility change.
        lifecycleScope.launch {
            repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                identityRecheck.get().pageEvents.collect {
                    web.evaluateJavascript(
                        com.pingolin.note.domain.repository.IdentityRecheck.pageEventScript(
                            originOf(BuildConfig.NOTE_API_BASE_URL),
                        ),
                        null,
                    )
                }
            }
        }
    }

    /**
     * Re-seed on every resume: the native side refreshes tokens on its own
     * schedule, and a stale `auth_token` here would cost the web app a
     * needless refresh round trip (or a bounce to login if the refresh cookie
     * had also aged out).
     *
     * It seeds whatever is stored, and loads nothing. On a cold open it runs
     * right after onCreate, while a stale session may still be refreshing
     * (ColdOpenSession): that seed is the old pair, harmless because nothing
     * has loaded, and the cold open seeds again, the fresh pair, just before
     * it lets the page load.
     */
    override fun onResume() {
        super.onResume()
        // The activity in front opens the scanner for the page.
        DocumentScanBroker.starter = scanStarter
        // Belt and braces. A fontScale change is not in this Activity's
        // configChanges, so today it recreates and onCreate covers it, but that
        // list is one edit away from swallowing it, and a resume is also the
        // moment the user comes back from Android's own display settings.
        applyTextZoom()
        seedSessionCookies()
        // The page went for the account site's sign-in while parked: cancelled there, checked now.
        if (RetainedWebView.takeWentForSignIn()) pageWentForSignIn()
        refreshKeyHandoffInPlace()
        refreshDeviceStateInPlace()
        // Mirror the server's notification row into the local gates the
        // push receivers and the reminder alarm read. The categories
        // live in the page, so without this a category turned off on
        // the web (or on another device) would never reach this phone's
        // gates, and a local reminder alarm never asks the server at
        // all.
        // Dispatchers.Default, not the default Main: `.get()` is where
        // the NotificationPrefsSync graph (and its
        // EncryptedSharedPreferences open) is actually built, and this
        // runs on every resume.
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.Default) {
            notificationPrefsSync.get().refresh()
            withContext(kotlinx.coroutines.Dispatchers.Main) { askForKindsTurnedOn() }
        }
    }

    /**
     * Re-push after a device-settings sheet closes.
     *
     * The sheet lives in this Activity, so dismissing it fires no onResume,
     * which is where the snapshot is otherwise refreshed. Without this the
     * panel's Device rows keep the values they had before the person changed
     * one, two inches above the control they just used.
     */
    fun refreshDeviceSettingsSnapshot() = refreshDeviceStateInPlace()

    /**
     * Re-push the device snapshot into the live document.
     *
     * Coming back from the native settings screen IS a resume, and it is the
     * one moment the values are guaranteed stale: the person went there to
     * change them. The document-start copy only runs on a page load, so
     * without this the Device rows keep showing what the settings were
     * before the trip. The script fires `pingolin-device-changed` so an open
     * panel re-reads rather than waiting for a reopen.
     */
    private fun refreshDeviceStateInPlace() {
        if (!::sessionManager.isInitialized) return
        val script = WebAppDeviceState.buildScript(
            WebAppDeviceState.from(this, sessionManager, scannerState()),
            originOf(BuildConfig.NOTE_API_BASE_URL),
            onLoad = false,
        )
        web.evaluateJavascript(script, null)
    }

    /**
     * Re-run the key handoff against the live document.
     *
     * The document-start injection only executes on a page load, so a
     * retained document that survives a native re-login keeps the previous
     * session's keys in sessionStorage, and keeps signing with them: every
     * share is then refused as unverifiable ("This browser can't sign the
     * share"), across app restarts, unless each resume re-seeds the key
     * material as well as the cookies.
     *
     * The script is the same idempotent sessionStorage write the
     * document-start path uses, followed by the page's `__pingolinKeysUpdated`
     * hook so the running app reloads its in-memory keys too. Missing keys
     * skip silently: the next resume retries, same posture as
     * [installKeyHandoff].
     *
     * Only into a document of the note origin. evaluateJavascript has no
     * allowlist: it runs in whatever the main frame shows, which can be the
     * account portal (the bounce, Settings' "Manage") or any page a link led
     * to, as every other URL loads in place. Nothing is sent
     * unless the WebView's URL is on the note origin, and
     * the script checks `location.origin` again where it
     * runs, as the document can have moved on since getUrl()
     * answered.
     */
    private fun refreshKeyHandoffInPlace() {
        val origin = originOf(BuildConfig.NOTE_API_BASE_URL)
        if (web.url?.let { originOf(it) } != origin) return
        val script = WebAppKeyHandoff.buildScript(collectKeys(), CompromisedKeyTrustProvider.isDefault(), origin, notifyPage = true) ?: return
        web.evaluateJavascript(script, null)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.saveState(outState)
    }

    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        super.onRestoreInstanceState(savedInstanceState)
        // restoreState() restores the back-forward list and reloads the
        // current entry. Against a retained WebView that already holds the
        // live document. Every configuration change the manifest does not
        // swallow lands here: dark-mode flips, font-size changes, split
        // screen. That reload throws away exactly what retention keeps,
        // including in-editor state. Restore only when the document is
        // actually gone; otherwise just make sure we are showing what the
        // intent asked for. Either is a load, so either waits for a cold
        // open's session (heldLoad). And a state saved while that hold kept
        // the first load back holds no page at all: then the intent's page
        // is loaded, not a blank screen.
        heldLoad.run {
            if (!RetainedWebView.isBootedOn(originOf(BuildConfig.NOTE_API_BASE_URL))) {
                ColdOpenSession.restoreOrNavigate(
                    restore = { web.restoreState(savedInstanceState)?.size },
                    navigate = { navigateTo(urlFor(intent)) },
                )
            } else {
                navigateTo(urlFor(intent))
            }
        }
    }

    /**
     * A push tap that arrives while this activity is already open lands here
     * rather than in onCreate. Without navigating, tapping a reminder would do
     * nothing visible whenever the web editor happened to be foregrounded.
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // While a cold open's session is being refreshed, this replaces the
        // load it holds: the page loads once, at the newest intent.
        if (intent.hasExtra(EXTRA_URL) || intent.hasExtra(EXTRA_NOTE_ID)) heldLoad.run { navigateTo(urlFor(intent)) }
    }

    /**
     * Make the page follow the system font size.
     *
     * A WebView does NOT do this on its own: `WebSettings.textZoom` defaults to
     * 100 and stays there whatever the user sets in Android's display settings,
     * so the page renders identically at every system font scale while native
     * views grow with it.
     *
     * That matters more here than in most shells, because on Android the WebView
     * IS the app: list, cards, editor and settings panel. A low-vision user who
     * turns text size up would get a larger everything except the one app they
     * are trying to read, and there is no in-app text-size control to fall back
     * on.
     *
     * Clamped, but generously: 85 is Android's own smallest step, and 200 covers
     * the non-linear accessibility sizes on recent releases. Capping lower would
     * be quietly overriding an accessibility preference, the same failure in
     * the other direction.
     */
    private fun applyTextZoom() {
        val zoom = (resources.configuration.fontScale * 100f).toInt().coerceIn(85, 200)
        if (web.settings.textZoom != zoom) web.settings.textZoom = zoom
    }

    /**
     * Go to [url], re-using the retained document when we can.
     *
     * `loadUrl` tears the document down and rebuilds it: fetch, parse ~1MB of
     * JS, instantiate the WASM, re-auth, then fetch the note. Measured at
     * ~2,870ms on a slow phone after the shell's first frame, and it does not get
     * cheaper on repeat opens because none of that work survives.
     *
     * When the retained WebView already holds a booted document on our own
     * origin, we hand the path to the web app's router instead and it becomes a
     * client-side route change: the note fetch and decrypt, and nothing else.
     *
     * Falls back on purpose: `__pingolinNavigate` is defined by the web app, so
     * a page without it returns undefined here. That is a normal outcome and not
     * an error, we just pay the full-load cost.
     */
    private fun navigateTo(url: String) {
        val origin = originOf(BuildConfig.NOTE_API_BASE_URL)
        // Fragment-bearing URLs take the full load on purpose. They
        // are the create paths: newNoteUrl puts the shared title and
        // body in the fragment, and the web app reads that fragment
        // from window.location at component-setup time, which on an
        // in-document route still shows the previous URL (the router
        // writes history after the transition renders). Handing the
        // hook a fragment URL would therefore open an empty composer
        // and leave the user's shared text sitting in the WebView's
        // back-forward list, which web.saveState() then parcels to
        // system_server. A full load runs the setup path that reads
        // and immediately strips the fragment. Note opens carry no
        // fragment and keep the fast path.
        if (!RetainedWebView.isBootedOn(origin) || !url.startsWith(origin) || url.contains('#')) {
            loadStartedAt = SystemClock.elapsedRealtime()
            web.loadUrl(url)
            return
        }
        val path = url.removePrefix(origin).ifEmpty { "/" }
        // The live document's own router, only in a document of the note
        // origin (the script checks where it runs), the path a JSON string.
        val js = ShellNavigation.routeScript(origin, path)
        web.evaluateJavascript(js) { result ->
            if (result == null || result.contains("no-hook")) {
                // WARN: this is the line that tells you the fast path is NOT being
                // taken, which is the whole question when this looks slow. INFO
                // would be stripped from release and the fallback would be silent.
                Log.w(TAG, "web app has no navigate hook; falling back to a full load")
                loadStartedAt = SystemClock.elapsedRealtime()
                web.loadUrl(url)
            } else {
                // WARN, not INFO. proguard-rules.pro strips v/d/i from release via
                // -assumenosideeffects, so an INFO line here prints nothing on the
                // build users actually run, and this number only matters on that
                // build. A silent log reads exactly like the code never running.
                Log.w(
                    TAG,
                    "routed in-document in " +
                        "${SystemClock.elapsedRealtime() - createdAt}ms since onCreate",
                )
            }
        }
    }

    override fun onDestroy() {
        if (DocumentScanBroker.starter === scanStarter) DocumentScanBroker.starter = null
        // Hand the WebView back instead of destroying it. This is what makes
        // the next note open a route change rather than a cold boot. release()
        // detaches it and points its context wrapper back at the application, so
        // this Activity is not retained. Sign-out calls RetainedWebView.destroy()
        // from the wipe; see LocalDataWiper.
        // The retained WebView outlives this Activity: a file callback left
        // unanswered here would wedge the document's file inputs for the rest
        // of the process, not just this screen.
        pendingFileChooser?.onReceiveValue(null)
        pendingFileChooser = null
        RetainedWebView.release(this, applicationContext)
        super.onDestroy()
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { _ ->
        // Granted or not, register: the service only posts notifications
        // when the permission is there.
        pushRegistrar.ensure()
    }

    private fun maybeRequestNotificationPermission() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            if (notificationsGranted()) {
                pushRegistrar.ensure()
                return
            }
            // Not for a minor whose device is in Vermont: there the system
            // is asked only once a kind is turned on (askForKindsTurnedOn).
            // A check under way is waited for briefly.
            lifecycleScope.launch {
                if (vermontCheck.mayAskPermission() && !isFinishing) {
                    notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    pushRegistrar.ensure()
                }
            }
        } else {
            pushRegistrar.ensure()
        }
    }

    // The permission's name is only read from API 33 on (the early return); its constant is a String.
    @SuppressLint("InlinedApi")
    private fun notificationsGranted(): Boolean {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    /**
     * A minor whose device is in Vermont turned a kind on in the page (its
     * Settings, or "Turn on" under a reminder): the system's notification
     * permission is what they asked for now, so it is asked, once per
     * kind. The page can't ask Android itself.
     */
    private fun askForKindsTurnedOn() {
        if (isFinishing || isDestroyed) return
        // No permission to ask for before Android 13: notifications are on by default there.
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU) return
        if (vermontCheck.kindsAskingPermission(notificationsGranted()).isNotEmpty()) {
            notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    /** The page wrote the notification settings: read the kinds again, then ask if one was turned on. */
    private fun afterNotificationSettingsWritten() {
        lifecycleScope.launch {
            for (wait in longArrayOf(1_500L, 3_500L)) {
                kotlinx.coroutines.delay(wait)
                withContext(kotlinx.coroutines.Dispatchers.Default) { notificationPrefsSync.get().refresh() }
                askForKindsTurnedOn()
            }
        }
    }

    /**
     * Tell the page it is running inside the app.
     *
     * Separate from [installKeyHandoff] on purpose: that one returns early
     * whenever the key material is missing, and whether the shell can be closed
     * has nothing to do with whether we could hand over a vault key. Folding
     * this into it would make "close returns to the list" fail exactly on the
     * devices where the password prompt appears.
     *
     * @return true when the script is registered; the caller latches on that.
     */
    /**
     * The camera, beside the picker of a file input that takes images: it
     * writes the photo into the cache (camera/, which the FileProvider shares),
     * and the chooser's result hands that file to the page. Null when the input
     * takes no images or there is no camera app.
     */
    private fun cameraIntent(accept: Array<String>?): Intent? {
        if (!takesImages(accept)) return null
        val capture = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
        if (capture.resolveActivity(packageManager) == null) return null
        val dir = java.io.File(cacheDir, "camera").apply { mkdirs() }
        // Photos a chooser left behind (the app went away while it was open).
        val now = System.currentTimeMillis()
        dir.listFiles()?.forEach { if (now - it.lastModified() > 24L * 60 * 60 * 1000) it.delete() }
        val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date(now))
        val file = java.io.File(dir, "IMG_$stamp.jpg")
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        pendingCamera = file to uri
        return capture.putExtra(MediaStore.EXTRA_OUTPUT, uri)
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    private fun installNativeShellMarker(): Boolean {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            // The web app falls back to navigating to the grid.
            // Returning false retries next create, which costs one
            // cheap feature check.
            Log.i(TAG, "document-start scripts unsupported; web app cannot dismiss the shell")
            return false
        }
        val origin = originOf(BuildConfig.NOTE_API_BASE_URL)
        WebViewCompat.addDocumentStartJavaScript(
            web,
            "window.__pingolinNativeShell = '$CLOSE_SCHEME';" +
                "window.__pingolinShellSettings = '$SETTINGS_SCHEME';" +
                "window.__pingolinShellSignOut = '$SIGNOUT_SCHEME';" +
                "window.__pingolinShellUpgrade = '$UPGRADE_SCHEME';" +
                // The save channel takes a file in parts and answers each
                // (WebAppSaveChannel); the page sends large files that way.
                "window.__pingolinSaveParts = 1;" +
                // ...and hands the page the files shared into the app
                // (MainActivity keeps them; /new#shared=… names them).
                "window.__pingolinSharedIn = 1;" +
                // ...and scans a document into a note, where Google's
                // scanner is (DocumentScan: gms builds with Play services).
                (if (DocumentScan.isAvailable(this)) "window.__pingolinScan = 1;" else "") +
                // Device-settings snapshot for the panel's Device section.
                // Read-only (see WebAppDeviceState); the page renders it and
                // deep-links back here to change anything.
                WebAppDeviceState.buildScript(WebAppDeviceState.from(this, sessionManager, scannerState()), origin, onLoad = true),
            setOf(origin),
        )
        return true
    }

    /**
     * Hand this device's already-unlocked E2EE keys to the web app so it does
     * not ask for the password again.
     *
     * The cookie bridge above authenticates but can never carry the vault key,
     * so without this the first open lands on the account portal's
     * "Enter your password to continue", a prompt the user has, from their
     * point of view, already answered by being signed in.
     *
     * Injected at **document start**, against a single-origin allowlist. Both
     * matter: later than document start and the app has already booted keyless
     * and navigated away; wider than one origin and the key material would be
     * handed to the account portal (and anything else the WebView loads) too.
     *
     * @return true when the script is registered; the caller latches on that.
     */
    private fun installKeyHandoff(): Boolean {
        // Null when the vault or sharing key is not available yet.
        // Returning false leaves the latch unset, so the next open
        // retries with whatever keys exist by then; latching this
        // failure would leave the retained WebView permanently
        // keyless.
        val script = WebAppKeyHandoff.buildScript(collectKeys(), CompromisedKeyTrustProvider.isDefault(), originOf(BuildConfig.NOTE_API_BASE_URL)) ?: return false
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            // Degrade to the password prompt rather than injecting late and
            // racing the app's own boot: a half-applied key handoff is worse
            // than none, because it lands after the redirect has started.
            Log.i(TAG, "document-start scripts unsupported; web app will ask for the password")
            return false
        }
        WebViewCompat.addDocumentStartJavaScript(web, script, setOf(originOf(BuildConfig.NOTE_API_BASE_URL)))
        return true
    }

    /**
     * Reads the persisted key material and re-derives the two public halves
     * through the SDK rather than reimplementing scalarmult/Ed25519 in Kotlin:
     * duplicated crypto across platforms is how an X25519/Ed25519 seed mismatch
     * arises, which this code has to be careful about.
     *
     * Imports before reading because nothing re-populates the SDK's key slots
     * after a process restart; call sites elsewhere decode from
     * [SessionManager] themselves. Importing what is already persisted is
     * idempotent.
     */
    private fun collectKeys(): WebAppKeyHandoff.Keys? {
        val vaultKey = sessionManager.getMasterKey() ?: return null
        val sharingPriv = sessionManager.getSharingPrivateKey() ?: return null

        val sharingPub = try {
            cryptoManager.importPrivateKey(sharingPriv)
            cryptoManager.exportPublicKey()
        } catch (e: Exception) {
            Log.w(TAG, "could not derive the sharing public key; skipping key handoff")
            return null
        }

        // Signing is optional: accounts that were never provisioned with an
        // Ed25519 seed have none, and the web app publishes nothing rather than
        // signing with the wrong identity.
        var signSecret: String? = null
        var signPublic: String? = null
        val seed = sessionManager.getSigningPrivateKey()
        if (seed != null) {
            try {
                val seedBytes = android.util.Base64.decode(seed, android.util.Base64.NO_WRAP)
                // Nominally a 32-byte seed; a legacy save may hold the full
                // 64-byte secret (seed||pub). Appending pub to that would
                // produce a 96-byte key the web refuses to sign with.
                // Normalize: hand over the 64-byte secret either way.
                val seed32B64 = android.util.Base64.encodeToString(
                    seedBytes.copyOfRange(0, 32), android.util.Base64.NO_WRAP)
                cryptoManager.importSigningPrivateKey(seed32B64)
                val pubBytes = hexToBytes(cryptoManager.signingPublicKeyHex())
                // libsodium lays an Ed25519 secret key out as seed || publicKey,
                // which is what the web app's `signingSecretKey` expects.
                signSecret = android.util.Base64.encodeToString(
                    seedBytes.copyOfRange(0, 32) + pubBytes, android.util.Base64.NO_WRAP)
                signPublic = android.util.Base64.encodeToString(pubBytes, android.util.Base64.NO_WRAP)
            } catch (e: Exception) {
                Log.w(TAG, "no usable signing key; the web app will not sign shares from this device")
            }
        }

        return WebAppKeyHandoff.Keys(vaultKey, sharingPriv, sharingPub, signSecret, signPublic, sessionManager.getPqRoot())
    }

    /**
     * Enqueue the launch-time native sync, once per process, after the page has
     * loaded rather than during onCreate.
     *
     * The sync is the first thing in a launch to open the Room database, and
     * opening it costs SQLCipher's full 256,000-round PBKDF2, measured ~509ms
     * of CPU per connection on a slow phone. That is off the main thread, so it
     * blocks nothing directly, but run during the web app's own boot it burns a
     * core on a device that has few to spare. Starting it once the document is
     * up moves that work out of the contention window.
     *
     * Nothing waits on it: the page syncs itself over the network. This exists
     * for the Room mirror that widgets, the reminder reconciler and the
     * pinned-note notification read, none of which is on screen at launch.
     *
     * onPageFinished rather than a timer, and it fires on a failed load too, so
     * this cannot be starved by a page that never comes up. Once per process
     * because the retained WebView can load a document more than once (an
     * expiry bounce through the account portal comes back through here) and the
     * mirror does not need re-syncing each time.
     */
    private fun kickOffFirstSync() {
        if (!firstSyncStarted.compareAndSet(false, true)) return
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.Default) {
            com.pingolin.note.worker.SyncWorker.enqueueImmediateSync(applicationContext)
        }
    }

    /**
     * App lock for this Activity. onStop records the background time (the
     * timeout modes measure from it) and onStart re-prompts when the lock
     * requires it; without both, backgrounding from an open note and returning
     * would show the note again with no authentication, the one screen the lock
     * most needs to cover.
     *
     * This finishes back to MainActivity rather than raising its own prompt: the
     * prompt already exists there, and dismissing this Activity means the note
     * is not sitting decrypted behind it while the user authenticates.
     */
    override fun onStop() {
        super.onStop()
        if (sessionManager.isAppLockEnabled()) sessionManager.recordBackgroundTime()
    }

    override fun onStart() {
        super.onStart()
        // Back in the foreground with notes still locked → re-check
        // the earlier identities (at most once per window;
        // IdentityRecheck).
        if (!sessionManager.requiresAppLockAuth()) identityRecheck.get().onForeground()
        if (sessionManager.requiresAppLockAuth()) {
            // Finishing hides the note; discarding is what the lock actually
            // promises. The retained document keeps the decrypted body mounted
            // for the life of the process, so a locked app would otherwise
            // still be holding the note text (and its session) behind the
            // prompt. One full boot on the next open is the price of the lock
            // meaning what it says.
            RetainedWebView.discard()
            // This activity is the task root: a bare finish() would drop the
            // user at the launcher after a screen-off. Route to the prompt
            // instead: MainActivity gates, and its unlock forwards straight
            // back to the web home.
            startActivity(Intent(this, com.pingolin.note.ui.MainActivity::class.java))
            finish()
        }
    }

    /**
     * A page that isn't the app's ([ShellNavigation.Where.OUTSIDE]), in the browser or whatever the
     * person has for it: a browsable view, never an explicit component. Nothing to open it with is
     * logged, without the URL.
     */
    private fun openOutside(url: Uri) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, url).addCategory(Intent.CATEGORY_BROWSABLE))
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "a link to another site, and nothing to open it with")
        }
    }

    /**
     * A tapped `mailto:` link ([ShellNavigation.mail]) in the mail app, the message begun: the person
     * sends it. Nothing to open it with, or a link that was dropped, is logged without the address.
     */
    private fun handOutMail(mail: ShellNavigation.Mail) {
        val compose = when (mail) {
            is ShellNavigation.Mail.Compose -> mail
            ShellNavigation.Mail.Refuse -> {
                Log.w(TAG, "a mail link that was no tap: dropped")
                return
            }
        }
        val fields = listOfNotNull(
            compose.subject?.let { "subject=" + Uri.encode(it) },
            compose.body?.let { "body=" + Uri.encode(it) },
        ).joinToString("&")
        val intent = Intent(
            Intent.ACTION_SENDTO,
            ("mailto:" + Uri.encode(compose.to, "@,+") + if (fields.isEmpty()) "" else "?$fields").toUri(),
        ).apply {
            compose.subject?.let { putExtra(Intent.EXTRA_SUBJECT, it) }
            compose.body?.let { putExtra(Intent.EXTRA_TEXT, it) }
        }
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "a mail link, and no mail app to open it with")
        }
    }

    /**
     * A tapped `tel:` or `sms:` link ([ShellNavigation.phone]) in the dialer or the messaging app, the
     * number (and the text) filled in: the person places the call or sends the text. Nothing to open
     * it with, or a link that was dropped, is logged without the number.
     */
    private fun handOut(phone: ShellNavigation.Phone) {
        val intent = when (phone) {
            is ShellNavigation.Phone.Dial -> Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", phone.number, null))
            is ShellNavigation.Phone.Text -> Intent(
                Intent.ACTION_SENDTO,
                ("smsto:" + Uri.encode(phone.number, "+") + phone.body?.let { "?body=" + Uri.encode(it) }.orEmpty()).toUri(),
            ).apply { phone.body?.let { putExtra("sms_body", it) } }
            ShellNavigation.Phone.Refuse -> {
                Log.w(TAG, "a phone or text link that was no tap on a plain number: dropped")
                return
            }
        }
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "a phone or text link, and nothing to open it with")
        }
    }

    /** The store age check's screen in place of this one; the retained document goes. */
    private fun leaveForStoreAge() {
        if (isFinishing || isDestroyed) return
        heldLoad.drop()
        RetainedWebView.discard()
        startActivity(com.pingolin.note.storeage.StoreAgeActivity.intent(this))
        finish()
    }

    /**
     * The page's "Sign out", and the retry screen's: the same warning native Settings shows, then
     * the same orchestration (flush, push teardown, revoke, wipe, on an application-scoped
     * coroutine). Without it the page's sign-out would strand the shell on the in-WebView account
     * portal with the native session still alive.
     */
    private fun confirmSignOut() {
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this@WebAppActivity)
            .setTitle(R.string.sign_out_title)
            .setMessage(R.string.sign_out_message)
            .setPositiveButton(R.string.sign_out_confirm) { _, _ ->
                // Claimed before the logout clears the session: the
                // login state's watcher then never starts a second
                // sign-in, however its emission is dispatched.
                val first = signInOnce.leave()
                logoutOrchestrator.get().logout()
                if (first) {
                    startActivity(
                        Intent(this@WebAppActivity, com.pingolin.note.ui.auth.AuthActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
                    )
                }
                finish()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /**
     * The page went for the account site's sign-in ([PageSignIn]): it takes the session to be
     * over. The app's own check decides: refused, the session is over and the app's sign-in
     * shows; alive, the page gets the session again and loads afresh (twice a minute at most);
     * no answer within 20 seconds, the retry screen.
     */
    private fun pageWentForSignIn() {
        // Signed out already: the login state's watcher brings the sign-in.
        if (!sessionManager.isLoggedIn() || checkingPageSignIn) return
        checkingPageSignIn = true
        Log.w(TAG, "the page went for the account site's sign-in: checking the session")
        lifecycleScope.launch {
            val outcome = kotlinx.coroutines.withTimeoutOrNull(PageSignIn.CHECK_LIMIT_MS) {
                kotlinx.coroutines.runInterruptible(kotlinx.coroutines.Dispatchers.IO) { checkSessionForPage() }
            } ?: com.pingolin.note.util.TokenAuthenticator.RefreshOutcome.UNREACHABLE
            checkingPageSignIn = false
            val now = SystemClock.elapsedRealtime()
            while (pageSignInReloads.isNotEmpty() && now - pageSignInReloads.first() >= PageSignIn.RELOAD_WINDOW_MS) {
                pageSignInReloads.removeFirst()
            }
            val step = PageSignIn.step(
                outcome,
                // A refusal ends the session in the refresher; one that ended nothing (another
                // sign-in landed meanwhile) is no answer.
                ended = { !sessionManager.isLoggedIn() },
                reloadsLately = pageSignInReloads.size,
            )
            Log.w(TAG, "session check after the page went for the sign-in: $outcome -> $step")
            when (step) {
                // On screen now, or at the next start (the login state's watcher, at STARTED).
                PageSignIn.Step.SIGNED_OUT ->
                    if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) toNativeSignIn()
                PageSignIn.Step.RELOAD -> {
                    pageSignInReloads.addLast(now)
                    reloadHome()
                }
                PageSignIn.Step.RETRY -> showRetry()
            }
        }
    }

    /** The app's check of its session ([PageSignIn.sessionCheck]). Blocking: off the main thread. */
    private fun checkSessionForPage(): com.pingolin.note.util.TokenAuthenticator.RefreshOutcome {
        val token = sessionManager.getAccessToken()
            ?: return com.pingolin.note.util.TokenAuthenticator.RefreshOutcome.UNREACHABLE
        return PageSignIn.sessionCheck(
            fresh = PageSignIn.isFresh(token, System.currentTimeMillis() / 1000),
            probe = { probeSession(token) },
            refresh = { tokenAuthenticator.get().refreshSession(token, PAGE_SIGN_IN_REFRESH_WAIT_MS) },
        )
    }

    /**
     * `GET /auth/me` with the stored [token], without the refresh the app's client runs on a 401:
     * the caller puts that 401 through the refresher itself and reads its answer. Nothing of the
     * body is read.
     */
    private fun probeSession(token: String): PageSignIn.Probe {
        val client = okHttpClient.get().newBuilder()
            .authenticator(okhttp3.Authenticator.NONE)
            .callTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
            .build()
        val request = okhttp3.Request.Builder()
            .url(BuildConfig.AUTH_BASE_URL.trimEnd('/') + "/api/v1/auth/me")
            .header("Authorization", "Bearer $token")
            .build()
        return try {
            client.newCall(request).execute().use { response ->
                val json = response.header("Content-Type")?.contains("json", ignoreCase = true) == true
                when {
                    response.isSuccessful -> PageSignIn.Probe.ALIVE
                    response.code == 401 && json -> PageSignIn.Probe.UNAUTHORIZED
                    else -> PageSignIn.Probe.NO_ANSWER
                }
            }
        } catch (e: java.io.IOException) {
            PageSignIn.Probe.NO_ANSWER
        }
    }

    /** The page, loaded afresh on the stored session. */
    private fun reloadHome() {
        hideRetry()
        seedSessionCookies()
        RetainedWebView.markUnloaded()
        navigateTo(startUrl(null))
    }

    /** The retry screen over the page: Retry loads the page again; Sign out signs out here. */
    private fun showRetry() {
        if (isFinishing || isDestroyed) return
        val view = retryView ?: layoutInflater.inflate(R.layout.view_shell_retry, shellRoot, false).also { v ->
            // A heading for TalkBack on every API level (the XML attribute needs 28).
            ViewCompat.setAccessibilityHeading(v.findViewById(R.id.tvShellRetryTitle), true)
            v.findViewById<android.view.View>(R.id.btnShellRetry).setOnClickListener { reloadHome() }
            v.findViewById<android.view.View>(R.id.btnShellRetrySignOut).setOnClickListener { confirmSignOut() }
            shellRoot.addView(v)
            retryView = v
        }
        view.visibility = android.view.View.VISIBLE
        // The page beneath is out of reach for touch (the screen is opaque and clickable) and for
        // TalkBack too.
        web.importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        view.findViewById<android.view.View>(R.id.tvShellRetryTitle)
            .sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED)
    }

    private fun hideRetry() {
        val view = retryView ?: return
        view.visibility = android.view.View.GONE
        web.importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
    }

    /**
     * The session is over: the native sign-in, as the logout and the keyless open go, and nothing
     * loads (the page would only bounce to the account portal and ask there). Whoever saw it end
     * asks: the login state's watcher (revoked from another device, refused on any refresh), a
     * cold open's refused refresh ([ColdOpenSession]), a page request's ([PageSession]). Once
     * ([SignInOnce]), so none of them stacks a second sign-in screen.
     */
    private fun toNativeSignIn() {
        heldLoad.drop()
        if (isFinishing || isDestroyed || !signInOnce.leave()) return
        startActivity(
            Intent(this, com.pingolin.note.ui.auth.AuthActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
        finish()
    }

    private fun seedSessionCookies() {
        val access = sessionManager.getAccessToken()
        val refresh = sessionManager.getRefreshToken()
        if (access.isNullOrBlank()) {
            Log.w(TAG, "no access token to seed — the web app will bounce to login")
            return
        }

        val base = BuildConfig.NOTE_API_BASE_URL
        val domain = cookieDomainFor(base)
        val cm = CookieManager.getInstance()

        // Never over a later pair of this session (a launch, a resume): the
        // account portal, run in this WebView, refreshes on every load, and the
        // server then revokes the stored access token's id. The page's next API
        // request adopts that pair into the store (PageSession); written over,
        // the page and the portal would both be left holding the revoked token.
        if (PageSession.Jar.of(PageSession.authTokenIn(cm.getCookie(base)), access) == PageSession.Jar.AHEAD) {
            Log.w(PAGE_SESSION_TAG, "page cookie ahead of the stored session at a seed: left for the page to adopt")
            return
        }

        // Attributes mirror the cookies the auth server sets, so
        // these REPLACE the server's cookies rather than sitting
        // alongside them. The page only needs the browser cookie jar
        // to attach them to requests; JavaScript must never be able
        // to read either bearer credential.
        cm.setCookie(base, authCookieHeader(access, domain))
        if (!refresh.isNullOrBlank()) {
            cm.setCookie(base, refreshCookieHeader(refresh, domain))
        }
        cm.flush()
    }

    companion object {
        private const val TAG = "WebAppActivity"

        /** The tag of the page-session lines ([PageSession.Check.describe]), WARN so R8 keeps
         *  them: `adb logcat -s PageSession:W`. */
        const val PAGE_SESSION_TAG = "PageSession"

        /**
         * Hand the one refresher the page's cookie jar ([com.pingolin.note.util.PageSessionJar]),
         * from main: at process start (NoteApplication posts it) and when this screen opens.
         * CookieManager starts here, never on whatever thread first refreshes. The reader holds no
         * Activity. A WebView that can't start (being updated, missing) is no jar: nothing waits.
         */
        internal fun installPageSessionJar() {
            val cookies = try {
                CookieManager.getInstance()
            } catch (e: Exception) {
                Log.w(TAG, "no cookie jar in this process (${e.javaClass.simpleName})")
                com.pingolin.note.util.PageSessionJar.unavailable()
                return
            }
            com.pingolin.note.util.PageSessionJar.install(
                read = { readJarPair(cookies) },
                write = { access, refresh -> writeJarPair(access, refresh) },
            )
        }

        /**
         * A pair the one refresher just stored, into the jar as seedSessionCookies writes it (the
         * same cookies, so they replace the server's), from the refresher's own thread, waited for
         * at most a second.
         */
        private fun writeJarPair(access: String, refresh: String) {
            val base = BuildConfig.NOTE_API_BASE_URL
            val domain = cookieDomainFor(base)
            CookieWriter.write(base, listOf(authCookieHeader(access, domain), refreshCookieHeader(refresh, domain)), 1_000L)
        }

        /**
         * The jar's session pair in one read: the refresh endpoint's cookies are its `refresh_token`
         * (Path the endpoint) and the `auth_token` (Path `/`), so both halves are of one moment.
         */
        private fun readJarPair(cookies: CookieManager): com.pingolin.note.util.PageSessionJar.Held {
            val line = cookies.getCookie("${originOf(BuildConfig.NOTE_API_BASE_URL)}/api/v1/auth/refresh")
            return com.pingolin.note.util.PageSessionJar.Held(PageSession.authTokenIn(line), PageSession.refreshTokenIn(line))
        }

        /**
         * The [PageSession] of this app's WebView, built from process-wide parts only (the stored
         * session, the one refresher, the WebView's cookie jar), so it holds no Activity: the
         * activity runs one on its client with [signIn], and the parked WebView ([RetainedWebView])
         * one on its idle client with none, as there is no screen to sign in on.
         */
        internal fun shellPageSession(
            sessionManager: SessionManager,
            tokenAuthenticator: dagger.Lazy<com.pingolin.note.util.TokenAuthenticator>,
            signIn: () -> Unit,
        ): PageSession {
            val origin = originOf(BuildConfig.NOTE_API_BASE_URL)
            return PageSession(
                noteOrigin = origin,
                storedToken = { sessionManager.getAccessToken() },
                jarToken = { url -> PageSession.authTokenIn(CookieManager.getInstance().getCookie(url)) },
                jarPair = { readJarPair(CookieManager.getInstance()) },
                refresh = { stale, waitMs -> tokenAuthenticator.get().refreshSession(stale, waitMs) },
                adopt = { access, refresh, waitMs -> tokenAuthenticator.get().adoptSession(access, refresh, waitMs) },
                reseed = { access, waitMs -> reseedCookies(sessionManager, access, waitMs) },
                signIn = signIn,
            )
        }

        /**
         * seedSessionCookies for PageSession, from the WebView's IO thread: the stored pair, with
         * [access] as the access token, written off the main thread and waited for at most
         * [waitMs].
         */
        private fun reseedCookies(sessionManager: SessionManager, access: String, waitMs: Long): Boolean {
            val base = BuildConfig.NOTE_API_BASE_URL
            val domain = cookieDomainFor(base)
            val cookies = listOfNotNull(
                authCookieHeader(access, domain),
                sessionManager.getRefreshToken()?.takeIf { it.isNotBlank() }?.let { refreshCookieHeader(it, domain) },
            )
            return CookieWriter.write(base, cookies, waitMs)
        }

        internal fun authCookieHeader(accessToken: String, domain: String): String =
            "auth_token=$accessToken; Domain=$domain; Path=/; Secure; HttpOnly; " +
                "SameSite=Lax; Max-Age=$AUTH_MAX_AGE"

        internal fun refreshCookieHeader(refreshToken: String, domain: String): String =
            "refresh_token=$refreshToken; Domain=$domain; Path=/api/v1/auth/refresh; " +
                "Secure; HttpOnly; SameSite=Lax; Max-Age=$REFRESH_MAX_AGE"

        /** Process-scoped, so an Activity recreation does not re-enqueue the
         *  launch sync. See [kickOffFirstSync]. */
        private val firstSyncStarted = java.util.concurrent.atomic.AtomicBoolean(false)

        /** Marks this WebView as the native shell for the web app.
         * Must match NATIVE_SHELL_UA_TOKEN in the Note web editor. */
        const val SHELL_UA_TOKEN = "PingolinNativeShell"

        /** Scheme the web app navigates to when it wants the shell dismissed. */
        private const val CLOSE_SCHEME = "pingolin-close"

        /** Page -> shell: open the native settings screen. */
        private const val SETTINGS_SCHEME = "pingolin-settings"

        /** Page -> shell: run the native sign-out orchestration. */
        private const val SIGNOUT_SCHEME = "pingolin-signout"

        /** How long the check after the page went for the sign-in waits for the one refresher. */
        private const val PAGE_SIGN_IN_REFRESH_WAIT_MS = 15_000L

        /**
         * The page's Upgrade CTA in shell mode. The web billing page must not
         * be reachable from inside the Play build (Google Play prohibits
         * steering to an external purchase method without Play Billing), so
         * the shell answers with the read-only Premium explainer
         * ([PremiumBottomSheet]; the iOS shell presents its native StoreKit
         * sheet off the same marker).
         */
        private const val UPGRADE_SCHEME = "pingolin-upgrade"

        /** Sync-nudge rate limit; the listener is process-wide (see the
         *  onceNudgeChannel install), so the stamp is too. */
        private const val NUDGE_MIN_INTERVAL_MS = 5_000L

        @Volatile
        private var lastNudgeAt = 0L

        /** Matches the order of magnitude of the auth server's access-token lifetime; a stale one
         * self-heals via /auth/refresh.
         */
        private const val AUTH_MAX_AGE = 24 * 60 * 60

        /** Matches MAX_SESSION_TIMEOUT / the server's refresh cookie. */
        private const val REFRESH_MAX_AGE = 30 * 24 * 60 * 60

        /**
         * `https://note.pingolindev.com/` -> `.pingolindev.com`, matching the
         * deployed `COOKIE_DOMAIN` so the cookie also covers `account.` for the
         * client-key handoff.
         */
        fun cookieDomainFor(baseUrl: String): String {
            // The port must not survive into the Domain attribute: a cookie
            // whose domain carries one is rejected outright, which reads as
            // "the session just didn't work" with nothing logged.
            val host = baseUrl.substringAfter("://").substringBefore('/').substringBefore(':')
            val registrable = host.substringAfter('.')
            return if (registrable.contains('.')) ".$registrable" else host
        }

        /**
         * `https://note.pingolindev.com/` -> `https://note.pingolindev.com`.
         * The allowlist for a document-start script takes origins, and an
         * entry with a trailing path never matches, which would silently
         * leave the web app keyless.
         */
        fun originOf(baseUrl: String): String {
            val scheme = baseUrl.substringBefore("://")
            val hostAndPort = baseUrl.substringAfter("://").substringBefore('/')
            return "$scheme://$hostAndPort"
        }

        private fun hexToBytes(hex: String): ByteArray =
            ByteArray(hex.length / 2) { i ->
                ((Character.digit(hex[i * 2], 16) shl 4) + Character.digit(hex[i * 2 + 1], 16)).toByte()
            }

        /** Intent extra: open this note directly instead of the notes grid. */
        const val EXTRA_NOTE_ID = "web_note_id"

        /**
         * Serves the web app from the APK for the page AND for any service
         * worker on our origin. Process-wide: the retained WebView outlives
         * every Activity, and so does the ServiceWorkerController hook.
         */
        @Volatile
        private var sharedShellServer: WebAppShellServer? = null

        /** The one shell server of the process, on the application's assets (no Activity in it):
         *  the activity's client, the parked WebView's (RetainedWebView) and service workers'. */
        internal fun shellServerFor(context: Context): WebAppShellServer =
            sharedShellServer ?: synchronized(this) {
                sharedShellServer ?: WebAppShellServer(
                    context.applicationContext.assets,
                    BuildConfig.NOTE_API_BASE_URL,
                ).also { sharedShellServer = it }
            }

        /**
         * A pre-built URL wins over a note id: the create paths carry the whole
         * `/new#…` URL because their parameters do not fit an id.
         */
        fun urlFor(intent: Intent): String =
            intent.getStringExtra(EXTRA_URL) ?: startUrl(intent.getStringExtra(EXTRA_NOTE_ID))

        /**
         * `/note/:id` in the web app, or the grid when there is no target.
         *
         * The id is a server-side item UUID and carries no plaintext, so it is
         * safe in a URL, the same reasoning the reminder notification already
         * relies on to deep-link without leaking note content.
         */
        fun startUrl(noteId: String?): String {
            val base = BuildConfig.NOTE_API_BASE_URL.trimEnd('/')
            return if (noteId.isNullOrBlank()) "$base/" else "$base/note/$noteId"
        }

        fun intent(context: Context, noteId: String? = null): Intent =
            Intent(context, WebAppActivity::class.java).apply {
                if (!noteId.isNullOrBlank()) putExtra(EXTRA_NOTE_ID, noteId)
            }

        /** Intent extra: a ready-built `/new#…` URL to open instead of the grid. */
        const val EXTRA_URL = "web_url"

        /**
         * Whether a file input takes images (its accept types, as the WebView
         * hands them over): none named, or an image type among them. The
         * attachment picker does; a backup import does not.
         */
        internal fun takesImages(accept: Array<String>?): Boolean =
            accept == null || accept.all { it.isBlank() } ||
                accept.any { it.trim().let { t -> t.startsWith("image/") || t == "*/*" } }

        /**
         * `/new` with the composer prefilled.
         *
         * The parameters go in the **fragment**, never the query string.
         * Share-into-app passes the user's own text, and a query string is sent
         * to the server in the GET request line. That would put note plaintext
         * in the server's logs and break the E2EE guarantee outright. Fragments
         * are never transmitted, which is the same reason the client-key
         * handoff uses `#ck=`. The web app strips it immediately on read.
         */
        fun newNoteUrl(noteType: String?, title: String? = null, body: String? = null, shared: String? = null): String {
            val base = BuildConfig.NOTE_API_BASE_URL.trimEnd('/')
            // URLEncoder, not android.net.Uri: this stays a pure JVM function so
            // it is unit-testable, and its form encoding is exactly what the web
            // side's URLSearchParams decodes (including `+` as a space).
            fun enc(s: String) = URLEncoder.encode(s, StandardCharsets.UTF_8.name())
            val parts = mutableListOf<String>()
            if (noteType == "checklist") parts += "type=checklist"
            if (!title.isNullOrEmpty()) parts += "title=" + enc(title)
            if (!body.isNullOrEmpty()) parts += "body=" + enc(body)
            // Files shared into the app, kept under this id (SharedInStore);
            // the page reads them through the save channel.
            if (!shared.isNullOrEmpty()) parts += "shared=" + enc(shared)
            return if (parts.isEmpty()) "$base/new" else "$base/new#" + parts.joinToString("&")
        }

        fun newNoteIntent(
            context: Context,
            noteType: String? = null,
            title: String? = null,
            body: String? = null,
            shared: String? = null,
        ): Intent = Intent(context, WebAppActivity::class.java)
            .putExtra(EXTRA_URL, newNoteUrl(noteType, title, body, shared))
    }
}
