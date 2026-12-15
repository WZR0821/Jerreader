#!/usr/bin/env python3
"""Hosted, unsigned checks for one explicitly selected private commit. No device, publish or signing."""
import argparse
import json
import os
from pathlib import Path
import plistlib
import re
import shutil
import subprocess
import sys
import tempfile
import time

import validation_inputs as inputs
import validation_plan as plans
import validation_report as reports

ROOT = Path(__file__).resolve().parents[1]
LOCK = "Jerreader.xcodeproj/project.xcworkspace/xcshareddata/swiftpm/Package.resolved"
WORKFLOW = ".github/workflows/jerreader-private.yml"
REPOSITORY = "WZR0821/Jerreader-CI"


def require(ok, message):
    if not ok:
        raise ValueError(message)


def hosted(lane, env, system):
    required = {"GITHUB_ACTIONS": "true", "PILOT_RUNNER": "github-hosted", "GITHUB_EVENT_NAME": "workflow_dispatch",
                "GITHUB_REPOSITORY": REPOSITORY, "GITHUB_REF": "refs/heads/main", "GITHUB_RUN_ATTEMPT": "1",
                "RUNNER_OS": {"ios": "macOS", "android": "Linux"}[lane]}
    require(system == {"ios": "darwin", "android": "linux"}[lane] and
            all(env.get(k) == v for k, v in required.items()), "Use the manual private workflow. Local builds require safe entry scripts.")
    require(re.fullmatch("[0-9a-f]{40}", env.get("GITHUB_SHA", "")), "missing candidate commit")
    require(not any(key.startswith(("JERREADER_ANDROID_", "JERREADER_PHOTO_", "JERREADER_ALLOW_", "JERREADER_SESSION_",
                                    "JERREADER_SIMULATOR_", "JERREADER_MANGA_", "JERREADER_TEST_")) for key in env),
            "unexpected device, exception or fixture settings")


def verify_inputs(root):
    pins = json.loads((root / LOCK).read_text())["pins"]
    require(pins and len({p["identity"] for p in pins}) == len(pins) and all(
        re.fullmatch(r"https://github\.com/[a-zA-Z0-9_.-]+/[a-zA-Z0-9_.-]+", p["location"]) and
        re.fullmatch("[0-9a-f]{40}", p["state"]["revision"]) for p in pins), "invalid SwiftPM lock")
    wrapper = (root / "gradle/wrapper/gradle-wrapper.properties").read_text()
    require(re.search(r"^distributionSha256Sum=[0-9a-f]{64}$", wrapper, re.M), "missing Gradle checksum")
    version = inputs.project_version(root, True)
    require(version and version == inputs.project_version(root, False), "different app versions")
    return version, len(pins)


def summary(message):
    print(message, flush=True)
    with Path(os.environ["GITHUB_STEP_SUMMARY"]).open("a") as file:
        file.write(message + "\n\n")


def run(label, args, log):
    started = time.monotonic()
    with log.open("w") as stream:
        code = subprocess.call(args, stdout=stream, stderr=subprocess.STDOUT)
    summary("- %s · %ds · exit %d" % (label, time.monotonic() - started, code))
    if code:
        # Keep raw build and XCTest logs on the ephemeral VM.
        errors = [line[:250] for line in log.read_text(errors="replace").splitlines()
                  if re.search(r"^([eE]: |FAILURE|ERROR|Error|error:|> |safe_xcodebuild: (STOP|FAIL|QUEUE)|\* What went wrong)|: error: ", line)]
        for line in errors[:8]:
            print("  " + line)
        raise RuntimeError(label + " failed. No automatic retry.")


