// SPDX-License-Identifier: AGPL-3.0-only
// UI copy and visual language adapted from DiAuto. See docs/THIRD_PARTY_NOTICES.md.
package com.shilapi.xcertplay

import com.shilapi.xcertplay.airplay.RoutePreference
import android.widget.*
import com.shilapi.xcertplay.host.R

internal fun DiPlayActivity.addAudioSections(content: LinearLayout) {
    filteredSection(content, SettingsSection.AUDIO_ROUTING,
        getString(R.string.audio_routing), R.drawable.ic_dp_audio) { card ->
        mediaChannelControl(card)
        navigationChannelControl(card)
        // Issues #253/#263 & IL0HDR: live 4-channel PCM volume sliders with +/- quick steps.
        val pushLiveVolumes = {
            com.shilapi.xcertplay.media.AndroidMediaSink.updateActiveStreamVolumes(
                mediaPercent = AirPlayPersistence.loadMediaVolumePercent(this),
                navigationPercent = AirPlayPersistence.loadNavigationVolumePercent(this),
                callPercent = AirPlayPersistence.loadCallVolumePercent(this),
                siriPercent = AirPlayPersistence.loadSiriVolumePercent(this),
            )
        }
        streamVolumeSliderRow(card, getString(R.string.settings_media_volume), AirPlayPersistence.loadMediaVolumePercent(this)) {
            AirPlayPersistence.saveMediaVolumePercent(this, it)
            pushLiveVolumes()
        }
        streamVolumeSliderRow(card, getString(R.string.settings_navigation_volume), AirPlayPersistence.loadNavigationVolumePercent(this)) {
            AirPlayPersistence.saveNavigationVolumePercent(this, it)
            pushLiveVolumes()
        }
        streamVolumeSliderRow(card, getString(R.string.settings_call_volume), AirPlayPersistence.loadCallVolumePercent(this)) {
            AirPlayPersistence.saveCallVolumePercent(this, it)
            pushLiveVolumes()
        }
        streamVolumeSliderRow(card, getString(R.string.settings_siri_volume), AirPlayPersistence.loadSiriVolumePercent(this)) {
            AirPlayPersistence.saveSiriVolumePercent(this, it)
            pushLiveVolumes()
        }
        card.addView(label(getString(R.string.settings_stream_volume_description), 14, MUTED).apply {
            setPadding(0, dp(8), 0, dp(6))
        })
        // IL2357: customizable music ducking ratio during navigation/announcement prompts (0..100%).
        streamVolumeSliderRow(
            card,
            getString(R.string.settings_duck_volume),
            AirPlayPersistence.loadDuckVolumePercent(this),
            minPercent = AirPlayPersistence.DUCK_VOLUME_MIN_PERCENT,
            maxPercent = AirPlayPersistence.DUCK_VOLUME_MAX_PERCENT,
            step = AirPlayPersistence.DUCK_VOLUME_STEP_PERCENT,
        ) {
            AirPlayPersistence.saveDuckVolumePercent(this, it)
            com.shilapi.xcertplay.media.AndroidMediaSink.updateActiveDuckVolume(it)
        }
        card.addView(label(getString(R.string.settings_duck_volume_description), 14, MUTED).apply {
            setPadding(0, dp(8), 0, dp(6))
        })
        val bufferPresets = com.shilapi.xcertplay.media.MediaAudioBuffer.presets
        choice(
            card,
            getString(R.string.music_buffer),
            listOf(
                getString(R.string.settings_music_buffer_100_ms),
                getString(R.string.s_300_ms_default),
                getString(R.string.s_500_ms),
                getString(R.string.s_1000_ms_most_stable),
            ),
            bufferPresets.indexOf(AirPlayPersistence.loadMediaBufferMillis(this)).coerceAtLeast(0),
        ) {
            AirPlayPersistence.saveMediaBufferMillis(this, bufferPresets[it])
            markReconnectNeeded()
        }
        val sampleRates = AirPlayPersistence.AUDIO_SAMPLE_RATES
        choice(
            card,
            getString(R.string.settings_audio_sample_rate),
            listOf(
                getString(R.string.settings_audio_sample_rate_48000),
                getString(R.string.settings_audio_sample_rate_44100),
            ),
            sampleRates.indexOf(AirPlayPersistence.loadAudioSampleRate(this)).coerceAtLeast(0),
            reconnects = false,
        ) { index ->
            AirPlayPersistence.saveAudioSampleRate(this, sampleRates[index])
            markReconnectNeeded()
        }
        card.addView(label(getString(R.string.settings_audio_sample_rate_description), 14, MUTED).apply {
            setPadding(0, dp(4), 0, dp(8))
        })
        // IKTCRS §4: audio route source preference
        val audioRouteOptions = listOf(
            getString(R.string.settings_route_source_auto),
            getString(R.string.settings_route_source_wired_only),
            getString(R.string.settings_route_source_wireless_only),
        )
        choice(
            card,
            getString(R.string.settings_audio_route_source),
            audioRouteOptions,
            AirPlayPersistence.loadAudioRoutePreference(this).ordinal,
        ) { selectedIndex ->
            AirPlayPersistence.saveAudioRoutePreference(this, RoutePreference.fromOrdinal(selectedIndex))
            markReconnectNeeded()
        }
        card.addView(label(getString(R.string.settings_audio_route_source_description), 14, MUTED).apply {
            setPadding(0, dp(4), 0, dp(8))
        })
    }
}
