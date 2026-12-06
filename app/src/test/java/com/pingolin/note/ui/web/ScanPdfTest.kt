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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanPdfTest {
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3, 0xFF.toByte(), 0xD9.toByte())

    private fun latin1(b: ByteArray) = String(b, Charsets.ISO_8859_1)

    @Test
    fun eachPageIsItsImagesShapeAndTheImageGoesInAsItIs() {
        val pdf = ScanPdf.write(listOf(ScanPdf.Page(600, 800, jpeg), ScanPdf.Page(800, 600, jpeg)))
        val s = latin1(pdf)
        assertTrue(s.startsWith("%PDF-1.4\n"))
        assertTrue(s.endsWith("%%EOF\n"))
        assertTrue(s.contains("/Type /Pages /Kids [3 0 R 6 0 R] /Count 2"))
        assertTrue(s.contains("/MediaBox [0 0 612.00 816.00]"))
        assertTrue(s.contains("/MediaBox [0 0 612.00 459.00]"))
        assertTrue(s.contains("/Width 600 /Height 800 /ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode /Length 7"))
        // The JPEG's own bytes, once per page.
        assertEquals(2, Regex(Regex.escape(latin1(jpeg))).findAll(s).count())
    }

    @Test
    fun theXrefPointsAtEachObjectAndStartxrefAtTheXref() {
        val s = latin1(ScanPdf.write(listOf(ScanPdf.Page(10, 20, jpeg))))
        val xrefAt = Regex("startxref\n(\\d+)\n").find(s)!!.groupValues[1].toInt()
        assertTrue(s.startsWith("xref\n", xrefAt))
        val entries = Regex("(\\d{10}) 00000 n ").findAll(s).map { it.groupValues[1].toInt() }.toList()
        assertEquals(5, entries.size) // catalog, pages, page, contents, image
        entries.forEachIndexed { i, at -> assertTrue("object ${i + 1}", s.startsWith("${i + 1} 0 obj\n", at)) }
        assertTrue(s.contains("trailer\n<< /Size 6 /Root 1 0 R >>"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun noPagesNoPdf() {
        ScanPdf.write(emptyList())
    }
}
