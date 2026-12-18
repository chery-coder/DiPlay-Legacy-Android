// SPDX-License-Identifier: AGPL-3.0-only
// UI copy and visual language adapted from DiAuto. See docs/THIRD_PARTY_NOTICES.md.
package com.shilapi.xcertplay

import android.content.Context
import android.os.Build
import com.shilapi.xcertplay.hud.BydOutputSettings
import com.shilapi.xcertplay.hud.BydVehicleField
import com.shilapi.xcertplay.hud.BydVehicleFieldStore
import java.io.File

/** The saved and previewed report share the same redaction and session log ordering. */
internal object DiPlayDiagnosticReport {
    /** In-app report preview cap: weak head units cannot lay out a huge TextView. */
    private const val REPORT_PREVIEW_CHARS = 100 * 1024
    /** Bound multi-day USB BT scan history so it never buries diplay.log in exported reports. */
    private const val BLUETOOTH_DIAGNOSTIC_REPORT_MAX_LINES = 120

    /**
     * Issue #289: the core of the report (header plus session logs) with no
     * subsystem probes, used when the full build throws on an OEM ROM — the
     * session logs are the part worth exporting in almost every case.
     */
    fun core(filesDir: File, version: String, buildError: Throwable): String = buildString {
        appendLine("DiPlay $version · private beta diagnostic report (core)")
        appendLine("Android ${Build.VERSION.RELEASE} / API ${Build.VERSION.SDK_INT}")
        appendLine("Head unit: ${Build.MANUFACTURER} ${Build.MODEL}")
        appendLine("Full report build failed: ${buildError.javaClass.simpleName}")
        appendLine()
        appendSessionLogs(this, filesDir)
    }

    private fun appendSessionLogs(out: StringBuilder, filesDir: File) {
        val names = listOf("bluetooth-diagnostic.log") + PrivateCrashLog.reportNames + SessionLogFile.REPORT_NAMES
        names.forEach { name ->
            val file = File(filesDir, "logs/$name")
            if (file.isFile) {
                appendDiagnosticLogFile(out, name, file)
            }
        }
    }

    private fun appendDiagnosticLogFile(out: StringBuilder, name: String, file: File) {
        out.appendLine("--- $name ---")
        runCatching {
            if (name == "bluetooth-diagnostic.log") {
                val tail = java.util.ArrayDeque<String>(BLUETOOTH_DIAGNOSTIC_REPORT_MAX_LINES)
                var omitted = 0
                file.useLines { lines ->
                    lines.forEach { raw ->
                        val redacted = DiagnosticRedactor.redact(raw) ?: return@forEach
                        if (tail.size >= BLUETOOTH_DIAGNOSTIC_REPORT_MAX_LINES) {
                            tail.removeFirst()
                            omitted++
                        }
                        tail.addLast(redacted)
                    }
                }
                if (omitted > 0) {
                    out.appendLine("... ($omitted earlier bluetooth-diagnostic.log line(s) omitted; showing tail $BLUETOOTH_DIAGNOSTIC_REPORT_MAX_LINES)")
                }
                tail.forEach { out.appendLine(it) }
            } else {
                file.useLines { lines -> lines.forEach { line -> DiagnosticRedactor.redact(line)?.let { out.appendLine(it) } } }
            }
        }
    }

