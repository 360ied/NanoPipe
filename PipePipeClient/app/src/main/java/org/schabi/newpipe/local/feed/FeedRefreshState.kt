package org.schabi.newpipe.local.feed

import org.schabi.newpipe.local.feed.service.FeedLoad

/**
 * Where the refresh of a feed screen stands. This is a plain state machine: it knows nothing about
 * threads, views or the database, [FeedViewModel] feeds it and acts on [timeoutMillis].
 */
sealed interface FeedRefreshState {
    /** A refresh is supposed to be going on. */
    val isActive: Boolean get() = false

    /** Whether existing content should be presented as being refreshed. */
    val isVisible: Boolean get() = false

    /** Whether at least one outdated channel was fetched, i.e. there may be new streams. */
    val didWork: Boolean get() = false

    /** How long this state may last without any news before [onTimeout] has to be called. */
    val timeoutMillis: Long? get() = null

    data object Idle : FeedRefreshState

    /** The user asked for a refresh, but the service did not react yet. */
    data object Requested : FeedRefreshState {
        override val isActive get() = true
        override val isVisible get() = true
        override val timeoutMillis get() = REQUEST_TIMEOUT_MILLIS
    }

    data class Loading(
        val loadId: Long,
        val stage: FeedLoad.Stage,
        override val isVisible: Boolean,
        override val didWork: Boolean
    ) : FeedRefreshState {
        override val isActive get() = true
        override val timeoutMillis get() = PROGRESS_TIMEOUT_MILLIS
    }

    /**
     * Lasts until the next refresh, or until news about the presumably dead load arrive.
     *
     * @property loadId null if the service did not even start a load
     */
    data class Failed(
        val error: Throwable,
        val loadId: Long? = null,
        override val didWork: Boolean = false
    ) : FeedRefreshState

    /** Asking while a load is running doesn't start another one, but the user wants to see it. */
    fun onRequested(): FeedRefreshState = when (this) {
        is Requested -> this
        is Loading -> copy(isVisible = true)
        is Idle, is Failed -> Requested
    }

    fun onProgress(loadId: Long, stage: FeedLoad.Stage): FeedRefreshState {
        val works = stage is FeedLoad.Stage.FetchingChannels
        val continuesPrevious = !isAboutOtherLoad(loadId)
        return Loading(
            loadId,
            stage,
            // A load started elsewhere that finds nothing to do goes unnoticed. After a failure
            // it has to be visible, as it takes the failure back.
            isVisible = works || this is Requested || this is Failed ||
                (continuesPrevious && isVisible),
            didWork = works || (continuesPrevious && didWork)
        )
    }

    fun onSucceeded(loadId: Long): FeedRefreshState =
        if (this is Loading && isAboutOtherLoad(loadId)) this else Idle

    fun onFailed(loadId: Long, error: Throwable): FeedRefreshState =
        if (this is Loading && isAboutOtherLoad(loadId)) this else Failed(error, loadId)

    fun onTimeout(error: Throwable): FeedRefreshState =
        if (isActive) Failed(error, (this as? Loading)?.loadId, didWork) else this

    /** Whether progress of [loadId] is the first sign of a refresh, not part of the current one. */
    fun isStartedBy(loadId: Long): Boolean =
        this is Idle || (this is Failed && isAboutOtherLoad(loadId))

    private fun isAboutOtherLoad(loadId: Long): Boolean = when (this) {
        is Loading -> this.loadId != loadId
        is Failed -> this.loadId != loadId
        is Idle, is Requested -> false
    }

    companion object {
        const val REQUEST_TIMEOUT_MILLIS = 10_000L
        const val PROGRESS_TIMEOUT_MILLIS = 60_000L
    }
}
