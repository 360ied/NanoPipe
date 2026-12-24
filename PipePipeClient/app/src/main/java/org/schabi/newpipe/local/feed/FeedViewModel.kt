package org.schabi.newpipe.local.feed

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers
import io.reactivex.rxjava3.core.Flowable
import io.reactivex.rxjava3.core.Scheduler
import io.reactivex.rxjava3.core.Single
import io.reactivex.rxjava3.disposables.CompositeDisposable
import io.reactivex.rxjava3.disposables.Disposable
import io.reactivex.rxjava3.processors.PublishProcessor
import io.reactivex.rxjava3.schedulers.Schedulers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.schabi.newpipe.database.stream.StreamWithState
import org.schabi.newpipe.local.feed.FeedRepository.UpdateStatus
import org.schabi.newpipe.local.feed.FeedUiState.ChannelErrors
import org.schabi.newpipe.local.feed.FeedUiState.Failure
import org.schabi.newpipe.local.feed.FeedUiState.Screen
import org.schabi.newpipe.local.feed.FeedUiState.Subtitle
import org.schabi.newpipe.local.feed.service.FeedLoad
import org.schabi.newpipe.local.feed.service.FeedLoadService
import org.schabi.newpipe.local.feed.service.FeedLoadStatusStore
import org.schabi.newpipe.util.DEFAULT_THROTTLE_TIMEOUT
import java.time.OffsetDateTime
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Combines the stored streams, the running load and the search into a single [FeedUiState].
 *
 * All fields are confined to the thread of [mainScheduler], only database queries run elsewhere.
 */
