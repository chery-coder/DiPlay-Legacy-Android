// SPDX-License-Identifier: AGPL-3.0-only
// UI copy and visual language adapted from DiAuto. See docs/THIRD_PARTY_NOTICES.md.
package com.shilapi.xcertplay

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.*
import com.shilapi.xcertplay.host.R

internal fun DiPlayActivity.addDiagnosticsSections(content: LinearLayout) {
    filteredSection(content, SettingsSection.DIAGNOSTICS,
        getString(R.string.diagnostics), R.drawable.ic_dp_diagnostics) { card ->
        card.addView(diagnostics.viewLogButton(), matchButton(10, 60))
        // 日志输出开关（issue #186）：关闭后不再收集会话日志，降低老车机负载；重启应用后生效。
        toggle(
            card,
            getString(R.string.settings_log_output_title),
            getString(R.string.settings_log_output_subtitle),
            AirPlayPersistence.loadDebugLogsEnabled(this),
        ) { AirPlayPersistence.saveDebugLogsEnabled(this, it) }
        card.addView(diagnostics.saveReportButton(), matchButton(10, 60))
        card.addView(button(getString(R.string.choose_save_location), false) { chooseReportDestination() }, matchButton(10, 60))
        // 蓝牙诊断：SDP/RFCOMM 有界探针，排查原生蓝牙配对冲突类问题（port 自 xiaomiren/DiPlay）。
        card.addView(button(getString(R.string.settings_bluetooth_diagnostic), false) {
            openBluetoothDiagnostics()
        }, matchButton(10, 60))
        // 硬件信息（IKT54J 建议 G）：把车机配置整理成一张可拍照/可复制的文本卡，
        // 方便同车型车主横向对比硬件批次差异；不含任何设备唯一标识。
        card.addView(button(getString(R.string.settings_hardware_info_title), false) {
            diagnostics.showHardwareInfo()
        }, matchButton(10, 60))
        card.addView(label(getString(R.string.settings_hardware_info_subtitle), 14, MUTED).apply { setPadding(0, dp(4), 0, 0) })
        val destination = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) getString(R.string.reports_save_to_downloads_diplay) else getString(R.string.choose_where_to_save_your_report)
        card.addView(label(destination + getString(R.string.nothing_is_sent_automatically_protocol_payloads_and_creden), 14, MUTED).apply { setPadding(0, dp(12), 0, 0) })
    }
}

internal fun DiPlayActivity.addUtilitiesSections(content: LinearLayout) {
    filteredSection(content, SettingsSection.PERMISSIONS_AND_HELP,
        getString(R.string.permissions_and_connection_help), R.drawable.ic_dp_permissions) { card ->
        card.addView(label(getString(R.string.nearby_devices_connects_your_iphone_microphone_enables_sir), 16, MUTED))
        card.addView(button(getString(R.string.app_permissions), false) { openSystem(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }, matchButton(16, 60))
        card.addView(button(getString(R.string.bluetooth_settings), false) { openSystem(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }, matchButton(10, 60))
        card.addView(button(getString(R.string.wireless_connection_help), false) { wirelessHelp() }, matchButton(10, 60))
    }
    filteredSection(content, SettingsSection.ABOUT,
        getString(R.string.about), R.drawable.ic_dp_about) { card ->
        card.addView(button(getString(R.string.about_diplay), false) { page = "about"; render() }, matchButton(0, 60))
        card.addView(button(getString(R.string.update_check_now), false) { updater.check(manual = true) }, matchButton(10, 60))
        updateAvailabilityRow(card)
    }
    languageSettings(content)
}
