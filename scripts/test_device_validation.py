"""Purely offline tests for device batching, controls and the private workflow."""
import json
import subprocess
import sys
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock, patch

import android_device_validation as android
import ci_snapshot as snapshot
import ci_validate as ci
import device_regression as devices
import safe_ios_validation as guard
import validation_inputs as inputs
import validation_plan as plans
import validation_report as reports


class ReleaseLearningUpgrade(unittest.TestCase):
    def exercise(self, version, missing=False):
        shelf = ["书架", "学习", "导入电子书", android.SMOKE_TITLE]
        pages = [shelf]
        if version == 95:
            pages.extend([["看演示"], ["找到 6 个词、2 个语法点", "收藏词并存入语法库"]])
        # The new Release must never populate a missing notebook itself.
        pages.extend([["词句本"], ["语法", "新词", "散歩", "約束", "手紙"]])
        last = ["语法", "新词", "守る", "試合"]
        pages.extend([last] * 3 if missing else [last + ["慣れる"]])
        pages.extend([["语法点库", "〜にもかかわらず", "〜そうに見える", "书架"], shelf])
        taps = []

        def command(args):
            if args[:2] == ["shell", "dumpsys"]:
                return "versionCode=%s minSdk=24" % version
            if args[:2] == ["shell", "cat"]:
                return ('<hierarchy><node bounds="[0,0][1080,2280]">' +
                        ''.join('<node text="%s" bounds="[10,12][50,66]"/>' % s for s in pages.pop(0)) +
                        '</node></hierarchy>')
            if args[:3] == ["shell", "input", "tap"]:
                taps.append(args)

        with tempfile.TemporaryDirectory() as folder, patch("android_device_validation.time.sleep"):
            android.release_learning_records(command, Path(folder), version)
            self.assertFalse(pages)
        return len(taps)

    def test_only_previous_release_seeds_and_accepts(self):
        self.assertEqual(self.exercise(95), 6)
        self.assertEqual(self.exercise(97), 4)

    def test_incomplete_notebook_fails(self):
        with self.assertRaisesRegex(RuntimeError, "慣れる"):
            self.exercise(97, missing=True)


