package dev.idoodler.labimporter.core.parse

import kotlin.math.abs

/** A line of text and where it is on its page, measured from the top left (any unit, the same for both axes). */
data class PositionedLine(val text: String, val left: Double, val top: Double, val height: Double) {
    internal val middle: Double get() = top + height / 2
}

/**
 * Puts the date a report prints at the right of each test back beside it.
 *
 * Function Health prints a test's name with its date far to the right and the result
 * below. Text recognition and PDFKit read the names first and the page's dates after
 * them, in one block, so nothing says any more which result is of which day.
 */
object PageLayout {

    /**
     * The page's text, one line each in the order of [lines], with every such date on the line
     * below its result; null for a page that isn't laid out that way (its text stays as it was read).
     */
    fun textWithDatesBesideResults(lines: List<PositionedLine>): String? {
        val dates = lines.indices.filter { StackedRows.DATE_LINE.matches(lines[it].text) }
        val dateOfResult = mutableMapOf<Int, Int>()
        for (date in dates) {
            val name = nameBeside(lines, date) ?: continue
            val result = lineBelow(lines, name) ?: continue
            dateOfResult.getOrPut(result) { date }
        }
        // "Collected  Nov 3, 2026" over "Reported  Nov 4, 2026" is no test over its result.
        val overResults = dateOfResult.keys.count { StackedRows.isResult(lines[it].text) }
        if (overResults == 0 || overResults * 2 < dateOfResult.size) return null
        val moved = dateOfResult.values.toSet()
        return lines.indices.filter { it !in moved }
            .flatMap { index -> listOfNotNull(lines[index].text, dateOfResult[index]?.let { lines[it].text }) }
            .joinToString("\n")
    }

    /** The leftmost line on the same row as the date at [date]. */
    private fun nameBeside(lines: List<PositionedLine>, date: Int): Int? =
        lines.indices.filter { index ->
            val line = lines[index]
            line.left < lines[date].left && !StackedRows.DATE_LINE.matches(line.text) &&
                abs(line.middle - lines[date].middle) < maxOf(line.height, lines[date].height) * SAME_ROW
        }.minByOrNull { lines[it].left }

    /** The next line below the one at [name] that starts where it does. */
    private fun lineBelow(lines: List<PositionedLine>, name: Int): Int? {
        val above = lines[name]
        return lines.indices.filter { index ->
            val distance = lines[index].middle - above.middle
            distance > above.height * SAME_ROW && distance < above.height * NEXT_LINE && abs(lines[index].left - above.left) < above.height
        }.minByOrNull { lines[it].middle }
    }

    /** How far apart the middles of two lines on one row may be, and those of a name and its result, in line heights. */
    private const val SAME_ROW = 0.75
    private const val NEXT_LINE = 3.0
}
