package dev.idoodler.labimporter.core

import dev.idoodler.labimporter.core.loinc.LoincDirectory
import dev.idoodler.labimporter.core.model.LabCategory
import dev.idoodler.labimporter.core.model.LabDisplayPreferences
import dev.idoodler.labimporter.core.model.LabMapping
import dev.idoodler.labimporter.core.model.LabValue
import dev.idoodler.labimporter.core.model.deduplicatedByLoinc
import dev.idoodler.labimporter.core.model.duplicateLoincCodes
import dev.idoodler.labimporter.core.parse.AiLabEntry
import dev.idoodler.labimporter.core.parse.AiLabReport
import dev.idoodler.labimporter.core.parse.LabParsePipeline
import kotlinx.datetime.LocalDate
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Starts the shared core on the real, build-generated loinc.db. */
fun startCatalog(language: String = "de-DE", preferences: LabDisplayPreferences = LabDisplayPreferences()) {
    LabCore.start(System.getProperty("loinc.db"), language) { preferences }
    assertTrue(LabCore.loinc!!.isAvailable, "loinc.db missing — run :androidApp:buildLoincDb first")
}

class CatalogTest {

    @BeforeTest
    fun start() = startCatalog()

    @Test
    fun knownCodesResolveAndUnknownDoNot() {
        assertTrue(LabCore.loinc!!.isKnownLoinc("2160-0"))
        assertFalse(LabCore.loinc!!.isKnownLoinc("KREA"))
        assertEquals("2160-0", LabMapping.loincCode(" 2160-0 ")!!.loinc)
        assertNull(LabMapping.loincCode("KREA"))
        assertEquals("https://loinc.org/2160-0/", LabMapping.loincUrl("2160-0"))
        assertNull(LabMapping.loincUrl("KREA"))
    }

    @Test
    fun displayNamePrefersNickname() {
        startCatalog(preferences = LabDisplayPreferences(nicknames = mapOf("2160-0" to "Krea")))
        assertEquals("Krea", LabMapping.displayName("2160-0"))
        assertEquals("KREA", LabMapping.displayName("KREA"))
    }

    @Test
    fun categoriesFromTheCatalog() {
        assertEquals(LabCategory.RENAL, LabCategory.forCode("2160-0"))
        assertEquals(LabCategory.GLYCEMIC, LabCategory.forCode("4548-4"))
        assertEquals(LabCategory.OTHER, LabCategory.forCode("not-a-code"))
    }

    @Test
    fun searchFindsLocalizedNames() {
        val hits = LabCore.loinc!!.search("Kalium", language = "de", limit = 5)
        assertTrue(hits.any { it.code == "2823-3" }, hits.toString())
        assertTrue(LabCore.loinc!!.search("", limit = 10).size == 10)
    }

    @Test
    fun pipelineResolvesSuggestsAndKeepsUnmapped() {
        val report = AiLabReport(
            entries = listOf(
                AiLabEntry("2160-0", "Creatinin", "0,80", "mg/dl"),
                AiLabEntry("K", "Kalium", "4,1", " mmol/l "),
                AiLabEntry("XYZQ", "Völlig unbekannter Test", "12", "U/l"),
                AiLabEntry("CRP", "C-reaktives Protein", "< 5", "mg/l"),
                AiLabEntry("HIV", "HIV", "-", ""),
            ),
            reportDate = "2026-05-06", patientName = " Max ", reportLanguage = "de",
        )
        val result = LabParsePipeline.postProcess(report, "Befund vom 06.05.2026")
        val byName = result.values.associateBy { it.displayValue }
        assertEquals("2160-0", byName.getValue("0,80").code)
        assertFalse(byName.getValue("0,80").isSuggestedCode)
        assertEquals("2823-3", byName.getValue("4,1").code)
        assertTrue(byName.getValue("4,1").isSuggestedCode)
        assertEquals("mmol/l", byName.getValue("4,1").unit)
        // "< 5" is a qualified result, not the number 5.
        assertNull(byName.getValue("< 5").numericValue)
        assertNull(byName.getValue("-").numericValue)
        assertEquals("Max", result.patientName)
        assertEquals(kotlinx.datetime.LocalDate(2026, 5, 6), result.reportDate)
    }

    @Test
    fun everydaySpellingsResolveThroughOtherLanguages() {
        // German LOINC says "Creatinin"; reports and the model say "Kreatinin".
        assertEquals("2160-0" to true, LabParsePipeline.resolveLoinc("KREA", "Kreatinin", "de"))
    }

