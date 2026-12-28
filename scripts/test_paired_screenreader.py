"""No external device or real process is used for the one-round 251 exception."""
import os
from pathlib import Path
import tempfile
import time
import unittest
from unittest.mock import patch

import safe_ios_validation as guard
from test_safe_ios_validation import good_sample


FLAG = "JERREADER_PAIRED_SCREENREADER_251"
PHONE, PAD = guard.PAIR_251_TARGETS
QA = dict(udid=guard.QA_251, name=guard.QA_251_NAME, state="Booted")
AVD = "platform=Android,serial=emulator-5580,avd=" + guard.PAIRED_AVD
CONTROLLER = ("681 1 681 xcodebuild xcodebuild test-without-building "
              "-xctestrun /tmp/ScreenTranslate_iphonesimulator.xctestrun -destination id=" + guard.QA_251)


def apple(identifier=PHONE, state="Shutdown"):
    return dict(udid=identifier, name=guard.PAIR_251_TARGETS[identifier], state=state)


def runner(mode="ui-test", target=PHONE, **extra):
    destination = AVD if mode == "android-test" else "platform=iOS Simulator,id=" + target
    env = {FLAG: "1", "JERREADER_PAIRED_DEVICES": "1", "JERREADER_ALLOW_SIMULATOR": "1",
           "JERREADER_SIMULATOR_DESTINATION": destination, **extra}
    return guard.Supervisor(guard.options([mode], env), Path("/fixture/Xcode"), env)


