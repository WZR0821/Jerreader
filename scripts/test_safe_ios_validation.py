"""Offline safety regressions; never invokes Xcode, Gradle, or Simulator."""
import contextlib
import json
import plistlib
import os
from pathlib import Path
import signal
import subprocess
import sys
import tempfile
import time
import unittest
from unittest.mock import patch

import safe_ios_validation as guard

UDID = "01234567-89AB-CDEF-0123-456789ABCDEF"


class ProcessDiagnostics(unittest.TestCase):
    def test_ps_status_is_recorded_without_retry_or_fallback(self):
        command = ["/bin/ps", "-axo", guard.PROCESS_COLUMNS]
        for error, message in (
            (subprocess.CalledProcessError(2, command), "exit=2"),
            (subprocess.TimeoutExpired(command, 30), "timeout=30s, no exit code"),
            (OSError(5, "I/O"), "errno=5, no exit code"),
        ):
            with self.subTest(message=message), patch.object(subprocess, "check_output", side_effect=error) as run:
                with self.assertRaisesRegex(guard.MonitorUnavailable, message):
                    guard.read(command)
                run.assert_called_once_with(command, text=True, stderr=subprocess.PIPE, timeout=30, env=None)


def good_sample():
    return dict(cpus=8, load=3, memory_free=60, pressure=1, disk_gib=80, throttled=False)


def test_options(mode="test", **extra):
    env = dict(JERREADER_ALLOW_SIMULATOR="1", JERREADER_SIMULATOR_DESTINATION="platform=iOS Simulator,id=" + UDID)
    env.update(extra)
    return guard.options([mode], env)


class SafetyPolicyTests(unittest.TestCase):
    def test_actual_telemetry_format(self):
        sample = guard.parse_health("8", "{ 2.33 3.71 4.42 }",
            "System-wide memory free percentage: 62%", "1",
            "No thermal warning level has been recorded\nCPU_Speed_Limit = 100\nCPU_Scheduler_Limit = 100", 40 * 1024**3)
        self.assertIsNone(guard.unsafe(sample, True))
        self.assertTrue(guard.cool(sample))

    def test_bad_or_missing_telemetry_fails_closed(self):
        args = ["8", "{ 3 4 5 }", "System-wide memory free percentage: 60%", "1",
                "CPU_Speed_Limit = 100\nCPU_Scheduler_Limit = 100", 50 * 1024**3]
        for index, value in [(0, "0"), (1, "{ nan 2 3 }"), (1, "unknown"), (2, ""), (3, "0"), (4, "")]:
            with self.subTest(index=index, value=value):
                changed = list(args)
                changed[index] = value
                with self.assertRaises(guard.SafetyError):
                    guard.parse_health(*changed)

    def test_each_resource_can_stop_work(self):
        for key, value in [("memory_free", 14), ("pressure", 2),
                           ("pressure", 4), ("disk_gib", 11.9)]:
            with self.subTest(key=key, value=value):
                self.assertIsNotNone(guard.unsafe(dict(good_sample(), **{key: value})))

    def test_start_has_memory_reserve(self):
        sample = dict(good_sample(), memory_free=18)
        self.assertIsNone(guard.unsafe(sample))
        self.assertIsNotNone(guard.unsafe(sample, True))

    def test_thermal_throttling_is_recorded_but_never_stops_or_queues(self):
        # 2026-11-13: throttling is normal under sustained compilation and did
        # not coincide with either documented watchdog crash.
        sample = guard.parse_health("8", "{ 9 8 7 }", "System-wide memory free percentage: 62%", "1",
            "CPU_Speed_Limit = 54\nCPU_Scheduler_Limit = 100", 40 * 1024**3)
        self.assertTrue(sample["throttled"])
        for starting in (False, True):
            self.assertIsNone(guard.unsafe(sample, starting))
        self.assertTrue(guard.cool(sample))
        self.assertFalse(guard.cool(dict(sample, load=21)))

    def test_obsolete_thermal_exception_switch_is_ignored(self):
        for value in ("0", "1", "always"):
            with self.subTest(value=value):
                opts = guard.options(["build"], {"JERREADER_SESSION_ALLOW_THERMAL_THROTTLING": value})
                self.assertNotIn("allow_thermal_throttling", opts)

    def test_throttled_host_keeps_memory_and_disk_checks(self):
        sample = dict(good_sample(), throttled=True)
        for key, value in (("memory_free", 14), ("pressure", 2), ("disk_gib", 11)):
            with self.subTest(key=key):
                self.assertIsNotNone(guard.unsafe(dict(sample, **{key: value})))
        self.assertIsNotNone(guard.unsafe(dict(sample, memory_free=18), starting=True))

    def test_session_load_exception_is_opt_in_and_keeps_memory_guard(self):
        self.assertFalse(guard.options(["build"], {})["allow_high_load"])
        self.assertTrue(guard.options(["build"], {"JERREADER_SESSION_ALLOW_HIGH_LOAD": "1"})["allow_high_load"])
        for value in ("true", "2", "", "always"):
            with self.assertRaises(guard.SafetyError):
                guard.options(["build"], {"JERREADER_SESSION_ALLOW_HIGH_LOAD": value})
        self.assertFalse(guard.cool(dict(good_sample(), load=999)))
        self.assertTrue(guard.cool(dict(good_sample(), load=999), allow_high_load=True))
        self.assertFalse(guard.cool(dict(good_sample(), load=999, memory_free=10), allow_high_load=True))

    def test_settle_wait_prefers_low_load_but_build_admission_ignores_it(self):
        sample = dict(good_sample(), load=21)
        self.assertIsNone(guard.unsafe(sample, True))
        self.assertFalse(guard.cool(sample))

    def test_cooldown_allows_two_and_a_half_per_core(self):
        # 2026-11-12: raised from 1/core to 2.5/core (20 on the 8-thread host).
        self.assertTrue(guard.cool(dict(good_sample(), load=20)))
        self.assertFalse(guard.cool(dict(good_sample(), load=20.01)))
        self.assertTrue(guard.cool(dict(good_sample(), cpus=4, load=10)))
        self.assertFalse(guard.cool(dict(good_sample(), cpus=4, load=10.01)))

    def test_load_alone_never_aborts_running_work(self):
        for cpus in (4, 8, 16):
            for starting in (False, True):
                with self.subTest(cpus=cpus, starting=starting):
                    for load in (50, 150, 150.01, 217.98, 999):
                        self.assertIsNone(guard.unsafe(dict(good_sample(), cpus=cpus, load=load), starting))

    def test_no_simulator_without_explicit_opt_in(self):
        with self.assertRaises(guard.SafetyError):
            guard.options(["test"], {})

    def test_destination_injection_and_multiple_destinations_rejected(self):
        for destination in ["platform=iOS Simulator,id=anything", "platform=iOS Simulator,id=" + UDID + ",name=foo",
                            "platform=iOS Simulator,id=" + UDID + " -jobs 20"]:
            with self.assertRaises(guard.SafetyError):
                test_options(JERREADER_SIMULATOR_DESTINATION=destination)

    def test_filters_cannot_cross_targets_or_add_arguments(self):
        for value in ["JerreaderUITests/Foo", "JerreaderTests/Foo,", "JerreaderTests/Foo -jobs 20",
                      ",".join(["JerreaderTests/Foo"] * 9)]:
            with self.assertRaises(guard.SafetyError):
                test_options(JERREADER_TEST_FILTER=value)
        result = test_options(JERREADER_TEST_FILTER="JerreaderTests/Foo/testBar,JerreaderTests/Baz")
        self.assertEqual(len(result["filters"]), 2)

    def test_restrict_jobs_modes_and_extra_args(self):
        for args, env in [(["build", "test"], {}), (["clean"], {}),
                          (["build"], {"JERREADER_BUILD_JOBS": "0"}), (["build"], {"JERREADER_BUILD_JOBS": "9"}),
                          (["build"], {"JERREADER_BUILD_JOBS": ""}), (["build"], {"JERREADER_BUILD_JOBS": "4 -quiet"}),
                          (["build"], {"JERREADER_BUILD_JOBS": "04"})]:
            with self.assertRaises(guard.SafetyError):
                guard.options(args, env)
        # 2026-12-06: four compile jobs inside the one running build; 1 is the serial fallback.
        self.assertEqual(guard.options(["build"], {})["jobs"], "4")
        self.assertEqual(guard.options(["build"], {"JERREADER_BUILD_JOBS": "1"})["jobs"], "1")

    def test_simulator_keep_time_is_bounded(self):
        for value in ("-1", "1801", "five", ""):
            with self.assertRaises(guard.SafetyError):
                guard.options(["build"], {"JERREADER_SIMULATOR_KEEP_SECONDS": value})
        self.assertEqual(guard.options(["build"], {})["simulator_keep"], 300)
        self.assertEqual(guard.options(["build"], {"JERREADER_SIMULATOR_KEEP_SECONDS": "0"})["simulator_keep"], 0)

    def test_queue_timeout_is_bounded(self):
        for value in ("0", "-1", "43201", "forever"):
            with self.assertRaises(guard.SafetyError):
                guard.options(["build"], {"JERREADER_QUEUE_TIMEOUT_SECONDS": value})
        self.assertEqual(guard.options(["build"], {})["queue_timeout"], 3600)

    def test_foreign_build_detection_and_own_group_exclusion(self):
        self.assertIsNone(guard.foreign_work("100 100 /bin/xcodebuild xcodebuild build", 100))
        for line in ["101 101 /bin/xcodebuild xcodebuild build",
                     "102 102 /bin/java java org.gradle.launcher.daemon.bootstrap.GradleDaemon",
                     "103 103 /bin/swift-frontend swift-frontend",
                     "104 104 /bin/qemu-system-x86_64 qemu-system-x86_64 -avd test"]:
            self.assertIsNotNone(guard.foreign_work(line, 100))
        self.assertIsNone(guard.foreign_work("105 105 /bin/WindowServer WindowServer"))
        own_worker = "106 999 /bin/swift-frontend swift-frontend -o /fixture/SafeDerivedData/foo.o"
        self.assertIsNone(guard.foreign_work(own_worker, 100, "/fixture/SafeDerivedData"))
        self.assertIsNotNone(guard.foreign_work(own_worker, 100, "/other/project"))

    def test_process_table_gives_names_not_cut_paths(self):
        # 2026-11-26: with comm in a column that is not the last, macOS ps
        # printed the first 16 characters of the path, so an Android emulator
        # installed under a long folder read as that folder and was never seen.
        self.assertIn("ucomm=", guard.PROCESS_COLUMNS)
        self.assertNotIn(",comm=", guard.PROCESS_COLUMNS)
        self.assertTrue(guard.PROCESS_COLUMNS.endswith("args="))
        # Only the current process is checked here. Avoid asking the kernel
        # for the arguments of unrelated applications during this fixture.
        table = guard.read(["/bin/ps", "-p", str(os.getpid()), "-o", guard.PROCESS_COLUMNS])
        mine = [row.split(None, 4) for row in table.splitlines() if row.split(None, 1)[0] == str(os.getpid())]
        self.assertEqual(len(mine), 1)
        self.assertNotIn("/", mine[0][3])
        # What ps prints for such processes now: names, cut to 16 characters.
        rows = ("300 1 300 qemu-system-x86_ /opt/android-sdk/emulator/qemu/darwin-x86_64/"
                "qemu-system-x86_64-headless -avd test -read-only\n"
                "301 1 301 xcodebuild /Applications/Xcode-16.2.app/Contents/Developer/usr/bin/"
                "xcodebuild -scheme App test")
        first, second = guard.external_processes(rows).splitlines()
        self.assertIn("emulator", guard.foreign_work(first))
        self.assertIn("build", guard.foreign_work(second))

    def test_xcodebuild_queries_are_not_builds(self):
        for query in ("-find swift", "-version", "-showsdks", "-checkFirstLaunchStatus", "-license check"):
            line = "310 310 xcodebuild /x/usr/bin/xcodebuild " + query
            self.assertIsNone(guard.foreign_work(line), query)
        for build in ("-scheme App build", "build-for-testing -scheme App", "-findThings build"):
            line = "311 311 xcodebuild /x/usr/bin/xcodebuild " + build
            self.assertIsNotNone(guard.foreign_work(line), build)

    def test_empty_skipped_failed_or_missing_xctest_results_are_not_passes(self):
        for report in [{}, dict(totalTestCount=0, passedTests=0, failedTests=0, skippedTests=0),
                       dict(totalTestCount=1, passedTests=0, failedTests=0, skippedTests=1),
                       dict(totalTestCount=2, passedTests=1, failedTests=1, skippedTests=0)]:
            with self.assertRaises(guard.PhaseFailure):
                guard.verify_test_report(report)
        guard.verify_test_report(dict(totalTestCount=243, passedTests=240, failedTests=0, skippedTests=3))

    def test_partial_or_inconsistent_xctest_totals_are_not_passes(self):
        for report in [dict(totalTestCount=3, passedTests=1, failedTests=0, skippedTests=0),
                       dict(totalTestCount=3, passedTests=1, failedTests=0, skippedTests=1),
                       dict(totalTestCount=1, passedTests=1, failedTests=0, skippedTests=1)]:
            with self.subTest(report=report), self.assertRaises(guard.PhaseFailure):
                guard.verify_test_report(report)

    def test_signal_handlers_restored_after_cleanup(self):
        old = signal.getsignal(signal.SIGTERM)
        with guard.finish_cleanup():
            self.assertEqual(signal.getsignal(signal.SIGTERM), signal.SIG_IGN)
        self.assertEqual(signal.getsignal(signal.SIGTERM), old)

    def test_lock_serializes_and_releases_after_exception(self):
        with tempfile.TemporaryDirectory() as directory, patch.object(guard.tempfile, "gettempdir", return_value=directory):
            with guard.validation_lock():
                with self.assertRaises(guard.SafetyError):
                    with guard.validation_lock():
                        self.fail("second lock acquired")
            with self.assertRaises(ValueError):
                with guard.validation_lock():
                    raise ValueError()
            with guard.validation_lock():
                pass

    def test_waiting_lock_times_out_without_entering_or_unlocking_owner(self):
        with tempfile.TemporaryDirectory() as directory, patch.object(guard.tempfile, "gettempdir", return_value=directory), \
             patch.object(guard, "POLL_SECONDS", 0.01):
            with guard.validation_lock():
                with self.assertRaises(guard.QueueTimeout):
                    with guard.validation_lock(wait=True, timeout=0.02):
                        self.fail("entered a busy lock")
                with self.assertRaises(guard.SafetyError):
                    with guard.validation_lock():
                        self.fail("waiting job released somebody else's lock")
            with guard.validation_lock():
                pass

    def test_cancelled_waiter_does_not_keep_the_lock(self):
        with tempfile.TemporaryDirectory() as directory, patch.object(guard.tempfile, "gettempdir", return_value=directory):
            with guard.validation_lock():
                with patch.object(guard.time, "sleep", side_effect=KeyboardInterrupt):
                    with self.assertRaises(KeyboardInterrupt):
                        with guard.validation_lock(wait=True):
                            self.fail("entered a busy lock")
            with guard.validation_lock():
                pass

    def test_real_second_process_waits_for_first_to_release_lock(self):
        with tempfile.TemporaryDirectory() as directory:
            marker = Path(directory) / "entered"
            source = ("import sys,tempfile; from pathlib import Path; "
                      "sys.path.insert(0,sys.argv[1]); import safe_ios_validation as g; "
                      "g.tempfile.gettempdir=lambda:sys.argv[2]; g.POLL_SECONDS=0.01; "
                      "\nwith g.validation_lock(wait=True,timeout=10): Path(sys.argv[3]).write_text('entered')")
            with patch.object(guard.tempfile, "gettempdir", return_value=directory):
                child = None
                try:
                    with guard.validation_lock():
                        child = subprocess.Popen([sys.executable, "-c", source, str(guard.ROOT / "scripts"),
                                                  directory, str(marker)], stdout=subprocess.PIPE, text=True)
                        self.assertIn("queued:", child.stdout.readline())
                        self.assertFalse(marker.exists())
                    child.wait(timeout=10)
                    self.assertEqual(child.returncode, 0)
                    self.assertTrue(marker.exists())
                finally:
                    if child:
                        if child.poll() is None:
                            child.terminate(); child.wait(timeout=5)
                        child.stdout.close()

    def test_daemon_requires_explicit_idle_state_and_busy_transition_wins(self):
        prefix = "[org.gradle.launcher.daemon.server.DaemonRegistryUpdater] Marking the daemon as "
        self.assertFalse(guard.gradle_log_idle("daemon is running. Sleeping until state changes."))
        self.assertTrue(guard.gradle_log_idle(prefix + "busy, address:x\n" + prefix + "idle, address:x"))
        self.assertFalse(guard.gradle_log_idle(prefix + "idle, address:x\n" + prefix + "busy, address:x"))
        process = "102 102 /bin/java java org.gradle.launcher.daemon.bootstrap.GradleDaemon"
        self.assertIsNone(guard.foreign_work(process, idle_daemon=lambda pid: pid == "102"))
        self.assertIsNotNone(guard.foreign_work(process))
        self.assertIsNotNone(guard.foreign_work(process + "\n103 103 java GradleWrapperMain", idle_daemon=lambda pid: True))
        self.assertIsNone(guard.foreign_work("104 104 java org.jetbrains.kotlin.daemon.KotlinCompileDaemon"))

    def test_own_detached_gradle_child_does_not_mask_unrelated_build(self):
        rows = ("100 1 100 /bin/java GradleWrapperMain\n"
                "101 100 101 /bin/java org.gradle.launcher.daemon.bootstrap.GradleDaemon\n"
                "102 101 101 /bin/java GradleWorkerMain\n"
                "200 1 200 /bin/java org.gradle.launcher.daemon.bootstrap.GradleDaemon")
        groups = set()
        external = guard.external_processes(rows, 100, groups)
        self.assertEqual(groups, {100, 101})
        self.assertEqual(external, "200 200 /bin/java org.gradle.launcher.daemon.bootstrap.GradleDaemon")
        self.assertIn("200", guard.foreign_work(external))

    def test_idle_transition_before_large_housekeeping_tail_and_appended_busy(self):
        prefix = "[org.gradle.launcher.daemon.server.DaemonRegistryUpdater] Marking the daemon as "
        with tempfile.TemporaryDirectory() as directory, patch.object(Path, "home", return_value=Path(directory)), \
             patch.dict(os.environ, {"GRADLE_USER_HOME": str(Path(directory) / ".gradle")}):
            path = Path(directory) / ".gradle/daemon/9.1.0/daemon-102.out.log"
            path.parent.mkdir(parents=True)
            path.write_text(prefix + "idle, address:x\n" + "housekeeping\n" * 12000)
            self.assertTrue(guard.gradle_daemon_idle("102"))
            self.assertTrue(guard.gradle_daemon_idle("102"))
            old_time = path.stat().st_mtime_ns
            path.write_text(prefix + "busy, address:x\n" + "housekeeping\n" * 12000)
            os.utime(path, ns=(old_time + 1000000, old_time + 1000000))
            self.assertFalse(guard.gradle_daemon_idle("102"))
            with path.open("a") as stream: stream.write(prefix + "idle, address:x\n")
            self.assertTrue(guard.gradle_daemon_idle("102"))
            path.write_text("unrecognized replacement\n")
            self.assertFalse(guard.gradle_daemon_idle("102"))