    @Test
    fun littleWordsDontBlockAMatch() {
        val (code, suggested) = LabParsePipeline.resolveLoinc("MALB-U", "Albumin im Urin", "de")
        assertTrue(suggested)
        assertTrue(LabMapping.catalogName(code).contains("Urin"), LabMapping.catalogName(code))
        assertEquals("albumin urin", LoincDirectory.withoutStopWords("Albumin im Urin"))
        // Single letters and element symbols are never dropped; nothing to drop → null.
        assertNull(LoincDirectory.withoutStopWords("Vitamin A"))
        assertEquals("na serum", LoincDirectory.withoutStopWords("Na im Serum"))
    }

    @Test
    fun spellingVariantsResolveByStem() {
        // LOINC says "Cholesterol"; German reports say "Cholesterin".
        assertEquals("2093-3" to true, LabParsePipeline.resolveLoinc("CHOL", "Cholesterin", "de"))
        assertEquals("2085-9" to true, LabParsePipeline.resolveLoinc("HDL", "HDL-Cholesterin", "de"))
        assertEquals("43396-1" to true, LabParsePipeline.resolveLoinc("NONHDL", "Non-HDL-Cholesterin", "de"))
        assertEquals("2571-8" to true, LabParsePipeline.resolveLoinc("TRIG", "Triglyzeride", "de"))
        assertEquals(listOf("cholesteri", "cholester", "choleste", "cholest", "choles"), LoincDirectory.stemmedQueries("Cholesterin"))
        assertEquals(listOf("hdl cholesteri", "hdl cholester"), LoincDirectory.stemmedQueries("HDL-Cholesterin").take(2))
        assertEquals(emptyList(), LoincDirectory.stemmedQueries("Eisen im Serum")) // No word long enough to cut.
    }

    @Test
    fun aPrintedMnemonicMatchesOnlyAsAWholeWord() {
        // Without a usable name, "KREA" must not become "Kreatinkinase" by prefix.
        assertEquals("KREA" to false, LabParsePipeline.resolveLoinc("KREA", "", "de"))
        val (tsh, suggested) = LabParsePipeline.resolveLoinc("TSH", "", "de")
        assertTrue(suggested)
        assertEquals("3016-3", tsh)
    }

    @Test
    fun aNameOfOneMemberNeverLandsOnAMix() {
        val loinc = LabCore.loinc!!
        // A urine strip's "Eiweiß" once became the food allergen mix "(Arachis hypogaea+Kuhmilch+Eiweiß+…) IgE".
        val (strip, _) = LabParsePipeline.resolveLoinc("", "Eiweiß", "de", "", "positiv (+)")
        assertFalse('+' in loinc.detail(strip)?.component.orEmpty(), "Eiweiß → $strip")
        // Nothing else fits a strip's protein in words: it stays for the user to place.
        assertEquals("" to false, LabParsePipeline.resolveLoinc("", "Eiweiß", "de", "", "positiv (+)"))
        // The mix itself is still found by its own code…
        assertEquals("30187-9" to true, LabParsePipeline.resolveLoinc("fx5", "fx5", "de", "kU/l", "0,52"))
        assertEquals("23801-4" to true, LabParsePipeline.resolveLoinc("fx5", "fx5", "de", "", "positiv"))
        // …a single allergen as before.
        assertEquals("6106-9" to true, LabParsePipeline.resolveLoinc("", "Eiweiß IgE-Antikörper [Einheiten/Volumen] in Serum", "de", "kU/l", "0,52"))
        assertEquals("6106-9" to true, LabParsePipeline.resolveLoinc("f1", "Eiweiß IgE", "de", "kU/l", "0,52"))
    }

    @Test
    fun aPlusOutsideAnAllergenMixIsNoMix() {
        // Cell phenotypes ("Cells.CD3+CD4+") name one marker each, not a mix.
        assertEquals("24467-3" to true, LabParsePipeline.resolveLoinc("", "CD4", "de", "/µl", "450"))
        assertEquals("8123-2" to true, LabParsePipeline.resolveLoinc("", "CD4", "de", "%", "42"))
        assertEquals("14135-8" to true, LabParsePipeline.resolveLoinc("", "CD8", "de", "/µl", "380"))
        // QuantiFERON's "…release by CD4+ T-cells".
        assertEquals(
            "46217-6" to true,
            LabParsePipeline.resolveLoinc("", "M. tuberculosis stim IFN-g by CD4+ T-cells", "en", "IU/ml", "0.12"),
        )
    }

