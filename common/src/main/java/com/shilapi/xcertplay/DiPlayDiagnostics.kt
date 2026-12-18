// SPDX-License-Identifier: AGPL-3.0-only
// UI copy and visual language adapted from DiAuto. See docs/THIRD_PARTY_NOTICES.md.
package com.shilapi.xcertplay

import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.util.Log
import android.widget.Button
import android.widget.ScrollView
import com.shilapi.xcertplay.compat.isRealSdkAtLeast
import com.shilapi.xcertplay.host.R
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Activity-scoped report UI. An export may outlive a settings page rebuild. */
internal class DiPlayDiagnostics(private val activity: DiPlayActivity) {
    private var exportInProgress = false
    private var exportButton: Button? = null
    private var preferredReportRoot: File? = null

    fun clearExportButton() {
        exportButton = null
    }

    fun viewLogButton(): Button {
        // 查看日志按钮：在保存按钮上方，点击直接展示日志（无需先保存）。
        // 低配置车机生成报告会卡顿，按钮显示 loading 状态避免"卡死"错觉。
        val viewLogButton = activity.button(activity.getString(R.string.view_log), false) {}
        viewLogButton.setOnClickListener {
            viewLogButton.isEnabled = false
            viewLogButton.text = activity.getString(R.string.loading_log)
            Thread({
                val report = runCatching { buildDiagnosticReport() }.getOrNull()
                activity.runOnUiThread {
                    viewLogButton.isEnabled = true
                    viewLogButton.text = activity.getString(R.string.view_log)
                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    if (report != null) {
                        showDiagnosticReport(report)
                    } else {
                        activity.toast(activity.getString(R.string.diagnostic_report_preview_unavailable))
                    }
                }
            }, "diplay-view-log").start()
        }
        return viewLogButton
    }

    fun saveReportButton(): Button {
        val title = if (exportInProgress) R.string.saving_report else R.string.save_diagnostic_report
        return activity.button(activity.getString(title), false) { exportDiagnostics() }.also {
            it.isEnabled = !exportInProgress
            exportButton = it
        }
    }

    private fun reportFileName() = "DiPlay-${SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date())}.txt"

    fun chooseReportDestination() {
        // Some head units omit or disable DocumentsUI. Launch itself can throw, before
        // the result callback and the background writer's exception handler ever run.
        if (exportInProgress) return
        if (!isRealSdkAtLeast(Build.VERSION_CODES.LOLLIPOP)) {
            // Use our own USB volume picker: KitKat DocumentsUI often hides vendor mounts.
            val choices = DiagnosticExportStore.availableUsbVolumes(activity.applicationContext)
            if (choices.isEmpty()) {
                activity.themedAlertDialogBuilder().setMessage(activity.getString(R.string.report_no_usb_drive))
                    .setPositiveButton(activity.getString(R.string.save_diagnostic_report)) { _, _ -> exportDiagnostics() }
                    .setNegativeButton(activity.getString(R.string.done), null).show()
            } else {
                val labels = arrayOf(activity.getString(R.string.report_auto_save_locations)) +
                    choices.map { activity.getString(R.string.report_usb_location, it.absolutePath) }
                activity.themedAlertDialogBuilder().setTitle(activity.getString(R.string.choose_save_location))
                    .setItems(labels) { _, selected ->
                        preferredReportRoot = choices.getOrNull(selected - 1)
                        exportDiagnostics()
                    }.setNegativeButton(activity.getString(R.string.done), null).show()
            }
            return
        }
        val launcher = activity.export ?: return exportDiagnostics()
        runCatching { launcher.launch(reportFileName()) }.onFailure { exportDiagnostics() }
    }

    fun buildDiagnosticReport(): String =
        DiPlayDiagnosticReport.build(activity.applicationContext, activity.version(), activity.setupError)

