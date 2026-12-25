#!/usr/bin/env python3
# Copyright (C) 2026 PipePipe Contributors
#
# This program is free software: you can redistribute it and/or modify
# it under the terms of the GNU General Public License as published by
# the Free Software Foundation, either version 3 of the License, or
# (at your option) any later version.
#
# This program is distributed in the hope that it will be useful,
# but WITHOUT ANY WARRANTY; without even the implied warranty of
# MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
# GNU General Public License for more details.
#
# You should have received a copy of the GNU General Public License
# along with this program.  If not, see <https://www.gnu.org/licenses/>.
"""
scripts/emulator.py: Run the app in a disposable Android emulator.

Works from any terminal; there is no shell to enter. The emulator, its adb
server and its virtual device are separate from everything else on the machine,
so nothing here can reach a phone or another emulator. All worktrees share the
one emulator, whose state lives in .emulator/ of the root repository.
"""

import argparse
import contextlib
import fcntl
import json
import os
from pathlib import Path
import re
import signal
import subprocess
import sys
import time
from typing import Dict, Iterator, List, NamedTuple, Optional, Tuple
import xml.etree.ElementTree as ElementTree

ROOT_DIR = Path(__file__).resolve().parent.parent
CLIENT_DIR = ROOT_DIR / "PipePipeClient"
APK_DIR = CLIENT_DIR / "app/build/outputs/apk"

# Above the ports adb servers scan by default (up to 5585), so that the
# regular adb server of the user does not pick this emulator up.
EMULATOR_PORT = 5600
ADB_SERVER_PORT = 5038
SERIAL = f"emulator-{EMULATOR_PORT}"
AVD_PREFIX = "nanopipe-api"
BOOT_TIMEOUT = 300
# What the emulator takes, roughly. With less, the machine starts swapping and
# apps in the emulator stop responding.
NEEDED_MEMORY_MB = 3000
UI_DUMP = "/data/local/tmp/nanopipe-ui.xml"


class EmulatorError(Exception):
    """An expected failure, shown without a traceback."""


class Node(NamedTuple):
    """An element on the screen, with the coordinates of its center."""

    x: int
    y: int
    id: str
    text: str
    description: str
    checked: Optional[bool]

    def __str__(self) -> str:
        parts = [f"{self.x} {self.y}"]
        if self.id:
            parts.append(f"id={self.id}")
        if self.text:
            parts.append(f"text={self.text!r}")
        if self.description:
            parts.append(f"desc={self.description!r}")
        if self.checked is not None:
            parts.append("checked" if self.checked else "unchecked")
        return "  ".join(parts)


# --- State and environment ---


def state_dir() -> Path:
    """Return .emulator/ of the root repository, also from a worktree."""
    common_dir = subprocess.run(
        ["git", "rev-parse", "--path-format=absolute", "--git-common-dir"],
        cwd=ROOT_DIR, check=True, capture_output=True, text=True).stdout.strip()
    return Path(common_dir).parent / ".emulator"


def sdk_dir(state: Path) -> Path:
    return state / "sdk/libexec/android-sdk"


def tool_env(state: Path) -> Dict[str, str]:
    sdk = str(sdk_dir(state))
    return {
        **os.environ,
        "ANDROID_HOME": sdk,
        "ANDROID_SDK_ROOT": sdk,
        "ANDROID_USER_HOME": str(state / "home"),
        "ANDROID_AVD_HOME": str(state / "avd"),
        "ANDROID_ADB_SERVER_PORT": str(ADB_SERVER_PORT),
        # Leave phones on USB or Wi-Fi to the regular adb server.
        "ADB_USB": "0",
        "ADB_MDNS_AUTO_CONNECT": "0",
        # Find the emulator again if this adb server was restarted.
        "ADB_LOCAL_TRANSPORT_MAX_PORT": str(EMULATOR_PORT + 1),
    }


