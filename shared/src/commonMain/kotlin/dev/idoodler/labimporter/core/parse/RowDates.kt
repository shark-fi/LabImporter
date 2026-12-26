package dev.idoodler.labimporter.core.parse

import kotlinx.datetime.LocalDate
import kotlinx.datetime.number

/**
 * The dates of a report that prints one for every result (Function Health lists each test's
 * latest result, whenever it was taken). A saved report has one date, so it is the [latest],
 * and results of another day don't belong in it.
 */
internal class RowDates private constructor(val latest: LocalDate, private val byText: Map<String, LocalDate>, rows: List<StackedRows.Row>) {

    /** A result's [date], if known; not [isPrinted] where it's only that of the results around it. */
    class Dated(val date: LocalDate?, val isPrinted: Boolean)

    private val ofRows: List<LocalDate?> = rows.map { row -> row.dates.mapNotNull(byText::get).maxOrNull() }

    /**
     * The date of the row at [index]. Text recognition misses one now and then: where the nearest
     * dated rows before and after agree, the row is taken for one of theirs (the user checks it).
     */
    fun ofRow(index: Int): Dated {
        ofRows[index]?.let { return Dated(it, isPrinted = true) }
        val before = ofRows.subList(0, index).lastOrNull { it != null }
        val after = ofRows.drop(index).firstOrNull { it != null }
        return Dated(before.takeIf { it == after }, isPrinted = false)
    }

    fun ofPrinted(text: String?): Dated = text?.let(byText::get).let { Dated(it, isPrinted = it != null) }

    companion object {
        /** The dates of [rows], or null where fewer than [MIN_ROWS] have a readable one up to [today]. */
        fun of(rows: List<StackedRows.Row>, today: LocalDate): RowDates? {
            val printed = rows.flatMap { it.dates }
            val known = printed.distinct().mapNotNull { text -> parse(text)?.takeIf { it <= today }?.let { text to it } }.toMap()
            // A misread year ("Nov 3, 202ęł") is that of the one other date with its month and day.
            val byText = known + printed.distinct().filter { parse(it) == null }.mapNotNull { text ->
                val (month, day) = monthAndDay(text) ?: return@mapNotNull null
                known.values.distinct().singleOrNull { it.month.number == month && it.day == day }?.let { text to it }
            }
            val counts = printed.mapNotNull(byText::get).groupingBy { it }.eachCount()
            if (counts.values.sum() < MIN_ROWS) return null
            // A single later date is more likely misread than a report of one new result.
            val latest = counts.filterValues { it >= MIN_OF_LATEST }.keys.maxOrNull() ?: return null
            return RowDates(latest, byText.filterValues { it <= latest }, rows)
        }

        private fun parse(text: String): LocalDate? {
            ISO.matchEntire(text)?.let { return runCatching { LocalDate.parse(it.value) }.getOrNull() }
            val year = NAMED.matchEntire(text)?.groupValues?.get(3)?.toIntOrNull() ?: return null
            val (month, day) = monthAndDay(text) ?: return null
            return runCatching { LocalDate(year, month, day) }.getOrNull()
        }

        private fun monthAndDay(text: String): Pair<Int, Int>? {
            val match = NAMED.matchEntire(text) ?: return null
            val month = ResultColumns.monthNamed(match.groupValues[1]) ?: return null
            return month to match.groupValues[2].toInt()
        }

        private const val MIN_ROWS = 5
        private const val MIN_OF_LATEST = 3
        private val ISO = Regex("""\d{4}-\d{2}-\d{2}""")
        private val NAMED = Regex("""(\p{L}{3,9})\.? (\d{1,2}), ?(\S+)""")
    }
}
