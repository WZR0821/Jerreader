"""Offline tests for the 95 -> 97 paper check. No emulator, builds or adb."""
import contextlib
import hashlib
import io
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock, patch

import android_device_validation as device
import safe_ios_validation as guard
from test_safe_ios_validation import good_sample


class ReaderPaperInstallTests(unittest.TestCase):
    def test_ordinary_selector_unchanged_and_upgrade_is_narrow(self):
        env = {"JERREADER_ANDROID_TEST_CLASSES": device.PAPER_TEST}
        levels = device.paper_upgrade_levels
        self.assertEqual(levels(env, "classes", guard.PAIRED_AVD, 2), ())
        env["JERREADER_ANDROID_PAPER_UPGRADE_FROM"] = "/previous"
        self.assertEqual(levels(env, "classes", guard.PAIRED_AVD, 2), (0, 1, 2, 3))
        self.assertEqual(levels(dict(env, JERREADER_ANDROID_PAPER_LEVELS="13"), "classes", guard.PAIRED_AVD, 2), (1, 3))
        for scope, avd, cores in (("ui", guard.PAIRED_AVD, 2), ("classes", "foreign", 2),
                                  ("classes", guard.PAIRED_AVD, 4)):
            with self.assertRaises(RuntimeError):
                levels(env, scope, avd, cores)
        for key, value in (("TEST_CLASSES", "reader.Other"), ("FOLLOWUP_BATCHES", '[["reader.Other"]]'),
                           ("RELEASE_SMOKE", "1"), ("CONTINUE_ON_FAILURE", "1"), ("UPGRADE_FROM", "/old"),
                           ("PAPER_LEVELS", "11"), ("PAPER_LEVELS", "4"), ("PAPER_UPGRADE_FROM", "relative")):
            with self.subTest(key=key), self.assertRaises(RuntimeError):
                levels(dict(env, **{"JERREADER_ANDROID_" + key: value}), "classes", guard.PAIRED_AVD, 2)

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.output = Path(tmp.name)
        self.builds = {}
        for version in (95, 97):
            folder = self.output / str(version)
            for name in guard.inputs.ANDROID_APKS:
                path = folder / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(str(version))
            self.builds[version] = folder, dict(variant="debug", profile="device", run="qa",
                stamp="src-" + str(version), artifacts=guard.inputs.apk_hashes(folder, "debug"))

    def test_invalid_signer_or_origin_is_rejected_before_boot(self):
        for failure in ("signer", "stamp", "profile", "version", "digest"):
            with self.subTest(failure=failure), contextlib.ExitStack() as stack:
                sdk = self.output / "sdk"
                tools = sdk / "build-tools/36"
                tools.mkdir(parents=True, exist_ok=True)
                (tools / "apksigner").touch()
                for version in (95, 97):
                    root = self.output / str(version)
                    stamp = root / guard.ANDROID_STAMP_FILE
                    stamp.parent.mkdir(parents=True, exist_ok=True)
                    for name in guard.inputs.ANDROID_APKS:
                        apk = stamp.parent / name
                        apk.parent.mkdir(parents=True, exist_ok=True)
                        apk.write_text(str(version))
                stack.enter_context(patch.object(device, "ROOT", self.output / "97"))
                stack.enter_context(patch.object(guard.inputs, "toolchain", return_value={}))
                stack.enter_context(patch.object(guard.inputs, "snapshot", return_value={}))
                stack.enter_context(patch.object(guard.inputs, "project_version",
                    side_effect=["3.0.0 (97)", "3.0.0 (94)" if failure == "version" else "3.0.0 (95)"]))
                prior = dict(self.builds[95][1])
                if failure == "profile":
                    prior["profile"] = "fast"
                if failure == "stamp":
                    prior["stamp"] = "src-97"
                stack.enter_context(patch.object(guard.inputs, "verify_apks", side_effect=[
                    self.builds[97][1], ValueError("digest") if failure == "digest" else prior]))
                stack.enter_context(patch("package_release_apk.certificate",
                    side_effect=[["good"]] * 5 + [["other" if failure == "signer" else "good"]]))
                with self.assertRaises((RuntimeError, ValueError)):
                    device.paper_upgrade_builds(self.output / "95", sdk, "src-97")

    def test_replaced_input_cannot_be_installed(self):
        command = Mock()
        (self.builds[95][0] / guard.inputs.ANDROID_APKS[0]).write_text("wrong")
        with self.assertRaises(RuntimeError):
            device.install_paper_build(command, self.builds[95])
        command.assert_not_called()

    def run_pair(self, fault=None, levels=(0,)):
        self.actions = []
        xml = "<map/>\n"
        digest = hashlib.sha256(xml.encode()).hexdigest()
        phase = None

        def command(args, timeout=None):
            nonlocal phase
            if args[-1] in ("airplane_mode_on", "wifi_on"):
                return "1" if args[-1] == "airplane_mode_on" else "0"
            if args[0] == "install":
                self.assertEqual(args[1:3], ["-r", "-t"])
                version = Path(args[-1]).read_text()
                self.actions.append("install" + version)
                phase = "installed" if version == "97" else "prepare"
                return "Success\n"
            if args[:3] == ["shell", "am", "force-stop"]:
                self.actions.append("stop")
                return ""
            if args[:3] == ["shell", "am", "instrument"]:
                phase = args[args.index("paperPhase") + 1]
                self.actions.append(phase)
                level = args[args.index("installedPaperLevel") + 1]
                code = "95" if phase == "seed" else "97"
                stamp = "src-" + ("95" if fault == "stale" else code)
                pid = "1" if fault == "pid" else str(("seed", "first", "restart").index(phase) + 1)
                uid = "9" if fault == "uid" and phase != "seed" else "8"
                actual = "77" if fault == "opacity" and phase == "first" else "65"
                cls, method = device.PAPER_TEST.split("#")
                return (f"JERREADER_TEST_STAMP={stamp} APP={stamp}\n"
                        f"INSTRUMENTATION_STATUS: class={device.PACKAGE}.{cls}\n"
                        f"INSTRUMENTATION_STATUS: test={method}\n"
                        f"INSTRUMENTATION_STATUS: installedPaper={phase} {code} {level}/{uid}/100 {pid} {digest} "
                        f"novel=63,31,63 pdf=64,32,64 comic=65,33,{actual}\n"
                        "INSTRUMENTATION_STATUS_CODE: 0\nOK (1 test)\nINSTRUMENTATION_CODE: -1\n")
            if args == ["shell", "pm", "list", "packages"]:
                return "package:" + device.PACKAGE
            if args == ["uninstall", device.PACKAGE]:
                self.actions.append("reset")
                return "Success"
            self.assertEqual(args[1:3], ["run-as", device.PACKAGE])
            if args[3:] == ["pwd"]:
                return "/data/user/0/" + device.PACKAGE
            if args[3:] == ["stat", "-c", "%d:%i", "."]:
                return "1:3" if fault == "inode" and phase == "installed" else "1:2"
            self.assertEqual(args[3:], ["cat", "shared_prefs/reader.surface.xml"])
            self.actions.append("read")
            return "changed" if fault == "xml" and phase == "installed" else xml

        with contextlib.redirect_stdout(io.StringIO()), patch.object(guard, "health", return_value=good_sample()):
            device.install_paper_build(command, self.builds[95])
            device.run_paper_upgrade(command, self.output, self.builds, levels, Mock())

    def test_reset_only_between_complete_levels(self):
        self.run_pair(levels=(0, 1, 2, 3))
        one = ["install95", "install95", "seed", "read", "stop", "install97", "install97", "read",
               "first", "read", "stop", "restart", "read"]
        self.assertEqual(self.actions, one + (["reset"] + one) * 3)
        self.assertEqual(len(list(self.output.glob("paper-*.xml"))), 16)

    def test_changed_file_or_directory_stops_before_first_read(self):
        for fault in ("inode", "xml"):
            with self.subTest(fault=fault), self.assertRaisesRegex(RuntimeError, "directory or preference"):
                self.run_pair(fault)
            self.assertNotIn("first", self.actions)

    def test_wrong_build_new_install_same_pid_or_value_change_is_not_a_pass(self):
        for fault in ("stale", "pid", "uid", "opacity"):
            with self.subTest(fault=fault), self.assertRaises(RuntimeError):
                self.run_pair(fault)
            self.assertNotIn("restart", self.actions)
