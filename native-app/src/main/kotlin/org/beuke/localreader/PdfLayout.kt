/*
 * Adapted from Kanti Voice PdfLayout.kt, revision 4d73083.
 * Copyright 2026 Kanti AI (https://kantiai.com).
 * Licensed under Apache License 2.0; see docs/third-party/kanti-LICENSE.
 * Modified for Lorevelin's PDF import pipeline.
 */
package org.beuke.localreader

import java.text.Normalizer
import kotlin.math.abs

/** Co-ordinates are in points from the top left of the displayed page. */
internal data class Glyph(val x: Float, val y: Float, val width: Float, val height: Float, val text: String)
internal data class Row(val x: Float, val right: Float, val y: Float, val height: Float, val text: String)

internal class PdfLayout(glyphs: List<Glyph>, width: Float, private val height: Float) {
    private companion object {
        const val LINE_BASELINE_FACTOR = .36f
        const val MIN_LINE_TOLERANCE = 1.5f
        const val MAX_LINE_TOLERANCE = 4f
        const val DUPLICATE_TOLERANCE = .5f
        const val MIN_COLUMN_GAP = 8f
        const val COLUMN_GAP_FACTOR = 1.2f
        const val MIN_WORD_GAP = .9f
        const val WORD_GAP_FACTOR = .17f
        const val LEFT_START = .32f
        const val LEFT_END = .33f
        const val CENTER_TOLERANCE = 2f
        const val RIGHT_START = .62f
        const val RIGHT_END = .68f
        const val MIN_COLUMN_ROWS = 3
        const val SPAN_LEFT_GAP = 6f
        const val SPAN_RIGHT_GAP = 4f
        const val TOP_ALLOWANCE = 36f
        const val BOTTOM_ALLOWANCE = 31f
        const val UPPER_MARGIN = .115f
        const val LOWER_MARGIN = .89f
        const val MAX_RUNNING_TEXT = 110
        const val MAX_DUPLICATE_ROWS = 12
        const val HEADER_TOLERANCE = 4f
        const val MIN_LINE_STEP = 1f
        const val PARAGRAPH_GAP = 2.25f
        const val FONT_CHANGE = 2.8f
        const val INDENT = 8f
    }

    private val rows: List<Row>
    private val digits = Regex("""\d+""")
    private val folio = Regex(
        """(?i)^[\s|\-–]*(?:page\s*)?(?:\d{1,6}|[ivxlcdm]{1,8})(?:\s*(?:of|/)\s*\d+)?[\s|\-–]*$""",
    )

    init {
        val lines = ArrayList<Row>()
        val sorted = glyphs.sortedBy { it.y }
        var from = 0
        while (from < sorted.size) {
            val a = sorted[from]
            var to = from + 1
            val tolerance = (a.height * LINE_BASELINE_FACTOR).coerceIn(MIN_LINE_TOLERANCE, MAX_LINE_TOLERANCE)
            while (to < sorted.size && sorted[to].y - a.y <= tolerance) to++
            val across = sorted.subList(from, to).sortedBy { it.x }
            val text = StringBuilder()
            var left = a.x
            var right = 0f
            var high = 0f
            fun flush() {
                val raw = Normalizer.normalize(text.toString().trim(), Normalizer.Form.NFKC)
                if (raw.isNotEmpty()) lines += Row(left, right, a.y, high, raw)
                text.setLength(0)
                high = 0f
            }
            var previous: Glyph? = null
            for (g in across) {
                if (g.text.isBlank()) {
                    if (text.isNotEmpty() && text.last() != ' ') text.append(' ')
                } else if (previous?.text == g.text && abs(previous.x - g.x) < DUPLICATE_TOLERANCE) {
                    continue
                } else {
                    previous = g
                    val gap = g.x - right
                    if (text.isNotEmpty() &&
                        gap > maxOf(MIN_COLUMN_GAP, minOf(high, g.height) * COLUMN_GAP_FACTOR)) flush()
                    if (text.isEmpty()) left = g.x
                    else if (gap > maxOf(MIN_WORD_GAP, minOf(high, g.height) * WORD_GAP_FACTOR) &&
                        text.last() != ' ') text.append(' ')
                    text.append(g.text)
                    right = g.x + g.width
                    high = maxOf(high, g.height)
                }
            }
            flush()
            from = to
        }
        rows = columns(lines, width)
    }

