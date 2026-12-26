package dev.idoodler.labimporter.core

import dev.idoodler.labimporter.core.parse.AiLabEntry
import dev.idoodler.labimporter.core.parse.AiLabReport
import dev.idoodler.labimporter.core.parse.LabParsePipeline
import dev.idoodler.labimporter.core.parse.PageLayout
import dev.idoodler.labimporter.core.parse.ParseResult
import dev.idoodler.labimporter.core.parse.PositionedLine
import kotlinx.datetime.LocalDate
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A report that prints a date for every result (Function Health's latest result of each test), with made-up values. */
class RowDatesTest {
    @BeforeTest
    fun catalog() = startCatalog("en-US")

    private val november = listOf("Sodium" to "138 mmol/L", "Potassium" to "4.1 mmol/L", "Chloride" to "101 mmol/L", "Calcium" to "9.2 mg/dL")
    private val april = listOf("Zinc" to "90 mcg/dL", "Ferritin" to "80 ng/mL", "Lipase" to "25 U/L")

    private fun text(rows: List<Triple<String, String, String?>>) =
        rows.joinToString("\n") { (name, result, date) -> listOfNotNull(name, "In Range • $result", date).joinToString("\n") }

    private fun dated(novemberDate: String? = "Nov 3, 2026", aprilDate: String? = "Apr 7, 2026") =
        april.map { Triple(it.first, it.second, aprilDate) } + november.map { Triple(it.first, it.second, novemberDate) }

    private fun read(text: String, entries: List<AiLabEntry> = emptyList()): ParseResult =
        LabParsePipeline.postProcess(AiLabReport(entries, "2026-04-07", "", "", "en"), text, LocalDate(2026, 12, 1))

    private fun ParseResult.selected() = values.filter { it.isSelected }.map { it.displayValue }

    @Test
    fun onlyResultsOfTheLatestDateAreSelected() {
        val result = read(text(dated()))
        assertEquals(LocalDate(2026, 11, 3), result.reportDate, "not the model's, the first one printed")
        assertTrue(result.reportDateNeedsCheck && result.hasSeveralResultDates)
        assertEquals(listOf("138", "4.1", "101", "9.2"), result.selected())
        assertEquals(7, result.values.size, "older results stay in the list, unselected")
    }

    @Test
    fun aReportOfOneDateIsSelectedWhole() {
        val result = read(text(dated(aprilDate = "Nov 3, 2026")))
        assertEquals(7, result.selected().size)
        assertFalse(result.reportDateNeedsCheck || result.hasSeveralResultDates)
    }

    @Test
    fun aMisreadYearIsThatOfTheSameDay() {
        val rows = dated().toMutableList()
        rows[4] = rows[4].copy(third = "Nov 3, 202ęł")
        rows[1] = rows[1].copy(third = "Apr 7, 202ć")
        assertEquals(listOf("138", "4.1", "101", "9.2"), read(text(rows)).selected())
    }

    @Test
    fun aMissedDateIsThatOfTheResultsAroundItAndChecked() {
        val rows = dated().toMutableList()
        rows[1] = rows[1].copy(third = null)
        rows[5] = rows[5].copy(third = null)
        val result = read(text(rows), rows.map { AiLabEntry(it.first, it.first, it.second, "") })
        assertEquals(listOf("138", "4.1", "101", "9.2"), result.selected())
        assertEquals(listOf("80", "101"), result.values.filter { it.needsSourceCheck }.map { it.displayValue })
    }

    @Test
    fun aResultWhoseDayCannotBeToldIsNotSelectedAmongSeveralDates() {
        val rows = dated().toMutableList()
        rows[2] = rows[2].copy(third = null)
        val result = read(text(rows))
        assertEquals(listOf("138", "4.1", "101", "9.2"), result.selected(), "between April and November")
        assertTrue(result.values.single { it.displayValue == "25" }.needsSourceCheck)
        val oneDate = dated(aprilDate = "Nov 3, 2026").toMutableList()
        oneDate[6] = oneDate[6].copy(third = null)
        assertEquals(7, read(text(oneDate)).selected().size, "nothing is older")
    }

    @Test
    fun aResultPrintedAgainIsOneWithAnyOfItsDates() {
        val rows = dated() + Triple("Calcium", "9.2 mg/dL", "Nov 3, 202ęł") + Triple("Calcium", "9.2 mg/dl", null) + Triple("Lipase", "25 U/L", null)
        val result = read(text(rows))
        assertEquals(7, result.values.size)
        assertEquals(listOf("138", "4.1", "101", "9.2"), result.selected())
    }

    @Test
    fun aSingleLaterOrFutureDateIsNotTheReports() {
        val rows = dated().toMutableList()
        rows[6] = rows[6].copy(third = "Nov 8, 2026")
        assertEquals(LocalDate(2026, 11, 3), read(text(rows)).reportDate)
        assertEquals(LocalDate(2026, 4, 7), read(text(dated(novemberDate = "Nov 3, 2027") + Triple("Iron", "75 mcg/dL", "Apr 7, 2026") + Triple("Amylase", "40 U/L", "Apr 7, 2026"))).reportDate)
    }

    @Test
    fun aResultInWordsHasItsDateToo() {
        val factor = "\nRh Factor\nPositive\nApr 7, 2026"
        val result = read(text(dated()) + factor, listOf(AiLabEntry("Rh Factor", "Rh Factor", "Positive", "")))
        assertFalse(result.values.single { it.displayValue == "Positive" }.isSelected)
    }

    @Test
    fun aNameReadAsANameAndAResultIsDropped() {
        val omega = "\nOmega-3: DHA\nIn Range • 2.1 % by wt\nNov 3, 2026"
        val result = read(text(dated()) + omega, listOf(AiLabEntry("Omega-3", "Omega-3", "DHA", "% by wt")))
        assertTrue(result.values.none { it.displayValue == "DHA" } && result.values.any { it.displayValue == "2.1" })
    }

    @Test
    fun bloodPressureAndWeightAreNoLabResults() {
        val metrics = "\nBlood Pressure\n120/75 mmHg\nBody Weight\n180.0 lbs"
        val entries = listOf(AiLabEntry("Blood Pressure", "Blood Pressure", "120/75", "mmHg"), AiLabEntry("Body Weight", "Body Weight", "180.0", "lbs"))
        assertTrue(read(text(dated()) + metrics, entries).values.none { it.displayValue in listOf("120/75", "180.0") })
    }

    @Test
    fun datesAtTheRightOfThePageComeBesideTheirResults() {
        // As recognized: names and results first, the date column after them.
        fun line(text: String, left: Double, top: Double) = PositionedLine(text, left, top, height = 10.0)
        val rows = listOf("Sodium" to "138 mmol/L", "Zinc" to "90 mcg/dL")
        val names = rows.flatMapIndexed { index, (name, result) -> listOf(line(name, 36.0, index * 60.0), line(result, 36.0, index * 60.0 + 19)) }
        val page = names + line("Nov 3, 2026", 515.0, 4.0) + line("Apr 7, 2026", 515.0, 64.0)
        assertEquals("Sodium\n138 mmol/L\nNov 3, 2026\nZinc\n90 mcg/dL\nApr 7, 2026", PageLayout.textWithDatesBesideResults(page))
    }

    @Test
    fun otherPagesKeepTheirText() {
        fun line(text: String, left: Double, top: Double) = PositionedLine(text, left, top, height = 10.0)
        assertNull(PageLayout.textWithDatesBesideResults(listOf(line("Collected", 36.0, 0.0), line("Nov 3, 2026", 200.0, 0.0), line("Reported", 36.0, 19.0), line("Nov 4, 2026", 200.0, 19.0))))
        assertNull(PageLayout.textWithDatesBesideResults(listOf(line("Sodium", 36.0, 0.0), line("138 mmol/L", 200.0, 0.0))))
    }
}
