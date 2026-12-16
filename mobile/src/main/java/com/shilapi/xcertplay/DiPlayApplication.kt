package com.shilapi.xcertplay

import android.content.Context
import android.os.Build
import com.andrerinas.openheadunit.App
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * DiPlay's process, with the merged DiAuto receiver underneath.
 *
 * [com.andrerinas.openheadunit.App] is DiAuto's dependency-injection root (`App.provide`). DiPlay
 * takes it over as the base class so the merged receiver keeps its single root, and tells it the
 * driver's Android-mode switch here, before `super.onCreate()` runs: while the switch is off the
 * receiver's own initialisation is skipped and CarPlay behaviour is unchanged.
 */
class DiPlayApplication : App() {

    override fun onCreate() {
        setupCrashHandler()
        androidModeEnabled = isAndroidModeEnabled(this)
        super.onCreate()
        // Session log output switch (issue #186): loaded once per process; toggling the
        // setting in Settings takes effect after restarting the app.
        try {
            LoggingGate.init(this)
        } catch (ignored: Throwable) {
        }
        try {
            FloatingDotOverlay.restoreIfEnabled(this)
        } catch (ignored: Throwable) {
        }
    }

    private fun setupCrashHandler() {
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                recordCrash(this, thread, throwable)
            } catch (ignored: Throwable) {
            } finally {
                defaultHandler?.uncaughtException(thread, throwable)
            }
        }
    }

    companion object {
        fun recordCrash(context: Context, thread: Thread, throwable: Throwable) {
            val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
            // Keep exception messages and thread names out of storage. They can contain
            // pairing data, URLs and user-defined device names on legacy head units.
            PrivateCrashLog.record(context.filesDir, timestamp, Build.VERSION.SDK_INT, thread.id, throwable)
        }
    }
}
