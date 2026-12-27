package dev.idoodler.labimporter.core

import dev.idoodler.labimporter.core.export.HealthCard
import dev.idoodler.labimporter.core.model.LabDisplayPreferences
import dev.idoodler.labimporter.core.model.LabReport
import dev.idoodler.labimporter.core.model.ReferenceRange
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

    /** A code that isn't UCUM is a formatting error to Health: "cells/uL" is none. */
    @Test
    fun americanUnitsGetTheirUcumCode() {
        fun code(loinc: String, unit: String): Pair<String?, String?> {
            val one = LabReport("r", LocalDate(2026, 5, 6), "", "", listOf(entry("a", loinc, "7", 7.0, unit)))
            val quantity = resources(HealthCard.payload(one, listOf("a"), listOf("Jane"), "Roe", null, 0))[1].getValue("valueQuantity").jsonObject
            return quantity["unit"]?.jsonPrimitive?.content to quantity["code"]?.jsonPrimitive?.content
        }
        assertEquals("cells/uL" to "{cells}/uL", code("704-7", "cells/uL"))
        assertEquals("Thousand/uL" to "10*3/uL", code("6690-2", "Thousand/uL"))
        assertEquals("Million/uL" to "10*6/uL", code("789-8", "Million/uL"))
        assertEquals("mcg/dL" to "ug/dL", code("5763-8", "mcg/dL"))
        assertEquals("mIU/L" to "m[IU]/L", code("3016-3", "mIU/L"))
        assertEquals("mL/min/1.73m2" to "mL/min/{1.73_m2}", code("98979-8", "mL/min/1.73m2"))
        assertEquals("pg" to "pg", code("785-6", "pg"))
        assertEquals("parts of it" to null, code("785-6", "parts of it"))
        // A ratio says so, printed with a note or with nothing; a number whose unit is missing gets none.
        assertEquals("ratio" to "{ratio}", code("1759-0", "(calc)"))
        assertEquals("ratio" to "{ratio}", code("9830-1", ""))
        assertEquals("ratio" to "{ratio}", code("44734-2", ""))
        assertEquals(null to null, code("2345-7", ""))
        assertEquals(null to null, code("9318-7", ""), "Albumin/creatinine is in mg/g")
    }

    /** Health's summaries need a range; it's the user's own, never a typical one. */
    @Test
    fun aResultCarriesTheRangeTheUserSet() {
        startCatalog(
            "en-US",
            LabDisplayPreferences(
                referenceRanges = mapOf(
                    "2345-7" to ReferenceRange(61.0, 97.5), "5671-3" to ReferenceRange(high = 4.0), "5802-4" to ReferenceRange(1.0, 2.0),
                ),
            ),
        )
        val found = resources(payload(listOf("glucose", "lead", "nitrite")))
        val unit = """"unit":"mg/dL","system":"http://unitsofmeasure.org","code":"mg/dL""""
        assertEquals("""[{"low":{"value":61.0,$unit},"high":{"value":97.5,$unit},"text":"61–97.5 mg/dL"}]""", found[1]["referenceRange"].toString())
        val limit = found[2].getValue("referenceRange").jsonArray.single().jsonObject
        assertEquals(setOf("high", "text"), limit.keys)
        assertNull(found[3]["referenceRange"], "Words have no range")

        startCatalog("en-US", LabDisplayPreferences(referenceRanges = mapOf("2345-7" to ReferenceRange(97.0, 61.0))))
        val others = resources(payload(listOf("glucose", "lead")))
        assertNull(others[1]["referenceRange"], "The limits are the wrong way round")
        assertNull(others[2]["referenceRange"], "None was set")
    }

    @Test
    fun aMissingNameOrBirthdayIsLeftOut() {
        val patient = resources(payload(listOf("glucose"), given = emptyList(), birth = null))[0]
        assertEquals("""{"resourceType":"Patient","name":[{"family":"Roe"}]}""", patient.toString())
    }
}