    @Test
    fun theTermThatNamesTheTestWinsOverOneThatMentionsIt() {
        // MCHC ("…Hämoglobinkonzentration eines Erythrozyten") is ordered more often than either.
        assertEquals("718-7" to true, LabParsePipeline.resolveLoinc("HB", "Hämoglobin", "de", "g/dl"))
        assertEquals("789-8" to true, LabParsePipeline.resolveLoinc("ERY", "Erythrozyten", "de", "/pl"))
        assertEquals("718-7" to true, LabParsePipeline.resolveLoinc("Hb", "Emoglobina", "it", "g/dl"))
        assertEquals("718-7" to true, LabParsePipeline.resolveLoinc("Hb", "Hémoglobine", "fr", "g/dl"))
        assertEquals("718-7" to true, LabParsePipeline.resolveLoinc("HGB", "HGB", "pl", "g/dl"))
        assertEquals("787-2" to true, LabParsePipeline.resolveLoinc("MCV", "MCV", "de", "fl"))
        assertEquals("6690-2" to true, LabParsePipeline.resolveLoinc("WBC", "WBC", "pl", "10^3/µl"))
        // Total cholesterol is plain "Cholesterol" in LOINC — never the cholesterol/HDL ratio.
        assertEquals("2093-3" to true, LabParsePipeline.resolveLoinc("CHOL", "Cholesterol", "pl", "mg/dl"))
        assertEquals("2093-3" to true, LabParsePipeline.resolveLoinc("CHOL", "Cholesterol, Total", "en", "mg/dL"))
        assertEquals("2093-3" to true, LabParsePipeline.resolveLoinc("COL", "Colesterolo totale", "it", "mg/dl"))
        assertEquals("2093-3" to true, LabParsePipeline.resolveLoinc("CT", "Cholestérol total", "fr", "g/l"))
        assertEquals("1975-2" to true, LabParsePipeline.resolveLoinc("BILI", "Bilirubin gesamt", "de", "mg/dl"))
        assertEquals("13457-7" to true, LabParsePipeline.resolveLoinc("LDL", "LDL-Cholesterol", "en", "mg/dL (calc)"))
    }

    @Test
    fun theUnitRulesOutTermsThatCantHoldTheValue() {
        // Only uric acid *crystals* are called "ácido úrico" in Spanish LOINC: unmapped beats wrong.
        assertEquals("AU" to false, LabParsePipeline.resolveLoinc("AU", "Ácido úrico", "es", "mg/dl"))
        // "G/l" counts cells (giga per litre).
        assertEquals("6690-2" to true, LabParsePipeline.resolveLoinc("LEU", "Leucocytes", "fr", "G/l"))
        assertEquals("777-3" to true, LabParsePipeline.resolveLoinc("PLT", "Plaquettes", "fr", "G/l"))
        // A quantity in mg/l isn't the urine-strip finding.
        val (albumin, _) = LabParsePipeline.resolveLoinc("MALB-U", "Albumin im Urin", "de", "mg/l")
        assertEquals("MCnc", LabCore.loinc!!.detail(albumin)!!.property)
        assertEquals("Urine", LabCore.loinc!!.detail(albumin)!!.system)
        // Moles keep the usual specimen: serum creatinine, blood hemoglobin.
        assertEquals("14682-9" to true, LabParsePipeline.resolveLoinc("KREA", "Kreatinin", "de", "µmol/l"))
        assertEquals("59260-0" to true, LabParsePipeline.resolveLoinc("HB", "Hämoglobin", "de", "mmol/l"))
    }

    @Test
    fun aSecondNameForTheSameLoincStaysUnmappedInsteadOfReplacingAValue() {
        val (glucose, _) = LabParsePipeline.resolveLoinc("", "Glucose", "de", "mg/dl")
        val twice = AiLabReport(
            entries = listOf(AiLabEntry("GLU", "Glucose", "92", "mg/dl"), AiLabEntry("GLUC", "Glucose", "95", "H mg/dl")),
            reportLanguage = "de",
        )
        val values = LabParsePipeline.postProcess(twice, "").values
        assertEquals(listOf("92", "95"), values.map { it.displayValue })
        assertEquals(listOf(glucose, "GLUC"), values.map { it.code })
        assertEquals(listOf(true, false), values.map { it.isSuggestedCode })
        assertEquals("mg/dl", values[1].unit)
        // A printed LOINC claims its code ahead of any suggestion.
        val printed = AiLabReport(
            entries = listOf(AiLabEntry("GLU", "Glucose", "92", "mg/dl"), AiLabEntry(glucose, "Glucose", "90", "mg/dl")),
            reportLanguage = "de",
        )
        assertEquals(listOf("GLU", glucose), LabParsePipeline.postProcess(printed, "").values.map { it.code })
    }

