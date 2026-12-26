package dev.idoodler.labimporter.core.export

import dev.idoodler.labimporter.core.model.LabMapping
import dev.idoodler.labimporter.core.model.LabReport
import dev.idoodler.labimporter.core.model.QualitativeResult
import dev.idoodler.labimporter.core.platform.NumberFormatting
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The contents of a SMART Health Card (https://spec.smarthealth.cards) with a report's results.
 *
 * Apple Health lets no app write to its Lab Results, but the user can add such a file there
 * themselves. The app signs it on the phone with a key made for that one file, so Health lists
 * the results as not verified. It's a copy to hand on, never read back: reports stay CDA
 * documents, and nothing here is part of [ReportSchema].
 */
object HealthCard {
    /**
     * Who issued the card. An address is required, and Health shows its host as the source, so it names the app.
     * ".invalid" is reserved (RFC 2606): it never leads anywhere, and nobody takes the card for a lab's.
     */
    const val ISSUER = "https://labimporter.invalid"

    private const val LOINC_SYSTEM = "http://loinc.org"
    private const val UCUM_SYSTEM = "http://unitsofmeasure.org"
    private const val CATEGORY_SYSTEM = "http://terminology.hl7.org/CodeSystem/observation-category"

    /** The entries of [report] a card can hold: with a LOINC code and a result. */
    fun addableEntries(report: LabReport): List<LabReport.Entry> =
        report.entries.filter { observation(it, report.date) != null }

    /**
     * The card's payload as JSON, with the entries of [report] whose ids are in [entryIds].
     * [issuedAt] is in seconds since 1970. Null when none of them can be in a card.
     */
    fun payload(
        report: LabReport, entryIds: List<String>, givenNames: List<String>, familyName: String, birthDate: LocalDate?, issuedAt: Long,
    ): String? {
        val chosen = entryIds.toSet()
        val observations = report.entries.filter { it.id in chosen }.mapNotNull { observation(it, report.date) }
        if (observations.isEmpty()) return null
        return buildJsonObject {
            put("iss", ISSUER)
            put("nbf", issuedAt)
            put("vc", buildJsonObject {
                put("type", buildJsonArray {
                    add("https://smarthealth.cards#health-card")
                    add("https://smarthealth.cards#laboratory")
                })
                put("credentialSubject", buildJsonObject {
                    put("fhirVersion", FhirLabCodec.FHIR_VERSION)
                    put("fhirBundle", bundle(listOf(patient(givenNames, familyName, birthDate)) + observations))
                })
            })
        }.toString()
    }

    private fun bundle(resources: List<JsonObject>) = buildJsonObject {
        put("resourceType", "Bundle")
        put("type", "collection")
        put("entry", buildJsonArray {
            resources.forEachIndexed { index, resource ->
                add(buildJsonObject {
                    put("fullUrl", "resource:$index")
                    put("resource", resource)
                })
            }
        })
    }

    private fun patient(givenNames: List<String>, familyName: String, birthDate: LocalDate?) = buildJsonObject {
        put("resourceType", "Patient")
        put("name", buildJsonArray {
            add(buildJsonObject {
                // FHIR allows neither an empty text nor an empty list.
                if (familyName.isNotBlank()) put("family", familyName)
                if (givenNames.isNotEmpty()) put("given", buildJsonArray { givenNames.forEach { add(it) } })
            })
        })
        if (birthDate != null) put("birthDate", birthDate.toString())
    }

    private fun observation(entry: LabReport.Entry, date: LocalDate): JsonObject? {
        val number = entry.numericValue
        val words = if (number == null) QualitativeResult.of(entry.displayValue) ?: return null else null
        val loinc = LabMapping.loincCode(entry.code) ?: return null
        val threshold = words?.let(THRESHOLD::matchEntire)
        val limit = threshold?.let { NumberFormatting.parse(it.groupValues[2]) }
        return buildJsonObject {
            put("resourceType", "Observation")
            put("status", "final")
            put("category", buildJsonArray {
                add(buildJsonObject {
                    put("coding", buildJsonArray {
                        add(buildJsonObject {
                            put("system", CATEGORY_SYSTEM)
                            put("code", "laboratory")
                        })
                    })
                })
            })
            put("code", buildJsonObject {
                put("coding", buildJsonArray {
                    add(buildJsonObject {
                        put("system", LOINC_SYSTEM)
                        put("code", loinc.loinc)
                        put("display", loinc.display)
                    })
                })
                // Never the nickname, which stays in the app.
                put("text", LabMapping.plainName(loinc.loinc))
            })
            put("subject", buildJsonObject { put("reference", "resource:0") })
            put("effectiveDateTime", date.toString())
            when {
                number != null -> put("valueQuantity", quantity(number, entry.unit, loinc.loinc))
                // "<0.5" is a limit, never the bare number: a reader that knows FHIR knows the comparator.
                limit != null -> put("valueQuantity", quantity(limit, entry.unit, loinc.loinc, COMPARATORS[threshold.groupValues[1]]))
                else -> put("valueString", QualitativeResult.stored(words.orEmpty(), entry.unit))
            }
        }
    }

    private fun quantity(value: Double, unit: String, loincCode: String, comparator: String? = null) = buildJsonObject {
        put("value", value)
        if (comparator != null) put("comparator", comparator)
        if (unit.isNotBlank()) {
            put("unit", unit)
            put("system", UCUM_SYSTEM)
            put("code", Ucum.fromPrinted(unit, loincCode))
        }
    }

    private val COMPARATORS = mapOf("<" to "<", "<=" to "<=", "≤" to "<=", ">" to ">", ">=" to ">=", "≥" to ">=")
    private val THRESHOLD = Regex("^(<=|>=|<|>|≤|≥)\\s*(\\d+(?:[.,]\\d+)?)$")
}
