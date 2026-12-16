package com.shilapi.xcertplay

import java.io.File

/** Bounded process-crash history, separate from the regular session rotation. */
object PrivateCrashLog {
    private const val CURRENT = "crash-redacted.log"
    private const val PREVIOUS = "crash-redacted.previous.log"
    internal val reportNames = listOf(PREVIOUS, CURRENT)
    internal const val MAX_BYTES = 128 * 1024L

    @Synchronized
    fun record(files: File, timestamp: String, api: Int, threadId: Long, failure: Throwable) {
        val dir = File(files, "logs").apply { mkdirs() }
        val file = File(dir, CURRENT)
        val record = buildString {
            appendLine("FATAL EXCEPTION $timestamp api=$api threadId=$threadId")
            val seen = HashSet<Throwable>()
            var cause: Throwable? = failure
            while (cause != null && seen.size < 8 && seen.add(cause)) {
                val current = cause
                appendLine(current.javaClass.name)
                for (frame in runCatching { current.stackTrace }.getOrNull().orEmpty().take(48)) {
                    // Avoid caller-controlled file names and raw exception messages.
                    val line = "  at ${frame.className}.${frame.methodName}:${frame.lineNumber}"
                    DiagnosticRedactor.redact(line)?.let { appendLine(it) }
                    if (length > 24_000) break
                }
                if (length > 24_000) break
                cause = runCatching { current.cause }.getOrNull()
            }
        }.take(28_000).toByteArray(Charsets.UTF_8)
        if (file.length() + record.size > MAX_BYTES) {
            val previous = File(dir, PREVIOUS)
            if (!file.renameTo(previous)) file.writeBytes(byteArrayOf())
        }
        file.appendBytes(record)
    }
}