class SupervisorTests(unittest.TestCase):
    def make_supervisor(self, mode="test"):
        return guard.Supervisor(test_options(mode), Path("/fixture/Xcode/Contents/Developer"), {})

    def test_external_exception_requires_explicit_valid_value(self):
        key = "JERREADER_SESSION_ALLOW_EXTERNAL_ACTIVITY"
        self.assertFalse(guard.options(["build"], {})["allow_external_activity"])
        self.assertTrue(guard.options(["build"], {key: "1"})["allow_external_activity"])
        for value in ("true", "2", "", "always"):
            with self.assertRaises(guard.SafetyError):
                guard.options(["build"], {key: value})

    def test_authorized_external_activity_skips_only_external_inventory(self):
        supervisor = self.make_supervisor("build")
        supervisor.opts["allow_external_activity"] = True
        with patch.object(guard, "health", return_value=good_sample()), \
             patch.object(guard, "foreign_reason") as foreign, \
             patch.object(supervisor, "devices") as inventory, \
             patch.object(guard, "check_foreign") as runtime_foreign, \
             patch.object(guard, "owned_process_groups", return_value={123, 456}) as own:
            self.assertIsNone(supervisor.admission("fixture"))
            supervisor.preflight()
            supervisor.check("fixture", group=123)
            self.assertEqual(supervisor.owned_groups, {123, 456})
            own.assert_called_once_with(123)
            foreign.assert_not_called()
            runtime_foreign.assert_not_called()
            inventory.assert_not_called()
        with patch.object(guard, "health", return_value=dict(good_sample(), pressure=2)):
            self.assertIn("memory", supervisor.admission("fixture"))
            with self.assertRaises(guard.SafetyError): supervisor.check("fixture", group=123)

    def test_external_exception_refused_for_apple_devices_even_without_pairing(self):
        for mode in ("test", "ui-test"):
            with self.subTest(mode=mode):
                with self.assertRaisesRegex(guard.SafetyError, "external activity"):
                    test_options(mode, JERREADER_SESSION_ALLOW_EXTERNAL_ACTIVITY="1")
                self.assertFalse(test_options(mode, JERREADER_SESSION_ALLOW_EXTERNAL_ACTIVITY="0")["allow_external_activity"])

    def test_apple_inventory_still_blocks_other_devices_if_options_were_mutated(self):
        supervisor = self.make_supervisor()
        supervisor.opts["allow_external_activity"] = True
        other = dict(udid="AAAAAAAA-AAAA-AAAA-AAAA-AAAAAAAAAAAA", state="Booted")
        for state in ("Shutdown", "Booted"):
            with patch.object(guard, "health", return_value=good_sample()), \
                 patch.object(supervisor, "devices", return_value=[other, dict(udid=UDID, state=state)]):
                self.assertIn("active", supervisor.admission("fixture") or "")
                with self.assertRaises(guard.SafetyError): supervisor.preflight()
                self.assertIsNone(supervisor.owned_simulator)
        with patch.object(guard, "health", return_value=good_sample()), \
             patch.object(supervisor, "devices", return_value=[dict(udid=UDID, state="Booted")]):
            self.assertIn("active", supervisor.admission("fixture"))
            with self.assertRaises(guard.SafetyError): supervisor.preflight()
            self.assertIsNone(supervisor.owned_simulator)
        with patch.object(guard, "health", return_value=good_sample()), \
             patch.object(supervisor, "devices", return_value=[other]):
            with self.assertRaises(guard.SafetyError): supervisor.admission("fixture")
        with tempfile.TemporaryDirectory() as directory, \
             patch.object(guard, "health", return_value=good_sample()), \
             patch.object(supervisor, "devices", return_value=[other, dict(udid=UDID, state="Booted")]):
            supervisor.owned_simulator = UDID
            supervisor.logdir = Path(directory)
            with self.assertRaisesRegex(guard.SafetyError, "another simulator"):
                supervisor.check("runtime")

    def test_ownership_tracks_descendants_without_global_process_query(self):
        children = {100: [101], 101: [102], 102: [103], 103: [], 200: [201]}
        groups = {100: 100, 101: 100, 102: 102, 103: 102, 200: 200, 201: 201}
        with patch.object(guard, "child_process_ids", side_effect=lambda pid: children[pid]) as query, \
             patch.object(guard.os, "getpgid", side_effect=lambda pid: groups[pid]), \
             patch.object(guard, "read") as read:
            self.assertEqual(guard.owned_process_groups(100), {100, 102})
            self.assertEqual([call.args[0] for call in query.call_args_list], [100, 101, 102, 103])
            read.assert_not_called()

    @unittest.skipUnless(sys.platform == "darwin", "macOS libproc integration")
    def test_libproc_finds_actual_child_but_not_unrelated_groups(self):
        child = subprocess.Popen([sys.executable, "-c", "import time; time.sleep(10)"], start_new_session=True)
        try:
            self.assertIn(child.pid, guard.child_process_ids(os.getpid()))
            self.assertEqual(guard.owned_process_groups(child.pid), {child.pid})
        finally:
            child.terminate(); child.wait(timeout=5)

    def test_fixed_cache_bounded_compiler_and_no_signing(self):
        supervisor = self.make_supervisor()
        args = supervisor.common()
        self.assertEqual(args[args.index("-jobs") + 1], "4")
        self.assertEqual(args[args.index("-derivedDataPath") + 1], str(supervisor.data / "SafeDerivedData"))
        self.assertIn("CODE_SIGNING_ALLOWED=NO", args)
        self.assertFalse([a for a in args if "BATCH_MODE" in a or "OTHER_SWIFT_FLAGS" in a])
        self.assertIn("-only-testing:JerreaderTests", supervisor.test_arguments())

    def test_one_job_restores_the_serial_compile(self):
        supervisor = guard.Supervisor(test_options(JERREADER_BUILD_JOBS="1"), Path("/fixture/Xcode/Contents/Developer"), {})
        args = supervisor.common()
        self.assertEqual(args[args.index("-jobs") + 1], "1")
        self.assertIn("SWIFT_ENABLE_BATCH_MODE=NO", args)
        self.assertIn("OTHER_SWIFT_FLAGS=$(inherited) -j1", args)
        gradle = supervisor.gradle_arguments()
        self.assertIn("--max-workers=1", gradle)
        self.assertIn("-Dorg.gradle.jvmargs=-Xmx2g -Dfile.encoding=UTF-8 -XX:ActiveProcessorCount=1 "
                      "-XX:ParallelGCThreads=1 -XX:ConcGCThreads=1", gradle)

    def test_admission_ignores_load_and_throttling_with_other_guards_intact(self):
        # 2026-11-13: the 150 queue threshold and the thermal stop were removed.
        supervisor = self.make_supervisor("build")
        with patch.object(supervisor, "devices", return_value=[]), patch.object(guard, "foreign_reason", return_value=None):
            for cpus in (4, 8, 16):
                for load in (150, 150.01, 302, 999):
                    with patch.object(guard, "health", return_value=dict(good_sample(), cpus=cpus, load=load)):
                        self.assertIsNone(supervisor.admission("test"))
            with patch.object(guard, "health", return_value=dict(good_sample(), throttled=True)):
                self.assertIsNone(supervisor.admission("test"))
            with patch.object(guard, "health", return_value=dict(good_sample(), load=999, memory_free=19)):
                self.assertIn("memory", supervisor.admission("test"))
            with patch.object(guard, "health", return_value=dict(good_sample(), pressure=2)):
                self.assertIn("memory", supervisor.admission("test"))
            with patch.object(guard, "health", return_value=dict(good_sample(), disk_gib=11)):
                with self.assertRaises(guard.SafetyError): supervisor.admission("test")

    def test_high_load_does_not_skip_foreign_build_queue(self):
        for exception in (False, True):
            supervisor = self.make_supervisor("build")
            supervisor.opts["allow_high_load"] = exception
            with self.subTest(exception=exception), \
                 patch.object(guard, "health", return_value=dict(good_sample(), load=999)), \
                 patch.object(supervisor, "devices", return_value=[]), \
                 patch.object(guard, "foreign_reason", return_value="another build"):
                self.assertEqual(supervisor.admission("fixture"), "another build")

    def test_wait_then_stabilize_before_admitting_once(self):
        supervisor = self.make_supervisor("build")
        with patch.object(supervisor, "admission", side_effect=["busy", None, "load high", None, None]) as admission, \
             patch.object(guard, "COOL_SECONDS", 0.01), patch.object(guard, "POLL_SECONDS", 0.02):
            supervisor.wait_for_turn("fixture")
        self.assertEqual(admission.call_count, 5)

    def test_known_queue_conditions_defer_inventory_but_never_skip_admission_check(self):
        supervisor = self.make_supervisor("build")
        with patch.object(guard, "health", return_value=dict(good_sample(), memory_free=12)), \
             patch.object(guard, "foreign_reason") as foreign, \
             patch.object(supervisor, "devices") as inventory:
            self.assertIn("memory", supervisor.admission("fixture"))
            foreign.assert_not_called()
            inventory.assert_not_called()
        with patch.object(guard, "health", return_value=good_sample()), \
             patch.object(guard, "foreign_reason", return_value="another build") as foreign, \
             patch.object(supervisor, "devices") as inventory:
            self.assertEqual(supervisor.admission("fixture"), "another build")
            inventory.assert_not_called()
        with patch.object(guard, "health", return_value=good_sample()), \
             patch.object(guard, "foreign_reason", return_value=None), \
             patch.object(supervisor, "devices", return_value=[dict(udid=UDID, state="Booted")]) as inventory:
            self.assertEqual(supervisor.admission("fixture"), "another simulator is active")
            inventory.assert_called_once()

    def test_queued_phase_timeout_never_launches_a_child(self):
        supervisor = self.make_supervisor("build")
        supervisor.opts["queue_timeout"] = 0.02
        with patch.object(supervisor, "admission", return_value="high load"), \
             patch.object(guard, "POLL_SECONDS", 0.01), patch.object(guard.subprocess, "Popen") as launch:
            with self.assertRaises(guard.QueueTimeout): supervisor.run("fixture", ["never-launch"])
        launch.assert_not_called()

    def test_missing_startup_monitor_stays_queued_until_complete(self):
        supervisor = self.make_supervisor("build")
        with patch.object(supervisor, "admission", side_effect=[guard.MonitorUnavailable("fixture"), None, None]) as admission, \
             patch.object(guard, "COOL_SECONDS", 0.01), patch.object(guard, "POLL_SECONDS", 0.02), \
             patch.object(guard.subprocess, "Popen") as launch:
            supervisor.wait_for_turn("fixture")
        self.assertEqual(admission.call_count, 3)
        launch.assert_not_called()

    def test_missing_startup_monitor_can_only_time_out_without_launch(self):
        supervisor = self.make_supervisor("build")
        supervisor.opts["queue_timeout"] = 0.02
        with patch.object(supervisor, "admission", side_effect=guard.MonitorUnavailable("fixture")), \
             patch.object(guard, "POLL_SECONDS", 0.01), patch.object(guard.subprocess, "Popen") as launch:
            with self.assertRaises(guard.QueueTimeout): supervisor.run("fixture", ["never-launch"])
        launch.assert_not_called()

    def test_missing_runtime_monitor_still_propagates(self):
        supervisor = self.make_supervisor("build")
        with patch.object(guard, "health", side_effect=guard.MonitorUnavailable("fixture")), \
             patch.object(guard, "check_foreign") as foreign:
            with self.assertRaises(guard.MonitorUnavailable): supervisor.check("fixture", group=123)
        foreign.assert_not_called()

    def test_runtime_high_load_is_recorded_but_does_not_abort(self):
        supervisor = self.make_supervisor("build")
        with patch.object(guard, "health", return_value=dict(good_sample(), load=300)), \
             patch.object(guard, "check_foreign", return_value=set()):
            self.assertEqual(supervisor.check("running", group=123)["load"], 300)

    def test_throttling_passes_admission_and_running_monitor(self):
        supervisor = self.make_supervisor("build")
        with patch.object(guard, "health", return_value=dict(good_sample(), throttled=True)), \
             patch.object(supervisor, "devices", return_value=[]), \
             patch.object(guard, "foreign_reason", return_value=None), \
             patch.object(guard, "check_foreign", return_value=set()):
            self.assertIsNone(supervisor.admission("fixture"))
            self.assertTrue(supervisor.check("fixture", group=123)["throttled"])

    def test_android_uses_one_single_use_gradle_and_shared_supervisor(self):
        supervisor = self.make_supervisor("android")
        # A mocked Gradle invocation must never replace the real APK stamp.
        with tempfile.TemporaryDirectory() as temporary:
            stamp = Path(temporary) / "mock-build-stamp.txt"
            for filename in guard.inputs.ANDROID_APKS + guard.inputs.RELEASE_APKS:
                apk = stamp.parent / filename
                apk.parent.mkdir(parents=True, exist_ok=True)
                apk.write_bytes(b"fixture")
            with patch.object(guard, "ANDROID_STAMP_FILE", str(stamp)), patch.object(supervisor, "run") as run:
                supervisor.execute()
            self.assertEqual(stamp.read_text().strip(), supervisor.build_stamp)
        run.assert_called_once()
        command = run.call_args.args[1]
        for value in ("--no-daemon", "--no-parallel", "--max-workers=4", "-Pkotlin.compiler.execution.strategy=in-process",
                      "-Dorg.gradle.jvmargs=-Xmx4g -Dfile.encoding=UTF-8 -XX:ActiveProcessorCount=4"):
            self.assertIn(value, command)
        self.assertNotIn("--daemon", command)
        self.assertNotIn("--parallel", command)

    def test_release_package_stays_in_one_serial_gradle_invocation(self):
        supervisor = self.make_supervisor("android")
        supervisor.opts["android_variant"] = "release"
        # A mocked Gradle invocation must never replace the real APK stamp.
        with tempfile.TemporaryDirectory() as temporary:
            stamp = Path(temporary) / "mock-build-stamp.txt"
            for filename in guard.inputs.ANDROID_APKS + guard.inputs.RELEASE_APKS:
                apk = stamp.parent / filename
                apk.parent.mkdir(parents=True, exist_ok=True)
                apk.write_bytes(b"fixture")
            with patch.object(guard, "ANDROID_STAMP_FILE", str(stamp)), patch.object(supervisor, "run") as run:
                supervisor.execute()
            self.assertEqual(stamp.read_text().strip(), supervisor.build_stamp)
        run.assert_called_once()
        command = run.call_args.args[1]
        for value in ("--no-daemon", "--no-parallel", "--max-workers=4",
                      ":androidApp:testDebugUnitTest", ":androidApp:assembleDebugAndroidTest",
                      ":androidApp:lintRelease", ":androidApp:assembleRelease"):
            self.assertIn(value, command)

    def test_android_package_variant_is_closed_and_build_only(self):
        self.assertEqual(guard.options(["android"], {})["android_variant"], "debug")
        self.assertEqual(guard.options(["android"], {"JERREADER_ANDROID_PACKAGE_VARIANT": "release"})["android_variant"], "release")
        for mode, variant in (("android", "release :arbitraryTask"), ("build", "release"), ("android", "")):
            with self.assertRaises(guard.SafetyError):
                guard.options([mode], {"JERREADER_ANDROID_PACKAGE_VARIANT": variant})

    def isolate_simulated_build(self):
        # The order tests never produce bundles or boot a simulator. Isolate the
        # synthetic run from the machine's last real Xcode products and simctl.
        toolchain = patch.object(guard.inputs, "toolchain", return_value={"developer": "/fixture/Xcode"})
        toolchain.start()
        self.addCleanup(toolchain.stop)
        for obj, method in ((guard.Supervisor, "prepare_ios_project"), (guard.Supervisor, "check_built_stamps"), (guard.Supervisor, "check_test_stamps"),
                            (guard.Supervisor, "latest_xctestrun"), (guard.subprocess, "run")):
            stub = patch.object(obj, method, return_value=None)
            stub.start()
            self.addCleanup(stub.stop)

    def test_only_matching_build_and_process_stamps_are_accepted(self):
        supervisor = self.make_supervisor()
        with tempfile.TemporaryDirectory() as tmp, patch.object(guard, "ROOT", Path(tmp)):
            supervisor.build_stamp = "fixture-92"
            supervisor.logdir = Path(tmp)
            products = supervisor.data / guard.IOS_PRODUCTS / (supervisor.opts["config"] + "-iphonesimulator")
            plist = products / "Jerreader.app" / "Info.plist"
            bundle = products / "JerreaderTests.xctest" / "Info.plist"
            for file in (plist, bundle):
                file.parent.mkdir(parents=True)
                file.write_bytes(plistlib.dumps({"JerreaderBuildStamp": "fixture-92"}))
            supervisor.check_built_stamps(0)
            for file in (plist, bundle):
                file.write_bytes(plistlib.dumps({"JerreaderBuildStamp": "fixture-91"}))
                with self.assertRaisesRegex(guard.SafetyError, "STALE_TEST_BINARY"):
                    supervisor.check_built_stamps(0)
                file.write_bytes(plistlib.dumps({"JerreaderBuildStamp": "fixture-92"}))
            log = Path(tmp) / ("%02d-test.log" % supervisor.sequence)
            for stamp in ("", "JERREADER_TEST_STAMP=old APP=fixture-92", "JERREADER_TEST_STAMP=fixture-92 APP=old"):
                log.write_text(stamp)
                with self.assertRaisesRegex(guard.SafetyError, "STALE_TEST_BINARY"):
                    supervisor.check_test_stamps(fatal=True)
            log.write_text("JERREADER_TEST_STAMP=fixture-92 APP=fixture-92\n")
            supervisor.check_test_stamps(fatal=True)

    def test_build_for_testing_is_generic_and_never_runs_a_guest(self):
        self.isolate_simulated_build()
        opts = guard.options(["build-for-testing"], {"JERREADER_SESSION_ALLOW_EXTERNAL_ACTIVITY": "1"})
        self.assertIsNone(opts["udid"])
        self.assertEqual(guard.named_device_tests(opts, {}), [])
        supervisor = guard.Supervisor(opts, Path("/fixture/Xcode/Contents/Developer"), {})
        with patch.object(supervisor, "run") as run, patch.object(supervisor, "cooldown") as cooldown, \
             patch.object(supervisor, "simctl") as simctl, patch.object(supervisor, "ios_stamp", return_value="stamp"):
            supervisor.execute()
        run.assert_called_once()
        phase, args = run.call_args.args
        self.assertEqual(phase, "build-for-testing")
        self.assertEqual(args[-3:], ["-destination", "generic/platform=iOS Simulator", "build-for-testing"])
        self.assertFalse(any(a.startswith("-only-testing") for a in args))
        self.assertIn("CODE_SIGNING_ALLOWED=NO", args)
        supervisor.check_built_stamps.assert_called_once()
        cooldown.assert_not_called()
        simctl.assert_not_called()
        self.assertIsNone(supervisor.owned_simulator)

    def test_build_for_testing_rejects_device_controls(self):
        for key, value in (("JERREADER_ALLOW_SIMULATOR", "1"),
                           ("JERREADER_SIMULATOR_DESTINATION", "platform=iOS Simulator,id=" + UDID),
                           ("JERREADER_TEST_FILTER", "JerreaderTests/ParagraphTextLayoutTests"),
                           ("JERREADER_ALLOW_EXTERNAL_COMPILE", "1"),
                           ("JERREADER_PAIRED_DEVICES", "1"),
                           ("JERREADER_ALLOW_SCREENREADER_SIMULATOR", "1")):
            with self.subTest(key=key), self.assertRaises(guard.SafetyError):
                guard.options(["build-for-testing"], {key: value})

    def test_build_for_testing_requires_both_matching_bundles(self):
        supervisor = guard.Supervisor(guard.options(["build-for-testing"], {}), Path("/fixture/Xcode"), {})
        with tempfile.TemporaryDirectory() as tmp, patch.object(guard, "ROOT", Path(tmp)):
            supervisor.build_stamp = "stamp"
            products = supervisor.data / guard.IOS_PRODUCTS / "Debug-iphonesimulator"
            for bundle in ("Jerreader.app", "JerreaderTests.xctest", "JerreaderUITests.xctest"):
                plist = products / bundle / "Info.plist"
                plist.parent.mkdir(parents=True)
                plist.write_bytes(plistlib.dumps({"JerreaderBuildStamp": "stamp"}))
            supervisor.check_built_stamps(0)
            self.assertEqual(len(supervisor.artifacts), 3)
            for target in ("JerreaderTests", "JerreaderUITests"):
                plist = products / (target + ".xctest") / "Info.plist"
                plist.write_bytes(plistlib.dumps({"JerreaderBuildStamp": "stale"}))
                with self.assertRaisesRegex(guard.SafetyError, "STALE_TEST_BINARY"):
                    supervisor.check_built_stamps(0)
                plist.write_bytes(plistlib.dumps({"JerreaderBuildStamp": "stamp"}))

    def test_build_settle_boot_settle_test_order(self):
        self.isolate_simulated_build()
        supervisor = self.make_supervisor()
        supervisor.logdir = Path("/fixture/logs")
        events = []
        def run(phase, command, **kw):
            events.append((phase, command))
            if phase == "simulator-boot":
                # The boot phase takes ownership only after its final inventory.
                self.assertIsNone(supervisor.owned_simulator)
                supervisor.owned_simulator = command[-1]

        with patch.object(supervisor, "run", side_effect=run), \
             patch.object(supervisor, "cooldown", side_effect=lambda phase: events.append((phase, []))), \
             patch.object(supervisor, "preflight", side_effect=lambda: events.append(("recheck", []))), \
             patch.object(guard, "read", return_value=json.dumps(dict(totalTestCount=1, passedTests=1, failedTests=0, skippedTests=0))), \
             patch.object(Path, "write_text"):
            supervisor.execute()
        self.assertEqual([e[0] for e in events], ["build-for-testing", "before-simulator-boot", "recheck",
                         "simulator-boot", "simulator-ready", "before-test-execution", "test"])
        self.assertEqual(events[0][1][-1], "build-for-testing")
        self.assertEqual(events[-1][1][-1], "test-without-building")
        self.assertNotIn("-retry-tests-on-failure", events[-1][1])
        # Xcode rejects -test-iterations 1. Omitting repetition flags runs once.
        self.assertNotIn("-test-iterations", events[-1][1])
        self.assertNotIn("-run-tests-until-failure", events[-1][1])
        self.assertEqual(supervisor.owned_simulator, UDID)

    def test_compile_failure_never_boots_or_retries(self):
        supervisor = self.make_supervisor()
        with patch.object(supervisor, "prepare_ios_project"), patch.object(supervisor, "run", side_effect=guard.PhaseFailure("compile failed")) as run, \
             patch.object(supervisor, "cooldown") as cooldown:
            with self.assertRaises(guard.PhaseFailure):
                supervisor.execute()
        self.assertEqual(run.call_count, 1)
        cooldown.assert_not_called()
        self.assertIsNone(supervisor.owned_simulator)

    def test_booted_device_is_not_claimed_or_stopped(self):
        supervisor = self.make_supervisor()
        with patch.object(supervisor, "check"), patch.object(supervisor, "devices", return_value=[dict(udid=UDID, state="Booted")]):
            with self.assertRaises(guard.SafetyError):
                supervisor.preflight()
        self.assertIsNone(supervisor.owned_simulator)

    def test_cleanup_targets_only_owned_udid(self):
        supervisor = self.make_supervisor()
        supervisor.owned_simulator = UDID
        with patch.object(guard.subprocess, "run", return_value=subprocess.CompletedProcess([], 0)) as run:
            supervisor.shutdown_owned()
        self.assertEqual(run.call_args.args[0], ["/usr/bin/xcrun", "simctl", "shutdown", UDID])
        self.assertIsNone(supervisor.owned_simulator)

    def test_cleanup_after_boot_failure_is_idempotent(self):
        supervisor = self.make_supervisor()
        supervisor.owned_simulator = UDID
        with patch.object(guard.subprocess, "run", return_value=subprocess.CompletedProcess([], 149)), \
             patch.object(supervisor, "devices", return_value=[dict(udid=UDID, state="Shutdown")]):
            supervisor.shutdown_owned()
        self.assertIsNone(supervisor.owned_simulator)

    def test_kept_device_skips_boot_and_both_settle_waits(self):
        self.isolate_simulated_build()
        supervisor = self.make_supervisor("ui-test")
        supervisor.logdir = Path("/fixture/logs")
        supervisor.owned_simulator, supervisor.kept_simulator, supervisor.keepable = UDID, True, True
        events = []
        with patch.object(supervisor, "run", side_effect=lambda phase, command, **kw: events.append((phase, command))), \
             patch.object(supervisor, "cooldown") as cooldown, patch.object(supervisor, "preflight") as preflight, \
             patch.object(guard, "simulator_state", return_value="Booted"), \
             patch.object(guard, "read", return_value=json.dumps(dict(totalTestCount=1, passedTests=1, failedTests=0, skippedTests=0))), \
             patch.object(Path, "write_text"):
            supervisor.execute()
        self.assertEqual([e[0] for e in events], ["build-for-testing", "simulator-ready", "ui-test"])
        self.assertEqual(events[1][1], ["/usr/bin/xcrun", "simctl", "bootstatus", UDID])
        cooldown.assert_not_called()
        preflight.assert_not_called()
        self.assertTrue(supervisor.keepable)

    def test_kept_device_that_went_away_is_booted_the_usual_way(self):
        self.isolate_simulated_build()
        supervisor = self.make_supervisor()
        supervisor.logdir = Path("/fixture/logs")
        supervisor.owned_simulator, supervisor.kept_simulator, supervisor.keepable = UDID, True, True
        events = []
        with patch.object(supervisor, "run", side_effect=lambda phase, command, **kw: events.append(phase)), \
             patch.object(supervisor, "cooldown", side_effect=events.append), \
             patch.object(supervisor, "preflight", side_effect=lambda: events.append("recheck")), \
             patch.object(guard, "simulator_state", return_value="Shutdown"), \
             patch.object(guard, "read", return_value=json.dumps(dict(totalTestCount=1, passedTests=1, failedTests=0, skippedTests=0))), \
             patch.object(Path, "write_text"):
            supervisor.execute()
        self.assertEqual(events, ["build-for-testing", "before-simulator-boot", "recheck", "simulator-boot",
                                  "simulator-ready", "before-test-execution", "test"])
        self.assertFalse(supervisor.kept_simulator)

    def test_broken_kept_device_and_unstarted_runner_are_not_kept(self):
        self.isolate_simulated_build()
        supervisor = self.make_supervisor()
        supervisor.owned_simulator, supervisor.kept_simulator, supervisor.keepable = UDID, True, True
        def run(phase, command, **kw):
            if phase == "simulator-ready":
                raise guard.PhaseFailure("bootstatus failed")
        with patch.object(supervisor, "run", side_effect=run), patch.object(guard, "simulator_state", return_value="Booted"):
            with self.assertRaises(guard.PhaseFailure):
                supervisor.execute()
        self.assertFalse(supervisor.keepable)
        with tempfile.TemporaryDirectory() as directory:
            for text, started in (("Testing started\nRunner crashed", False),
                                  ("Test Case '-[JerreaderTests.A testB]' failed (1.0 seconds).", True)):
                supervisor = self.make_supervisor()
                supervisor.logdir = Path(directory)
                def run(phase, command, **kw):
                    if phase == "test":
                        supervisor.sequence = 4
                        (Path(directory) / "04-test.log").write_text(text)
                        raise guard.PhaseFailure("tests failed")
                with patch.object(supervisor, "run", side_effect=run), patch.object(supervisor, "cooldown"), \
                     patch.object(supervisor, "preflight"):
                    with self.assertRaises(guard.PhaseFailure):
                        supervisor.execute()
                self.assertEqual(supervisor.keepable, started)

    def test_preflight_accepts_only_the_claimed_kept_device(self):
        other = "AAAAAAAA-AAAA-AAAA-AAAA-AAAAAAAAAAAA"
        supervisor = self.make_supervisor()
        supervisor.owned_simulator = UDID
        with patch.object(supervisor, "check"), patch.object(supervisor, "devices", return_value=[dict(udid=UDID, state="Booted")]):
            supervisor.preflight()
        with patch.object(supervisor, "check"), \
             patch.object(supervisor, "devices", return_value=[dict(udid=UDID, state="Booted"), dict(udid=other, state="Booted")]):
            with self.assertRaises(guard.SafetyError):
                supervisor.preflight()

    def test_ui_mode_only_runs_ui_tests(self):
        supervisor = self.make_supervisor("ui-test")
        self.assertIn("-only-testing:JerreaderUITests", supervisor.test_arguments())
        self.assertNotIn("-only-testing:JerreaderTests", supervisor.test_arguments())

    def test_cooldown_requires_continuous_safe_interval(self):
        supervisor = self.make_supervisor()
        samples = [good_sample(), dict(good_sample(), load=21), good_sample(), good_sample()]
        with patch.object(supervisor, "check", side_effect=samples) as check, \
             patch.object(guard, "COOL_SECONDS", 0.015), patch.object(guard, "POLL_SECONDS", 0.02), \
             patch.object(guard, "COOL_TIMEOUT", 1):
            supervisor.cooldown("fixture")
        self.assertEqual(check.call_count, 4)

    def test_cooldown_timeout_continues_because_load_alone_never_stops_a_run(self):
        # 2026-11-13: was a SafetyError; a simulator boot can hold load above
        # the settle target for longer than the wait.
        supervisor = self.make_supervisor()
        with patch.object(supervisor, "check", return_value=dict(good_sample(), load=250)) as check, \
             patch.object(guard, "POLL_SECONDS", 0.01), patch.object(guard, "COOL_TIMEOUT", 0.05):
            supervisor.cooldown("fixture")
        self.assertGreaterEqual(check.call_count, 2)

    def test_cooldown_still_stops_on_memory(self):
        supervisor = self.make_supervisor()
        with patch.object(guard, "health", return_value=dict(good_sample(), load=250, memory_free=10)), \
             patch.object(guard, "check_foreign", return_value=set()), \
             patch.object(guard, "POLL_SECONDS", 0.01), patch.object(guard, "COOL_TIMEOUT", 0.05):
            with self.assertRaises(guard.SafetyError):
                supervisor.cooldown("fixture")

    def test_real_child_is_terminated_on_health_abort_and_other_group_survives(self):
        # Only tiny Python sleepers; validate actual process-group cleanup, not mock kill calls.
        with tempfile.TemporaryDirectory(dir=guard.ROOT / ".build") as directory:
            supervisor = self.make_supervisor()
            supervisor.logdir = Path(directory)
            unrelated = subprocess.Popen([sys.executable, "-c", "import signal; signal.pause()"], start_new_session=True)
            original_stop = supervisor.stop_group
            stopped = []
            child_file = Path(directory) / "child.pid"
            source = ("import subprocess,sys,signal; from pathlib import Path; "
                      "child=subprocess.Popen([sys.executable,'-c','import signal; signal.pause()']); "
                      "Path(sys.argv[1]).write_text(str(child.pid)); signal.pause()")
            def checked(phase, **kwargs):
                if kwargs.get("starting"):
                    return good_sample()
                deadline = time.monotonic() + 3
                while not child_file.exists() and time.monotonic() < deadline:
                    time.sleep(0.01)
                self.assertTrue(child_file.exists(), "fixture descendant failed to start")
                raise guard.SafetyError("thermal throttling")
            def stop(process):
                original_stop(process)
                stopped.append(process)
            try:
                with patch.object(supervisor, "wait_for_turn"), patch.object(supervisor, "check", side_effect=checked), \
                     patch.object(supervisor, "stop_group", side_effect=stop):
                    with self.assertRaises(guard.SafetyError):
                        supervisor.run("fixture", [sys.executable, "-c", source, str(child_file)])
                self.assertEqual(len(stopped), 1)
                self.assertIsNotNone(stopped[0].poll())
                self.assertIsNone(unrelated.poll())
                child_pid = int(child_file.read_text())
                status = subprocess.run(["/bin/ps", "-o", "stat=", "-p", str(child_pid)],
                                        text=True, capture_output=True, timeout=8).stdout.strip()
                self.assertTrue(not status or status.startswith("Z"), "descendant still running")
            finally:
                if unrelated.poll() is None:
                    os.killpg(unrelated.pid, signal.SIGTERM)
                    unrelated.wait(timeout=5)


