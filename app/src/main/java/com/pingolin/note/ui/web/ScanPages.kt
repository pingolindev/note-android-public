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

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * A scanned page's image (from Google's scanner, already cropped and upright),
 * shrunk for its PDF (ScanPdf): no more than [MAX_SIDE] pixels on its long
 * side, as a JPEG at [QUALITY]. About 0.3 to 0.6 MB a page where the scanner's
 * own PDF took 7. The same numbers as the iOS app's ScanPDF.
 */
object ScanPages {
    const val MAX_SIDE = 2200
    const val QUALITY = 72

    /** The page, or null when it cannot be read as an image. */
    fun shrink(resolver: ContentResolver, uri: Uri): ScanPdf.Page? =
        try {
            read(resolver, uri)
        } catch (e: java.io.IOException) {
            null
        } catch (e: SecurityException) {
            null
        }

    private fun read(resolver: ContentResolver, uri: Uri): ScanPdf.Page? {
        // A bounds-only decode returns null by design: the size is in `bounds`.
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val head = resolver.openInputStream(uri) ?: return null
        head.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        // Decoded at a power of two at or above the size wanted, then scaled.
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_SIDE) sample *= 2
        val decoded = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return null
        val side = max(decoded.width, decoded.height)
        val bitmap = if (side > MAX_SIDE) {
            val f = MAX_SIDE.toFloat() / side
            Bitmap.createScaledBitmap(decoded, (decoded.width * f).roundToInt(), (decoded.height * f).roundToInt(), true)
                .also { if (it !== decoded) decoded.recycle() }
        } else {
            decoded
        }
        return try {
            val out = ByteArrayOutputStream()
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, QUALITY, out)) null
            else ScanPdf.Page(bitmap.width, bitmap.height, out.toByteArray())
        } finally {
            bitmap.recycle()
        }
    }
}