    // Find a sustained gutter, allowing the title and abstract to span both
    // columns. Short ragged lines alone do not establish a second column.
    private fun columns(lines: List<Row>, width: Float): List<Row> {
        val center = width / 2
        val left = lines.filter { it.x < width * LEFT_START && it.right in width * LEFT_END..center + CENTER_TOLERANCE }
        val right = lines.filter {
            it.x in center - CENTER_TOLERANCE..width * RIGHT_START && it.right > width * RIGHT_END
        }
        if (left.size < MIN_COLUMN_ROWS || right.size < MIN_COLUMN_ROWS) return lines
        val cut = right.map { it.x }.sorted()[right.size / MIN_COLUMN_ROWS] - CENTER_TOLERANCE
        val span = lines.filter { it.x < cut - SPAN_LEFT_GAP && it.right > cut + SPAN_RIGHT_GAP }
        return if (span.size > minOf(left.size, right.size)) lines else reorderColumns(lines, left, right, cut)
    }

    private fun reorderColumns(lines: List<Row>, left: List<Row>, right: List<Row>, cut: Float): List<Row> {
        // Include the short heading and figure labels directly above the
        // first full line. A chart at upper right belongs after the left text.
        val top = minOf(left.first().y, right.first().y) - TOP_ALLOWANCE
        val bottom = maxOf(left.last().y, right.last().y) + BOTTOM_ALLOWANCE
        val out = ArrayList<Row>()
        val delayed = ArrayList<Row>()
        for (line in lines) {
            when {
                line.y < top - 1 || line.y > bottom ||
                    (line.x < cut - SPAN_LEFT_GAP && line.right > cut + SPAN_RIGHT_GAP) -> {
                    out.addAll(delayed)
                    delayed.clear()
                    out += line
                }
                line.x >= cut -> delayed += line
                else -> out += line
            }
        }
        return out + delayed
    }

    private fun margin(r: Row) = r.y < height * UPPER_MARGIN || r.y > height * LOWER_MARGIN
    private fun key(r: Row) = digits.replace(r.text.lowercase(), "#")
    private val running = rows.filter { margin(it) && it.text.length <= MAX_RUNNING_TEXT }.groupBy(::key)
        .mapValues { (_, group) -> group.take(MAX_DUPLICATE_ROWS).map { it.y } }

    private fun isRunningMargin(row: Row, neighbours: Iterable<PdfLayout>): Boolean =
        margin(row) && (folio.matches(row.text) || (row.text.length <= MAX_RUNNING_TEXT &&
            neighbours.any { page -> page.running[key(row)].orEmpty().any { abs(it - row.y) < HEADER_TOLERANCE } }))

    private fun shouldJoin(out: StringBuilder, previous: Row, row: Row): Boolean =
        out.length >= 2 && out.last() in "-\u00ad\u2010" && out[out.length - 2].isLetter() &&
            row.text.first().isLowerCase() && row.y - previous.y > MIN_LINE_STEP && row.x < previous.right

    private fun paragraphBreak(previous: Row, row: Row): Boolean =
        row.y - previous.y > PARAGRAPH_GAP * maxOf(previous.height, row.height) ||
            abs(previous.height - row.height) > FONT_CHANGE ||
            (previous.text.endsWith('.') && row.x > previous.x + INDENT)

    fun prose(neighbours: Iterable<PdfLayout>): String {
        val out = StringBuilder()
        var previous: Row? = null
        for (row in rows) {
            if (isRunningMargin(row, neighbours)) continue
            val prior = previous
            if (prior != null) {
                when {
                    shouldJoin(out, prior, row) -> out.setLength(out.length - 1)
                    paragraphBreak(prior, row) -> out.append('\n')
                    else -> out.append(' ')
                }
            }
            out.append(row.text)
            previous = row
        }
        // Keep a trailing soft hyphen for the page-turn repair stage.
        return out.toString().dropLastWhile { it.isWhitespace() }.let {
            it.dropLast(1).replace("\u00ad", "") + it.takeLast(1)
        }
    }
}

/** Move a word suffix to the preceding page only on an explicit line-end hyphen. */
internal fun joinPageTurn(previous: String, next: String): Pair<String, String> {
    val split = previous.length >= 2 && previous.last() in "-\u00ad\u2010" &&
        previous[previous.lastIndex - 1].isLetter() && next.firstOrNull()?.isLowerCase() == true
    if (!split) return previous.replace("\u00ad", "") to next
    val suffix = next.takeWhile { it.isLetter() }
    return previous.dropLast(1) + suffix to next.removePrefix(suffix).trimStart()
}