def running_pid(state: Path) -> Optional[int]:
    """Return the emulator's process id, ignoring reused ids."""
    try:
        pid = int((state / "pid").read_text())
        arguments = Path(f"/proc/{pid}/cmdline").read_bytes().split(b"\0")
    except (OSError, ValueError):
        return None
    if any(a.startswith(AVD_PREFIX.encode()) for a in arguments):
        return pid
    return None


@contextlib.contextmanager
def locked(state: Path) -> Iterator[None]:
    """Keep two sessions from starting or stopping at the same time."""
    state.mkdir(exist_ok=True)
    # Ignores itself, so that it is also ignored on branches that predate it.
    (state / ".gitignore").write_text("*\n", encoding="utf-8")
    with open(state / "lock", "w", encoding="utf-8") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        yield


# --- adb ---


def adb_command(state: Path, *arguments: str) -> List[str]:
    return [str(sdk_dir(state) / "platform-tools/adb"), "-s", SERIAL, *arguments]


def adb(state: Path, *arguments: str, check: bool = True,
        timeout: Optional[float] = None) -> bytes:
    result = subprocess.run(
        adb_command(state, *arguments), env=tool_env(state), check=False,
        stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
        stderr=subprocess.PIPE, timeout=timeout)
    if check and result.returncode != 0:
        output = (result.stderr or result.stdout).decode(errors="replace").strip()
        raise EmulatorError(f"adb {arguments[0]} failed: {output}")
    return result.stdout


def is_booted(state: Path) -> bool:
    with contextlib.suppress(subprocess.TimeoutExpired):
        return adb(state, "shell", "getprop", "sys.boot_completed",
                   check=False, timeout=10).strip() == b"1"
    return False


def require_running(state: Path) -> None:
    if running_pid(state) is None:
        raise EmulatorError("The emulator is not running. Start it with: "
                            "./scripts/emulator.py start")
    # It takes a moment to reconnect after the adb server was restarted.
    try:
        adb(state, "wait-for-device", timeout=30)
    except subprocess.TimeoutExpired:
        raise EmulatorError("The emulator does not respond. Restart it with stop "
                            "and start.") from None


# --- start and stop ---


def build_sdk(state: Path) -> None:
    if not (state / "sdk").exists():
        print("Getting the emulator. The first time downloads a few GB.")
    subprocess.run(
        ["nix", "build", f"{ROOT_DIR}#emulator-sdk", "--out-link", str(state / "sdk")],
        check=True)


def system_image(state: Path) -> Tuple[str, str]:
    """Return the API level and the SDK-relative path of the system image."""
    sdk = sdk_dir(state)
    images = list(sdk.glob("system-images/android-*/*/*"))
    if len(images) != 1:
        raise EmulatorError(f"Expected one system image, found {len(images)}")
    image = images[0].relative_to(sdk)
    return image.parts[1].removeprefix("android-"), str(image)


def create_avd(state: Path) -> str:
    """Create the virtual device unless it exists, and return its name."""
    api, image = system_image(state)
    name = AVD_PREFIX + api
    directory = state / "avd" / f"{name}.avd"
    directory.mkdir(parents=True, exist_ok=True)
    (state / "home").mkdir(exist_ok=True)
    (state / "avd" / f"{name}.ini").write_text(
        f"avd.ini.encoding=UTF-8\npath={directory}\ntarget=android-{api}\n",
        encoding="utf-8")
    config = directory / "config.ini"
    if not config.exists():
        _, _, tag, abi = Path(image).parts
        config.write_text(f"""\
abi.type={abi}
hw.cpu.arch={abi}
hw.cpu.ncore=4
hw.ramSize=2048
hw.lcd.width=720
hw.lcd.height=1280
hw.lcd.density=320
hw.accelerometer=yes
hw.keyboard=yes
image.sysdir.1={image}/
tag.id={tag}
disk.dataPartition.size=4G
""", encoding="utf-8")
    return name


