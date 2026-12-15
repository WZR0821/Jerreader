#!/usr/bin/env python3
"""Local, incremental regression evidence. Never launch a build or open a guest."""
import argparse
from collections import Counter
import datetime
import json
from pathlib import Path
import re
import struct
import xml.etree.ElementTree as ET

from validation_inputs import atomic_json, data_root, digest, file_sha
from validation_plan import UNIT

ROOT = Path(__file__).resolve().parent.parent
XCT = re.compile(r"Test Case '-\[(\w+)\.(\w+) (\w+)\]' (started|passed|failed|skipped|exceeded execution time allowance)(?: \(([\d.]+) seconds\))?")
ERROR = re.compile(r"AssertionError|AssertionFailedError|: error:|^e: |^error:|^Execution failed for task|"
                   r"^FAIL(?: |:)|^FAILURE:|Signal [0-9]+:|Process crashed|^Fatal error:|^RuntimeError:|"
                   r"exceeded execution time allowance|STALE_TEST_BINARY|^Exception in thread|^.* > .* FAILED$")
TASK = re.compile(r"^> Task (:\S+)(?: (UP-TO-DATE|FROM-CACHE|NO-SOURCE|SKIPPED|FAILED))?$")
CODES = {1: "started", 0: "passed", -1: "error", -2: "failed", -3: "skipped", -4: "skipped"}


def load(path, default=None):
    return json.loads(path.read_text()) if path.is_file() else default


def unit_evidence(root, directory, selected):
    """Snapshot only XML from Test tasks observed under the supervisor's lock."""
    logs = list(directory.glob("*-android.log"))
    if not logs:
        return {}
    tasks = {}
    with logs[-1].open(errors="replace") as stream:
        for line in stream:
            match = TASK.match(line.strip())
            if match and match[1] in selected and match[1] in UNIT.values():
                tasks[match[1]] = match[2] or "executed"
    cases = []
    gaps = []
    for task in UNIT.values():
        if task not in selected:
            continue
        state = tasks.get(task)
        if state not in ("executed", "UP-TO-DATE", "FROM-CACHE"):
            gaps.append(task + " " + (state or "not observed"))
            continue
        _, module, name = task.split(":")
        folder = root / module / "build/test-results" / name
        count = len(cases)
        for xml in sorted(folder.glob("TEST-*.xml")):
            # Old XML left after a failed/aborted build cannot count as a new execution.
            created = getattr(logs[-1].stat(), "st_birthtime", 0)
            if state == "executed" and xml.stat().st_mtime + 1 < created:
                continue
            for test in ET.parse(xml).iter("testcase"):
                status = next((s for tag, s in (("failure", "failed"), ("error", "error"), ("skipped", "skipped"))
                               if test.find(tag) is not None), "passed")
                cases.append(dict(id=test.attrib["classname"] + "#" + test.attrib["name"],
                                  status=status, source=state, task=task, seconds=float(test.get("time", 0))))
        if len(cases) == count:
            gaps.append(task + " missing test XML")
    if "--tests" in selected:
        selector = selected[selected.index("--tests") + 1]
        if not any(c["id"].split("#")[0] == selector or c["id"].replace("#", ".") == selector for c in cases):
            gaps.append("no result for " + selector)
    record = dict(tasks=tasks, cases=cases, gaps=gaps)
    atomic_json(directory / "units.json", record)
    return record


def health(path):
    seconds = Counter()
    prev = None
    free = []
    memory = []
    if path.is_file():
        with path.open() as stream:
            for line in stream:
                s = json.loads(line)
                now = datetime.datetime.fromisoformat(s["time"])
                if prev:
                    seconds[prev[0]] += max(0, (now - prev[1]).total_seconds())
                prev = s["phase"], now
                if "disk_gib" in s:
                    free.append(s["disk_gib"])
                if "memory_free" in s:
                    memory.append(s["memory_free"])
    return ({k: round(v, 3) for k, v in seconds.items()},
            round(min(free), 2) if free else None, min(memory, default=None))


