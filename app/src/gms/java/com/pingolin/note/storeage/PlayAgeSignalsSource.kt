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
import android.content.Context
import android.util.Log
import com.google.android.play.agesignals.AgeSignalsAccessRequest
import com.google.android.play.agesignals.AgeSignalsAccessResult
import com.google.android.play.agesignals.AgeSignalsException
import com.google.android.play.agesignals.AgeSignalsManager
import com.google.android.play.agesignals.AgeSignalsManagerFactory
import com.google.android.play.agesignals.AgeSignalsRequest
import com.google.android.play.agesignals.AgeSignalsResult
import com.google.android.play.agesignals.ApplicableAgeFeaturesRequest
import com.google.android.play.agesignals.ApplicableAgeFeaturesResult
import com.google.android.play.agesignals.model.AgeRangeSource
import com.google.android.play.agesignals.model.AgeSignalsErrorCode
import com.google.android.play.agesignals.model.AgeSignalsStatus
import com.google.android.play.agesignals.model.ApplicableAgeFeature
import com.google.android.play.agesignals.model.SignificantChangeStatus
import com.google.android.play.agesignals.testing.FakeAgeSignalsManager
import com.pingolin.note.BuildConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Date
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.tasks.await

/**
 * The store's age answer from Google Play, through the
 * Play Age Signals library.
 *
 * Asked only where a state's law makes Play share it: `getApplicableAgeFeatures`
 * first, and only when it holds MANDATORY_SHARING, `requestAgeSignalsAccess` and
 * then `checkAgeSignals`. Play shows no prompt in those states, and outside them
 * the app asks nothing, so the app never brings up a prompt of its own.
 *
 * Play answers only installs it made (APP_NOT_OWNED otherwise), so a dev build
 * may answer from a test scenario instead ([StoreAgeTestScenario], Google's
 * [FakeAgeSignalsManager]); a prod build never does.
 */