class PairedScreenreaderVerification(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.folder = Path(temp.name)
        for stub in (patch.object(guard.tempfile, "gettempdir", return_value=temp.name),
                     patch.object(guard, "health", return_value=good_sample())):
            stub.start()
            self.addCleanup(stub.stop)

    def test_no_broad_or_implicit_opt_in(self):
        self.assertFalse(guard.options(["build"], {})["paired_screenreader"])
        ordinary = runner(**{FLAG: "0"})
        self.assertEqual(ordinary.unexpected_devices([QA]), [QA])
        with patch.object(guard, "read", return_value=CONTROLLER):
            self.assertIn("compiler", guard.foreign_reason())
        for mode in ("test", "ui-test", "android-test"):
            current = runner(mode)
            self.assertTrue(current.opts["paired_screenreader"])
            self.assertFalse(current.opts["allow_screenreader"])
            for key, val in ((FLAG, "true"), ("JERREADER_PAIRED_DEVICES", "0"),
                             ("JERREADER_ALLOW_SIMULATOR", "0"), ("JERREADER_ALLOW_MOJI_SIMULATOR", "1"),
                             ("JERREADER_ALLOW_SCREENREADER_SIMULATOR", "1"),
                             ("JERREADER_ALLOW_EXTERNAL_COMPILE", "1"),
                             ("JERREADER_SESSION_ALLOW_HIGH_LOAD", "1"),
                             ("JERREADER_SESSION_ALLOW_EXTERNAL_ACTIVITY", "1")):
                with self.subTest(mode=mode, key=key), self.assertRaises(guard.SafetyError):
                    runner(mode, **{key: val})
        for mode in ("build", "host-test", "analyze", "build-for-testing", "android", "doctor"):
            with self.assertRaises(guard.SafetyError):
                guard.options([mode], {"JERREADER_PAIRED_DEVICES": "1", FLAG: "1"})
        for invalid in (guard.QA_251, guard.MOJI_PHONE):
            with self.assertRaises(guard.SafetyError):
                runner(target=invalid)
        for changed in (dict(JERREADER_ANDROID_GUEST_CORES="4"),
                        dict(JERREADER_SIMULATOR_DESTINATION=AVD.replace("5580", "5582")),
                        dict(JERREADER_SIMULATOR_DESTINATION=AVD + "other")):
            with self.assertRaises(guard.SafetyError):
                runner("android-test", **changed)

    def test_name_id_and_ownership_checked_on_both_sides(self):
        for target in (PHONE, PAD):
            ios, android = runner(target=target), runner("android-test")
            ios.validate_destination([apple(target)])
            with self.assertRaises(guard.SafetyError):
                ios.validate_destination([dict(apple(target), name="Jerreader Other")])
            ios.owned_simulator = target
            with ios.lane_lock(), android.lane_lock():
                for current in (ios, android):
                    devices = [apple(target, "Booted"), QA]
                    self.assertFalse(current.unexpected_devices(devices))
                    self.assertFalse(current.unexpected_devices(devices[:1]))
                    for wrong in (dict(QA, name="Screenreader QA 251 New copy"), dict(QA, udid=guard.MOJI_PHONE),
                                  dict(udid=guard.QA_251, state="Booted"), dict(QA, name="Other", state="Booting")):
                        self.assertTrue(current.unexpected_devices([devices[0], wrong]))
                    self.assertTrue(current.unexpected_devices(devices + [apple(PAD if target == PHONE else PHONE, "Booted")]))
                    self.assertTrue(current.unexpected_devices([QA, dict(devices[0], name="Other")]))
                    with self.assertRaises(guard.SafetyError):
                        current.unexpected_devices([QA, QA])
            self.assertTrue(android.unexpected_devices([apple(target, "Booted"), QA]))

    def test_recheck_each_poll_including_after_boot(self):
        ios = runner()
        ios.logdir = self.folder
        with patch.object(guard, "read", return_value=CONTROLLER), patch.object(
                ios, "devices", return_value=[apple(), QA]) as inventory:
            self.assertIsNone(ios.admission("queue"))
            ios.preflight()
            ios.check("runtime", group=92)
            inventory.return_value = [apple(), dict(QA, udid=guard.MOJI_PHONE)]
            with self.assertRaisesRegex(guard.SafetyError, "simulator"):
                ios.check("runtime", group=92)
            self.assertNotIn(681, ios.owned_groups)
            self.assertIsNone(ios.owned_simulator)

    def test_never_take_external_device_from_a_lease(self):
        lease = dict(udid=guard.QA_251, pair_root=str(guard.ROOT), developer="/fixture", expires=time.time()+90)
        for mode in ("test", "android-test"):
            run = runner(mode)
            with patch.object(guard, "read_simulator_lease", return_value=lease), \
                 patch.object(guard, "drop_simulator_lease") as drop, \
                 patch.object(guard, "shut_down_kept_simulator") as shut, \
                 patch.object(run, "devices", return_value=[QA]):
                run.claim_kept_simulator()
                self.assertIsNone(run.owned_simulator)
                shut.assert_not_called()
                drop.assert_not_called()
                if mode == "android-test":
                    with self.assertRaises(guard.SafetyError):
                        run.unexpected_devices([QA])

    def test_single_known_build_and_precise_separate_test_target(self):
        build = "62 1 62 xcodebuild xcodebuild -project ScreenTranslate.xcodeproj build-for-testing"
        worker = "63 62 63 swift-frontend swift-frontend -c /tmp/读屏翻译/sim/Source.swift"
        existing = CONTROLLER.replace("-destination id=", "-destination platform=iOS Simulator,id=")
        for good in (CONTROLLER, existing, build + "\n" + worker, worker,
                     build + "\n" + worker + "\n" + existing, existing + "\n" + build):
            with patch.object(guard, "read", return_value=good):
                self.assertIsNone(guard.foreign_reason(paired_screenreader=True))
        for bad in (CONTROLLER.split(" -destination")[0], CONTROLLER + " -destination id=" + PHONE,
                    CONTROLLER + " -destination=id=" + PHONE, CONTROLLER.replace(guard.QA_251, PHONE),
                    CONTROLLER.replace("ScreenTranslate", "Other"), CONTROLLER + "\n" + existing,
                    existing.replace("test-without-building", "test") + "\n" + build,
                    build + "\n" + existing + " build", build + "\n" + existing + "\n" + CONTROLLER,
                    build + "\n" + build.replace("62", "64"), build + "\n71 1 71 java GradleWrapperMain",
                    build + "\n72 1 72 swiftc swiftc -c /other/Main.swift", build + "\n73 1 73 emulator emulator -port 5590",
                    worker + "\n80 1 80 xcodebuild xcodebuild -scheme Jerreader build"):
            with self.subTest(bad=bad), patch.object(guard, "read", return_value=bad):
                self.assertIsNotNone(guard.foreign_reason(paired_screenreader=True))

    def test_owned_android_process_still_needs_the_live_peer_lock(self):
        ios, android = runner(), runner("android-test")
        rows = (f"30 {os.getpid()} 30 python android_device_validation.py\n"
                "31 30 30 qemu-system-x86_ qemu -avd JerreaderQA_API35_20261007 -port 5580\n" + CONTROLLER)
        with patch.object(guard, "read", return_value=rows) as read, \
             patch.object(ios, "devices", return_value=[apple(), QA]):
            self.assertIn("emulator", ios.admission("alone"))
            with android.lane_lock():
                self.assertIsNone(ios.admission("paired"))
                ios.check("runtime", group=90)
                self.assertFalse({30, 31, 681} & ios.owned_groups)
                read.return_value = rows + "\n32 1 32 emulator emulator -port 5590"
                with self.assertRaisesRegex(guard.SafetyError, "emulator"):
                    ios.check("runtime", group=90)
            read.return_value = rows
            self.assertIn("emulator", ios.admission("after"))

    def test_monitor_failure_and_memory_still_fail_closed(self):
        with patch.object(guard, "read", side_effect=guard.MonitorUnavailable("missing ps")) as read:
            with self.assertRaises(guard.MonitorUnavailable):
                runner().check("runtime", group=450)
            read.assert_called_once()
        self.assertEqual(guard.MONITOR_COMMAND_TIMEOUT, 30)
        with patch.object(guard, "health", return_value=dict(good_sample(), memory_free=14)):
            with self.assertRaisesRegex(guard.SafetyError, "memory"):
                runner().check("runtime", group=450)
