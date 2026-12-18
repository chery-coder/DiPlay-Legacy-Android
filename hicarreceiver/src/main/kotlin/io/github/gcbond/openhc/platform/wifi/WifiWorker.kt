package io.github.gcbond.openhc.platform.wifi

import android.os.Build
import android.os.HandlerThread
import io.github.gcbond.openhc.platform.hiCarSdkAtLeast

/** Called by the worker after cancelling its timers and finishing network cleanup. */
internal fun HandlerThread.quitWifiWorker() {
    if (hiCarSdkAtLeast(Build.VERSION_CODES.JELLY_BEAN_MR2)) {
        quitSafely()
    } else {
        quit()
    }
}
