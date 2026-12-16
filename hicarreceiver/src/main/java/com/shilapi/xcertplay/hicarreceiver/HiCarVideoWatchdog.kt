/*
 * Copyright (C) 2026 DiPlay Contributors
 *
 * This file is part of DiPlay's :hicarreceiver module (OpenHC Huawei HiCar integration).
 * Licensed under the GNU General Public License v3.0 (GPL-3.0).
 * References GGBondLab/OpenHC (https://github.com/GGBondLab/OpenHC) and
 * LinkeZhang/OpenHC (https://github.com/LinkeZhang/OpenHC).
 */
package com.shilapi.xcertplay.hicarreceiver

/**
 * Video frame watchdog and decoder stall recovery helper for Huawei HiCar projection.
 *
 * Monitors frame arrival cadence while projecting; if no video frame arrives within
 * [stallTimeoutMs], requests an IDR keyframe / decoder reset while enforcing [recoveryCooldownMs]
 * to avoid flooding the phone encoder.
 */
class HiCarVideoWatchdog(
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val stallTimeoutMs: Long = DEFAULT_STALL_TIMEOUT_MS,
    private val recoveryCooldownMs: Long = DEFAULT_RECOVERY_COOLDOWN_MS,
) {
    data class VideoHealthSnapshot(
        val projecting: Boolean,
        val firstFrameReceived: Boolean,
        val renderedFrames: Long,
        val droppedFrames: Long,
        val stallRecoveries: Int,
        val receivedFrames: Long = 0L,
    )

    private val lock = Any()
    private var projecting = false
    private var firstFrameReceived = false
    private var receivedFrames = 0L
    private var renderedFrames = 0L
    private var droppedFrames = 0L
    private var stallRecoveries = 0
    private var lastFrameMs = 0L
    private var lastRecoveryMs = 0L

    fun onProjectionStarted() {
        val now = clockMs()
        synchronized(lock) {
            projecting = true
            firstFrameReceived = receivedFrames > 0
            lastFrameMs = now
            lastRecoveryMs = 0L
        }
    }

    fun onFrameReceived() {
        val now = clockMs()
        synchronized(lock) {
            firstFrameReceived = true
            receivedFrames++
            lastFrameMs = now
        }
    }

    /** Called only when MediaCodec has successfully released a frame to the output surface. */
    fun onFrameRendered() {
        synchronized(lock) {
            renderedFrames++
        }
    }

    fun onFrameDropped() {
        synchronized(lock) {
            droppedFrames++
        }
    }

    /**
     * Checks whether the video pipeline has stalled. When stalled and outside cooldown,
     * invokes [onRequestRecovery] and returns true.
     */
    fun checkStall(onRequestRecovery: () -> Unit): Boolean {
        val now = clockMs()
        val shouldRecover = synchronized(lock) {
            if (!projecting) return false
            val stalled = (now - lastFrameMs) >= stallTimeoutMs
            val cooledDown = lastRecoveryMs == 0L || (now - lastRecoveryMs) >= recoveryCooldownMs
            if (stalled && cooledDown) {
                lastRecoveryMs = now
                stallRecoveries++
                true
            } else {
                false
            }
        }
        if (shouldRecover) {
            onRequestRecovery()
        }
        return shouldRecover
    }

    fun snapshot(): VideoHealthSnapshot = synchronized(lock) {
        VideoHealthSnapshot(
            projecting = projecting,
            firstFrameReceived = firstFrameReceived,
            receivedFrames = receivedFrames,
            renderedFrames = renderedFrames,
            droppedFrames = droppedFrames,
            stallRecoveries = stallRecoveries,
        )
    }

    fun reset() {
        synchronized(lock) {
            projecting = false
            firstFrameReceived = false
            receivedFrames = 0L
            renderedFrames = 0L
            droppedFrames = 0L
            stallRecoveries = 0
            lastFrameMs = 0L
            lastRecoveryMs = 0L
        }
    }

    companion object {
        const val DEFAULT_STALL_TIMEOUT_MS = 4_000L
        const val DEFAULT_RECOVERY_COOLDOWN_MS = 3_000L
    }
}
