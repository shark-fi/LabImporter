package dev.idoodler.labimporter.core.parse

import kotlinx.datetime.LocalDate

/**
 * The rows of a report that prints each result on the line below its test's name
 * (Function Health: "Tuna IgE" / "In Range • <0.35 kU/L").
 *
 * Read as two lines, the model pairs results with the wrong tests in a long list and
 * skips some, so [joined] puts each pair on one line for it. And since such a report
 * says itself which result is whose, [reconcile] holds the model's reading against it.
 */
internal object StackedRows {

    /** A test's printed [name] with the [result] and [unit] printed below it, and the [dates] below those: one for each time it's printed with one. */
    data class Row(val name: String, val result: String, val unit: String, val dates: List<String> = emptyList())

    /**
     * The model's entries put right by the printed rows; [unread] are the places of those it didn't
     * read. Where the report dates every row ([date] is then its latest), [older] are the places of
     * results of another day, or, if there are any, of a day that can't be told; [undated] those of
     * results whose own date can't be read.
     */
    class Reconciled(
        val entries: List<AiLabEntry>,
        val unread: Set<Int> = emptySet(),
        val date: LocalDate? = null,
        val older: Set<Int> = emptySet(),
        val undated: Set<Int> = emptySet(),
    )

    /** [text] with each name and the result below it on one line, or [text] itself when it isn't laid out that way. */
    fun joined(text: String): String {
        val lines = text.lines()
        val names = namesIn(lines)
        if (names.isEmpty()) return text
        return lines.indices.filter { it - 1 !in names }.joinToString("\n") { index ->
            if (index in names) "${lines[index].trim()}: ${withoutLabel(lines[index + 1])}" else lines[index]
        }
    }

    /** The printed rows of [text], each once however often and in whatever case it's printed; empty when it isn't laid out that way. */
    fun find(text: String): List<Row> {
        val lines = text.lines()
        return namesIn(lines).sorted()
            .map { rowOf(lines[it].trim(), withoutLabel(lines[it + 1])).copy(dates = listOfNotNull(dateBelow(lines, it + 1))) }
            .groupBy { listOf(key(it.name), key(it.result), key(it.unit)) }
            .map { (_, printed) -> printed.first().copy(dates = printed.flatMap { it.dates }) }
    }

    /**
     * [entries] with every printed row of [text] under its printed name and result. What the
     * model read under another name with a row's result ("IgE 0.55" for "Hazelnut IgE") gives
     * way to the row. A row it didn't read is added, for the user to compare, unless its unit is
     * no lab's ("180.0 lbs", "7.0 hours"). Other entries (a blood group) stay as they are.
     */
    fun reconcile(entries: List<AiLabEntry>, text: String, today: LocalDate): Reconciled {
        val rows = find(text)
        if (rows.isEmpty()) return Reconciled(entries)
        val dates = RowDates.of(rows, today)
        val left = entries.toMutableList()
        val result = mutableListOf<AiLabEntry>()
        val unread = mutableSetOf<Int>()
        val printed = mutableListOf<RowDates.Dated>()
        for ((index, row) in rows.withIndex()) {
            val read = left.filter { isOf(it, row) && resultOf(it) == key(row.result) }
            left.removeAll(read)
            // Blood pressure once became the oxygen that is measured in mmHg, and a weight a lab value.
            if (isDailyMetric(row)) continue
            if (read.isEmpty()) {
                if (!isLabUnit(row.unit)) continue
                unread += result.size
            }
            if (dates != null) printed += dates.ofRow(index)
            // Not the model's name for it: a translated "Clam IgE" once named abalone.
            result += AiLabEntry(row.name, row.name, row.result, row.unit)
        }
        val names = rows.mapTo(mutableSetOf()) { key(it.name) }
        val results = rows.mapTo(mutableSetOf()) { key(it.result) }
        val nameWords = rows.mapTo(mutableSetOf()) { words(it.name) }
        val others = left.filter { key(it.code) !in names && key(it.name) !in names && resultOf(it) !in results && resultOf(it) !in setOf("", "-") }
            // "Omega-3: DHA" is a test's name, not the result "DHA" of "Omega-3".
            .filterNot { words("${it.code} ${it.rawValue}") in nameWords || words("${it.name} ${it.rawValue}") in nameWords }
        result += others
        if (dates == null) return Reconciled(result, unread)
        // A blood group ("Rh Factor" / "Positive" / "Nov 3, 2026") is no row of this kind, but has its date all the same.
        val lines = text.lines()
        printed += others.map { dates.ofPrinted(dateUnderName(lines, setOf(key(it.code), key(it.name)))) }
        val hasOlder = printed.any { it.date != null && it.date != dates.latest }
        return Reconciled(
            result, unread, dates.latest,
            older = printed.indices.filterTo(mutableSetOf()) { hasOlder && printed[it].date != dates.latest },
            undated = printed.indices.filterTo(mutableSetOf()) { !printed[it].isPrinted },
        )
    }