def read_log(path, result):
    pending = {}
    fields = {}
    font = None
    def event(name, status, line, seconds=None):
        if status == "started":
            if name in pending:
                pending[name]["status"] = "incomplete"
            row = dict(id=name, status="incomplete", log=path.name, line=line, font=font)
            result["cases"].append(row)
            pending[name] = row
        else:
            row = pending.pop(name, None)
            if row is None:
                row = dict(id=name, log=path.name, font=font)
                result["cases"].append(row)
            row.update(status=status, line=line, seconds=seconds)
    with path.open(errors="replace") as stream:
        for i, raw in enumerate(stream, 1):
            line = raw.strip()
            if i == 1 and result["legacy_host"] and "/SafeHostTests/" in line and "-compile.log" not in path.name:
                name = re.sub(r"^\d+-", "", path.stem)
                # A legacy run had no per-suite manifest. Do not infer a pass from a command line alone.
                result["cases"].append(dict(id=name, status="incomplete", log=path.name))
            if (result["legacy_host"] and result["cases"] and result["cases"][-1]["log"] == path.name
                    and re.search(r"^(?:PASS|OK)\b|\bpassed\b|\b0 failures\b", line)):
                if result["cases"][-1]["status"] != "failed":
                    result["cases"][-1]["status"] = "passed"
            if (result["legacy_host"] and result["cases"] and result["cases"][-1]["log"] == path.name
                    and line.startswith(("FAIL ", "FAIL:"))):
                result["cases"][-1]["status"] = "failed"
            if i == 1 and " -only-testing:" in raw and not result["requested"]:
                result["requested"] = re.findall(r"-only-testing:([\w/]+)", raw)
            if (result["outcome"] != "passed" and "error" not in result and ERROR.search(line)
                    and not line.startswith(("echo ", "/usr/bin/"))):
                result["error"] = dict(log=path.name, line=i, message=line[:500])
            if line.startswith("No pictures pulled for "):
                result["gaps"].append(line.split(":", 1)[0])
            if line.startswith("Prepared UI task ") and "font scale" in line:
                font = line.split()[-1]
                result["fonts"].append(font)
            if line.startswith("INSTRUMENTATION_STATUS: "):
                key, _, value = line[24:].partition("=")
                if key in ("test", "class"):
                    fields[key] = value
            elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
                code = int(line.split(": ", 1)[1])
                if code in CODES and "class" in fields and "test" in fields:
                    name = fields["class"].removeprefix("com.jerreader.android.") + "#" + fields["test"]
                    event(name, CODES[code], i)
                fields.clear()
            elif "Test Case '-[" in line:
                match = XCT.search(line)
                if match:
                    status = "timeout" if match[4].startswith("exceeded") else match[4]
                    event("/".join(match.groups()[:3]), status, i, float(match[5]) if match[5] else None)
            elif "PARITY-SHOTS frames" in line:
                match = re.search(r"PARITY-SHOTS frames (\d+); misses (\d+)(.*)", line)
                if match:
                    result["frames"] += int(match[1])
                    result["misses"] += int(match[2])
                    if int(match[2]):
                        result["gaps"].append(match[0])
            elif line.startswith("CLASS RESULT "):
                match = re.match(r"CLASS RESULT (\S+): (\w+) .*?, (\d+)s\)", line)
                if match:
                    result["groups"].append(dict(id=match[1], status=match[2], seconds=int(match[3])))
            elif "Configuration cache entry" in line or "Reusing configuration cache" in line:
                result["configuration_cache"] = line[:160]
            elif "actionable tasks:" in line:
                result["gradle"] = line[:160]
            elif "cache hit" in line.lower() or "cache miss" in line.lower():
                key = "cache_hit_lines" if "cache hit" in line.lower() else "cache_miss_lines"
                result[key] = result.get(key, 0) + 1


