package com.shilapi.xcertplay

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import com.shilapi.xcertplay.compat.isRealSdkAtLeast
import com.shilapi.xcertplay.host.R
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors

/**
 * Checks for signed GitHub Release updates without blocking the UI.
 * Download and OS installation always require user confirmation.
 */
internal class DiPlayUpdater(private val activity: DiPlayActivity) {
    init { DiPlayUpdateClient.configure(activity) }
    private val prefs = activity.getSharedPreferences("diplay_updates", Context.MODE_PRIVATE)
    private val worker = Executors.newSingleThreadExecutor { job ->
        Thread(job, "diplay-updater").apply { isDaemon = true }
    }
    @Volatile private var closed = false
    @Volatile private var busy = false
    @Volatile private var activeDownload: UpdateDownload? = null
    private var awaitingInstallPermission: File? = null
    private var publicInstallCopy: File? = null
    private var downloadDialog: DiPlayUpdateDialogs.ProgressHandle? = null

    /**
     * The release the last check found, kept until the driver asks to see it.
     *
     * The background check must not raise a dialog: it fires a few seconds after boot and would
     * cover whichever page the driver had just opened, forcing a Cancel tap before the unit could
     * be used. The settings page renders this as a row instead.
     */
    @Volatile private var availableRelease: DiPlayUpdateClient.Release? = null

    /** Called on the UI thread with the new tag, or null once the update is no longer offered. */
    @Volatile var onReleaseAvailable: ((String?) -> Unit)? = null

