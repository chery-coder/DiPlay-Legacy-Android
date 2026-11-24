/*
 * Copyright (C) 2026 DiPlay Contributors
 *
 * This file is part of DiPlay's ICCOA CarLink receiver module (:carlinkreceiver),
 * licensed under the GNU Affero General Public License v3.0 (AGPL-3.0).
 */
package com.shilapi.xcertplay.carlink.receiver

import com.shilapi.xcertplay.carlink.contract.CarLinkAudioChannel
import com.shilapi.xcertplay.carlink.contract.CarLinkAudioState

/**
 * Coordinates ICCOA CarLink audio channels (Media / Navigation / Voice / System) with
 * **lazy audio focus** semantics.
 *
 * On BYD DiLink and many Android head units, grabbing `AUDIOFOCUS_GAIN` upfront while no audio
 * stream is active mutes or suspends the car's OEM Bluetooth A2DP sink. This controller only
 * requests system audio focus when at least one CarLink audio channel becomes active, and
 * abandons focus cleanly once all channels stop or the session disconnects.
 */
class CarLinkAudioController(
    private val requestSystemFocus: () -> Boolean = { true },
    private val abandonSystemFocus: () -> Unit = {},
    private val onDuckApplied: (Boolean) -> Unit = {},
    private val onMuteApplied: (Boolean) -> Unit = {},
) {
    private val lock = Any()
    private val activeChannels = LinkedHashSet<CarLinkAudioChannel>()
    private var ducked: Boolean = false
    private var muted: Boolean = false
    private var focusHeld: Boolean = false

    fun snapshot(): CarLinkAudioState = synchronized(lock) {
        CarLinkAudioState(
            activeChannels = activeChannels.toSet(),
            ducked = ducked,
            muted = muted,
            focusHeld = focusHeld,
        )
    }

    /**
     * Updates whether [channel] is currently streaming audio.
     * Requests focus lazily on the 0 -> 1 transition and abandons focus on the 1 -> 0 transition.
     */
    fun onChannelStateChanged(channel: CarLinkAudioChannel, active: Boolean): CarLinkAudioState {
        val shouldRequest: Boolean
        val shouldAbandon: Boolean
        synchronized(lock) {
            val wasActive = activeChannels.isNotEmpty()
            if (active) {
                activeChannels.add(channel)
            } else {
                activeChannels.remove(channel)
            }
            val nowActive = activeChannels.isNotEmpty()
            shouldRequest = !wasActive && nowActive && !focusHeld
            shouldAbandon = wasActive && !nowActive && focusHeld
        }

        if (shouldRequest) {
            val granted = runCatching { requestSystemFocus() }.getOrDefault(false)
            synchronized(lock) {
                focusHeld = granted
            }
        } else if (shouldAbandon) {
            runCatching { abandonSystemFocus() }
            synchronized(lock) {
                focusHeld = false
                ducked = false
                muted = false
            }
            onDuckApplied(false)
            onMuteApplied(false)
        }
        return snapshot()
    }

    fun setDucking(duck: Boolean) {
        val changed = synchronized(lock) {
            if (ducked == duck) return
            ducked = duck
            true
        }
        if (changed) onDuckApplied(duck)
    }

    fun setMuted(mute: Boolean) {
        val changed = synchronized(lock) {
            if (muted == mute) return
            muted = mute
            true
        }
        if (changed) onMuteApplied(mute)
    }

    fun reset() {
        val hadFocus = synchronized(lock) {
            val held = focusHeld
            activeChannels.clear()
            ducked = false
            muted = false
            focusHeld = false
            held
        }
        if (hadFocus) {
            runCatching { abandonSystemFocus() }
        }
        onDuckApplied(false)
        onMuteApplied(false)
    }
}
