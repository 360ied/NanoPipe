package org.schabi.newpipe.player

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.widget.Toast
import com.google.android.exoplayer2.C
import com.google.android.exoplayer2.MediaItem
import com.google.android.exoplayer2.Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM
import com.google.android.exoplayer2.Player.STATE_BUFFERING
import com.google.android.exoplayer2.Player.STATE_READY
import org.schabi.newpipe.R
import org.schabi.newpipe.player.helper.PlayerHelper
import org.schabi.newpipe.player.mediaitem.ExoMediaItems
import org.schabi.newpipe.player.mediasource.FailedMediaSource.FailedMediaSourceException
import org.schabi.newpipe.sleep.ShakeDetector
import org.schabi.newpipe.sleep.SleepTimer
import org.schabi.newpipe.sleep.SleepTimerManager
import org.schabi.newpipe.sleep.SleepTimerMode
import org.schabi.newpipe.sleep.SleepTimerPreferences

/**
 * Applies the sleep timer of [SleepTimerManager] to a [Player].
 *
 * It tells the timer when playback is running, fades the volume out shortly before the end (when
 * it also vibrates and listens for a shake, if enabled), and finally pauses. Pausing instead of
 * closing the player keeps the queue and the position for the next day. A timer that counts videos
 * lets ExoPlayer pause at the end of the item, so not even a moment of the next one is played.
 */
class PlayerSleepTimerController(private val player: Player) : SleepTimerManager.Host {

    private val context: Context = player.context
    private val preferences = SleepTimerPreferences(context)
    private val handler = Handler(Looper.getMainLooper())
    private val updateRunnable = Runnable { update() }
    private val shakeDetector = ShakeDetector(context) {
        SleepTimerManager.reset()
        vibrate(SHAKE_VIBRATION_MILLIS)
    }

    private var isAttached = false

    /** Whether the vibration for the current approach to the end already happened. */
    private var hasVibrated = false

    //region Player events

    /** A queue was (re-)initialized. Before that there is nothing a timer could be applied to. */
    fun onPlaybackInitialized(playWhenReady: Boolean) {
        isAttached = true
        SleepTimerManager.cancelIfStale()
        SleepTimerManager.attach(this)
        if (playWhenReady) {
            startAutomatically()
        }
        update()
    }

    fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (!isAttached) {
            return
        }
        if (reason == PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) {
            onPausedAtEndOfVideo()
            return
        }
        if (playWhenReady) {
            SleepTimerManager.cancelIfStale()
        }
        update()
    }

    /** Playback can also end without a change of `playWhenReady`, if it fails or is stopped. */
    fun onPlaybackStateChanged() {
        if (isAttached) {
            SleepTimerManager.cancelIfStale()
            update()
        }
    }

    /** ExoPlayer paused because of `pauseAtEndOfMediaItems`. */
    private fun onPausedAtEndOfVideo() {
        // If this was the last item, playback also completed and the timer is already gone
        if (player.currentState.isCompleted) {
            return
        }
        val finishedItem = player.simpleExoPlayer.currentMediaItem
        if (SleepTimerManager.timer?.stopsAfterCurrentVideo != true || isFailed(finishedItem)) {
            // The timer was changed when it was too late for ExoPlayer to notice
            player.play()
            return
        }
        onVideoFinished(finishedItem)
        player.saveStreamProgressStateCompleted()
        // Leave the finished video, so that pressing play later does not start at its very end
        player.playQueue?.let { queue ->
            val finishedIndex = queue.index
            // Pausing saved the end as the position to return to
            queue.unsetRecovery(finishedIndex)
            if (player.repeatMode != RepeatMode.ONE) {
                queue.offsetIndex(+1)
            }
            // Also if there is no other video to move to: selecting the same one does not seek
            if (queue.index == finishedIndex) {
                player.seekToDefault()
            }
        }
        // The seekbar does not follow the position while paused
        player.updatePlayBackElementsCurrentDuration(0)
    }

    /** A video was played to its end, as opposed to being skipped by the user. */
    fun onVideoFinished(mediaItem: MediaItem?) {
        if (!isFailed(mediaItem)) {
            SleepTimerManager.timer?.onVideoFinished()
        }
        update()
    }

    /** Whether it is only the short silence that is played instead of a video that did not load. */
    private fun isFailed(mediaItem: MediaItem?): Boolean =
        ExoMediaItems.fromMediaItem(mediaItem)
            .map { item -> item.errors.any { it is FailedMediaSourceException } }
            .orElse(false)

    /** Playback is running (again), which does not always involve `playWhenReady`. */
    fun onPlaying() {
        SleepTimerManager.cancelIfStale()
        update()
    }

    /**
     * The user wants to play something, so this may turn the timer on automatically. Has to be
     * called before playback starts, and not when it only resumes by itself, e.g. after a call.
     */
    fun onPlayRequested() {
        if (!isAttached) {
            return
        }
        // Switching between player types also requests to play what is already playing or loading.
        // playWhenReady alone does not tell, as it stays true when playback fails or is stopped.
        val isLoading = player.playWhenReady && player.currentState.isBlocked
        if (isLoading || isPlaybackRunning()) {
            return
        }
        startAutomatically()
    }

    private fun startAutomatically() {
        SleepTimerManager.cancelIfStale()
        if (!SleepTimerManager.isActive && !SleepTimerManager.isDismissed
            && preferences.shouldAutoEnableNow()
        ) {
            SleepTimerManager.start(context)
            Toast.makeText(context, R.string.sleep_timer_started, Toast.LENGTH_SHORT).show()
        }
    }

    fun destroy() {
        isAttached = false
        handler.removeCallbacks(updateRunnable)
        shakeDetector.stop()
        SleepTimerManager.detach(this)
    }

    //endregion

    //region SleepTimerManager.Host

    override fun onSleepTimerChanged() = update()

    override fun getVideosLeftToPlay(): Int? {
        val queue = player.playQueue ?: return null
        if (!queue.isComplete || player.repeatMode != RepeatMode.OFF
            || PlayerHelper.isAutoQueueEnabled(context)
        ) {
            return null
        }
        return queue.size() - queue.index
    }

    //endregion

    private fun update() {
        handler.removeCallbacks(updateRunnable)
        if (!isAttached || player.exoPlayerIsNull()) {
            return
        }

        val isPlaying = isPlaybackRunning()
        val timer = SleepTimerManager.timer
        SleepTimerManager.updatePlayback(isPlaying)

        if (timer != null && timer.isExpired) {
            if (player.currentState.isPausedSeek) {
                // Releasing the seekbar would resume playback
                player.progressController.wasPlaying = false
            }
            player.pause()
            // Calls this method again, which restores the volume of the now paused player
            SleepTimerManager.cancel()
            return
        }

        player.binding.sleepTimer.setImageResource(
            if (timer != null) R.drawable.ic_timer else R.drawable.ic_timer_off
        )
        // The player is replaced when another queue is started, so always apply everything
        val isFailed = isFailed(player.simpleExoPlayer.currentMediaItem)
        player.simpleExoPlayer.pauseAtEndOfMediaItems =
            timer?.stopsAfterCurrentVideo == true && !isFailed
        val millisUntilStop =
            timer?.millisUntilStop(if (isFailed) null else getVideoRemainingMillis())
        setVolume(SleepTimer.volumeFor(millisUntilStop))
        onApproachingEnd(
            timer,
            isPlaying && millisUntilStop != null && millisUntilStop < SleepTimer.ENDING_MILLIS
        )
        SleepTimerManager.refreshStatus()

        if (timer != null && isPlaying) {
            handler.postDelayed(
                updateRunnable,
                if (millisUntilStop != null
                    && millisUntilStop < SleepTimer.ENDING_MILLIS + UPDATE_INTERVAL_MILLIS
                ) {
                    FADE_INTERVAL_MILLIS
                } else {
                    UPDATE_INTERVAL_MILLIS
                }
            )
        }
    }

    /** Also true while buffering, but not if playback failed, was stopped, or is completed. */
    private fun isPlaybackRunning(): Boolean {
        val playbackState = player.simpleExoPlayer.playbackState
        return player.playWhenReady && !player.currentState.isCompleted
            && (playbackState == STATE_READY || playbackState == STATE_BUFFERING)
    }

    private fun onApproachingEnd(timer: SleepTimer?, isEnding: Boolean) {
        if (!isEnding) {
            hasVibrated = false
            shakeDetector.stop()
            return
        }
        if (!hasVibrated) {
            hasVibrated = true
            if (preferences.vibrate) {
                vibrate(ENDING_VIBRATION_MILLIS)
            }
        }
        // Resetting to "one video" would change nothing, so shaking is only for the time mode
        if (timer?.mode == SleepTimerMode.TIME && preferences.shakeToReset) {
            shakeDetector.start()
        } else {
            shakeDetector.stop()
        }
    }

    /** How long the current video still plays at the current speed, null if it is not known. */
    private fun getVideoRemainingMillis(): Long? {
        val exoPlayer = player.simpleExoPlayer
        val duration = exoPlayer.duration
        if (duration == C.TIME_UNSET || exoPlayer.isCurrentMediaItemLive) {
            return null
        }
        return ((duration - exoPlayer.currentPosition) / player.playbackSpeed).toLong()
            .coerceAtLeast(0)
    }

    private fun setVolume(volume: Float) {
        val exoPlayer = player.simpleExoPlayer
        if (!player.isMuted() && exoPlayer.volume != volume) {
            exoPlayer.volume = volume
        }
    }

    @Suppress("DEPRECATION") // the replacements need a higher API level
    private fun vibrate(millis: Long) {
        val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator? ?: return
        val effect = VibrationEffect.createOneShot(millis, VibrationEffect.DEFAULT_AMPLITUDE)
        // Other usages are dropped in the background or while the phone is set to silent, which is
        // the normal state of a phone next to a bed
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            vibrator.vibrate(
                effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM)
            )
        } else {
            vibrator.vibrate(
                effect, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()
            )
        }
    }

    private companion object {
        const val UPDATE_INTERVAL_MILLIS = 1000L
        const val FADE_INTERVAL_MILLIS = 200L
        const val ENDING_VIBRATION_MILLIS = 500L
        const val SHAKE_VIBRATION_MILLIS = 100L
    }
}
