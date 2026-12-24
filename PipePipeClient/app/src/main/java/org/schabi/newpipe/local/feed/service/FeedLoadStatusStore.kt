package org.schabi.newpipe.local.feed.service

import io.reactivex.rxjava3.core.Flowable
import io.reactivex.rxjava3.processors.BehaviorProcessor
import java.util.concurrent.atomic.AtomicLong

/**
 * Tells the feed screens about the load running in [FeedLoadService], which runs at most one at a
 * time.
 */
class FeedLoadStatusStore {
    private val nextId = AtomicLong(1)
    private val latest = BehaviorProcessor.create<FeedLoad>()
    private val updates = latest.toSerialized()

    /**
     * The status changes of all loads. A new subscriber immediately gets the status of a running
     * load, but never the outcome of one that already finished.
     */
    fun loads(): Flowable<FeedLoad> = Flowable.defer {
        val outdated = latest.value?.takeIf { it.isFinished }
        updates.filter { it !== outdated }
    }.onBackpressureBuffer()

    fun begin(groupId: Long): Reporter = Reporter(nextId.getAndIncrement(), groupId)

    /** Publishes the stages of one load; everything after its first outcome is ignored. */
    inner class Reporter internal constructor(private val id: Long, private val groupId: Long) {
        private var finished = false

        fun fetchingChannels(done: Int, total: Int) =
            progress(FeedLoad.Stage.FetchingChannels(done, total))

        fun cleaningUp() = progress(FeedLoad.Stage.CleaningUp)

        fun succeeded(errors: List<Throwable>, cancelled: Boolean) =
            finish(FeedLoad.Stage.Succeeded(errors, cancelled))

        fun failed(error: Throwable) = finish(FeedLoad.Stage.Failed(error))

        // Checking and publishing must not be interrupted: progress published after the outcome
        // would look like a running load forever.
        @Synchronized
        private fun progress(stage: FeedLoad.Stage) {
            if (!finished) {
                updates.onNext(FeedLoad(id, groupId, stage))
            }
        }

        @Synchronized
        private fun finish(stage: FeedLoad.Stage) {
            if (!finished) {
                finished = true
                updates.onNext(FeedLoad(id, groupId, stage))
            }
        }
    }

    companion object {
        /** The store used by the app. */
        val shared = FeedLoadStatusStore()
    }
}