    private fun buildExportReport(): String = try {
        buildDiagnosticReport()
    } catch (buildError: Throwable) {
        // A vendor probe can fail even when storage works. Preserve the session log and
        // record which build failed without including an unsanitised exception message.
        Log.w("DiPlay", "full diagnostic report build failed; exporting core report", buildError)
        DiPlayDiagnosticReport.core(activity.filesDir, activity.version(), buildError)
    }

    fun exportDiagnostics(uri: Uri? = null) {
        if (exportInProgress) return
        exportInProgress = true
        exportButton?.apply { isEnabled = false; text = activity.getString(R.string.saving_report) }
        val appContext = activity.applicationContext
        val fileName = reportFileName()
        val requestedRoot = preferredReportRoot
        preferredReportRoot = null
        Thread({
            var builtReport: String? = null
            val result = runCatching {
                val report = buildExportReport()
                builtReport = report
                val savedReport = if (uri != null) {
                    DiagnosticExportStore.write(appContext.contentResolver, uri, report)
                    DiagnosticExportStore.SavedReport(uri)
                } else {
                    DiagnosticExportStore.saveWithoutPicker(appContext, fileName, report, requestedRoot)
                }
                savedReport to report
            }
            activity.runOnUiThread {
                exportInProgress = false
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                exportButton?.apply {
                    isEnabled = true
                    text = activity.getString(R.string.save_diagnostic_report)
                }
                result.fold(
                    onSuccess = { (saved, report) -> showSavedReport(saved, report, fileName, uri) },
                    onFailure = { error -> showSaveError(error, builtReport) },
                )
            }
        }, "diplay-export").start()
    }