class DevicePlans(unittest.TestCase):
    def test_u6_retake_is_explicit_and_only_fifty_gets_ten_minutes(self):
        opts = {"mode": "android-test", "android_scope": "u6"}
        self.assertEqual(guard.named_device_tests(opts, {}), android.U6_ROUND)
        env = {"JERREADER_U6_RETAKE": "1"}
        selected = guard.named_device_tests(opts, env)
        guard.verify_device_names(guard.ROOT, selected)
        self.assertEqual(selected, android.u6_round(env))
        self.assertEqual(len(set(selected)), len(selected))
        self.assertNotIn("reader.ReaderWindowAcceptanceTest#english", selected)
        self.assertEqual(selected[0], android.U6_FIFTY)
        self.assertEqual(android.u6_limit("u6", selected[:1], 240), 600)
        self.assertEqual(android.u6_limit("classes", selected[:1], 240), 240)
        self.assertEqual(android.u6_limit("u6", selected[:2], 240), 240)
        for test in selected[1:]:
            self.assertEqual(android.u6_limit("u6", [test], 240), 240)
        self.assertEqual(android.u6_limit("u6", [selected[-1]], 900), 240)

    def test_u6_frame_filter_never_selects_extra_methods_or_changes_normal_runs(self):
        env = {"JERREADER_U6_RETAKE": "1"}
        names = "H11-folder__subfolders,H21-toast__default-dark,G07-learning-ai__model-menu"
        key = "JERREADER_U6_RETAKE_FRAMES"
        self.assertEqual(android.u6_frame_args(env), [])
        self.assertEqual(android.u6_frame_args({**env, key: names}), ["-e", "jerreaderU6RetakeFrames", names])
        methods = android.u6_round(env)
        visual = list(android.U6_VISUAL_CHECKS)
        self.assertEqual([visual[0]] + methods, android.u6_round({**env, key: names}))
        frames = names + ",D00-page-vertical__default,H07-all-search__keyboard,N08-save-grammar__edit"
        frames += ",D33-lookup__default,D13-nav-notes__swipe-edit"
        frames += ",L12-practice__default,Q12-review-picker__checked,D19-card-caption__default"
        frames += ",D26-card-resize__small,D27-page-translate-confirm__large,D28-comic-card__other-dark"
        frames += ",N00-notebook__grammar,T01-contextual-lookup__default,D11-nav-search__keyboard"
        active = {**env, key: frames, "JERREADER_U6_RETAKE_COMPLETED": ",".join(methods)}
        self.assertEqual(android.u6_round(active), visual)
        guard.verify_device_names(guard.ROOT, visual)
        with self.assertRaises(ValueError):
            android.u6_round({key: names})
        for value in [names + "," + names, names + ",", "H11", "../H11-folder__a", "H11-folder__a -e b", "H11-folder__" + "a" * 8192]:
            with self.assertRaises(ValueError):
                android.u6_round({**env, key: value})

    def test_u6_resume_excludes_only_named_completed_retake_methods(self):
        opts = {"mode": "android-test", "android_scope": "u6"}
        env = {"JERREADER_U6_RETAKE": "1"}
        selected = android.u6_round(env)
        key = "JERREADER_U6_RETAKE_COMPLETED"
        env[key] = ",".join(selected[:4])
        self.assertEqual(guard.named_device_tests(opts, env), selected[4:])
        self.assertEqual(android.u6_round(env), selected[4:])
        self.assertEqual(android.u6_round({key: selected[0]}), android.U6_ROUND)
        for bad in ("typo", selected[0] + "," + selected[0], ",".join(selected)):
            with self.assertRaises(ValueError):
                android.u6_round({**env, key: bad})

    def test_private_fixture_identity_covers_direct_runner_and_album(self):
        for field in ("LAYOUT_PDF_PATH", "BOX_FIXTURES", "RUBY_EPUB_PATH", "RUBY_EPUB_RESOURCE",
                      "RUBY_FIXTURE_PATH", "RUBY_FIXTURE_BASE64", "LAYOUT_EPUB_PATH",
                      "LAYOUT_SEARCH", "RUBY_EPUB_CHAPTER"):
            for prefix in ("", "TEST_RUNNER_", "SIMCTL_CHILD_"):
                self.assertTrue(guard.private_inputs({prefix + "JERREADER_" + field: "set"}, []))
        self.assertTrue(guard.private_inputs({}, ["JerreaderUITests/JerreaderPhotoScanUITests/testTwoPhotosFromTheSystemLibraryReachTheReviewPage"]))
        pair = {"JERREADER_DEVICE_FIXTURE": "scan-generated-pair", "TEST_RUNNER_JERREADER_PHOTO_IMPORT_DIR": "/scratch"}
        self.assertTrue(guard.private_inputs(pair, devices.SMOKE["ios"]["scan"]))
        with tempfile.TemporaryDirectory() as tmp:
            folder = Path(tmp)
            pair["TEST_RUNNER_JERREADER_PHOTO_IMPORT_DIR"] = tmp
            devices.staged_pair(folder)
            self.assertFalse(guard.private_inputs(pair, devices.SMOKE["ios"]["scan"]))
            self.assertTrue(guard.private_inputs(pair, []))
            self.assertTrue(guard.private_inputs(pair, ["JerreaderUITests/JerreaderPhotoScanUITests/testAll31PhotosAreEditedPublishedAndReopenedInOrder"]))
            (folder / "01.png").write_bytes(b"unverified")
            self.assertTrue(guard.private_inputs(pair, devices.SMOKE["ios"]["scan"]))
        self.assertTrue(guard.private_inputs(dict(pair, TEST_RUNNER_JERREADER_LAYOUT_PDF_PATH="set"), []))
        for selector in ("library.LocalBalloonTest", "reader.ReaderLocalPublicationTest",
                         "reader.ReaderExternalPdfTest", devices.PHOTO + "reviewPortraitAndLandscapePair"):
            self.assertEqual(devices.kind(selector), "photos")
        self.assertEqual(devices.kind(devices.PHOTO + "systemAlbumPickOfTwoPhotos"), "standard")

    def test_full_photo_books_are_scheduled_as_real_material_without_fake_history(self):
        for key in devices.FULL_BOOK_ESTIMATES:
            lane = "ios" if key.startswith("Jerreader") else "android"
            plan = devices.batches(lane, [key], {})[0]
            self.assertTrue(plan["isolated"])
            self.assertFalse(plan["items"][0]["measured"])
            self.assertIn(plan["group"], ("photos", "JerreaderUITests-local-review"))
            measured = devices.batches(lane, [key], {key: [(500, "passed")]})[0]
            self.assertEqual(measured["seconds"], 500)


    def test_every_selector_once_isolated_timeouts_private_and_fonts(self):
        slow = devices.PHOTO + "verifyReturnPosition"
        big = "learning.LearningUiParityTest#contextualLargeFont"
        classes = [slow, "reader.ReaderRealRubyBookTest", big, "comic.Fast", "comic.Slow", "comic.Medium"]
        data = {slow: [(901, "timeout"), (1308, "ok")], "comic.Fast": [(15, "ok")],
                "comic.Medium": [(177, "ok")], "comic.Slow": [(320, "ok")]}
        result = devices.batches("android", classes, data)
        self.assertCountEqual([r["id"] for b in result for r in b["items"]], classes)
        self.assertTrue(all(len({r["group"] for r in b["items"]}) == 1 for b in result))
        self.assertTrue(all(b["seconds"] <= 480 or len(b["items"]) == 1 for b in result))
        self.assertEqual(result[-1]["items"][0]["id"], slow)
        self.assertEqual(result[-1]["seconds"], 1308)
        self.assertTrue(result[-1]["isolated"])
        with tempfile.TemporaryDirectory() as d:
            out = Path(d) / "batches"
            devices.export_batches(out, "android", classes, result)
            self.assertEqual(json.loads((out / "plan.json").read_text())["evidence"], "not executed")
            self.assertCountEqual([n for f in out.glob("*.txt") for n in f.read_text().strip().split(",")], classes)
            with self.assertRaises(FileExistsError):
                devices.export_batches(out, "android", classes, result)

    def test_single_method_selection_preserves_platform_and_group(self):
        for platform, method, key in (("android", "verifyEdgeUndo", "JERREADER_ANDROID_TEST_CLASSES"),
                                      ("ios", "testTheMagnifierIsDrawnOverTheFrame", "JERREADER_TEST_FILTER")):
            names = devices.smoke_methods(platform, "scan", method)
            self.assertEqual(len(names), 1)
            self.assertIn(names[0], devices.SMOKE[platform]["scan"])
            args, env = devices.command(platform, [{"id": names[0]}], {})
            self.assertEqual(env[key], names[0])
            self.assertEqual(devices.smoke_methods(platform, "scan"), devices.SMOKE[platform]["scan"])

    def test_single_method_selection_never_expands_or_reads_private_data(self):
        for group, method in (("scan", "verifyReturnPosition"), ("scan", "verify*"), ("scan", ""),
                              ("learning", "verifyEdgeUndo"), ("scan,learning", "verifyEdgeUndo"),
                              ("scan", "verifyEdgeUndo,verifySyntheticReturnPosition")):
            with self.assertRaises(ValueError):
                devices.smoke_methods("android", group, method)

    def test_caps_and_invalid_selections(self):
        for lane, limit, prefix in (("ios", 8, "JerreaderUITests/Thing/test"), ("android", 12, "comic.Foo#test")):
            names = [prefix + str(i) for i in range(limit + 1)]
            result = devices.batches(lane, names, {n: [(1, "passed")] for n in names})
            self.assertEqual([len(b["items"]) for b in result], [limit, 1])
        for names in ([], ["reader.A", "reader.A"], ["reader.A#test", "reader.A"], ["reader.A --skip"]):
            with self.assertRaises(ValueError):
                devices.batches("android", names, {})

    def test_timeout_without_duration_is_never_treated_as_a_pass(self):
        n = "JerreaderUITests/A/testRead"
        with tempfile.TemporaryDirectory() as d:
            p = Path(d)
            inputs.atomic_json(p / "device-times-index.json", {"20261211": [{"id": n, "status": "timeout", "seconds": None}]})
            data = devices.history(p / "logs", "ios", [n])
            self.assertTrue(devices.batches("ios", [n], data)[0]["isolated"])

    def test_u6_round_orders_rechecks_before_all_five_areas(self):
        names = guard.named_device_tests({"mode": "android-test", "android_scope": "u6"}, {})
        guard.verify_device_names(guard.ROOT, names)
        self.assertEqual(names[:11], android.U6_RECHECK_CLASSES)
        self.assertEqual(len(names), 108)
        self.assertEqual(len(set(names)), len(names))
        self.assertEqual(set(names[11:]), {n for n in android.SCREEN_CLASSES if n.startswith("parity.U6")})
        self.assertEqual([name.split("#")[0] for name in names[11:]], [
            "parity.U6" + area + "ShotsTest"
            for area, count in (("Settings", 11), ("Home", 25), ("Learn", 20), ("Reader", 26), ("AIModels", 15))
            for _ in range(count)
        ])

    def test_current_methods_exist_and_typo_is_caught(self):
        for suite in devices.SMOKE.values():
            guard.verify_device_names(guard.ROOT, sum(suite.values(), []))
        guard.verify_device_names(guard.ROOT, android.UI_CLASSES)
        guard.verify_device_names(guard.ROOT, android.REGRESSION_CLASSES)
        with self.assertRaises(guard.SafetyError):
            guard.verify_device_names(guard.ROOT, ["JerreaderUITests/ScreenshotComicUITests/testATapAwayFromTheComicWindowOnlyClosesIt"])
        with self.assertRaises(guard.SafetyError):
            guard.verify_device_names(guard.ROOT, ["library.PhotoScanFlowTest#notAMethod"])

    def test_approval_not_inferred_and_unknown_methods_cannot_be_launched(self):
        items = [{"id": name} for name in devices.SMOKE["android"]["scan"]]
        with patch.object(devices.subprocess, "call") as call:
            with self.assertRaises(guard.SafetyError):
                devices.run_smoke("android", items, {})
            with self.assertRaises(ValueError):
                devices.run_smoke("android", [{"id": "reader.ReaderRealRubyBookTest"}], {})
            call.assert_not_called()

    def test_no_inherited_private_paths_or_exceptions(self):
        keys = ("JERREADER_ANDROID_PHOTO_DIR", "JERREADER_ANDROID_REAL_RUBY_EPUB",
                "JERREADER_SESSION_ALLOW_EXTERNAL_ACTIVITY", "JERREADER_SESSION_ALLOW_HIGH_LOAD",
                "TEST_RUNNER_JERREADER_PHOTO_IMPORT_DIR", "SIMCTL_CHILD_JERREADER_REAL_RUBY")
        items = [{"id": n} for n in devices.SMOKE["android"]["scan"]]
        args, env = devices.command("android", items, {k: "private" for k in keys})
        self.assertFalse(set(keys) & set(env))
        self.assertEqual(args, ["scripts/safe_android_build.sh", "test"])
        self.assertEqual(env["JERREADER_ANDROID_VALIDATION_SCOPE"], "classes")
        self.assertEqual(env["JERREADER_ANDROID_TEST_CLASSES"].split(","), devices.SMOKE["android"]["scan"])

    def test_ios_photo_smoke_uses_exact_generated_pair_and_cleans_up(self):
        items = [{"id": n} for n in devices.SMOKE["ios"]["scan"]]
        reached = []
        def fake_call(args, env):
            self.assertEqual(args, ["scripts/safe_xcodebuild.sh", "ui-test"])
            self.assertEqual(env["JERREADER_DEVICE_FIXTURE"], "scan-generated-pair")
            folder = Path(env["TEST_RUNNER_JERREADER_PHOTO_IMPORT_DIR"])
            self.assertEqual(sorted(p.name for p in folder.iterdir()), ["01.png", "02.png"])
            guard.device_requirements(guard.options(["ui-test"], env), env)
            reached.append(folder)
            return 1
        settings = dict(JERREADER_ALLOW_SIMULATOR="1", TEST_RUNNER_JERREADER_PHOTO_IMPORT_DIR="/never/read",
                        JERREADER_SIMULATOR_DESTINATION="platform=iOS Simulator,id=01234567-89AB-CDEF-0123-456789ABCDEF")
        with patch.object(devices.subprocess, "call", side_effect=fake_call) as call:
            self.assertEqual(devices.run_smoke("ios", items, settings), 1)
            call.assert_called_once()
        self.assertFalse(reached[0].exists())

    def test_missing_fixtures_rejected_before_queue(self):
        for cls in ("reader.ReaderRealRubyBookTest", "reader.ReaderOutlineRecoveryTest",
                    "library.PhotoScanFlowTest#verifyReturnPosition"):
            with self.assertRaises(guard.SafetyError):
                guard.device_requirements(dict(mode="android-test", android_scope="classes"), dict(JERREADER_ANDROID_TEST_CLASSES=cls))
        with self.assertRaises(guard.SafetyError):
            guard.device_requirements(dict(mode="ui-test", filters=["-only-testing:" + devices.SMOKE["ios"]["scan"][0]]), {})

    def test_history_does_not_mix_private_and_generated(self):
        n = devices.SMOKE["ios"]["scan"][0]
        with tempfile.TemporaryDirectory() as d:
            p = Path(d)
            inputs.atomic_json(p / "device-times-index.json", {
                "20261213": [dict(id=n, seconds=60, status="passed", fixture="scan-generated-pair")],
                "20261214": [dict(id=n, seconds=650, status="passed")]})
            self.assertEqual(devices.history(p/"logs", "ios", [n], True)[n], [(60, "passed")])
            self.assertEqual(devices.history(p/"logs", "ios", [n])[n], [(650, "passed")])

    def test_home_hint_requires_system_accessibility_font_scale(self):
        self.assertTrue("learning.LearningUiParityTest#homeLargeFontHint".endswith(android.LARGE_FONT_UI_CLASSES))
        self.assertFalse("learning.LearningUiParityTest#homeRotationRetainsTheDesk".endswith(android.LARGE_FONT_UI_CLASSES))

    def test_live_font_scale_readback(self):
        with patch.object(android.time, "sleep") as sleep:
            cmd = Mock(return_value="1.0\n")
            self.assertFalse(android.prepare_font(cmd, "1.0"))
            cmd.assert_called_once()
            sleep.assert_not_called()
            cmd = Mock(side_effect=["1.0", "", "1.5"])
            self.assertTrue(android.prepare_font(cmd, "1.5"))
            sleep.assert_called_once_with(2)
            with self.assertRaises(RuntimeError):
                android.prepare_font(Mock(return_value="null"), "1.5")

    def test_u0_back_gesture_scope_and_restore(self):
        prefix = "com.android.internal.systemui.navbar."
        before = "[x] " + prefix + "threebutton\n[ ] " + prefix + "gestural\n"
        during = "[ ] " + prefix + "threebutton\n[x] " + prefix + "gestural\n"
        cmd = Mock(side_effect=[before, "", during, "2", "", before])
        with android.probe_back_gesture(cmd, "ui.U0ProbeTest#learningScroll"):
            pass
        cmd.assert_not_called()
        with patch.object(android.time, "sleep"), self.assertRaisesRegex(RuntimeError, "interrupted"):
            with android.probe_back_gesture(cmd, "ui.U0ProbeTest#lensDockAndReveal"):
                raise RuntimeError("interrupted")
        self.assertEqual([c.args[0][-1] for c in cmd.call_args_list if "--category" in c.args[0]],
                         [prefix + "gestural", prefix + "threebutton"])

    def test_u0_back_gesture_with_framework_default(self):
        prefix = "com.android.internal.systemui.navbar."
        original = "[x] " + prefix + "transparent\n[ ] " + prefix + "gestural\n"
        enabled = original.replace("[ ]", "[x]")
        cmd = Mock(side_effect=[original, "", enabled, "2", "", original])
        with patch.object(android.time, "sleep"), android.probe_back_gesture(cmd, "ui.U0ProbeTest#lensDockAndReveal"):
            self.assertEqual(cmd.call_count, 4)
        self.assertEqual(cmd.call_args_list[-2].args[0][-2:], ["disable", prefix + "gestural"])

    def test_u0_animation_scope_and_restore(self):
        cmd = Mock()
        with android.probe_animation_scale(cmd, "ui.U0ProbeTest#projection"):
            pass
        cmd.assert_not_called()
        for method in ("ui.U0ProbeTest#lensDockAndReveal", "ui.U0ProbeTest#shelfTouchAndMenu",
                       "reader.U0BookProbeTest#cold", "reader.ReaderWindowAcceptanceTest",
                       "reader.ReaderWindowAcceptanceTest#japanese", "reader.ReaderWindowTest#turnEnglishPaper",
                       "reader.ReaderWindowTest#sentenceOpeningClip"):
            cmd = Mock(side_effect=["0\n", "", "1.0\n", "", "0\n"])
            with self.assertRaisesRegex(RuntimeError, "interrupted"):
                with android.probe_animation_scale(cmd, method):
                    raise RuntimeError("interrupted")
            self.assertEqual([c.args[0][-1] for c in cmd.call_args_list if "put" in c.args[0]], ["1", "0"])
        cmd = Mock(side_effect=["0.0", "", "1", "", "0.0"])
        with android.probe_animation_scale(cmd, "reader.U0BookProbeTest#cold"):
            self.assertEqual(cmd.call_count, 3)
        self.assertEqual(cmd.call_count, 5)

    def test_checkpoint_keeps_partial_results(self):
        with tempfile.TemporaryDirectory() as d:
            out = Path(d)
            rows = [("reader.ReaderWindowTest", 1, 0, 0, 0, 0, 20, "ok")]
            android.save_class_results(out, rows)
            self.assertEqual(len(devices.tsv(out / "class-results.tsv")), 1)
            rows.append(("reader.ReaderRealRubyBookTest", 0, 0, 0, 1, 0, 901, "timeout"))
            android.save_class_results(out, rows)
            self.assertEqual(devices.tsv(out / "class-results.tsv")[1]["status"], "timeout")

    def test_queue_bounded_preference_and_stale_waiter(self):
        with tempfile.TemporaryDirectory() as d:
            lock = Path(d) / "guard"
            (Path(d) / "guard.wait-00000-dead").touch()
            with guard.queue_ticket(lock, False) as older:
                self.assertFalse(guard.waiter_precedes(lock, older))
                with guard.queue_ticket(lock, True) as quick:
                    self.assertTrue(guard.waiter_precedes(lock, older))
                    self.assertFalse(guard.waiter_precedes(lock, quick))
                with patch.object(guard.time, "time_ns", return_value=guard.time.time_ns()+121_000_000_000):
                    with guard.queue_ticket(lock, True) as late:
                        self.assertTrue(guard.waiter_precedes(lock, late))
                        self.assertFalse(guard.waiter_precedes(lock, older))
            self.assertFalse(older.exists())

    def test_real_process_order_uses_a_shared_epoch(self):
        cmd = """import sys, tempfile
from pathlib import Path
sys.path.insert(0, sys.argv[1])
import safe_ios_validation as g
g.tempfile.gettempdir = lambda:sys.argv[2]
g.POLL_SECONDS = .02
with g.validation_lock(wait=True, timeout=10, quick=sys.argv[3]=="fast"):
    with (Path(sys.argv[2])/"order").open("a") as f:
        f.write(sys.argv[3]+chr(10))
"""
        with tempfile.TemporaryDirectory() as d, patch.object(guard.tempfile, "gettempdir", return_value=d):
            children = []
            try:
                with guard.validation_lock():
                    for name in ("old", "new", "fast"):
                        child = subprocess.Popen([sys.executable, "-B", "-c", cmd, str(guard.ROOT/"scripts"), d, name],
                                                 text=True, stdout=subprocess.PIPE)
                        children.append(child)
                        self.assertIn("queued:", child.stdout.readline())
                    tickets = list(Path(d).glob("*.wait-*"))
                    self.assertEqual(len(tickets), 3)
                    self.assertTrue(all(int(p.name.split(".wait-")[1].split("-")[0]) >
                                        1_000_000_000_000_000_000 for p in tickets))
                for child in children:
                    self.assertEqual(child.wait(timeout=12), 0)
                self.assertEqual((Path(d)/"order").read_text().splitlines(), ["fast", "old", "new"])
            finally:
                for child in children:
                    if child.poll() is None:
                        child.terminate()
                        child.wait(timeout=3)
                    child.stdout.close()

    def test_no_mixing_photo_evidence_and_top_timeout(self):
        with tempfile.TemporaryDirectory() as d:
            tmp = Path(d)
            inputs.atomic_json(tmp / "summary.json", dict(mode="ui-test", outcome="phase-failed", build_stamp="abc",
                               fixture="scan-generated-pair", artifacts={"app": "a"}))
            (tmp / "01-ui-test.log").write_text("Test Case '-[JerreaderUITests.A testScan]' exceeded execution time allowance of 3 minutes.\n")
            result = reports.record(tmp)
            self.assertEqual(result["slowest"][0]["status"], "timeout")
            self.assertEqual(result["evidence"], "incomplete")
            result["device"] = {"model": "phone"}
            with self.assertRaises(ValueError):
                reports.coverage([result, dict(result, fixture=None)], {"JerreaderUITests/A/testScan"})


