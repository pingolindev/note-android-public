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
 */package com.pingolin.note.collab

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The anchor around the SDK's share-seal checker and opener (signature pairs required on Note's shares). */
class AnchoredShareSealsTest {

    private val item = "1a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d"
    private val key = ByteArray(32) { 7 }

    private class MapAnchor : SharePairsAnchor {
        val from = mutableMapOf<String, Long>()
        override fun halfRequired(itemId: String, generation: Long) = from[itemId]?.let { generation >= it } ?: false
        override fun noteVerifiedHalf(itemId: String, generation: Long) {
            if ((from[itemId] ?: Long.MAX_VALUE) > generation) from[itemId] = generation
        }
    }

    private var calls = 0
    private fun checker(verdict: String) = ShareSealChecker { _, _, _, _, _, _, _, _, _, _ -> calls++; verdict }
    private fun opener(result: ByteArray?) = object : ShareSealOpener {
        override fun canOpen() = true
        override fun open(
            sealBase64: String, signatureHex: String, signerHex: String, senderUserId: String,
            recipientUserId: String, itemId: String, generation: UInt, mldsaHalfHex: String?, signerMldsaHex: String?,
        ): ByteArray? { calls++; return result }
    }

    private fun ShareSealChecker.at(generation: Int, half: String?, pinned: String?) =
        check(key, "seal", "sig", "signer", "sender", "me", item, generation.toUInt(), half, pinned)
    private fun ShareSealOpener.at(generation: Int, half: String?, pinned: String?) =
        open("seal", "sig", "signer", "sender", "me", item, generation.toUInt(), half, pinned)

    @Test
    fun `a checked half sets the anchor, and from it on a seal without one is aside without asking`() {
        val anchors = MapAnchor()
        val c = AnchoredShareSealChecker(checker("same"), anchors)
        assertEquals("same", c.at(3, null, "pinned"))
        assertFalse(anchors.halfRequired(item, 3))
        assertEquals("same", c.at(3, "half", "pinned"))
        assertTrue(anchors.halfRequired(item, 3))
        val before = calls
        assertEquals("aside", c.at(4, null, "pinned"))
        assertEquals("not asked", before, calls)
        assertEquals("same", c.at(2, null, "pinned"))
    }

    @Test
    fun `a half under no pinned key, or a seal that does not stand, sets nothing`() {
        val anchors = MapAnchor()
        AnchoredShareSealChecker(checker("same"), anchors).at(3, "half", null)
        AnchoredShareSealChecker(checker("another"), anchors).at(3, "half", "pinned")
        AnchoredShareSealChecker(checker("aside"), anchors).at(3, "half", "pinned")
        assertFalse(anchors.halfRequired(item, 3))
    }

    @Test
    fun `a seal alone without its half opens nothing from the anchor on`() {
        val anchors = MapAnchor()
        val o = AnchoredShareSealOpener(opener(key), anchors)
        assertArrayEquals(key, o.at(5, "half", "pinned"))
        assertTrue(anchors.halfRequired(item, 5))
        assertNull(o.at(6, null, "pinned"))
        assertArrayEquals(key, o.at(4, null, "pinned"))
        assertArrayEquals(key, o.at(6, "half", "pinned"))
        val none = MapAnchor()
        AnchoredShareSealOpener(opener(null), none).at(5, "half", "pinned")
        assertFalse("nothing opened: nothing set", none.halfRequired(item, 5))
    }
}
