package com.shilapi.xcertplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class SettingsTranslationsTest {
    private val res = File("src/main/res")
    // Include unnumbered arguments, widths and precision. A literal "% steps" also
    // needs checking because Formatter reads its first three characters as "% s".
    private val placeholder = Regex("%(?:\\d+\\$)? ?\\d*(?:\\.\\d+)?[sdf]")

    @Test fun everyStringIsTranslatedWithTheSamePlaceholders() {
        val base = strings(File(res, "values"))
        val locales = res.listFiles { file -> file.name.matches(Regex("values-[a-z]{2}(-r[A-Z]{2})?")) }!!
        for (locale in locales) {
            val translated = strings(locale)
            assertEquals(locale.name, emptySet<String>(), base.keys - translated.keys)
            for ((name, text) in base) {
                val translation = translated.getValue(name)
                assertTrue("${locale.name}/$name", translation.isNotBlank())
                assertEquals("${locale.name}/$name", placeholders(text), placeholders(translation))
            }
        }
    }

    private fun placeholders(text: String) = placeholder.findAll(text.replace("%%", "")).map { it.value }.sorted().toList()

    // A macOS copy can leave binary AppleDouble files beside the XML resources.
    private fun strings(folder: File): Map<String, String> = folder.listFiles { file ->
        file.isFile && file.extension == "xml" && !file.name.startsWith("._")
    }!!
        .flatMap { file ->
            val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getElementsByTagName("string")
            (0 until nodes.length).map { nodes.item(it) }.map { it.attributes.getNamedItem("name").nodeValue to it.textContent }
        }.toMap()
}
