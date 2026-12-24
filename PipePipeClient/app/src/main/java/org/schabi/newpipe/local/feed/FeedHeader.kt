package org.schabi.newpipe.local.feed

import android.animation.ObjectAnimator
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.core.view.isVisible
import org.schabi.newpipe.R
import org.schabi.newpipe.databinding.FragmentFeedBinding
import org.schabi.newpipe.local.feed.FeedUiState.Subtitle
import org.schabi.newpipe.local.feed.service.FeedLoad
import org.schabi.newpipe.util.Localization
import java.time.OffsetDateTime

/** Draws the area above the list, which tells how old the feed is and how the refresh is going. */
class FeedHeader(private val binding: FragmentFeedBinding) {
    private val context = binding.root.context
    private val iconSpin = ObjectAnimator.ofFloat(binding.refreshIcon, View.ROTATION, 0f, 360f)
        .apply {
            duration = 1000
            interpolator = LinearInterpolator()
            repeatCount = ObjectAnimator.INFINITE
        }

    fun render(state: FeedUiState) {
        renderOldestUpdate(state.oldestUpdate)

        val text = subtitleText(state.subtitle)
        binding.refreshSubtitleText.isVisible = text != null
        binding.refreshSubtitleText.text = text

        // Refreshing after a failure is announced as a single action of the whole header.
        val failed = state.subtitle == Subtitle.Failed
        binding.refreshRootView.contentDescription = if (failed) text else null
        binding.refreshIcon.contentDescription = if (failed) text else null
        binding.refreshIcon.isFocusable = !failed

        if (state.isRefreshing) {
            if (!iconSpin.isStarted) iconSpin.start()
        } else {
            stop()
        }
    }

    /** Has to be called from time to time, as the text is relative to now. */
    fun renderOldestUpdate(oldestUpdate: OffsetDateTime?) {
        binding.refreshText.text = context.getString(
            R.string.feed_oldest_subscription_update,
            oldestUpdate?.let { Localization.relativeTime(it) } ?: "—"
        )
    }

    fun stop() {
        iconSpin.cancel()
        binding.refreshIcon.rotation = 0f
    }

    private fun subtitleText(subtitle: Subtitle): String? = when (subtitle) {
        Subtitle.None -> null
        Subtitle.Failed -> context.getString(R.string.feed_refresh_failed_tap_to_retry)
        Subtitle.NoMatches -> context.getString(R.string.feed_no_filter_results)
        is Subtitle.NotLoaded -> notLoadedText(subtitle.channelCount)
        is Subtitle.Refreshing -> {
            val progress = when (val stage = subtitle.stage) {
                is FeedLoad.Stage.FetchingChannels ->
                    context.getString(R.string.feed_refreshing_progress, stage.done, stage.total)
                else -> context.getString(R.string.feed_processing_message)
            }
            if (subtitle.notLoadedCount > 0) {
                context.getString(
                    R.string.feed_refreshing_with_not_loaded,
                    progress,
                    notLoadedText(subtitle.notLoadedCount)
                )
            } else {
                progress
            }
        }
    }

    private fun notLoadedText(count: Long) =
        context.getString(R.string.feed_subscription_not_loaded_count, count)
}
