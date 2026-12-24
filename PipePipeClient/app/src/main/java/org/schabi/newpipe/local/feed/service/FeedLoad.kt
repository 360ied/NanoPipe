package org.schabi.newpipe.local.feed.service

import org.schabi.newpipe.database.feed.model.FeedGroupEntity

/** The status of one run of [FeedLoadManager] over the subscriptions of a feed group. */
data class FeedLoad(val id: Long, val groupId: Long, val stage: Stage) {

    val isFinished: Boolean
        get() = stage is Stage.Succeeded || stage is Stage.Failed

    /**
     * Whether a screen showing [shownGroupId] is touched by this load: "all" overlaps with every
     * group, two distinct groups are treated as unrelated.
     */
    fun affects(shownGroupId: Long): Boolean = groupId == shownGroupId ||
        groupId == FeedGroupEntity.GROUP_ALL_ID ||
        shownGroupId == FeedGroupEntity.GROUP_ALL_ID

    sealed interface Stage {
        /** [done] of [total] outdated channels have been fetched. */
        data class FetchingChannels(val done: Int, val total: Int) : Stage

        /** The channels are done (or none was outdated), old streams are being removed. */
        data object CleaningUp : Stage

        /** @property errors what went wrong with single channels, the others were updated */
        data class Succeeded(val errors: List<Throwable>, val cancelled: Boolean) : Stage

        /** The load as a whole broke down. */
        data class Failed(val error: Throwable) : Stage
    }
}