def stop_emulator(state: Path) -> None:
    pid = running_pid(state)
    if pid is not None:
        with contextlib.suppress(subprocess.TimeoutExpired):
            adb(state, "emu", "kill", check=False, timeout=10)
        for attempt in range(60):
            if running_pid(state) is None:
                break
            if attempt == 40:
                os.kill(pid, signal.SIGTERM)
            time.sleep(0.5)
        else:
            raise EmulatorError(f"The emulator (process {pid}) does not stop")
    (state / "pid").unlink(missing_ok=True)
    if (state / "sdk").exists():
        adb(state, "kill-server", check=False)


def available_memory_mb() -> int:
    memory = Path("/proc/meminfo").read_text(encoding="ascii")
    return int(re.search(r"^MemAvailable:\s+(\d+) kB", memory, re.MULTILINE)[1]) // 1024


def start(state: Path, arguments: argparse.Namespace) -> None:
    if not os.access("/dev/kvm", os.R_OK | os.W_OK):
        raise EmulatorError("The emulator needs KVM, but /dev/kvm is not accessible")
    if arguments.window and not os.environ.get("DISPLAY"):
        raise EmulatorError("--window needs an X display (or XWayland), but DISPLAY is not set")
    with locked(state):
        if running_pid(state) is not None:
            if arguments.window or arguments.wipe:
                raise EmulatorError("Already running. Stop it first to use these options.")
            print("Already running." if is_booted(state) else "Already starting.")
            return
        available = available_memory_mb()
        if available < NEEDED_MEMORY_MB:
            print(f"WARNING: Only {available} MB of memory are free, so the emulator may "
                  "be very slow. Idle Gradle daemons are a common reason.")
        build_sdk(state)
        name = create_avd(state)
        command = [str(sdk_dir(state) / "emulator/emulator"), "-avd", name,
                   "-port", str(EMULATOR_PORT), "-no-snapshot", "-no-boot-anim"]
        if arguments.window:
            command += ["-gpu", "auto"]
        else:
            command += ["-no-window", "-no-audio", "-gpu", "swiftshader_indirect"]
        if arguments.wipe:
            command.append("-wipe-data")
        # Start the server first; one started by the emulator would keep its log open.
        adb(state, "start-server")
        log_path = state / "emulator.log"
        with open(log_path, "wb") as log:
            process = subprocess.Popen(
                command, env=tool_env(state), stdin=subprocess.DEVNULL,
                stdout=log, stderr=log, start_new_session=True)
        (state / "pid").write_text(str(process.pid))
        print("Starting the emulator...")
        deadline = time.monotonic() + BOOT_TIMEOUT
        try:
            while not is_booted(state):
                if process.poll() is not None:
                    tail = log_path.read_text(errors="replace").splitlines()[-15:]
                    raise EmulatorError("The emulator exited:\n" + "\n".join(tail))
                if time.monotonic() > deadline:
                    raise EmulatorError(f"Not booted after {BOOT_TIMEOUT} s, see {log_path}")
                time.sleep(1)
        except BaseException:
            if process.poll() is None:
                process.terminate()
                process.wait()
            stop_emulator(state)
            raise
    print("Running. Stop it with: ./scripts/emulator.py stop")


def stop(state: Path, _arguments: argparse.Namespace) -> None:
    with locked(state):
        was_running = running_pid(state) is not None
        stop_emulator(state)
    print("Stopped." if was_running else "Not running.")


def status(state: Path, _arguments: argparse.Namespace) -> None:
    if running_pid(state) is None:
        print("Not running.")
    else:
        print("Running." if is_booted(state) else "Starting.")


# --- Building, installing and testing ---


def gradle(*tasks: str) -> None:
    subprocess.run(
        ["nix", "develop", str(ROOT_DIR), "--command", "./gradlew", *tasks,
         "-DskipFormatKtlint"], cwd=CLIENT_DIR, check=True)


