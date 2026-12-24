package org.schabi.newpipe.local.feed.service

import android.content.Context
import android.util.Log
import androidx.preference.PreferenceManager
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers
import io.reactivex.rxjava3.core.Completable
import io.reactivex.rxjava3.core.Flowable
import io.reactivex.rxjava3.core.Notification
import io.reactivex.rxjava3.core.Single
import io.reactivex.rxjava3.functions.Consumer
import io.reactivex.rxjava3.processors.PublishProcessor
import io.reactivex.rxjava3.schedulers.Schedulers
import org.schabi.newpipe.R
import org.schabi.newpipe.database.feed.model.FeedGroupEntity
import org.schabi.newpipe.database.subscription.NotificationMode
import org.schabi.newpipe.extractor.Info
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.feed.FeedInfo
import org.schabi.newpipe.extractor.ListInfo
import org.schabi.newpipe.extractor.exceptions.ContentNotSupportedException
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.local.feed.FeedDatabaseManager
import org.schabi.newpipe.local.subscription.SubscriptionManager
import org.schabi.newpipe.util.ChannelTabHelper
import org.schabi.newpipe.util.ExtractorHelper.getChannelInfo
import org.schabi.newpipe.util.ExtractorHelper.getChannelTab
import org.schabi.newpipe.util.ExtractorHelper.getMoreChannelTabItems
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class FeedLoadManager(private val context: Context) {

    private val subscriptionManager = SubscriptionManager(context)
    private val feedDatabaseManager = FeedDatabaseManager(context)

    private val notificationUpdater = PublishProcessor.create<String>()
    private val currentProgress = AtomicInteger(-1)
    private val maxProgress = AtomicInteger(-1)
    private val cancelSignal = AtomicBoolean()
    private val feedResultsHolder = FeedResultsHolder()

    private val lastFetchTimePerService = ConcurrentHashMap<Int, Long>()

    /** Reports the stages of the current load to the feed screens. */
    @Volatile
    private var statusReporter: FeedLoadStatusStore.Reporter? = null

    val notification: Flowable<FeedLoadState> = notificationUpdater.map { description ->
        FeedLoadState(description, maxProgress.get(), currentProgress.get())
    }


    private fun getServiceDelay(serviceId: Int): Long {
        return NewPipe.getService(serviceId).feedFetchInterval;
    }

    /**
     * Start checking for new streams of a subscription group.
     * @param groupId The ID of the subscription group to load. When using
     * [FeedGroupEntity.GROUP_ALL_ID], all subscriptions are loaded. When using
     * [GROUP_NOTIFICATION_ENABLED], only subscriptions with enabled notifications for new streams
     * are loaded. Using an id of a group created by the user results in that specific group to be
     * loaded.
     * @param ignoreOutdatedThreshold When `false`, only subscriptions which have not been updated
     * within the `feed_update_threshold` are checked for updates. This threshold can be set by
     * the user in the app settings. When `true`, all subscriptions are checked for new streams.
     */
    fun startLoading(
        groupId: Long = FeedGroupEntity.GROUP_ALL_ID,
        ignoreOutdatedThreshold: Boolean = false,
    ): Single<List<FeedUpdateInfo>> {
        // Without this, a Cancel followed by a re-tap into the same live service instance
        // poisons the next load (takeWhile is immediately false): cooperative-cancel
        // reset required on every entry into a reused manager.
        cancelSignal.set(false)
        // Fresh holder per load: sequential loads on this reused manager must not
        // carry prior errors into the next outcome.
        feedResultsHolder.clear()
        val status = beginStatus(groupId)
        statusReporter = status
        val defaultSharedPreferences = PreferenceManager.getDefaultSharedPreferences(context)
        val useFeedExtractor = defaultSharedPreferences.getBoolean(
            context.getString(R.string.feed_use_dedicated_fetch_method_key),
            false
        )

        val filterFutureItems = defaultSharedPreferences.getBoolean(
            context.getString(R.string.filter_future_items_key),
            true
        )

        val outdatedThreshold = if (ignoreOutdatedThreshold) {
            OffsetDateTime.now(ZoneOffset.UTC)
        } else {
            val thresholdOutdatedSeconds = (
                    defaultSharedPreferences.getString(
                        context.getString(R.string.feed_update_threshold_key),
                        context.getString(R.string.feed_update_threshold_default_value)
                    ) ?: context.getString(R.string.feed_update_threshold_default_value)
                    ).toInt()
            OffsetDateTime.now(ZoneOffset.UTC).minusSeconds(thresholdOutdatedSeconds.toLong())
        }

        /**
         * subscriptions which have not been updated within the feed updated threshold
         */
        val outdatedSubscriptions = when (groupId) {
            FeedGroupEntity.GROUP_ALL_ID -> feedDatabaseManager.outdatedSubscriptions(
                outdatedThreshold
            )
            GROUP_NOTIFICATION_ENABLED -> feedDatabaseManager.outdatedSubscriptionsWithNotificationMode(
                outdatedThreshold, NotificationMode.ENABLED
            )
            else -> feedDatabaseManager.outdatedSubscriptionsForGroup(groupId, outdatedThreshold)
        }

        return outdatedSubscriptions
            .take(1)
            .doOnNext {
                currentProgress.set(0)
                maxProgress.set(it.size)
            }
            .filter { it.isNotEmpty() }
            .observeOn(AndroidSchedulers.mainThread())
            .doOnNext {
                notificationUpdater.onNext("")
                broadcastProgress(status)
            }
            .observeOn(Schedulers.io())
            .flatMap { Flowable.fromIterable(it) }
            .takeWhile { !cancelSignal.get() }
            .parallel(PARALLEL_EXTRACTIONS, PARALLEL_EXTRACTIONS * 2)
            .runOn(Schedulers.io(), PARALLEL_EXTRACTIONS * 2)
            .filter { !cancelSignal.get() }
            .concatMap { subscriptionEntity ->
                val serviceId = subscriptionEntity.serviceId
                val delay = getServiceDelay(serviceId)
                val lastFetch = lastFetchTimePerService[serviceId] ?: 0L
                val now = System.currentTimeMillis()
                val wait = maxOf(0, delay - (now - lastFetch))

                Flowable.just(subscriptionEntity)
                    .delay(wait, TimeUnit.MILLISECONDS, Schedulers.io())
                    .let { delayed ->
                        // Prompt cancel: delay() is not interruptible, so race a
                        // non-trivial wait against a cooperative poll — a cancel during
                        // a long service-throttle wait completes this rail immediately
                        // instead of letting the action appear dead. Dropped rails emit
                        // nothing: below-max progress at a cancelled terminal is expected.
                        // Sub-poll-interval waits skip the poller: a 50 ms timer could
                        // never fire before them anyway.
                        if (wait > CANCEL_POLL_INTERVAL_MS) {
                            delayed.takeUntil(
                                Flowable.interval(
                                    CANCEL_POLL_INTERVAL_MS,
                                    CANCEL_POLL_INTERVAL_MS,
                                    TimeUnit.MILLISECONDS
                                ).filter { cancelSignal.get() }
                            )
                        } else {
                            delayed
                        }
                    }
                    .map {
                        lastFetchTimePerService[serviceId] = System.currentTimeMillis()
                        it
                    }
                    .flatMap { sub ->
                        Flowable.defer {
                            var error: Throwable? = null
                            val storeOriginalErrorAndRethrow = { e: Throwable ->
                                Log.e(TAG, "Failed to extract from channel '${subscriptionEntity.name}' (${subscriptionEntity.serviceId}:${subscriptionEntity.url}): ${e.javaClass.simpleName}: ${e.message}", e)
                                error = e
                                throw e
                            }

                            try {
                                // check for and load new streams
                                // either by using the dedicated feed method or by getting the channel info
                                var originalInfo: Info? = null
                                var streams: List<StreamInfoItem>? = null
                                val errors = ArrayList<Throwable>()

                                if (useFeedExtractor) {
                                    NewPipe.getService(subscriptionEntity.serviceId)
                                        .getFeedExtractor(subscriptionEntity.url)
                                        ?.also { feedExtractor ->
                                            // the user wants to use a feed extractor and there is one, use it
                                            val feedInfo = FeedInfo.getInfo(feedExtractor)
                                            errors.addAll(feedInfo.errors)
                                            originalInfo = feedInfo
                                            streams = feedInfo.relatedItems
                                        }
                                }

                                if (originalInfo == null) {
                                    // use the normal channel tabs extractor if either the user wants it, or
                                    // the current service does not have a dedicated feed extractor

                                    val channelInfo = getChannelInfo(
                                        subscriptionEntity.serviceId,
                                        subscriptionEntity.url, true
                                    )
                                        .onErrorReturn(storeOriginalErrorAndRethrow)
                                        .blockingGet()
                                    errors.addAll(channelInfo.errors)
                                    originalInfo = channelInfo

                                    streams = channelInfo.tabs
                                        .filter { tab ->
                                            ChannelTabHelper.fetchFeedChannelTab(
                                                context,
                                                defaultSharedPreferences,
                                                tab
                                            )
                                        }
                                        .map {
                                            Pair(
                                                getChannelTab(subscriptionEntity.serviceId, it, true)
                                                    .onErrorReturn(storeOriginalErrorAndRethrow)
                                                    .blockingGet(),
                                                it
                                            )
                                        }
                                        .flatMap { (channelTabInfo, linkHandler) ->
                                            errors.addAll(channelTabInfo.errors)
                                            if (channelTabInfo.relatedItems.isEmpty()) {
                                                if (channelTabInfo.nextPage == null) {
                                                    return@flatMap emptyList()
                                                }
                                                val infoItemsPage = getMoreChannelTabItems(
                                                    subscriptionEntity.serviceId,
                                                    linkHandler, channelTabInfo.nextPage
                                                )
                                                    .blockingGet()
                                                errors.addAll(infoItemsPage.errors)
                                                return@flatMap infoItemsPage.items
                                            } else {
                                                return@flatMap channelTabInfo.relatedItems
                                            }
                                        }
                                        .filterIsInstance<StreamInfoItem>()
                                }
                                streams = streams?.filterNot { it.isRoundPlayStream || (filterFutureItems && it.uploadDate != null && it.uploadDate!!.offsetDateTime().isAfter(OffsetDateTime.now())) }

                                return@defer Flowable.just(
                                    FeedUpdateInfo(
                                        subscriptionEntity,
                                        originalInfo!!,
                                        streams!!,
                                        errors,
                                    )
                                )
                            } catch (e: Throwable) {
                                // Actually throw the exception to trigger retry
                                val request = "${sub.serviceId}:${sub.url}"
                                val wrapper = FeedLoadService.RequestException(
                                    sub.uid,
                                    request,
                                    error ?: e
                                )
                                throw wrapper
                            }
                        }
                            // Wrap in Notification: errors are already reified as
                            // Notification.createOnError downstream, no retry involved.
                            .map { feedUpdateInfo ->
                                Notification.createOnNext(feedUpdateInfo)
                            }
                            .onErrorReturn { error ->
                                Notification.createOnError<FeedUpdateInfo>(error)
                            }
                    }

            }

            .sequential()
            .observeOn(AndroidSchedulers.mainThread())
            .doOnNext(NotificationConsumer(status))
            .observeOn(Schedulers.io())
            .buffer(BUFFER_COUNT_BEFORE_INSERT)
            .doOnNext(DatabaseConsumer())
            // the full results are in the database now, only keep what the new streams
            // notifications need, so that memory doesn't grow with the number of subscriptions
            .map { list ->
                list.mapNotNull { notification ->
                    notification.value?.takeIf { it.hasNewStreams }?.forNotification()
                }
            }
            .subscribeOn(Schedulers.io())
            .toList()
            .flatMap { x -> postProcessFeed(status).toSingleDefault(x.flatten()) }
    }

    fun cancel() {
        cancelSignal.set(true)
    }

    /**
     * Tells the feed screens that the current load broke down, unless it is already done.
     */
    fun reportFailure(error: Throwable) {
        statusReporter?.failed(error)
    }

    /** Checking for notifications is none of the feed screens' business, so nobody hears of it. */
    private fun beginStatus(groupId: Long): FeedLoadStatusStore.Reporter {
        val store = if (groupId == GROUP_NOTIFICATION_ENABLED) {
            FeedLoadStatusStore()
        } else {
            FeedLoadStatusStore.shared
        }
        return store.begin(groupId)
    }

    private fun broadcastProgress(status: FeedLoadStatusStore.Reporter) {
        status.fetchingChannels(currentProgress.get(), maxProgress.get())
    }

    /**
     * Keep the feed and the stream tables small
     * to reduce loading times when trying to display the feed.
     * <br>
     * Remove streams from the feed which are older than [FeedDatabaseManager.FEED_OLDEST_ALLOWED_DATE].
     * Remove streams from the database which are not linked / used by any table.
     */
    private fun postProcessFeed(status: FeedLoadStatusStore.Reporter) = Completable.fromRunnable {
        // Sampled once at entry: a cancel landing during buffer/DatabaseConsumer/
        // postProcessFeed still suppresses the celebration; only a cancel arriving
        // after this sample is missed (documented race, next load is clean).
        val wasCancelled = cancelSignal.get()
        feedDatabaseManager.removeOrphansOrOlderStreams()

        // Re-sample at post time: a cancel landing during the orphan cleanup must
        // not celebrate. The holder getter returns a snapshot, so the next load's
        // clear() cannot mutate this already-posted event.
        val cancelledAtPost = wasCancelled || cancelSignal.get()
        status.succeeded(feedResultsHolder.itemsErrors, cancelledAtPost)
    }.doOnSubscribe {
        currentProgress.set(-1)
        maxProgress.set(-1)

        notificationUpdater.onNext(context.getString(R.string.feed_processing_message))
        status.cleaningUp()
    }.subscribeOn(Schedulers.io())

    private inner class NotificationConsumer(
        private val status: FeedLoadStatusStore.Reporter
    ) : Consumer<Notification<FeedUpdateInfo>> {
        override fun accept(item: Notification<FeedUpdateInfo>) {
            currentProgress.incrementAndGet()
            notificationUpdater.onNext(item.value?.name.orEmpty())

            broadcastProgress(status)
        }
    }

    private inner class DatabaseConsumer : Consumer<List<Notification<FeedUpdateInfo>>> {

        override fun accept(list: List<Notification<FeedUpdateInfo>>) {
            feedDatabaseManager.database().runInTransaction {
                for (notification in list) {
                    when {
                        notification.isOnNext -> {
                            val info = notification.value!!
                            val reportableErrors = info.errors.filterNot {
                                it is ContentNotSupportedException
                            }

                            // skip channels unsubscribed while the feed was updating
                            if (!subscriptionManager.updateFromInfo(info)) continue

                            notification.value!!.newStreams = filterNewStreams(info.streams)

                            feedDatabaseManager.upsertAll(info.uid, info.streams)

                            if (reportableErrors.isNotEmpty()) {
                                // Log errors for this specific channel
                                Log.w(TAG, "Channel '${info.name}' (${info.serviceId}:${info.url}) had ${reportableErrors.size} error(s):")
                                reportableErrors.forEachIndexed { index, error ->
                                    Log.w(TAG, "  Error ${index + 1}: ${error.javaClass.simpleName}: ${error.message}", error)
                                }

                                feedResultsHolder.addErrors(
                                    reportableErrors.map {
                                        FeedLoadService.RequestException(
                                            info.uid,
                                            "${info.serviceId}:${info.url}",
                                            it
                                        )
                                    }
                                )
                                feedDatabaseManager.markAsOutdated(info.uid)
                            }
                        }
                        notification.isOnError -> {
                            val error = notification.error!!

                            // Log the error for the failed channel
                            if (error is FeedLoadService.RequestException) {
                                Log.e(TAG, "Failed to load channel with subscription ID ${error.subscriptionId}: ${error.message}", error.cause ?: error)
                                feedDatabaseManager.markAsOutdated(error.subscriptionId)
                            } else {
                                Log.e(TAG, "Unexpected error during feed loading: ${error.javaClass.simpleName}: ${error.message}", error)
                            }

                            feedResultsHolder.addError(error)
                        }
                    }
                }
            }
        }

        private fun filterNewStreams(list: List<StreamInfoItem>): List<StreamInfoItem> {
            return list.filter {
                val uploadDate = it.uploadDate ?: return@filter false
                // Streams older than this date are automatically removed from the feed.
                // Therefore, streams which are not in the database,
                // but older than this date, are considered old.
                uploadDate.offsetDateTime().isAfter(
                    FeedDatabaseManager.FEED_OLDEST_ALLOWED_DATE
                ) && !feedDatabaseManager.doesStreamExist(it)
            }
        }
    }

    companion object {

        private val TAG = FeedLoadManager::class.java.simpleName

        /** Poll interval racing the per-service throttle wait against cooperative cancel. */
        private const val CANCEL_POLL_INTERVAL_MS = 50L

        /**
         * Constant used to check for updates of subscriptions with [NotificationMode.ENABLED].
         */
        const val GROUP_NOTIFICATION_ENABLED = -2L

        /**
         * How many extractions will be running in parallel.
         */
        private const val PARALLEL_EXTRACTIONS = 6

        /**
         * Number of items to buffer to mass-insert in the database.
         */
        private const val BUFFER_COUNT_BEFORE_INSERT = 20
    }
}
