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
package com.pingolin.note.widget

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A note's text as the widgets and the pinned note show it (WidgetText), read
 * the way the note cards read it. The cases come from one
 * list, written out as the iOS app's WidgetTextTests too, so the two apps read
 * a note alike.
 */
class WidgetTextTest {
    @Test
    fun `a table reads as its rows' cells, without its delimiter row`() {
        assertEquals("Shopping:\nItem · Qty · Price\nMilk · 2 · 1.20\nBread · 1\nDone.", WidgetText.plain("Shopping:\n| Item | Qty | Price |\n| :--- | :-: | ---: |\n| Milk | 2 | 1.20 |\n| Bread | 1 |  |\nDone."))
    }

    @Test
    fun `the bare shape and an escaped pipe`() {
        assertEquals("a · b\n1 · x|y", WidgetText.plain("a | b\n--- | ---\n1 | x\\|y"))
    }

    @Test
    fun `marks inside cells go too`() {
        assertEquals("Item · Qty\nMilk · 2", WidgetText.plain("| **Item** | [Qty](https://example.com) |\n| --- | --- |\n| `Milk` | 2 |"))
    }

    @Test
    fun `a pipe that is not in a table is not read as one`() {
        assertEquals("cost | 5", WidgetText.plain("cost | 5\n----"))
        assertEquals("a | b", WidgetText.plain("a | b"))
        assertEquals("| a | b |\n| - | - |", WidgetText.plain("```\n| a | b |\n| - | - |\n```"))
        assertEquals("| a | b |\n| - | - |", WidgetText.plain("\$\$\n| a | b |\n| - | - |\n\$\$"))
        assertEquals("a | b\n| - | - |", WidgetText.plain("# a | b\n| - | - |"))
    }

    @Test
    fun `a checklist as the web saves it`() {
        assertEquals("☐\uFE0E Milk\n☑\uFE0E Eggs\n☑\uFE0E Tea\n☐\uFE0E", WidgetText.plain("- [ ] Milk\n- [x] Eggs\n- [X] Tea\n- [ ] "))
    }

    @Test
    fun `bullets, nested and numbered`() {
        assertEquals("• one\n  • two\n    ☐\uFE0E three\n1. four", WidgetText.plain("* one\n  + two\n    - [ ] three\n1. four"))
    }

    @Test
    fun `headings and emphasis lose their marks`() {
        assertEquals("Trip\nDay 1\nPack the tent, maps and snacks food.", WidgetText.plain("# Trip\n## Day 1\nPack the **tent**, _maps_ and ~~snacks~~ *food*."))
    }

    @Test
    fun `stars and underscores that are not marks stay`() {
        assertEquals("2 * 3 * 4, snake_case_name, both and strong", WidgetText.plain("2 * 3 * 4, snake_case_name, ***both*** and __strong__"))
    }

    @Test
    fun `links and pictures read as their text, and a picture's own line goes`() {
        assertEquals("See the map.\nHere is a logo.", WidgetText.plain("See [the map](https://example.com/map).\n![photo.jpg](attachment:0b7e2c1a-3f4d-4e5f-8a9b-1c2d3e4f5a6b)\nHere is ![a logo](https://example.com/l.png)."))
    }

    @Test
    fun `code and math stay as typed, and their fences go`() {
        assertEquals("Run:\nnpm i **x**\na_1 + b_1\nUse **raw** and \$a*b*c\$ for \$5 or \$10.", WidgetText.plain("Run:\n```sh\nnpm i **x**\n```\n\$\$\na_1 + b_1\n\$\$\nUse `**raw**` and \$a*b*c\$ for \$5 or \$10."))
    }

    @Test
    fun `quotes, callouts and rules`() {
        assertEquals("Mind the gap\nStand back\nBody\nnested\nAfter", WidgetText.plain("> [!warning] Mind the gap\n> Stand **back**\n>\n---\n> [!note]\n> Body\n> > nested\nAfter"))
    }

    @Test
    fun `a backslash-escaped mark is that character`() {
        assertEquals("# Not a heading\n- not a bullet\n2*3*4 and _x_ and **not bold**", WidgetText.plain("\\# Not a heading\n\\- not a bullet\n2\\*3\\*4 and \\_x\\_ and \\**not bold**"))
    }

    @Test
    fun `empty lines and Windows line ends go`() {
        assertEquals("One\nTwo", WidgetText.plain("\n\nOne\n\n\n  \nTwo\n"))
        assertEquals("A\n☑\uFE0E b", WidgetText.plain("# A\r\n- [x] b\r\n"))
    }

    @Test
    fun `the text stops once the limit is in hand`() {
        assertEquals("one", WidgetText.plain("one\ntwo\nthree", limit = 4))
        assertEquals("one\ntwo", WidgetText.plain("one\ntwo\nthree", limit = 5))
    }

    @Test
    fun `a cell's marks go`() {
        assertEquals("a b d", WidgetText.inline("**a** [b](https://c.example) `d`"))
    }

    @Test
    fun `cells split on the pipes a row has, outer ones optional`() {
        assertEquals(listOf("a", "b"), WidgetText.cells("| a | b |"))
        assertEquals(listOf("a", "b"), WidgetText.cells("a | b"))
        assertEquals(listOf("x|y", "z"), WidgetText.cells("| x\\|y | z |"))
    }
}
