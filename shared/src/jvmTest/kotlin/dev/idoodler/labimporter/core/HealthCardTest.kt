package dev.idoodler.labimporter.core

import dev.idoodler.labimporter.core.export.HealthCard
import dev.idoodler.labimporter.core.model.LabReport
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** What a health card says about a report, with made-up values. */
class HealthCardTest {
    @BeforeTest
    fun catalog() = startCatalog("en-US")

    private fun entry(id: String, code: String, shown: String, number: Double?, unit: String) = LabReport.Entry(id, code, "x", shown, number, unit)

    private val report = LabReport(
        "r", LocalDate(2026, 5, 6), "", "",
        listOf(
            entry("glucose", "2345-7", "92", 92.0, "mg/dL"),
            entry("lead", "5671-3", "<1.5", null, "ug/dL"),
            entry("nitrite", "5802-4", "Negative", null, ""),
            entry("unmapped", "KREA", "1", 1.0, ""),
            entry("empty", "2951-2", "-", null, "mmol/L"),
        ),
    )

    private fun payload(ids: List<String>, given: List<String> = listOf("Jane"), family: String = "Roe", birth: LocalDate? = LocalDate(1980, 2, 3)) =
        HealthCard.payload(report, ids, given, family, birth, 1_780_000_000)

    private fun resources(payload: String?): List<JsonObject> =
        Json.parseToJsonElement(assertNotNull(payload)).jsonObject.getValue("vc").jsonObject.getValue("credentialSubject").jsonObject
            .getValue("fhirBundle").jsonObject.getValue("entry").jsonArray.map { it.jsonObject.getValue("resource").jsonObject }

    @Test
    fun onlyResultsWithACodeCanBeAdded() {
        assertEquals(listOf("glucose", "lead", "nitrite"), HealthCard.addableEntries(report).map { it.id })
        assertNull(payload(listOf("unmapped", "empty")))
        assertNull(payload(emptyList()))
    }

    @Test
    fun aCardHoldsTheChosenResultsAsPrinted() {
        val found = resources(payload(listOf("glucose", "lead", "nitrite")))
        assertEquals("""[{"family":"Roe","given":["Jane"]}]""", found[0]["name"].toString())
        assertEquals("1980-02-03", found[0].getValue("birthDate").jsonPrimitive.content)
        assertEquals("""{"value":92.0,"unit":"mg/dL","system":"http://unitsofmeasure.org","code":"mg/dL"}""", found[1]["valueQuantity"].toString())
        assertEquals("2026-05-06", found[1].getValue("effectiveDateTime").jsonPrimitive.content)
        // A limit keeps its sign: never the exact number.
        assertEquals("<", found[2].getValue("valueQuantity").jsonObject.getValue("comparator").jsonPrimitive.content)
        assertEquals("Negative", found[3].getValue("valueString").jsonPrimitive.content)
        assertEquals(2, resources(payload(listOf("nitrite"))).size)
    }

    @Test
    fun aMissingNameOrBirthdayIsLeftOut() {
        val patient = resources(payload(listOf("glucose"), given = emptyList(), birth = null))[0]
        assertEquals("""{"resourceType":"Patient","name":[{"family":"Roe"}]}""", patient.toString())
    }
}
