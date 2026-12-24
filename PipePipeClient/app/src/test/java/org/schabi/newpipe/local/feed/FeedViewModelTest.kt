package org.schabi.newpipe.local.feed

import androidx.lifecycle.SavedStateHandle
import io.reactivex.rxjava3.core.Single
import io.reactivex.rxjava3.processors.BehaviorProcessor
import io.reactivex.rxjava3.schedulers.TestScheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.schabi.newpipe.database.stream.StreamWithState
import org.schabi.newpipe.database.stream.model.StreamEntity
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.local.feed.FeedRepository.UpdateStatus
import org.schabi.newpipe.local.feed.FeedUiState.Screen
import org.schabi.newpipe.local.feed.FeedUiState.Subtitle
import org.schabi.newpipe.local.feed.service.FeedLoad.Stage
import org.schabi.newpipe.local.feed.service.FeedLoadService.RequestException
import org.schabi.newpipe.local.feed.service.FeedLoadStatusStore
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit

class FeedViewModelTest {
    private val lastUpdate = OffsetDateTime.of(2026, 1, 1, 12, 0, 0, 0, ZoneOffset.UTC)
    private val old = stream(1, "Old video", "Alice", lastUpdate.minusDays(1))
    private val new = stream(2, "New video", "Bob", lastUpdate.plusHours(1))

    private val scheduler = TestScheduler()
    private val repository = FakeRepository()
    private val store = FeedLoadStatusStore()
    private val savedState = SavedStateHandle()

    private fun viewModel(groupId: Long = 5) = FeedViewModel(
        groupId, repository, store.loads(), savedState, scheduler, scheduler
    ).also { settle() }

    /** Longer than the throttling, shorter than all timeouts. */
    private fun settle() = scheduler.advanceTimeBy(200, TimeUnit.MILLISECONDS)

    private val FeedViewModel.state get() = uiState.value
    private val FeedViewModel.titles get() = state.rows.map { it.stream.stream.title }

    @Test
    fun showsStoredStreams() {
        val viewModel = FeedViewModel(
            5, repository, store.loads(), savedState, scheduler, scheduler
        )
        assertEquals(Screen.BLANK, viewModel.state.screen)
        settle()
        assertEquals(Screen.LIST, viewModel.state.screen)
        assertEquals(listOf("Old video"), viewModel.titles)
        assertEquals(lastUpdate, viewModel.state.oldestUpdate)
        assertFalse(viewModel.state.isRefreshing)
    }

    @Test
    fun firstLoadShowsProgressAndNeverFlashesEmptyScreen() {
        repository.streams = emptyList()
        val viewModel = viewModel()
        assertEquals(Screen.EMPTY, viewModel.state.screen)

        viewModel.onRefreshRequested()
        val load = store.begin(5)
        load.fetchingChannels(1, 2)
        settle()
        assertEquals(Screen.LOADING, viewModel.state.screen)
        assertEquals(Stage.FetchingChannels(1, 2), viewModel.state.stage)

        repository.streams = listOf(new)
        load.succeeded(emptyList(), false)
        scheduler.triggerActions()
        assertEquals(Screen.LIST, viewModel.state.screen)
    }

    @Test
    fun refreshKeepsRowsUntilItIsDoneAndThenMarksNewOnes() {
        val viewModel = viewModel()
        val rows = viewModel.state.streams
        viewModel.onRefreshRequested()
        assertTrue(viewModel.state.isRefreshing)

        val load = store.begin(5)
        load.fetchingChannels(1, 2)
        repository.streams = listOf(new, old)
        repository.status.onNext(UpdateStatus(3, lastUpdate.plusDays(1)))
        settle()
        assertSame(rows, viewModel.state.streams)
        assertEquals(lastUpdate, viewModel.state.oldestUpdate)
        assertEquals(
            Subtitle.Refreshing(Stage.FetchingChannels(1, 2), 3), viewModel.state.subtitle
        )

        load.cleaningUp()
        load.succeeded(emptyList(), false)
        settle()
        assertFalse(viewModel.state.isRefreshing)
        assertEquals(listOf(true, false), viewModel.state.rows.map { it.isNew })
        assertTrue(viewModel.state.announceNewStreams)
        assertEquals(Subtitle.NotLoaded(3), viewModel.state.subtitle)

        viewModel.onNewStreamsAnnounced()
        assertFalse(viewModel.state.announceNewStreams)
    }

