#!/usr/bin/env python3
"""Freeze one device checklist and reconcile explicit run directories against it. Never launch tests."""
import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import sys

import device_regression as device
import validation_inputs as inputs
import validation_report as reports

ROOT = device.ROOT
MODES = ("android-test", "test", "ui-test")


def candidate(root, matrix):
    if not isinstance(matrix, list) or not matrix:
        raise ValueError("non-empty device checklist required")
    seen = set()
    for group in matrix:
        if set(group) != {"mode", "fixture", "private", "expected"}:
            raise ValueError("each group needs mode, fixture, private and expected")
        mode, fixture, private = group["mode"], group["fixture"], group["private"]
        if (mode not in MODES or (mode, fixture, private) in seen or type(private) is not bool or
                fixture not in (None, "synthetic-smoke", "scan-generated-pair") or (private and fixture)):
            raise ValueError("invalid or repeated mode/fixture combination")
        seen.add((mode, fixture, private))
        names = group["expected"]
        lane = "android" if mode == "android-test" else "ios"
        if not isinstance(names, list) or not names or len(set(names)) != len(names):
            raise ValueError("list every expected method once for this fixture")
        for name in names:
            if (not re.fullmatch(device.PATTERNS[lane], name) or
                    (lane == "android" and "#" not in name) or (lane == "ios" and name.count("/") != 2) or
                    mode == "test" and not name.startswith("JerreaderTests/") or
                    mode == "ui-test" and not name.startswith("JerreaderUITests/")):
                raise ValueError("expected exact test methods for " + mode)
            if fixture == "scan-generated-pair" and name not in device.SMOKE["ios"]["scan"]:
                raise ValueError("unexpected method for generated scan pair")
            if fixture == "synthetic-smoke" and name not in sum(device.SMOKE[lane].values(), []):
                raise ValueError("unexpected synthetic smoke method")
            if not private and (device.kind(name) in ("photos", "book") or
                                "JerreaderPhotoScanUITests/" in name and fixture != "scan-generated-pair"):
                raise ValueError("select the actual local fixture for this method")
    version = inputs.project_version(root, True)
    if not version or version != inputs.project_version(root, False):
        raise ValueError("app versions differ")
    stamps = {}
    if any(g["mode"] == "android-test" for g in matrix):
        tools = inputs.toolchain(root, os.environ, "android")
        stamps["android"] = inputs.build_id(inputs.snapshot(root, inputs.ANDROID), "android", "debug", tools)
    if any(g["mode"] != "android-test" for g in matrix):
        env = dict(os.environ)
        if not env.get("DEVELOPER_DIR"):
            env["DEVELOPER_DIR"] = subprocess.check_output(["/usr/bin/xcode-select", "-p"], text=True).strip()
        stamps["ios"] = inputs.build_id(inputs.snapshot(root, inputs.IOS), "simulator", "Debug",
                                         inputs.toolchain(root, env, "ios"))
    return dict(version=version, stamps=stamps, matrix=matrix)


def verify(frozen, runs):
    if len({r["run"] for r in runs}) != len(runs):
        raise ValueError("duplicate run")
    rows = []
    used = set()
    identities = {}
    for group in frozen["matrix"]:
        mode = group["mode"]
        lane = "android" if mode == "android-test" else "ios"
        expected = set(group["expected"])
        relevant = [r for r in runs if r["mode"] == mode and r["private"] is group["private"] and
                    r.get("fixture") == group["fixture"]]
        for r in relevant:
            if r["version"] != frozen["version"] or r["stamp"] != frozen["stamps"][lane]:
                raise ValueError("stale or mismatched result: " + r["run"])
            if not r["target"] or not r["artifacts"] or not r["device"]:
                raise ValueError("missing device or artifact proof: " + r["run"])
            identity = inputs.digest([r["target"], r["device"], r["artifacts"]])
            if identities.setdefault(mode, identity) != identity:
                raise ValueError("device, display or artifacts changed within " + mode)
            used.add(r["run"])
        proof = (reports.coverage(relevant, expected) if relevant else
                 dict(missing=sorted(expected), verified=[], unresolved=[]))
        issues = [r["run"] for r in relevant if r["evidence"] != "observed" or r["outcome"] != "passed"]
        rows.append(dict(mode=mode, fixture=group["fixture"], private=group["private"], expected=len(expected),
                         observed=proof["verified"], missing=proof["missing"], unresolved=proof["unresolved"],
                         blocked_runs=issues, runs=[r["run"] for r in relevant]))
    if len(used) != len(runs):
        raise ValueError("one or more runs do not match a checklist group or did not record fixture privacy")
    return dict(candidate=inputs.digest(frozen), version=frozen["version"], stamps=frozen["stamps"],
                checklist_only=True, complete=all(not r["missing"] and not r["unresolved"] and not r["blocked_runs"] for r in rows),
                groups=rows, queue_seconds=round(sum(r["queue_seconds"] for r in runs), 2),
                elapsed_seconds=round(sum(r["seconds"] for r in runs), 2))


def changes(previous, result):
    if previous["candidate"] != result["candidate"]:
        raise ValueError("compare only the same frozen candidate and checklist")
    def pending(doc):
        return {str(g["fixture"] or ("private" if g["private"] else "default")) + " · " + name
                for g in doc["groups"] for name in g["missing"] + g["unresolved"]}
    def blocked(doc):
        return {r for g in doc["groups"] for r in g["blocked_runs"]}
    return dict(new_pending=sorted(pending(result) - pending(previous)),
                newly_verified=sorted(pending(previous) - pending(result)),
                new_blocked_runs=sorted(blocked(result) - blocked(previous)))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    cmds = parser.add_subparsers(dest="action", required=True)
    pin = cmds.add_parser("freeze")
    pin.add_argument("matrix", type=Path)
    pin.add_argument("frozen", type=Path)
    check = cmds.add_parser("check")
    check.add_argument("frozen", type=Path)
    check.add_argument("runs", nargs="+", type=Path)
    check.add_argument("--out", type=Path, required=True)
    check.add_argument("--previous", type=Path)
    opts = parser.parse_args()
    try:
        if opts.action == "freeze":
            spec = candidate(ROOT, json.loads(opts.matrix.read_text()))
            with opts.frozen.open("x") as f:
                json.dump(spec, f, indent=2, sort_keys=True)
            print(inputs.digest(spec))
            return 0
        frozen = json.loads(opts.frozen.read_text())
        if candidate(ROOT, frozen["matrix"]) != frozen:
            raise ValueError("current source, version or toolchain changed since freeze")
        cache = inputs.data_root(ROOT) / "Reports" / "device-candidates"
        result = verify(frozen, [reports.cached(p.resolve(), cache) for p in opts.runs])
        if opts.previous:
            result["changes"] = changes(json.loads(opts.previous.read_text()), result)
        with opts.out.open("x") as f:
            json.dump(result, f, ensure_ascii=False, indent=2)
        print(json.dumps(dict(complete=result["complete"], **result["changes"]) if "changes" in result
                         else dict(complete=result["complete"], groups=[
            [g["mode"], g["fixture"], len(g["observed"]), g["expected"], g["missing"], g["unresolved"], g["blocked_runs"]]
            for g in result["groups"]]), ensure_ascii=False))
        return 0 if result["complete"] else 1
    except (OSError, ValueError, KeyError, TypeError, subprocess.SubprocessError) as e:
        parser.error(str(e))


if __name__ == "__main__":
    sys.exit(main())
