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

    // DiPlay #1400: every language's no-Wi-Fi-service guidance names the exact hotspot interface field label.
    @Test fun theHotspotInterfaceHelpNamesTheFieldByItsLabel() {
        val folders = res.listFiles { file -> file.name.matches(Regex("values(-[a-z]{2}(-r[A-Z]{2})?)?")) }!!
        for (folder in folders) {
            val text = strings(folder)
            val fieldLabel = text.getValue("settings_hotspot_interface")
            val neededHelp = text.getValue("settings_hotspot_interface_needed_help")
            val notFoundHelp = text.getValue("connection_help_hotspot_interface_not_found")
            assertTrue("${folder.name}: $neededHelp", fieldLabel in neededHelp)
            assertTrue("${folder.name}: $notFoundHelp", fieldLabel in notFoundHelp)
        }
    }

    @Test fun noWifiServiceDiagnosticLinesSurviveRedactorUnchanged() {
        for (entered in listOf(true, false)) {
            val line = "generation=2 ${com.shilapi.xcertplay.network.ManualHotspotLines.noWifiService(entered)}"
            assertEquals(line, DiagnosticRedactor.redact(line))
        }
        val failureLine = "Could not establish MANUAL hotspot: ${com.shilapi.xcertplay.network.ManualHotspotLines.interfaceRequired()}"
        assertEquals(failureLine, DiagnosticRedactor.redact(failureLine))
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