def classify(summary, result):
    if summary["outcome"] == "passed":
        return "passed"
    if summary["outcome"] == "safety-stopped" and "deadline" in (summary.get("reason") or ""):
        return "timeout"
    if summary["outcome"] != "phase-failed":
        return summary["outcome"]
    message = result.get("error", {}).get("message", "") + " " + (summary.get("reason") or "")
    if re.search("exceeded|timeout|timed out", message, re.I) or any(g["status"] == "timeout" for g in result["groups"]):
        return "timeout"
    if re.search("crash|signal [0-9]", message, re.I) or any(g["status"] == "crash" for g in result["groups"]):
        return "crash"
    if "Assertion" in message or "XCTAssert" in message or message.startswith(("FAIL ", "FAIL:")):
        return "assertion"
    if ("build-for-testing" in message or "-compile failed" in message or
            (summary["mode"] in ("build", "analyze") and not result["cases"])):
        return "build"
    return "phase-failed"


def includes(name, selector):
    return name == selector or name.startswith((selector + "/", selector + "#"))


def missing_selectors(directory, names):
    """Failure to observe even one explicit selector invalidates a green process exit."""
    if not names:
        return []
    result = dict(legacy_host=False, cases=[], groups=[], requested=names, fonts=[], outcome="passed",
                  gaps=[], frames=0, misses=0)
    for mode in ("test", "ui-test", "android-device-tests"):
        for path in directory.glob("[0-9][0-9]-" + mode + ".log"):
            read_log(path, result)
    missing = []
    for name in names:
        matches = [c for c in result["cases"] if includes(c["id"], name)]
        if not matches or any(c["status"] != "passed" for c in matches):
            missing.append(name)
    return missing


