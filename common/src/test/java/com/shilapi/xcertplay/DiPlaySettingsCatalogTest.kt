package com.shilapi.xcertplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiPlaySettingsCatalogTest {
    private val catalog = DiPlaySettingsCatalog()
    private fun selected() = SettingsSection.entries.filter(catalog::includes).toSet()

    @Test fun everyCategoryFiltersOnlyItsOwnCards() {
        val all = SettingsSection.entries.toSet()
        for (category in SettingsCategory.entries) {
            val sections = SettingsInformationArchitecture.sectionsByCategory.getValue(category)
            catalog.render(sections) { assertEquals(sections, selected()) }
            assertEquals(all, selected())
        }
    }

    @Test fun nestedSearchRenderRestoresTheVisibleCategoryAfterFailure() {
        val display = setOf(SettingsSection.DISPLAY_AND_PERFORMANCE)
        catalog.render(display) {
            val error = runCatching {
                catalog.render(setOf(SettingsSection.USB_BLUETOOTH)) {
                    assertFalse(catalog.includes(SettingsSection.DISPLAY_AND_PERFORMANCE))
                    assertTrue(catalog.includes(SettingsSection.USB_BLUETOOTH))
                    error("render interrupted")
                }
            }.exceptionOrNull()
            assertEquals("render interrupted", error?.message)
            assertEquals(display, selected())
        }
        assertEquals(SettingsSection.entries.toSet(), selected())
    }
}
