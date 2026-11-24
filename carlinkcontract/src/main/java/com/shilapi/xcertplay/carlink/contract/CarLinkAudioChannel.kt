package com.shilapi.xcertplay.carlink.contract

/**
 * Audio channels carried over ICCOA CarLink wireless projection.
 *
 * Media (music) and Navigation (TTS guidance) are separated so head-unit audio focus
 * can duck music during navigation prompts without muting OEM Bluetooth A2DP while idle.
 */
enum class CarLinkAudioChannel(val channelId: Int) {
    MEDIA(1),
    NAVIGATION(2),
    VOICE_CALL(3),
    SYSTEM(4),
    ;

    companion object {
        fun fromChannelId(id: Int): CarLinkAudioChannel? = entries.firstOrNull { it.channelId == id }
    }
}

/**
 * Snapshot of active CarLink audio channels and head-unit focus attenuation state.
 */
data class CarLinkAudioState(
    val activeChannels: Set<CarLinkAudioChannel> = emptySet(),
    val ducked: Boolean = false,
    val muted: Boolean = false,
    val focusHeld: Boolean = false,
) {
    val hasActiveAudio: Boolean
        get() = activeChannels.isNotEmpty()
}