    private fun showSavedReport(
        savedReport: DiagnosticExportStore.SavedReport,
        report: String,
        fileName: String,
        uri: Uri?,
    ) {
        activity.themedAlertDialogBuilder().setTitle(activity.getString(R.string.diagnostic_report_saved))
            .setMessage(when {
                savedReport.savedInApp -> activity.getString(R.string.diagnostic_report_saved_in_app)
                savedReport.savedPath != null -> activity.getString(R.string.diagnostic_report_saved_to_path, savedReport.savedPath) +
                    if (savedReport.copyPaths.isEmpty()) "\n" + activity.getString(R.string.report_usb_copy_unavailable) else "\n" + activity.getString(R.string.report_usb_copy_paths, savedReport.copyPaths.joinToString("\n"))
                uri == null -> "Downloads/DiPlay/$fileName"
                else -> activity.getString(R.string.your_report_was_saved_to_the_selected_location)
            })
            .setPositiveButton(activity.getString(R.string.view_diagnostic_report)) { _, _ -> showDiagnosticReport(report) }
            .setNegativeButton(activity.getString(R.string.done), null)
            .setNeutralButton(activity.getString(R.string.share)) { _, _ ->
                runCatching {
                    activity.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"; putExtra(Intent.EXTRA_STREAM, savedReport.uri)
                        clipData = android.content.ClipData.newRawUri(activity.getString(R.string.report_clip_label), savedReport.uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }, activity.getString(R.string.share_diagnostic_report)))
                }.onFailure { showDiagnosticReport(report) }
            }.show()
    }

    private fun showSaveError(error: Throwable, failedReport: String?) {
        activity.themedAlertDialogBuilder().setTitle(activity.getString(R.string.could_not_save_the_report))
            .setMessage(
                activity.getString(R.string.check_that_storage_is_available_or_choose_another_save_loc) +
                    "\n\n${error.javaClass.simpleName}: ${error.message ?: ""}",
            )
            .setPositiveButton(activity.getString(R.string.choose_location)) { _, _ -> chooseReportDestination() }
            .apply {
                if (failedReport != null) {
                    setNeutralButton(activity.getString(R.string.view_diagnostic_report)) { _, _ ->
                        showDiagnosticReport(failedReport)
                    }
                }
            }
            .setNegativeButton(activity.getString(R.string.close), null).show()
    }

    /**
     * Clipboard writes can throw inside the framework on API 17/19 head units whose
     * clipboard service is stubbed out (an NPE out of ClipboardManager.setPrimaryClip
     * was reported on a 4.4 unit), so a null check on the manager is not enough:
     * guard the call itself and let the caller fall back to a failure toast.
     */
    fun copyToClipboard(label: String, text: String): Boolean = runCatching {
        val clipboard = if (isRealSdkAtLeast(Build.VERSION_CODES.M)) {
            activity.getSystemService(android.content.ClipboardManager::class.java)
        } else {
            @Suppress("DEPRECATION")
            activity.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
        }
        clipboard?.setPrimaryClip(android.content.ClipData.newPlainText(label, text))
        clipboard != null
    }.getOrElse { error ->
        Log.w("DiPlay", "clipboard copy failed", error)
        false
    }

    /** IKT54J suggestion G: the hardware card — big monospace text the owner
     * can photograph for a group chat, plus a copy button for pasting it as
     * text. Deliberately identifier-free (see HardwareInfoReport). */
    fun showHardwareInfo() {
        val text = HardwareInfoReport.fullText(activity)
        val body = activity.column().apply { setPadding(activity.dp(24), activity.dp(12), activity.dp(24), activity.dp(12)) }
        body.addView(activity.label(activity.getString(R.string.settings_hardware_info_hint), 14, activity.MUTED))
        body.addView(activity.button(activity.getString(R.string.copy_all), false) {
            if (copyToClipboard(activity.getString(R.string.settings_hardware_info_title), text)) {
                activity.toast(activity.getString(R.string.diagnostic_report_copied))
            } else {
                activity.toast(activity.getString(R.string.clipboard_copy_failed))
            }
        })
        body.addView(activity.label(text, 15, activity.TEXT).apply {
            typeface = Typeface.MONOSPACE
            setPadding(0, activity.dp(10), 0, 0)
        })
        runCatching {
            activity.themedAlertDialogBuilder().setTitle(activity.getString(R.string.settings_hardware_info_title))
                .setView(ScrollView(activity).apply { addView(body) })
                .setPositiveButton(activity.getString(R.string.close), null).show()
        }.onFailure { error ->
            Log.w("DiPlay", "hardware info dialog failed", error)
            activity.toast(activity.getString(R.string.diagnostic_report_preview_unavailable))
        }
    }

    fun showDiagnosticReport(report: String) {
        val preview = DiPlayDiagnosticReport.preview(report)
        val body = activity.column().apply { setPadding(activity.dp(24), activity.dp(12), activity.dp(24), activity.dp(12)) }
        body.addView(activity.label(activity.getString(R.string.diagnostic_report_copy_hint), 14, activity.MUTED))
        body.addView(activity.button(activity.getString(R.string.copy_all), false) {
            // Long-press text selection (setTextIsSelectable) crashes on some API 17/19 head
            // units when the selection ActionMode starts, so copy via an explicit button
            // instead of relying on the selection machinery.
            if (copyToClipboard(activity.getString(R.string.view_diagnostic_report), report)) {
                activity.toast(activity.getString(R.string.diagnostic_report_copied))
            } else {
                activity.toast(activity.getString(R.string.clipboard_copy_failed))
            }
        })
        try {
            body.addView(activity.label(preview, 13, activity.TEXT).apply {
                typeface = Typeface.MONOSPACE
            })
        } catch (error: Throwable) {
            // Even the preview can blow the layout budget on very weak devices; fall back to
            // a short notice instead of a dead tap.
            Log.w("DiPlay", "report preview failed", error)
            body.addView(activity.label(activity.getString(R.string.diagnostic_report_preview_unavailable), 14, activity.MUTED))
        }
        runCatching {
            activity.themedAlertDialogBuilder().setTitle(activity.getString(R.string.view_diagnostic_report))
                .setView(ScrollView(activity).apply { addView(body) })
                .setPositiveButton(activity.getString(R.string.close), null).show()
        }.onFailure { error ->
            Log.w("DiPlay", "report dialog failed", error)
            activity.toast(activity.getString(R.string.diagnostic_report_preview_unavailable))
        }
    }
}