class KeptSimulatorTests(unittest.TestCase):
    """2026-12-06: a test run leaves its device booted for the next test run on it."""
    DEVELOPER = "/fixture/Xcode/Contents/Developer"

    def make_supervisor(self, mode="test", **extra):
        return guard.Supervisor(test_options(mode, **extra) if mode in ("test", "ui-test") else guard.options([mode], extra),
                                Path(self.DEVELOPER), {"DEVELOPER_DIR": self.DEVELOPER})

    @contextlib.contextmanager
    def tempdir(self):
        with tempfile.TemporaryDirectory() as directory, patch.object(guard.tempfile, "gettempdir", return_value=directory):
            yield Path(directory)

    def test_lease_round_trip_and_malformed_files_mean_no_lease(self):
        with self.tempdir():
            self.assertIsNone(guard.read_simulator_lease())
            guard.write_simulator_lease(UDID, 1234.5, self.DEVELOPER)
            self.assertEqual(guard.read_simulator_lease(), dict(udid=UDID, expires=1234.5, developer=self.DEVELOPER))
            self.assertEqual(guard.simulator_lease_path().stat().st_mode & 0o777, 0o600)
            for text in ("", "[]", json.dumps(dict(udid=UDID, expires=1, developer="relative")),
                         json.dumps(dict(udid="all", expires=1, developer=self.DEVELOPER)),
                         json.dumps(dict(udid=UDID, expires="soon", developer=self.DEVELOPER)),
                         json.dumps(dict(udid=UDID, expires=True, developer=self.DEVELOPER)),
                         json.dumps(dict(udid=UDID + " booted", expires=1, developer=self.DEVELOPER))):
                guard.simulator_lease_path().write_text(text)
                self.assertIsNone(guard.read_simulator_lease())
            guard.drop_simulator_lease()
            guard.drop_simulator_lease()
            self.assertFalse(guard.simulator_lease_path().exists())

    def test_test_run_reuses_its_booted_kept_device(self):
        with self.tempdir():
            guard.write_simulator_lease(UDID, time.time() + 100, self.DEVELOPER)
            supervisor = self.make_supervisor("ui-test")
            with patch.object(guard, "simulator_state", return_value="Booted"), \
                 patch.object(guard, "shut_down_kept_simulator") as shutdown:
                supervisor.claim_kept_simulator()
            shutdown.assert_not_called()
            self.assertEqual(supervisor.owned_simulator, UDID)
            self.assertTrue(supervisor.kept_simulator and supervisor.keepable)
            self.assertIsNone(guard.read_simulator_lease())

    def test_other_runs_shut_the_kept_device_down_first(self):
        other = "AAAAAAAA-AAAA-AAAA-AAAA-AAAAAAAAAAAA"
        for mode, extra in (("build", {}), ("host-test", {}), ("android", {}),
                            ("test", dict(JERREADER_SIMULATOR_DESTINATION="platform=iOS Simulator,id=" + other))):
            with self.tempdir():
                guard.write_simulator_lease(UDID, time.time() + 100, self.DEVELOPER)
                supervisor = self.make_supervisor(mode, **extra)
                with patch.object(guard, "simulator_state", return_value="Booted"), \
                     patch.object(guard, "shut_down_kept_simulator") as shutdown:
                    supervisor.claim_kept_simulator()
                shutdown.assert_called_once_with(UDID, self.DEVELOPER)
                self.assertIsNone(supervisor.owned_simulator)
                self.assertFalse(supervisor.kept_simulator)
                self.assertIsNone(guard.read_simulator_lease())

    def test_stale_or_absent_lease_claims_nothing(self):
        with self.tempdir():
            for expires in (None, time.time() - guard.SIMULATOR_KEEP_GRACE - 5):
                if expires:
                    guard.write_simulator_lease(UDID, expires, self.DEVELOPER)
                supervisor = self.make_supervisor()
                with patch.object(guard, "simulator_state") as state, patch.object(guard, "shut_down_kept_simulator") as shutdown:
                    supervisor.claim_kept_simulator()
                state.assert_not_called()
                shutdown.assert_not_called()
                self.assertIsNone(supervisor.owned_simulator)
                self.assertIsNone(guard.read_simulator_lease())

    def test_kept_device_found_shut_down_or_half_booted(self):
        with self.tempdir():
            for state, stops in (("Shutdown", False), ("Booting", True), (None, True)):
                guard.write_simulator_lease(UDID, time.time() + 100, self.DEVELOPER)
                supervisor = self.make_supervisor()
                with patch.object(guard, "simulator_state", return_value=state), \
                     patch.object(guard, "shut_down_kept_simulator") as shutdown:
                    supervisor.claim_kept_simulator()
                self.assertEqual(shutdown.called, stops)
                self.assertIsNone(supervisor.owned_simulator)

    def test_device_another_tool_is_driving_is_left_alone(self):
        table = "\n".join(["10 10 Python /x/safe_ios_validation.py _reap-simulator " + UDID + " 1.0",
                           "20 20 xcodebuild /X/usr/bin/xcodebuild test-without-building -destination platform=iOS Simulator,id=" + UDID.lower(),
                           "30 30 simctl /X/usr/bin/simctl bootstatus AAAAAAAA-AAAA-AAAA-AAAA-AAAAAAAAAAAA"])
        with patch.object(guard.os, "getpgid", return_value=99):
            self.assertTrue(guard.simulator_in_foreign_use(UDID, table))
            self.assertFalse(guard.simulator_in_foreign_use(UDID, "\n".join(table.splitlines()[::2])))
        with patch.object(guard.os, "getpgid", return_value=20):
            self.assertFalse(guard.simulator_in_foreign_use(UDID, table))
        with patch.object(guard.os, "getpgid", return_value=99), patch.object(guard, "read", return_value=table), \
             patch.object(guard.subprocess, "run") as run:
            guard.shut_down_kept_simulator(UDID, self.DEVELOPER)
        run.assert_not_called()

    def test_shutdown_of_kept_device_targets_one_udid_with_its_own_xcode(self):
        with patch.object(guard, "read", return_value=""), \
             patch.object(guard.subprocess, "run", return_value=subprocess.CompletedProcess([], 0)) as run:
            guard.shut_down_kept_simulator(UDID, self.DEVELOPER)
        self.assertEqual(run.call_args.args[0], ["/usr/bin/xcrun", "simctl", "shutdown", UDID])
        self.assertEqual(run.call_args.kwargs["env"]["DEVELOPER_DIR"], self.DEVELOPER)
        with patch.object(guard, "read", return_value=""), \
             patch.object(guard.subprocess, "run", return_value=subprocess.CompletedProcess([], 149)), \
             patch.object(guard, "simulator_state", return_value="Shutdown"):
            guard.shut_down_kept_simulator(UDID, self.DEVELOPER)
        with patch.object(guard, "read", return_value=""), \
             patch.object(guard.subprocess, "run", return_value=subprocess.CompletedProcess([], 1)), \
             patch.object(guard, "simulator_state", return_value="Booted"):
            with self.assertRaises(guard.SafetyError):
                guard.shut_down_kept_simulator(UDID, self.DEVELOPER)

    def test_release_keeps_a_healthy_device_and_starts_one_detached_reaper(self):
        with self.tempdir():
            supervisor = self.make_supervisor("ui-test")
            supervisor.owned_simulator, supervisor.keepable, supervisor.latest = UDID, True, good_sample()
            before = time.time()
            with patch.object(guard, "simulator_state", return_value="Booted"), \
                 patch.object(guard.subprocess, "Popen") as popen, patch.object(supervisor, "shutdown_owned") as shutdown:
                supervisor.release_simulator(True)
            shutdown.assert_not_called()
            lease = guard.read_simulator_lease()
            self.assertEqual((lease["udid"], lease["developer"]), (UDID, self.DEVELOPER))
            self.assertTrue(before + 299 <= lease["expires"] <= time.time() + 301)
            command = popen.call_args.args[0]
            self.assertEqual(command[2:4], ["_reap-simulator", UDID])
            self.assertEqual(float(command[4]), lease["expires"])
            self.assertTrue(popen.call_args.kwargs["start_new_session"])
            for stream in ("stdin", "stdout", "stderr"):
                self.assertEqual(popen.call_args.kwargs[stream], subprocess.DEVNULL)
            self.assertIsNone(supervisor.owned_simulator)
            self.assertTrue(supervisor.left_booted)

    def test_release_shuts_down_whenever_keeping_is_not_clearly_safe(self):
        cases = [dict(keep=False), dict(keepable=False), dict(seconds="0"), dict(state="Shutdown"), dict(state=None),
                 dict(latest=dict(good_sample(), memory_free=10)), dict(latest=None)]
        for case in cases:
            with self.tempdir():
                supervisor = self.make_supervisor("test", JERREADER_SIMULATOR_KEEP_SECONDS=case.get("seconds", "300"))
                supervisor.owned_simulator, supervisor.keepable = UDID, case.get("keepable", True)
                supervisor.latest = case.get("latest", good_sample())
                with patch.object(guard, "simulator_state", return_value=case.get("state", "Booted")), \
                     patch.object(guard.subprocess, "Popen") as popen, \
                     patch.object(guard.subprocess, "run", return_value=subprocess.CompletedProcess([], 0)) as run:
                    supervisor.release_simulator(case.get("keep", True))
                popen.assert_not_called()
                self.assertEqual(run.call_args.args[0], ["/usr/bin/xcrun", "simctl", "shutdown", UDID], case)
                self.assertIsNone(guard.read_simulator_lease())
                self.assertFalse(supervisor.left_booted)

    def test_release_falls_back_to_shutdown_when_the_reaper_cannot_start(self):
        with self.tempdir():
            supervisor = self.make_supervisor()
            supervisor.owned_simulator, supervisor.keepable, supervisor.latest = UDID, True, good_sample()
            with patch.object(guard, "simulator_state", return_value="Booted"), \
                 patch.object(guard.subprocess, "Popen", side_effect=OSError("no fork")), \
                 patch.object(guard.subprocess, "run", return_value=subprocess.CompletedProcess([], 0)) as run:
                supervisor.release_simulator(True)
            self.assertEqual(run.call_args.args[0], ["/usr/bin/xcrun", "simctl", "shutdown", UDID])
            self.assertIsNone(guard.read_simulator_lease())

    def test_real_reaper_started_under_the_host_lock_does_not_hold_it(self):
        # flock belongs to the open file: a helper that inherited the descriptor
        # would keep the host locked for its whole wait and stall every later run.
        with self.tempdir():
            supervisor = self.make_supervisor()
            supervisor.owned_simulator, supervisor.keepable, supervisor.latest = UDID, True, good_sample()
            started = []
            real = subprocess.Popen
            def spawn(*args, **kwargs):
                started.append(real(*args, **kwargs))
                return started[-1]
            try:
                with guard.validation_lock():
                    with patch.object(guard, "simulator_state", return_value="Booted"), \
                         patch.object(guard.subprocess, "Popen", side_effect=spawn):
                        supervisor.release_simulator(True)
                self.assertEqual(len(started), 1)
                self.assertIsNone(started[0].poll(), "the helper should still be waiting")
                with guard.validation_lock():
                    pass
                self.assertNotEqual(os.getpgid(started[0].pid), os.getpgid(0))
            finally:
                for child in started:
                    if child.poll() is None:
                        child.kill()
                    child.wait(timeout=5)

    def test_release_without_a_device_does_nothing(self):
        supervisor = self.make_supervisor("build")
        with patch.object(guard.subprocess, "run") as run, patch.object(guard.subprocess, "Popen") as popen:
            supervisor.release_simulator(True)
        run.assert_not_called()
        popen.assert_not_called()

    def test_reaper_shuts_down_only_an_unclaimed_expired_lease(self):
        with self.tempdir(), patch.object(guard, "POLL_SECONDS", 0.01):
            expires = time.time() + 0.05
            guard.write_simulator_lease(UDID, expires, self.DEVELOPER)
            with patch.object(guard, "shut_down_kept_simulator") as shutdown:
                self.assertEqual(guard.reap_simulator(UDID, expires), 0)
            shutdown.assert_called_once_with(UDID, self.DEVELOPER)
            self.assertIsNone(guard.read_simulator_lease())
            self.assertGreaterEqual(time.time(), expires)
            # Claimed (file gone) or renewed (new expiry) while it slept: not this reaper's device any more.
            for renewed in (False, True):
                expires = time.time() + 0.05
                if renewed:
                    guard.write_simulator_lease(UDID, expires + 300, self.DEVELOPER)
                with patch.object(guard, "shut_down_kept_simulator") as shutdown:
                    self.assertEqual(guard.reap_simulator(UDID, expires), 0)
                shutdown.assert_not_called()
                self.assertEqual(guard.read_simulator_lease() is not None, renewed)

    def test_reaper_waits_for_a_running_job_which_then_takes_the_lease(self):
        with self.tempdir(), patch.object(guard, "POLL_SECONDS", 0.01):
            expires = time.time() - 1
            guard.write_simulator_lease(UDID, expires, self.DEVELOPER)
            naps = []
            def nap(seconds):
                naps.append(seconds)
                if len(naps) == 3:
                    guard.drop_simulator_lease()  # the lock owner claims it
            with guard.validation_lock(), patch.object(guard.time, "sleep", side_effect=nap), \
                 patch.object(guard, "shut_down_kept_simulator") as shutdown:
                self.assertEqual(guard.reap_simulator(UDID, expires), 0)
            shutdown.assert_not_called()
            self.assertEqual(len(naps), 3)

    def test_reaper_drops_the_lease_even_when_shutdown_fails(self):
        with self.tempdir(), patch.object(guard, "POLL_SECONDS", 0.01):
            expires = time.time() - 1
            guard.write_simulator_lease(UDID, expires, self.DEVELOPER)
            with patch.object(guard, "shut_down_kept_simulator", side_effect=guard.SafetyError("stuck")) as shutdown:
                self.assertEqual(guard.reap_simulator(UDID, expires), 0)
            shutdown.assert_called_once()
            self.assertIsNone(guard.read_simulator_lease())

    def test_reaper_entry_rejects_anything_but_a_udid_and_a_time(self):
        for argv in (["_reap-simulator"], ["_reap-simulator", "all", "1"], ["_reap-simulator", UDID, "soon"],
                     ["_reap-simulator", UDID, "1", "extra"]):
            with patch.object(guard, "reap_simulator") as reap:
                self.assertEqual(guard.main(argv), 2)
            reap.assert_not_called()
        with patch.object(guard, "reap_simulator", return_value=0) as reap:
            self.assertEqual(guard.main(["_reap-simulator", UDID.lower(), "12.5"]), 0)
        reap.assert_called_once_with(UDID, 12.5)

    def test_real_detached_reaper_outlives_its_parent_and_ends_once_the_lease_is_taken(self):
        with self.tempdir() as directory:
            expires = time.time() + 60
            guard.write_simulator_lease(UDID, expires, self.DEVELOPER)
            source = ("import sys; sys.path.insert(0,sys.argv[1]); import safe_ios_validation as g; "
                      "g.tempfile.gettempdir=lambda:sys.argv[2]; g.POLL_SECONDS=0.05; "
                      "sys.exit(g.reap_simulator(sys.argv[3], float(sys.argv[4])))")
            child = subprocess.Popen([sys.executable, "-c", source, str(guard.ROOT / "scripts"), str(directory), UDID,
                                      repr(expires)], stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                                     stderr=subprocess.DEVNULL, start_new_session=True)
            try:
                time.sleep(0.3)
                self.assertIsNone(child.poll())
                guard.drop_simulator_lease()
                self.assertEqual(child.wait(timeout=5), 0)
            finally:
                if child.poll() is None:
                    child.kill(); child.wait(timeout=5)