def analyze(directory):
    summary = load(directory / "summary.json")
    mode = summary["mode"]
    samples, disk, memory = health(directory / "health.jsonl")
    plan = summary.get("plan") or {}
    units = load(directory / "units.json", {})
    tests = load(directory / "test-summary.json", {})
    device_times = Counter()
    device_events = Counter()
    timing_gaps = []
    details = directory / "device-times.jsonl"
    if details.is_file():
        for line in details.read_text().splitlines():
            try:
                step = json.loads(line)
                device_times[step["phase"]] += step["seconds"]
                device_events[step["phase"]] += 1
            except (KeyError, TypeError, ValueError):
                timing_gaps.append("incomplete device timing")
    android = load(directory / "android-device.json", {})
    device = {k: android[k] for k in ("avd", "sdk", "android_release", "screen", "density", "renderer") if k in android}
    if tests.get("devicesAndConfigurations"):
        device = tests["devicesAndConfigurations"][0]["device"]
    requested = [s.removeprefix("-only-testing:") for s in summary.get("filters", [])]
    requested += summary.get("android_classes", [])
    if mode == "host-test":
        requested = plan.get("selected", [])
    queued = {q["phase"]: q["seconds"] for q in summary.get("queue", [])}
    if "host_lock_seconds" in summary and summary["host_lock_seconds"] is not None:
        queued["host-lock"] = summary["host_lock_seconds"]
    if "queue" not in summary:
        queued = {p: t for p, t in samples.items() if p.endswith("-queue")}
    result = dict(run=directory.name, mode=mode, outcome=summary["outcome"], profile=summary.get("profile"),
                  device_events=dict(device_events), simulator_reused=summary.get("simulator_reused"),
                  fixture=summary.get("fixture"),
                  version=summary.get("version"), legacy_host=mode == "host-test" and "host_passed" not in summary,
                  reason=summary.get("reason"), stamp=summary.get("build_stamp"), artifacts=summary.get("artifacts"),
                  inputs=plan.get("inputs") or summary.get("ios_inputs"), selected=plan.get("selected", []), requested=requested,
                  capacity=summary.get("capacity"), device_times={k: round(t, 3) for k, t in device_times.items()},
                  followups=plan.get("followups", []), deferred=plan.get("deferred", []), seconds=summary.get("elapsed", round(sum(samples.values()), 3)),
                  samples=samples, phases=summary.get("phases", []), queue=summary.get("queue", []),
                  queue_seconds=round(sum(queued.values()), 3), disk_min_gib=disk, memory_min_percent=memory,
                  cases=units.get("cases", []), tasks=units.get("tasks", {}), gaps=units.get("gaps", []) + timing_gaps,
                  device=device, target=summary.get("target"), private=summary.get("private_inputs"),
                  frames=0, misses=0, fonts=[], groups=[], compiler_hits=summary.get("host_compiler_hits", []))
    for name in summary.get("host_passed", []):
        result["cases"].append(dict(id=name, status="passed"))
    for log in sorted(directory.glob("[0-9]*-*.log")):
        read_log(log, result)
    if mode in ("android-test", "test", "ui-test"):
        rows = result["groups"] if mode == "android-test" and result["groups"] else result["cases"]
        result["slowest"] = sorted(
            [dict(id=c["id"], seconds=c.get("seconds"), status=c["status"]) for c in rows
             if c.get("seconds") is not None or c["status"] == "timeout"],
            key=lambda c: (c["status"] == "timeout", c["seconds"] or 0), reverse=True)[:5]
        if any(c["status"] == "timeout" for c in rows):
            result["followups"].append("超时方法单独诊断。先跑同功能合成短测，保留原验收项。")
    if mode == "host-test" and result["outcome"] == "phase-failed":
        failure = re.match(r"([\w-]+) failed \(exit ", summary.get("reason") or "")
        if failure and not failure[1].endswith("-compile"):
            match = next((r for r in result["cases"] if r["id"] == failure[1]), None)
            if match:
                match["status"] = "failed"
            else:
                result["cases"].append(dict(id=failure[1], status="failed"))
    if mode in ("test", "ui-test") and tests and tests.get("totalTestCount", 0) > len(result["cases"]):
        result["gaps"].append("missing XCTest method records")
    if (mode in ("test", "ui-test", "host-test") or
            mode == "android-test" and (summary.get("android_scope") or android.get("scope")) != "startup"):
        if not result["cases"]:
            result["gaps"].append("no method/suite evidence")
    if mode == "android" and any(t in plan.get("selected", []) for t in UNIT.values()) and not units:
        result["gaps"].append("no Gradle unit evidence saved")
    result["unobserved"] = [s for s in result["requested"] if not any(includes(c["id"], s) for c in result["cases"])]
    result["counts"] = dict(Counter(c["status"] if c.get("source", "executed") == "executed" else "reused"
                                    for c in result["cases"]))
    result["category"] = classify(summary, result)
    result["evidence"] = "incomplete" if (result["gaps"] or result["unobserved"] or
            any(c["status"] != "passed" for c in result["cases"]) or result["outcome"] != "passed") else (
            "reused" if result["counts"].get("reused") else "observed" if result["cases"] else "build-only")
    return result


def coverage(reports, expected):
    """Never give credit for a skipped, cached, ambiguous or different candidate."""
    if not expected:
        raise ValueError("empty expected list")
    def identity(r):
        artifacts = r["artifacts"]
        return (r["mode"], r["stamp"] or r["inputs"], digest(artifacts) if artifacts else None,
                digest(r["device"]), r["target"], r["private"], r.get("fixture"))
    if any(r["mode"] in ("test", "ui-test", "android-test") and
           (not r["device"] or not r["artifacts"] or not r["stamp"]) for r in reports):
        raise ValueError("device evidence requires recorded device, build and artifact hashes")
    groups = {identity(r) for r in reports}
    if len(groups) != 1 or not next(iter(groups))[1]:
        raise ValueError("select one candidate, mode and device with known inputs")
    observed = {c["id"] for r in reports for c in r["cases"]}
    valid = {c["id"] for r in reports if r["outcome"] == "passed" and not r["gaps"] and not r["unobserved"]
             for c in r["cases"] if c["status"] == "passed" and c.get("source", "executed") == "executed"}
    conflicting = {c["id"] for r in reports for c in r["cases"] if c["status"] != "passed"}
    return dict(expected=sorted(expected), observed=sorted(observed), missing=sorted(expected - observed),
                unresolved=sorted(expected & observed - (valid - conflicting)),
                verified=sorted(expected & (valid - conflicting)))