class PrivateCI(unittest.TestCase):
    def test_no_local_bypass_or_rerun(self):
        env = dict(GITHUB_ACTIONS="true", PILOT_RUNNER="github-hosted", GITHUB_EVENT_NAME="workflow_dispatch",
                   GITHUB_REPOSITORY=ci.REPOSITORY, GITHUB_REF="refs/heads/main", GITHUB_RUN_ATTEMPT="1",
                   RUNNER_OS="Linux", GITHUB_SHA="a"*40)
        ci.hosted("android", env, "linux")
        for bad in (dict(GITHUB_RUN_ATTEMPT="2"), dict(GITHUB_EVENT_NAME="push"), dict(PILOT_RUNNER="self-hosted"),
                    dict(GITHUB_REPOSITORY="WZR0821/Jerreader"), dict(JERREADER_ANDROID_PHOTO_DIR="a")):
            with self.assertRaises(ValueError):
                ci.hosted("android", dict(env, **bad), "linux")
        with self.assertRaises(ValueError):
            ci.hosted("android", env, "darwin")

    def test_workflow_is_manual_and_actions_pinned(self):
        import re
        text = (ci.ROOT / ci.WORKFLOW).read_text()
        self.assertIn("workflow_dispatch:", text)
        self.assertNotRegex(text, r"(?m)^\s*(push|pull_request|schedule|workflow_run):")
        self.assertEqual(text.count("github.event.repository.private"), 2)
        self.assertEqual(text.count("inputs.free_budget_verified"), 2)
        self.assertEqual(text.count("inputs.candidate == github.sha"), 2)
        self.assertNotIn("secrets.", text)
        self.assertNotIn("upload-artifact", text)
        self.assertEqual(len(re.findall(r"uses: \S+@[0-9a-f]{40}\b", text)), text.count("uses:"))
        self.assertTrue(ci.plans.FULL is plans.FULL)

    def test_export_is_selective(self):
        files = snapshot.selected(ci.ROOT)
        self.assertIn(ci.LOCK, files)
        self.assertNotIn("keystore.properties", files)
        self.assertNotIn("local.properties", files)
        self.assertNotIn("scripts/android_device_validation.py", files)
        self.assertFalse(any("PrivateTestFixtures" in n or ".build/" in n for n in files))
        version, pins = ci.verify_inputs(ci.ROOT)
        self.assertTrue(version)
        self.assertGreater(pins, 1)
        for name, data in (("unreviewed.epub", b"book"), ("danger.kt", b"/Users/test/Books"),
                           ("fake.png", b"new"), ("key.swift", b"-----BEGIN PRIVATE KEY-----")):
            with self.assertRaises(ValueError):
                snapshot.sanitize(name, data, {"fake.png": "e"*64})


