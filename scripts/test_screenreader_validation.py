"""No real process, simulator, build, or host lock is needed for these checks."""
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import safe_ios_validation as guard
from test_safe_ios_validation import UDID, good_sample

FLAG = "JERREADER_ALLOW_SCREENREADER_SIMULATOR"
PHONE = "platform=iOS Simulator,id=" + UDID
ANDROID = "platform=Android,serial=emulator-5580,avd=JerreaderQA_API35_20261007"
EXTERNAL = dict(name="Screenreader QA 251 New", udid="A" * 36, state="Booted")
WORK = ("100 2 100 xcodebuild xcodebuild test-without-building -xctestrun /tmp/ScreenTranslate_iphonesimulator.xctestrun\n"
        "101 2 101 swift-frontend swift-frontend -c /tmp/读屏翻译/sim/Build/Source.swift\n"
        "102 2 102 xcodebuild xcodebuild -project ScreenTranslate.xcodeproj build-for-testing")


def device(mode="ui-test", **extra):
    env = {"JERREADER_ALLOW_SIMULATOR": "1", FLAG: "1",
           "JERREADER_SIMULATOR_DESTINATION": ANDROID if mode == "android-test" else PHONE, **extra}
    return guard.Supervisor(guard.options([mode], env), Path("/fixture/Xcode"), env)


class ScreenreaderCoexistence(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.folder = Path(folder.name)
        for stub in (patch.object(guard, "health", return_value=good_sample()),
                     patch.object(guard, "read", return_value=WORK)):
            stub.start()
            self.addCleanup(stub.stop)
        self.phone = dict(udid=UDID, state="Shutdown", name="Jerreader iPhone 15 Pro Max")

    def test_scoped_to_a_single_unpaired_and_monitored_device_test(self):
        self.assertFalse(guard.options(["build"], {})["allow_screenreader"])
        for mode in ("doctor", "build", "host-test", "analyze", "android"):
            with self.subTest(mode=mode), self.assertRaises(guard.SafetyError):
                guard.options([mode], {FLAG: "1"})
        for mode in ("test", "ui-test", "android-test"):
            for extra in ({FLAG: "yes"}, {"JERREADER_PAIRED_DEVICES": "1"},
                          {"JERREADER_SESSION_ALLOW_EXTERNAL_ACTIVITY": "1"}, {"JERREADER_ALLOW_SIMULATOR": "0"}):
                with self.subTest(mode=mode, extra=extra), self.assertRaises(guard.SafetyError):
                    device(mode, **extra)

    def test_only_one_named_screenreader_may_run_alongside_our_device(self):
        for mode in ("test", "ui-test", "android-test"):
            run = device(mode)
            run.logdir = self.folder
            with patch.object(run, "devices", return_value=[self.phone, EXTERNAL]):
                self.assertIsNone(run.admission("queue"))
                run.preflight()
                run.check("runtime", group=888)
                self.assertFalse(run.owned_groups & {100, 101, 102})
                self.assertIsNone(run.owned_simulator)
            other = dict(EXTERNAL, name="Screenreader Older", udid="B" * 36, state="Booting")
            for extras in ([EXTERNAL, other], [dict(other, name="Unknown")], [dict(other, name="NotScreenreader")],
                           [dict(udid="B" * 36, state="Booted")]):
                with self.subTest(mode=mode, extra=extras), patch.object(run, "devices", return_value=[self.phone]+extras):
                    self.assertIn("simulator", run.admission("queue"))
                    with self.assertRaisesRegex(guard.SafetyError, "simulator"):
                        run.preflight()

    def test_off_by_default_even_when_other_compilation_is_allowed(self):
        for value in ("0", "1"):
            run = device(**{FLAG: "0", "JERREADER_ALLOW_EXTERNAL_COMPILE": value})
            with patch.object(run, "devices", return_value=[self.phone, EXTERNAL]):
                self.assertIn("compiler", run.admission("queue"))
                with patch.object(guard, "read", return_value=""):
                    self.assertIn("simulator", run.admission("queue"))

    def test_only_recognizable_work_and_no_inherited_ownership(self):
        for command in ("-project /src/ScreenTranslate.xcodeproj test", "-workspace Screenreader.xcworkspace build",
                        "-derivedDataPath /fixture/读屏翻译/sim test-without-building",
                        "-xctestrun /tmp/DerivedData/Screenreader-abc/Build/Products/Test.xctestrun test-without-building"):
            self.assertTrue(guard.screenreader_worker("xcodebuild", "xcodebuild " + command), command)
        for process in ("xcodebuild xcodebuild -project Other.xcodeproj -derivedDataPath /tmp/读屏翻译/sim test",
                        "xcodebuild xcodebuild -project ScreenTranslateClone.xcodeproj test",
                        "xcodebuild xcodebuild -resultBundlePath /tmp/ScreenreaderBuilds/test test",
                        "xcodebuild xcodebuild -xctestrun /tmp/FakeScreenreader.xctestrun test-without-building",
                        "xcodebuild xcodebuild -project ScreenTranslate.xcodeproj archive",
                        "xcodebuild xcodebuild test", "xcodebuild xcodebuild -scheme ScreenTranslate test",
                        "swiftc swiftc -module-name Other", "swift-frontend swift-frontend -interpret /tmp/读屏翻译/sim/a.swift",
                        "java java GradleWrapperMain assemble", "qemu-system-x86_64 emulator -port 5580"):
            with self.subTest(process=process), patch.object(guard, "read", return_value=WORK+"\n130 2 130 "+process):
                self.assertIsNotNone(guard.foreign_reason(allow_screenreader=True))

    def test_never_select_or_claim_a_screenreader_device(self):
        run = device()
        bad = dict(EXTERNAL, udid=UDID)
        with self.assertRaises(guard.SafetyError):
            run.validate_destination([bad])
        with patch.object(guard, "read_simulator_lease", return_value=dict(udid=UDID, expires=1e12)), \
                patch.object(guard, "drop_simulator_lease"), patch.object(run, "devices", return_value=[bad]), \
                patch.object(guard, "shut_down_kept_simulator") as stop:
            run.claim_kept_simulator()
            self.assertIsNone(run.owned_simulator)
            stop.assert_not_called()

    def test_second_guest_stops_running_command_without_claiming_it(self):
        for mode in ("test", "ui-test", "android-test"):
            run = device(mode, JERREADER_ALLOW_EXTERNAL_COMPILE="0" if mode == "android-test" else "1")
            run.logdir = self.folder
            run.owned_simulator = run.opts["udid"]
            live = [EXTERNAL] + ([dict(self.phone, state="Booted")] if mode != "android-test" else [])
            with patch.object(run, "devices", side_effect=[live, live+[dict(EXTERNAL, udid="C"*36)]]), \
                    patch.object(guard.time, "monotonic") as now:
                now.return_value = 101
                run.check("running")
                now.return_value = 106
                with self.assertRaisesRegex(guard.SafetyError, "simulator"):
                    run.check("running")
                self.assertEqual(run.owned_simulator, run.opts["udid"])
