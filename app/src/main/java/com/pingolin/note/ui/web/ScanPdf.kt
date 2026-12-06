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

import java.io.ByteArrayOutputStream
import java.util.Locale

/**
 * Scanned pages as one PDF: each page a JPEG drawn over the whole page, 612 pt
 * wide (US Letter's width) and as tall as its image's shape, the JPEG stored as
 * it is (DCTDecode), nothing re-encoded. The same shape as the iOS app's
 * ScanPDF.
 *
 * Google's scanner can make the PDF itself, but of full-resolution images:
 * about 7 MB a page as measured, so a few scans would fill the
 * free plan's 100 MB. The app asks it for the pages' images instead, shrinks
 * them (ScanPages) and writes the PDF here. Plain bytes, no Android types, so
 * it has its own tests.
 */
object ScanPdf {
    const val PAGE_WIDTH = 612.0

    /** One page: its image's size in pixels, and the JPEG. */
    class Page(val width: Int, val height: Int, val jpeg: ByteArray)

    fun write(pages: List<Page>): ByteArray {
        require(pages.isNotEmpty()) { "no pages" }
        val out = ByteArrayOutputStream()
        val offsets = mutableListOf<Int>()
        fun text(s: String) = out.write(s.toByteArray(Charsets.ISO_8859_1))
        fun obj(num: Int, body: () -> Unit) {
            check(num == offsets.size + 1) { "objects out of order" }
            offsets += out.size()
            text("$num 0 obj\n")
            body()
            text("\nendobj\n")
        }
        fun stream(dict: String, data: ByteArray) {
            text("<< $dict /Length ${data.size} >>\nstream\n")
            out.write(data)
            text("\nendstream")
        }

        text("%PDF-1.4\n%âãÏÓ\n")
        // 1 the catalog, 2 the page tree, then three objects a page: the page,
        // its contents, its image.
        val kids = pages.indices.joinToString(" ") { "${3 + it * 3} 0 R" }
        obj(1) { text("<< /Type /Catalog /Pages 2 0 R >>") }
        obj(2) { text("<< /Type /Pages /Kids [$kids] /Count ${pages.size} >>") }
        pages.forEachIndexed { i, p ->
            require(p.width > 0 && p.height > 0) { "an empty page" }
            val page = 3 + i * 3
            val w = num(PAGE_WIDTH)
            val h = num(PAGE_WIDTH * p.height / p.width)
            obj(page) {
                text("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 $w $h] " +
                    "/Resources << /XObject << /Im0 ${page + 2} 0 R >> >> /Contents ${page + 1} 0 R >>")
            }
            obj(page + 1) { stream("", "q $w 0 0 $h 0 0 cm /Im0 Do Q".toByteArray(Charsets.ISO_8859_1)) }
            obj(page + 2) {
                stream(
                    "/Type /XObject /Subtype /Image /Width ${p.width} /Height ${p.height} " +
                        "/ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode",
                    p.jpeg,
                )
            }
        }
        val xref = out.size()
        text("xref\n0 ${offsets.size + 1}\n0000000000 65535 f \n")
        for (o in offsets) text(String.format(Locale.US, "%010d 00000 n \n", o))
        text("trailer\n<< /Size ${offsets.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        return out.toByteArray()
    }

    private fun num(v: Double): String = String.format(Locale.US, "%.2f", v)
}