    @Test
    fun highlightSurvivesSilentUpdatesAndPlayedToggle() {
        val viewModel = viewModel()
        repository.streams = listOf(new, old)
        store.begin(5).apply { fetchingChannels(1, 1) }.succeeded(emptyList(), false)
        settle()
        viewModel.toggleShowPlayedItems()
        repository.status.onNext(UpdateStatus(0, lastUpdate.plusDays(1)))
        settle()
        assertEquals(listOf(true, false), viewModel.state.rows.map { it.isNew })
        assertFalse(repository.showPlayedItems)
        assertEquals(false, repository.lastIncludePlayed)
    }

    @Test
    fun cancelledLoadIsNotCelebrated() {
        val viewModel = viewModel()
        repository.streams = listOf(new, old)
        store.begin(5).apply { fetchingChannels(1, 2) }.succeeded(emptyList(), true)
        settle()
        assertEquals(2, viewModel.state.rows.size)
        assertFalse(viewModel.state.announceNewStreams)
        assertTrue(viewModel.state.rows.none { it.isNew })
    }

    @Test
    fun loadOfUnrelatedGroupIsIgnored() {
        val viewModel = viewModel()
        store.begin(6).fetchingChannels(0, 2)
        settle()
        assertFalse(viewModel.state.isRefreshing)
    }

    @Test
    fun loadWithoutOutdatedChannelsGoesUnnoticedUnlessRequested() {
        val viewModel = viewModel()
        store.begin(5).cleaningUp()
        settle()
        assertFalse(viewModel.state.isRefreshing)
        viewModel.onRefreshRequested()
        assertTrue(viewModel.state.isRefreshing)
        assertEquals(Subtitle.None, viewModel.state.subtitle)
    }

    @Test
    fun missingServiceTimesOutAfterTenSeconds() {
        val viewModel = viewModel()
        viewModel.onRefreshRequested()
        scheduler.advanceTimeBy(9_900, TimeUnit.MILLISECONDS)
        assertTrue(viewModel.state.isRefreshing)
        scheduler.advanceTimeBy(100, TimeUnit.MILLISECONDS)
        assertFalse(viewModel.state.isRefreshing)
        assertEquals(Subtitle.Failed, viewModel.state.subtitle)
        assertEquals(Screen.LIST, viewModel.state.screen)

        viewModel.onRefreshRequested()
        assertNull(viewModel.state.failure)
        assertTrue(viewModel.state.isRefreshing)
    }

    @Test
    fun everyProgressRestartsTheTimeoutAndLateNewsRevokeIt() {
        val viewModel = viewModel()
        val load = store.begin(5)
        load.fetchingChannels(0, 2)
        scheduler.advanceTimeBy(59, TimeUnit.SECONDS)
        load.fetchingChannels(1, 2)
        scheduler.advanceTimeBy(59, TimeUnit.SECONDS)
        assertTrue(viewModel.state.isRefreshing)
        scheduler.advanceTimeBy(1, TimeUnit.SECONDS)
        assertEquals(Subtitle.Failed, viewModel.state.subtitle)

        load.fetchingChannels(2, 2)
        settle()
        assertTrue(viewModel.state.isRefreshing)
        assertNull(viewModel.state.failure)
        load.succeeded(emptyList(), false)
        scheduler.advanceTimeBy(2, TimeUnit.MINUTES)
        assertNull(viewModel.state.failure)
    }

