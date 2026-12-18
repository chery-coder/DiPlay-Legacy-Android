// SPDX-License-Identifier: AGPL-3.0-only
// UI copy and visual language adapted from DiAuto. See docs/THIRD_PARTY_NOTICES.md.
package com.shilapi.xcertplay

import android.widget.*

/** An Activity owns a single catalog. A detached search render can temporarily replace
 * the selected sections without leaking that selection to the live page. */
internal class DiPlaySettingsCatalog {
    private var selection: Set<SettingsSection>? = null
    var searchIndexSink: MutableList<String>? = null
    var readinessCard: LinearLayout? = null
        private set
    private var lastReadiness: SettingsReadiness? = null

    fun bindReadiness(card: LinearLayout?) {
        readinessCard = card
        lastReadiness = null
    }

    fun readinessChanged(state: SettingsReadiness): Boolean {
        if (state == lastReadiness) return false
        lastReadiness = state
        return true
    }

    fun includes(key: SettingsSection): Boolean = selection?.contains(key) != false

    fun render(sections: Set<SettingsSection>, build: () -> Unit) {
        val previous = selection
        selection = sections
        try {
            build()
        } finally {
            selection = previous
        }
    }
}

internal fun DiPlayActivity.renderSections(content: LinearLayout, sections: Set<SettingsSection>) {
    settingsCatalog.render(sections) { allSettingsSections(content) }
}

private fun DiPlayActivity.allSettingsSections(content: LinearLayout) {
    addVehicleKeysSections(content)
    addConnectionSections(content)
    addDiagnosticsSections(content)
    addAutomaticConnectionSections(content)
    addDisplaySections(content)
    addAdvancedSections(content)
    addCarButtonSections(content)
    addAudioSections(content)
    addLocationSections(content)
    addNavigationSections(content)
    addUtilitiesSections(content)
}

internal fun DiPlayActivity.filteredSection(
    parent: LinearLayout,
    key: SettingsSection,
    title: String,
    icon: Int? = null,
    build: (LinearLayout) -> Unit,
) {
    if (!settingsCatalog.includes(key)) return
    section(parent, title, icon, build)
}
