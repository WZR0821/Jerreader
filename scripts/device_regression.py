#!/usr/bin/env python3
"""Plan bounded device batches from local evidence. No implicit device permission."""
import argparse
import csv
import json
import math
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile

import validation_inputs as inputs

ROOT = Path(__file__).resolve().parents[1]
SMOKE = {
    "android": {
        "scan": ["library.PhotoScanFlowTest#verifyEdgeUndo",
                 "library.PhotoScanFlowTest#verifySyntheticReturnPosition"],
        "learning": ["learning.LearningUiParityTest#fourTabsOpenOnTodayWithItsNumbers",
                     "learning.LearningUiParityTest#todayFitsOneScreen"],
    },
    "ios": {
        "scan": ["JerreaderUITests/JerreaderPhotoScanUITests/testOutlyingFrameAndReturnToPhoto",
                 "JerreaderUITests/JerreaderPhotoScanUITests/testTheMagnifierIsDrawnOverTheFrame"],
        "learning": ["JerreaderUITests/JerreaderLearningUIUITests/testClearDemoFromToday"],
        "comic": ["JerreaderUITests/JerreaderScreenshotComicUITests/testATapAwayFromTheComicWindowOnlyClosesIt"],
    },
}
PATTERNS = {
    "android": r"[a-z]+\.[A-Za-z0-9_]+(?:#[A-Za-z0-9_]+)?",
    "ios": r"Jerreader(?:UI)?Tests/[A-Za-z0-9_]+(?:/[A-Za-z0-9_]+)?",
}
PHOTO = "library.PhotoScanFlowTest#"
PRIVATE_PHOTOS = {PHOTO + key for key in ("realPhotosThroughReviewFrameRotateDeleteAndConfirm",
                                         "comparePhotoScales", "verifyReturnPosition",
                                         "reviewPortraitAndLandscapePair")}


def kind(name):
    if name.split("#")[0] in ("reader.ReaderRealRubyBookTest", "reader.ReaderRealBookWindowTest",
                              "reader.ReaderRealBookWritingModeTest", "reader.ReaderRealBookSelectionMatrixTest"):
        return "book"
    if name in PRIVATE_PHOTOS or name.split("#")[0] in (
            "library.PhotoBatchBookTest", "library.ComicBoxSampleTest", "reader.ReaderOutlineRecoveryTest",
            "library.LocalBalloonTest", "reader.ReaderExternalPdfTest", "reader.ReaderLocalPublicationTest"):
        return "photos"
    if name == "library.PhotoScanFlowTest":
        return "mixed"
    if name.startswith("Jerreader"):
        if "PhotoScanUI" in name or "Real" in name:
            return name.split("/")[0] + "-local-review"
        return name.split("/")[0]
    return "large" if name.endswith(("#largeDarkLearningPages", "#contextualLargeFont")) else "standard"


def tsv(path):
    with path.open() as file:
        return list(csv.DictReader(file, delimiter="\t"))


def history(root, platform, wanted, synthetic=False):
    # A bounded set of small local records. Never open screenshots, user fixtures or result bundles.
    records = {name: [] for name in wanted}
    try:
        index = json.loads((root.parent / "device-times-index.json").read_text())
        if not isinstance(index, dict):
            index = {}
    except (ValueError, OSError):
        index = {}
    local = {f.name: f for f in root.glob("20*-*")}
    for run in sorted(set(index) | set(local), reverse=True)[:800]:
        if all(len(x) >= 8 for x in records.values()):
            break
        try:
            if run in index:
                rows = index[run]
            elif not ((folder := local[run]) / "summary.json").is_file():
                continue
            elif platform == "android" and (folder / "class-results.tsv").is_file():
                rows = tsv(folder / "class-results.tsv")
            elif (folder / "report.json").is_file():
                report = json.loads((folder / "report.json").read_text())
                rows = report["groups" if platform == "android" else "cases"]
                for item in rows:
                    item["fixture"] = report.get("fixture")
            else:
                continue
            for row in rows:
                key = row.get("class", row.get("id"))
                if platform == "ios" and key in SMOKE["ios"]["scan"]:
                    if synthetic != (row.get("fixture") == "scan-generated-pair"):
                        continue
                if key in records and len(records[key]) < 8:
                    if row["status"] == "timeout" and row.get("seconds") is None:
                        records[key].append((0, "timeout"))
                        continue
                    seconds = float(row["seconds"])
                    if 0 <= seconds < 86400:
                        records[key].append((math.ceil(seconds), row["status"]))
        except (OSError, TypeError, ValueError, KeyError, csv.Error, AttributeError):
            continue  # Unreadable evidence cannot reduce an estimate or imply a pass.
    return records


