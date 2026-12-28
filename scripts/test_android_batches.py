"""Offline regression for the user-approved QA guest lifetime. No device traffic."""
import json
import unittest
from unittest.mock import Mock, patch, call

import android_device_validation as android
import safe_ios_validation as guard
from test_safe_ios_validation import good_sample


EXTRA = "JERREADER_ANDROID_FOLLOWUP_BATCHES"
QA = "platform=Android,serial=emulator-5580,avd=" + guard.PAIRED_AVD


def environment(**changes):
    env = dict(JERREADER_ALLOW_SIMULATOR="1", JERREADER_SIMULATOR_DESTINATION=QA,
               JERREADER_ANDROID_VALIDATION_SCOPE="classes", JERREADER_ANDROID_GUEST_CORES="2",
               JERREADER_ANDROID_CONTINUE_ON_FAILURE="1", JERREADER_ANDROID_TEST_CLASSES="reader.Book#first")
    env[EXTRA] = '[["reader.Book#second"]]'
    env.update(changes)
    return env


class AndroidBatchSelection(unittest.TestCase):
    def test_legacy_without_opt_in(self):
        env = environment()
        del env[EXTRA], env["JERREADER_ANDROID_CONTINUE_ON_FAILURE"]
        opts = guard.options(["android-test"], env)
        self.assertEqual(guard.android_test_batches(env), [["reader.Book#first"]])
        self.assertEqual(guard.named_device_tests(opts, env), ["reader.Book#first"])
        self.assertEqual(guard.Supervisor.android_stage_timeout(Mock(env=env)), 1800)

    def test_each_batch_has_twelve_slots_and_one_common_deadline(self):
        first, second = [[f"reader.Book#page{i}" for i in range(n, n + 12)] for n in (0, 12)]
        env = environment(JERREADER_ANDROID_TEST_CLASSES=",".join(first),
                          JERREADER_ANDROID_FOLLOWUP_BATCHES=json.dumps([second]),
                          JERREADER_PAIRED_DEVICES="1")
        opts = guard.options(["android-test"], env)
        self.assertEqual(guard.android_test_batches(env), [first, second])
        self.assertEqual(guard.named_device_tests(opts, env), first + second)
        self.assertEqual(guard.Supervisor.android_stage_timeout(Mock(env=env)), 10800)

    def test_malformed_empty_or_oversized_batches(self):
        many = [f"reader.Book#p{i}" for i in range(13)]
        for data in ("", "bad", "null", "{}", "[]", "[[]]", '["reader.Test"]', "[[null]]",
                     '[["reader.Test#.."]]', '[[1]]', '[["reader.Book#second",""]]', json.dumps([many])):
            with self.subTest(data=data), self.assertRaises(guard.SafetyError):
                guard.options(["android-test"], environment(**{EXTRA: data}))
        with self.assertRaises(guard.SafetyError):
            guard.options(["android-test"], environment(JERREADER_ANDROID_TEST_CLASSES=",".join(many)))

    def test_overlap_in_either_direction_and_inside_later_batches(self):
        for followup in ([["reader.Book"]], [["reader.Book#first"]], [["x.A"], ["x.A#one"]],
                         [["x.A#one", "x.A#one"]], [["x.A#one"], ["x.A"]]):
            with self.subTest(followup=followup), self.assertRaises(guard.SafetyError):
                guard.options(["android-test"], environment(**{EXTRA: json.dumps(followup)}))

    def test_followup_cannot_evade_inputs_or_source_verification(self):
        env = environment(JERREADER_ANDROID_FOLLOWUP_BATCHES='[["reader.ReaderOutlineRecoveryTest"]]')
        with self.assertRaisesRegex(guard.SafetyError, "fixture|photo|book"):
            opts = guard.options(["android-test"], env)
            guard.device_requirements(opts, env)
        with self.assertRaises(guard.SafetyError):
            guard.verify_device_names(guard.ROOT, ["reader.DoesNotExist#missing"])

    def test_only_debug_owned_qa_guest_and_no_broader_exception(self):
        for key, val in (
            ("JERREADER_SIMULATOR_DESTINATION", QA.replace("5580", "5582")),
            ("JERREADER_SIMULATOR_DESTINATION", QA.replace(guard.PAIRED_AVD, "Other")),
            ("JERREADER_ANDROID_VALIDATION_SCOPE", "full"), ("JERREADER_CONFIGURATION", "Release"),
            ("JERREADER_ANDROID_GUEST_CORES", "4"), ("JERREADER_ANDROID_CONTINUE_ON_FAILURE", "0"),
            ("JERREADER_ANDROID_RELEASE_SMOKE", "1"), ("JERREADER_ANDROID_UPGRADE_FROM", "other"),
            ("JERREADER_SESSION_ALLOW_EXTERNAL_ACTIVITY", "1"), ("JERREADER_ALLOW_SIMULATOR", "0"),
        ):
            with self.subTest(key=key), self.assertRaises(guard.SafetyError):
                guard.options(["android-test"], environment(**{key: val}))
        with self.assertRaises(guard.SafetyError):
            guard.options(["build"], {EXTRA: '[["x.A"]]'})


class AndroidBatchBoundary(unittest.TestCase):
    def setUp(self):
        self.guest = Mock()
        self.guest.poll.return_value = None
        self.command = Mock(side_effect=lambda args: {
            "airplane_mode_on": "1", "wifi_on": "0",
            "com.jerreader.android": "Success", "com.jerreader.android.test": "Success"
        }[args[-1]])
        self.startup = Mock()
        health = patch.object(guard, "health", return_value=good_sample())
        self.sample = health.start()
        self.addCleanup(health.stop)

    def boundary(self):
        android.prepare_followup_batch(self.command, self.guest, self.startup, 2)

    def test_only_two_temporary_packages_between_offline_checks(self):
        self.boundary()
        self.startup.assert_called_once_with("batch-2")
        offline = [call(["shell", "settings", "get", "global", setting]) for setting in ("airplane_mode_on", "wifi_on")]
        self.assertEqual(self.command.call_args_list, offline + [
            call(["shell", "pm", "clear", "com.jerreader.android.test"]),
            call(["shell", "pm", "clear", "com.jerreader.android"])] + offline)

    def test_no_ownership_after_process_exit(self):
        self.guest.poll.return_value = 0
        with self.assertRaisesRegex(RuntimeError, "exited"):
            self.boundary()
        self.command.assert_not_called()

    def test_start_thresholds_check_before_adb(self):
        for changes in (dict(memory_free=19), dict(pressure=2), dict(disk_gib=10)):
            self.sample.return_value = dict(good_sample(), **changes)
            with self.subTest(changes=changes), self.assertRaises(RuntimeError):
                self.boundary()
        self.command.assert_not_called()

    def test_anr_offline_loss_and_failed_reset_abort(self):
        self.startup.side_effect = RuntimeError("ANR")
        with self.assertRaisesRegex(RuntimeError, "ANR"):
            self.boundary()
        self.assertEqual(self.command.call_count, 2)
        self.startup.side_effect = None
        for responses in (["1", "1"], ["1", "0", "Failed"], ["1", "0", "Success", "Failed"],
                          ["1", "0", "Success", "Success", "0", "0"]):
            self.command.side_effect = responses
            with self.subTest(responses=responses), self.assertRaises(RuntimeError):
                self.boundary()
