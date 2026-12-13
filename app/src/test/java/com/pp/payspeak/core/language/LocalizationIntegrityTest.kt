package com.pp.payspeak.core.language

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.text.Normalizer
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Regression guard preventing Unicode dotted-circle defects (e.g. Marathi `अ`+`ॅ` or `अ`+ZWJ+`ॅ`
 * instead of precomposed `ॲ` U+0972), missing translation keys, or format-specifier mismatches
 * across all 7 PaySpeak localizations and Kotlin spoken strings.
 */
class LocalizationIntegrityTest {

    private val resDir: File by lazy {
        listOf(
            File("src/main/res"),
            File("app/src/main/res")
        ).first { it.isDirectory }
    }

    private val kotlinSrcDir: File by lazy {
        listOf(
            File("src/main/java"),
            File("app/src/main/java")
        ).first { it.isDirectory }
    }

    private val langFolders = listOf(
        "values",
        "values-hi",
        "values-mr",
        "values-gu",
        "values-bn",
        "values-kn",
        "values-te"
    )

    private val formatSpecRegex = Regex("""%(?:\d+\$)?[-#+ 0,(]*\d*(?:\.\d+)?[sdfxXbc]""")
    private val decomposedIndicPatterns = listOf(
        "DEV_CANDRA_A (use precomposed ॲ U+0972)" to Regex("""\u0905[\u200c\u200d]?\u0945"""),
        "DEV_CANDRA_O (use precomposed ऑ U+0911)" to Regex("""[\u0905\u0906][\u200c\u200d]?\u0949"""),
        "DEV_CANDRA_E (use precomposed ऍ U+090D)" to Regex("""\u090f[\u200c\u200d]?\u0945"""),
        "DEV_AA (use precomposed आ U+0906)" to Regex("""\u0905[\u200c\u200d]?\u093e"""),
        "GUJ_CANDRA_E (use precomposed ઍ U+0A8D)" to Regex("""\u0a85[\u200c\u200d]?\u0ac5"""),
        "GUJ_CANDRA_O (use precomposed ઑ U+0A91)" to Regex("""[\u0a85\u0a86][\u200c\u200d]?\u0ac9"""),
        "ZWJ_ZWNJ_BEFORE_COMBINING_MARK" to Regex("""[\u200c\u200d][\u093c-\u094c\u0901-\u0903\u0a81-\u0a83\u0abc-\u0acc\u0981-\u0983\u09bc-\u09cc\u0c82-\u0c83\u0cbe-\u0ccc\u0c01-\u0c03\u0c3e-\u0c4c]"""),
        "DOUBLE_DEV_OR_GUJ_MATRA" to Regex("""[\u093e-\u094c][\u093e-\u094c]|[\u0abe-\u0acc][\u0abe-\u0acc]"""),
        "DOUBLE_VIRAMA" to Regex("""\u094d\u094d|\u09cd\u09cd|\u0acd\u0acd|\u0c4d\u0c4d|\u0ccd\u0ccd"""),
        "LITERAL_DOTTED_CIRCLE_OR_REPLACEMENT" to Regex("""[\u25cc\ufffd]""")
    )

    private fun parseStringsXml(file: File): LinkedHashMap<String, String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("string")
        val out = LinkedHashMap<String, String>(nodes.length)
        for (i in 0 until nodes.length) {
            val el = nodes.item(i)
            val name = el.attributes.getNamedItem("name").nodeValue
            out[name] = el.textContent
        }
        return out
    }

    @Test
    fun allSevenLanguagesHaveExactKeyAndFormatSpecifierParity() {
        val baseMap = parseStringsXml(File(resDir, "values/strings.xml"))
        assertTrue("Base English strings.xml must not be empty", baseMap.size > 400)

        for (folder in langFolders.drop(1)) {
            val map = parseStringsXml(File(resDir, "$folder/strings.xml"))
            val missing = baseMap.keys - map.keys
            val extra = map.keys - baseMap.keys
            assertEquals("$folder missing keys: $missing", emptySet<String>(), missing)
            assertEquals("$folder extra keys: $extra", emptySet<String>(), extra)

            for ((key, enValue) in baseMap) {
                val enSpecs = formatSpecRegex.findAll(enValue).map { it.value }.sorted().toList()
                val trSpecs = formatSpecRegex.findAll(map.getValue(key)).map { it.value }.sorted().toList()
                assertEquals("$folder/$key format specifiers mismatch", enSpecs, trSpecs)
            }
        }
    }

    @Test
    fun allSevenLanguagesHaveZeroBrokenIndicUnicodeOrDottedCircleTriggers() {
        val violations = mutableListOf<String>()
        for (folder in langFolders) {
            val map = parseStringsXml(File(resDir, "$folder/strings.xml"))
            for ((key, value) in map) {
                if (Normalizer.normalize(value, Normalizer.Form.NFC) != value) {
                    violations += "$folder/$key: NOT_NFC ($value)"
                }
                for ((label, regex) in decomposedIndicPatterns) {
                    if (regex.containsMatchIn(value)) {
                        violations += "$folder/$key: $label -> $value"
                    }
                }
            }
        }
        assertEquals(
            "Found Indic Unicode / dotted-circle defects:\n${violations.joinToString("\n")}",
            emptyList<String>(),
            violations
        )
    }

    @Test
    fun kotlinSourcesHaveZeroBrokenDevanagariOrGujaratiCandraSequences() {
        val violations = mutableListOf<String>()
        val sourcePatterns = decomposedIndicPatterns.take(6) + decomposedIndicPatterns.last()
        kotlinSrcDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { file ->
                file.readLines().forEachIndexed { idx, line ->
                    for ((label, regex) in sourcePatterns) {
                        if (regex.containsMatchIn(line)) {
                            violations += "${file.name}:${idx + 1}: $label"
                        }
                    }
                }
            }
        assertEquals(
            "Found broken Indic Unicode in Kotlin sources:\n${violations.joinToString("\n")}",
            emptyList<String>(),
            violations
        )
    }
}
