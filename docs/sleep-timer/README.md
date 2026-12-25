# Sleep timer

Modelled after the sleep timer of [AntennaPod](https://github.com/AntennaPod/AntennaPod).
Paths are relative to `PipePipeClient/app/src/main/java/org/schabi/newpipe/`.

## Behavior

- Counts either minutes or videos. Minutes only run down while something is playing.
- Pauses the player when it is over; the queue and the position are kept.
- During the last 10 seconds the volume fades out, the device optionally vibrates, and (minutes
  only) shaking it starts the timer over with its initial length.
- Can start automatically when pressing play, optionally limited to a time range. Playback that
  resumes by itself, e.g. after a call, does not count. Once stopped by the user, the timer stays off
  until they start it again, the player is closed, or nothing was played for an hour.
- Videos only count when they are played to the end, not when they are skipped
  or could not be loaded.
- Survives switching between the main, popup and background players. Closing the player ends it, and
  so does an hour without playback. With autoplay off, opening another video closes the player too,
  but keeps the timer for up to an hour.

It is opened from the video detail page, the fullscreen controls, the play queue, and
Settings > Player. A long press on the fullscreen button starts the timer with the last
used settings, or stops it.

## Structure

| File | Role |
| --- | --- |
| `sleep/SleepTimer.kt` | The countdown. No clock and no Android dependency, so it is unit tested. |
| `sleep/SleepTimerManager.kt` | Holds the one timer of the process and its `LiveData` status. |
| `player/PlayerSleepTimerController.kt` | Applies the timer to the player: ticks, fade, pause. |
| `sleep/SleepTimerPreferences.kt` | Remembered settings. |
| `sleep/SleepTimerDialog.kt` | The UI, both for a running timer and for the settings. |

## Pitfalls

- A player volume of zero means "muted by the user" (`Player.isMuted()`), so the fade stops above it.
- Stopping after a video uses `pauseAtEndOfMediaItems`. The controller then moves the queue to the
  next video; staying at the end would make a new one-video timer pause again immediately.
  If there is no other video to move to, it has to seek to the start itself.
- Pausing saves the position for returning to a queue item, so it is discarded for a finished video.
- `playWhenReady` stays true when a queue completes, so a replay is only visible through the
  playback state.
