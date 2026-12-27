"""Offline admission, ownership and runtime checks for the Moji exception."""
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import safe_ios_validation as guard
from test_safe_ios_validation import UDID, good_sample

FLAG = "JERREADER_ALLOW_MOJI_SIMULATOR"
PHONE = "platform=iOS Simulator,id=" + UDID
ANDROID = "platform=Android,serial=emulator-5580,avd=JerreaderQA_API35_20261007"
OUR = dict(name="Jerreader iPhone 15 Pro Max", udid=UDID, state="Shutdown")
OTHER = dict(name="iPhone 17 Pro", udid=guard.MOJI_PHONE, state="Booted")
SCREEN = dict(name="Screenreader QA", udid="B"*36, state="Booted")
IOS = ("101 1 101 xcodebuild xcodebuild test-without-building -xctestrun /tmp/Moji_iphonesimulator.xctestrun "
       "-destination platform=iOS Simulator,id=" + guard.MOJI_PHONE)
GUEST = ("201 1 201 qemu-system-x86_ /sdk/emulator/qemu/darwin-x86_64/qemu-system-x86_64-headless "
         "-avd Moji_API36 -port 5590 -no-window")
WATCHDOG = "202 201 201 emulator /sdk/emulator/emulator -kill 201 -sleep 20"


def device(mode="ui-test", **extra):
    env = {"JERREADER_ALLOW_SIMULATOR": "1", FLAG: "1",
           "JERREADER_SIMULATOR_DESTINATION": ANDROID if mode == "android-test" else PHONE, **extra}
    return guard.Supervisor(guard.options([mode], env), Path("/fixture/Xcode"), env)


class MojiCoexistence(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.folder = Path(folder.name)
        for stub in (patch.object(guard, "health", return_value=good_sample()), patch.object(guard, "read", return_value="")):
            stub.start()
            self.addCleanup(stub.stop)

    def test_off_by_default_and_exclusive_to_monitored_device_tests(self):
        self.assertFalse(guard.options(["build"], {})["allow_moji"])
        for mode in ("doctor", "build", "build-for-testing", "host-test", "analyze", "android"):
            with self.subTest(mode=mode), self.assertRaises(guard.SafetyError):
                guard.options([mode], {FLAG: "1"})
        for mode in ("test", "ui-test", "android-test"):
            unapproved = device(mode, **{FLAG: "0"})
            with patch.object(unapproved, "devices", return_value=[OUR, OTHER]):
                self.assertIsNotNone(unapproved.admission("queue"))
            for extra in ({FLAG: "yes"}, {"JERREADER_PAIRED_DEVICES": "1"},
                          {"JERREADER_SESSION_ALLOW_EXTERNAL_ACTIVITY": "1"}, {"JERREADER_ALLOW_SIMULATOR": "0"},
                          {"JERREADER_ALLOW_SCREENREADER_SIMULATOR": "1"}):
                with self.subTest(mode=mode, extra=extra), self.assertRaises(guard.SafetyError):
                    device(mode, **extra)
        with self.assertRaises(guard.SafetyError):
            device("android-test", JERREADER_ALLOW_EXTERNAL_COMPILE="1")

    def test_accept_only_the_exact_phone_or_the_exact_avd_with_its_own_watchdog(self):
        for mode in ("test", "ui-test", "android-test"):
            run = device(mode, JERREADER_ALLOW_EXTERNAL_COMPILE="0" if mode == "android-test" else "1")
            run.logdir = self.folder
            for rows, devices in ((IOS, [OUR, OTHER]), ("", [OUR, OTHER]), (GUEST, [OUR]),
                                  (GUEST + "\n" + WATCHDOG, [OUR])):
                with self.subTest(mode=mode, rows=rows), patch.object(guard, "read", return_value=rows), \
                        patch.object(run, "devices", return_value=devices):
                    self.assertIsNone(run.admission("queue"))
                    run.preflight()
                    run.check("running", group=888)
                    self.assertFalse(run.owned_groups & {101, 201, 202})
                    self.assertIsNone(run.owned_simulator)

    def test_second_or_unrecognized_guest_blocks_preflight_and_stops_running_job(self):
        for mode in ("test", "ui-test", "android-test"):
            run = device(mode)
            run.logdir = self.folder
            for rows, devices in ((GUEST, [OTHER]), (GUEST + "\n" + IOS, []), ("", [OTHER, SCREEN]),
                                  ("", [dict(OTHER, udid="A"*36)]), ("", [dict(OTHER, name="Other")]),
                                  (IOS, [SCREEN]), (GUEST, [SCREEN]), ("", [dict(SCREEN, state="Booting")])):
                with self.subTest(mode=mode, rows=rows), patch.object(guard, "read", return_value=rows), \
                        patch.object(run, "devices", return_value=[OUR] + devices):
                    self.assertIsNotNone(run.admission("queue"))
                    with self.assertRaises(guard.SafetyError):
                        run.preflight()
                    with self.assertRaises(guard.SafetyError):
                        run.check("running", group=888)

    def test_ambiguous_or_unapproved_processes_remain_conflicts(self):
        run = device(JERREADER_ALLOW_EXTERNAL_COMPILE="1")
        for row in (GUEST.replace("5590", "5580"), GUEST.replace("Moji_API36", "Moji_API360"),
                    GUEST + " -port 5590", GUEST + " -ports 5580,5581", GUEST + " -avd Other",
                    GUEST + "\n" + GUEST.replace("201", "203"), WATCHDOG, GUEST + "\n" + WATCHDOG.replace("kill 201", "kill 301"),
                    IOS.replace("Moji_", "Other_"), IOS.replace(guard.MOJI_PHONE, UDID), IOS + " -destination id=" + UDID,
                    IOS + " -project Other.xcodeproj", IOS + " archive", "301 1 301 xcodebuild xcodebuild test",
                    "302 1 302 java java " + "Gradle" + "WrapperMain assemble"):
            with self.subTest(row=row), patch.object(guard, "read", return_value=row), \
                    patch.object(run, "devices", return_value=[OUR]):
                self.assertIsNotNone(run.admission("queue"))
                with self.assertRaises(guard.SafetyError):
                    run.check("running")

    def test_second_lane_appearing_after_admission_never_changes_ownership(self):
        run = device()
        run.logdir = self.folder
        run.owned_simulator = UDID
        with patch.object(guard, "read", side_effect=["", GUEST]), \
                patch.object(run, "devices", return_value=[dict(OUR, state="Booted"), OTHER]):
            run.check("running")
            with self.assertRaisesRegex(guard.SafetyError, "simulator"):
                run.check("running")
        self.assertEqual(run.owned_simulator, UDID)

    def test_no_cross_selection_or_lease_takeover(self):
        with self.assertRaises(guard.SafetyError):
            device(JERREADER_SIMULATOR_DESTINATION="platform=iOS Simulator,id=" + guard.MOJI_PHONE)
        with self.assertRaises(guard.SafetyError):
            device("android-test", JERREADER_SIMULATOR_DESTINATION=ANDROID.replace("JerreaderQA_API35_20261007", "Moji_API36"))
        run = device()
        with self.assertRaises(guard.SafetyError):
            run.validate_destination([dict(OTHER, udid=UDID)])
        with patch.object(guard, "read_simulator_lease", return_value=dict(udid=guard.MOJI_PHONE, expires=1e12)), \
                patch.object(guard, "drop_simulator_lease"), patch.object(run, "devices", return_value=[OTHER]), \
                patch.object(guard, "shut_down_kept_simulator") as stop:
            run.claim_kept_simulator()
            self.assertIsNone(run.owned_simulator)
            stop.assert_not_called()