class MainFlowTests(unittest.TestCase):
    """The whole entry point with the supervisor's phases replaced; never the real host lock."""

    def run_main(self, root, directory, env, execute=None, claim=None):
        order = []
        def claimed():
            order.append("claim")
            if claim:
                raise claim
        with patch.object(guard, "ROOT", root), patch.dict(os.environ, env, clear=True), \
             patch.object(guard.tempfile, "gettempdir", return_value=directory), \
             patch.object(guard, "read", return_value=""), \
             patch.object(guard.Supervisor, "claim_kept_simulator", side_effect=claimed), \
             patch.object(guard.Supervisor, "wait_for_turn", side_effect=lambda phase: order.append("queue")), \
             patch.object(guard.Supervisor, "preflight", side_effect=lambda: order.append("preflight")), \
             patch.object(guard.Supervisor, "execute", side_effect=lambda: order.append("execute") or (execute and (_ for _ in ()).throw(execute))), \
             patch.object(guard.Supervisor, "release_simulator", side_effect=lambda keep: order.append(("release", keep))):
            code = guard.main(["ui-test"])
        newest = max((root / ".build/SafeValidationLogs").iterdir(), key=lambda p: p.stat().st_mtime_ns)
        return code, order, json.loads((newest / "summary.json").read_text())

    def test_device_is_kept_after_a_pass_or_a_phase_failure_and_never_after_a_stop(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory).resolve() / "repo"
            (root / "Jerreader.xcodeproj").mkdir(parents=True)
            (root / "Jerreader.xcodeproj/project.pbxproj").write_text("{}")
            developer = root / "Xcode/Contents/Developer"
            (developer / "usr/bin").mkdir(parents=True)
            (developer / "Platforms/iPhoneOS.platform").mkdir(parents=True)
            (developer / "usr/bin/xcodebuild").write_text("#!/bin/sh\n")
            (developer / "usr/bin/xcodebuild").chmod(0o755)
            env = dict(JERREADER_ALLOW_SIMULATOR="1", DEVELOPER_DIR=str(developer),
                       JERREADER_SIMULATOR_DESTINATION="platform=iOS Simulator,id=" + UDID)
            previous = Path.cwd()
            os.chdir(root)
            try:
                full = ["claim", "queue", "preflight", "execute"]
                for execute, code, outcome, keep in ((None, 0, "passed", True),
                                                     (guard.PhaseFailure("tests failed"), 1, "phase-failed", True),
                                                     (guard.SafetyError("deadline"), 1, "safety-stopped", False),
                                                     (guard.QueueTimeout("queue"), 2, "queue-timeout", False),
                                                     (KeyboardInterrupt(), 130, "interrupted", False)):
                    result, order, summary = self.run_main(root, directory, env, execute=execute)
                    self.assertEqual((result, order, summary["outcome"]), (code, full + [("release", keep)], outcome))
                    self.assertEqual((summary["jobs"], summary["simulator_reused"], summary["simulator_left_booted"]),
                                     ("4", False, False))
                # A kept device that cannot be taken over stops the run before anything is launched.
                result, order, summary = self.run_main(root, directory, env, claim=guard.SafetyError("stuck device"))
                self.assertEqual((result, order, summary["outcome"]), (1, ["claim", ("release", False)], "safety-stopped"))
            finally:
                os.chdir(previous)