    @Test
    fun discouragedCodesLabsStillPrintAreKnownButNeverSuggested() {
        // Quest's blood lead: DISCOURAGED in favour of 77307-7 (venous blood), still printed on reports.
        assertTrue(LabCore.loinc!!.isKnownLoinc("5671-3"))
        assertEquals("DISCOURAGED", LabCore.loinc!!.detail("5671-3")!!.status)
        assertEquals("5671-3" to false, LabParsePipeline.resolveLoinc("5671-3", "Lead, Blood", "en", "mcg/dL"))
        assertEquals("5671-3", LabMapping.loincCode("5671-3")!!.loinc)
        // A name alone still finds the recommended ACTIVE term, and a search lists the discouraged one last.
        val (byName, _) = LabParsePipeline.resolveLoinc("PB", "Lead", "en", "mcg/dL")
        assertEquals("ACTIVE", LabCore.loinc!!.detail(byName)!!.status)
        val lead = LabCore.loinc!!.search("Lead Bld", language = "en", limit = 200).map { it.code }
        assertTrue("5671-3" in lead && lead.indexOf("77307-7") < lead.indexOf("5671-3"), lead.toString())
        // LDH: 2532-0 is DISCOURAGED, the enzymatic reactions are the ACTIVE terms.
        assertTrue(LabCore.loinc!!.isKnownLoinc("2532-0"))
        val (ldh, _) = LabParsePipeline.resolveLoinc("LDH", "Lactate dehydrogenase", "en", "U/L")
        assertEquals("ACTIVE", LabCore.loinc!!.detail(ldh)!!.status)
    }

    @Test
    fun aResultInWordsNeverLandsOnACountOrAConcentration() {
        val loinc = LabCore.loinc!!
        // "Eiweiß: negativ" once became egg white IgE, "Leukozyten: negativ" a blood count.
        for ((name, language) in listOf("Eiweiß" to "de", "Leukozyten" to "de", "Nitrit" to "de", "Proteínas" to "es")) {
            val (code, _) = LabParsePipeline.resolveLoinc("", name, language, "", "negativ")
            val scale = loinc.detail(code)?.scale
            assertTrue(scale == null || scale in setOf("Ord", "Nom", "OrdQn", "Nar"), "$name → $code ($scale)")
        }
        val (titer, _) = LabParsePipeline.resolveLoinc("", "ANA Titer", "en", "", "1:160")
        assertEquals("Titr", loinc.detail(titer)?.property, titer)
        // A section heading with a result is never a panel.
        val (panel, _) = LabParsePipeline.resolveLoinc("HEPATITIS PANEL", "Hepatitis Panel", "en", "", "NON-REACTIVE")
        assertTrue(loinc.detail(panel)?.scale != "-", panel)
        // A threshold is a quantity: the unit still decides.
        val (crp, _) = LabParsePipeline.resolveLoinc("CRP", "CRP", "de", "mg/dl", "< 0,5")
        assertEquals("MCnc", loinc.detail(crp)?.property, crp)
    }

    @Test
    fun flagsCopiedIntoAValueOrUnitAreDropped() {
        assertEquals("231", LabParsePipeline.valueWithoutFlag("231 *"))
        assertEquals("1:160", LabParsePipeline.valueWithoutFlag("1:160 H"))
        assertEquals("positiv (+)", LabParsePipeline.valueWithoutFlag("positiv (+)"))
        assertEquals("2 +", LabParsePipeline.valueWithoutFlag("2 +"))
        assertEquals("", LabParsePipeline.unitWithoutFlag("H"))
        assertEquals("", LabParsePipeline.unitWithoutFlag("A"))
        assertEquals("mg/dl", LabParsePipeline.unitWithoutFlag("H mg/dl"))
        val report = AiLabReport(listOf(AiLabEntry("COL", "Colesterolo totale", "231 *", "mg/dL")), reportLanguage = "it")
        val value = LabParsePipeline.postProcess(report, "").values.single()
        assertEquals(231.0, value.numericValue)
        assertEquals("231", value.displayValue)
    }

