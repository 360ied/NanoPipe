package org.schabi.newpipe.player.resolver

import android.content.Context
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.VideoStream
import org.schabi.newpipe.util.AudioStreamSelector
import org.schabi.newpipe.util.VideoStreamSelector

/** Quality selection policy for the video player, based on the user's preferences. */
class PlayerQualityResolver(private val context: Context) : QualityResolver {

    override fun getDefaultResolutionIndex(sortedVideos: List<VideoStream>): Int =
        VideoStreamSelector.getDefaultResolutionIndex(context, sortedVideos)

    override fun getOverrideResolutionIndex(
        sortedVideos: List<VideoStream>,
        selectedResolution: String,
        selectedCodec: String?,
    ): Int = VideoStreamSelector.getResolutionAndCodecIndex(selectedResolution, selectedCodec, sortedVideos)

    override fun getCurrentAudioQualityIndex(audioStreams: List<AudioStream>): Int =
        AudioStreamSelector.getDefaultAudioFormat(context, audioStreams)
}