class AndroidDeviceSafetyTests(unittest.TestCase):
    def test_upgrade_requires_the_previous_apks_to_match_their_build_and_signer(self):
        import hashlib
        from android_device_validation import upgrade_inputs
        with tempfile.TemporaryDirectory() as tmp, patch("package_release_apk.certificate") as cert:
            folder = Path(tmp)
            proof = dict(profile="release", run="old", artifacts={})
            files = []
            for variant in ("debug", "release"):
                apk = folder / ("androidApp-x86_64-" + variant + ".apk")
                apk.write_bytes(variant.encode())
                proof["artifacts"]["apk/" + variant + "/" + apk.name] = hashlib.sha256(apk.read_bytes()).hexdigest()
                files.append(apk)
            (folder / "build-stamp.json").write_text(json.dumps(proof))
            cert.return_value = ["signed"]
            self.assertEqual(upgrade_inputs(folder, "new", "signer"), files)
            cert.side_effect = [["signed"], ["signed"], ["other"]]
            with self.assertRaisesRegex(RuntimeError, "identity mismatch"):
                upgrade_inputs(folder, "new", "signer")
            cert.side_effect = None
            files[0].write_bytes(b"stale")
            with self.assertRaisesRegex(RuntimeError, "identity mismatch"):
                upgrade_inputs(folder, "new", "signer")

    def test_completed_ui_evidence_survives_a_later_interrupted_pull(self):
        from android_device_validation import preserve_screenshots
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory)
            def completed(args):
                destination = Path(args[-1])
                self.assertFalse(destination.exists())
                destination.mkdir()
                (destination / "android-learning.png").write_bytes(b"verified screen")
            preserve_screenshots(completed, output, "ui-1")
            self.assertEqual((output / "screenshots/android-learning.png").read_bytes(), b"verified screen")
            def interrupted(args):
                destination = Path(args[-1])
                destination.mkdir()
                (destination / "android-learning.png").write_bytes(b"partial transfer")
                raise RuntimeError("owned test process interrupted")
            with self.assertRaises(RuntimeError): preserve_screenshots(interrupted, output, "ui-2")
            self.assertEqual((output / "screenshots/android-learning.png").read_bytes(), b"verified screen")

    def test_repeated_pulls_keep_old_frames_when_a_name_is_reused(self):
        from android_device_validation import preserve_screenshots
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory)
            def pull(args):
                folder = Path(args[-1])
                folder.mkdir()
                (folder / "page.png").write_bytes(frame)
            for index, frame in enumerate((b"first", b"first", b"other")):
                preserve_screenshots(pull, output, str(index))
            self.assertEqual((output / "screenshots/page.png").read_bytes(), b"other")
            for index in range(2):
                self.assertEqual((output / f"screenshot-snapshot-{index}/page.png").read_bytes(), b"first")
            with patch("os.link", side_effect=OSError):
                preserve_screenshots(pull, output, "fallback")
            self.assertEqual((output / "screenshot-snapshot-fallback/page.png").read_bytes(), b"other")

    def test_guest_cpu_count_is_bounded_and_opt_in(self):
        from android_device_validation import guest_cores
        self.assertEqual(guest_cores({}), 2)
        self.assertEqual(guest_cores({"JERREADER_ANDROID_GUEST_CORES": "4"}), 4)
        for invalid in ("", "8", "0", "2 -wipe-data"):
            with self.subTest(invalid=invalid), self.assertRaises(RuntimeError):
                guest_cores({"JERREADER_ANDROID_GUEST_CORES": invalid})

    def test_guest_boot_anr_blocks_tests_even_without_lastanr_report(self):
        from android_device_validation import verify_guest_startup
        verify_guest_startup("WINDOW MANAGER WINDOWS\nWindow #0: Launcher", "boot_progress_enable_screen: 123")
        with self.assertRaises(RuntimeError):
            verify_guest_startup("Application Not Responding: com.android.systemui", "")
        with self.assertRaises(RuntimeError):
            verify_guest_startup("WINDOW MANAGER WINDOWS\nWindow #0: Launcher", "I am_anr  : [0,889,com.android.systemui,550026765,executing service]")
        for windows, events in (("", "boot_progress"), ("WINDOW MANAGER WINDOWS\nDUMP TIMEOUT", "boot_progress"),
                                ("WINDOW MANAGER WINDOWS", "")):
            with self.subTest(windows=windows, events=events), self.assertRaises(RuntimeError):
                verify_guest_startup(windows, events)

    def test_temporary_guest_replaces_only_the_two_test_packages(self):
        from android_device_validation import clean_temporary_test_apps
        calls = []
        def command(args):
            calls.append(args)
            return ("package:com.jerreader.android\npackage:com.jerreader.android.test\n"
                    "package:com.other.app\n") if args[0] == "shell" else "Success\n"
        clean_temporary_test_apps(command)
        self.assertEqual(calls[1:], [["uninstall", "com.jerreader.android.test"], ["uninstall", "com.jerreader.android"]])
        with self.assertRaises(RuntimeError):
            clean_temporary_test_apps(lambda args: "package:com.jerreader.android" if args[0] == "shell" else "Failure")

    def test_first_screenshot_review_is_local_to_this_job_and_fails_closed(self):
        from android_device_validation import review_first_screenshots
        with tempfile.TemporaryDirectory() as root, contextlib.redirect_stdout(None):
            job = Path(root)
            with self.assertRaisesRegex(RuntimeError, "no screenshots"):
                review_first_screenshots(job, timeout=0)
            pictures = job / "screenshots"
            pictures.mkdir()
            (pictures / "home.png").touch()
            with self.assertRaisesRegex(RuntimeError, "timed out"):
                review_first_screenshots(job, timeout=0)
            approval = job / "screenshots-approved"
            with patch("android_device_validation.time.sleep", side_effect=lambda _: approval.touch()):
                review_first_screenshots(job, timeout=3)
            with self.assertRaisesRegex(RuntimeError, "Stale"):
                review_first_screenshots(job, timeout=0)

    def test_android_ui_scope_is_reviewed_and_cannot_apply_to_other_modes(self):
        env = {"JERREADER_ALLOW_SIMULATOR": "1", "JERREADER_SIMULATOR_DESTINATION": "platform=Android,serial=emulator-5580,avd=QA",
               "JERREADER_ANDROID_VALIDATION_SCOPE": "ui"}
        self.assertEqual(guard.options(["android-test"], env)["android_scope"], "ui")
        for mode, value in (("android-test", "arbitrary"), ("doctor", "ui")):
            with self.assertRaises(guard.SafetyError): guard.options([mode], dict(env, JERREADER_ANDROID_VALIDATION_SCOPE=value))

    def test_android_reviewed_suite_cannot_pass_with_missing_or_skipped_tests(self):
        from android_device_validation import verify_report
        report = "INSTRUMENTATION_STATUS_CODE: 0\nOK (1 test)\nINSTRUMENTATION_CODE: -1"
        with self.assertRaises(RuntimeError): verify_report(report, minimum_tests=4)
        with self.assertRaises(RuntimeError): verify_report("OK (4 tests)\nINSTRUMENTATION_CODE: -1", minimum_tests=4)
        self.assertEqual(verify_report("INSTRUMENTATION_STATUS_CODE: 0\n" * 4 + "OK (4 tests)\nINSTRUMENTATION_CODE: -1", minimum_tests=4), 4)

    def test_serial_instrumentation_results_require_every_chunk_to_finish(self):
        from android_device_validation import verify_report
        one = "INSTRUMENTATION_STATUS_CODE: 0\nOK (1 test)\nINSTRUMENTATION_CODE: -1\n"
        self.assertEqual(verify_report(one * 4, minimum_tests=4), 4)
        with self.assertRaises(RuntimeError): verify_report(one * 3 + "OK (1 test)", minimum_tests=4)
        with self.assertRaises(RuntimeError): verify_report(one * 4 + "FAILURES!!!", minimum_tests=4)

    def test_offline_guest_state_must_be_confirmed_before_testing(self):
        from android_device_validation import verify_offline_guest
        def state(airplane, wifi):
            return lambda args: airplane if args[-1] == "airplane_mode_on" else wifi
        verify_offline_guest(state("1\n", "0\n"))
        for airplane, wifi in (("0", "0"), ("1", "1"), ("null", "0")):
            with self.assertRaises(RuntimeError): verify_offline_guest(state(airplane, wifi))

    def test_android_requires_explicit_approval_and_one_destination(self):
        for env in ({}, {"JERREADER_ALLOW_SIMULATOR": "1"}, {
            "JERREADER_ALLOW_SIMULATOR": "1", "JERREADER_SIMULATOR_DESTINATION": "platform=Android,serial=emulator-5580,avd=foo -wipe-data"}):
            with self.assertRaises(guard.SafetyError): guard.options(["android-test"], env)
        self.assertEqual(guard.options(["android-test"], {
            "JERREADER_ALLOW_SIMULATOR": "1", "JERREADER_SIMULATOR_DESTINATION": "platform=Android,serial=emulator-5580,avd=QA"})["mode"], "android-test")

    def test_release_tab_expands_an_idle_dock_and_ignores_a_matching_title(self):
        from android_device_validation import release_tab_center
        bead = '<hierarchy><node content-desc="展开底栏" bounds="[12,700][62,750]"/></hierarchy>'
        title = '<node content-desc="书架" bounds="[0,10][80,60]"/>'
        expanded = '<hierarchy>' + title + '<node text="书架" bounds="[50,660][150,740]"/></hierarchy>'
        taps = []
        def expand(x, y):
            taps.append((x, y))
            return expanded
        self.assertEqual(release_tab_center(bead, "书架", expand), (100, 700))
        self.assertEqual(release_tab_center(expanded, "书架", expand), (100, 700))
        self.assertEqual(taps, [(37, 725)])
        with self.assertRaises(RuntimeError):
            release_tab_center(bead, "设置", lambda x, y: bead)
        with self.assertRaises(RuntimeError):
            release_tab_center(expanded, "设置", expand)

    def test_release_smoke_requires_visible_app_and_live_process(self):
        from android_device_validation import verify_release_launch
        hierarchy = '<hierarchy package="com.jerreader.android" text="书架 导入电子书" />'
        verify_release_launch("Status: ok", hierarchy, "1234\n")
        for start, ui, pid in (("Error", hierarchy, "1234"), ("Status: ok", "", "1234"), ("Status: ok", hierarchy, "")):
            with self.assertRaises(RuntimeError): verify_release_launch(start, ui, pid)
        for mode, value in (("build", "1"), ("android-test", "yes")):
            with self.assertRaises(guard.SafetyError):
                guard.options([mode], {"JERREADER_ANDROID_RELEASE_SMOKE": value})

    def test_release_smoke_books_are_valid_publications(self):
        import io, re, zipfile
        from android_device_validation import smoke_epub, smoke_pdf, SMOKE_TITLE
        with zipfile.ZipFile(io.BytesIO(smoke_epub())) as archive:
            first = archive.infolist()[0]
            self.assertEqual((first.filename, first.compress_type), ("mimetype", zipfile.ZIP_STORED))
            self.assertEqual(archive.read("mimetype"), b"application/epub+zip")
            self.assertIn(SMOKE_TITLE, archive.read("EPUB/package.opf").decode())
            self.assertIsNone(archive.testzip())
        pdf = smoke_pdf()
        self.assertTrue(pdf.startswith(b"%PDF-1.4") and pdf.rstrip().endswith(b"%%EOF"))
        start = int(re.search(rb"startxref\n(\d+)", pdf)[1])
        self.assertTrue(pdf[start:].startswith(b"xref"))
        offsets = [int(v) for v in re.findall(rb"(\d{10}) 00000 n", pdf)]
        self.assertEqual(len(offsets), 6)
        for number, offset in enumerate(offsets, 1):
            self.assertTrue(pdf[offset:].startswith(str(number).encode() + b" 0 obj"))

    def test_release_smoke_reads_activity_and_ui_state(self):
        from android_device_validation import resumed_activity, node_center, verify_no_release_crash
        dump = ("  topResumedActivity=ActivityRecord{1a2b u0 com.jerreader.android/.reader.ReaderActivity t9}\n"
                "  ResumedActivity: ActivityRecord{1a2b u0 com.jerreader.android/.reader.ReaderActivity t9}")
        self.assertEqual(resumed_activity(dump), ".reader.ReaderActivity")
        self.assertIsNone(resumed_activity("topResumedActivity=ActivityRecord{1 u0 com.android.launcher/.Home t1}"))
        ui = ('<hierarchy><node text="" bounds="[0,0][10,10]"><node text="学习" content-desc="" '
              'bounds="[100,2400][300,2500]"/></node></hierarchy>')
        self.assertEqual(node_center(ui, "学习"), (200, 2450))
        with self.assertRaises(RuntimeError): node_center(ui, "设置")
        verify_no_release_crash("", "123\n", "123\n")
        for crashes, after in (("Process: com.jerreader.android, PID: 123", "123"), ("", ""), ("", "456")):
            with self.assertRaises(RuntimeError): verify_no_release_crash(crashes, "123", after)

    def test_release_smoke_rejects_reader_failure_and_broken_ml_kit(self):
        from android_device_validation import verify_release_reader, verify_release_components
        verify_release_reader('<hierarchy><node package="com.jerreader.android" text="第 1 页" /></hierarchy>', "pdf")
        for ui in ('<hierarchy><node package="com.jerreader.android" text="无法打开这本书" /></hierarchy>', ""):
            with self.assertRaises(RuntimeError): verify_release_reader(ui, "pdf")
        verify_release_components("I MlKitContext: ready\n")
        for log in ("W ComponentDiscovery: Invalid component registrar.\n",
                    "com.google.firebase.components.InvalidRegistrarException: Could not instantiate X\n"):
            with self.assertRaises(RuntimeError): verify_release_components(log)

    def test_release_split_reports_must_match_the_complete_selection(self):
        from package_release_apk import read_instrumentation
        selection = dict(android_scope="classes", android_classes=["a.One#first", "b.Two"], build_stamp="current")
        def log(name, method):
            return (f"INSTRUMENTATION_STATUS: class=com.jerreader.android.{name}\n"
                    f"INSTRUMENTATION_STATUS: test={method}\nINSTRUMENTATION_STATUS_CODE: 0\n"
                    "JERREADER_TEST_STAMP=current APP=current\nOK (1 test)\nINSTRUMENTATION_CODE: -1\n")
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            first, second = root / "instrumentation-ui-1.txt", root / "instrumentation-ui-2.txt"
            one, two = log("a.One", "first"), log("b.Two", "second")
            first.write_text(one)
            with self.assertRaises(ValueError): read_instrumentation(root, selection)
            second.write_text(two)
            self.assertEqual(read_instrumentation(root, selection), one + "\n" + two)
            self.assertFalse((root / "instrumentation.txt").exists())
            for invalid in (two, one.replace("first", "wrong"), one.replace("APP=current", "APP=old"),
                            one.replace("CODE: 0", "CODE: -3"), one + "FAILURES!!!\n"):
                first.write_text(invalid)
                with self.assertRaises((RuntimeError, ValueError)): read_instrumentation(root, selection)
            (root / "instrumentation.txt").write_text(one)
            self.assertEqual(read_instrumentation(root, dict(android_scope="full")), one)

    def test_release_package_requires_the_strengthened_smoke(self):
        from package_release_apk import verify_release_smoke
        opened = ("opened epub in ReaderActivity and returned to the library\n"
                  "opened pdf in ReaderActivity and returned to the library\n")
        verify_release_smoke(opened + "created every ML Kit component registrar\n")
        for smoke in (opened, "opened epub in ReaderActivity and returned to the library\n"
                      "created every ML Kit component registrar\n"):
            with self.assertRaises(ValueError): verify_release_smoke(smoke)

    def test_release_package_delivers_arm64_twin_of_validated_split(self):
        import zipfile
        from package_release_apk import abi_element, verify_split_pair
        elements = [dict(filters=[dict(filterType="ABI", value=abi)], outputFile=abi + ".apk")
                    for abi in ("arm64-v8a", "x86_64")]
        self.assertEqual(abi_element(elements, "x86_64")["outputFile"], "x86_64.apk")
        with self.assertRaises(ValueError): abi_element(elements, "armeabi-v7a")
        with tempfile.TemporaryDirectory() as directory:
            def apk(name, entries):
                path = Path(directory) / name
                with zipfile.ZipFile(path, "w") as archive:
                    for entry, data in entries.items(): archive.writestr(entry, data)
                return path
            common = {"classes.dex": b"dex", "resources.arsc": b"res", "META-INF/CERT.SF": b"sig"}
            validated = apk("x86.apk", {**common, "lib/x86_64/libtranslate_jni.so": b"x"})
            verify_split_pair(apk("arm.apk", {**common, "META-INF/CERT.SF": b"other",
                                              "lib/arm64-v8a/libtranslate_jni.so": b"a"}), validated)
            for name, entries in (
                ("dex.apk", {**common, "classes.dex": b"changed", "lib/arm64-v8a/libtranslate_jni.so": b"a"}),
                ("v7.apk", {**common, "lib/arm64-v8a/libtranslate_jni.so": b"a", "lib/armeabi-v7a/libtranslate_jni.so": b"a"}),
                ("missing.apk", {**common, "lib/arm64-v8a/libother.so": b"a"}),
            ):
                with self.assertRaises(ValueError): verify_split_pair(apk(name, entries), validated)

    def test_android_empty_or_failed_report_is_not_success(self):
        from android_device_validation import verify_report
        for report in ("", "OK (0 tests)\nINSTRUMENTATION_CODE: -1", "FAILURES!!!\nINSTRUMENTATION_CODE: -1", "OK (2 tests)"):
            with self.assertRaises(RuntimeError): verify_report(report)
        self.assertEqual(verify_report("OK (2 tests)\nINSTRUMENTATION_CODE: -1"), 2)


