---
name: pipepipe-emulator
description: >-
  Run NanoPipe in the repository's Android emulator with scripts/emulator.py:
  start and stop it, install the current worktree's build, read and tap the
  screen, take screenshots, and run the androidTest instrumentation tests. Use
  when a change should be seen working in the real app, not only compiled.
---

# PipePipe: Test in the Emulator

`./scripts/emulator.py` runs from any terminal; do not enter a Nix shell for it.
It uses its own Android SDK, adb server and virtual device, so it cannot reach a
phone or another emulator. Never use a plain `adb`; use `emulator.py adb`.

It needs x86_64 Linux with KVM. The first `start` downloads a few GB.

## Steps

Run these from the worktree under test:

```sh
./scripts/emulator.py status      # may already be in use, see below
./scripts/emulator.py start       # about a minute; --wipe erases its data
./scripts/emulator.py install     # builds this worktree, then installs it
./scripts/emulator.py adb shell am start -a android.intent.action.VIEW \
  -d "https://www.youtube.com/watch?v=aqz-KE-bpKQ" ca.bualy.pipepipefork.debug
./scripts/emulator.py ui          # what is on the screen, with coordinates
./scripts/emulator.py tap "Video player"   # by id, text or description, or X Y
./scripts/emulator.py tap "Just once"
./scripts/emulator.py screenshot  # prints the path of the PNG
./scripts/emulator.py adb logcat -d -b crash
./scripts/emulator.py stop
```

- **Shared**: all worktrees use the same emulator, and `install` replaces the app
  of the previous one. If it was already running, another session may be using
  it: ask the user before you install, wipe or stop.
- **Stop it when done** if you started it. It takes about 3 GB of memory. If
  `start` warns about memory, "isn't responding" dialogs are likely; they come
  from the machine, not from the app.
- **Reading the screen** can fail while a video is playing. Use a screenshot and
  tap coordinates instead.
- **Sound** is off. `start --window` shows a window and plays sound, for the user
  to try things by hand.

## Instrumentation tests

```sh
grep -rn "^package" PipePipeClient/app/src/androidTest
./scripts/emulator.py test \
  "org.schabi.newpipe.player.datasource.SabrPlaybackSmokeTest#demandHonorsFullServerBackoff"
```

Use the `package` line of the file for the class name; it can differ from the
directory. Pass test arguments with `--arg KEY=VALUE`. Some tests play real
videos, so they also fail when the network or YouTube does. They are not part of
`./scripts/check.sh` for that reason.

## Known issue: playback stops after a few seconds

Playback sometimes stops shortly after it starts, around the time Android's media
controls connect to `PlayerServiceForAuto`. The cause is not known yet. If it is
in the way of testing something else, turn that service off, and say so in your
report because it hides the bug:

```sh
./scripts/emulator.py adb shell su 0 pm disable \
  ca.bualy.pipepipefork.debug/org.schabi.newpipe.player.PlayerServiceForAuto
```

It stays off, also after `install`, until you run the same command with `enable`.

## Maintenance

- The Android version is set in `flake.nix` (`emulator-sdk`). Each version gets its
  own virtual device.
- Everything is in `.emulator/` of the root repository. To free the space, stop the
  emulator, delete that directory, and run `nix-collect-garbage`.