    /** The date printed one or two lines below the line that is one of [names]. */
    private fun dateUnderName(lines: List<String>, names: Set<String>): String? {
        val name = lines.indexOfFirst { key(it) in names }.takeIf { it >= 0 } ?: return null
        return dateBelow(lines, name) ?: dateBelow(lines, name + 1)
    }

    /** Whether [entry] names [row]'s test: by its whole name, or a part of it ("MCV" of "Mean Corpuscular Volume (MCV)"). */
    private fun isOf(entry: AiLabEntry, row: Row): Boolean {
        val words = words(row.name)
        return listOf(entry.code, entry.name).any { key(it) == key(row.name) } ||
            words(entry.code).let { it.isNotEmpty() && it != listOf("ige") && words.containsAll(it) }
    }

    /** Where in [lines] the names of such rows are: only where at least [MIN_ROWS] are printed that way, and most results. */
    private fun namesIn(lines: List<String>): Set<Int> {
        val isResult = lines.map(::isResult)
        val names = lines.indices.filter { index ->
            val next = lines.getOrNull(index + 1) ?: return@filter false
            // Two results in a row are a table's column read on its own; a labelled one ends its row.
            val endsRow = LABEL.containsMatchIn(next) || !isResult.getOrElse(index + 2) { false }
            !isResult[index] && isResult[index + 1] && endsRow && lines[index].any { it.isLetter() } && !DATE_LINE.matches(lines[index])
        }
        return if (names.size >= MIN_ROWS && names.size > isResult.count { it } - names.size) names.toSet() else emptySet()
    }

    /** The date on the line below the result at [index]: not the first of a block of them, a column read apart from its rows. */
    private fun dateBelow(lines: List<String>, index: Int): String? {
        fun dateAt(at: Int) = lines.getOrNull(at)?.takeIf { DATE_LINE.matches(it) }?.trim()
        return dateAt(index + 1).takeIf { dateAt(index + 2) == null }
    }

    /** Whether [line] is a result as such a report prints it below a test's name. */
    fun isResult(line: String): Boolean = BARE_RESULT.containsMatchIn(line) && !DATE_LINE.matches(line)

    private fun rowOf(name: String, printed: String): Row {
        val match = NUMBER_AND_UNIT.matchEntire(printed) ?: return Row(name, printed, "")
        // A ratio's "3.1 (calc)" has no unit: the note says how it was found.
        return Row(name, match.groupValues[1].trim(), match.groupValues[2].trim().takeUnless(CALCULATED::matches).orEmpty())
    }

    private fun withoutLabel(line: String): String = line.replace(LABEL, "").trim()

    private fun resultOf(entry: AiLabEntry): String {
        val value = LabParsePipeline.valueWithoutFlag(entry.rawValue)
        return key(rowOf("", value).result)
    }

    /** "120/75 mmHg", "180.0 lbs", "60 bpm": what a watch or a scale measures. */
    private fun isDailyMetric(row: Row): Boolean = (row.unit == "mmHg" && '/' in row.result) || row.unit in listOf("lbs", "lb", "bpm")

    private fun isLabUnit(unit: String): Boolean = unit.isEmpty() || '/' in unit || '%' in unit || unit in listOf("fL", "pg", "Angstrom")

    private fun key(text: String): String = text.lowercase().filterNot { it.isWhitespace() }

    private fun words(text: String): List<String> = WORD.findAll(text.lowercase()).map { it.value }.toList()

    private const val MIN_ROWS = 5
    private val WORD = Regex("""[\p{L}\d]+""")

    /** "In Range •" before a result. */
    private val LABEL = Regex("""^\s*[\p{L} ]+[·•]\s*""")

    /** A line that starts with a result: labelled, a number or a threshold, but no heading ("20 Food Allergies", "1) Stress & Aging"). */
    private val BARE_RESULT = Regex("""^\s*(?:[\p{L} ]+[·•]|(?!\d+\)|\d+\s+\p{Lu}\p{Ll}+\s+[\p{Lu}&])[<>≤≥]?\s*\d)""")

    /** "0.55 kU/L", "<5 mcg/L", "1IU/mL", "120/75 mmHg", "0/1". */
    private val NUMBER_AND_UNIT = Regex("""([<>≤≥]?\s*\d[\d.,]*(?:/\d+)?)(?:\s*(\D.*))?""")

    private val CALCULATED = Regex("""\(calc(?:ulated)?\.?\)""", RegexOption.IGNORE_CASE)

    /** A date alone on its line; the year's end may be misread ("Nov 3, 202ęł" beside a chart). */
    val DATE_LINE = Regex("""^\s*(?:\p{L}{3,9}\.? \d{1,2}, ?\d{2}\S{2,3}|\d{4}-\d{2}-\d{2}|\d{1,2}[./-]\d{1,2}[./-]\d{2,4})\s*$""")
}