    @Test
    fun everydayEnglishNamesResolveThroughLoincsLongNamesAndRelatedNames() {
        // The English label is LOINC's terse display name ("ALP [Catalytic activity/Vol]", "Urate…");
        // a US report's names (Quest, Function Health) match the long name or a related name instead.
        startCatalog("en-US")
        val cases = listOf(
            Triple("Alkaline Phosphatase", "U/L", "6768-6"), Triple("Uric Acid", "mg/dL", "3084-1"),
            Triple("Urea Nitrogen (BUN)", "mg/dL", "3094-0"), Triple("Platelet Count", "Thousand/uL", "777-3"),
            Triple("Thyroid-Stimulating Hormone (TSH)", "mIU/L", "3016-3"), Triple("DHEA Sulfate", "mcg/dL", "2191-5"),
            Triple("Methylmalonic Acid", "nmol/L", "13964-2"), Triple("Prostate Specific Antigen (PSA), Total", "ng/mL", "2857-1"),
            Triple("Thyroglobulin Antibodies", "IU/mL", "8098-6"), Triple("Thyroid Peroxidase Antibodies (TPO)", "IU/mL", "8099-4"),
            Triple("Tissue Transglutaminase Ab, IgG", "U/mL", "32998-7"), Triple("Deamidated Gliadin Ab (IgG)", "U/mL", "63459-2"),
            // #115: the right variant, not just the right analyte.
            Triple("Carbon Dioxide", "mmol/L", "2028-9"), Triple("Lead", "mcg/dL", "77307-7"),
            Triple("Celiac - Deamidated Gliadin IgA", "U/mL", "58709-7"), Triple("LDL Cholesterol", "mg/dL (calc)", "13457-7"),
            Triple("Lymphocytes", "%", "736-9"), Triple("Calcium", "mg/dL", "17861-6"),
        )
        for ((name, unit, expected) in cases) {
            assertEquals(expected to true, LabParsePipeline.resolveLoinc("", name, "en", unit), name)
        }
        // A related name is weaker than a name: "HGB" is hemoglobin, never the "DO-Hgb" deoxyhemoglobin.
        assertEquals("718-7" to true, LabParsePipeline.resolveLoinc("HGB", "HGB", "pl", "g/dl"))
        // A printed code never matches a related name: "AU" (ácido úrico) is no gold ("Au").
        assertEquals("AU" to false, LabParsePipeline.resolveLoinc("AU", "Ácido úrico", "es", "mg/dl"))
        // Total IgA still comes from its printed code — a single letter never spreads a name.
        assertEquals("2458-8" to true, LabParsePipeline.resolveLoinc("IgA", "Immunoglobulin A (IgA)", "en", "mg/dL"))
        // "% by wt" is a fraction: never the omega-3 concentration in moles.
        val (omega, _) = LabParsePipeline.resolveLoinc("", "Omega-3 Total", "en", "% by wt")
        assertTrue(LabCore.loinc!!.detail(omega)?.property != "SCnc", omega)
        // A formula for one population ("among black population") only when the report says so.
        val (gfr, _) = LabParsePipeline.resolveLoinc("", "Glomerular Filtration Rate", "en", "mL/min/1.73m2")
        assertFalse("population" in LabCore.loinc!!.detail(gfr)!!.method, LabCore.loinc!!.detail(gfr)!!.method)
        // The code picker finds a test by its everyday name too.
        assertTrue(LabCore.loinc!!.search("uric acid", language = "en", limit = 10).any { it.code == "3084-1" })
    }

    @Test
    fun aStatusLabelInFrontOfAValueIsDropped() {
        assertEquals("42", LabParsePipeline.valueWithoutFlag("In Range· 42"))
        assertEquals("6.1", LabParsePipeline.valueWithoutFlag("Above Range· 6.1"))
        assertEquals("<1.0", LabParsePipeline.valueWithoutFlag("In Range· <1.0"))
        assertEquals("231", LabParsePipeline.valueWithoutFlag("H 231"))
        // Not a flag: a blood group, or a result in words.
        assertEquals("A positive", LabParsePipeline.valueWithoutFlag("A positive"))
        assertEquals("Negative", LabParsePipeline.valueWithoutFlag("In Range· Negative"))
        val report = AiLabReport(listOf(AiLabEntry("DHEA-S", "DHEA Sulfate", "In Range· 211", "mcg/dL")), reportLanguage = "en")
        assertEquals(211.0, LabParsePipeline.postProcess(report, "").values.single().numericValue)
        // From mutation testing: a middle dot between digits is a decimal point (5·1 is 5.1), never a label.
        assertEquals("5·1", LabParsePipeline.valueWithoutFlag("5·1"))
    }

