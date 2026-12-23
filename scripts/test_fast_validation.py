"""Fast, offline checks. All build output is synthetic and isolated."""
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import package_release_apk
import package_unsigned_ipa
import safe_ios_validation as guard
import validation_inputs as inputs
import validation_plan as plan
import validation_report as report


class Isolated(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.base = Path(tmp.name).resolve()
        self.root = self.base / "source"
        self.root.mkdir()
        self.data = self.base / "data"
        self.dev = self.base / "Xcode.app/Contents/Developer"
        (self.dev / "Platforms/iPhoneOS.platform").mkdir(parents=True)
        (self.dev / "usr/bin").mkdir(parents=True)
        (self.dev / "usr/bin/xcodebuild").touch(mode=0o755)
        self.env = {"JERREADER_BUILD_ROOT": str(self.data), "DEVELOPER_DIR": str(self.dev)}
        stub = patch.object(guard, "ROOT", self.root)
        stub.start()
        self.addCleanup(stub.stop)

    def write(self, name, text):
        file = self.root / name
        file.parent.mkdir(exist_ok=True, parents=True)
        file.write_text(text)
        return file

    def command(self, *args, **env):
        settings = {**self.env, **env}
        return guard.Supervisor(guard.options(list(args), settings), Path("/fixture/Xcode"), settings)

    def test_apple_identity_uses_selected_full_xcode(self):
        with patch.object(inputs.subprocess, "check_output", return_value=str(self.dev) + "\n") as select:
            identity = inputs.toolchain(self.root, self.env, "ios")
            self.assertEqual(identity["developer"], str(self.dev))
            with self.assertRaisesRegex(ValueError, "DEVELOPER_DIR"):
                inputs.toolchain(self.root, {"DEVELOPER_DIR": str(self.base)}, "ios")
            select.assert_not_called()
            self.assertEqual(inputs.toolchain(self.root, {}, "ios"), identity)
            self.assertEqual(select.call_args.args[0], ["/usr/bin/xcode-select", "-p"])
            select.return_value = ""
            with self.assertRaisesRegex(ValueError, "xcode-select"):
                inputs.toolchain(self.root, {}, "ios")
            select.side_effect = OSError()
            with self.assertRaisesRegex(ValueError, "xcode-select"):
                inputs.toolchain(self.root, {}, "host")

    def test_actual_xcode_command_points_to_the_verified_copy(self):
        source = self.write("Jerreader.xcodeproj/project.pbxproj", "fixture")
        self.write("Jerreader/Logic.swift", "a")
        s = self.command("build", JERREADER_XCODE_CACHE="1")
        s.prepare_ios_project()
        argv = s.common()
        project = Path(argv[argv.index("-project") + 1])
        self.assertEqual(project, s.data / "SafeIOSInputs/Jerreader.xcodeproj")
        self.assertNotEqual(project, source.parent)
        self.assertIn("COMPILATION_CACHE_ENABLE_CACHING=YES", argv)
        self.assertIn("COMPILER_INDEX_STORE_ENABLE=NO", argv)
        self.assertEqual((project / "project.pbxproj").read_text(), "fixture")
        stamp = s.ios_stamp()
        s.prepare_ios_project()
        self.assertEqual(s.ios_stamp(), stamp)
        source.write_text("edited")
        with self.assertRaises(guard.SafetyError):
            s.ios_stamp()
        (self.root / "Jerreader/Logic.swift").unlink()
        s.prepare_ios_project()
        self.assertNotEqual(s.ios_stamp(), stamp)
        self.assertFalse((project.parent / "Jerreader/Logic.swift").exists())

    def test_device_sdk_matches_gradle_without_exported_environment(self):
        sdk = self.base / "fake sdk"
        self.write("local.properties", "sdk.dir=" + str(sdk) + "\n")
        with self.assertRaises(ValueError):
            inputs.device_tools(self.root, {})
        for tool in ("platform-tools/adb", "emulator/emulator"):
            self.write(sdk / tool, "fake").chmod(0o700)
        self.assertEqual(inputs.device_tools(self.root, {}), sdk)
        self.assertEqual(inputs.toolchain(self.root, {}, "android")["sdk"], str(sdk))
        self.assertEqual(inputs.android_sdk(self.root, {"ANDROID_HOME": "/other"}), sdk)
        (self.root / "local.properties").unlink()
        self.assertEqual(inputs.device_tools(self.root, {"ANDROID_SDK_ROOT": str(sdk)}), sdk)

    def test_sdk_resolution_preserves_explicit_priority_and_escaped_spaces(self):
        home = self.base / "home sdk"
        alternate = self.base / "alternate"
        env = {"ANDROID_HOME": str(home), "ANDROID_SDK_ROOT": str(alternate)}
        self.assertEqual(inputs.android_sdk(self.root, env), home)
        self.write("local.properties", "sdk.dir=../local\\ sdk\n")
        self.assertEqual(inputs.android_sdk(self.root, env), self.base / "local sdk")
        # The device preflight must not silently choose a different SDK from Gradle.
        with self.assertRaises(ValueError):
            inputs.device_tools(self.root, env)
        self.write("local.properties", "sdk.dir=\n")
        self.assertEqual(inputs.android_sdk(self.root, env), home)
        self.assertEqual(inputs.android_sdk(self.root, {}), (Path.home() / "Library/Android/sdk").resolve())

    def test_legacy_and_per_checkout_roots(self):
        a = self.command("build", JERREADER_BUILD_ROOT="legacy")
        a.prepare_ios_project()
        self.assertEqual(a.data, self.root / ".build")
        self.assertEqual(a.project_root, self.root)
        self.assertNotEqual(inputs.data_root(self.root, self.env), inputs.data_root(self.base / "peer", self.env))
        with self.assertRaises(ValueError):
            inputs.data_root(self.base, self.env)  # That cache would be inside this checkout.
        with self.assertRaises(ValueError):
            inputs.data_root(self.root, {"JERREADER_BUILD_ROOT": "relative"})
        run = inputs.run_directory(self.root, self.data, "test-")
        self.assertEqual((self.root / ".build/SafeValidationLogs" / run.name).resolve(), run)

    def test_alternates_point_at_new_repo_only_in_copy(self):
        src = self.base / "clone"
        alt = src / "checkouts/A/.git/objects/info/alternates"
        alt.parent.mkdir(parents=True)
        (src / "repositories/A-001/objects").mkdir(parents=True)
        config = src / "checkouts/A/.git/config"
        alt.write_text("/old/repositories/A-001/objects\n")
        config.write_text("url = /old/repositories/A-001\n")
        inputs.localize_package_repositories(src, self.data)
        self.assertEqual(alt.read_text().strip(), str(self.data / "repositories/A-001/objects"))
        self.assertNotIn("/old/", config.read_text())

    def test_stale_or_unmanaged_copy_is_not_trusted(self):
        self.write("Jerreader/Logic.swift", "source")
        s = self.command("build")
        s.prepare_ios_project()
        (s.project_root / "Jerreader/Injected.swift").write_text("unlisted")
        with self.assertRaises(ValueError):
            s.prepare_ios_project()

    def test_cache_disabled_and_default_profiles(self):
        self.assertEqual(plan.android_tasks(self.command("android").opts), plan.FULL)
        self.assertEqual(plan.android_tasks(self.command("android", "device").opts), plan.APKS)
        self.assertEqual(len(plan.android_tasks(self.command("android", "release").opts)), 7)
        for profile in ("compile", "fast"):
            args = self.command("android", profile).android_command()
            self.assertIn("--no-daemon", args)
            self.assertIn("--no-parallel", args)
            self.assertIn("--configuration-cache-problems=fail", args)
            self.assertNotIn(":androidApp:assembleDebug", args)
            self.assertIn("-Pjerreader.buildStamp=local-check", args)
        args = self.command("android", "fast", "app", "--no-cache").android_command()
        self.assertIn("--no-configuration-cache", args)
        self.assertIn("--rerun-tasks", args)
        self.assertNotIn("--configuration-cache", self.command("android").android_command())

    def test_reject_bad_selections_before_launch(self):
        for args in (["host-test", "--suites", ""], ["host-test", "--changed", "--suites", "abc"],
                     ["android", "device", "--changed"], ["android", "fast", "--tests", "a.b"],
                     ["android", "fast", "shared", "--tests", ":assembleRelease"],
                     ["android", "fast", "app", "--changed"], ["android", "fast", "app", "--tests", "x.*"]):
            with self.subTest(args=args), self.assertRaises(guard.SafetyError):
                self.command(*args)
        with self.assertRaises(ValueError):
            self.command("host-test", "--suites", "typo").prepare_plan()
        with self.assertRaises(guard.SafetyError):
            self.command("android", "fast", JERREADER_ANDROID_PACKAGE_VARIANT="release")
        for mode in ("test", "ui-test", "android-test"):
            self.assertTrue(self.command(mode, "--plan").opts["preview"])
            with self.assertRaises(guard.SafetyError):
                self.command(mode)

    def test_inputs_detect_removal_rename_edit_and_new_files_without_git(self):
        before = self.write("shared/data/a", "a")
        self.write("shared/data/b", "b")
        old = inputs.snapshot(self.root, inputs.ANDROID)
        base = self.data / "base.json"
        plan.save_baseline(base, old, {"v": 1})
        before.rename(before.with_name("c"))
        self.write("shared/data/b", "B")
        self.write("androidApp/schemas/new", "schema")
        new = inputs.snapshot(self.root, inputs.ANDROID)
        self.assertEqual(plan.changed_files(base, new, {"v": 1}),
                         ["androidApp/schemas/new", "shared/data/a", "shared/data/b", "shared/data/c"])
        self.assertIsNone(plan.changed_files(base, new, {"v": 2}))
        base.write_text("{}")
        self.assertIsNone(plan.changed_files(base, new, {"v": 1}))
        self.assertNotEqual(inputs.build_id(old, "a", "debug", {}), inputs.build_id(new, "a", "debug", {}))

    def test_conservative_selection(self):
        catalog = guard.Supervisor.host_catalog()
        names = [s[0] for s in catalog]
        self.assertEqual(len(names), len(set(names)))
        for change in (None, [], ["unknown"], ["shared/parity/foo.json"], ["scripts/safe_ios_validation.py"]):
            self.assertEqual(plan.host_selection(catalog, change)[0], names)
        self.assertEqual(plan.host_selection(catalog, ["scripts/test_parity_fixtures.swift"])[0], ["parity-fixtures"])
        self.assertIn("learning-tasks", plan.host_selection(catalog, [plan.HOST_EXTRA[0]])[0])
        self.assertEqual(plan.host_selection(catalog, ["shared/data/Storefront/titles.json"])[0], ["storefront"])
        for path in ("shared/data/x", "shared/dictionaries/y"):
            selected = set(plan.host_selection(catalog, [path])[0])
            self.assertTrue(selected and selected <= set(names))
        self.assertEqual(plan.android_selection(["androidApp/src/main/Foo"])[0], "app")
        self.assertEqual(plan.android_selection(["shared/src/commonMain/A"])[0], "both")
        self.assertEqual(plan.android_selection(["shared/src/commonTest/B"])[0], "shared")

    def test_only_waiting_identical_quick_jobs_can_merge(self):
        def pending(*args):
            s = self.command(*args, JERREADER_COALESCE="1")
            s.logdir = inputs.run_directory(self.root, s.data, "fixture-")
            s.register_pending()
            return s
        first = pending("android", "fast", "app")
        second = pending("android", "fast", "shared")
        first.check_pending()
        third = pending("android", "fast", "app")
        with self.assertRaises(guard.Superseded):
            first.check_pending()
        second.check_pending()
        third.check_pending()
        for profile in ("full", "device", "release"):
            self.assertIsNone(pending("android", profile).pending)
        self.assertIsNone(pending("host-test").pending)

    def test_host_cache_reexecutes_assertions_and_detects_tampering(self):
        catalog = [("sample", ["Jerreader/A.swift"], "test_sample")]
        self.write("Jerreader/A.swift", "code")
        self.write("scripts/test_sample.swift", "test")
        compiler = self.write("tools/compiler", "compiler")
        def trial(*flags):
            s = self.command("host-test", "--suites", "sample", *flags)
            calls = []
            def run(phase, args, timeout):
                calls.append(phase)
                if phase == "sample-compile":
                    output = Path(args[-1])
                    output.write_text("compiled")
                    output.chmod(0o700)
            with patch.object(s, "host_catalog", return_value=catalog), patch.object(s, "run", side_effect=run), \
                    patch.object(guard, "read", side_effect=["sdk", str(compiler)]):
                s.execute()
            return calls
        self.assertEqual(trial(), ["sample-compile", "sample"])
        self.assertEqual(trial(), ["sample"])
        self.assertEqual(trial("--no-cache"), ["sample-compile", "sample"])
        (inputs.data_root(self.root, self.env) / "SafeHostTests/sample").write_text("tampered")
        self.assertEqual(trial(), ["sample-compile", "sample"])
        self.write("scripts/test_sample.swift", "test v2")
        self.assertEqual(trial(), ["sample-compile", "sample"])

    def test_quick_check_cannot_issue_proof_or_change_it(self):
        old = self.write(guard.ANDROID_STAMP_FILE, "old")
        for target in ("fast", "compile"):
            s = self.command("android", target)
            with patch.object(s, "run") as run:
                s.execute()
                run.assert_called_once()
            self.assertIsNone(s.build_stamp)
            self.assertEqual(old.read_text(), "old")
            self.assertFalse(old.with_suffix(".json").exists())
        with self.assertRaises(ValueError):
            package_release_apk.verify_release_pair({"profile": "fast"}, {}, self.root)

    def test_device_and_release_require_matching_files_inputs_and_toolchain(self):
        stamp = self.root / guard.ANDROID_STAMP_FILE
        for name in inputs.ANDROID_APKS:
            self.write(stamp.parent / name, "apk")
        s = self.command("android", "device")
        with patch.object(s, "run"):
            s.execute()
        tools = s.selection["toolchain"]
        files = inputs.snapshot(self.root, inputs.ANDROID)
        self.assertEqual(inputs.verify_apks(stamp, files, tools)["profile"], "device")
        for args in ((files, tools, True), (files, {}, False), ({"new": "v"}, tools, False)):
            with self.assertRaises(ValueError):
                inputs.verify_apks(stamp, *args)
        (stamp.parent / inputs.ANDROID_APKS[0]).write_text("replaced")
        with self.assertRaises(ValueError):
            inputs.verify_apks(stamp, files, tools)

    def test_ipa_needs_current_inputs_and_exact_app(self):
        app = self.base / "Jerreader.app"
        binary = self.write(app / "Jerreader", "package")
        source = self.write("Jerreader/A.swift", "swift")
        files = inputs.snapshot(self.root, inputs.IOS)
        tools = inputs.toolchain(self.root, self.env, "ios")
        stamp = inputs.build_id(files, "device", "Release", tools)
        summary = dict(configuration="Release", build_stamp=stamp,
                       artifacts={"Jerreader.app": inputs.digest(inputs.snapshot(app, ["."]))})
        def verify():
            package_unsigned_ipa.verify_app_inputs(summary, app, {"JerreaderBuildStamp": stamp}, self.root, self.env)
        verify()
        source.write_text("new source")
        with self.assertRaises(ValueError):
            verify()
        source.write_text("swift")
        binary.write_text("replacement")
        with self.assertRaises(ValueError):
            verify()

    def test_release_cannot_use_quick_log_or_different_device_artifact(self):
        stamp = self.root / guard.ANDROID_STAMP_FILE
        for name in inputs.ANDROID_APKS + inputs.RELEASE_APKS:
            self.write(stamp.parent / name, "apk")
        s = self.command("android", "release")
        with patch.object(s, "run"), patch.dict(os.environ, self.env, clear=True):
            s.execute()
            manifest = stamp.with_suffix(".json")
            inputs.atomic_json(manifest, dict(json.loads(manifest.read_text()), run="fixture"))
            summary = dict(profile="release", build_stamp=s.build_stamp, artifacts=s.artifacts, run="fixture")
            package_release_apk.verify_release_pair(summary, summary, self.root)
            with self.assertRaises(ValueError):
                package_release_apk.verify_release_pair(dict(summary, profile="fast"), summary, self.root)
            with self.assertRaises(ValueError):
                package_release_apk.verify_release_pair(summary, dict(summary, artifacts={}), self.root)

    def test_release_proof_invalidated_before_failed_build(self):
        stamp = self.write(guard.ANDROID_STAMP_FILE, "old")
        stamp.with_suffix(".json").write_text("{}")
        s = self.command("android", "full")
        with patch.object(s, "run", side_effect=guard.PhaseFailure("failed")), self.assertRaises(guard.PhaseFailure):
            s.execute()
        self.assertFalse(stamp.exists())
        self.assertFalse(stamp.with_suffix(".json").exists())

    def test_only_verified_older_xctestrun_is_reused(self):
        s = self.command("test", JERREADER_ALLOW_SIMULATOR="1",
                         JERREADER_SIMULATOR_DESTINATION="platform=iOS Simulator,id=12345678-1234-1234-1234-123456789ABC")
        s.artifacts = {"app": "a", "tests": "b"}
        s.build_stamp = "stable"
        path = s.data / guard.IOS_PRODUCTS / "fixture.xctestrun"
        path.parent.mkdir(parents=True)
        path.write_text("content")
        started = path.stat().st_mtime
        self.assertEqual(s.latest_xctestrun(started), path)
        self.assertEqual(s.latest_xctestrun(started + 100), path)
        s.artifacts["tests"] = "new"
        self.assertIsNone(s.latest_xctestrun(started + 100))
        s.artifacts["tests"] = "b"
        path.write_text("changed")
        self.assertIsNone(s.latest_xctestrun(started + 100))

    def test_queue_reason_persisted_and_pinned_not_merged(self):
        s = self.command("android", "fast", JERREADER_KEEP_EVIDENCE="1", JERREADER_COALESCE="1")
        s.logdir = inputs.run_directory(self.root, s.data, "fixture-")
        s.register_pending()
        self.assertIsNone(s.pending)
        s.queued("host-lock", "busy", 1)
        s.queued("host-lock", "busy", 3)
        s.queued("preflight", "memory", 2)
        self.assertEqual(len(s.queue_events), 2)
        self.assertEqual(len((s.logdir / "queue.jsonl").read_text().splitlines()), 3)

    def test_device_report_separates_one_failure_one_pass_and_one_skip(self):
        inputs.atomic_json(self.root / "summary.json", dict(mode="android-test", outcome="phase-failed",
                          android_classes=["reader.A", "reader.B#missing"], build_stamp="current"))
        log = ["Prepared UI task 1 with system font scale 1.5"]
        for method, code in (("passOne", 0), ("failure", -2), ("skip", -3)):
            for status in (1, code):
                log.extend(["INSTRUMENTATION_STATUS: class=com.jerreader.android.reader.A",
                            "INSTRUMENTATION_STATUS: test=" + method])
                if status == -2:
                    log.append("INSTRUMENTATION_STATUS: stack=java.lang.AssertionError: wrong chapter")
                log.append("INSTRUMENTATION_STATUS_CODE: " + str(status))
        log.append("CLASS RESULT reader.A: fail (passed 1, failed 1, crash 0, timeout 0, skipped 1, 55s)")
        self.write("01-android-device-tests.log", "\n".join(log))
        result = report.record(self.root)
        self.assertEqual(result["counts"], dict(passed=1, failed=1, skipped=1))
        self.assertEqual(result["groups"][0]["seconds"], 55)
        self.assertEqual(result["fonts"], ["1.5"])
        self.assertEqual(result["unobserved"], ["reader.B#missing"])
        self.assertEqual(result["category"], "assertion")
        self.assertIn("wrong chapter", result["error"]["message"])
        self.assertIn("01-android-device-tests.log", (self.root / "report.md").read_text())

    def test_partial_host_count_does_not_hide_failure(self):
        inputs.atomic_json(self.root / "summary.json", dict(mode="host-test", outcome="phase-failed",
                          reason="scan-core failed (exit 1)"))
        self.write("02-scan-core.log", "/old/SafeHostTests/scan-core\nFAIL source\nscan-core: 1035/1076 checks passed\n")
        r = report.analyze(self.root)
        self.assertEqual(r["counts"], {"failed": 1})
        self.assertEqual(r["error"]["line"], 2)

    def test_xctest_pass_with_missing_frame_or_unfinished_method_is_incomplete(self):
        inputs.atomic_json(self.root / "summary.json", dict(mode="ui-test", outcome="passed"))
        self.write("02-ui-test.log", "Test Case '-[JerreaderUITests.A testOne]' started.\n"
                   "PARITY-SHOTS frames 5; misses 2 | missing sheet\n"
                   "Test Case '-[JerreaderUITests.A testOne]' passed (1.00 seconds).\n"
                   "Test Case '-[JerreaderUITests.A testTwo]' started.\n")
        r = report.analyze(self.root)
        self.assertEqual(r["counts"], dict(passed=1, incomplete=1))
        self.assertEqual(r["misses"], 2)
        self.assertEqual(r["evidence"], "incomplete")
        with self.assertRaises(ValueError):
            report.coverage([r], {"JerreaderUITests/A/testOne"})

    def test_cached_results_never_satisfy_candidate_and_multiple_inputs_rejected(self):
        inputs.atomic_json(self.root / "summary.json", dict(mode="android", outcome="passed",
                          plan=dict(inputs="a", selected=[plan.UNIT["app"]])))
        self.write("01-android.log", "> Task :androidApp:testDebugUnitTest UP-TO-DATE\n")
        self.write("androidApp/build/test-results/testDebugUnitTest/TEST-Class.xml",
                   '<testsuite><testcase classname="my.Class" name="works" time="0.25"/></testsuite>')
        report.unit_evidence(self.root, self.root, [plan.UNIT["app"]])
        r = report.cached(self.root, self.data)
        self.assertEqual(r["counts"], {"reused": 1})
        check = report.coverage([r], {"my.Class#works", "my.Class#unknown"})
        self.assertEqual(check["missing"], ["my.Class#unknown"])
        self.assertEqual(check["unresolved"], ["my.Class#works"])
        self.assertEqual(check["verified"], [])
        with self.assertRaises(ValueError):
            report.coverage([r, dict(r, inputs="b")], {"my.Class#works"})
        with patch.object(report, "analyze", side_effect=AssertionError("reparsed")):
            self.assertEqual(r, report.cached(self.root, self.data))
        self.write("01-android.log", "> Task :androidApp:testDebugUnitTest NO-SOURCE\n")
        self.assertTrue(report.unit_evidence(self.root, self.root, [plan.UNIT["app"]])["gaps"])
        self.assertEqual(report.cached(self.root, self.data)["cases"], [])

    def test_delta_requires_comparable_environment_and_metadata(self):
        old = self.root / "old"
        new = self.root / "new"
        self.write("old/screenshots/a.png", "old")
        self.write("new/screenshots/a.png", "new")
        self.write("old/screenshots/b.png", "removed")
        self.write("new/screenshots/c.png", "added")
        meta = {"a.png": dict(page="reader", state="open", size="300x800", theme="dark")}
        for path in (old, new):
            inputs.atomic_json(path / "screenshots.json", meta)
        r = dict(run="id", mode="ui-test", device={"sdk": "17"}, fonts=["1"], private=False,
                 cases=[], gaps=[], unobserved=[])
        d = report.compare(old, new, r, r)
        self.assertEqual(d["screenshots"]["changed"], ["a.png"])
        self.assertEqual(d["screenshots"]["added"], ["c.png"])
        self.assertEqual(d["screenshots"]["missing"], ["b.png"])
        self.assertIsInstance(report.compare(old, new, r, dict(r, fonts=["1.5"]))["screenshots"], str)
        meta["a.png"]["theme"] = "light"
        inputs.atomic_json(new / "screenshots.json", meta)
        self.assertEqual(report.compare(old, new, r, r)["screenshots"]["unpaired"], ["a.png"])

    def test_wait_returns_as_soon_as_a_child_exits(self):
        s = self.command("host-test")
        s.logdir = inputs.run_directory(self.root, s.data, "fixture-")
        with patch.object(s, "wait_for_turn"), patch.object(s, "check"), patch.object(s, "stop_group"), \
                patch.object(guard.time, "sleep", side_effect=AssertionError("fixed polling delay")), \
                patch.object(guard.subprocess, "Popen") as start:
            child = start.return_value
            child.poll.side_effect = [None, 0]
            child.returncode = 0
            s.run("short", ["/fake/child"])
            child.wait.assert_called_once_with(timeout=guard.POLL_SECONDS)
        self.assertEqual(s.timings[0]["exit"], 0)


if __name__ == "__main__":
    unittest.main()