def built_apk(directory: Path) -> Tuple[Path, str]:
    """Return the APK Gradle built last into a directory, and its package."""
    try:
        metadata = json.loads((directory / "output-metadata.json").read_text())
    except FileNotFoundError:
        raise EmulatorError(f"No APK in {directory}; run without --no-build") from None
    return directory / metadata["elements"][0]["outputFile"], metadata["applicationId"]


def install_apk(state: Path, apk: Path) -> None:
    # Grant permissions, and allow going back to an older branch.
    adb(state, "install", "-r", "-g", "-d", "-t", str(apk))
    print(f"Installed {apk.name}")


def install(state: Path, arguments: argparse.Namespace) -> None:
    require_running(state)
    if arguments.apk:
        install_apk(state, arguments.apk)
        return
    if not arguments.no_build:
        gradle("assembleDebug")
    apk, package = built_apk(APK_DIR / "debug")
    install_apk(state, apk)
    print(f"Package: {package}")


def tests_passed(output: str) -> bool:
    """Read the result from the output; `am instrument` always exits with 0."""
    return re.search(r"^OK \([1-9]\d* tests?\)", output, re.MULTILINE) is not None


def test(state: Path, arguments: argparse.Namespace) -> None:
    require_running(state)
    if not arguments.no_build:
        gradle("assembleDebug", "assembleDebugAndroidTest")
    install_apk(state, built_apk(APK_DIR / "debug")[0])
    apk, package = built_apk(APK_DIR / "androidTest/debug")
    install_apk(state, apk)
    command = ["am", "instrument", "-w", "-e", "class", arguments.target]
    for argument in arguments.arg:
        key, separator, value = argument.partition("=")
        if not separator:
            raise EmulatorError(f"Expected KEY=VALUE, got {argument!r}")
        command += ["-e", key, value]
    command.append(f"{package}/androidx.test.runner.AndroidJUnitRunner")
    output = adb(state, "shell", quote_for_device(command)).decode(errors="replace")
    print(output.strip())
    if not tests_passed(output):
        raise EmulatorError("Tests failed, or none were run")


def quote_for_device(command: List[str]) -> str:
    """Quote for the shell on the device, which gets one joined string."""
    return " ".join("'" + part.replace("'", "'\\''") + "'" for part in command)


# --- Looking at and touching the screen ---


def screenshot(state: Path, arguments: argparse.Namespace) -> None:
    require_running(state)
    path = arguments.path or state / "screenshot.png"
    path.write_bytes(adb(state, "exec-out", "screencap", "-p"))
    print(path)


def parse_ui(xml: str) -> List[Node]:
    """Return the elements that can be read or tapped, from top to bottom."""
    nodes = []
    for element in ElementTree.fromstring(xml).iter("node"):
        bounds = re.findall(r"-?\d+", element.get("bounds", ""))
        text = element.get("text", "")
        description = element.get("content-desc", "")
        if len(bounds) != 4 or not (
                text or description or element.get("clickable") == "true"):
            continue
        left, top, right, bottom = map(int, bounds)
        nodes.append(Node(
            (left + right) // 2, (top + bottom) // 2,
            element.get("resource-id", "").rpartition("/")[2], text, description,
            element.get("checked") == "true"
            if element.get("checkable") == "true" else None))
    return nodes


def find_node(nodes: List[Node], target: str) -> Node:
    """Find one element by id, or else by its exact text or description."""
    wanted = target.casefold()
    matches = [n for n in nodes if n.id == target] or [
        n for n in nodes if wanted in (n.text.casefold(), n.description.casefold())]
    if not matches:
        raise EmulatorError(f"Nothing on the screen matches {target!r}")
    if len({(n.x, n.y) for n in matches}) > 1:
        raise EmulatorError(f"Several elements match {target!r}; tap one by its "
                            "coordinates:\n" + "\n".join(map(str, matches)))
    return matches[0]