# The existing 31-image review/turn/delete runs took 788 s on Android and
# 571 s on iOS. Budget the additional editor step until a full-book sample
# is available. These estimates do not change the execution time limits.
FULL_BOOK_ESTIMATES = {
    "library.PhotoBatchBookTest": 900,
    "JerreaderUITests/JerreaderPhotoScanUITests/testAll31PhotosAreEditedPublishedAndReopenedInOrder": 660,
}


def batches(platform, names, records, budget=480, synthetic=False):
    if not names or any(not re.fullmatch(PATTERNS[platform], n) for n in names):
        raise ValueError("expected explicit test names, without options or wildcards")
    if len(set(names)) != len(names) or any(n.startswith((m + "/", m + "#")) for n in names for m in names):
        raise ValueError("duplicate or overlapping class/method selections")
    if not 60 <= budget <= 1800:
        raise ValueError("budget must be 60..1800 seconds")
    items = []
    for n in names:
        data = records.get(n, [])
        good = sorted(max(1, t) for t, status in data if status in ("ok", "passed"))
        estimate = good[math.ceil(len(good) * .90) - 1] if good else FULL_BOOK_ESTIMATES.get(n.split("#")[0], 180)
        timeout = bool(data and data[0][1] == "timeout")
        if timeout:
            estimate = max(estimate, data[0][0])
        items.append(dict(id=n, seconds=estimate, history=len(data), measured=bool(good),
                          timeout=timeout, group="scan-generated-pair" if synthetic and n in SMOKE["ios"]["scan"] else kind(n), isolated=timeout or estimate > budget or kind(n) == "mixed"))
    # Keep every selector. Only independent named tasks are reordered. Full/screen scopes stay untouched.
    result = []
    for item in sorted(items, key=lambda x: (x["isolated"], x["group"] in ("book", "photos") or x["group"].endswith("-local-review"),
                                             x["group"], x["seconds"])):
        last = result[-1] if result else None
        if (not last or last["group"] != item["group"] or last["isolated"] or item["isolated"]
                or last["seconds"] + item["seconds"] > budget or len(last["items"]) >= (12 if platform == "android" else 8)):
            result.append(dict(group=item["group"], seconds=0, isolated=item["isolated"], items=[]))
        result[-1]["items"].append(item)
        result[-1]["seconds"] += item["seconds"]
    return result


def recommendations(logs, platform, names, env):
    if not names:
        return []
    synthetic = env.get("JERREADER_DEVICE_FIXTURE") == "scan-generated-pair"
    rows = history(logs, platform, names, synthetic)
    plan = batches(platform, names, rows, synthetic=synthetic)
    default = (env.get("JERREADER_TEST_MAX_SECONDS", "180") if platform == "ios" else
               env.get("JERREADER_ANDROID_CLASS_TIMEOUT_SECONDS", "900")
               if env.get("JERREADER_ANDROID_CONTINUE_ON_FAILURE") == "1" else "1200")
    seconds = int(default) if default.isdecimal() else 0
    notes = []
    if len(plan) > 1:
        notes.append("Suggested %d independent batches for daily work. Explicit test order and scope are unchanged." % len(plan))
    for index, batch in enumerate(plan, 1):
        if len(plan) > 1:
            notes.append("Batch %d ~%ds (%s): %s" % (index, batch["seconds"], batch["group"],
                         ",".join(i["id"] for i in batch["items"])))
        for row in batch["items"]:
            if row["timeout"] or row["measured"] and row["seconds"] > seconds:
                notes.append("Timeout risk: %s (previous timeout or p90 over %ds). Diagnose separately; no automatic increase." %
                             (row["id"], seconds))
    return notes