def named_frame(path):
    # Only a literal light/dark label qualifies. Never infer an unstated theme.
    theme = re.search(r"(?:^|[-_])(dark|light)(?:[-_]|$)", path.stem.lower())
    if not theme or path.suffix.lower() != ".png":
        return None
    with path.open("rb") as f:
        header = f.read(24)
    if len(header) != 24 or not header.startswith(b"\x89PNG\r\n\x1a\n") or header[12:16] != b"IHDR":
        return None
    width, height = struct.unpack(">II", header[16:24])
    return dict(page=path.stem, state=path.stem, size=[width, height], theme=theme[1])


def compare(previous, current, old, new):
    def problems(r):
        return set(r["gaps"] + r["unobserved"] +
                   [c["id"] + " " + c["status"] for c in r["cases"] if c["status"] != "passed"])
    diff = dict(previous=old["run"], added_issues=sorted(problems(new) - problems(old)),
                no_longer_seen=sorted(problems(old) - problems(new)))
    diff["newly_observed"] = sorted({c["id"] for c in new["cases"]} - {c["id"] for c in old["cases"]})
    diff["not_observed_now"] = sorted({c["id"] for c in old["cases"]} - {c["id"] for c in new["cases"]})
    def shots(path):
        # Optional explicit dimensions/theme/state for exported attachments.
        # No guessing at a theme, no image decoding or upload.
        meta = load(path / "screenshots.json", {})
        files = {f.relative_to(path / "screenshots").as_posix(): f for f in (path / "screenshots").rglob("*")
                 if f.suffix.lower() in (".jpeg", ".png", ".jpg") and f.is_file() and not f.is_symlink()}
        for key, file in files.items():
            if key not in meta:
                frame = named_frame(file)
                if frame:
                    meta[key] = frame
        return files, meta
    a, ma = shots(previous)
    b, mb = shots(current)
    if not a and not b:
        diff["screenshots"] = "no exported images"
        return diff
    if (not new["device"] or any(old[k] != new[k] for k in ("mode", "device", "fonts", "private"))):
        diff["screenshots"] = "unknown or different environment"
        return diff
    changed, unpaired = [], []
    for key in sorted(a.keys() & b.keys()):
        entry = mb.get(key, {})
        if (not isinstance(entry, dict) or ma.get(key) != entry
                or not all(entry.get(k) for k in ("page", "state", "size", "theme"))):
            unpaired.append(key)
        elif file_sha(a[key]) != file_sha(b[key]):
            changed.append(key)
    diff["screenshots"] = dict(added=sorted(b.keys() - a.keys()), missing=sorted(a.keys() - b.keys()),
                               changed=changed, unpaired=unpaired)
    return diff


