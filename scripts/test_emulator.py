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
"""Unit tests for scripts/emulator.py. They do not need an emulator."""

import argparse
import json
from pathlib import Path
import shlex
import tempfile
import unittest

import emulator

SCREEN = """<?xml version='1.0' encoding='UTF-8' standalone='yes' ?>
<hierarchy rotation="0">
  <node text="" resource-id="" content-desc="" clickable="false" bounds="[0,0][720,1280]">
    <node text="Start timer" resource-id="app:id/start" content-desc=""
      clickable="true" bounds="[100,200][300,240]" />
    <node text="" resource-id="app:id/vibrate" content-desc="Vibrate" clickable="true"
      checkable="true" checked="true" bounds="[0,300][100,400]" />
    <node text="Video" resource-id="app:id/title" content-desc=""
      clickable="false" bounds="[0,500][100,600]" />
    <node text="Video" resource-id="app:id/title" content-desc=""
      clickable="false" bounds="[0,600][100,700]" />
  </node>
</hierarchy>"""


class ScreenTest(unittest.TestCase):
    def setUp(self):
        self.nodes = emulator.parse_ui(SCREEN)

    def test_lists_only_useful_elements(self):
        self.assertEqual(4, len(self.nodes))
        self.assertEqual("200 220  id=start  text='Start timer'", str(self.nodes[0]))
        self.assertEqual("50 350  id=vibrate  desc='Vibrate'  checked", str(self.nodes[1]))

    def test_finds_by_id_text_and_description(self):
        for target in ("start", "start timer"):
            self.assertEqual((200, 220), emulator.find_node(self.nodes, target)[:2])
        self.assertEqual("vibrate", emulator.find_node(self.nodes, "VIBRATE").id)

    def test_refuses_missing_and_ambiguous_targets(self):
        with self.assertRaisesRegex(emulator.EmulatorError, "Nothing"):
            emulator.find_node(self.nodes, "stop")
        with self.assertRaisesRegex(emulator.EmulatorError, "50 550.*\n50 650"):
            emulator.find_node(self.nodes, "title")


class TestResultTest(unittest.TestCase):
    def test_needs_at_least_one_passed_test(self):
        self.assertTrue(emulator.tests_passed("Time: 1.2\n\nOK (1 test)\n"))
        self.assertTrue(emulator.tests_passed("OK (12 tests)"))
        for output in ("OK (0 tests)", "FAILURES!!!\nTests run: 2,  Failures: 1",
                       "INSTRUMENTATION_CODE: 0", ""):
            self.assertFalse(emulator.tests_passed(output))


class ApkTest(unittest.TestCase):
    def test_uses_the_apk_from_the_last_build(self):
        with tempfile.TemporaryDirectory() as name:
            directory = Path(name)
            with self.assertRaises(emulator.EmulatorError):
                emulator.built_apk(directory)
            (directory / "output-metadata.json").write_text(json.dumps({
                "applicationId": "app.debug", "elements": [{"outputFile": "new.apk"}]}))
            (directory / "old.apk").touch()
            self.assertEqual((directory / "new.apk", "app.debug"),
                             emulator.built_apk(directory))


class IsolationTest(unittest.TestCase):
    def test_adb_always_targets_the_emulator(self):
        state = Path("/state")
        self.assertEqual(["-s", emulator.SERIAL, "shell"],
                         emulator.adb_command(state, "shell")[1:])
        for option in (["-s", "phone", "shell"], ["-d", "shell"]):
            with self.assertRaisesRegex(emulator.EmulatorError, "always the target"):
                emulator.run_adb(state, argparse.Namespace(arguments=option))

    def test_ignores_a_reused_process_id(self):
        with tempfile.TemporaryDirectory() as name:
            state = Path(name)
            self.assertIsNone(emulator.running_pid(state))
            (state / "pid").write_text("1")
            self.assertIsNone(emulator.running_pid(state))

    def test_quotes_arguments_for_the_device(self):
        command = ["am", "-e", "url", "https://a.b/?v=1&t=2", "it's"]
        self.assertEqual(command, shlex.split(emulator.quote_for_device(command)))


if __name__ == "__main__":
    unittest.main()
