package com.example.subtitleplayer

import android.content.Context
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink

/**
 * Adds a transparent PCM observer to Media3's audio path.
 * SpeechMeter copies the samples unchanged; it only records speech activity for subtitle alignment.
 */
@UnstableApi
class SpeechMeterRenderersFactory(
    context: Context,
    private val speechMeter: SpeechMeter
) : DefaultRenderersFactory(context) {

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioOutputPlaybackParams: Boolean
    ): AudioSink {
        return DefaultAudioSink.Builder(context)
            .setEnableFloatOutput(false)
            .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams)
            .setAudioProcessors(arrayOf<AudioProcessor>(speechMeter))
            .build()
    }
}
