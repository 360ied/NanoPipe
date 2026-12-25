package org.schabi.newpipe.sleep

/** What a [SleepTimer] counts. */
enum class SleepTimerMode {
    /** Playback time: the timer only runs down while something is playing. */
    TIME,

    /** Whole videos: playback stops at the end of the last one. */
    VIDEOS
}

/**
 * The countdown of a sleep timer, inspired by the one in AntennaPod.
 *
 * This class is only bookkeeping: it has no clock, no player and no Android dependency. Whoever
 * owns the playback reports the passing of time through [update] and finished videos through
 * [onVideoFinished], and acts when [isExpired] turns true.
 *
 * @param initialAmount milliseconds for [SleepTimerMode.TIME], videos for [SleepTimerMode.VIDEOS]
 * @param now the current time, in milliseconds of a monotonic clock
 */
class SleepTimer(val mode: SleepTimerMode, private val initialAmount: Long, now: Long) {

    /** What is left, in the same unit as the initial amount. Never negative. */
    var remaining = initialAmount
        private set

    val isExpired: Boolean
        get() = remaining <= 0

    /** When playback was last known to be running, or the user last touched the timer. */
    private var lastUsed = now
    private var wasPlaying = false

    init {
        require(initialAmount > 0) { "A sleep timer needs a positive amount" }
    }

    /**
     * Has to be called when playback starts or stops, and regularly while it is running. The time
     * since the previous call is counted if playback was running during it.
     */
    fun update(now: Long, isPlaying: Boolean) {
        if (mode == SleepTimerMode.TIME && wasPlaying) {
            remaining = (remaining - (now - lastUsed)).coerceAtLeast(0)
        }
        // An update while nothing is played must not make an old timer look fresh
        if (wasPlaying || isPlaying) {
            lastUsed = now
        }
        wasPlaying = isPlaying
    }

    /** Whether nothing was played for so long that the timer belongs to an earlier session. */
    fun isStale(now: Long): Boolean = !wasPlaying && now - lastUsed > STALE_AFTER_MILLIS

    fun onVideoFinished() {
        if (mode == SleepTimerMode.VIDEOS) {
            remaining = (remaining - 1).coerceAtLeast(0)
        }
    }

    fun extend(amount: Long, now: Long) {
        remaining += amount
        // While playing, the time since the last update still has to be counted
        if (!wasPlaying) {
            lastUsed = now
        }
    }

    /** Starts over with the initial amount. */
    fun reset() {
        remaining = initialAmount
    }

    /** Whether playback has to stop once the current video ends. */
    val stopsAfterCurrentVideo: Boolean
        get() = mode == SleepTimerMode.VIDEOS && remaining == 1L

    /**
     * @param videoRemainingMillis how long the current video still plays, null if unknown
     * @return the time until playback is going to stop, null if that cannot be known yet
     */
    fun millisUntilStop(videoRemainingMillis: Long?): Long? = when {
        mode == SleepTimerMode.TIME -> remaining
        stopsAfterCurrentVideo -> videoRemainingMillis
        else -> null
    }

    companion object {
        /** The fade out, the vibration and the shake detection all start this long before the end. */
        const val ENDING_MILLIS = 10_000L

        const val STALE_AFTER_MILLIS = 60 * 60 * 1000L

        /** Not zero, because the player takes a volume of zero for "muted by the user". */
        const val MIN_VOLUME = 0.05f

        /** The player volume for a [millisUntilStop], fading out during [ENDING_MILLIS]. */
        @JvmStatic
        fun volumeFor(millisUntilStop: Long?): Float {
            if (millisUntilStop == null || millisUntilStop >= ENDING_MILLIS) {
                return 1f
            }
            return (millisUntilStop / ENDING_MILLIS.toFloat()).coerceIn(MIN_VOLUME, 1f)
        }

        /**
         * Whether [current] is in the range from [from] (inclusive) to [to] (exclusive), all in
         * minutes of the day. The range may span midnight; equal bounds mean the whole day.
         */
        @JvmStatic
        fun isInTimeRange(from: Int, to: Int, current: Int): Boolean = when {
            from == to -> true
            from < to -> current in from until to
            else -> current >= from || current < to
        }
    }
}