def android(tmp):
    java = Path(os.environ["JAVA_HOME"]) / "release"
    require(re.search(r'^JAVA_VERSION="17[."]', java.read_text(), re.M), "expected JDK 17")
    sdk = Path(os.environ["ANDROID_HOME"])
    platform = sdk / "platforms/android-37.0/android.jar"
    tools = sdk / "build-tools/36.0.0/aapt2"
    if not (platform.is_file() and tools.is_file()):
        run("SDK", [str(sdk / "cmdline-tools/latest/bin/sdkmanager"), "platforms;android-37.0",
                    "build-tools;36.0.0"], tmp / "sdk.log")
    require(platform.is_file() and tools.is_file(), "incomplete Android SDK 37.0 / build tools 36.0.0")
    require(shutil.disk_usage(ROOT).free > 8 * 1024**3, "less than 8 GiB available for Gradle")
    summary("JDK 17 · SDK 37.0 · Build Tools 36.0.0 · " + java.read_text().split('JAVA_VERSION="')[1].split('"')[0])
    files = inputs.snapshot(ROOT, inputs.ANDROID)
    stamp = inputs.build_id(files, "android", "debug", inputs.toolchain(ROOT, os.environ, "android"))
    run("Android full", ["./gradlew", "--no-parallel", "--no-daemon", "--no-configuration-cache", "--no-build-cache",
        "--console=plain", "--max-workers=2", "-Dorg.gradle.jvmargs=-Xmx3g -Dfile.encoding=UTF-8 -XX:ActiveProcessorCount=2",
        "-Pkotlin.compiler.execution.strategy=in-process", "-Pjerreader.buildStamp=" + stamp, *plans.FULL], tmp / "01-android.log")
    evidence = reports.unit_evidence(ROOT, tmp, plans.FULL)
    require(evidence and not evidence["gaps"] and evidence["cases"] and
            all(c["status"] == "passed" and c["source"] == "executed" for c in evidence["cases"]),
            "missing, skipped, cached or failing Android unit tests")
    artifacts = inputs.apk_hashes(ROOT / "androidApp/build/outputs", "debug")
    require(inputs.snapshot(ROOT, inputs.ANDROID) == files, "Android inputs changed during build")
    summary("%d tests passed · Debug lint · %d APKs · %s · artifact digest %s" %
            (len(evidence["cases"]), len(artifacts), stamp, inputs.digest(artifacts)))


def ios(tmp):
    dev = Path(os.environ["DEVELOPER_DIR"])
    with (dev.parent / "version.plist").open("rb") as f:
        version = plistlib.load(f)
    require(version["CFBundleShortVersionString"] == "26.3", "expected Xcode 26.3")
    summary("Xcode 26.3 · " + version["ProductBuildVersion"])
    logs = inputs.data_root(ROOT) / "SafeValidationLogs"
    for mode in ("doctor", "host-test", "build"):
        before = set(logs.glob("*/summary.json"))
        run(mode, ["scripts/safe_xcodebuild.sh", mode], tmp / (mode + ".log"))
        if mode == "doctor":
            continue
        current = set(logs.glob("*/summary.json")) - before
        require(len(current) == 1, "missing or ambiguous iOS summary")
        r = json.loads(current.pop().read_text())
        require(r["mode"] == mode and r["outcome"] == "passed", "unsuccessful guarded step")
        if mode == "host-test":
            require(r["host_passed"] and not r["plan"]["deferred"] and set(r["host_passed"]) == set(r["plan"]["selected"]),
                    "incomplete host suite")
            summary("%d Swift suites passed" % len(r["host_passed"]))
        else:
            require(r["artifacts"].get("Jerreader.app"), "no unsigned app proof")
            summary("Unsigned Debug · " + r["build_stamp"] + " · " + r["artifacts"]["Jerreader.app"])


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("lane", choices=("plan", "android", "ios"))
    lane = parser.parse_args().lane
    if lane == "plan":
        print(verify_inputs(ROOT), plans.FULL, ["doctor", "host-test", "build"])
        return
    hosted(lane, os.environ, sys.platform)
    require(Path.cwd().resolve() == ROOT, "wrong checkout")
    sha = os.environ["GITHUB_SHA"]
    require(subprocess.check_output(["git", "rev-parse", "HEAD"], text=True).strip() == sha, "checkout mismatch")
    require(not any((ROOT / p).exists() for p in ("keystore.properties", "local.properties", "PrivateTestFixtures")),
            "unexpected private inputs")
    version, count = verify_inputs(ROOT)
    files = inputs.snapshot(ROOT, (*inputs.ANDROID, *inputs.IOS, "scripts", WORKFLOW))
    summary("## %s · Jerreader %s · %s" % (lane, version, sha))
    summary("%d inputs · %s · %d SwiftPM pins · %.1f GiB free" %
            (len(files), inputs.digest(files), count, shutil.disk_usage(ROOT).free / 1024**3))
    with tempfile.TemporaryDirectory() as tmp:
        (android if lane == "android" else ios)(Path(tmp))
    require(inputs.snapshot(ROOT, (*inputs.ANDROID, *inputs.IOS, "scripts", WORKFLOW)) == files, "checkout changed")
    summary("Device and release acceptance still required.")


if __name__ == "__main__":
    main()