    /** From mutation testing (tools/quality/mutation.sh): rules whose opposite the other tests let through. */
    @Test
    fun aRowWithoutANameOrCodeIsDroppedAndBlankNamesAreNoNames() {
        val report = AiLabReport(
            listOf(
                AiLabEntry("", "", "5,1", "mmol/l"),
                AiLabEntry("", "Kalium", "4,1", "mmol/l"),
                AiLabEntry("2160-0", "", "0,8", "mg/dl"),
            ),
            reportLanguage = "de", patientName = "  ", authorName = "  ",
        )
        val result = LabParsePipeline.postProcess(report, "Kalium 4,1 mmol/l\nKreatinin 0,8 mg/dl")
        assertEquals(listOf(4.1, 0.8), result.values.map { it.numericValue })
        assertNull(result.patientName)
        assertNull(result.authorName)
        val named = LabParsePipeline.postProcess(report.copy(patientName = " Max ", authorName = " Labor "), "")
        assertEquals("Max" to "Labor", named.patientName to named.authorName)
    }

    @Test
    fun anImpossibleDateInTheTextIsNoDate() {
        assertEquals(emptySet(), LabParsePipeline.printedDates("Datum 2026-13-45, Befund 31.02.2026"))
        assertEquals(setOf(LocalDate(2026, 5, 6)), LabParsePipeline.printedDates("Datum 2026-05-06"))
    }

    @Test
    fun unrankedChemistryTermsAreKnownButNeverSuggested() {
        val loinc = LabCore.loinc!!
        // OmegaCheck (Quest/Function Health), LDL subparticles, eGFR CKD-EPI 2021: no common-test rank in LOINC.
        for (code in listOf("90909-3", "90910-1", "90911-9", "90914-3", "90915-0", "96735-6", "98979-8")) {
            assertTrue(loinc.isKnownLoinc(code), code)
            assertEquals(code, LabMapping.loincCode(code)!!.loinc)
        }
        // Named by their readable long name, in English.
        assertTrue("Omega 6 fatty acids" in loinc.term("90910-1")!!.name, loinc.term("90910-1")!!.name)
        // A printed code passes through; a name never resolves to them.
        assertEquals("98979-8" to false, LabParsePipeline.resolveLoinc("98979-8", "eGFR", "de", "ml/min/1,73m2"))
        val (gfr, _) = LabParsePipeline.resolveLoinc("", "glomeruläre Filtrationsrate", "de", "ml/min/1,73m2")
        assertTrue(gfr != "98979-8")
        // The code picker finds them — after every ranked term.
        val omega = loinc.search("omega fatty acids", language = "en", limit = 200)
        assertTrue(omega.any { it.code == "90910-1" }, omega.map { it.code }.toString())
        assertTrue(omega.dropWhile { it.rank < 2_000_000 }.all { it.rank >= 2_000_000 })
    }

    @Test
    fun duplicatesAreDetectedAndCollapsed() {
        val a = LabValue(code = "2160-0", name = "Creatinin", displayValue = "0.8", numericValue = 0.8, unit = "mg/dl")
        val b = a.copy(id = "b", displayValue = "0.9", numericValue = 0.9)
        val unmapped = LabValue(code = "KREA", name = "KREA", displayValue = "1", numericValue = 1.0, unit = "")
        assertEquals(setOf("2160-0"), listOf(a, b, unmapped).duplicateLoincCodes())
        assertEquals(listOf(a, unmapped), listOf(a, b, unmapped).deduplicatedByLoinc())
        // A deselected row isn't exported, so it isn't a conflict — and a row with data beats one without.
        val deselected = b.copy(isSelected = false)
        assertEquals(emptySet(), listOf(a, deselected).duplicateLoincCodes())
        val empty = a.copy(id = "c", numericValue = null)
        assertEquals(listOf(a), listOf(empty, a).deduplicatedByLoinc())
    }

