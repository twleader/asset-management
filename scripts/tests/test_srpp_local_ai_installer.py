"""Isolated LaunchAgent installer contract; never controls the real job."""
import contextlib
import importlib.util
import io
import json
import os
import pathlib
import plistlib
import subprocess
import sys
import tempfile
import unittest
from unittest import mock

ROOT = pathlib.Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location("isolated_srpp_ai_installer", ROOT / "scripts/install-srpp-local-ai-bridge.py")
installer = importlib.util.module_from_spec(spec)
sys.modules[spec.name] = installer
spec.loader.exec_module(installer)


class InstallerTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = pathlib.Path(self.temp.name).resolve()
        self.home = self.root / "home"
        self.home.mkdir()
        self.state = self.root / "state"
        self.target = self.home / "Library/LaunchAgents" / (installer.LABEL + ".plist")
        self.arguments = ["--install", "--source-root", str(ROOT), "--state-dir", str(self.state)]

    def tearDown(self):
        self.temp.cleanup()

    def existing_plist(self, changed=False):
        self.target.parent.mkdir(parents=True, exist_ok=True)
        config = installer.job_configuration(ROOT, self.state, pathlib.Path(sys.executable).resolve())
        if changed:
            config["ProgramArguments"][1] = "/old/scripts/srpp-local-ai-bridge.py"
            config["WorkingDirectory"] = "/old"
        self.target.write_bytes(plistlib.dumps(config))

    def invoke(self, outcomes, arguments=None):
        calls = []
        remaining = iter(outcomes)

        def run(argv, **kwargs):
            calls.append(argv[1])
            self.assertEqual({"capture_output": True, "timeout": installer.LAUNCHCTL_TIMEOUT}, kwargs)
            outcome = next(remaining)
            if isinstance(outcome, Exception):
                raise outcome
            return subprocess.CompletedProcess(argv, outcome, b"secret-stdout", b"secret-stderr")

        output = io.StringIO()
        with mock.patch.dict(os.environ, {"HOME": str(self.home)}), \
                mock.patch.object(installer.subprocess, "run", side_effect=run), \
                contextlib.redirect_stdout(output):
            status = installer.cli(arguments or self.arguments)
        self.assertNotIn("secret-stdout", output.getvalue())
        self.assertNotIn("secret-stderr", output.getvalue())
        return status, json.loads(output.getvalue()), calls

    def test_new_install_bootstraps_once_then_reads_back(self):
        status, result, calls = self.invoke([0, 0])
        self.assertEqual((0, "INSTALLED", True), (status, result["mode"], result["jobLoaded"]))
        self.assertEqual(["bootstrap", "print"], calls)

    def test_changed_plist_boots_out_then_bootstraps_without_kickstart(self):
        self.existing_plist(changed=True)
        status, result, calls = self.invoke([0, 0, 0])
        self.assertEqual((0, "INSTALLED"), (status, result["mode"]))
        self.assertEqual(["bootout", "bootstrap", "print"], calls)

    def test_unchanged_loaded_job_is_kickstarted_and_state_is_preserved(self):
        self.invoke([0, 0])
        token = (self.state / "bridge.token").read_bytes()
        registry = (self.state / "registry.json").read_bytes()
        status, result, calls = self.invoke([0, 0, 0])
        self.assertEqual((0, "INSTALLED"), (status, result["mode"]))
        self.assertEqual(["print", "kickstart", "print"], calls)
        self.assertEqual(token, (self.state / "bridge.token").read_bytes())
        self.assertEqual(registry, (self.state / "registry.json").read_bytes())

    def test_unchanged_unloaded_job_bootstraps_without_kickstart(self):
        self.existing_plist()
        for missing in (3, 113):
            with self.subTest(missing=missing):
                status, result, calls = self.invoke([missing, 0, 0])
                self.assertEqual((0, "INSTALLED"), (status, result["mode"]))
                self.assertEqual(["print", "bootstrap", "print"], calls)

    def test_failed_launchctl_returns_only_safe_operation_and_exit_code(self):
        scenarios = [
            ("changed", [5], "JOB_STOP_FAILED", "bootout", ["bootout"]),
            ("new", [5], "JOB_START_FAILED", "bootstrap", ["bootstrap"]),
            ("unchanged", [5], "JOB_READBACK_FAILED", "status", ["print"]),
            ("unchanged", [0, 5], "JOB_RESTART_FAILED", "kickstart", ["print", "kickstart"]),
            ("new", [0, 5], "JOB_READBACK_FAILED", "readback", ["bootstrap", "print"]),
            ("unchanged", [0, 0, 5], "JOB_READBACK_FAILED", "readback", ["print", "kickstart", "print"]),
        ]
        for kind, outcomes, code, operation, expected_calls in scenarios:
            with self.subTest(kind=kind, operation=operation):
                if self.target.exists():
                    self.target.unlink()
                if kind != "new":
                    self.existing_plist(changed=kind == "changed")
                status, result, calls = self.invoke(outcomes)
                self.assertEqual(1, status)
                self.assertEqual({"mode": "UNAVAILABLE", "code": code, "operation": operation, "exitCode": 5}, result)
                self.assertEqual(expected_calls, calls)

    def test_timeout_and_os_error_are_classified_without_process_output(self):
        for error, expected in ((subprocess.TimeoutExpired(["launchctl"], 30, output=b"secret-stdout"), 124),
                                (OSError("secret-stderr"), 127)):
            with self.subTest(expected=expected):
                if self.target.exists():
                    self.target.unlink()
                status, result, calls = self.invoke([error])
                self.assertEqual(1, status)
                self.assertEqual({"mode": "UNAVAILABLE", "code": "JOB_START_FAILED",
                                  "operation": "bootstrap", "exitCode": expected}, result)
                self.assertEqual(["bootstrap"], calls)


if __name__ == "__main__":
    unittest.main()