class PlayAgeSignalsSource @Inject constructor(
    @ApplicationContext private val context: Context,
) : StoreAgeSource {

    override val asks: Boolean = true

    private val play: AgeSignalsManager by lazy { AgeSignalsManagerFactory.create(context) }

    override suspend fun ask(host: Activity): StoreAsk {
        val scenario = if (BuildConfig.STORE_AGE_TEST) StoreAgeTestScenario.current(context) else StoreAgeTestScenario.OFF
        val manager = if (scenario != StoreAgeTestScenario.OFF) {
            testManager(scenario, StoreAgeTestScenario.installId(context))
        } else {
            null
        }
        return ask(manager ?: play, host)
    }

    companion object {
        private const val TAG = "StoreAge"

        /**
         * Errors that mean this install or phone can't be answered (no Play, not
         * installed by Play, a library or a phone Play won't serve): they count as
         * an ask. The rest (no network, Play busy or out of date) don't, so the
         * next launch or return to the foreground asks again.
         */
        private val NO_ANSWER_HERE = setOf(
            AgeSignalsErrorCode.API_NOT_AVAILABLE,
            AgeSignalsErrorCode.PLAY_STORE_NOT_FOUND,
            AgeSignalsErrorCode.PLAY_SERVICES_NOT_FOUND,
            AgeSignalsErrorCode.APP_NOT_OWNED,
            AgeSignalsErrorCode.SDK_VERSION_OUTDATED,
            AgeSignalsErrorCode.DEVICE_NOT_SUPPORTED,
        )

        /** One ask through [manager]. Never throws (but for a cancelled coroutine). */
        suspend fun ask(manager: AgeSignalsManager, host: Activity): StoreAsk = try {
            val features = manager.getApplicableAgeFeatures(ApplicableAgeFeaturesRequest.builder().build()).await()
            if (features.features()?.contains(ApplicableAgeFeature.MANDATORY_SHARING) != true) {
                StoreAsk.NotEligible
            } else {
                val access = manager.requestAgeSignalsAccess(
                    AgeSignalsAccessRequest.builder().setActivity(host).build(),
                ).await()
                when (access.ageSignalsStatus()) {
                    AgeSignalsStatus.NOT_SHARED, AgeSignalsStatus.VERIFICATION_REQUIRED -> StoreAsk.NothingShared
                    else -> answerOf(manager.checkAgeSignals(AgeSignalsRequest.builder().build()).await())
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: AgeSignalsException) {
            // The code only: never anything of the answer.
            Log.w(TAG, "no answer from Google Play (${e.errorCode})")
            if (e.errorCode in NO_ANSWER_HERE) StoreAsk.NotEligible else StoreAsk.Failed
        } catch (e: Exception) {
            Log.w(TAG, "no answer from Google Play (${e.javaClass.simpleName})")
            StoreAsk.Failed
        }

        /** Play's answer as the app uses it. A significant-change status is Play saying the person is supervised. */
        private fun answerOf(result: AgeSignalsResult): StoreAsk.Answered {
            val status = result.significantChangeStatus()
            return StoreAsk.Answered(
                StoreAgeAnswer(
                    ageLower = result.ageLower(),
                    supervised = status != null && status != SignificantChangeStatus.UNSPECIFIED,
                    changesApprovedThrough = result.significantChangeApprovalDate()?.time,
                    installId = result.installId(),
                ),
            )
        }

        /**
         * A dev build's test scenario as Google's fake manager, answering as Play
         * would; null for [StoreAgeTestScenario.OFF] (ask Play). [installId] is
         * this install's test id.
         */
        fun testManager(scenario: StoreAgeTestScenario, installId: String, now: Long = System.currentTimeMillis()): AgeSignalsManager? {
            val fake = FakeAgeSignalsManager()
            val mandatory = ApplicableAgeFeaturesResult.builder()
                .setFeatures(setOf(ApplicableAgeFeature.MANDATORY_SHARING)).build()
            fun access(status: Int) = AgeSignalsAccessResult.builder().setAgeSignalsStatus(status).build()
            fun supervised(lower: Int, upper: Int, approvedThrough: Long) = AgeSignalsResult.builder()
                .setAgeRangeSource(AgeRangeSource.TIER_B)
                .setAgeLower(lower)
                .setAgeUpper(upper)
                .setSignificantChangeStatus(SignificantChangeStatus.APPROVED)
                .setSignificantChangeApprovalDate(Date(approvedThrough))
                .setInstallId(installId)
                .build()
            when (scenario) {
                StoreAgeTestScenario.OFF -> return null
                StoreAgeTestScenario.NOT_REQUIRED ->
                    fake.setNextApplicableAgeFeaturesResult(ApplicableAgeFeaturesResult.builder().setFeatures(emptySet()).build())
                StoreAgeTestScenario.NOT_SHARED -> {
                    fake.setNextApplicableAgeFeaturesResult(mandatory)
                    fake.setNextAgeSignalsAccessResult(access(AgeSignalsStatus.NOT_SHARED))
                }
                StoreAgeTestScenario.VERIFICATION_REQUIRED -> {
                    fake.setNextApplicableAgeFeaturesResult(mandatory)
                    fake.setNextAgeSignalsAccessResult(access(AgeSignalsStatus.VERIFICATION_REQUIRED))
                }
                StoreAgeTestScenario.UNDER_13,
                StoreAgeTestScenario.FROM_13_TO_15,
                StoreAgeTestScenario.FROM_16_TO_17,
                StoreAgeTestScenario.CHANGES_WAITING -> {
                    fake.setNextApplicableAgeFeaturesResult(mandatory)
                    fake.setNextAgeSignalsAccessResult(access(AgeSignalsStatus.SHARED))
                    fake.setNextAgeSignalsResult(
                        when (scenario) {
                            StoreAgeTestScenario.UNDER_13 -> supervised(0, 12, now)
                            StoreAgeTestScenario.FROM_16_TO_17 -> supervised(16, 17, now)
                            // Approved through a month ago, before the test change of today.
                            StoreAgeTestScenario.CHANGES_WAITING -> supervised(13, 15, now - 30L * 24 * 60 * 60 * 1000)
                            else -> supervised(13, 15, now)
                        },
                    )
                }
                StoreAgeTestScenario.ADULT -> {
                    fake.setNextApplicableAgeFeaturesResult(mandatory)
                    fake.setNextAgeSignalsAccessResult(access(AgeSignalsStatus.SHARED))
                    fake.setNextAgeSignalsResult(
                        AgeSignalsResult.builder().setAgeRangeSource(AgeRangeSource.TIER_C).setAgeLower(18).build(),
                    )
                }
                StoreAgeTestScenario.APP_NOT_OWNED ->
                    fake.setNextApplicableAgeFeaturesException(AgeSignalsException(AgeSignalsErrorCode.APP_NOT_OWNED))
                StoreAgeTestScenario.NETWORK_ERROR ->
                    fake.setNextApplicableAgeFeaturesException(AgeSignalsException(AgeSignalsErrorCode.NETWORK_ERROR))
            }
            return fake
        }
    }
}