def export_batches(folder, platform, names, plan):
    """Only selector lists and estimates, never shell commands or private paths."""
    if sorted(names) != sorted(i["id"] for b in plan for i in b["items"]):
        raise ValueError("batch inventory mismatch")
    folder.mkdir(mode=0o700, parents=True, exist_ok=False)
    for n, batch in enumerate(plan, 1):
        tasks = [i["id"] for i in batch["items"]]
        suffix = "-diagnose" if any(i["timeout"] for i in batch["items"]) else ""
        name = "%02d-%s%s.txt" % (n, batch["group"], suffix)
        (folder / name).write_text(",".join(tasks) + "\n")
    inputs.atomic_json(folder / "plan.json", dict(platform=platform, requested=names, plan=plan,
                                                  evidence="not executed"))


def command(platform, items, env):
    """Delegate to a single guarded invocation. Never inherit private fixtures into smoke."""
    env = dict(env)
    for key in list(env):
        if key.startswith(("JERREADER_", "TEST_RUNNER_JERREADER_", "SIMCTL_CHILD_JERREADER_")) and key not in {
            "JERREADER_ALLOW_SIMULATOR", "JERREADER_SIMULATOR_DESTINATION", "JERREADER_SIMULATOR_KEEP_SECONDS",
            "JERREADER_QUEUE_TIMEOUT_SECONDS", "JERREADER_BUILD_ROOT", "JERREADER_BUILD_JOBS", "JERREADER_XCODE_CACHE", "JERREADER_KEEP_EVIDENCE",
        }:
            del env[key]
    names = [x["id"] for x in items]
    if not names or not set(names).issubset(sum(SMOKE[platform].values(), [])):
        raise ValueError("only reviewed synthetic methods can be launched by the smoke shortcut")
    env["JERREADER_DEVICE_FIXTURE"] = "synthetic-smoke"
    if platform == "android":
        env.update(JERREADER_ANDROID_VALIDATION_SCOPE="classes", JERREADER_ANDROID_TEST_CLASSES=",".join(names))
        return ["scripts/safe_android_build.sh", "test"], env
    env["JERREADER_TEST_FILTER"] = ",".join(names)
    return ["scripts/safe_xcodebuild.sh", "ui-test"], env


def staged_pair(path):
    """Two generated parity images only. No directory enumeration or camera roll."""
    approved = json.loads((ROOT / "scripts/ci_assets.json").read_text())
    for index, label in enumerate(("fx01-stripe-perspective", "fx02-dark-curved"), 1):
        name = "shared/parity/scan/" + label + "/input.png"
        source = ROOT / name
        if source.resolve() != source or not source.is_file():
            raise ValueError("unexpected fixture source")
        dest = path / ("%02d.png" % index)
        dest.write_bytes(source.read_bytes())
        if inputs.file_sha(dest) != approved[name]:
            raise ValueError("unreviewed scan fixture")


