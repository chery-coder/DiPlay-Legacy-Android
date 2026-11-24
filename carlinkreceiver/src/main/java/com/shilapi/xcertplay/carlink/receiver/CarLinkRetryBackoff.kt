/*
 * Copyright (C) 2026 DiPlay Contributors
 *
 * This file is part of DiPlay's ICCOA CarLink receiver module (:carlinkreceiver),
 * licensed under the GNU Affero General Public License v3.0 (AGPL-3.0).
 * Informed by guo-zhc/MiAuto (AGPL-3.0) exponential backoff for wireless link errors.
 */
package com.shilapi.xcertplay.carlink.receiver

/**
 * Exponential backoff controller for consecutive ICCOA wireless link failures.
 *
 * Covers transient Wi-Fi P2P / handshake collision error codes (`10003`, `10006`, `10008`):
 *  - Attempt 1: 1,200 ms
 *  - Attempt 2: 2,400 ms
 *  - Attempt 3: 4,800 ms
 *  - Attempt 4+: capped at 8,000 ms
 *
 * Prevents colliding with the phone's Wi-Fi P2P Group teardown window during rapid retries.
 */
class CarLinkRetryBackoff(
    private val baseDelayMs: Long = BASE_DELAY_MS,
    private val maxDelayMs: Long = MAX_DELAY_MS,
    private val retryableErrorCodes: Set<Int> = DEFAULT_RETRYABLE_ERROR_CODES,
) {
    private var consecutiveFailures: Int = 0

    @Synchronized
    fun isRetryable(errorCode: Int): Boolean = errorCode in retryableErrorCodes

    @Synchronized
    fun attemptCount(): Int = consecutiveFailures

    /**
     * Records a failure for [errorCode] and returns the next backoff delay in milliseconds,
     * or `null` if [errorCode] is not eligible for automatic backoff retry.
     */
    @Synchronized
    fun recordFailure(errorCode: Int): Long? {
        if (!isRetryable(errorCode)) return null
        val shift = consecutiveFailures.coerceAtMost(10)
        val rawDelay = baseDelayMs shl shift
        consecutiveFailures += 1
        return rawDelay.coerceAtMost(maxDelayMs)
    }

    /**
     * Resets the backoff counter once a handshake succeeds or the user manually restarts pairing.
     */
    @Synchronized
    fun reset() {
        consecutiveFailures = 0
    }

    companion object {
        const val ERROR_P2P_BUSY = 10003
        const val ERROR_HANDSHAKE_TIMEOUT = 10006
        const val ERROR_CHANNEL_RESET = 10008

        const val BASE_DELAY_MS = 1_200L
        const val MAX_DELAY_MS = 8_000L

        val DEFAULT_RETRYABLE_ERROR_CODES: Set<Int> = setOf(
            ERROR_P2P_BUSY,
            ERROR_HANDSHAKE_TIMEOUT,
            ERROR_CHANNEL_RESET,
        )
    }
}