def markdown(r):
    lines = ["# " + r["run"] + " · " + r["mode"] + (" / " + r["profile"] if r["profile"] else ""),
             "", "**执行 %s　证据 %s**　%.1f 秒，排队 %.1f 秒" % (
                 r["outcome"], r["evidence"], r["seconds"], r["queue_seconds"]),
             "", "版本 " + (r.get("version") or "未记录") + "　构建或输入 " + (r["stamp"] or r["inputs"] or "未知"),
             "", "方法或套件 " + str(r["counts"]), ""]
    if r.get("error"):
        error = r["error"]
        lines += ["首条报错见 %s 第 %d 行" % (error["log"], error["line"]), "", "    " + error["message"], ""]
    if r["reason"]:
        lines += ["结束原因 " + r["reason"], ""]
    for key, title in (("requested", "要求运行"), ("selected", "选择"), ("deferred", "推迟"),
                       ("followups", "后续核对"), ("unobserved", "未见执行"), ("gaps", "证据缺口"), ("compiler_hits", "复用编译产物")):
        if r[key]:
            lines.extend([title + "　" + "、".join(r[key]), ""])
    for key in ("configuration_cache", "gradle"):
        if key in r:
            lines.extend([r[key], ""])
    if r["artifacts"]:
        lines.extend(["已核对的产物　" + "、".join(sorted(r["artifacts"])), ""])
    if r["device_times"]:
        lines.extend(["设备阶段明细（秒）　" + str(r["device_times"]), ""])
    if r.get("fixture"):
        lines += ["合成抽测材料　" + r["fixture"] + "。不计入真书或真照片验收。", ""]
    if r.get("slowest"):
        lines += ["## 超时与耗时最长的设备测试", "", "| 方法或测试组 | 结果 | 实测秒数 |", "|---|---|---:|"]
        for c in r["slowest"]:
            duration = "未记录" if c["seconds"] is None else "%.1f" % c["seconds"]
            lines.append("| %s | %s | %s |" % (c["id"], c["status"], duration))
        lines.append("")
    if r.get("device_events", {}).get("font-confirmed"):
        lines += ["实际字号已匹配，免去 %d 次重复设置及固定等待。" % r["device_events"]["font-confirmed"], ""]
    if r.get("simulator_reused"):
        lines += ["复用了尚在保留期内的同一台模拟器。", ""]
    if r["device"]:
        lines.extend(["设备　" + str(r["device"]), ""])
    if r["frames"] or r["misses"]:
        lines.extend(["截图探针报告 %d 帧，缺 %d 帧" % (r["frames"], r["misses"]), ""])
    lines += ["此轮只证明已记录的范围。设备、发布和人工读图按各自清单验收。", ""]
    for q in r["queue"]:
        lines.append("- %s　%.1f 秒　%s" % (q["phase"], q["seconds"], q["reason"]))
    for p in r["phases"]:
        lines.append("- %s　%.2f 秒" % (p["phase"], p["seconds"] or 0))
    if r["cases"]:
        lines += ["", "| 方法或套件 | 结果 | 来源 |", "|---|---|---|"]
        for c in r["cases"]:
            lines.append("| %s | %s | %s |" % (c["id"].replace("|", "\\|"), c["status"],
                                                 c.get("source") or c.get("log", "host")))
    return "\n".join(lines) + "\n"


def record(directory):
    result = analyze(directory)
    atomic_json(directory / "report.json", result)
    (directory / "report.md").write_text(markdown(result))
    return result


def cached(directory, out):
    sources = [directory / name for name in ("summary.json", "health.jsonl", "units.json",
                                            "test-summary.json", "android-device.json", "device-times.jsonl")]
    sources.extend(sorted(directory.glob("[0-9]*-*.log")))
    version = digest([file_sha(Path(__file__)), [(p.name, p.stat().st_mtime_ns, p.stat().st_size)
                                                 for p in sources if p.exists()]])
    path = out / "index" / (digest(str(directory)) + ".json")
    try:
        previous = load(path, {})
        if previous.get("version") == version:
            return previous["report"]
    except (TypeError, ValueError, OSError, KeyError):
        pass
    result = analyze(directory)
    atomic_json(path, dict(version=version, report=result))
    return result


