package com.shilapi.xcertplay

import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.HttpsURLConnection

/** One transfer, including its checksum, redirects and any mirror retries. */
internal class UpdateDownload {
    private val active = AtomicReference<HttpsURLConnection?>()
    @Volatile var cancelled = false
        private set

    fun checkOpen() {
        if (cancelled) throw CancellationException("Download cancelled")
    }

    fun watch(connection: HttpsURLConnection) {
        active.set(connection)
        if (cancelled) {
            release(connection)
            runCatching { connection.disconnect() }
            checkOpen()
        }
    }

    fun release(connection: HttpsURLConnection) {
        active.compareAndSet(connection, null)
    }

    fun cancel() {
        cancelled = true
        val current = active.getAndSet(null) ?: return
        // OEM implementations can block inside disconnect(), never do it on the UI thread.
        Thread({ runCatching { current.disconnect() } }, "diplay-update-cancel").apply {
            isDaemon = true
            start()
        }
    }
}
