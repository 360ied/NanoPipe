package org.schabi.newpipe.local.feed.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.schabi.newpipe.database.feed.model.FeedGroupEntity.Companion.GROUP_ALL_ID
import org.schabi.newpipe.local.feed.service.FeedLoad.Stage

class FeedLoadStatusStoreTest {
    private val store = FeedLoadStatusStore()

    @Test
    fun newSubscriberSeesRunningLoad() {
        store.begin(5).fetchingChannels(1, 2)
        store.loads().map { it.stage }.test().assertValues(Stage.FetchingChannels(1, 2))
    }

    @Test
    fun newSubscriberDoesNotSeeOldOutcome() {
        store.begin(5).succeeded(listOf(RuntimeException()), false)
        val loads = store.loads().test()
        loads.assertEmpty()

        store.begin(5).succeeded(emptyList(), false)
        loads.assertValueCount(1)
    }

    @Test
    fun onlyFirstOutcomeCounts() {
        val loads = store.loads().map { it.stage }.test()
        val load = store.begin(5)
        load.succeeded(emptyList(), cancelled = false)
        load.failed(RuntimeException())
        load.cleaningUp()
        loads.assertValues(Stage.Succeeded(emptyList(), false))
    }

    @Test
    fun loadsHaveDistinctIds() {
        val loads = store.loads().map { it.id }.test()
        store.begin(5).cleaningUp()
        store.begin(5).cleaningUp()
        assertEquals(2, loads.values().toSet().size)
    }

    @Test
    fun allOverlapsWithEveryGroup() {
        assertTrue(FeedLoad(1, 5, Stage.CleaningUp).affects(5))
        assertTrue(FeedLoad(1, 5, Stage.CleaningUp).affects(GROUP_ALL_ID))
        assertTrue(FeedLoad(1, GROUP_ALL_ID, Stage.CleaningUp).affects(5))
        assertFalse(FeedLoad(1, 5, Stage.CleaningUp).affects(6))
    }
}