def timing_rows(reports):
    """A local planning hint only. None of these records can satisfy coverage."""
    out = {}
    for r in reports:
        if r["mode"] in ("android-test", "test", "ui-test"):
            rows = r["groups"] if r["mode"] == "android-test" else r["cases"]
            out[r["run"]] = [dict(id=c["id"], status=c["status"], seconds=c.get("seconds"), fixture=r.get("fixture"))
                             for c in rows if c.get("seconds") is not None or c["status"] == "timeout"]
    return out


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("runs", nargs="*", type=Path)
    parser.add_argument("--out", type=Path)
    parser.add_argument("--since")
    parser.add_argument("--until")
    parser.add_argument("--index-device-times", action="store_true",
                        help="refresh local duration estimates from completed runs, no coverage credit")
    parser.add_argument("--expected", type=Path, help="one exact method/suite ID per line, for one candidate")
    parser.add_argument("--compare", type=Path, help="previous run to compare to a single selected run")
    args = parser.parse_args(argv)
    data = data_root(ROOT)
    out = args.out or data / "Reports"
    if not args.runs and not args.since:
        parser.error("supply run directories or --since YYYYMMDD")
    sources = args.runs or [p for root in (data, ROOT / ".build") for p in (root / "SafeValidationLogs").glob("20*")
                            if p.name >= args.since and (not args.until or p.name[:len(args.until)] <= args.until)
                            and (p / "summary.json").is_file()]
    paths = sorted({p.resolve() for p in sources}, key=lambda p: p.name)
    if not paths or args.compare and len(paths) != 1:
        parser.error("select completed runs, exactly one for --compare")
    if any(out.resolve() == p for p in paths):
        parser.error("output must not replace an original run")
    runs = [cached(p, out) for p in paths]
    stats = dict(runs=len(runs), outcomes=dict(Counter(r["outcome"] for r in runs)),
                 minutes=round(sum(r["seconds"] for r in runs) / 60, 2),
                 android_long_queue=[r["run"] for r in runs if r["mode"] == "android" and r["queue_seconds"] > 60],
                 disk_stops=[r["run"] for r in runs if "disk space" in (r["reason"] or "")],
                 missing_frames={r["run"]: r["misses"] for r in runs if r["misses"]})
    if args.index_device_times:
        index = data / "device-times-index.json"
        records = load(index, {})
        records.update(timing_rows(runs))
        atomic_json(index, {key: records[key] for key in sorted(records)[-800:]})
    content = dict(stats=stats, runs=runs)
    if args.expected:
        expected = {s.strip() for s in args.expected.read_text().splitlines() if s.strip() and not s.startswith("#")}
        try:
            content["coverage"] = coverage(runs, expected)
        except ValueError as exc:
            parser.error(str(exc))
    if args.compare:
        content["diff"] = compare(args.compare, paths[0], cached(args.compare.resolve(), out), runs[0])
    atomic_json(out / "report.json", content)
    lines = ["# Jerreader 回归汇总", "", "%d 轮，共 %.2f 分钟。旧日志按采样估计。" % (len(runs), stats["minutes"]),
             "", "执行结果 " + str(stats["outcomes"]), "",
             "Android 长排队 %d 轮，磁盘中止 %d 轮，缺图 %d 张。" % (len(stats["android_long_queue"]),
                len(stats["disk_stops"]), sum(stats["missing_frames"].values())), ""]
    for key in ("coverage", "diff"):
        if key in content:
            lines += ["## " + ("清单核对" if key == "coverage" else "相邻两轮变化"), "",
                      "~~~json", json.dumps(content[key], ensure_ascii=False, indent=2), "~~~", ""]
    for r in runs:
        if len(runs) == 1:
            lines.append(markdown(r))
        else:
            lines.append("- %s　%s　%s / %s　%.1f 分，排队 %.1f 分　%s" % (r["run"], r["mode"], r["category"],
                        r["evidence"], r["seconds"]/60, r["queue_seconds"]/60,
                        r.get("error", {}).get("message", "") or " ".join(r["gaps"]) or r["reason"] or ""))
    (out / "report.md").write_text("\n".join(lines) + "\n")
    print(json.dumps(stats, ensure_ascii=False))
    print(out / "report.md")
    if args.expected and (content["coverage"]["missing"] or content["coverage"]["unresolved"]):
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
