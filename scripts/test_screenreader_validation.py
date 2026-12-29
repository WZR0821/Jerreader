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
                     patch.object(guard, "read", return_value=WORK),
                     patch.object(guard, "SCREENREADER_ROOTS", (
                         Path("/fixture/Builds/读屏翻译"), Path.home() / "Documents/ChatGPT/识屏翻译"))):
            stub.start()
            self.addCleanup(stub.stop)
        self.phone = dict(udid=UDID, state="Shutdown", name="Jerreader iPhone 15 Pro Max")

    def test_local_roots_come_from_an_optional_file_and_must_be_specific(self):
        config = self.folder / "roots"
        self.assertEqual(guard.local_screenreader_roots(config), ())
        config.write_text("/fixture/disk/Builds/读屏翻译\n\n/\n/fixture\n/fixture/disk/Builds\n"
                          "relative/disk/Builds/读屏翻译\n/fixture/disk/Builds/../../..\n", encoding="utf-8")
        self.assertEqual(guard.local_screenreader_roots(config), (Path("/fixture/disk/Builds/读屏翻译"),))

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

    def test_core_copy_workers_and_package_link_require_the_opt_in(self):
        # The SwiftPM driver uses a response file, the frontend has primary
        # files, and the final link has no Swift source on its command line.
        root = "/fixture/Builds/读屏翻译/core-验收"
        build = root + "/build/x86_64-apple-macosx/debug"
        commands = (
            f"swift-frontend -frontend -c -primary-file {root}/src/ScreenTranslate/Core/APIClient.swift "
            f"{root}/src/ScreenTranslate/Core/Appearance.swift -module-name ScreenTranslateCore",
            f"swift-frontend -frontend -c {root}/src/Tests/ScreenTranslateCoreTests/Audit55BlocksProbeTests.swift "
            f"-primary-file {root}/src/Tests/ScreenTranslateCoreTests/AuditCodeLine.swift "
            "-module-name ScreenTranslateCoreTests",
            f"swiftc -module-name ScreenTranslateCore -emit-dependencies -emit-module "
            f"-emit-module-path {build}/Modules/ScreenTranslateCore.swiftmodule "
            f"-output-file-map {build}/ScreenTranslateCore.build/output-file-map.json "
            f"-parse-as-library -incremental -c @{build}/ScreenTranslateCore.build/sources",
            f"swiftc -L {build} -o {build}/ScreenTranslateCorePackageTests.xctest/Contents/MacOS/"
            "ScreenTranslateCorePackageTests -module-name ScreenTranslateCorePackageTests",
        )
        for command in commands:
            process = "12753 12729 12729 " + command.split()[0] + " " + command
            with self.subTest(command=command), patch.object(guard, "read", return_value=process):
                self.assertIsNotNone(guard.foreign_reason())
                self.assertIsNone(guard.foreign_reason(allow_screenreader=True))

    def test_build_inputs_in_reader_roots_include_independent_copies(self):
        for root in (str(Path.home() / "Documents/ChatGPT/识屏翻译"),
                     "/fixture/Builds/读屏翻译/独立复验/55"):
            for command in (
                f"swift-frontend -frontend -emit-module {root}/ScreenTranslate/Core/APIClient.swift",
                f"swiftc -filelist {root}/Build/TranslateShare.SwiftFileList -module-name TranslateShare",
                f"swiftc -c @{root}/core-旧55/build/ScreenTranslateCore.build/sources",
                f"swiftc -output-file-map {root}/Build/TranslateProvider.build/map.json",
                f"xcodebuild -scheme ScreenTranslate -derivedDataPath {root}/sim-验收 build-for-testing",
                f"xcodebuild test-without-building -xctestrun {root}/sim-验收/Build/Products/QA.xctestrun",
            ):
                with self.subTest(command=command):
                    self.assertTrue(guard.screenreader_worker(command.split()[0], command))

    def test_paths_are_scoped_to_project_inputs_and_outputs_not_incidental_options(self):
        root = "/fixture/Builds/读屏翻译"
        for command in (
            "swiftc -module-name ScreenTranslateCore -c /tmp/Elsewhere.swift",
            "swift-frontend -c /tmp/读屏翻译/core-验收/Other.swift",
            f"swift-frontend -c {root}副本/Other.swift",
            f"swiftc -c {root}/../Other/Main.swift",
            f"swiftc -I {root}/core-验收/build -c /other/File.swift",
            f"swift-frontend -index-store-path {root}/core-验收/index -module-name ScreenTranslateCore",
            f"swiftc -module-name Other -c /tmp/Other.swift -o {root}/out",
            f"swiftc -enable-testing /tmp/Other.swift -o {root}/out",
            f"swiftc -I {root}/core-验收/NotAnInput.swift",
            f"swiftc -primary-file /other/Other.swift {root}/core-验收/Core.swift",
            f"swiftc -repl -o {root}/core-验收/out",
            f"swiftc -module-name JerreaderTests -emit-module-path {root}/test.swiftmodule",
            f"swiftc -c {guard.ROOT}/Source.swift -o {root}/out",
            f"xcodebuild -project Other.xcodeproj -derivedDataPath {root}/sim-验收 build",
            f"xcodebuild -project Jerreader.xcodeproj -derivedDataPath {root}/sim-验收 test",
            f"xcodebuild -scheme Other -derivedDataPath {root}/sim-验收 test",
            f"xcodebuild -resultBundlePath {root}/sim-验收/QA.xcresult test",
            f"xcodebuild -derivedDataPath {root}/sim-验收 archive",
            f"java org.gradle.wrapper.GradleWrapperMain -p {root}/core-验收",
            f"emulator -avd Other -datadir {root}/device",
        ):
            process = "987 9 987 " + command.split()[0] + " " + command
            with self.subTest(command=command), patch.object(guard, "read", return_value=process):
                self.assertIsNotNone(guard.foreign_reason(allow_screenreader=True))

    def test_explicit_sdk_modules_require_the_actual_reader_output(self):
        root = "/fixture/Builds/读屏翻译/independent/ios"
        for action, name in (("-emit-pcm", "simd"), ("-compile-module-from-interface", "Foundation")):
            cmd = f"swift-frontend -frontend {action} -module-name {name} -o {root}/Modules/{name}"
            proc = "991 99 991 swift-frontend " + cmd
            with self.subTest(action=action), patch.object(guard, "read", return_value=proc):
                self.assertIsNotNone(guard.foreign_reason())
                self.assertIsNone(guard.foreign_reason(allow_screenreader=True))
            for bad in (cmd.replace("-o ", "-I "), cmd.replace("-o ", "-module-cache-path "),
                        cmd.replace(root, "/tmp/Elsewhere"), cmd.replace(root, root + "/../.."),
                        cmd + " -o /tmp/other", cmd + " -primary-file /other/Test.swift",
                        cmd + " -module-name Other", cmd + " -c", cmd + " -interpret"):
                with self.subTest(command=bad):
                    self.assertFalse(guard.screenreader_worker("swift-frontend", bad))
            self.assertFalse(guard.screenreader_worker("swiftc", cmd))

    def test_independent_xcode_source_needs_matching_directory_and_all_outputs(self):
        root = "/fixture/Builds/读屏翻译/independent/ios"
        source = "/tmp/iostest/ScreenTranslate/Core/App.swift"
        cmd = (f"swift-frontend -frontend -c -primary-file {source} {root}/DerivedSources/Generated.swift "
               f"-module-name ScreenTranslate -o {root}/ScreenTranslate/App.o")
        self.assertTrue(guard.screenreader_worker("swift-frontend", cmd))
        for bad in (cmd.replace("ScreenTranslate/Core", "ScreenTranslateOther/Core"),
                    cmd.replace("ScreenTranslate/Core", "ScreenTranslate/../Core"),
                    cmd.replace("-module-name ScreenTranslate", "-module-name Other"),
                    cmd.replace("-o ", "-I "), cmd + " -o /tmp/App.o", cmd + " /other/Other.swift"):
            with self.subTest(command=bad):
                self.assertFalse(guard.screenreader_worker("swift-frontend", bad))

    def test_exiting_compiler_requires_positive_direct_or_build_service_parent(self):
        project = "70 1 70 xcodebuild xcodebuild -project ScreenTranslate.xcodeproj build-for-testing\n"
        service = "71 70 71 SWBBuildService /tools/SWBBuildService\n"
        worker = "72 71 72 swift-frontend (swift-frontend)"
        for proc in (project + service + worker, project + worker.replace("72 71", "72 70")):
            with patch.object(guard, "read", return_value=proc) as read:
                self.assertIsNone(guard.foreign_reason(allow_screenreader=True))
                read.assert_called_once()
                self.assertIsNotNone(guard.foreign_reason())
        for proc in (worker, service + worker, project + worker, project + service + worker + " -c",
                     project + service.replace("SWBBuildService", "Other") + worker,
                     project + service + worker + "\n73 1 73 swift-frontend (swift-frontend)"):
            with self.subTest(proc=proc), patch.object(guard, "read", return_value=proc):
                self.assertIsNotNone(guard.foreign_reason(allow_screenreader=True))

    def test_extensions_share_the_app_sources_only_in_matching_xcode_target(self):
        root = "/fixture/Builds/读屏翻译/verification/ios/Build/Intermediates.noindex"
        for module in ("TranslateShare", "TranslateProvider"):
            path = f"{root}/ScreenTranslate.build/Debug-iphonesimulator/{module}.build/Objects-normal/x86_64"
            args = (f"swift-frontend -frontend -c /tmp/qa/ScreenTranslate/Core/APIClient.swift "
                    f"-primary-file /tmp/qa/{module}/Entry.swift -module-name {module} "
                    f"-supplementary-output-file-map {path}/supplementaryOutputs-14 -o {path}/StageWords.o")
            for sample in (args, args.replace(f"/{module}/Entry.swift", "/ScreenTranslate/Core/StageWords.swift")):
                self.assertTrue(guard.screenreader_worker("swift-frontend", sample))
            for bad in (args.replace("/qa/ScreenTranslate/", "/qa/Other/"),
                        args.replace("/qa/ScreenTranslate/", "/other/ScreenTranslate/"),
                        args.replace("ScreenTranslate.build", "Other.build"),
                        args.replace(module + ".build", "Other.build"),
                        args.replace("-module-name " + module, "-module-name Other"),
                        args + " /tmp/Other/Injected.swift", args + " -o /tmp/unrelated.o"):
                self.assertFalse(guard.screenreader_worker("swift-frontend", bad), bad)

    def test_copy_test_sources_must_match_the_specific_test_product(self):
        root = "/fixture/Builds/读屏翻译/verification/ios/Build/Intermediates.noindex"
        for module, sources in (
                ("ScreenTranslateTests", "/tmp/qa/Tests/ScreenTranslateCoreTests/Build52Tests.swift "
                 "/tmp/qa/Tests/iOSTests/Release140ScreenTests.swift"),
                ("ScreenTranslateUITests", "/tmp/qa/Tests/UITests/Build55VisualAndFlowUITests.swift")):
            path = f"{root}/ScreenTranslate.build/Debug-iphonesimulator/{module}.build/Objects-normal/x86_64"
            cmd = f"swift-frontend -frontend -c {sources} -module-name {module} -o {path}/Example.o"
            self.assertTrue(guard.screenreader_worker("swift-frontend", cmd))
            for bad in (cmd.replace("/Tests/", "/TestsOther/"), cmd.replace(".build/Objects", ".buildX/Objects"),
                        cmd.replace(module, "TranslateShare"), cmd + " /other/ScreenTranslate/Source.swift",
                        cmd + " /tmp/qa/Tests/Other/Example.swift", cmd + " /tmp/qa/Tests/UITests/../Other.swift"):
                self.assertFalse(guard.screenreader_worker("swift-frontend", bad), bad)

    def test_official_swiftpm_copy_needs_consistent_live_ancestry(self):
        # Shape of the independently staged 251 build. The process locale can
        # show an exited worker as <defunct> rather than (swift-frontend).
        root = "/tmp/verification/work"
        scratch = root + "/core/x86_64-apple-macosx/debug"
        test = f"92642 92600 92642 swift-package /tools/swift-test --jobs 4 --scratch-path {root}/core\n"
        for module, directory in (("ScreenTranslateCore", "ScreenTranslate/Core"),
                                  ("ScreenTranslateCoreTests", "Tests/ScreenTranslateCoreTests")):
            driver = (f"92733 92642 92733 swift-driver /tools/swift-driver --driver-mode=swiftc -module-name {module} "
                      f"-emit-module-path {scratch}/Modules/{module}.swiftmodule "
                      f"-output-file-map {scratch}/{module}.build/output-file-map.json "
                      f"-c @{scratch}/{module}.build/sources -package-name official\n")
            worker = (f"92736 92733 92736 swift-frontend /tools/swift-frontend -frontend -c "
                      f"-primary-file {root}/official/{directory}/Example.swift -module-name {module} "
                      f"-supplementary-output-file-map /tmp/TemporaryDirectory.qPIqO1/supplementaryOutputs-2 "
                      f"-o {scratch}/{module}.build/Example.swift.o -package-name official")
            exited = "92736 92733 92736 swift-frontend <defunct>"
            for row in (worker, exited, exited.replace("<defunct>", "(swift-frontend)")):
                with patch.object(guard, "read", return_value=test + driver + row):
                    self.assertIsNotNone(guard.foreign_reason())
                    self.assertIsNone(guard.foreign_reason(allow_screenreader=True))
                    self.assertIsNone(guard.foreign_reason(paired_screenreader=True))
            for bad in (
                    driver + worker, test + exited, test + driver.replace("92733 92642", "92733 123") + exited,
                    test + driver + worker.replace("92736 92733", "92736 123"),
                    test + driver + worker.replace("/official/", "/unrelated/"),
                    test + driver + worker.replace("Example.swift ", "../Example.swift "),
                    test + driver + worker.replace("-o " + scratch, "-o /other"),
                    test + driver + worker + " /tmp/other/Another.swift",
                    test + driver + worker + " -filelist /tmp/other/inputs",
                    test + driver + worker + " -interpret",
                    test + driver + worker.replace(module, "Other"),
                    test.replace("/core", "/other") + driver + exited,
                    test + driver.replace("/sources", "/other") + exited,
                    test + driver.replace("official", "unrelated") + exited,
                    test + driver + exited + "\n800 1 800 swiftc swiftc -c /other/Else.swift"):
                with self.subTest(module=module, command=bad[-130:]), patch.object(guard, "read", return_value=bad):
                    self.assertIsNotNone(guard.foreign_reason(allow_screenreader=True))
                    self.assertIsNotNone(guard.foreign_reason(paired_screenreader=True))

    def test_recognized_copy_does_not_hide_a_second_unrelated_build(self):
        path = "/fixture/Builds/读屏翻译/core-验收/src/ScreenTranslate/Core/APIClient.swift"
        copy = f"12753 12729 12729 swift-frontend swift-frontend -c -primary-file {path}\n"
        with patch.object(guard, "read", return_value=copy + "202 2 202 swiftc swiftc -c /other/Main.swift"):
            self.assertIn("pid 202", guard.foreign_reason(allow_screenreader=True))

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
