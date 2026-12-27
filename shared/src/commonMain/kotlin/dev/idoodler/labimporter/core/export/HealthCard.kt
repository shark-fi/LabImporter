package dev.idoodler.labimporter.core.export

import dev.idoodler.labimporter.core.LabCore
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

    /** Whether a reference range says anything about [entry]: it's a number or a limit like "<0.5", not words. */
    fun takesRange(entry: LabReport.Entry): Boolean =
        entry.numericValue != null || QualitativeResult.of(entry.displayValue)?.let(THRESHOLD::matches) == true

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
            if (takesRange(entry)) range(entry, loinc.loinc)?.let { put("referenceRange", buildJsonArray { add(it) }) }
        }
    }

    /** The range the user set for the test, in the result's unit; Health's summaries need one. Never a typical range: labs differ. */
    private fun range(entry: LabReport.Entry, loincCode: String): JsonObject? {
        val range = LabMapping.referenceRange(entry.code) ?: return null
        val low = range.low
        val high = range.high
        if (low != null && high != null && low > high) return null
        return buildJsonObject {
            if (low != null) put("low", quantity(low, entry.unit, loincCode))
            if (high != null) put("high", quantity(high, entry.unit, loincCode))
            put("text", range.formatted(if (NOTE.matches(entry.unit.trim())) "" else entry.unit))
        }
    }

    private fun quantity(value: Double, unit: String, loincCode: String, comparator: String? = null) = buildJsonObject {
        put("value", value)
        if (comparator != null) put("comparator", comparator)
        // "(calc)" where a unit would be says how it was found: the number has none.
        if (unit.isBlank() || NOTE.matches(unit.trim())) {
            // Health classifies no bare number, so a ratio says it's one: only where the catalog does, else a unit is missing.
            if (isRatio(loincCode)) {
                put("unit", "ratio")
                put("system", UCUM_SYSTEM)
                put("code", "{ratio}")
            }
            return@buildJsonObject
        }
        put("unit", unit)
        unitCode(unit, loincCode)?.let {
            put("system", UCUM_SYSTEM)
            put("code", it)
        }
    }

    /**
     * The UCUM code for a printed [unit], also for the American spellings `Ucum` leaves as printed: it
     * decides what the saved reports say, which mustn't change here. Null for what can't be a code.
     */
    private fun unitCode(unit: String, loincCode: String): String? {
        val code = Ucum.fromPrinted(unit, loincCode)
        return AMERICAN_UNITS[code.lowercase()] ?: code.takeIf { it.none(Char::isWhitespace) }
    }

    /** Whether the term's own unit is a plain ratio ("{ratio}", "g/g{creat}"), not one like "mg/g{creat}". */
    private fun isRatio(loincCode: String): Boolean =
        LabCore.loinc?.detail(loincCode)?.ucum?.let(RATIO::matches) == true

    private val RATIO = Regex("^(?:\\{ratio\\}|([a-z]+)/\\1(?:\\{[^{}]*\\})?)$", RegexOption.IGNORE_CASE)
    private val AMERICAN_UNITS = mapOf(
        "cells/ul" to "{cells}/uL", "thousand/ul" to "10*3/uL", "k/ul" to "10*3/uL", "million/ul" to "10*6/uL", "m/ul" to "10*6/uL",
        "mcg/dl" to "ug/dL", "mcg/l" to "ug/L", "mcg/ml" to "ug/mL", "iu/ml" to "[IU]/mL", "miu/ml" to "m[IU]/mL", "uiu/ml" to "u[IU]/mL",
        "ml/min/1.73m2" to "mL/min/{1.73_m2}", "% by wt" to "%", "angstrom" to "Ao",
    )
    private val NOTE = Regex("^\\((?:calc|ratio)\\)$", RegexOption.IGNORE_CASE)

    private val COMPARATORS = mapOf("<" to "<", "<=" to "<=", "≤" to "<=", ">" to ">", ">=" to ">=", "≥" to ">=")
    private val THRESHOLD = Regex("^(<=|>=|<|>|≤|≥)\\s*(\\d+(?:[.,]\\d+)?)$")
}