    fun autoEnabled(): Boolean = prefs.getBoolean("auto_check", true)
    fun setAutoEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("auto_check", enabled).apply()
    }

    fun checkAutomatically() {
        if (!autoEnabled() || closed) return
        val now = System.currentTimeMillis()
        if (now - prefs.getLong("last_success", 0L) in 0 until 24L * 60 * 60 * 1000) return
        // Network access may be absent when the car boots; retry on a later launch after an hour.
        if (now - prefs.getLong("last_attempt", 0L) in 0 until 60L * 60 * 1000) return
        prefs.edit().putLong("last_attempt", now).apply()
        check(manual = false)
    }

    fun check(manual: Boolean) {
        if (closed) return
        if (busy) {
            if (manual) toast(R.string.update_checking)
            return
        }
        busy = true
        if (manual) toast(R.string.update_checking)
        worker.execute {
            try {
                val installed = activity.packageManager.getPackageInfo(activity.packageName, 0).versionName
                    ?: throw IOException("Installed version unavailable")
                val release = DiPlayUpdateClient.latest(installed)
                if (!manual) prefs.edit().putLong("last_success", System.currentTimeMillis()).apply()
                onUi {
                    when {
                        release == null -> if (manual) toast(R.string.update_up_to_date)
                        UpdatePromptPolicy.opensDialog(manual) -> showRelease(release)
                        else -> publishRelease(release)
                    }
                }
            } catch (error: Exception) {
                android.util.Log.w("DiPlayUpdate", "Release check failed", error)
                if (manual) onUi { showFailure(error) }
            } finally {
                busy = false
            }
        }
    }

    /** Records the release and lets the settings page show a row; never opens a window. */
    private fun publishRelease(release: DiPlayUpdateClient.Release) {
        availableRelease = release
        onReleaseAvailable?.invoke(release.tag)
    }

    /** Tag of the release waiting to be shown, or null when there is nothing new. */
    fun availableTag(): String? = availableRelease?.tag

    /** Opens the waiting release. Does nothing when the list is already up to date. */
    fun openAvailable() {
        val release = availableRelease ?: return
        if (closed || busy) return
        showRelease(release)
    }

    private fun showRelease(release: DiPlayUpdateClient.Release) {
        availableRelease = release
        onReleaseAvailable?.invoke(release.tag)
        val notes = release.notes.ifBlank { activity.getString(R.string.update_no_notes) }
        DiPlayUpdateDialogs.available(
            activity, release.tag, notes, activity.getString(R.string.update_parked_notice),
            activity.getString(R.string.update_download),
            activity.getString(android.R.string.cancel),
        ) { download(release) }
    }

    private fun download(release: DiPlayUpdateClient.Release) {
        if (closed || busy) return
        if (CarPlayBackgroundSession.hasSession()) {
            showNotice(R.string.update_disconnect_first)
            return
        }
        val request = UpdateDownload()
        activeDownload = request
        busy = true
        publicInstallCopy = null
        // The driver is already downloading it; the settings row has nothing left to offer.
        availableRelease = null
        onReleaseAvailable?.invoke(null)
        downloadDialog = DiPlayUpdateDialogs.progress(activity) { request.cancel() }
        worker.execute {
            try {
                var lastUiTime = 0L
                var lastSampleTime = android.os.SystemClock.elapsedRealtime()
                var lastSampleBytes = 0L
                var downloadSpeed = 0L
                val file = DiPlayUpdateClient.downloadWithDetails(
                    release, File(activity.cacheDir, "diplay-updates"), request,
                ) { percent, bytes ->
                    request.checkOpen()
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (now - lastUiTime >= 180 || percent == 100) {
                        val duration = now - lastSampleTime
                        if (duration > 0) {
                            downloadSpeed = (bytes - lastSampleBytes).coerceAtLeast(0L) * 1000L / duration
                        }
                        lastSampleBytes = bytes
                        lastSampleTime = now
                        lastUiTime = now
                        onUi { downloadDialog?.update(percent, bytes, release.declaredSize, downloadSpeed) }
                    }
                }
                if (request.cancelled || closed) return@execute
                onUi { downloadDialog?.verifying(activity) }
                verifyPackage(file, release)
                request.checkOpen()
                onUi { downloadDialog?.preparing(activity) }
                // Legacy vendor installers may be unable to read FileProvider content://
                // URIs. Keep a second verified copy in Downloads for file:// or manual use.
                val sharedCopy = try {
                    DiPlayApkInstaller.createPublicCopy(activity, file) {
                        verifyPackage(it, release)
                    }
                } catch (error: Exception) {
                    // Public storage is optional. Do not reject a signed download on an OEM
                    // whose Downloads volume is missing or throws an unexpected exception.
                    android.util.Log.w("DiPlayUpdate", "Public APK copy unavailable", error)
                    null
                }
                if (request.cancelled || closed) return@execute
                onUi {
                    if (request.cancelled) return@onUi
                    publicInstallCopy = sharedCopy
                    downloadDialog?.dismiss()
                    downloadDialog = null
                    showInstallPrompt(file, release.tag)
                }
            } catch (error: Exception) {
                if (!request.cancelled) {
                    android.util.Log.w("DiPlayUpdate", "Update download or verification failed", error)
                    onUi { if (!request.cancelled) showFailure(error) }
                }
            } finally {
                onUi {
                    activeDownload = null
                    downloadDialog?.dismiss()
                    downloadDialog = null
                    busy = false
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun verifyPackage(apk: File, release: DiPlayUpdateClient.Release) {
        // GET_SIGNATURES remains supported on Android 4.4+ and works on old vendor APK parsers.
        val pm = activity.packageManager
        val installed = pm.getPackageInfo(activity.packageName, PackageManager.GET_SIGNATURES)
        val candidate = pm.getPackageArchiveInfo(apk.absolutePath, PackageManager.GET_SIGNATURES)
            ?: throw IOException("Downloaded file is not a readable APK")
        if (candidate.packageName != installed.packageName ||
            !DiPlayUpdateClient.newerVersion(release.tag, installed.versionName ?: "") ||
            candidate.versionName != release.tag.removePrefix("v") ||
            candidate.versionCode <= installed.versionCode
        ) throw IOException("APK package or version does not match the release")
        val installedCerts = installed.signatures?.map { it.toCharsString() }?.sorted()
        val candidateCerts = candidate.signatures?.map { it.toCharsString() }?.sorted()
        if (installedCerts.isNullOrEmpty() || candidateCerts != installedCerts) {
            throw IOException("APK signing certificate differs from the installed DiPlay app")
        }
    }

    private fun showInstallPrompt(file: File, version: String) {
        val copiedToDownloads = publicInstallCopy
        val message = buildString {
            append(activity.getString(R.string.update_install_notice))
            if (copiedToDownloads != null) {
                append("\n\n")
                append(activity.getString(R.string.update_manual_saved, copiedToDownloads.absolutePath))
            }
        }
        DiPlayUpdateDialogs.installReady(
            activity, version, message,
            activity.getString(R.string.update_install),
            activity.getString(android.R.string.cancel),
        ) { requestInstall(file) }
    }

    private fun requestInstall(file: File) {
        if (CarPlayBackgroundSession.hasSession()) {
            showNotice(R.string.update_disconnect_first)
            return
        }
        if (isRealSdkAtLeast(26) && !activity.packageManager.canRequestPackageInstalls()) {
            awaitingInstallPermission = file
            DiPlayUpdateDialogs.confirm(
                activity,
                activity.getString(R.string.update_permission_title),
                activity.getString(R.string.update_permission_message),
                activity.getString(R.string.update_open_settings),
                activity.getString(android.R.string.cancel),
            ) {
                try {
                    activity.startActivity(
                        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:${activity.packageName}")),
                    )
                } catch (error: Exception) {
                    showInstallerUnavailable(error)
                }
            }
            return
        }
        val result = DiPlayApkInstaller.launch(activity, file, publicInstallCopy)
        if (result.launched) {
            awaitingInstallPermission = null
        } else {
            showInstallerUnavailable(result.error)
        }
    }

    private fun showInstallerUnavailable(error: Exception?) {
        android.util.Log.w("DiPlayUpdate", "No system package installer accepted the verified APK", error)
        val copy = publicInstallCopy
        val message = if (copy?.isFile == true) {
            activity.getString(R.string.update_manual_install_help, copy.absolutePath)
        } else {
            activity.getString(R.string.update_manual_install_no_copy)
        }
        DiPlayUpdateDialogs.confirm(
            activity,
            activity.getString(R.string.update_install_unavailable),
            message,
            activity.getString(android.R.string.ok),
        ) {}
    }

    private fun showNotice(message: Int) {
        DiPlayUpdateDialogs.confirm(
            activity,
            activity.getString(R.string.update_failed),
            activity.getString(message),
            activity.getString(android.R.string.ok),
        ) {}
    }

    fun onResume() {
        // A release found in the background stays a row on the settings page. Resuming the
        // activity — which happens on every boot, every return from CarPlay — must not raise a
        // dialog over whatever the driver was doing.
        val file = awaitingInstallPermission ?: return
        if (isRealSdkAtLeast(26) && activity.packageManager.canRequestPackageInstalls()) {
            awaitingInstallPermission = null
            DiPlayUpdateDialogs.installReady(
                activity, "", activity.getString(R.string.update_install_notice),
                activity.getString(R.string.update_install),
                activity.getString(android.R.string.cancel),
            ) { requestInstall(file) }
        }
    }

    fun close() {
        closed = true
        activeDownload?.cancel()
        awaitingInstallPermission = null
        availableRelease = null
        onReleaseAvailable = null
        downloadDialog?.dismiss()
        downloadDialog = null
        worker.shutdownNow()
    }

    private fun showFailure(error: Exception) {
        val isTimeout = generateSequence<Throwable>(error) { it.cause }.any {
            it is java.net.SocketTimeoutException || it is java.net.ConnectException ||
                it.message?.contains("timeout", ignoreCase = true) == true
        }
        val message = when {
            DiPlayUpdateClient.isObsoleteSslv3Failure(error) ->
                activity.getString(R.string.update_tls_unavailable)
            isTimeout ->
                activity.getString(R.string.update_network_timeout, "https://github.com/chery-coder/DiPlay-Legacy-Android/releases")
            else -> error.message ?: error.javaClass.simpleName
        }
        DiPlayUpdateDialogs.confirm(
            activity,
            activity.getString(R.string.update_failed),
            message,
            activity.getString(android.R.string.ok),
        ) {}
    }

    private fun onUi(action: () -> Unit) {
        activity.runOnUiThread {
            if (!closed && !activity.isFinishing && !activity.isDestroyed) action()
        }
    }

    private fun toast(message: Int) {
        Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
    }
}

/**
 * Decides whether a release that was just found may take over the screen.
 *
 * Only an explicit "check now" may open a dialog. The automatic check fires a few seconds after
 * the head unit boots, usually while the driver is still on the settings page it covers; a modal
 * there blocks every other control until Cancel is tapped, which is exactly the wrong thing to do
 * to a car that is starting up. A background result is offered as a row instead.
 *
 * Split out from [DiPlayUpdater] so the rule is testable without a live GitHub call.
 */
internal object UpdatePromptPolicy {
    fun opensDialog(manual: Boolean): Boolean = manual
}
