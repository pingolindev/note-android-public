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

/**
 * A note's text for a glance: the home-screen widgets and the pinned note's
 * notification.
 *
 * WHY THIS EXISTS
 *   A note's text reached the widget as typed: a table as
 *   `| Milk | 2 |` rows, a checklist as `- [ ] Milk`, a picture in the text as
 *   `![photo.jpg](attachment:…)`, `**bold**` and `# Heading` with their marks.
 *
 * Read the way the note cards read it (note ui lib/markdown.ts,
 * renderMarkdown), as text: a table's rows as their cells ("Milk · 2"), no
 * delimiter row; checkboxes as ☐ and ☑ in text style (U+FE0E: Samsung's
 * font draws them as emoji otherwise), bullets as •; headings, quotes and
 * callouts without their marks; a picture's own line, a `---` rule, empty
 * lines and code and math fences left out (what is inside a fence stays as
 * typed); links and pictures in a line as their text; bold, italic and
 * strike without their marks, code spans and `$math$` as typed. A
 * backslash-escaped character is that character, as the cards show it.
 * The iOS app does the same (WidgetText.swift), with the same test cases.
 */
object WidgetText {
    private val DELIMITER_ROW =
        Regex("""^[ \t]*\|?[ \t]*:?-+:?[ \t]*(\|[ \t]*:?-+:?[ \t]*)*\|?[ \t]*$""")
    private val HEADING = Regex("""^#{1,6} .+""")
    private val MATH_FENCE = Regex("""^\$\$\s*$""")

    // ASCII word characters, as JavaScript's \w.
    private val PICTURE_LINE = Regex(
        """^\s*!\[[^\]\n]*\]\(attachment:[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\)\s*$""",
    )
    private val CALLOUT_OPEN = Regex("""^> \[![A-Za-z0-9_]+\]\s?(.*)$""")
    private val HEADING_LINE = Regex("""^(#{1,6}) (.+)$""")
    private val RULE_LINE = Regex("""^ {0,3}(?:-{3,}|\*{3,}|_{3,})\s*$""")
    private val UNCHECKED_BOX = Regex("""^(\s*)[*+-] \[ \](?: |$)""")
    private val CHECKED_BOX = Regex("""^(\s*)[*+-] \[[xX]\](?: |$)""")
    private val BULLET = Regex("""^(\s*)[*+-] (?=\S)""")
    private val INLINE_MATH = Regex("""(?<![\\$])\$[^\s$](?:[^$\n]*?[^\s$])?\$(?![0-9])""")
    private val CODE_SPAN = Regex("""`([^`]+)`""")
    private val PICTURE = Regex("""!\[([^\]\n]*)\]\([^)\s]*\)""")
    private val LINK = Regex("""\[(.+?)\]\((.+?)\)""")
    private val STRONG_UNDERSCORE = Regex("""(?<![A-Za-z0-9_])__(.+?)__(?![A-Za-z0-9_])""")
    private val EM_UNDERSCORE = Regex("""(?<![A-Za-z0-9_])_(?!_)(.+?)(?<!_)_(?![A-Za-z0-9_])""")
    private val STRONG_STAR = Regex("""\*\*(.+?)\*\*""")
    private val STRIKE = Regex("""~~(.+?)~~""")
    private val EM_STAR = Regex("""\*(?!\s)(.+?)(?<!\s)\*""")
    private const val STASH = '\uE200'
    private val STASHED = Regex("$STASH([0-9]+)$STASH")
    private const val ESCAPE_BASE = 0xE100