    /** Function Health prints "<food> Allergy IgE"; LOINC says "<food> IgE". */
    @Test
    fun aPanelsOwnNamesResolveToTheirTerms() {
        fun code(name: String, unit: String, result: String) = LabParsePipeline.resolveLoinc(name, name, "en", unit, result)
        assertEquals("98979-8" to true, code("Creatinine-Based Estimated Glomerular Filtration Rate (eGFR)", "mL/min/1.73m2", "90"))
        assertEquals("788-0" to true, code("Red Cell Distribution Width (RDW)", "%", "13.0"))
        assertEquals("8061-4" to true, code("Antinuclear Antibodies (ANA) Screen", "", "Negative"))
        assertEquals("14957-5" to true, code("Albumin, Random Urine without Creatinine", "mg/dL", "0.5"))
        assertEquals("5794-3" to true, code("Occult Blood - Urine", "", "Negative"))
        assertEquals("32776-7" to true, code("Red Blood Cell (RBC) - Urine", "", "None Seen"))
        assertEquals("43729-3" to true, code("HDL Large", "nmol/L", "5000"))
        assertEquals("96735-6" to true, code("LDL Medium", "nmol/L", "200"))
        assertEquals("17782-4" to true, code("LDL Peak Size", "Angstrom", "220"))
        assertEquals("90911-9" to true, code("Omega-3 Total / OmegaCheck", "% by wt", "5.0"))
        assertEquals("90911-9" to true, code("Omega-3 Total", "% by wt", "5.0"))
        assertEquals("90912-7" to true, code("Omega-3: EPA", "% by wt", "1.0"))
        assertEquals("90913-5" to true, code("Omega-3: DPA", "% by wt", "1.0"))
        assertEquals("90914-3" to true, code("Omega-3: DHA", "% by wt", "2.0"))
        assertEquals("90916-8" to true, code("Omega-6: Arachidonic Acid", "% by wt", "10.0"))
        assertEquals("90917-6" to true, code("Omega-6: Linoleic Acid", "% by wt", "20.0"))
        assertEquals("90909-3" to true, code("Arachidonic Acid/EPA Ratio", "", "10.0"))
    }

    @Test
    fun aPanelsNameNeedsAUnitAndResultItsTermCanHold() {
        val directory = assertNotNull(LabCore.loinc)
        assertEquals("788-0", directory.printedNameMatch("rdw", "%", "13.0"))
        // RDW-SD is a volume, a count of urine red cells or a titer no finding, and part of a name is another name.
        assertNull(directory.printedNameMatch("RDW", "fL", "42"))
        assertNull(directory.printedNameMatch("Red Blood Cell (RBC) - Urine", "/HPF", "3"))
        assertNull(directory.printedNameMatch("Antinuclear Antibodies (ANA) Screen", "", "1:160"))
        assertNull(directory.printedNameMatch("Occult Blood", "", "Negative"))
        assertNull(directory.printedNameMatch("LDL Medium", "mg/dL", "50"))
        assertNull(directory.printedNameMatch(""))
    }

    @Test
    fun allergyIgeNamesResolveToTheFoodsIge() {
        startCatalog("en")
        val expected = mapOf(
            "Almond" to "6019-4", "Brazil Nut" to "6050-9", "Cashew Nut" to "6718-1", "Crab" to "6092-1", "Hazelnut" to "6136-6",
            "Macadamia Nut" to "11183-1", "Peanut" to "6206-7", "Scallop" to "7691-9", "Sesame Seed" to "6242-2", "Shrimp" to "6246-3",
            "Soybean" to "6248-9", "Walnut" to "6273-7", "Wheat" to "6276-0", "Clam" to "6076-4", "Codfish" to "6082-2",
            "Cow's Milk" to "7258-7", "Egg White" to "6106-9", "Lobster" to "6165-5", "Salmon" to "6237-2", "Tuna" to "6270-3",
        )
        for ((food, loinc) in expected) for (result in listOf("0.55", "<0.35")) {
            assertEquals(loinc to true, LabParsePipeline.resolveLoinc("", "$food Allergy IgE", "en", "kU/L", result), food)
        }
        // A name that matches wins over a made-up code (the model once wrote creatinine's for a report that prints none).
        assertEquals("6136-6" to true, LabParsePipeline.resolveLoinc("Creatinine", "Hazelnut Allergy IgE", "en", "kU/L", "0.55"))
    }

    /** The grade of an IgE result ("Class 2") is not its concentration. */
    @Test
    fun allergyIgeClassIsNotTheConcentration() {
        startCatalog("en")
        val code = LabParsePipeline.resolveLoinc("", "Brazil Nut Allergy IgE - Class", "en", "", "2").first
        assertTrue(code != "6050-9", code)
    }

