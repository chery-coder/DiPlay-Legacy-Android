package io.github.gcbond.openhc.platform

import android.os.Build
import androidx.annotation.ChecksSdkIntAtLeast

// Some Android 4.x head units advertise a newer SDK than the framework actually installed.
// Keep this module independent of :shared and never raise the reported API level.
internal fun hiCarSdkInt(): Int = effectiveHiCarSdk(Build.VERSION.SDK_INT, Build.VERSION.RELEASE)

internal fun effectiveHiCarSdk(reported: Int, release: String?): Int = when {
    release == null -> reported
    release.startsWith("4.1") -> minOf(reported, Build.VERSION_CODES.JELLY_BEAN)
    release.startsWith("4.2") -> minOf(reported, Build.VERSION_CODES.JELLY_BEAN_MR1)
    release.startsWith("4.3") -> minOf(reported, Build.VERSION_CODES.JELLY_BEAN_MR2)
    release.startsWith("4.4") -> minOf(reported, Build.VERSION_CODES.KITKAT)
    else -> reported
}

@ChecksSdkIntAtLeast(parameter = 0)
internal fun hiCarSdkAtLeast(api: Int): Boolean = hiCarSdkInt() >= api