class CandidateChecks(unittest.TestCase):
    def setUp(self):
        import device_candidate
        self.candidate = device_candidate
        self.ios = devices.SMOKE["ios"]["scan"][0]
        self.a = devices.SMOKE["android"]["scan"][0]
        self.ios_row = dict(mode="ui-test", fixture="scan-generated-pair", private=False, expected=[self.ios])
        self.android_row = dict(mode="android-test", fixture="synthetic-smoke", private=False, expected=[self.a])
        self.pin = dict(stamps={"ios": "i", "android": "a"}, version="2.11.1 (93)",
                        matrix=[self.ios_row, self.android_row])
        self.run = dict(mode="ui-test", run="one", stamp="i", artifacts={"app": "01"}, inputs="inputs",
                        fixture="scan-generated-pair", private=False, target="phone", device={"id": "one"},
                        outcome="passed", evidence="observed", version=self.pin["version"],
                        cases=[dict(id=self.ios, status="passed")], gaps=[], unobserved=[], queue_seconds=9, seconds=11)
        self.other = dict(self.run, run="two", mode="android-test", stamp="a", target="tablet-free",
                          cases=[dict(id=self.a, status="passed")], fixture="synthetic-smoke")

    def test_merge_exact_devices_and_list_only_changes(self):
        a = self.candidate.verify(self.pin, [self.run])
        b = self.candidate.verify(self.pin, [self.run, self.other])
        self.assertFalse(a["complete"])
        self.assertEqual(a["groups"][1]["missing"], [self.a])
        self.assertTrue(b["complete"])
        self.assertEqual(b["queue_seconds"], 18)
        delta = self.candidate.changes(a, b)
        self.assertEqual(delta["new_pending"], [])
        self.assertEqual(delta["newly_verified"], ["synthetic-smoke · " + self.a])
        with self.assertRaises(ValueError):
            self.candidate.changes(a, dict(b, candidate="changed"))

    def test_targeted_smoke_keeps_other_method_pending(self):
        second = devices.SMOKE["android"]["scan"][1]
        self.android_row["expected"].append(second)
        result = self.candidate.verify(self.pin, [self.run, self.other])
        self.assertFalse(result["complete"])
        self.assertEqual(result["groups"][1]["observed"], [self.a])
        self.assertEqual(result["groups"][1]["missing"], [second])

    def test_reject_changed_inputs_or_target_and_mixed_private_results(self):
        for tweak in (dict(fixture=None), dict(version="old"), dict(private=True), dict(stamp="old"),
                      dict(target="other"), dict(device={}), dict(artifacts={"app": "changed"})):
            with self.assertRaises(ValueError):
                self.candidate.verify(self.pin, [self.run, dict(self.run, run="diff", **tweak)])
        with self.assertRaises(ValueError):
            self.candidate.verify(self.pin, [self.run, self.run])

    def test_failed_skipped_and_missing_evidence_are_not_passes(self):
        for bad in (dict(outcome="phase-failed"), dict(gaps=["missed"]), dict(evidence="incomplete"),
                    dict(cases=[dict(id=self.a, status="skipped")]), dict(cases=[])):
            result = self.candidate.verify(self.pin, [self.run, dict(self.other, **bad)])
            self.assertFalse(result["complete"])

    def test_strict_matrix(self):
        for group in (dict(self.ios_row, private=True), dict(self.ios_row, expected=["JerreaderUITests/Foo"]),
                      dict(self.android_row, expected=[devices.PHOTO + "verifyReturnPosition"]),
                      dict(self.android_row, expected=[self.a, self.a])):
            with self.assertRaises(ValueError):
                self.candidate.candidate(guard.ROOT, [group])

    def test_green_exit_with_omitted_method_does_not_pass(self):
        with tempfile.TemporaryDirectory() as d:
            root = Path(d)
            (root / "02-ui-test.log").write_text("Test Case '-[JerreaderUITests.A testEdge]' passed (24.0 seconds).\n")
            self.assertEqual(reports.missing_selectors(root, ["JerreaderUITests/A/testEdge", self.ios]), [self.ios])

    def test_timeout_warning_never_edits_explicit_order(self):
        names = [devices.PHOTO + "verifyReturnPosition", "comic.Other"]
        with patch.object(devices, "history", return_value={names[0]: [(1308, "ok")]}):
            notes = devices.recommendations(Path("."), "android", names, {"JERREADER_ANDROID_CONTINUE_ON_FAILURE": "1"})
        self.assertTrue(any("900s" in msg for msg in notes))
        self.assertEqual(names[1], "comic.Other")