    /** Builds the full diagnostic report text (used by view-log and export). */
    fun build(appContext: Context, version: String, setupError: String?): String = buildString {
        appendLine("DiPlay $version · private beta diagnostic report")
        appendLine("Android ${Build.VERSION.RELEASE} / API ${Build.VERSION.SDK_INT}")
        appendLine("Head unit: ${Build.MANUFACTURER} ${Build.MODEL}")
        appendLine("--- Legacy USB / wireless / TLS provider diagnostics ---")
        append(LegacyConnectionProbe.report(appContext))
        appendLine("Connection: ${if (AirPlayPersistence.loadWirelessEnabled(appContext)) "wireless" else "USB"}")
        appendLine("Authentication: local experimental beta identity; no remote fallback")
        appendLine("CarPlay setup: ${if (setupError == null) "ready" else "authentication unavailable"}")
        appendLine("Saved video preference (may differ from active session): ${if (AirPlayPersistence.loadHevcEnabled(appContext)) "HEVC" else "H.264"}; ${AirPlayPersistence.loadFps(appContext)} fps")
        appendLine("CarPlay size: ${com.shilapi.xcertplay.airplay.CarPlaySize.fromWidthMillimeters(AirPlayPersistence.loadWidthPhysicalMm(appContext)).label}")
        appendLine("Saved resolution preference (may differ from active session): ${AirPlayPersistence.loadDisplayScalePercent(appContext)}%")
        appendLine("Session: ${if (CarPlayBackgroundSession.active) "active" else if (CarPlayBackgroundSession.hasSession()) "connecting" else "stopped"}")
        appendLine("Head-unit board: ${Build.BOARD}; hardware: ${Build.HARDWARE}; build: ${Build.DISPLAY}")
        appendLine(HardwareInfoReport.summaryLine(appContext))
        appendLine()
        appendLine("--- Current cluster display diagnostics (even when disabled) ---")
        appendLine(ClusterMapPresentation.diagnosticReport(appContext))
        appendLine()
        appendLine("--- ADB cluster activity routing ---")
        appendLine("adbClusterActivityEnabled=${AirPlayPersistence.loadAdbClusterEnabled(appContext)}")
        appendLine("clusterActivityMainTask=${ClusterActivityOutput.mainTaskId} surfaceValid=${ClusterActivityOutput.surface?.isValid}")
        AdbClusterRouter.report(appContext).lineSequence().forEach { line ->
            DiagnosticRedactor.redact(line)?.let { appendLine(it) }
        }
        appendLine()
        appendLine("--- Standalone HUD compatibility ---")
        appendLine(BydOutputSettings.standaloneHudDiagnosticReport(appContext))
        appendLine()
        appendLine("--- BYD vehicle-data probe ---")
        appendLine(
            "mode=${if (BydOutputSettings.legacyVehicleProbe(appContext)) "legacy-probe" else "default"} " +
                "switches location=${AirPlayPersistence.loadLocationReportingEnabled(appContext)} " +
                "battery=${BydOutputSettings.batteryToIphone(appContext)} " +
                "wheelSpeed=${BydOutputSettings.wheelSpeedToIphone(appContext)} " +
                "parkedVideo=${BydOutputSettings.videoWhileParked(appContext)}",
        )
        val bydCapabilities = BydVehicleFieldStore.load(appContext)
        if (bydCapabilities == null) {
            appendLine("no saved successful probe")
        } else {
            appendLine(
                "catalog=${bydCapabilities.catalogAvailable} detectedAt=${bydCapabilities.detectedAtMillis} " +
                    "savedFirmware=${bydCapabilities.firmwareKey} " +
                    "currentFirmware=${BydVehicleFieldStore.firmwareKey()}",
            )
            for (field in BydVehicleField.entries) {
                val probe = bydCapabilities.result(field)
                appendLine("${field.name}: supported=${probe.supported} " +
                    (probe.address?.let { "tx=${it.transaction} dev=${it.device} fid=${it.fid} source=${it.source}" }
                        ?: "address=none"))
            }
        }
        appendLine()
        appendLine("--- Last display negotiation (timestamps distinguish it from current settings) ---")
        appendLine(DisplayDiagnosticSnapshot.report(appContext))
        appendLine()
        appendLine("--- Last received boot and app-launch result ---")
        appendLine(StartupDiagnosticSnapshot.report(appContext))
        appendLine()
        appendLine("--- Android Auto / CarLife session diagnostics ---")
        append(AapDiagnostics.diagnosticReport())
        appendLine("Experimental display: dockBarRefront=${AirPlayPersistence.loadDockBarRefront(appContext)}")
        appendLine("Startup settings: openAfterBoot=${AirPlayPersistence.loadAutoStartOnBoot(appContext)} " +
            "connectWhenOpened=${DiPlayPreferences.autoConnect(appContext)}")
        appendLine()
        appendLine("--- Recent own-app process exits (Android 11+) ---")
        appendLine(ProcessExitDiagnostics.report(appContext))
        appendLine()
        appendSessionLogs(this, appContext.filesDir)
    }

    // Some head units (e.g. Allwinner T3, real API 19) choke laying out a multi-hundred-KB
    // TextView: the tap then appears dead. Show only the tail in-app; the full report is
    // already saved to storage by the export step.
    fun preview(report: String): String = if (report.length > REPORT_PREVIEW_CHARS) {
        "…[仅显示尾部 ${REPORT_PREVIEW_CHARS / 1024}KB，全文已保存到文件]\n" +
            report.takeLast(REPORT_PREVIEW_CHARS)
    } else report
}
