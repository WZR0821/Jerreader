"""Offline fixtures for the single-command Apple device exception."""
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import safe_ios_validation as guard
from test_safe_ios_validation import UDID, good_sample

FLAG = "JERREADER_ALLOW_EXTERNAL_COMPILE"
PHONE = "platform=iOS Simulator,id=" + UDID
OTHER = "AAAAAAAA-AAAA-AAAA-AAAA-AAAAAAAAAAAA"
WORKERS = ("121 2 99 swift-frontend swift-frontend -frontend -c /elsewhere/measure.swift\n"
           "122 2 99 swiftc swiftc -module-name Elsewhere\n"
           "123 2 99 xcodebuild xcodebuild -scheme Other build-for-testing")


def apple(mode="test", **extra):
    env = {"JERREADER_ALLOW_SIMULATOR": "1", "JERREADER_SIMULATOR_DESTINATION": PHONE,
           FLAG: "1", **extra}
    return guard.Supervisor(guard.options([mode], env), Path("/fixture/Xcode"), env)


class AppleExternalCompile(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.folder = Path(folder.name)
        for stub in (patch.object(guard.tempfile, "gettempdir", return_value=folder.name),
                     patch.object(guard, "health", return_value=good_sample())):
            stub.start()
            self.addCleanup(stub.stop)
        self.phone = dict(udid=UDID, state="Shutdown", name="Jerreader iPhone 15 Pro Max")
        self.other = dict(udid=OTHER, state="Booted", name="another project")

    def test_defaults_off_and_only_monitored_apple_tests_can_opt_in(self):
        self.assertFalse(guard.options(["build"], {})["allow_external_compile"])
        for mode in ("doctor", "build", "analyze", "host-test", "android", "android-test"):
            with self.subTest(mode=mode), self.assertRaises(guard.SafetyError):
                guard.options([mode], {FLAG: "1"})
        for extra in ({FLAG: "yes"}, {"JERREADER_PAIRED_DEVICES": "1"},
                      {"JERREADER_SESSION_ALLOW_EXTERNAL_ACTIVITY": "1"},
                      {"JERREADER_ALLOW_SIMULATOR": "0"}):
            with self.subTest(extra=extra), self.assertRaises(guard.SafetyError):
                apple(**extra)

    def test_compile_only_not_an_external_activity_exemption(self):
        with patch.object(guard, "read", return_value=WORKERS):
            self.assertIsNotNone(guard.foreign_reason())
            for mode in ("test", "ui-test"):
                run = apple(mode)
                self.assertFalse(run.opts["allow_external_activity"])
                with patch.object(run, "devices", return_value=[self.phone]):
                    self.assertIsNone(run.admission("queue"))
                    run.preflight()
                    run.check("running", group=888)
                    self.assertFalse({99, 121, 122, 123} & run.owned_groups)

    def test_explicit_xcode_build_only_and_test_actions_never_mix(self):
        for action in ("build", "build-for-testing"):
            args = "xcodebuild -workspace /elsewhere/Other.xcworkspace -scheme Other " + action
            self.assertTrue(guard.external_compile_only("xcodebuild", args))
            for test in ("test", "test-without-building"):
                self.assertFalse(guard.external_compile_only("xcodebuild", args + " " + test))

    def test_never_hide_device_actions_gradle_or_an_emulator(self):
        for process in ("xcodebuild xcodebuild test", "xcodebuild xcodebuild test-without-building",
                        "xcodebuild xcodebuild build test -scheme Other",
                        "xcodebuild xcodebuild -version test", "xcodebuild xcodebuild archive",
                        "xcodebuild xcodebuild -scheme Other -project " + str(guard.ROOT / "Jerreader.xcodeproj") + " build",
                        "swiftc swiftc -c " + str(guard.ROOT / "Jerreader/App/JerreaderApp.swift"),
                        "swift-frontend swift-frontend -interpret Other.swift", "xcodebuild xcodebuild -scheme Jerreader build",
                        "xcodebuild xcodebuild build archive", "xcodebuild xcodebuild -scheme Other",
                        "qemu-system-x86_64 emulator -port 5580", "java java GradleWrapperMain assemble"):
            run = apple("ui-test")
            with self.subTest(process=process), patch.object(guard, "read", return_value=WORKERS + "\n140 2 140 " + process), \
                    patch.object(run, "devices", return_value=[self.phone]):
                self.assertIsNotNone(run.admission("queue"))
                with self.assertRaises(guard.SafetyError):
                    run.check("running")

    def test_second_device_blocks_queue_preflight_boot_and_runtime(self):
        run = apple()
        run.logdir = self.folder
        devices = [self.phone, self.other]
        with patch.object(guard, "read", return_value=WORKERS), patch.object(run, "devices", return_value=devices):
            self.assertIn("simulator", run.admission("queue"))
            with self.assertRaisesRegex(guard.SafetyError, "simulator"):
                run.preflight()
            with patch.object(run, "wait_for_turn"), patch.object(run, "check"), \
                    patch.object(guard.subprocess, "Popen") as launch, self.assertRaises(guard.SafetyError):
                run.run("simulator-boot", ["fixture"])
            launch.assert_not_called()
            run.owned_simulator = UDID
            with self.assertRaisesRegex(guard.SafetyError, "simulator"):
                run.check("during")
            self.assertEqual(run.owned_simulator, UDID)

    def test_claim_only_after_final_inventory_and_before_launch(self):
        for enabled in ("0", "1"):
            run = apple(**{FLAG: enabled})
            run.logdir = self.folder
            owners = []
            with patch.object(run, "wait_for_turn"), patch.object(run, "check"), \
                    patch.object(run, "stop_group"), patch.object(guard.subprocess, "Popen") as launch, \
                    patch.object(run, "devices", side_effect=lambda: owners.append(run.owned_simulator) or [self.phone]):
                launch.return_value.poll.return_value = 0
                launch.return_value.returncode = 0
                run.run("simulator-boot", ["fixture"])
                launch.assert_called_once()
                self.assertEqual(owners, [None])
                self.assertEqual(run.owned_simulator, UDID)

    def test_monitor_every_five_seconds_even_when_compiler_is_allowed(self):
        run = apple()
        run.logdir = self.folder
        run.owned_simulator = UDID
        with patch.object(guard, "read", return_value=WORKERS), patch.object(guard.time, "monotonic") as now, \
                patch.object(run, "devices", side_effect=([self.phone], [self.phone, self.other])) as inventory:
            now.return_value = 100
            run.check("running")
            now.return_value = 104
            run.check("running")
            inventory.assert_called_once()
            now.return_value = 105
            with self.assertRaisesRegex(guard.SafetyError, "simulator"):
                run.check("running")

    def test_telemetry_failure_stops_instead_of_granting_permission(self):
        run = apple()
        with patch.object(guard, "read", side_effect=guard.MonitorUnavailable("ps")):
            with self.assertRaises(guard.MonitorUnavailable):
                run.check("running")
