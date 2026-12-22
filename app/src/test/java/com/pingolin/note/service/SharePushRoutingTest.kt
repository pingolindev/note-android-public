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

package com.pingolin.note.service

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.pingolin.note.data.remote.api.NoteApi
import com.pingolin.note.domain.repository.InvitationFinisher
import com.pingolin.note.util.SessionManager
import com.pingolin.note.worker.SyncWorker
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.unifiedpush.android.connector.data.PushMessage

/**
 * The note server's real push payload
 * (`{"type":"tickle","kind":<kind>,"refId":<id>}`) through the tickle handler and
 * the UnifiedPush receiver. A "notebook_share" must not fall through to "Ignoring
 * push", which would show nothing for a notebook share. The FCM service has the same
 * test in testGms.
 *
 * `application = android.app.Application::class` keeps NoteApplication and its Hilt
 * graph out; the receiver takes its dependencies through `depsForTest`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class SharePushRoutingTest {

    private lateinit var context: Context
    private val sessionManager = mockk<SessionManager>(relaxed = true)
    private val noteApi = mockk<NoteApi>(relaxed = true)
    private val identityRecheck = mockk<com.pingolin.note.domain.repository.IdentityRecheck>(relaxed = true)
    private val deps = object : NoteUnifiedPushReceiver.Deps {
        override fun sessionManager() = sessionManager
        override fun identityRecheck() = identityRecheck
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        every { sessionManager.isLoggedIn() } returns true
        every { sessionManager.areShareNotificationsEnabled() } returns true
    }

    private fun dispatched(kind: String) =
        """{"type":"tickle","kind":"$kind","refId":"3f2c8f4e-9a51-4b8e-8d2a-6c1e0b7d5a90"}"""

    private fun posted(): List<Pair<String?, String?>> =
        shadowOf(context.getSystemService(NotificationManager::class.java)).allNotifications.map {
            it.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() to
                it.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
        }

    private val notebookNotice = "New notebook shared with you" to "Tap to accept or decline it"
    private val noteNotice = "New note shared with you" to "Tap to open Shared with me"

    private fun unifiedPush(kind: String) = NoteUnifiedPushReceiver().apply { depsForTest = deps }
        .onMessage(context, PushMessage(dispatched(kind).toByteArray(), true), "default")

    @Test
    fun `tickle handler - a notebook share posts its own notice`() = runTest {
        NoteTickleHandler(context, sessionManager, noteApi, identityRecheck).handle("notebook_share", "tickle")
        assertEquals(listOf(notebookNotice), posted())
    }

    @Test
    fun `tickle handler - a note share still posts the note notice`() = runTest {
        NoteTickleHandler(context, sessionManager, noteApi, identityRecheck).handle("share", "tickle")
        assertEquals(listOf(noteNotice), posted())
    }

    @Test
    fun `tickle handler - the Shared notes switch gates a notebook share too`() = runTest {
        every { sessionManager.areShareNotificationsEnabled() } returns false
        NoteTickleHandler(context, sessionManager, noteApi, identityRecheck).handle("notebook_share", "tickle")
        assertEquals(emptyList<Pair<String?, String?>>(), posted())
    }

    /**
     * A minor whose device is in Vermont: a share
     * notice only with `shared_notes` turned on
     * (and never at night, VermontRuleTest).
     */
    @Test
    fun `a Vermont minor gets no share notice with shared notes off`() = runTest {
        every { sessionManager.isMinorAccount() } returns true
        every { sessionManager.getVermontAnswer() } returns true
        every { sessionManager.getMinorKindsOn() } returns setOf("reminders")
        NoteTickleHandler(context, sessionManager, noteApi, identityRecheck).handle("share", "tickle")
        unifiedPush("notebook_share")
        assertEquals(emptyList<Pair<String?, String?>>(), posted())
        // Not in Vermont: as before.
        every { sessionManager.getVermontAnswer() } returns false
        NoteTickleHandler(context, sessionManager, noteApi, identityRecheck).handle("share", "tickle")
        assertEquals(listOf(noteNotice), posted())
    }

    /** While a store age check holds the app for this account, a push wakes nothing. */
    @Test
    fun `a push wakes nothing while a store age check holds the app`() = runTest {
        val account = "0a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d"
        every { sessionManager.getUserId() } returns account
        val marks = com.pingolin.note.storeage.FileStoreAgeMarks.of(context)
        marks.holdYounger(account)
        try {
            NoteTickleHandler(context, sessionManager, noteApi, identityRecheck).handle("share", "tickle")
            unifiedPush("notebook_share")
            assertEquals(emptyList<Pair<String?, String?>>(), posted())
            // Someone else's hold on this phone doesn't hold this account.
            marks.holdYounger("9a0c7a18-5f4b-4d7e-8f0e-1c2b3d4e5f60")
            NoteTickleHandler(context, sessionManager, noteApi, identityRecheck).handle("share", "tickle")
            assertEquals(listOf(noteNotice), posted())
        } finally {
            marks.releaseYounger()
        }
    }

    @Test
    fun `unifiedpush - the dispatcher's notebook_share payload posts the notebook notice`() {
        unifiedPush("notebook_share")
        assertEquals(listOf(notebookNotice), posted())
    }

    @Test
    fun `unifiedpush - the dispatcher's share payload posts the note notice`() {
        unifiedPush("share")
        assertEquals(listOf(noteNotice), posted())
    }

    /** The "identities" kind asks for a re-check and nothing else; extra fields
     * in the push make no difference, and no notice is posted. */
    @Test
    fun `unifiedpush - an identities push asks for one re-check, whatever else it carries`() {
        val withExtras = """{"type":"tickle","kind":"identities","refId":"00000000-0000-0000-0000-000000000000",""" +
            """"identities":[{"nonce":"n","ciphertext":"c"}],"data":{"kind":"share"},"title":"x"}"""
        NoteUnifiedPushReceiver().apply { depsForTest = deps }
            .onMessage(context, PushMessage(withExtras.toByteArray(), true), "default")
        unifiedPush("identities")
        io.mockk.verify(exactly = 2) { identityRecheck.onNudge() }
        assertEquals(emptyList<Pair<String?, String?>>(), posted())
    }

    @Test
    fun `tickle handler - an identities tickle asks for one re-check`() = runTest {
        NoteTickleHandler(context, sessionManager, noteApi, identityRecheck).handle("identities", "tickle")
        io.mockk.verify(exactly = 1) { identityRecheck.onNudge() }
        assertEquals(emptyList<Pair<String?, String?>>(), posted())
    }

    @Test
    fun `unifiedpush - the Shared notes switch gates a notebook share too`() {
        every { sessionManager.areShareNotificationsEnabled() } returns false
        unifiedPush("notebook_share")
        assertEquals(emptyList<Pair<String?, String?>>(), posted())
    }

    /**
     * "finish_shares": someone the owner shared a note with has signed up. The same silent
     * immediate sync as "sync", marked as asked for, so the invitation finisher at its end runs
     * however recent its last pass was. Nothing is posted. The FCM service has the same test in
     * testGms; this lane is the libre flavour's only one.
     */
    private fun routedToAnImmediateSync(push: () -> Unit) {
        mockkObject(SyncWorker.Companion)
        try {
            every { SyncWorker.enqueueImmediateSync(any()) } just Runs
            val asked = InvitationFinisher.asked()
            push()
            verify(exactly = 1) { SyncWorker.enqueueImmediateSync(any()) }
            assertEquals("the pass at the sync's end is asked for", asked + 1, InvitationFinisher.asked())
            assertEquals(emptyList<Pair<String?, String?>>(), posted())
        } finally {
            unmockkObject(SyncWorker.Companion)
        }
    }

    @Test
    fun `tickle handler - a finish_shares tickle starts a silent immediate sync`() {
        routedToAnImmediateSync {
            kotlinx.coroutines.runBlocking {
                NoteTickleHandler(context, sessionManager, noteApi, identityRecheck).handle(InvitationFinisher.PUSH_KIND, "tickle")
            }
        }
    }

    @Test
    fun `unifiedpush - the dispatcher's finish_shares payload starts a silent immediate sync`() {
        assertEquals("finish_shares", InvitationFinisher.PUSH_KIND)
        routedToAnImmediateSync { unifiedPush("finish_shares") }
    }

    @Test
    fun `unifiedpush - a finish_shares push with nobody signed in does nothing`() {
        every { sessionManager.isLoggedIn() } returns false
        mockkObject(SyncWorker.Companion)
        try {
            every { SyncWorker.enqueueImmediateSync(any()) } just Runs
            unifiedPush("finish_shares")
            verify(exactly = 0) { SyncWorker.enqueueImmediateSync(any()) }
        } finally {
            unmockkObject(SyncWorker.Companion)
        }
    }
}
