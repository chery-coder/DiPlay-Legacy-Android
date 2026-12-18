// SPDX-License-Identifier: AGPL-3.0-only
package com.shilapi.xcertplay

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class DiPlayDiagnosticReportTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun failedProbeKeepsRedactedLogsInTheirOriginalOrder() {
        val logs = files.newFolder("logs")
        File(logs, "bluetooth-diagnostic.log").writeText("peer=AB:CD:EF:01:02:03\nssid=hidden")
        File(logs, PrivateCrashLog.reportNames.first()).writeText("previous exit\nTRACE bytes")
        File(logs, "diplay.log").writeText("route=10.0.0.1\npassword=secret\nsession ended")

        val report = DiPlayDiagnosticReport.core(files.root, "test", IllegalStateException("sensitive details"))
        assertTrue(report.startsWith("DiPlay test"))
        assertTrue(report.contains("Full report build failed: IllegalStateException"))
        assertTrue(report.contains("peer=[address]"))
        assertTrue(report.contains("route=[ip]"))
        assertTrue(report.contains("previous exit"))
        assertTrue(report.indexOf("peer=[address]") < report.indexOf("previous exit"))
        assertTrue(report.indexOf("previous exit") < report.indexOf("route=[ip]"))
        assertTrue(report.endsWith("session ended\n"))
        for (secret in listOf("sensitive details", "AB:CD", "hidden", "TRACE bytes", "10.0.0.1", "secret")) {
            assertFalse(secret, report.contains(secret))
        }
    }

    @Test fun onlyRedactedBluetoothLinesCountTowardsTheTailLimit() {
        val logs = files.newFolder("logs")
        File(logs, "bluetooth-diagnostic.log").writeText(buildString {
            repeat(125) {
                appendLine("scan $it")
                appendLine("payload=not for export")
            }
        })
        val report = DiPlayDiagnosticReport.core(files.root, "test", Exception())
        assertTrue(report.contains("5 earlier bluetooth-diagnostic.log line(s) omitted"))
        assertFalse(report.contains("not for export"))
        assertEquals((5..124).map { "scan $it" }, report.lines().filter { it.startsWith("scan ") })
    }

    @Test fun previewKeepsTheExactLimitAndOnlyTruncatesTheBeginningOfLargerReports() {
        val tail = "x".repeat(100 * 1024)
        assertEquals(tail, DiPlayDiagnosticReport.preview(tail))
        val large = "discard this header\n$tail"
        val preview = DiPlayDiagnosticReport.preview(large)
        assertEquals(tail, preview.substringAfter('\n'))
        assertTrue(preview.substringBefore('\n').contains("100KB"))
        assertFalse(preview.contains("discard this header"))
        assertTrue(large.startsWith("discard this header"))
    }
}
