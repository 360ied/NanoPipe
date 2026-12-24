# What's New: how the feed screen works

The What's New screen shows the stored streams of a channel group and stays
usable while they are being refreshed. This page describes the current code;
[original-design.md](original-design.md) is the archived first design, which
still documents the wanted behavior in detail.

All paths are relative to
`PipePipeClient/app/src/main/java/org/schabi/newpipe/local/feed/`.

## Data flow

```text
FeedLoadService -> FeedLoadManager -> FeedLoadStatusStore --+
                          |                                 v
                          v                           FeedViewModel -> FeedUiState -> FeedFragment
                      database -> FeedRepository -----------^
```

| Part | Responsibility |
|---|---|
| `service/FeedLoadStatusStore.kt` | Publishes the stages of the running load. A new screen gets the status of a running load, never the outcome of a finished one. |
| `FeedRefreshState.kt` | State machine of one screen's refresh: `Idle`, `Requested`, `Loading`, `Failed`, and how long each may last. |
| `FeedRepository.kt` | Stored streams, update status and settings of one group. |
| `FeedViewModel.kt` | Combines all of the above and the search into one `FeedUiState`. |
| `FeedFragment.kt` | Draws the `FeedUiState` and passes on user actions. It makes no decisions about the refresh. |
| `FeedHeader.kt`, `UnavailableChannelsPrompt.kt` | The header, and the dialogs offering to unsubscribe from channels that are gone. |

## Rules

- **One state.** Everything visible is derived from `FeedUiState` in
  `FeedViewModel.publish()`. Don't update views from anywhere else.
- **One thread.** The fields of `FeedViewModel` belong to the main thread; only
  database queries run elsewhere, one after the other.
- **Settle with the content.** The outcome of a load is applied together with
  the streams queried after it, so an empty screen never flashes up.
- **Keep the rows.** During a refresh the rows stay as they are until it is
  done, unless the user toggles watched streams.
- **Scoping.** A load affects its own group and "All"; a load of "All" affects
  every group. Checks for notifications are not published at all.
- **Timeouts.** A request fails if the service does not react within 10 s, a
  load if it makes no progress for 60 s. Late news revoke the failure.
- **New streams** are those uploaded after the oldest channel update before the
  last load that fetched something and was not cancelled. The mark is part of
  the row, so it survives filtering, recycling and rotation.
  That date is remembered per load, as a load may outlast a timeout and the
  next one may start before the content of the previous one is there.
- **Notices** (retry snackbar, channel errors, "new items" button) are only
  shown by the visible tab. Channel errors count as handled once the user
  went through them, not when they were first shown.
- **Search** belongs to the screen and is saved with it. The action bar is
  shared, so the fragment occupies it only while it is resumed. Switching
  to another home tab ends the search, as in every other tab.

## Tests

`FeedRefreshStateTest`, `FeedViewModelTest` and `FeedLoadStatusStoreTest` cover
the rules above on the JVM with a virtual clock:

```sh
cd PipePipeClient
./gradlew testDebugUnitTest --tests '*local.feed*' -DskipFormatKtlint
```

To see a failing load on a debug build, stop the service during a refresh with
`am stopservice`.