def read_ui(state: Path) -> List[Node]:
    # The dump needs a moment without movement on the screen, so try again.
    for _ in range(3):
        output = adb(state, "shell", f"rm -f {UI_DUMP}; uiautomator dump {UI_DUMP} "
                     f">/dev/null 2>&1; cat {UI_DUMP} 2>/dev/null", check=False)
        if output.strip():
            return parse_ui(output.decode(errors="replace"))
    raise EmulatorError("The screen keeps changing, so its elements cannot be read. "
                        "Pause the video, or use a screenshot and tap coordinates.")


def ui(state: Path, _arguments: argparse.Namespace) -> None:
    require_running(state)
    print("\n".join(map(str, read_ui(state))))


def tap(state: Path, arguments: argparse.Namespace) -> None:
    require_running(state)
    target = arguments.target
    if len(target) == 2 and all(t.isdecimal() for t in target):
        x, y = target
    else:
        node = find_node(read_ui(state), " ".join(target))
        x, y = str(node.x), str(node.y)
        print(node)
    if arguments.long:
        adb(state, "shell", "input", "swipe", x, y, x, y, "1000")
    else:
        adb(state, "shell", "input", "tap", x, y)


def run_adb(state: Path, arguments: argparse.Namespace) -> None:
    if arguments.arguments[:1] and arguments.arguments[0].startswith("-"):
        raise EmulatorError("adb options are not allowed; the emulator is always the target")
    require_running(state)
    command = adb_command(state, *arguments.arguments)
    os.execve(command[0], command, tool_env(state))


# --- Command line ---


def create_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="./scripts/emulator.py",
        description="Run the app in a disposable Android emulator, from any terminal.")
    commands = parser.add_subparsers(dest="command", required=True, metavar="COMMAND")

    def add(name, function, description):
        command = commands.add_parser(name, help=description, description=description)
        command.set_defaults(function=function)
        return command

    command = add("start", start, "Start the emulator and wait until it is ready")
    command.add_argument("--window", action="store_true",
                         help="show a window and play sound, to use it by hand")
    command.add_argument("--wipe", action="store_true",
                         help="erase its apps and data first")
    add("stop", stop, "Stop the emulator")
    add("status", status, "Tell whether the emulator is running")
    command = add("install", install, "Build this worktree's debug app and install it")
    command.add_argument("apk", type=Path, nargs="?", help="install this APK instead")
    command.add_argument("--no-build", action="store_true",
                         help="install what was built last")
    command = add("test", test, "Build and run tests from app/src/androidTest")
    command.add_argument("target", metavar="CLASS[#METHOD]", help="fully qualified")
    command.add_argument("--arg", action="append", default=[], metavar="KEY=VALUE",
                         help="argument for the test, can be repeated")
    command.add_argument("--no-build", action="store_true", help="use what was built last")
    command = add("screenshot", screenshot, "Save a screenshot and print its path")
    command.add_argument("path", type=Path, nargs="?",
                         help="PNG file (default: .emulator/screenshot.png)")
    add("ui", ui, "List what is on the screen, with coordinates")
    command = add("tap", tap, "Tap an element by id, text or description, or at X Y")
    command.add_argument("--long", action="store_true", help="long press")
    command.add_argument("target", nargs="+", metavar="TARGET")
    command = add("adb", run_adb, "Run any adb command on the emulator")
    command.add_argument("arguments", nargs=argparse.REMAINDER)
    return parser


def main() -> int:
    arguments = create_parser().parse_args()
    try:
        arguments.function(state_dir(), arguments)
    except EmulatorError as error:
        print(f"ERROR: {error}", file=sys.stderr)
        return 1
    except subprocess.CalledProcessError as error:
        print(f"ERROR: {error.cmd[0]} failed", file=sys.stderr)
        return 1
    except KeyboardInterrupt:
        return 130
    return 0


if __name__ == "__main__":
    sys.exit(main())