class HostedMacPolicy(unittest.TestCase):
    def test_telemetry_only_on_isolated_hosted_mac(self):
        env = dict(GITHUB_ACTIONS="true", PILOT_RUNNER="github-hosted", GITHUB_EVENT_NAME="workflow_dispatch",
                   GITHUB_REPOSITORY=ci.REPOSITORY, GITHUB_WORKSPACE=str(guard.ROOT), RUNNER_OS="macOS")
        self.assertFalse(guard.hosted_mac(env))
        home = Path("/tmp/runner")
        with patch.object(guard, "ROOT", home / "work/Jerreader-CI/Jerreader-CI"), patch.object(Path, "home", return_value=home):
            env["GITHUB_WORKSPACE"] = str(guard.ROOT)
            self.assertTrue(guard.hosted_mac(env))
            self.assertFalse(guard.hosted_mac(dict(env, PILOT_RUNNER="self-hosted")))
            self.assertFalse(guard.hosted_mac(dict(env, GITHUB_REPOSITORY="WZR0821/Jerreader")))

    def test_live_vm_sensor_cannot_mask_bad_memory_disk_or_missing_thermal(self):
        args = ("4", "{ 3 2 1 }", "System-wide memory free percentage: 56%", "1",
                "No thermal warning level has been recorded", 32 * 1024**3)
        for invalid in (None, "nominal", True, -1, 4):
            with self.assertRaises(guard.MonitorUnavailable):
                guard.parse_health(*args, vm_thermal=invalid)
        sample = guard.parse_health(*args, vm_thermal=1)
        self.assertIsNone(sample["throttled"])
        self.assertEqual(sample["thermal_state"], 1)
        self.assertTrue(guard.unsafe(dict(sample, disk_gib=11)))
        self.assertTrue(guard.unsafe(dict(sample, memory_free=10)))
        with self.assertRaises(guard.MonitorUnavailable):
            guard.parse_health(*args[:2], "unknown memory", *args[3:], vm_thermal=1)