class FeedViewModel(
    groupId: Long,
    private val repository: FeedRepository,
    loads: Flowable<FeedLoad>,
    private val savedState: SavedStateHandle,
    private val ioScheduler: Scheduler = Schedulers.io(),
    private val mainScheduler: Scheduler = AndroidSchedulers.mainThread()
) : ViewModel() {

    private val disposables = CompositeDisposable()
    private var refreshTimeout: Disposable? = null

    /** Requests are served one after the other, so older content never replaces newer one. */
    private val contentRequests = PublishProcessor.create<ContentRequest>()

    private var refresh: FeedRefreshState = FeedRefreshState.Idle

    /** null until the database answered for the first time */
    private var updateStatus: UpdateStatus? = null
    private var showPlayedItems = repository.showPlayedItems
    private var content: Content? = null
    private var rows: List<FeedRow> = emptyList()
    private var failure: Failure? = null
    private var channelErrors: ChannelErrors? = null

    /** The latest load that made progress. Outlives timeouts, as the load may go on after them. */
    private var trackedLoad: TrackedLoad? = null

    /** Streams uploaded after this are new. */
    private var newSince: OffsetDateTime? = null
    private var announceNewStreams = false

    /** The channel errors of the previous load, which are not worth repeating. */
    private var knownErrors: Set<String> = emptySet()
    private var lastId = 0

    private var query: String? = savedState[KEY_QUERY]
        set(value) {
            field = value
            savedState[KEY_QUERY] = value
        }

    private val mutableUiState = MutableStateFlow(
        FeedUiState(query = query, showPlayedItems = showPlayedItems)
    )
    val uiState: StateFlow<FeedUiState> = mutableUiState.asStateFlow()

    init {
        disposables.add(
            contentRequests.onBackpressureBuffer()
                .concatMapSingle(::loadContent)
                .observeOn(mainScheduler)
                .subscribe(::onContentLoaded)
        )
        disposables.add(
            repository.updateStatus()
                .subscribeOn(ioScheduler)
                .throttleLatest(DEFAULT_THROTTLE_TIMEOUT, TimeUnit.MILLISECONDS, ioScheduler)
                .observeOn(mainScheduler)
                .subscribe {
                    if (updateStatus == null) {
                        // This screen was opened during the load, so nothing older is known.
                        trackedLoad?.oldestUpdateBefore = it.oldestUpdate
                    }
                    updateStatus = it
                    requestContent()
                }
        )
        disposables.add(
            loads.filter { it.affects(groupId) }
                .observeOn(mainScheduler)
                .subscribe(::onLoadChanged)
        )
    }

    override fun onCleared() {
        disposables.dispose()
        refreshTimeout?.dispose()
    }

    // /////////////////////////////////////////////////////////////////////////
    // User actions
    // /////////////////////////////////////////////////////////////////////////

    /** To be called when the user asked [FeedLoadService] for a refresh. */
    fun onRefreshRequested() {
        val requested = refresh.onRequested()
        if (requested == refresh) {
            return
        }
        if (!refresh.isActive) {
            failure = null
            knownErrors = emptySet()
            announceNewStreams = false
        }
        moveTo(requested)
        publish()
    }

    /** @param text null to close the search */
    fun onQueryChanged(text: String?) {
        if (text != query) {
            query = text
            updateRows()
            publish()
        }
    }

    fun toggleShowPlayedItems() {
        showPlayedItems = !showPlayedItems
        repository.showPlayedItems = showPlayedItems
        requestContent()
        publish()
    }

    fun onNewStreamsAnnounced() {
        announceNewStreams = false
        publish()
    }

    fun onChannelErrorsHandled(id: Int) {
        if (channelErrors?.id == id) {
            channelErrors = null
            publish()
        }
    }

    // /////////////////////////////////////////////////////////////////////////
    // Refresh
    // /////////////////////////////////////////////////////////////////////////

    private fun onLoadChanged(load: FeedLoad) {
        if (load.isFinished) {
            // Settle only together with the new content: the old one might even be empty.
            refreshTimeout?.dispose()
            // The next load may start before that, so remember now what belongs to this one.
            requestContent(Outcome(load, newStreamsSince(load)))
            return
        }
        val tracked = trackedLoad?.takeIf { it.id == load.id }
            ?: TrackedLoad(load.id, updateStatus?.oldestUpdate).also { trackedLoad = it }
        if (load.stage is FeedLoad.Stage.FetchingChannels) {
            tracked.didWork = true
        }
        failure = null
        moveTo(refresh.onProgress(load.id, load.stage))
        publish()
    }

    /** @return null if the finished [load] has no new streams to offer */
    private fun newStreamsSince(load: FeedLoad): OffsetDateTime? {
        val cancelled = (load.stage as? FeedLoad.Stage.Succeeded)?.cancelled ?: true
        return trackedLoad?.takeIf { it.id == load.id && it.didWork && !cancelled }
            ?.oldestUpdateBefore
    }

    private fun settle(outcome: Outcome) {
        val load = outcome.load
        when (val stage = load.stage) {
            is FeedLoad.Stage.Succeeded -> {
                addChannelErrors(stage.errors)
                if (outcome.newSince != null) {
                    newSince = outcome.newSince
                    announceNewStreams = true
                }
                moveTo(refresh.onSucceeded(load.id))
            }
            is FeedLoad.Stage.Failed -> moveTo(refresh.onFailed(load.id, stage.error))
            else -> throw IllegalArgumentException("Load is not finished: $load")
        }
    }

    private fun moveTo(state: FeedRefreshState) {
        if (state is FeedRefreshState.Failed && state != refresh) {
            failure = Failure(++lastId, state.error)
        } else if (state is FeedRefreshState.Idle) {
            failure = null
        }
        refresh = state
        refreshTimeout?.dispose()
        refreshTimeout = state.timeoutMillis?.let {
            mainScheduler.scheduleDirect(::onTimeout, it, TimeUnit.MILLISECONDS)
        }
    }

    private fun onTimeout() {
        moveTo(refresh.onTimeout(TimeoutException("feed refresh timed out in state $refresh")))
        // What was stored until now has been held back, and nothing else might ask for it.
        requestContent()
        publish()
    }

    private fun addChannelErrors(errors: List<Throwable>) {
        val unknown = errors.filter { errorKey(it) !in knownErrors }
        knownErrors = errors.map(::errorKey).toSet()
        if (unknown.isNotEmpty()) {
            channelErrors = ChannelErrors(++lastId, channelErrors?.errors.orEmpty() + unknown)
        }
    }

    private class TrackedLoad(val id: Long, var oldestUpdateBefore: OffsetDateTime?) {
        /** Whether at least one outdated channel was fetched, i.e. there may be new streams. */
        var didWork = false
    }

    private class Outcome(val load: FeedLoad, val newSince: OffsetDateTime?)

    private fun errorKey(error: Throwable): String {
        val channel = (error as? FeedLoadService.RequestException)?.subscriptionId
        val cause = if (channel == null) error else error.cause
        return "$channel|${cause?.javaClass?.name}|${cause?.message}"
    }

    // /////////////////////////////////////////////////////////////////////////
    // Content
    // /////////////////////////////////////////////////////////////////////////

    /** @param outcome settled as soon as the content is there */
    private fun requestContent(outcome: Outcome? = null) {
        contentRequests.onNext(ContentRequest(showPlayedItems, outcome))
    }

    private fun loadContent(request: ContentRequest): Single<ContentResult> =
        repository.streams(request.includePlayed)
            .subscribeOn(ioScheduler)
            .map { ContentResult(request, Result.success(it)) }
            .onErrorReturn { ContentResult(request, Result.failure(it)) }

    private fun onContentLoaded(result: ContentResult) {
        val request = result.request
        request.outcome?.let(::settle)
        result.streams
            .onSuccess { streams ->
                val current = content
                // Don't move the rows around while the user looks at them during a refresh.
                val keepRows = refresh.isActive && request.outcome == null &&
                    current != null && current.streams.isNotEmpty() &&
                    current.includesPlayed == request.includePlayed
                if (!keepRows) {
                    content = Content(streams, request.includePlayed)
                }
                if (refresh !is FeedRefreshState.Failed) {
                    failure = null
                }
            }
            .onFailure { failure = Failure(++lastId, it) }
        updateRows()
        if (request.outcome != null && content?.streams.orEmpty().none(::isNew)) {
            announceNewStreams = false
        }
        publish()
    }

    private fun updateRows() {
        val text = query.orEmpty()
        rows = content?.streams.orEmpty()
            .filter {
                it.stream.title.contains(text, ignoreCase = true) ||
                    it.stream.uploader.contains(text, ignoreCase = true)
            }
            .map { FeedRow(it, isNew(it)) }
    }

    /** Streams without a date are live. */
    private fun isNew(item: StreamWithState): Boolean =
        newSince != null && item.stream.uploadDate?.isAfter(newSince) != false

    private class ContentRequest(val includePlayed: Boolean, val outcome: Outcome?)

    private class ContentResult(
        val request: ContentRequest,
        val streams: Result<List<StreamWithState>>
    )

    private class Content(val streams: List<StreamWithState>, val includesPlayed: Boolean)

    // /////////////////////////////////////////////////////////////////////////
    // Presentation
    // /////////////////////////////////////////////////////////////////////////

    private fun publish() {
        val hasStreams = !content?.streams.isNullOrEmpty()
        val screen = when {
            hasStreams -> Screen.LIST
            refresh.isActive -> Screen.LOADING
            failure != null -> Screen.ERROR
            content != null -> Screen.EMPTY
            else -> Screen.BLANK
        }
        mutableUiState.value = FeedUiState(
            screen = screen,
            streams = content?.streams,
            rows = rows,
            query = query,
            showPlayedItems = showPlayedItems,
            isRefreshing = refresh.isActive && (refresh.isVisible || !hasStreams),
            stage = (refresh as? FeedRefreshState.Loading)?.stage,
            subtitle = subtitle(hasStreams),
            oldestUpdate = if (refresh is FeedRefreshState.Loading) {
                trackedLoad?.oldestUpdateBefore
            } else {
                updateStatus?.oldestUpdate
            },
            failure = failure,
            channelErrors = channelErrors,
            announceNewStreams = announceNewStreams && rows.any { it.isNew }
        )
    }

    private fun subtitle(hasStreams: Boolean): Subtitle {
        val loading = refresh as? FeedRefreshState.Loading
        val notLoadedCount = updateStatus?.notLoadedCount ?: 0
        return when {
            loading != null && trackedLoad?.didWork == true ->
                Subtitle.Refreshing(loading.stage, notLoadedCount)
            failure != null -> Subtitle.Failed
            hasStreams && rows.isEmpty() -> Subtitle.NoMatches
            notLoadedCount > 0 -> Subtitle.NotLoaded(notLoadedCount)
            else -> Subtitle.None
        }
    }

    companion object {
        private const val KEY_QUERY = "query"

        fun factory(context: Context, groupId: Long): ViewModelProvider.Factory {
            val applicationContext = context.applicationContext
            return viewModelFactory {
                initializer {
                    FeedViewModel(
                        groupId,
                        DatabaseFeedRepository(applicationContext, groupId),
                        FeedLoadStatusStore.shared.loads(),
                        createSavedStateHandle()
                    )
                }
            }
        }
    }
}
