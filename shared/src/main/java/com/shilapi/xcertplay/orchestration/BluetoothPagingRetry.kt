package com.shilapi.xcertplay.orchestration

/**
 * Pacing between Bluetooth bootstrap attempts after a failed HCI page.
 *
 * A page timeout (status=0x04) is followed inside UsbBtBluetoothAdapter by a
 * 2.56 s page-scan cooldown, the longest R2 scan interval. Stacking the
 * generic retry delays on top of that doubled the wait after the iPhone woke
 * while doing nothing to improve paging. Other failures keep the existing
 * pacing.
 */
internal object BluetoothPagingRetry {
    private const val PAGE_TIMEOUT_MARKER = "status=0x4"
    private const val BUSY_MARKER = "busy"

    fun isPageTimeout(errorMessage: String?): Boolean =
        errorMessage?.contains(PAGE_TIMEOUT_MARKER, ignoreCase = true) == true

    fun initialDelayMillis(errorMessage: String?): Long = when {
        isPageTimeout(errorMessage) -> 0L
        errorMessage?.contains(BUSY_MARKER, ignoreCase = true) == true -> 3_000L
        else -> 1_500L
    }

    fun lateDelayMillis(errorMessage: String?): Long = when {
        isPageTimeout(errorMessage) -> 0L
        errorMessage?.contains(BUSY_MARKER, ignoreCase = true) == true -> 5_000L
        else -> 3_500L
    }
}
