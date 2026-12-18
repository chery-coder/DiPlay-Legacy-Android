package com.shilapi.xcertplay

import android.os.Build
import android.view.KeyEvent
import android.view.KeyboardShortcutGroup
import android.view.Menu
import android.view.Window
import com.shilapi.xcertplay.compat.isRealSdkAtLeast

/** Handle wheel presses before focused views and leave unclaimed keys in the normal dispatch chain. */
internal fun Window.interceptKeys(handler: (KeyEvent) -> Boolean) {
    val downstream = callback ?: return
    if (downstream !is WindowKeyInterceptor) callback = WindowKeyInterceptor(downstream, handler)
}

private class WindowKeyInterceptor(
    private val downstream: Window.Callback,
    private val handler: (KeyEvent) -> Boolean,
) : Window.Callback by downstream {
    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        handler(event) || downstream.dispatchKeyEvent(event)

    // Java default methods on Window.Callback need explicit forwarding with Kotlin delegation.
    override fun onProvideKeyboardShortcuts(data: MutableList<KeyboardShortcutGroup>, menu: Menu?, deviceId: Int) {
        if (isRealSdkAtLeast(Build.VERSION_CODES.N)) downstream.onProvideKeyboardShortcuts(data, menu, deviceId)
    }

    override fun onPointerCaptureChanged(hasCapture: Boolean) {
        if (isRealSdkAtLeast(Build.VERSION_CODES.O)) downstream.onPointerCaptureChanged(hasCapture)
    }
}
