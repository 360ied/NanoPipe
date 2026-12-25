package org.schabi.newpipe.local.feed.service

import org.junit.Assert.assertEquals
import org.junit.Test
import org.schabi.newpipe.local.feed.service.FeedLoad.Stage

class FeedLoadStatusStoreTest {
    private val store = FeedLoadStatusStore()

    @Test
    fun newSubscriberSeesRunningLoad() {
        store.begin().fetchingChannels(1, 2)
        store.loads().map { it.stage }.test().assertValues(Stage.FetchingChannels(1, 2))
    }

    @Test
    fun newSubscriberDoesNotSeeOldOutcome() {
        store.begin().succeeded(listOf(RuntimeException()), false)
        val loads = store.loads().test()
        loads.assertEmpty()

        store.begin().succeeded(emptyList(), false)
        loads.assertValueCount(1)
    }

    @Test
    fun onlyFirstOutcomeCounts() {
        val loads = store.loads().map { it.stage }.test()
        val load = store.begin()
        load.succeeded(emptyList(), cancelled = false)
        load.failed(RuntimeException())
        load.cleaningUp()
        loads.assertValues(Stage.Succeeded(emptyList(), false))
    }

    @Test
    fun loadsHaveDistinctIds() {
        val loads = store.loads().map { it.id }.test()
        store.begin().cleaningUp()
        store.begin().cleaningUp()
        assertEquals(2, loads.values().toSet().size)
    }
}