    @Test
    fun aNameTheModelTranslatedResolvesByThePrintedOne() {
        val text = "Total Protein\n7.0 g/dL\nNitrite - Urine\nNegative\nSesame Seed IgE\n0.8 kU/L"
        val values = LabParsePipeline.postProcess(
            AiLabReport(
                listOf(
                    AiLabEntry("Total Protein", "Totalprotein", "7.0", "g/dL"),
                    AiLabEntry("KREA", "Kreatinin", "Negative", ""),
                    AiLabEntry("Sesame Seed IgE", "IgE", "0.8", "kU/L"),
                ),
                reportLanguage = "en",
            ),
            text,
        ).values
        // A code from the prompt's examples that the report doesn't print names no test of it.
        assertEquals(listOf("2885-2", "KREA", "6242-2"), values.map { it.code })
        assertEquals(listOf(false, true, false), values.map { it.needsSourceCheck })
    }

    @Test
    fun anAbbreviationInParenthesesDoesntHideTheTest() {
        fun code(name: String, unit: String, result: String) = LabParsePipeline.resolveLoinc(name, name, "en", unit, result).first
        assertEquals("787-2", code("Mean Corpuscular Volume (MCV)", "fL", "90.5"))
        assertEquals("6690-2", code("White Blood Cell (WBC) Count", "Thousand/uL", "6.1"))
        assertEquals("1884-6", code("Apolipoprotein B (ApoB)", "mg/dL", "95"))
        assertEquals("2458-8", code("Immunoglobulin A (IgA)", "mg/dL", "210"))
        // What follows the abbreviation says it is another test: never looked up without it.
        val fluid = "Red Blood Cell (RBC) - Joint"
        assertEquals(fluid, code(fluid, "", "None Seen"))
    }

    /** LOINC has a "pure mass fraction" beside the usual one: a value would leave its earlier readings' trend. */
    @Test
    fun aPercentageIsThePlainFractionNotThePureOne() {
        fun code(name: String, result: String) = LabParsePipeline.resolveLoinc(name, name, "en", "%", result).first
        for (name in listOf("HbA1c", "Hemoglobin A1c", "Hemoglobin A1c (HbA1c)")) assertEquals("4548-4", code(name, "6.1"), name)
        assertEquals("12841-3", code("Prostate Specific Antigen (PSA) %, Free", "30"))
    }

    @Test
    fun aSkippedRatioIsAddedThoughItIsPrintedAsCalculated() {
        val text = "Total Cholesterol\n180 mg/dL\nTotal Cholesterol / HDL Ratio\nIn Range • 3.6 (calc)\nHDL-Cholesterol\n50 mg/dL\n" +
            "Triglycerides\n90 mg/dL\nZinc\n80 mcg/dL\nWeight\n180.0 lbs"
        val values = LabParsePipeline.postProcess(AiLabReport(emptyList(), reportLanguage = "en"), text).values
        val ratio = values.single { it.code == "9830-1" }
        assertEquals("3.6" to "", ratio.displayValue to ratio.unit)
        assertTrue(ratio.needsSourceCheck)
        assertEquals(5, values.size, "a weight in pounds is no lab value")
    }

    @Test
    fun aReportWithResultsBelowTheNamesPutsTheModelRight() {
        val text = "Hazelnut IgE\n0.55 kU/L\nTuna IgE\nIn Range • <0.35 kU/L\nMean Corpuscular Volume (MCV)\n90.5 fL\n" +
            "Nitrite - Urine\nIn Range • Negative\nWeight\n180.0 lbs\nTriiodothyronine (T3) Free\n3.0 pg/mL\nABO Group O"
        val values = LabParsePipeline.postProcess(
            AiLabReport(
                listOf(
                    AiLabEntry("IgE", "IgE", "0.55 kU/L", "kU/L"),
                    AiLabEntry("Tuna IgE", "IgE gegen Thunfisch", "In Range • <0.35", "kU/L"),
                    AiLabEntry("MCV", "Mean Corpuscular Volume", "90.5", "fL"),
                    AiLabEntry("KREA", "Kreatinin", "Negative", ""),
                    AiLabEntry("Triiodothyronine (T3) Free", "Triiodothyronine (T3) Free", "0", "pg/mL"),
                    AiLabEntry("ABO Group", "ABO Group", "O", ""),
                ),
                reportLanguage = "en",
            ),
            text,
        ).values
        assertEquals(
            listOf("6136-6" to "0.55", "6270-3" to "<0.35", "787-2" to "90.5", "5802-4" to "Negative", "3051-0" to "3.0"),
            values.take(5).map { it.code to it.displayValue },
        )
        // What the model didn't read as printed is there to compare; a weight in pounds is no lab value.
        assertEquals(listOf(true, false, false, true, true, false), values.map { it.needsSourceCheck })
        assertEquals("O", values.last().displayValue)
    }
}