    @Test
    fun timeoutShowsWhatWasStoredUntilThen() {
        val viewModel = viewModel()
        store.begin(5).fetchingChannels(1, 2)
        repository.streams = listOf(new, old)
        repository.status.onNext(UpdateStatus(0, lastUpdate.plusDays(1)))
        settle()
        assertEquals(listOf("Old video"), viewModel.titles)

        scheduler.advanceTimeBy(60, TimeUnit.SECONDS)
        assertEquals(Subtitle.Failed, viewModel.state.subtitle)
        assertEquals(listOf("New video", "Old video"), viewModel.titles)
    }

    @Test
    fun failureShowsPanelOnlyWithoutContent() {
        val viewModel = viewModel()
        store.begin(5).failed(RuntimeException("first"))
        settle()
        assertEquals(Screen.LIST, viewModel.state.screen)
        val first = viewModel.state.failure!!

        repository.streams = emptyList()
        store.begin(5).failed(RuntimeException("second"))
        settle()
        assertEquals(Screen.ERROR, viewModel.state.screen)
        assertNotEquals(first.id, viewModel.state.failure!!.id)
    }

    @Test
    fun loadAfterFailureOnlyMarksWhatIsNewSinceThen() {
        val viewModel = viewModel()
        store.begin(5).apply { fetchingChannels(1, 2) }.failed(RuntimeException())
        settle()
        // the channels are updated in the background, which finds a new stream
        val background = lastUpdate.plusHours(2)
        repository.streams = listOf(new, old)
        repository.status.onNext(UpdateStatus(0, background))
        settle()

        val load = store.begin(5)
        load.fetchingChannels(0, 2)
        settle()
        assertEquals(background, viewModel.state.oldestUpdate)
        load.succeeded(emptyList(), false)
        settle()
        assertTrue(viewModel.state.rows.none { it.isNew })
        assertFalse(viewModel.state.announceNewStreams)
    }

    @Test
    fun screenOpenedDuringLoadMarksNewStreams() {
        val load = store.begin(5)
        load.fetchingChannels(1, 2)
        repository.status = BehaviorProcessor.create()
        val viewModel = viewModel()
        assertNull(viewModel.state.oldestUpdate)

        repository.status.onNext(UpdateStatus(0, lastUpdate))
        settle()
        assertEquals(lastUpdate, viewModel.state.oldestUpdate)

        repository.streams = listOf(new, old)
        repository.status.onNext(UpdateStatus(0, lastUpdate.plusDays(1)))
        load.succeeded(emptyList(), false)
        settle()
        assertEquals(listOf(true, false), viewModel.state.rows.map { it.isNew })
        assertTrue(viewModel.state.announceNewStreams)
    }

    @Test
    fun nextLoadDoesNotTakeNewStreamsFromFinishedOne() {
        val viewModel = viewModel()
        repository.streams = listOf(new, old)
        store.begin(5).apply { fetchingChannels(1, 1) }.succeeded(emptyList(), false)
        // starts while the content of the first one is still being loaded
        val next = store.begin(5)
        next.cleaningUp()
        settle()
        assertEquals(listOf(true, false), viewModel.state.rows.map { it.isNew })
        next.succeeded(emptyList(), false)
        settle()
        assertEquals(listOf(true, false), viewModel.state.rows.map { it.isNew })
        assertTrue(viewModel.state.announceNewStreams)
        assertFalse(viewModel.state.isRefreshing)
    }

    @Test
    fun retryAfterTimeoutKeepsNewStreamsOfTheSameLoad() {
        val viewModel = viewModel()
        val load = store.begin(5)
        load.fetchingChannels(1, 2)
        repository.streams = listOf(new, old)
        repository.status.onNext(UpdateStatus(1, lastUpdate.plusDays(1)))
        scheduler.advanceTimeBy(61, TimeUnit.SECONDS)
        assertEquals(Subtitle.Failed, viewModel.state.subtitle)

        viewModel.onRefreshRequested()
        load.cleaningUp()
        load.succeeded(emptyList(), false)
        settle()
        assertEquals(listOf(true, false), viewModel.state.rows.map { it.isNew })
        assertTrue(viewModel.state.announceNewStreams)
    }