    /** A row's cells: one leading and one trailing pipe go; `\|` is a pipe in a cell. */
    internal fun cells(row: String): List<String> {
        var s = row.trim()
        if (s.startsWith("|")) s = s.substring(1)
        if (s.endsWith("|") && !s.endsWith("\\|")) s = s.dropLast(1)
        val out = mutableListOf<String>()
        val cell = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c == '\\' && i + 1 < s.length && s[i + 1] == '|' -> { cell.append('|'); i += 2 }
                c == '|' -> { out.add(cell.toString().trim()); cell.clear(); i++ }
                else -> { cell.append(c); i++ }
            }
        }
        out.add(cell.toString().trim())
        return out
    }

    private fun rowText(row: String): String =
        cells(row).map { inline(it) }.filter { it.isNotEmpty() }.joinToString(" · ")

    /** The text, or once [limit] characters are in hand, no more lines. */
    fun plain(body: String, limit: Int = Int.MAX_VALUE): String {
        val lines = body.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val out = ArrayList<String>()
        var count = 0
        var inCode = false
        var inMath = false
        var i = 0
        fun keep(text: String) {
            val t = text.trimEnd(' ', '\t')
            if (t.isBlank()) return
            out.add(t)
            count += t.length + 1
        }
        while (i < lines.size && count < limit) {
            val line = lines[i]
            i++
            when {
                inCode -> if (line.startsWith("```")) inCode = false else keep(line)
                inMath -> if (MATH_FENCE.matches(line)) inMath = false else keep(line)
                MATH_FENCE.matches(line) -> inMath = true
                line.startsWith("```") -> inCode = true
                line.contains('|') && !HEADING.matches(line) && i < lines.size &&
                    DELIMITER_ROW.matches(lines[i]) && cells(line).size == cells(lines[i]).size -> {
                    keep(rowText(line))
                    i++
                    while (i < lines.size && lines[i].contains('|') && lines[i].isNotBlank()) {
                        keep(rowText(lines[i]))
                        i++
                    }
                }
                else -> blockLine(line)?.let { keep(it) }
            }
        }
        return out.joinToString("\n")
    }

    /** One line outside a fence or table, or null when it is left out. */
    private fun blockLine(raw: String): String? {
        if (PICTURE_LINE.matches(raw)) return null
        var line = raw
        val callout = CALLOUT_OPEN.matchEntire(line)
        if (callout != null) {
            line = callout.groupValues[1]
        } else {
            while (line.startsWith(">")) {
                line = line.substring(1)
                if (line.startsWith(" ")) line = line.substring(1)
            }
        }
        var p = protect(line)
        val heading = HEADING_LINE.matchEntire(p)
        if (heading != null) {
            p = heading.groupValues[2]
        } else if (RULE_LINE.matches(p)) {
            return null
        } else {
            p = UNCHECKED_BOX.replace(p) { "${it.groupValues[1]}☐\uFE0E " }
            p = CHECKED_BOX.replace(p) { "${it.groupValues[1]}☑\uFE0E " }
            p = BULLET.replace(p) { "${it.groupValues[1]}• " }
        }
        return restore(inlineMarks(p))
    }

    /** A line's inline marks gone (a table cell's). */
    internal fun inline(text: String): String = restore(inlineMarks(protect(text)))

    // Backslash escapes, as lib/markdown.ts protectEscapes: each escaped ASCII
    // punctuation character becomes a private-use character (U+E100 + its
    // code), so no rule sees it; an escaped `, *, _ or ~ takes the rest of its
    // run with it. A code span is copied as it is.
    private fun protect(line: String): String {
        val out = StringBuilder(line.length)
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            if (ch == '`') {
                var run = 0
                while (i + run < line.length && line[i + run] == '`') run++
                val ticks = "`".repeat(run)
                val close = line.indexOf(ticks, i + run)
                if (close != -1 && (close + run >= line.length || line[close + run] != '`')) {
                    out.append(line, i, close + run)
                    i = close + run
                } else {
                    out.append(ticks)
                    i += run
                }
                continue
            }
            if (ch == '\\' && i + 1 < line.length && isPunctuation(line[i + 1])) {
                val d = line[i + 1]
                val escaped = (ESCAPE_BASE + d.code).toChar()
                out.append(escaped)
                i += 2
                if (d == '`' || d == '*' || d == '_' || d == '~') {
                    while (i < line.length && line[i] == d) { out.append(escaped); i++ }
                }
                continue
            }
            out.append(ch)
            i++
        }
        return out.toString()
    }

    private fun isPunctuation(c: Char): Boolean =
        c.code in 0x21..0x2F || c.code in 0x3A..0x40 || c.code in 0x5B..0x60 || c.code in 0x7B..0x7E

    private fun restore(text: String): String = buildString(text.length) {
        for (c in text) append(if (c.code in ESCAPE_BASE..ESCAPE_BASE + 0x7F) (c.code - ESCAPE_BASE).toChar() else c)
    }

    // Inline marks, in lib/markdown.ts inlineFormat's order. Math, code spans,
    // pictures and links are set aside first, so no later rule sees into them.
    private fun inlineMarks(text: String): String {
        val kept = ArrayList<String>()
        fun stash(s: String): String {
            kept.add(s)
            return "$STASH${kept.size - 1}$STASH"
        }
        var s = text
        s = INLINE_MATH.replace(s) { stash(it.value) }
        s = CODE_SPAN.replace(s) { stash(it.groupValues[1]) }
        s = PICTURE.replace(s) { stash(it.groupValues[1]) }
        s = LINK.replace(s) { stash(it.groupValues[1]) }
        s = STRONG_UNDERSCORE.replace(s) { it.groupValues[1] }
        s = EM_UNDERSCORE.replace(s) { it.groupValues[1] }
        s = STRONG_STAR.replace(s) { it.groupValues[1] }
        s = STRIKE.replace(s) { it.groupValues[1] }
        s = EM_STAR.replace(s) { it.groupValues[1] }
        return STASHED.replace(s) { m -> m.groupValues[1].toIntOrNull()?.let { kept.getOrNull(it) } ?: "" }
    }
}
