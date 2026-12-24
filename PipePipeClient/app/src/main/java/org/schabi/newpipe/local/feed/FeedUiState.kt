package org.schabi.newpipe.local.feed

import org.schabi.newpipe.database.stream.StreamWithState
import org.schabi.newpipe.local.feed.service.FeedLoad
import java.time.OffsetDateTime

/** Everything [FeedFragment] needs to draw the feed. */
data class FeedUiState(
    val screen: Screen = Screen.BLANK,
    /** All streams of the feed, null until they are known. */
    val streams: List<StreamWithState>? = null,
    /** The part of [streams] to show, i.e. the matches of [query]. */
    val rows: List<FeedRow> = emptyList(),
    /** The text of the opened search field, null while the search is closed. */
    val query: String? = null,
    val showPlayedItems: Boolean = true,
    val isRefreshing: Boolean = false,
    /** Set while channels are being fetched or cleaned up after. */
    val stage: FeedLoad.Stage? = null,
    val subtitle: Subtitle = Subtitle.None,
    val oldestUpdate: OffsetDateTime? = null,
    val failure: Failure? = null,
    /** Errors of single channels which the user has not seen yet. */
    val channelErrors: ChannelErrors? = null,
    /** The user should be told that [rows] contains new streams. */
    val announceNewStreams: Boolean = false
) {
    enum class Screen {
        /** Nothing is known yet. */
        BLANK,

        /** There is nothing to show until the running refresh is done. */
        LOADING,

        /** There are streams, even though the search might hide all of them. */
        LIST,
        EMPTY,

        /** There is nothing to show because of [failure]. */
        ERROR
    }

    /** The second line of the header. */
    sealed interface Subtitle {
        data object None : Subtitle
        data class NotLoaded(val channelCount: Long) : Subtitle
        data class Refreshing(val stage: FeedLoad.Stage, val notLoadedCount: Long) : Subtitle
        data object Failed : Subtitle
        data object NoMatches : Subtitle
    }

    /** @property id tells apart two failures with the same error */
    data class Failure(val id: Int, val error: Throwable)

    data class ChannelErrors(val id: Int, val errors: List<Throwable>)
}

/** @property isNew whether the stream was found by the last refresh that found something */
data class FeedRow(val stream: StreamWithState, val isNew: Boolean)
