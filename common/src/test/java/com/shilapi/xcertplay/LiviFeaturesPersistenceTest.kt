package com.shilapi.xcertplay

import android.content.Context
import com.shilapi.xcertplay.airplay.AirPlayInsets
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class LiviFeaturesPersistenceTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Test
    fun streamVolumesSanitizeAndPersistAcrossAllFourChannels() {
        AirPlayPersistence.saveMediaVolumePercent(context, 73)
        AirPlayPersistence.saveNavigationVolumePercent(context, 155)
        AirPlayPersistence.saveCallVolumePercent(context, -10)
        AirPlayPersistence.saveSiriVolumePercent(context, 125)

        assertEquals(75, AirPlayPersistence.loadMediaVolumePercent(context))
        assertEquals(150, AirPlayPersistence.loadNavigationVolumePercent(context))
        assertEquals(0, AirPlayPersistence.loadCallVolumePercent(context))
        assertEquals(125, AirPlayPersistence.loadSiriVolumePercent(context))
    }

    @Test
    fun audioSampleRateDefaultsTo48kAndSanitizesUnknownValues() {
        assertEquals(48_000, AirPlayPersistence.loadAudioSampleRate(context))
        AirPlayPersistence.saveAudioSampleRate(context, 44_100)
        assertEquals(44_100, AirPlayPersistence.loadAudioSampleRate(context))
        AirPlayPersistence.saveAudioSampleRate(context, 96_000)
        assertEquals(48_000, AirPlayPersistence.loadAudioSampleRate(context))
    }

    @Test
    fun customSafeAreaInsetsSanitizeEvenStepAndBounds() {
        assertEquals(AirPlayInsets(), AirPlayPersistence.loadCustomSafeAreaInsets(context))
        AirPlayPersistence.saveCustomSafeAreaInsets(
            context,
            AirPlayInsets(top = 15, bottom = 500, left = -4, right = 64),
        )
        assertEquals(
            AirPlayInsets(top = 14, bottom = 400, left = 0, right = 64),
            AirPlayPersistence.loadCustomSafeAreaInsets(context),
        )
    }
}
