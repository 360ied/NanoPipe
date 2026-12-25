package org.schabi.newpipe.local.feed

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import io.reactivex.rxjava3.core.Completable
import io.reactivex.rxjava3.core.Flowable
import io.reactivex.rxjava3.core.Maybe
import io.reactivex.rxjava3.core.Single
import io.reactivex.rxjava3.schedulers.Schedulers
import org.schabi.newpipe.NewPipeDatabase
import org.schabi.newpipe.R
import org.schabi.newpipe.database.stream.StreamWithState
import org.schabi.newpipe.database.subscription.SubscriptionEntity
import org.schabi.newpipe.local.subscription.SubscriptionManager
import java.time.OffsetDateTime

/** The stored data of the feed. */
interface FeedRepository {
    /** The persisted choice whether the feed includes streams that were already watched. */
    var showPlayedItems: Boolean

    fun streams(includePlayed: Boolean): Single<List<StreamWithState>>

    /** Emits whenever channels have been updated, even if the values are the same. */
    fun updateStatus(): Flowable<UpdateStatus>

    data class UpdateStatus(val notLoadedCount: Long = 0, val oldestUpdate: OffsetDateTime? = null)
}

class DatabaseFeedRepository(context: Context) : FeedRepository {
    private val feedDatabaseManager = FeedDatabaseManager(context)
    private val subscriptionManager = SubscriptionManager(context)
    private val feedDao = NewPipeDatabase.getInstance(context).feedDAO()
    private val subscriptionDao = NewPipeDatabase.getInstance(context).subscriptionDAO()
    private val preferences = PreferenceManager.getDefaultSharedPreferences(context)
    private val showPlayedItemsKey = context.getString(R.string.feed_show_played_items_key)

    override var showPlayedItems: Boolean
        get() = preferences.getBoolean(showPlayedItemsKey, true)
        set(value) = preferences.edit { putBoolean(showPlayedItemsKey, value) }

    override fun streams(includePlayed: Boolean): Single<List<StreamWithState>> =
        feedDatabaseManager.getStreams(includePlayed).defaultIfEmpty(emptyList())

    override fun updateStatus(): Flowable<FeedRepository.UpdateStatus> = Flowable.combineLatest(
        feedDatabaseManager.notLoadedCount().orFallback(0L),
        feedDatabaseManager.oldestSubscriptionUpdate().orFallback(emptyList())
    ) { notLoadedCount, oldestUpdate ->
        FeedRepository.UpdateStatus(notLoadedCount, oldestUpdate.firstOrNull())
    }

    /** The channels counted by [FeedRepository.UpdateStatus.notLoadedCount]. */
    fun notLoadedSubscriptions(): Single<List<SubscriptionEntity>> =
        Single.fromCallable { feedDao.getNotLoadedSubscriptions() }
            .subscribeOn(Schedulers.io())

    fun subscription(id: Long): Maybe<SubscriptionEntity> =
        Maybe.fromCallable<SubscriptionEntity> { subscriptionDao.getSubscription(id) }
            .subscribeOn(Schedulers.io())

    fun unsubscribe(subscription: SubscriptionEntity): Completable =
        subscriptionManager.deleteSubscription(subscription.serviceId, subscription.url)

    /** These values are only informative: the feed has to keep working without them. */
    private fun <T : Any> Flowable<T>.orFallback(fallback: T): Flowable<T> =
        retry(2).onErrorResumeNext { error ->
            Log.e(TAG, "Unable to observe the update status", error)
            Flowable.just(fallback)
        }

    companion object {
        private const val TAG = "FeedRepository"
    }
}