def run_smoke(platform, items, env):
    import safe_ios_validation as guard
    args, settings = command(platform, items, env)
    mode = "android-test" if platform == "android" else "ui-test"
    options = guard.options([mode], settings)
    guard.verify_device_names(ROOT, guard.named_device_tests(options, settings))
    with tempfile.TemporaryDirectory(prefix="jerreader-smoke-") as scratch:
        if platform == "ios" and any(i["id"] in SMOKE["ios"]["scan"] for i in items):
            if not all(i["id"] in SMOKE["ios"]["scan"] for i in items):
                raise ValueError("use a dedicated scan batch")
            staged_pair(Path(scratch))
            settings["JERREADER_DEVICE_FIXTURE"] = "scan-generated-pair"
            settings["TEST_RUNNER_JERREADER_PHOTO_IMPORT_DIR"] = scratch
        return subprocess.call(args, env=settings)


def smoke_methods(platform, groups, only=None):
    """Narrow one approved group by exact method, without changing its fixture."""
    names = [name for key in groups.split(",") for name in SMOKE[platform][key]]
    if only is None:
        return names
    if "," in groups:
        raise ValueError("--only requires one smoke group")
    match = [n for n in names if n.rsplit("#" if platform == "android" else "/", 1)[-1] == only]
    if len(match) != 1:
        raise ValueError("--only must name one exact approved method from the selected smoke group")
    return match


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("platform", choices=SMOKE)
    group = parser.add_mutually_exclusive_group(required=True)
    group.add_argument("--smoke", help="comma-separated reviewed synthetic sets")
    group.add_argument("--names", help="plan only, comma-separated class/method selectors")
    group.add_argument("--from-tsv", type=Path, help="plan an old Android class-results.tsv without rerunning it")
    parser.add_argument("--only", help="select one exact method name within a single --smoke group")
    parser.add_argument("--budget", type=int, default=480, help="estimated test time, excludes boot")
    parser.add_argument("--json", action="store_true")
    parser.add_argument("--export", type=Path, help="new local directory for frozen selector lists, no test is launched")
    parser.add_argument("--run", action="store_true", help="one synthetic batch via the existing safe entry")
    opts = parser.parse_args()
    platform = opts.platform
    try:
        if opts.only is not None and not opts.smoke:
            raise ValueError("--only requires --smoke")
        if opts.smoke:
            names = smoke_methods(platform, opts.smoke, opts.only)
        elif opts.from_tsv and platform == "android":
            names = [row["class"] for row in tsv(opts.from_tsv)]
        elif opts.names:
            names = opts.names.split(",")
        else:
            raise ValueError("--from-tsv requires android")
        records = history(inputs.data_root(ROOT) / "SafeValidationLogs", platform, names, bool(opts.smoke))
        plan = batches(platform, names, records, opts.budget, bool(opts.smoke))
        if opts.export:
            if opts.run or opts.smoke:
                raise ValueError("--export only applies to --names or --from-tsv plans")
            import safe_ios_validation as guard
            guard.verify_device_names(ROOT, names)
            export_batches(opts.export, platform, names, plan)
        if opts.json:
            print(json.dumps(plan, indent=2), flush=True)
        else:
            print("Plan only until --run. No coverage credit. Estimates exclude build, boot and evidence.")
            if opts.only is not None:
                print("One method only. Other methods are still required for full coverage.")
            for index, batch in enumerate(plan, 1):
                print("Batch %d | %s | ~%ds" % (index, batch["group"], batch["seconds"]))
                for row in batch["items"]:
                    note = "TIMEOUT: diagnose separately" if row["timeout"] else "p90" if row["measured"] else "estimate"
                    print("  %4ds  %-12s %s" % (row["seconds"], note, row["id"]))
            sys.stdout.flush()
        if opts.run:
            if not opts.smoke or len(plan) != 1 or any(i["timeout"] for i in plan[0]["items"]):
                raise ValueError("run one reviewed smoke batch only, diagnose timeouts before another attempt")
            if Path.cwd().resolve() != ROOT:
                raise ValueError("run from the repository root")
            return run_smoke(platform, plan[0]["items"], os.environ)
    except (KeyError, ValueError, RuntimeError, OSError) as error:
        parser.error(str(error))
    return 0


if __name__ == "__main__":
    sys.exit(main())
