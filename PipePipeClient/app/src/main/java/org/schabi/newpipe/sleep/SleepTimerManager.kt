package org.schabi.newpipe.sleep

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.format.DateUtils
import androidx.annotation.MainThread
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import org.schabi.newpipe.R

/** What the UI shows of a running sleep timer. [remaining] is in seconds or videos. */
data class SleepTimerStatus(val mode: SleepTimerMode, val remaining: Long) {
    fun format(context: Context): String = when (mode) {
        SleepTimerMode.TIME -> DateUtils.formatElapsedTime(remaining)
        SleepTimerMode.VIDEOS -> context.resources.getQuantityString(
            R.plurals.videos, remaining.toInt(), remaining.toInt()
        )
    }
}

/**
 * Holds the one [SleepTimer] of the app, and connects the UI to the player it is applied to.
 *
 * The timer does not live in the player because switching between the main, popup and background
 * players can replace the player, which must not lose the timer.
 */
@MainThread
object SleepTimerManager {

    /** The player side of the sleep timer. */
    interface Host {
        /** The timer was started, changed or removed. */
        fun onSleepTimerChanged()

        /** How many videos can still be played, including the current one. Null if unlimited. */
        fun getVideosLeftToPlay(): Int?
    }

    /** How long a closed player may take to be replaced by another one. */
    private const val HOST_SWITCH_MILLIS = 10_000L

    private val handler = Handler(Looper.getMainLooper())
    private val cancelRunnable = Runnable { cancel() }

    var timer: SleepTimer? = null
        private set
    private var host: Host? = null

    private val mutableStatus = MutableLiveData<SleepTimerStatus?>(null)

    /** The running timer, or null if there is none. */
    @JvmStatic
    val status: LiveData<SleepTimerStatus?>
        get() = mutableStatus

    @JvmStatic
    val isActive: Boolean
        get() = timer != null

    val hasPlayer: Boolean
        get() = host != null

    val videosLeftToPlay: Int?
        get() = host?.getVideosLeftToPlay()

    /** Starts a timer with the settings that were used last, replacing any running one. */
    fun start(context: Context) {
        val preferences = SleepTimerPreferences(context)
        val mode = preferences.mode
        timer = SleepTimer(
            mode,
            SleepTimerPreferences.toTimerAmount(mode, preferences.amount),
            SystemClock.elapsedRealtime()
        )
        onTimerChanged()
    }

    /** @param amount minutes or videos, depending on the mode of the running timer */
    fun extend(amount: Int) {
        val timer = timer ?: return
        timer.extend(SleepTimerPreferences.toTimerAmount(timer.mode, amount))
        onTimerChanged()
    }

    fun reset() {
        timer?.reset()
        onTimerChanged()
    }

    fun cancel() {
        if (timer != null) {
            timer = null
            onTimerChanged()
        }
    }

    /** Forgets a timer that was left behind, e.g. when the queue ended before the timer did. */
    fun cancelIfStale() {
        if (timer?.isStale(SystemClock.elapsedRealtime()) == true) {
            cancel()
        }
    }

    fun attach(newHost: Host) {
        handler.removeCallbacks(cancelRunnable)
        if (host !== newHost) {
            host = newHost
            newHost.onSleepTimerChanged()
        }
    }

    /** Closing the player also ends the timer, unless another player takes over right away. */
    fun detach(oldHost: Host) {
        if (host === oldHost) {
            host = null
            handler.postDelayed(cancelRunnable, HOST_SWITCH_MILLIS)
        }
    }

    fun refreshStatus() {
        val newStatus = timer?.let {
            SleepTimerStatus(
                it.mode,
                if (it.mode == SleepTimerMode.TIME) (it.remaining + 999) / 1000 else it.remaining
            )
        }
        if (mutableStatus.value != newStatus) {
            mutableStatus.value = newStatus
        }
    }

    private fun onTimerChanged() {
        host?.onSleepTimerChanged()
        refreshStatus()
    }
}
