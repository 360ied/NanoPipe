package org.schabi.newpipe.sleep

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SleepTimerTest {

    private fun timeTimer(millis: Long) = SleepTimer(SleepTimerMode.TIME, millis, now = 1000)
    private fun videosTimer(videos: Long) = SleepTimer(SleepTimerMode.VIDEOS, videos, now = 1000)

    @Test
    fun `time only counts while playing`() {
        val timer = timeTimer(60_000)
        timer.update(6_000, isPlaying = true) // was not playing until now
        assertEquals(60_000, timer.remaining)
        timer.update(16_000, isPlaying = true)
        assertEquals(50_000, timer.remaining)
        timer.update(21_000, isPlaying = false) // played until now
        assertEquals(45_000, timer.remaining)
        timer.update(500_000, isPlaying = true)
        assertEquals(45_000, timer.remaining)
        assertFalse(timer.isExpired)
    }

    @Test
    fun `a late update still counts the whole time and expires the timer`() {
        val timer = timeTimer(60_000)
        timer.update(1_000, isPlaying = true)
        timer.update(100_000, isPlaying = true)
        assertEquals(0, timer.remaining)
        assertTrue(timer.isExpired)
    }

    @Test
    fun `finished videos do not affect a time timer`() {
        val timer = timeTimer(60_000)
        timer.onVideoFinished()
        assertEquals(60_000, timer.remaining)
        assertFalse(timer.stopsAfterCurrentVideo)
    }

    @Test
    fun `videos are counted regardless of time`() {
        val timer = videosTimer(2)
        timer.update(1_000, isPlaying = true)
        timer.update(10_000_000, isPlaying = true)
        assertEquals(2, timer.remaining)
        assertFalse(timer.stopsAfterCurrentVideo)
        timer.onVideoFinished()
        assertTrue(timer.stopsAfterCurrentVideo)
        assertFalse(timer.isExpired)
        timer.onVideoFinished()
        assertTrue(timer.isExpired)
        timer.onVideoFinished()
        assertEquals(0, timer.remaining)
    }

    @Test
    fun `extending adds to the remaining amount but reset goes back to the initial one`() {
        val timer = timeTimer(60_000)
        timer.update(1_000, isPlaying = true)
        timer.update(41_000, isPlaying = true)
        timer.extend(300_000, now = 41_000)
        assertEquals(320_000, timer.remaining)
        timer.reset()
        assertEquals(60_000, timer.remaining)
    }

    @Test
    fun `updates without playback do not keep a timer from getting stale`() {
        val timer = timeTimer(60_000)
        timer.update(2_000, isPlaying = true)
        timer.update(3_000, isPlaying = false)
        val later = 3_001 + SleepTimer.STALE_AFTER_MILLIS
        timer.update(later - 1_000, isPlaying = false)
        assertTrue(timer.isStale(later))
        timer.extend(60_000, now = later)
        assertFalse(timer.isStale(later))
        assertEquals(119_000, timer.remaining)
    }

    @Test
    fun `is stale only after a long time without playback`() {
        val timer = timeTimer(24 * SleepTimer.STALE_AFTER_MILLIS)
        val later = 1_001 + SleepTimer.STALE_AFTER_MILLIS
        assertFalse(timer.isStale(later - 1))
        assertTrue(timer.isStale(later))
        timer.update(1_000, isPlaying = true)
        assertFalse(timer.isStale(later))
    }

    @Test
    fun `the time until stop depends on the video only for the last video`() {
        assertEquals(60_000L, timeTimer(60_000).millisUntilStop(5_000))
        assertNull(videosTimer(2).millisUntilStop(5_000))
        assertEquals(5_000L, videosTimer(1).millisUntilStop(5_000))
        assertNull(videosTimer(1).millisUntilStop(null))
    }

    @Test
    fun `volume fades out at the end without reaching zero`() {
        assertEquals(1f, SleepTimer.volumeFor(null), 0f)
        assertEquals(1f, SleepTimer.volumeFor(SleepTimer.ENDING_MILLIS), 0f)
        assertEquals(0.5f, SleepTimer.volumeFor(SleepTimer.ENDING_MILLIS / 2), 0.001f)
        assertEquals(SleepTimer.MIN_VOLUME, SleepTimer.volumeFor(0), 0f)
    }

    @Test
    fun `time range may span midnight`() {
        assertTrue(SleepTimer.isInTimeRange(1320, 360, 1320))
        assertTrue(SleepTimer.isInTimeRange(1320, 360, 0))
        assertTrue(SleepTimer.isInTimeRange(1320, 360, 359))
        assertFalse(SleepTimer.isInTimeRange(1320, 360, 360))
        assertFalse(SleepTimer.isInTimeRange(1320, 360, 720))
        assertTrue(SleepTimer.isInTimeRange(60, 120, 60))
        assertFalse(SleepTimer.isInTimeRange(60, 120, 120))
        assertFalse(SleepTimer.isInTimeRange(60, 120, 30))
        assertTrue(SleepTimer.isInTimeRange(600, 600, 30))
    }
}
