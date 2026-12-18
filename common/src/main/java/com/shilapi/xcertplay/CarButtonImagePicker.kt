package com.shilapi.xcertplay

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.result.contract.ActivityResultContracts
import com.shilapi.xcertplay.compat.isRealSdkAtLeast

/**
 * Prefer file locations; older head units may only provide a content picker. Head units without a
 * system document picker may still have an app that answers every intent, so there the content
 * picker goes first.
 */
internal fun launchCarButtonImagePicker(
    openDocument: (() -> Unit)?,
    getContent: () -> Unit,
    documentPickerIsSystem: Boolean = true,
): Result<Unit> {
    if (openDocument == null) return runCatching(getContent)
    val (first, second) = if (documentPickerIsSystem) openDocument to getContent else getContent to openDocument
    return runCatching {
        try {
            first()
        } catch (_: ActivityNotFoundException) {
            second()
        }
    }
}

/** Before KitKat only the content picker exists. Later prefer system document handlers. */
internal fun Context.documentPickerIsSystem(): Boolean {
    if (!isRealSdkAtLeast(Build.VERSION_CODES.KITKAT)) return false
    val handlers = packageManager.queryIntentActivities(
        ActivityResultContracts.OpenDocument().createIntent(this, arrayOf("image/*")),
        PackageManager.MATCH_DEFAULT_ONLY,
    )
    return handlers.isEmpty() ||
        handlers.any { it.activityInfo.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM != 0 }
}
