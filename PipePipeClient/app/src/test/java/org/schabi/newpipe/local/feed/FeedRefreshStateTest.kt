package org.schabi.newpipe.local.feed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.schabi.newpipe.local.feed.FeedRefreshState.Failed
import org.schabi.newpipe.local.feed.FeedRefreshState.Idle
import org.schabi.newpipe.local.feed.FeedRefreshState.Requested
import org.schabi.newpipe.local.feed.service.FeedLoad.Stage

class FeedRefreshStateTest {
    private val fetching = Stage.FetchingChannels(1, 3)
    private val error = RuntimeException("broken")

    @Test
    fun requestWaitsForTheServiceAndThenForProgress() {
        val requested = Idle.onRequested()
        assertTrue(requested.isActive && requested.isVisible)
        assertEquals(10_000L, requested.timeoutMillis)
        assertEquals(60_000L, requested.onProgress(1, fetching).timeoutMillis)
        assertNull(Idle.timeoutMillis)
        assertNull(Failed(error).timeoutMillis)
    }

    @Test
    fun loadStartedElsewhereIsOnlyVisibleOnceItWorks() {
        val idleLoad = Idle.onProgress(1, Stage.CleaningUp)
        assertTrue(idleLoad.isActive)
        assertFalse(idleLoad.isVisible)
        assertFalse(idleLoad.didWork)

        val working = idleLoad.onProgress(1, fetching)
        assertTrue(working.isVisible && working.didWork)
    }

    @Test
    fun requestRevealsUnnoticedLoad() {
        assertTrue(Idle.onProgress(1, Stage.CleaningUp).onRequested().isVisible)
    }

    @Test
    fun cleaningUpRemembersWhatHappenedBefore() {
        val cleaning = Idle.onProgress(1, fetching).onProgress(1, Stage.CleaningUp)
        assertTrue(cleaning.isVisible && cleaning.didWork)

        val otherLoad = cleaning.onProgress(2, Stage.CleaningUp)
        assertFalse(otherLoad.isVisible || otherLoad.didWork)
    }

    @Test
    fun repeatedRequestChangesNothing() {
        assertSame(Requested, Requested.onRequested())
        val loading = Requested.onProgress(1, fetching)
        assertEquals(loading, loading.onRequested())
    }

    @Test
    fun outcomeOfAnotherLoadIsIgnored() {
        val loading = Requested.onProgress(2, fetching)
        assertSame(loading, loading.onSucceeded(1))
        assertSame(loading, loading.onFailed(1, error))
        assertEquals(Idle, loading.onSucceeded(2))
        assertEquals(Failed(error, 2), loading.onFailed(2, error))
    }

    @Test
    fun timeoutIsTakenBackByLateProgress() {
        val failed = Requested.onProgress(1, fetching).onTimeout(error)
        assertEquals(Failed(error, 1, didWork = true), failed)
        assertFalse(failed.isActive)
        assertTrue(failed.onProgress(1, Stage.CleaningUp).isVisible)
        assertEquals(Idle, failed.onSucceeded(1))
        assertEquals(Requested, failed.onRequested())
    }

    @Test
    fun failedLoadIsNotContinuedByAnotherOne() {
        val failed = Requested.onProgress(1, fetching).onFailed(1, error)
        assertFalse(failed.isStartedBy(1))
        assertTrue(failed.isStartedBy(2))
        assertFalse(failed.onProgress(2, Stage.CleaningUp).didWork)
        assertEquals(Idle, failed.onSucceeded(2))
    }

    @Test
    fun timeoutWithoutRefreshIsIgnored() {
        assertSame(Idle, Idle.onTimeout(error))
    }
}
