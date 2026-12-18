// SPDX-License-Identifier: AGPL-3.0-only
// UI copy and visual language adapted from DiAuto. See docs/THIRD_PARTY_NOTICES.md.
package com.shilapi.xcertplay

import android.view.View
import android.view.ViewGroup
import android.widget.*
import com.shilapi.xcertplay.host.R
import java.util.Locale

import com.shilapi.xcertplay.DiPlayActivity.SettingsSearchResult
import com.shilapi.xcertplay.DiPlayActivity.Companion.VALUE_SEPARATOR

// Renders every category into a detached view and records what the builders label.
// render() afterwards replaces every widget reference those detached builds assigned.
// ponytail: indexes the default state only; controls behind an expander (vehicle data) are not found.
internal fun DiPlayActivity.indexSettingsPages(): List<SettingsSearchResult> {
    val selected = settingsCategory
    // Category names first, so a card that only links to a category cannot claim its name.
    val index = SettingsCategory.entries.associateByTo(linkedMapOf(), ::settingsCategoryTitle)
    try {
        for (category in SettingsCategory.entries.filter { it != SettingsCategory.OVERVIEW } + SettingsCategory.OVERVIEW) {
            settingsCategory = category
            val titles = mutableListOf(settingsCategoryTitle(category))
            settingsCatalog.searchIndexSink = titles
            settingsCategoryContent(column())
            titles.forEach { index.putIfAbsent(it, category) }
        }
    } finally {
        settingsCatalog.searchIndexSink = null
        settingsCategory = selected
    }
    render()
    return index.map { SettingsSearchResult(it.key, it.value) }
}

internal fun DiPlayActivity.matchSettingsPages(index: List<SettingsSearchResult>, query: String): List<SettingsSearchResult> {
    val words = query.trim().lowercase(Locale.getDefault()).split(Regex("\\s+")).filter(String::isNotEmpty)
    if (words.isEmpty()) return emptyList()
    return index.filter { result ->
        val haystack = "${result.title} ${settingsCategoryTitle(result.category)}".lowercase(Locale.getDefault())
        words.all(haystack::contains)
    }
}

internal fun DiPlayActivity.navigateToSearchResult(result: SettingsSearchResult) {
    settingsCategory = result.category
    render()
    val scroll = rootScroll ?: return
    val match = descendants(scroll).filterIsInstance<TextView>().firstOrNull {
        it.text.toString() == result.title || it.text.startsWith(result.title + VALUE_SEPARATOR)
    } ?: return
    val target = generateSequence<View>(match) { it.parent as? View }.firstOrNull { it.isClickable } ?: match
    scroll.afterLegacyLayout {
        var top = 0
        var view: View? = target
        while (view != null && view !== scroll) { top += view.top; view = view.parent as? View }
        scroll.smoothScrollTo(0, (top - dp(24)).coerceAtLeast(0))
        target.requestFocus()
        target.isPressed = true
        handler.postDelayed({ target.isPressed = false }, SEARCH_HIGHLIGHT_MILLIS)
    }
}

private fun DiPlayActivity.descendants(view: View): Sequence<View> = sequence {
    yield(view)
    if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(descendants(view.getChildAt(i)))
}

internal fun DiPlayActivity.showSettingsSearch() {
    val index = indexSettingsPages()
    val dialogContext = themedDialogContext()
    val input = dialogEditText {
        setSingleLine()
        hint = getString(R.string.settings_search_hint)
        // Landscape head units would otherwise cover the results with a full-screen editor.
        imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI or
            android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
    }
    val results = mutableListOf<SettingsSearchResult>()
    val adapter = android.widget.ArrayAdapter<String>(dialogContext, android.R.layout.simple_list_item_1)
    val list = android.widget.ListView(dialogContext).apply { this.adapter = adapter }
    val empty = label(getString(R.string.settings_search_empty), 15, MUTED).apply {
        setPadding(dp(8), dp(12), dp(8), dp(12)); visibility = View.GONE
    }
    fun update() {
        results.clear(); results += matchSettingsPages(index, input.text.toString())
        adapter.clear()
        adapter.addAll(results.map { "${it.title} — ${settingsCategoryTitle(it.category)}" })
        empty.visibility = if (results.isEmpty() && input.text.isNotBlank()) View.VISIBLE else View.GONE
    }
    input.addTextChangedListener(object : android.text.TextWatcher {
        override fun afterTextChanged(s: android.text.Editable?) = update()
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
    })
    val body = column().apply {
        setPadding(dp(20), dp(8), dp(20), 0)
        addView(input)
        addView(empty)
        // Short screens keep the results above the keyboard.
        addView(list, LinearLayout.LayoutParams(-1, dp(if (resources.configuration.screenHeightDp < 600) 160 else 320)))
    }
    val dialog = themedAlertDialogBuilder()
        .setTitle(getString(R.string.settings_search))
        .setView(body)
        .setNegativeButton(getString(R.string.cancel), null)
        .show()
    list.setOnItemClickListener { _, _, position, _ ->
        dialog.dismiss()
        navigateToSearchResult(results[position])
    }
    input.requestFocus()
}

private const val SEARCH_HIGHLIGHT_MILLIS = 900L