class BackgroundBuildTests(unittest.TestCase):
    """scripts/background_build.py: no launchd job and no build is started here."""

    def setUp(self):
        import background_build
        self.background = background_build

    def test_job_runs_outside_the_gui_session_from_the_mirror_only(self):
        background = self.background
        job = background.JOBS / "20261113-000000-ipa"
        definition = background.job_definition(job)
        # launchd rejects a user-domain job without this key (bootstrap error 5).
        self.assertEqual(definition["LimitLoadToSessionType"], "Background")
        self.assertEqual(definition["ProgramArguments"],
                         ["/usr/bin/python3", str(background.MIRROR / "scripts/background_build.py"), "run", str(job)])
        self.assertEqual(definition["WorkingDirectory"], str(background.MIRROR))
        self.assertNotIn("KeepAlive", definition)  # One attempt; never restarted.
        self.assertNotIn("DEVELOPER_DIR", definition["EnvironmentVariables"])
        home = str(Path.home())
        self.assertTrue(str(background.MIRROR).startswith(home + "/Library/Caches/"))

    def test_background_session_choice_is_explicit_and_scoped_to_one_job(self):
        key = "JERREADER_SESSION_ALLOW_EXTERNAL_ACTIVITY"
        job = self.background.JOBS / "20261213-000000-ipa"
        for value in ("0", "1", "invalid", ""):
            with self.subTest(value=value), patch.dict(self.background.os.environ, {
                    key: value, "JERREADER_ALLOW_SIMULATOR": "1", "UNRELATED_SECRET": "private"}):
                env = self.background.job_definition(job)["EnvironmentVariables"]
                self.assertEqual(env.get(key), "1" if value == "1" else None)
                self.assertNotIn("JERREADER_ALLOW_SIMULATOR", env)
                self.assertNotIn("UNRELATED_SECRET", env)

    def test_mirror_never_copies_signing_material_or_build_outputs(self):
        command = self.background.mirror_command()
        excluded = {command[i + 1] for i, value in enumerate(command) if value == "--exclude"}
        for pattern in ("/keystore.properties", "/local.properties", "*.jks", "*.keystore", "*.p12",
                        "*.mobileprovision", "/PrivateTestFixtures/", "/.build/", "/dist/", "/.git/", "/.tools/"):
            self.assertIn(pattern, excluded)
        self.assertIn("--delete", command)
        self.assertNotIn("--delete-excluded", command)  # The mirror keeps its own .build/.
        self.assertEqual(command[-2:], [str(guard.ROOT) + "/", str(self.background.MIRROR) + "/"])

    def test_submit_refuses_unknown_mode_simulator_modes_and_a_running_job(self):
        background = self.background
        for mode in ("test", "ui-test", "android", "android-test", "release"):
            with self.subTest(mode=mode), self.assertRaises(background.JobError):
                background.submit(mode)
        with patch.object(background, "service_state", return_value="running"), \
             patch.object(background.subprocess, "run") as launch:
            with self.assertRaises(background.JobError):
                background.submit("ipa")
        launch.assert_not_called()

    def test_vanished_job_is_reported_lost_not_running(self):
        background = self.background
        with tempfile.TemporaryDirectory(dir=guard.ROOT / ".build") as directory:
            job = Path(directory)
            older = Path(directory + "-older")
            background.write_json(job / "status.json", dict(state="running", mode="ipa", phase="build"))
            with patch.object(background, "job_directory", return_value=job), \
                 patch.object(background, "unload") as unload:
                with patch.object(background, "service_state", return_value="running"):
                    self.assertEqual(background.current(job)["state"], "running")
                    # launchd is running the newest job, not an older unfinished one.
                    with patch.object(background, "read_json", return_value=dict(state="running")), \
                         patch.object(background.time, "sleep"):
                        self.assertEqual(background.current(older)["outcome"], "lost")
                with patch.object(background, "service_state", return_value=None), \
                     patch.object(background.time, "sleep"):
                    lost = background.current(job)
                self.assertEqual((lost["state"], lost["outcome"]), ("finished", "lost"))
                unload.assert_not_called()
                background.write_json(job / "status.json", dict(state="finished", mode="ipa", outcome="passed"))
                with patch.object(background, "service_state", return_value="not running"):
                    self.assertEqual(background.current(job)["outcome"], "passed")
                unload.assert_called_once()  # The exited definition is removed from launchd.

    def test_collect_requires_a_passed_ipa_job(self):
        background = self.background
        with tempfile.TemporaryDirectory(dir=guard.ROOT / ".build") as directory:
            job = Path(directory)
            for status in (dict(state="finished", mode="build", outcome="passed"),
                           dict(state="finished", mode="ipa", outcome="failed")):
                background.write_json(job / "status.json", status)
                with patch.object(background, "job_directory", return_value=job), \
                     patch.object(background, "service_state", return_value=None), \
                     self.assertRaises(background.JobError):
                    background.collect(None)


if __name__ == "__main__":
    (guard.ROOT / ".build").mkdir(exist_ok=True)
    unittest.main()
