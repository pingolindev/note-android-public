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

import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class DocumentScanBrokerTest {
    @After fun reset() {
        DocumentScanBroker.starter = null
        DocumentScanBroker.finish(ScanResult.Failed)
    }

    @Test
    fun aScanWaitsForTheScannersAnswer() = runTest {
        var opened = 0
        DocumentScanBroker.starter = { opened++; true }
        val result = async { DocumentScanBroker.scan() }
        yield()
        assertEquals(1, opened)
        DocumentScanBroker.finish(ScanResult.Scanned("b1"))
        assertEquals(ScanResult.Scanned("b1"), result.await())
    }

    @Test
    fun noActivityInFrontFailsAtOnce() = runTest {
        assertEquals(ScanResult.Failed, DocumentScanBroker.scan())
        DocumentScanBroker.starter = { false }
        assertEquals(ScanResult.Failed, DocumentScanBroker.scan())
    }

    @Test
    fun oneScanAtATime() = runTest {
        DocumentScanBroker.starter = { true }
        val first = async { DocumentScanBroker.scan() }
        yield()
        assertEquals(ScanResult.Failed, DocumentScanBroker.scan())
        DocumentScanBroker.finish(ScanResult.Cancelled)
        assertEquals(ScanResult.Cancelled, first.await())
    }

    @Test
    fun anAnswerWithNoScanWaitingIsDropped() = runTest {
        DocumentScanBroker.finish(ScanResult.Scanned("stray"))
        DocumentScanBroker.starter = { true }
        val next = async { DocumentScanBroker.scan() }
        yield()
        DocumentScanBroker.finish(ScanResult.Cancelled)
        assertTrue(next.await() is ScanResult.Cancelled)
    }

    @Test
    fun theFileIsNamedForWhenItWasScanned() {
        val at = Calendar.getInstance().apply { set(2026, Calendar.NOVEMBER, 27, 9, 5) }.time
        assertEquals("Scan 2026-11-27 09.05.pdf", DocumentScanBroker.fileName(at))
    }
}