    @Test
    fun brokenDatabaseKeepsRowsAndRecovers() {
        val viewModel = viewModel()
        repository.error = IllegalStateException("database")
        repository.status.onNext(UpdateStatus(0, lastUpdate))
        settle()
        assertEquals(listOf("Old video"), viewModel.titles)
        assertSame(repository.error, viewModel.state.failure!!.error)

        repository.error = null
        repository.status.onNext(UpdateStatus(0, lastUpdate))
        settle()
        assertNull(viewModel.state.failure)
    }

    @Test
    fun searchFiltersAndReportsNoMatches() {
        repository.streams = listOf(new, old)
        val viewModel = viewModel()
        viewModel.onQueryChanged("bOB")
        assertEquals(listOf("New video"), viewModel.titles)
        assertEquals(Subtitle.None, viewModel.state.subtitle)

        viewModel.onQueryChanged("nothing")
        assertEquals(Screen.LIST, viewModel.state.screen)
        assertEquals(Subtitle.NoMatches, viewModel.state.subtitle)

        viewModel.onQueryChanged(null)
        assertEquals(2, viewModel.titles.size)
        assertEquals(Subtitle.None, viewModel.state.subtitle)
    }

    @Test
    fun searchIsRestoredAfterRecreation() {
        repository.streams = listOf(new, old)
        viewModel().onQueryChanged("alice")
        val recreated = viewModel()
        assertEquals("alice", recreated.state.query)
        assertEquals(listOf("Old video"), recreated.titles)
    }

    @Test
    fun channelErrorsAreReportedOncePerRequest() {
        val viewModel = viewModel()
        fun fail(vararg ids: Long) {
            val errors = ids.map { RequestException(it, "url", RuntimeException("gone")) }
            store.begin(5).succeeded(errors, false)
            settle()
        }
        fail(1, 2)
        val reported = viewModel.state.channelErrors!!
        assertEquals(2, reported.errors.size)
        viewModel.onChannelErrorsHandled(reported.id)
        assertNull(viewModel.state.channelErrors)

        fail(1, 2)
        assertNull(viewModel.state.channelErrors)
        fail(1, 2, 3)
        assertEquals(1, viewModel.state.channelErrors!!.errors.size)
        viewModel.onChannelErrorsHandled(viewModel.state.channelErrors!!.id)

        viewModel.onRefreshRequested()
        fail(1)
        assertEquals(1, viewModel.state.channelErrors!!.errors.size)
    }

    @Test
    fun clearedViewModelStopsListening() {
        val viewModel = viewModel()
        androidx.lifecycle.ViewModelStore().apply { put("key", viewModel) }.clear()
        store.begin(5).fetchingChannels(0, 1)
        settle()
        assertFalse(viewModel.state.isRefreshing)
        assertFalse(repository.status.hasSubscribers())
    }

    private inner class FakeRepository : FeedRepository {
        var streams = listOf(old)
        var error: Throwable? = null
        var lastIncludePlayed: Boolean? = null
        var status = BehaviorProcessor.createDefault(UpdateStatus(0, lastUpdate))

        override var showPlayedItems = true

        override fun streams(includePlayed: Boolean): Single<List<StreamWithState>> =
            Single.fromCallable {
                lastIncludePlayed = includePlayed
                error?.let { throw it }
                streams
            }

        override fun updateStatus() = status
    }

    private fun stream(uid: Long, title: String, uploader: String, date: OffsetDateTime?) =
        StreamWithState(
            StreamEntity(
                uid = uid,
                serviceId = 0,
                url = "https://example.org/$uid",
                title = title,
                streamType = StreamType.VIDEO_STREAM,
                duration = 60,
                uploader = uploader,
                uploadDate = date
            ),
            null
        )
}
