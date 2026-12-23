"""No builds or devices. Exercise both sides of the single-command exception."""
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import safe_ios_validation as guard
from test_safe_ios_validation import UDID, good_sample

ANDROID = "platform=Android,serial=emulator-5580,avd=JerreaderQA_API35_20261007"
PHONE = "platform=iOS Simulator,id=" + UDID
OTHER = "AAAAAAAA-AAAA-AAAA-AAAA-AAAAAAAAAAAA"


def supervisor(mode, **changes):
    env = dict(JERREADER_ALLOW_SIMULATOR="1", JERREADER_PAIRED_DEVICES="1",
               JERREADER_SIMULATOR_DESTINATION=ANDROID if mode == "android-test" else PHONE)
    env.update(changes)
    return guard.Supervisor(guard.options([mode], env), Path("/fixture/Xcode"), env)


class PairedDevices(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.directory = folder.name
        for stub in (patch.object(guard.tempfile, "gettempdir", return_value=folder.name),
                     patch.object(guard, "health", return_value=good_sample())):
            stub.start()
            self.addCleanup(stub.stop)

    def test_pairing_is_explicit_narrow_and_keeps_approval_and_two_cores(self):
        self.assertFalse(guard.options(["build"], {})["paired"])
        for mode in ("build", "analyze", "test", "ui-test", "host-test", "android-test"):
            self.assertTrue(supervisor(mode).opts["paired"])
        for config in [dict(JERREADER_PAIRED_DEVICES="yes"), dict(JERREADER_ALLOW_SIMULATOR="0"),
                       dict(JERREADER_ANDROID_GUEST_CORES="4"), dict(JERREADER_SESSION_ALLOW_EXTERNAL_ACTIVITY="1"),
                       dict(JERREADER_SIMULATOR_DESTINATION=ANDROID + "extra")]:
            with self.assertRaises(guard.SafetyError):
                supervisor("android-test", **config)
        with self.assertRaises(guard.SafetyError):
            supervisor("android")

    def test_only_paired_android_can_overlap_paired_apple_and_does_not_touch_lease(self):
        phone, guest = supervisor("test"), supervisor("android-test")
        with guest.lane_lock():
            with self.assertRaises(guard.SafetyError), supervisor("android-test").lane_lock():
                self.fail()
            for mode in ("android", "android-test", "build"):
                with self.assertRaises(guard.SafetyError), supervisor(mode, JERREADER_PAIRED_DEVICES="0").lane_lock():
                    self.fail()
            with phone.lane_lock():
                with self.assertRaises(guard.SafetyError), supervisor("host-test").lane_lock():
                    self.fail()
                with patch.object(guard, "drop_simulator_lease") as drop:
                    guest.claim_kept_simulator()
                    drop.assert_not_called()
                self.assertIsNone(guest.owned_simulator)
        with supervisor("build", JERREADER_PAIRED_DEVICES="0").lane_lock():
            with self.assertRaises(guard.SafetyError), guest.lane_lock():
                self.fail()

    def test_apple_only_exempts_the_managed_guest_and_never_owns_it(self):
        phone, guest = supervisor("ui-test"), supervisor("android-test")
        row = f"30 {os.getpid()} 30 python android_device_validation.py\n31 30 30 qemu-system-x86_ qemu -avd JerreaderQA_API35_20261007 -port 5580"
        with patch.object(guard, "read", return_value=row) as read, patch.object(phone, "devices", return_value=[
                dict(udid=UDID, state="Shutdown", name="Jerreader iPhone 15 Pro Max")]):
            self.assertIn("emulator", phone.admission("before"))
            with guest.lane_lock():
                self.assertIsNone(phone.admission("paired"))
                phone.check("during", group=55)
                self.assertNotIn(30, phone.owned_groups)
                for bad in (row.replace("5580", "55800"), row.replace("5580", "5582"),
                            row.replace("JerreaderQA", "different"), row.replace(f"30 {os.getpid()} ", "30 1 "),
                            row + "\n40 1 40 emulator emulator -port 5580"):
                    read.return_value = bad
                    self.assertIn("emulator", phone.admission("queue"))
                    with self.assertRaises(guard.SafetyError):
                        phone.check("during", group=55)
            read.return_value = row
            self.assertIn("emulator", phone.admission("after"))

    def test_only_the_exact_exit_watchdog_of_the_known_qa_guest_is_part_of_that_guest(self):
        peer = dict(mode="android-test", pid=10)
        parent = ("30 10 30 python android_device_validation.py\n"
                  "31 30 30 qemu-system-x86_ /sdk/emulator/qemu/darwin-x86_64/qemu-system-x86_64-headless "
                  "-avd JerreaderQA_API35_20261007 -port 5580\n")
        waiter = "32 31 30 emulator /sdk/emulator/emulator -kill 31 -sleep 20"
        rows = parent + waiter

        def conflict(data, owner=peer):
            return guard.foreign_work(guard.external_processes(guard.without_peer(data, owner), None))

        self.assertIsNone(conflict(rows))
        self.assertIsNone(conflict(waiter + "\n" + parent))
        self.assertIn("emulator", conflict(rows, None))
        for bad in (waiter, rows.replace("5580", "5582"), rows.replace("JerreaderQA", "other"),
                    rows.replace("32 31 30", "32 30 30"), rows.replace("32 31 30", "32 31 32"),
                    rows.replace("kill 31", "kill 32"), rows.replace("sleep 20", "sleep 30"),
                    rows.replace("/sdk/emulator/emulator", "/other/emulator/emulator"),
                    rows.replace("30 10 30", "30 1 30"), rows + " -avd Another",
                    rows + "\n33 31 30 emulator /sdk/emulator/emulator -port 5582"):
            with self.subTest(row=bad):
                self.assertIn("emulator", conflict(bad))


    def test_android_only_exempts_live_apple_children_and_its_one_claimed_device(self):
        phone, guest = supervisor("test"), supervisor("android-test")
        row = f"40 {os.getpid()} 40 xcodebuild xcodebuild -project Jerreader.xcodeproj"
        active = [dict(udid=UDID, state="Booted")]
        with patch.object(guard, "read", return_value=row) as read, patch.object(guest, "devices", return_value=active):
            self.assertIn("build", guest.admission("before"))
            with phone.lane_lock():
                self.assertIn("active", guest.admission("not-yet-ours"))
                phone.owned_simulator = UDID
                phone.publish_pair()
                self.assertIsNone(guest.admission("paired"))
                guest.preflight()
                self.assertIsNone(guest.owned_simulator)
                active.append(dict(udid=OTHER, state="Booting"))
                self.assertIn("active", guest.admission("queue"))
                with self.assertRaises(guard.SafetyError):
                    guest.preflight()
                active.pop()
                read.return_value = row + f"\n43 1 43 swift-frontend swift-frontend -I {phone.data}/SafeDerivedData/Build"
                self.assertIsNone(guest.admission("workers"))
                for extra in ("41 1 41 xcodebuild xcodebuild -project Jerreader.xcodeproj",
                              "42 1 42 swiftc swiftc -I /another/Build",
                              "43 1 43 java java org.gradle.launcher.GradleMain",
                              "44 1 44 emulator emulator -port 5580"):
                    read.return_value = row + "\n" + extra
                    self.assertIsNotNone(guest.admission("queue"))
                    with self.assertRaises(guard.SafetyError):
                        guest.check("during", group=50)
            read.return_value = row
            self.assertIn("build", guest.admission("after"))

    def test_second_ios_device_blocks_boot_reuse_and_runtime(self):
        phone = supervisor("test")
        devices = [dict(udid=UDID, state="Shutdown", name="Jerreader iPhone 15 Pro Max"),
                   dict(udid=OTHER, state="Booted", name="another project")]
        with patch.object(guard, "read", return_value=""), patch.object(phone, "devices", return_value=devices):
            self.assertIn("active", phone.admission("queue"))
            with self.assertRaises(guard.SafetyError):
                phone.preflight()
            phone.owned_simulator = UDID
            phone.logdir = Path(self.directory)
            with self.assertRaises(guard.SafetyError):
                phone.check("during")
            devices.pop()
            devices[0]["name"] = "Other iPhone"
            with self.assertRaises(guard.SafetyError):
                phone.admission("wrong-target")

    def test_late_boot_by_another_project_is_not_claimed(self):
        phone = supervisor("test")
        phone.logdir = Path(self.directory)
        with patch.object(phone, "wait_for_turn"), patch.object(phone, "check"), \
             patch.object(phone, "devices", return_value=[dict(udid=UDID, state="Booted")]), \
             patch.object(guard.subprocess, "Popen") as launch:
            with self.assertRaises(guard.SafetyError):
                phone.run("simulator-boot", ["fixture"])
            launch.assert_not_called()
            self.assertIsNone(phone.owned_simulator)

    def test_android_ignores_only_our_paired_lease_and_never_consumes_it(self):
        guest = supervisor("android-test")
        devices = [dict(udid=UDID, state="Booted")]
        for paired in (True, False):
            guard.write_simulator_lease(UDID, guard.time.time() + 300, "/Xcode", paired)
            self.assertEqual(guest.unexpected_devices(devices), [] if paired else devices)
            self.assertEqual(guard.read_simulator_lease()["udid"], UDID)

    def test_resource_guards_still_stop_both_lanes(self):
        for mode in ("test", "android-test"):
            for failure in (dict(pressure=2), dict(disk_gib=10), dict(memory_free=10)):
                with patch.object(guard, "health", return_value=dict(good_sample(), **failure)):
                    with self.assertRaises(guard.SafetyError):
                        supervisor(mode).check("running")
