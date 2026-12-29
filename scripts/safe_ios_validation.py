#!/usr/bin/env python3
"""Monitored local validation, serial unless both paired commands explicitly opt in. No retries, Simulator GUI, or global shutdown."""
import contextlib
import ctypes

import datetime
import fcntl
import json
import os
import plistlib
from pathlib import Path
import re
import shlex
import shutil
import signal
import subprocess
import sys
import tempfile
import time

import validation_inputs as inputs
import validation_plan as plans

ROOT = Path(__file__).resolve().parent.parent
SIMULATOR_BUILDS = {"build-for-testing", "test", "ui-test"}
IOS_BUILDS = {"build", "analyze"} | SIMULATOR_BUILDS
MODES = {"doctor", "host-test", "android", "android-test"} | IOS_BUILDS
PAIRED_APPLE = {"build", "analyze", "test", "ui-test", "host-test"}
PAIRED_AVD = "JerreaderQA_API35_20261007"
PAIRED_IOS = {"Jerreader iPhone 15 Pro Max", "Jerreader iPad Pro 11 M1"}
# Only for the explicitly authorized Screenreader 251 verification. The
# ordinary pairing and unpaired Screenreader switches remain mutually exclusive.
QA_251 = "510EFF90-CD1C-4BA9-9522-01F43ADD0A8E"
QA_251_NAME = "Screenreader QA 251 New"
PAIR_251_TARGETS = {
    "4C5E40DF-1E49-4D1C-BD46-DF574558AD28": "Jerreader iPhone 15 Pro Max",
    "BA4C40FD-7232-4708-AA7A-631964BE030E": "Jerreader iPad Pro 11 M1",
}
POLL_SECONDS = 5
COOL_SECONDS = 30
COOL_TIMEOUT = 300
# Load average and thermal throttling are recorded but never queue, delay or
# stop a job (user decision, 2026-11-13). Evidence: both documented WindowServer
# watchdog crashes happened below CPU saturation (one on an idle machine), in the
# display driver, while runs at load 200+ completed. The load gate (50 abort,
# then the 150 queue threshold of 2026-10-05) and the thermal stop only made
# jobs fail. Serial locking, foreign-build detection, memory, disk and deadlines
# are unchanged. See docs/IOS_SAFE_TESTING.md.
# Simulator/emulator phases still prefer to start on a settled host: wait for
# load <= 2.5 per logical core (20 on this 8-thread host; raised from 1 at the
# user's request on 2026-11-12), but only up to COOL_TIMEOUT, then continue.
COOL_LOAD_PER_CPU = 2.5
QUEUE_TIMEOUT = 3600
# Compile jobs inside the one running build (user decision, 2026-12-06). Until
# then every build was pinned to one job, a limit that came from the load theory
# of the watchdog crashes, which the 2026-11-13 analysis above ruled out: the
# serial compile left this 4-core host at load 4-8 while each simulator boot took
# it to 100-450 without incident. Builds themselves stay strictly one at a time.
# JERREADER_BUILD_JOBS=1 restores the former fully serial compile.
DEFAULT_BUILD_JOBS = "4"
# A finished test run leaves its simulator booted this long for the next test
# run on the same device (user decision, 2026-12-06): the 2026-12-05 logs show
# every follow-up test run starting within four minutes of the last, and each
# one spent about four minutes booting the device and waiting out the boot
# surge. Any other run, or the expiry, shuts the device down.
# JERREADER_SIMULATOR_KEEP_SECONDS=0 restores shutdown after every run.
SIMULATOR_KEEP_SECONDS = 300
# A lease this far past its expiry no longer proves the device is ours.
SIMULATOR_KEEP_GRACE = 120
UDID_PATTERN = re.compile(r"[0-9A-Fa-f]{8}(?:-[0-9A-Fa-f]{4}){3}-[0-9A-Fa-f]{12}")
_DAEMON_LOG_STATES = {}
# The process table is read with each executable's own name (ucomm), not its
# path (comm): macOS ps cuts every column but the last to its width, which
# left comm at the first 16 characters of the path (for an emulator or an
# Xcode installed under a long folder, only the start of that folder), so no
# name check below matched and a run
# started beside another session's emulator (2026-11-26). ucomm is cut to 16
# characters as well ("qemu-system-x86_"); every name checked here fits or
# is a prefix.
PROCESS_COLUMNS = "pid=,ppid=,pgid=,ucomm=,args="
# xcrun and the Xcode tools ask xcodebuild where a tool is or which SDKs
# exist; such a query builds nothing and ends in a moment.
XCODEBUILD_QUERY = re.compile(r"\s-(find|version|showsdks|checkFirstLaunchStatus|license)(\s|$)")


class SafetyError(RuntimeError):
    pass


class MonitorUnavailable(SafetyError):
    pass


class PhaseFailure(SafetyError):
    pass


class QueueTimeout(SafetyError):
    pass


def say(message):
    print("safe_xcodebuild: " + message, flush=True)


# The per-run ID lives in the log directory. A package stamp identifies
# its inputs, toolchain and configuration. No timestamp in compiler inputs.
ANDROID_STAMP_SOURCES = inputs.ANDROID
ANDROID_STAMP_FILE = "androidApp/build/outputs/build-stamp.txt"
IOS_STAMP_SOURCES = inputs.IOS
IOS_PRODUCTS = "SafeDerivedData/Build/Products"
IOS_RUNNER_BUNDLE_ID = "com.raydon.JerreaderUITests.xctrunner"
TEST_STAMP_LINE = re.compile(r"JERREADER_TEST_STAMP=(\S+) APP=(\S+)")


def bundle_stamp(info_plist):
    try:
        with open(info_plist, "rb") as handle:
            return plistlib.load(handle).get("JerreaderBuildStamp")
    except (OSError, ValueError, plistlib.InvalidFileException):
        return None


def source_digest(paths, root=None):
    return inputs.digest(inputs.snapshot(Path(root or ROOT), paths))


def source_build_stamp(paths, root=None, *, lane="local", config="Debug", tools=None):
    return inputs.build_id(inputs.snapshot(Path(root or ROOT), paths), lane, config, tools or {})


class Superseded(SafetyError):
    pass


@contextlib.contextmanager
def finish_cleanup():
    """A second Ctrl-C must not abandon child/device cleanup halfway through."""
    previous = {sig: signal.signal(sig, signal.SIG_IGN)
                for sig in (signal.SIGINT, signal.SIGTERM, signal.SIGHUP)}
    try:
        yield
    finally:
        for sig, handler in previous.items():
            signal.signal(sig, handler)


def verify_test_report(report):
    try:
        counts = [report[key] for key in ("totalTestCount", "passedTests", "failedTests", "skippedTests")]
        if any(type(n) is not int or n < 0 for n in counts):
            raise ValueError()
        total, passed, failed, skipped = counts
        if total < 1 or passed < 1 or failed != 0 or passed + skipped != total:
            raise ValueError()
    except (KeyError, TypeError, ValueError) as error:
        raise PhaseFailure("xcresult does not show any passing tests with zero failures; inspect the result bundle") from error


# Telemetry commands (ps, sysctl, pmset, ...) may take this long before the
# monitor counts as unavailable and the run fails closed. Raised from 8 to 30 s
# at the user's request on 2026-11-13: during simulator boot at load ~250, `ps`
# took longer than 8 s and stopped XCTest before any test ran. Thresholds and
# fail-closed behaviour are unchanged.
MONITOR_COMMAND_TIMEOUT = 30


def read(command, env=None):
    try:
        return subprocess.check_output(command, text=True, stderr=subprocess.PIPE,
                                       timeout=MONITOR_COMMAND_TIMEOUT, env=env).strip()
    except (OSError, subprocess.SubprocessError) as error:
        detail = ""
        if command and command[0] == "/bin/ps":
            if isinstance(error, subprocess.CalledProcessError):
                detail = f" (exit={error.returncode})"
            elif isinstance(error, subprocess.TimeoutExpired):
                detail = f" (timeout={error.timeout}s, no exit code)"
            elif isinstance(error, OSError):
                detail = f" (errno={error.errno}, no exit code)"
        raise MonitorUnavailable("health/configuration command failed: " + shlex.join(command) + detail) from error


def parse_health(cpus, loads, memory, pressure, thermal, free_bytes, *, vm_thermal=None):
    """Fail closed: absent/malformed telemetry must never silently allow a build."""
    try:
        free = re.search(r"System-wide memory free percentage:\s*(\d+)%", memory)
        values = [float(v) for v in loads.strip("{} ").split()]
        if free is None or len(values) != 3:
            raise ValueError()
        sample = dict(cpus=int(cpus), load=values[0], memory_free=int(free[1]),
                      pressure=int(pressure), disk_gib=free_bytes / (1024 ** 3))
        if (sample["cpus"] < 1 or not 0 <= sample["memory_free"] <= 100
                or sample["pressure"] not in (1, 2, 4)
                or any(not 0 <= v < 100000 for v in values)):
            raise ValueError()
        speed = re.search(r"CPU_Speed_Limit\s*=\s*(\d+)", thermal)
        scheduler = re.search(r"CPU_Scheduler_Limit\s*=\s*(\d+)", thermal)
        warning = re.search(r"(?:Thermal|Performance)\w*\s*=\s*([1-9]\d*)", thermal, re.I)
        if speed is None or scheduler is None:
            if type(vm_thermal) is not int or not 0 <= vm_thermal <= 3:
                raise ValueError()
            # A VM may expose thermalState but no hardware speed limits.
            # Do not invent a clock rate or a claim about physical throttling.
            sample.update(throttled=None, thermal_state=vm_thermal, thermal_source="NSProcessInfo")
            return sample
        sample["throttled"] = int(speed[1]) < 100 or int(scheduler[1]) < 100 or bool(warning)
        return sample
    except (TypeError, ValueError) as error:
        raise MonitorUnavailable("missing or malformed system telemetry; nothing will be launched") from error


def hosted_mac(env):
    return (env.get("GITHUB_ACTIONS") == "true" and env.get("PILOT_RUNNER") == "github-hosted"
            and env.get("GITHUB_EVENT_NAME") == "workflow_dispatch" and env.get("RUNNER_OS") == "macOS"
            and env.get("GITHUB_REPOSITORY") == "WZR0821/Jerreader-CI"
            and env.get("GITHUB_WORKSPACE") == str(ROOT) and Path.home().name == "runner"
            and ROOT == Path.home() / "work/Jerreader-CI/Jerreader-CI")


def process_thermal_state():
    """Read Foundation directly, without spawning a compiler or installing a Python bridge."""
    try:
        foundation = ctypes.CDLL("/System/Library/Frameworks/Foundation.framework/Foundation")
        objc = ctypes.CDLL("/usr/lib/libobjc.A.dylib")
        pointer = ctypes.c_void_p
        lookup = ctypes.CFUNCTYPE(pointer, ctypes.c_char_p)
        get_class = lookup(("objc_getClass", objc))
        selector = lookup(("sel_registerName", objc))
        send = ctypes.CFUNCTYPE(pointer, pointer, pointer)(("objc_msgSend", objc))
        integer = ctypes.CFUNCTYPE(ctypes.c_long, pointer, pointer)(("objc_msgSend", objc))
        push = ctypes.CFUNCTYPE(pointer)(("objc_autoreleasePoolPush", objc))
        pop = ctypes.CFUNCTYPE(None, pointer)(("objc_autoreleasePoolPop", objc))
        pool = push()
        try:
            info = send(get_class(b"NSProcessInfo"), selector(b"processInfo"))
            if not foundation or not info:
                raise ValueError()
            value = integer(info, selector(b"thermalState"))
            if not 0 <= value <= 3:
                raise ValueError()
            return value
        finally:
            pop(pool)
    except (OSError, AttributeError, TypeError, ValueError) as error:
        raise MonitorUnavailable("could not read macOS thermal state") from error


def health():
    thermal = read(["/usr/bin/pmset", "-g", "therm"])
    vm_thermal = None
    if hosted_mac(os.environ) and not all(re.search(key + r"\s*=\s*\d+", thermal)
                                          for key in ("CPU_Speed_Limit", "CPU_Scheduler_Limit")):
        vm_thermal = process_thermal_state()
    return parse_health(
        read(["/usr/sbin/sysctl", "-n", "hw.logicalcpu"]),
        read(["/usr/sbin/sysctl", "-n", "vm.loadavg"]),
        read(["/usr/bin/memory_pressure", "-Q"]),
        read(["/usr/sbin/sysctl", "-n", "kern.memorystatus_vm_pressure_level"]),
        thermal, shutil.disk_usage(ROOT).free, vm_thermal=vm_thermal)


def unsafe(sample, starting=False):
    # Only memory and disk stop or queue work. sample["load"] and
    # sample["throttled"] stay in health.jsonl for diagnosis.
    if sample["pressure"] != 1 or sample["memory_free"] < (20 if starting else 15):
        return "memory pressure/free memory is unsafe"
    if sample["disk_gib"] < 12:
        return "less than 12 GiB of disk space remains"
    return None


def cool(sample, allow_high_load=False):
    return not unsafe(sample, starting=True) and (allow_high_load or sample["load"] <= sample["cpus"] * COOL_LOAD_PER_CPU)


def gradle_log_state(text):
    # Only trust explicit registry state, not CPU usage or a generic sleep log.
    states = re.findall(r"\[org\.gradle\.launcher\.daemon\.server\.DaemonRegistryUpdater\] "
                        r"Marking the daemon as (idle|busy), address:", text)
    return states[-1] if states else None


def gradle_log_idle(text):
    return gradle_log_state(text) == "idle"


def gradle_daemon_idle(pid):
    if not str(pid).isdigit():
        return False
    # Unknown/custom daemon homes remain queued. Never guess that they are idle.
    homes = {Path.home() / ".gradle"}
    if os.environ.get("GRADLE_USER_HOME"):
        homes.add(Path(os.environ["GRADLE_USER_HOME"]))
    try:
        logs = sorted({p.resolve() for home in homes for p in (home / "daemon").glob("*/daemon-%s.out.log" % pid)})
        if len(logs) != 1:
            return False
        stat = logs[0].stat()
        identity = (stat.st_dev, stat.st_ino)
        previous = _DAEMON_LOG_STATES.get(logs[0])
        if previous and previous[:2] == (identity, stat.st_size) and previous[2] == stat.st_mtime_ns:
            return previous[3] == "idle"
        with logs[0].open("rb") as stream:
            if previous and previous[0] == identity and 0 < stat.st_size - previous[1] <= 65536:
                stream.seek(max(0, previous[1] - 512))
                state = gradle_log_state(stream.read(66048).decode("utf-8", errors="replace")) or previous[3]
            else:
                # Idle daemons can append housekeeping messages for hours. Find
                # the last explicit transition with a bounded backwards scan,
                # then inspect only appended bytes on subsequent polls.
                end = stat.st_size
                floor = max(0, end - 4 * 1024 * 1024)
                state = None
                while end > floor and state is None:
                    start = max(floor, end - 65536)
                    stream.seek(start)
                    state = gradle_log_state(stream.read(end - start + 512).decode("utf-8", errors="replace"))
                    end = start
        _DAEMON_LOG_STATES[logs[0]] = (identity, stat.st_size, stat.st_mtime_ns, state)
        return state == "idle"
    except OSError:
        return False


# No "test" as a substring of "build-for-testing": that action does not run a guest.
# An explicit test action always wins, including multiple actions in one command.
DEVICE_TEST_ACTION = re.compile(r"(?:^|\s)(?:test|test-without-building)(?=\s|$)")
OTHER_XCODE_ACTION = re.compile(
    r"(?:^|\s)(?:archive|analyze|clean|install|installhdrs|installsrc|docbuild|"
    r"-exportArchive|-exportNotarizedApp|-resolvePackageDependencies|-runFirstLaunch)(?=\s|$)")
COMPILE_ACTION = re.compile(r"(?:^|\s)(?:build|build-for-testing)(?=\s|$)")


def external_compile_only(name, args):
    if name not in ("swiftc", "swift-frontend", "xcodebuild"):
        return False
    # A second Jerreader command still conflicts, even if it did not take our lock.
    if (str(ROOT) + "/" in args or re.search(
            r"(?:^|[/\s])Jerreader(?:\.xcodeproj|\.xcworkspace|Tests|UITests)?(?:[/\s]|$)", args)):
        return False
    if name in ("swiftc", "swift-frontend"):
        return not re.search(r"(?:^|\s)-(?:interpret|repl)(?:\s|$)", args)
    return (bool(COMPILE_ACTION.search(args))
            and not DEVICE_TEST_ACTION.search(args) and not OTHER_XCODE_ACTION.search(args))


# Match build inputs, not arbitrary log or result paths that mention a project.
SCREENREADER_NAME = r"(?:ScreenTranslate|Screenreader)"
SCREENREADER_DERIVED = re.compile(
    r"/(?:读屏翻译/sim|ScreenreaderBuilds|DerivedData/" + SCREENREADER_NAME + r"-[a-z0-9]+)(?:/|$)")


def local_screenreader_roots(config=Path.home() / ".config/jerreader/screenreader-roots"):
    """Machine-specific build folders, one absolute path per line, never kept in the repository."""
    try:
        lines = config.read_text(encoding="utf-8").splitlines()
    except (OSError, UnicodeError):
        return ()
    paths = [Path(line.strip()) for line in lines if line.strip()]
    # A broad folder such as / or a whole disk would hide unrelated builds.
    return tuple(p for p in paths if p.is_absolute() and ".." not in p.parts and len(p.parts) >= 5)


SCREENREADER_ROOTS = (*local_screenreader_roots(), Path.home() / "Documents/ChatGPT/识屏翻译")
SCREENREADER_MODULE = re.compile(
    SCREENREADER_NAME + r"(?:UI)?(?:Tests)?|ScreenTranslateCore(?:Tests|Package(?:Discovered)?Tests)?|"
    r"TranslateProvider|TranslateShare")


def screenreader_build_path(value):
    path = Path(value)
    return (path.is_absolute() and ".." not in path.parts and
            (any(root in path.parents for root in SCREENREADER_ROOTS) or bool(SCREENREADER_DERIVED.search(value))))


def screenreader_swift(args, frontend=False):
    # SwiftPM passes sources directly to the frontend, through a file list
    # to swiftc, and sometimes only identifies the final link by its output.
    # Search paths, diagnostics, index stores and logs are not build identity.
    words = args.split()
    sources, outputs, modules = [], [], []
    for previous, value in zip(words, words[1:]):
        if previous == "-module-name":
            modules.append(value)
        elif previous in ("-o", "-emit-module-path", "-output-file-map", "-supplementary-output-file-map"):
            outputs.append(value)
        elif previous in ("-primary-file", "-filelist", "-primary-filelist"):
            sources.append(value)
        elif value.startswith("@/"):
            sources.append(value[1:])
        elif value.endswith(".swift") and previous not in (
                "-I", "-F", "-L", "-index-store-path", "-module-cache-path", "-serialize-diagnostics-path"):
            sources.append(value)
    # Explicit modules can be system modules (e.g. simd or Foundation). Only
    # the frontend's actual output, never a search/cache flag, proves ownership.
    explicit = [flag for flag in ("-emit-pcm", "-compile-module-from-interface") if flag in words]
    if explicit:
        return (frontend and len(explicit) == 1 and "-frontend" in words and "-c" not in words
                and not sources and words.count("-o") == 1 and words[-1] != "-o"
                and len(modules) == 1 and bool(outputs) and all(map(screenreader_build_path, outputs)))
    if any(not SCREENREADER_MODULE.fullmatch(module) for module in modules):
        return False
    if sources:
        if all(map(screenreader_build_path, sources)):
            return True
        # Xcode may compile an independent copy. Require the exact target
        # directory in every copied source as well as a dedicated output root.
        if len(modules) != 1 or not outputs or not all(map(screenreader_build_path, outputs)):
            return False
        # The sharing/provider extensions compile the app's shared sources.
        # Require Xcode's matching extension output within ScreenTranslate.build.
        module = modules[0]
        shared_app = module in ("TranslateShare", "TranslateProvider", "ScreenTranslateTests",
                                "ScreenTranslateUITests") and all(
            re.search(r"/ScreenTranslate\.build/[^/]+/" + re.escape(module) + r"\.build/", out)
            for out in outputs)
        test_directories = {"ScreenTranslateTests": ("ScreenTranslateCoreTests", "iOSTests"),
                            "ScreenTranslateUITests": ("UITests",)}.get(module, ())
        copy_root = None
        for source in sources:
            if screenreader_build_path(source):
                continue
            path = Path(source)
            if not path.is_absolute() or ".." in path.parts or not source.endswith(".swift"):
                return False
            directories = [d for d in path.parents if d.name == module or (shared_app and d.name == "ScreenTranslate")]
            if directories:
                source_root = directories[-1].parent
            elif shared_app and path.parent.name in test_directories and path.parent.parent.name == "Tests":
                source_root = path.parent.parent.parent
            else:
                return False
            if copy_root is not None and source_root != copy_root:
                return False
            copy_root = source_root
        return True
    # Preserve the original module-only match. Core, package and extension
    # names on their own never authorize a new exception.
    return (any(screenreader_build_path(path) for path in outputs) or
            any(re.fullmatch(SCREENREADER_NAME + r"(?:UI)?(?:Tests)?", name) for name in modules))


def screenreader_worker(name, args):
    """Identify the one external project allowed by the device-only opt-in."""
    if name not in ("xcodebuild", "swiftc", "swift-frontend"):
        return False
    if str(ROOT) + "/" in args or re.search(r"(?:^|[/\s])Jerreader(?:[./\s]|Tests|UITests|$)", args):
        return False
    if name != "xcodebuild":
        return external_compile_only(name, args) and screenreader_swift(args, frontend=name == "swift-frontend")
    if OTHER_XCODE_ACTION.search(args) or not (DEVICE_TEST_ACTION.search(args) or COMPILE_ACTION.search(args)):
        return False
    # An explicit unrelated project takes precedence over paths in the same invocation.
    if any(not SCREENREADER_MODULE.fullmatch(scheme) for scheme in re.findall(r"(?:^|\s)-scheme\s+(\S+)", args)):
        return False
    sources = re.findall(r"(?:^|\s)-(?:project|workspace|xctestrun)\s+(\S+)", args)
    if sources:
        return all(re.fullmatch(SCREENREADER_NAME + r"(?:\.xc(?:odeproj|workspace)|(?:_[^/]*)?\.xctestrun)",
                                Path(value).name) or
                   (value.endswith(".xctestrun") and screenreader_build_path(value)) for value in sources)
    return any(screenreader_build_path(path)
               for path in re.findall(r"(?:^|\s)-derivedDataPath\s+(\S+)", args))


def qa251_destination(args):
    # One explicit target. Never infer the test destination from the output,
    # xctestrun name, or the absence of another booted simulator.
    return (len(re.findall(r"(?:^|\s)-destination(?=\s|=|$)", args)) == 1
            and bool(re.search(r"(?:^|\s)-destination\s+(?:platform=iOS Simulator,)?id=" +
                               QA_251 + r"(?=\s|$)", args, re.I)))


def foreign_work(processes, owned_group=None, owned_cache=None, idle_daemon=None,
                 allow_external_compile=False, allow_screenreader=False, paired_screenreader=False):
    idle_daemon = idle_daemon or (lambda pid: False)
    reader_build = reader_test = False
    for line in processes.splitlines():
        fields = line.strip().split(None, 3)
        if len(fields) < 4:
            continue
        pid, group, executable, args = fields
        if owned_group is not None and group == str(owned_group):
            continue
        name = Path(executable).name
        # XCBuildService may launch compiler workers outside xcodebuild's process
        # group. Their exact fixed cache path identifies this serialized build.
        if (owned_cache and name in ("swiftc", "swift-frontend") and owned_cache in args):
            continue
        if name == "xcodebuild" and XCODEBUILD_QUERY.search(args) and not DEVICE_TEST_ACTION.search(args):
            continue
        if (allow_screenreader or paired_screenreader) and screenreader_worker(name, args):
            if paired_screenreader and name == "xcodebuild":
                # An existing xctestrun can be running on 251 while another
                # copy is compiled. Plain 'test' occupies both slots.
                if DEVICE_TEST_ACTION.search(args):
                    if reader_test or not qa251_destination(args):
                        return "unapproved or additional Screenreader test (pid " + pid + ")"
                    reader_test = True
                if COMPILE_ACTION.search(args) or re.search(r"(?:^|\s)test(?=\s|$)", args):
                    if reader_build:
                        return "another compiler/build is running (pid " + pid + ")"
                    reader_build = True
            continue
        if allow_external_compile and external_compile_only(name, args):
            continue
        if name in ("xcodebuild", "swiftc", "swift-frontend"):
            project = re.search(r"/([A-Za-z0-9_-]+)\.(?:xcodeproj|xcworkspace)\b", args)
            suffix = " " + project[1] if project else ""
            return "another compiler/build is running (pid " + pid + ")" + suffix
        if "org.gradle.launcher.daemon.bootstrap.GradleDaemon" in args:
            if idle_daemon(pid):
                continue
            return "a busy or unverified Gradle daemon is present (pid " + pid + ")"
        # Persistent Kotlin/Gradle worker servers are not themselves evidence of
        # an active build. Their requesting Gradle client/daemon is checked here.
        if re.search(r"GradleWrapperMain|org\.gradle\.launcher\.", args):
            return "another Gradle/compiler task is present (pid " + pid + ")"
        if name.startswith("qemu-system") or name == "emulator":
            return "an Android emulator is running (pid " + pid + ")"
    return None


def external_processes(processes, owned_group=None, owned_groups=None):
    """Exclude only this command's process group and its live descendants.

    A --no-daemon Gradle invocation can spawn a single-use JVM in another group.
    Its parent chain identifies ownership without matching project names.
    """
    rows = [line.strip().split(None, 4) for line in processes.splitlines()]
    rows = [row for row in rows if len(row) == 5]
    owned = {row[0] for row in rows if owned_group is not None and row[2] == str(owned_group)}
    while True:
        descendants = {row[0] for row in rows if row[1] in owned}
        if descendants <= owned:
            break
        owned |= descendants
    if owned_groups is not None:
        owned_groups.update(int(row[2]) for row in rows if row[0] in owned and row[0] == row[2])
    return "\n".join(" ".join([row[0], *row[2:]]) for row in rows if row[0] not in owned)


def without_peer(processes, peer):
    """Filter for conflict detection only. Never add a peer to the cleanup groups."""
    if not peer:
        return processes
    rows = [line.split(None, 4) for line in processes.splitlines()]
    children = {str(peer["pid"])}
    while True:
        more = {row[0] for row in rows if len(row) == 5 and row[1] in children}
        if more <= children:
            break
        children.update(more)

    # During shutdown this emulator starts its own 20-second exit
    # watchdog. It has no -avd/-port arguments. Require the actual live
    # QA parent, the same process group and SDK, and the exact target PID.
    guests = set()
    exit_watchdogs = set()
    if peer["mode"] == "android-test":
        for row in rows:
            if len(row) != 5:
                continue
            pid, _, group, name, args = row
            if not (pid in children and (name.startswith("qemu-system") or name == "emulator")
                    and re.search(r"(?:^|\s)-port 5580(?:\s|$)", args)
                    and re.search(r"(?:^|\s)-avd " + PAIRED_AVD + r"(?:\s|$)", args)):
                continue
            guests.add(pid)
            if name.startswith("qemu-system"):
                sdk = re.match(r"^(/.+/emulator)/qemu/darwin-x86_64/qemu-system-x86_64-headless ", args)
                if sdk:
                    exit_watchdogs.add((pid, group, f"{sdk[1]}/emulator -kill {pid} -sleep 20"))

    def allowed(row):
        if len(row) != 5:
            return False
        pid, parent, group, name, args = row
        if peer["mode"] == "android-test":
            return pid in guests or (name == "emulator" and (parent, group, args) in exit_watchdogs)
        if name not in ("xcodebuild", "swiftc", "swift-frontend"):
            return False
        # XCBuildService may detach Swift workers. Require the exact registered cache.
        return pid in children or (name != "xcodebuild" and peer["cache"] + "/" in args)
    return "\n".join(" ".join(row) for row in rows if not allowed(row))


# A separately approved, mutually exclusive successor to the Screenreader lane.
MOJI_PHONE = "257CA420-1205-4C44-AAA2-32AC82711D53"


def moji_phone_test(args):
    """Match the test input and its single destination, never a log path."""
    if (not DEVICE_TEST_ACTION.search(args) or OTHER_XCODE_ACTION.search(args)
            or "Jerreader" in args or str(ROOT) + "/" in args):
        return False
    if len(re.findall(r"(?:^|\s)-destination(?=\s|=|$)", args)) != 1:
        return False
    if not re.search(r"(?:^|\s)-destination\s+(?:platform=iOS Simulator,)?id=" + MOJI_PHONE + r"(?=\s|$)", args, re.I):
        return False
    sources = re.findall(r"(?:^|\s)-(?:project|workspace|xctestrun)\s+(\S+)", args)
    return bool(sources) and all(re.fullmatch(
        r"Moji(?:\.xc(?:odeproj|workspace)|(?:_[^/]*)?\.xctestrun)", Path(source).name
    ) for source in sources)


class MojiActivity:
    """Match only the approved external guest. Never give it to cleanup."""
    android = False

    def filter(self, processes):
        self.android = False
        rows = [row.split(None, 4) for row in processes.splitlines()]
        guests = []
        tests = []
        for row in rows:
            if len(row) != 5:
                continue
            pid, parent, group, name, args = row
            if name == "xcodebuild" and moji_phone_test(args):
                tests.append(pid)
            if not (name.startswith("qemu-system") or name == "emulator"):
                continue
            # Both flags must be unique. An alias or an alternate port must
            # not turn an unrelated guest into an exception.
            parts = args.split()
            if (parts.count("-avd") == parts.count("-port") == 1
                    and re.search(r"(?:^|\s)-avd Moji_API36(?=\s|$)", args)
                    and re.search(r"(?:^|\s)-port 5590(?=\s|$)", args)
                    and not any(x.startswith(("@", "-ports", "-port=", "-avd=")) for x in parts)):
                guests.append(row)
        if len(tests) + len(guests) != 1:
            return processes
        if guests:
            self.android = True
            pid, _, group, name, args = guests[0]
            # The SDK can create a short-lived shutdown helper. Require
            # the live parent, same group, exact SDK executable and PID.
            sdk = re.match(r"^(/.+/emulator)/qemu/darwin-x86_64/qemu-system-x86_64(?:-headless)? ", args)
            if sdk and name.startswith("qemu-system"):
                watchdog = [pid, group, "emulator", f"{sdk[1]}/emulator -kill {pid} -sleep 20"]
                rows = [r for r in rows if r[1:] != watchdog]
        else:
            pid = tests[0]
        return "\n".join(" ".join(r) for r in rows if r and r[0] != pid)


def screenreader_package_child(worker, driver, package):
    """Resolve SwiftPM's independent copy using the live test → driver → frontend chain."""
    if (not driver or not package or driver[3] != "swift-driver" or
            package[3] not in ("swift-package", "swift-test")):
        return False
    if any(str(ROOT) + "/" in cmd or "Jerreader" in cmd for cmd in (worker, driver[4], package[4])):
        return False
    test, build = package[4].split(), driver[4].split()

    def values(words, key):
        return [val for flag, val in zip(words, words[1:]) if flag == key]

    scratch = values(test, "--scratch-path")
    modules = values(build, "-module-name")
    maps = values(build, "-output-file-map")
    if (Path(test[0]).name != "swift-test" or len(scratch) != 1 or
            Path(build[0]).name != "swift-driver" or "--driver-mode=swiftc" not in build or
            values(build, "-package-name") != ["official"] or len(maps) != 1 or len(modules) != 1 or
            not re.fullmatch(r"ScreenTranslateCore(?:Tests|Package(?:Discovered)?Tests)?", modules[0])):
        return False
    module = modules[0]
    root = Path(scratch[0])
    obj = Path(maps[0]).parent
    output = obj.parent
    if (not root.is_absolute() or ".." in root.parts or root.name != "core" or
            output.parent.parent != root or output.name not in ("debug", "release") or
            output.parent.name not in ("x86_64-apple-macosx", "arm64-apple-macosx") or
            obj.name != module + ".build" or Path(maps[0]).name != "output-file-map.json" or
            [s for s in build if s.startswith("@")] != ["@" + str(obj / "sources")] or
            values(build, "-emit-module-path") != [str(output / "Modules" / (module + ".swiftmodule"))]):
        return False
    if worker in ("<defunct>", "(swift-frontend)"):
        return True
    words = worker.split()
    if (not external_compile_only("swift-frontend", worker) or "-frontend" not in words or
            values(words, "-module-name") != modules or values(words, "-package-name") != ["official"] or
            any(w.startswith("@") or w in ("-filelist", "-primary-filelist") for w in words)):
        return False
    sources = [Path(s) for s in words if s.endswith(".swift")] + [Path(s) for s in values(words, "-primary-file")]
    project = root.parent / "official"
    source_root = {"ScreenTranslateCore": project / "ScreenTranslate/Core",
                   "ScreenTranslateCoreTests": project / "Tests/ScreenTranslateCoreTests"}.get(
                       module, output / (module + ".derived"))
    artifacts = [Path(s) for key in ("-o", "-emit-module-path") for s in values(words, key)]
    return bool(sources and artifacts and
                all(".." not in s.parts and source_root in s.parents for s in sources) and
                all(".." not in s.parts and (s.parent == obj or
                    s == output / "Modules" / (module + ".swiftmodule")) for s in artifacts))


def screenreader_children(processes):
    """Only filter confirmed reader workers from conflict checks. Never claim their groups."""
    if "swift-frontend" not in processes:
        return processes
    rows = [line.split(None, 4) for line in processes.splitlines()]
    parents = {row[0]: row for row in rows if len(row) == 5}

    def recognized(row):
        if len(row) != 5 or Path(row[3]).name != "swift-frontend":
            return False
        parent = parents.get(row[1])
        if parent and screenreader_package_child(row[4], parent, parents.get(parent[1])):
            return True
        if row[4] not in ("(swift-frontend)", "<defunct>"):
            return False
        if parent and Path(parent[3]).name in ("SWBBuildService", "XCBBuildService"):
            parent = parents.get(parent[1])
        return bool(parent and screenreader_worker(Path(parent[3]).name, parent[4]))

    return "\n".join(line for line, row in zip(processes.splitlines(), rows) if not recognized(row))


def foreign_reason(owned_group=None, owned_cache=None, owned_groups=None, peer=None,
                   allow_external_compile=False, allow_screenreader=False, moji=None, paired_screenreader=False):
    processes = read(["/bin/ps", "-axo", PROCESS_COLUMNS])
    if allow_screenreader or paired_screenreader:
        processes = screenreader_children(processes)
    if moji is not None:
        processes = moji.filter(processes)
    return foreign_work(external_processes(without_peer(processes, peer), owned_group, owned_groups),
                        owned_group, owned_cache,
                        idle_daemon=gradle_daemon_idle, allow_external_compile=allow_external_compile,
                        allow_screenreader=allow_screenreader, paired_screenreader=paired_screenreader)


def check_foreign(owned_group=None, owned_cache=None, peer=None,
                  allow_external_compile=False, allow_screenreader=False, moji=None, paired_screenreader=False):
    owned_groups = set()
    reason = foreign_reason(owned_group, owned_cache, owned_groups, peer, allow_external_compile,
                            allow_screenreader, moji, paired_screenreader)
    if reason:
        raise SafetyError(reason)
    return owned_groups


def child_process_ids(parent):
    # libproc returns a PID count (not a byte count). Query only the command's
    # children: even numeric `ps -a` can stall on unrelated macOS processes.
    library = ctypes.CDLL("/usr/lib/libproc.dylib", use_errno=True)
    query = library.proc_listchildpids
    query.argtypes = [ctypes.c_int, ctypes.c_void_p, ctypes.c_int]
    query.restype = ctypes.c_int
    buffer = (ctypes.c_int * 4096)()
    count = query(parent, buffer, ctypes.sizeof(buffer))
    if count < 0 or count >= len(buffer):
        raise MonitorUnavailable("cannot read command descendants")
    return list(buffer[:count])


def owned_process_groups(group):
    """Follow only this command's parent chain; never inspect foreign groups."""
    pending, seen, groups = [group], set(), set()
    while pending:
        pid = pending.pop()
        if pid in seen:
            continue
        seen.add(pid)
        try:
            if os.getpgid(pid) == pid:
                groups.add(pid)
            pending.extend(child_process_ids(pid))
        except ProcessLookupError:
            pass  # A child exited between ownership samples.
    return groups


def quick_check(opts):
    return (opts["mode"] == "android" and opts["profile"] in ("fast", "compile") or
            opts["mode"] == "host-test" and bool(opts["suites"] or opts["changed"]))


@contextlib.contextmanager
def queue_ticket(lock, quick):
    """A unique, ephemeral waiter. An interrupted process loses its flock even after SIGKILL."""
    prefix = lock.name + ".wait-"
    # Boost short jobs by at most two minutes. A stream of quick checks cannot starve an older build.
    # macOS Python 3.9 monotonic clocks have a process-local epoch. Use wall time
    # only to compare arrivals across processes. Queue deadlines remain monotonic.
    rank = time.time_ns() - (120_000_000_000 if quick else 0)
    fd, path = tempfile.mkstemp(prefix=prefix + "%020d-" % rank, dir=lock.parent)
    ticket = Path(path)
    try:
        fcntl.flock(fd, fcntl.LOCK_EX)
        yield ticket
    finally:
        try:
            ticket.unlink(missing_ok=True)
        finally:
            os.close(fd)


def waiter_precedes(lock, ticket):
    if ticket is None:
        return False
    for path in lock.parent.glob(lock.name + ".wait-*"):
        if path.name >= ticket.name:
            continue
        try:
            fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
        except OSError:  # Finished while listing, or not one of our regular tickets.
            continue
        try:
            # Only a live waiter's exclusive lock matters. Never delete a path we didn't create.
            try:
                fcntl.flock(fd, fcntl.LOCK_SH | fcntl.LOCK_NB)
            except BlockingIOError:
                return True
        finally:
            os.close(fd)
    return False


def lock_path(android_device=False):
    name = "jerreader-android-device" if android_device else "jerreader-validation"
    return Path(tempfile.gettempdir()) / ("%s-%s.lock" % (name, os.getuid()))


def live_peer(android_device):
    # A crash can leave the metadata behind. It is valid only under its original
    # live flock, with the same supervisor PID and the same source repository.
    path = lock_path(android_device)
    try:
        with path.open("rb") as lock:
            try:
                fcntl.flock(lock, fcntl.LOCK_SH | fcntl.LOCK_NB)
                return None
            except BlockingIOError:
                pass
            info = json.loads(path.with_suffix(".paired.json").read_text())
            if (info["root"] == str(ROOT) and info["pid"] == int(lock.read()) and
                    info["mode"] in ({"android-test"} if android_device else PAIRED_APPLE)
                    and Path(info["cache"]).is_absolute() and "udid" in info):
                return info
    except (OSError, ValueError, KeyError, TypeError):
        pass
    return None


@contextlib.contextmanager
def validation_lock(wait=False, timeout=QUEUE_TIMEOUT, on_wait=None, quick=False, android_device=False):
    # Never unlink an flock file: doing so lets two processes lock different inodes.
    path = lock_path(android_device)
    lane = "android-device" if android_device else "host"
    fd = os.open(path, os.O_CREAT | os.O_RDWR | os.O_NOFOLLOW, 0o600)
    try:
        with queue_ticket(path, quick) if wait else contextlib.nullcontext() as ticket:
            started = time.monotonic()
            last_message = None
            while True:
                try:
                    if waiter_precedes(path, ticket):
                        raise BlockingIOError("earlier queued job")
                    fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
                    break
                except BlockingIOError as error:
                    if not wait:
                        raise SafetyError("another Jerreader validation owns the " + lane + " lock") from error
                    now = time.monotonic()
                    if on_wait:
                        on_wait(lane + "-lock", "another Jerreader validation holds the " + lane + " lock", now - started)
                    if now - started >= timeout:
                        raise QueueTimeout(lane + " queue wait expired; no command was launched") from error
                    if last_message is None or now - last_message >= 45:
                        say("queued: another Jerreader job owns the " + lane + " lock (%.0fs elapsed)" % (now - started))
                        last_message = now
                    time.sleep(min(POLL_SECONDS, timeout - (now - started)))
        os.ftruncate(fd, 0)
        os.write(fd, str(os.getpid()).encode())
        yield
    finally:
        os.close(fd)


def simulator_lease_path():
    # Beside the host lock: per user, outside the repository, gone after a reboot.
    return Path(tempfile.gettempdir()) / ("jerreader-simulator-lease-%s.json" % os.getuid())


def read_simulator_lease():
    """The device a finished test run left booted, or None. Malformed means none."""
    try:
        data = json.loads(simulator_lease_path().read_text())
        udid, expires, developer = data["udid"], data["expires"], data["developer"]
        if (not isinstance(udid, str) or not UDID_PATTERN.fullmatch(udid) or isinstance(expires, bool)
                or not isinstance(expires, (int, float)) or not isinstance(developer, str)
                or not Path(developer).is_absolute()):
            raise ValueError()
        return dict(udid=udid.upper(), expires=float(expires), developer=developer,
                    **({"pair_root": data["pair_root"]} if "pair_root" in data else {}))
    except (OSError, ValueError, KeyError, TypeError):
        return None


def write_simulator_lease(udid, expires, developer, paired=False):
    path = simulator_lease_path()
    temporary = path.with_name(path.name + ".%s.tmp" % os.getpid())
    fd = os.open(temporary, os.O_CREAT | os.O_WRONLY | os.O_TRUNC | os.O_NOFOLLOW, 0o600)
    with os.fdopen(fd, "w") as stream:
        json.dump(dict(udid=udid, expires=expires, developer=developer, **({"pair_root": str(ROOT)} if paired else {})), stream)
    os.replace(temporary, path)


def drop_simulator_lease():
    try:
        simulator_lease_path().unlink()
    except FileNotFoundError:
        pass


def simulator_in_foreign_use(udid, processes):
    """Another tool is driving this device: its xcodebuild or simctl names the UDID.

    The kept device is then left alone and no longer counted as ours. Rows are
    "pid pgid name args"; the caller's own process group is skipped.
    """
    own_group = str(os.getpgid(0))
    for line in processes.splitlines():
        fields = line.strip().split(None, 3)
        if (len(fields) == 4 and fields[1] != own_group and fields[2] in ("xcodebuild", "simctl")
                and udid.lower() in fields[3].lower()):
            return True
    return False


def simulator_state(udid, env):
    """Read one device's state with the Xcode that booted it; None when unreadable."""
    try:
        data = json.loads(read(["/usr/bin/xcrun", "simctl", "list", "devices", "-j"], env))
        for group in data["devices"].values():
            for device in group:
                if str(device.get("udid", "")).upper() == udid:
                    return device.get("state")
    except (SafetyError, ValueError, KeyError, TypeError, AttributeError):
        pass
    return None


def shut_down_kept_simulator(udid, developer):
    """Shut down the leased device unless another tool has taken it over."""
    if simulator_in_foreign_use(udid, read(["/bin/ps", "-axo", "pid=,pgid=,ucomm=,args="])):
        say("the kept simulator is in use by another tool; leaving it booted and no longer tracking it: " + udid)
        return
    env = dict(os.environ, DEVELOPER_DIR=developer)
    say("shutting down the simulator kept by the previous test run: " + udid)
    result = subprocess.run(["/usr/bin/xcrun", "simctl", "shutdown", udid], env=env,
                            stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=60)
    if result.returncode != 0 and simulator_state(udid, env) != "Shutdown":
        raise SafetyError("could not shut down the simulator kept by the previous test run: " + udid)


def reap_simulator(udid, expires):
    """Detached helper: shut the kept device down at expiry unless a run took the lease.

    Every run takes the lease under the host lock before anything else, so a
    lease that is still this one after the lock is ours means nobody wants it.
    """
    def held():
        lease = read_simulator_lease()
        return lease if lease and lease["udid"] == udid and abs(lease["expires"] - expires) < 0.001 else None
    while time.time() < expires:
        time.sleep(max(0.01, min(POLL_SECONDS, expires - time.time())))
        if not held():
            return 0
    while held():
        try:
            with validation_lock():
                lease = held()
                if lease:
                    try:
                        shut_down_kept_simulator(udid, lease["developer"])
                    finally:
                        # One attempt. A device that would not stop is no longer
                        # tracked; the next run's preflight then names it and stops.
                        drop_simulator_lease()
            return 0
        except (SafetyError, OSError, subprocess.SubprocessError):
            # Usually the lock is busy: its owner takes the lease as it starts.
            time.sleep(POLL_SECONDS)
    return 0


def android_test_batches(env):
    """A fixed list for one owned guest, validated before taking the device lock."""
    batches = [env.get("JERREADER_ANDROID_TEST_CLASSES", "").split(",")]
    followup = env.get("JERREADER_ANDROID_FOLLOWUP_BATCHES")
    if followup is not None:
        try:
            extra = json.loads(followup)
        except (ValueError, TypeError) as exc:
            raise SafetyError("Android follow-up batches must be a JSON array of selector arrays") from exc
        if not isinstance(extra, list) or not extra:
            raise SafetyError("missing Android follow-up batch")
        batches.extend(extra)
    seen, whole, classes = set(), set(), set()
    for batch in batches:
        if not isinstance(batch, list) or not 1 <= len(batch) <= 12 or any(
                not isinstance(item, str) or not re.fullmatch(r"[a-z]+\.[A-Za-z0-9_]+(?:#[A-Za-z0-9_]+)?", item)
                for item in batch):
            raise SafetyError("JERREADER_ANDROID_TEST_CLASSES must list at most 12 package.Class[#method] names for scope classes")
        if followup is None:
            continue
        for item in batch:
            cls = item.split("#", 1)[0]
            if item in seen or cls in whole or (cls == item and cls in classes):
                raise SafetyError("duplicate or overlapping Android batch selector: " + item)
            seen.add(item)
            classes.add(cls)
            if cls == item:
                whole.add(cls)
    return batches


def named_device_tests(opts, env):
    if opts["mode"] in ("test", "ui-test"):
        return [item.split(":", 1)[1] for item in opts["filters"] if "/" in item]
    if opts["mode"] == "android-test" and opts["android_scope"] == "u6":
        from android_device_validation import u6_round
        return u6_round(env)
    if opts["mode"] == "android-test" and opts["android_scope"] == "classes":
        return [name for batch in android_test_batches(env) for name in batch]
    return []


def is_generated_scan_pair(folder, selectors):
    """A fixture label alone must never turn private photos into synthetic evidence."""
    import device_regression
    allowed = set(device_regression.SMOKE["ios"]["scan"])
    if not selectors or not set(selectors).issubset(allowed):
        return False
    try:
        path = Path(folder)
        if path.is_symlink() or {item.name for item in path.iterdir()} != {"01.png", "02.png"}:
            return False
        approved = json.loads((ROOT / "scripts/ci_assets.json").read_text())
        for index, label in enumerate(("fx01-stripe-perspective", "fx02-dark-curved"), 1):
            photo = path / ("%02d.png" % index)
            name = "shared/parity/scan/" + label + "/input.png"
            if photo.is_symlink() or not photo.is_file() or inputs.file_sha(photo) != approved[name]:
                return False
        return True
    except (KeyError, OSError, ValueError):
        return False


def private_inputs(env, selectors):
    """Classify local inputs without serializing paths, fixture bytes or book queries."""
    fields = ("ANDROID_REAL_RUBY_EPUB", "ANDROID_PHOTO_DIR", "MANGA_REAL_PAGES", "PHOTO_IMPORT_DIR",
              "RUN_REAL_RUBY_UI_TESTS", "RUBY_BOOK_HREF", "LAYOUT_EPUB_PATH", "LAYOUT_PDF_PATH",
              "LAYOUT_SEARCH", "RUBY_EPUB_CHAPTER", "BOX_FIXTURES", "RUBY_EPUB_PATH", "RUBY_EPUB_RESOURCE", "RUBY_FIXTURE_PATH", "RUBY_FIXTURE_BASE64")
    for prefix in ("", "TEST_RUNNER_", "SIMCTL_CHILD_"):
        for field in fields:
            key = prefix + "JERREADER_" + field
            if (key == "TEST_RUNNER_JERREADER_PHOTO_IMPORT_DIR" and env.get(key)
                    and env.get("JERREADER_DEVICE_FIXTURE") == "scan-generated-pair"
                    and is_generated_scan_pair(env[key], selectors)):
                continue
            if env.get(key):
                return True
    return any(s.endswith(("/testTwoPhotosFromTheSystemLibraryReachTheReviewPage", "/JerreaderPhotoScanUITests"))
               for s in selectors)


def verify_device_names(root, names):
    """Reject missing static selectors before waiting hours. Runtime evidence is still required."""
    if len(names) != len(set(names)) or any(n.startswith((m + "/", m + "#")) for n in names for m in names):
        raise SafetyError("duplicate or overlapping device test selectors")
    sources = {}
    for name in names:
        if "/" in name:
            target, cls, *method = name.split("/")
            folder, pattern = root / target, "*.swift"
        else:
            package, test = name.split(".", 1)
            cls, *method = test.split("#")
            folder, pattern = root / "androidApp/src/androidTest", "*.kt"
        if folder not in sources:
            sources[folder] = [p.read_text() for p in folder.rglob(pattern)]
        files = [src for src in sources[folder] if re.search(
            r"\b(?:class|extension|struct|enum|object)\s+" + re.escape(cls) + r"\b", src)]
        if "/" not in name:
            files = [src for src in files if re.search(r"(?m)^\s*package\s+com\.jerreader\.android\."
                                                       + re.escape(package) + r"\s*$", src)]
        if not files or method and not any(re.search(
                r"\b(?:func|fun)\s+" + re.escape(method[0]) + r"\s*\(", src) for src in files):
            raise SafetyError("device test selector not found in current sources: " + name +
                              " (use the declared class name, not the filename)")


def device_requirements(opts, env):
    names = named_device_tests(opts, env)
    if opts["mode"] == "android-test":
        if env.get("JERREADER_ANDROID_CONTINUE_ON_FAILURE", "0") not in ("0", "1"):
            raise SafetyError("JERREADER_ANDROID_CONTINUE_ON_FAILURE must be 0/1")
        if env.get("JERREADER_ANDROID_CONTINUE_ON_FAILURE") == "1":
            for key in ("JERREADER_ANDROID_CLASS_TIMEOUT_SECONDS", "JERREADER_ANDROID_STAGE_TIMEOUT_SECONDS"):
                value = env.get(key, "900")
                if not value.isdecimal() or int(value) < 1:
                    raise SafetyError(key + " must be a positive integer")
        from device_regression import kind
        if any(kind(n) == "book" for n in names) and not env.get("JERREADER_ANDROID_REAL_RUBY_EPUB"):
            raise SafetyError("this named test requires an explicitly supplied local book")
        photos = env.get("JERREADER_ANDROID_PHOTO_DIR")
        if not photos and any(kind(n) == "photos" for n in names):
            raise SafetyError("this named test requires explicitly staged local fixtures")
        if any(n.split("#")[0] == "reader.ReaderOutlineRecoveryTest" for n in names):
            for i in (3, 4, 5):
                path = Path(photos) / "books" / ("%d.epub" % i)
                if not path.is_file() or not path.stat().st_size or not path.resolve().is_relative_to(Path(photos).resolve()):
                    raise SafetyError("outline regression needs the three local books under books/ before boot")
    else:
        limit = env.get("JERREADER_TEST_MAX_SECONDS", "180")
        if not limit.isdecimal() or not 60 <= int(limit) <= 900:
            raise SafetyError("JERREADER_TEST_MAX_SECONDS must be 60 to 900")
        if any(n.startswith("JerreaderUITests/JerreaderPhotoScanUITests/") and
               not n.endswith("/testTwoPhotosFromTheSystemLibraryReachTheReviewPage") for n in names):
            path = env.get("TEST_RUNNER_JERREADER_PHOTO_IMPORT_DIR")
            if not path or not Path(path).is_absolute() or not Path(path).is_dir():
                raise SafetyError("this photo test requires an explicit TEST_RUNNER_JERREADER_PHOTO_IMPORT_DIR")


def options(argv, env):
    if argv and argv[0] not in MODES:
        raise SafetyError("use exactly one mode: doctor | host-test | build | analyze | build-for-testing | test | ui-test | android")
    try:
        extra = plans.parse(argv, env)
    except ValueError as error:
        raise SafetyError(str(error)) from error
    mode = argv[0] if argv else "build"
    config = env.get("JERREADER_CONFIGURATION", "Debug")
    jobs = env.get("JERREADER_BUILD_JOBS", DEFAULT_BUILD_JOBS)
    if config not in ("Debug", "Release") or not re.fullmatch(r"[1-8]", jobs):
        raise SafetyError("configuration must be Debug/Release; build jobs must be 1 to 8")
    queue_timeout = env.get("JERREADER_QUEUE_TIMEOUT_SECONDS", str(QUEUE_TIMEOUT))
    if not queue_timeout.isdecimal() or not 1 <= int(queue_timeout) <= 43200:
        raise SafetyError("queue timeout must be 1 to 43200 seconds")
    simulator_keep = env.get("JERREADER_SIMULATOR_KEEP_SECONDS", str(SIMULATOR_KEEP_SECONDS))
    if not simulator_keep.isdecimal() or int(simulator_keep) > 1800:
        raise SafetyError("simulator keep time must be 0 to 1800 seconds")
    # Off by default. Set only on a command explicitly authorized by the user;
    # never persist these exceptions in project settings or a shell profile.
    # JERREADER_SESSION_ALLOW_THERMAL_THROTTLING is obsolete and ignored:
    # throttling no longer stops anything. The load exception now only skips
    # the bounded settle wait between simulator/emulator phases.
    load_exception = env.get("JERREADER_SESSION_ALLOW_HIGH_LOAD", "0")
    if load_exception not in ("0", "1"):
        raise SafetyError("session load exception must be 0 or 1")
    external_exception = env.get("JERREADER_SESSION_ALLOW_EXTERNAL_ACTIVITY", "0")
    if external_exception not in ("0", "1"):
        raise SafetyError("session external activity exception must be 0 or 1")
    if external_exception == "1" and mode in ("test", "ui-test"):
        raise SafetyError("external activity exception is forbidden for Apple simulator tests; only one iOS device may run")
    pairing = env.get("JERREADER_PAIRED_DEVICES", "0")
    if pairing not in ("0", "1"):
        raise SafetyError("JERREADER_PAIRED_DEVICES must be 0 or 1")
    paired = pairing == "1"
    screenreader = env.get("JERREADER_ALLOW_SCREENREADER_SIMULATOR", "0")
    if screenreader not in ("0", "1"):
        raise SafetyError("JERREADER_ALLOW_SCREENREADER_SIMULATOR must be 0 or 1")
    if screenreader == "1" and (mode not in ("test", "ui-test", "android-test") or paired or external_exception == "1"):
        raise SafetyError("Screenreader exception is only allowed for unpaired, monitored device tests")
    moji = env.get("JERREADER_ALLOW_MOJI_SIMULATOR", "0")
    if moji not in ("0", "1"):
        raise SafetyError("JERREADER_ALLOW_MOJI_SIMULATOR must be 0 or 1")
    if moji == "1" and (mode not in ("test", "ui-test", "android-test") or paired
                        or screenreader == "1" or external_exception == "1"):
        raise SafetyError("Moji requires a monitored device test without pairing or other device exceptions")
    external_compile = env.get("JERREADER_ALLOW_EXTERNAL_COMPILE", "0")
    if external_compile not in ("0", "1"):
        raise SafetyError("JERREADER_ALLOW_EXTERNAL_COMPILE must be 0 or 1")
    if external_compile == "1" and (mode not in ("test", "ui-test") or paired or external_exception == "1"):
        raise SafetyError("external compilation is only allowed for unpaired, monitored Apple tests")
    if paired and (mode not in PAIRED_APPLE | {"android-test"} or external_exception == "1"):
        raise SafetyError("pair only monitored Apple work and Android device tests; no external activity exception")
    qa251 = env.get("JERREADER_PAIRED_SCREENREADER_251", "0")
    if qa251 not in ("0", "1") or (qa251 == "1" and
            (not paired or mode not in ("test", "ui-test", "android-test") or load_exception != "0")):
        raise SafetyError("Screenreader 251 requires explicitly paired, monitored device tests only")
    target = "JerreaderUITests" if mode == "ui-test" else "JerreaderTests"
    filters = ["-only-testing:" + target]
    destination = env.get("JERREADER_SIMULATOR_DESTINATION", "")
    android_scope = env.get("JERREADER_ANDROID_VALIDATION_SCOPE", "full")
    if (android_scope not in ("full", "ui", "ruby", "data", "pdf", "regression", "startup", "screens", "u6", "classes") or
        ("JERREADER_ANDROID_VALIDATION_SCOPE" in env and mode != "android-test")):
        raise SafetyError("Android validation scope must be full/ui/ruby/data/pdf/regression/startup/screens/u6/classes and only applies to android-test")
    # 2.10.0 R2: scope "classes" runs only the named test classes (or Class#method), one process each, as "ui" does.
    # JERREADER_ANDROID_TEST_CLASSES=reader.ReaderWindowTest,learning.LearningUiParityTest#aiModelsProvidersAndModels
    # JERREADER_ANDROID_PARITY_DISPLAY=1 runs them on the parity display (1080 x 2340 at 440 dpi) instead of 1206 x 2622 / 480.
    test_classes = env.get("JERREADER_ANDROID_TEST_CLASSES", "")
    if "JERREADER_ANDROID_FOLLOWUP_BATCHES" in env:
        if (mode != "android-test" or android_scope != "classes" or config != "Debug" or
                destination != "platform=Android,serial=emulator-5580,avd=" + PAIRED_AVD or
                env.get("JERREADER_ANDROID_GUEST_CORES", "2") != "2" or
                env.get("JERREADER_ANDROID_CONTINUE_ON_FAILURE") != "1" or
                env.get("JERREADER_ANDROID_RELEASE_SMOKE") == "1" or env.get("JERREADER_ANDROID_UPGRADE_FROM") or
                env.get("JERREADER_SESSION_ALLOW_EXTERNAL_ACTIVITY") == "1"):
            raise SafetyError("Android follow-up batches require monitored Debug classes on the two-core QA guest")
    if android_scope == "classes":
        android_test_batches(env)
    elif test_classes:
        raise SafetyError("JERREADER_ANDROID_TEST_CLASSES only applies to scope classes")
    if env.get("JERREADER_ANDROID_PARITY_DISPLAY", "0") not in ("0", "1") or (
            "JERREADER_ANDROID_PARITY_DISPLAY" in env and (mode != "android-test" or android_scope != "classes")):
        raise SafetyError("JERREADER_ANDROID_PARITY_DISPLAY must be 0/1 and only applies to scope classes")
    # A real Japanese book with furigana for ReaderRealRubyBookTest: the
    # developer's own DRM-free copy, kept outside the repository and pushed
    # only into the disposable guest. android_device_validation.py reads it.
    real_ruby = env.get("JERREADER_ANDROID_REAL_RUBY_EPUB", "")
    if real_ruby:
        book = Path(real_ruby)
        if (mode != "android-test" or android_scope not in ("full", "ruby", "classes") or not book.is_absolute() or
                book.suffix.lower() != ".epub" or not book.is_file() or
                book.resolve().is_relative_to(ROOT.resolve())):
            raise SafetyError("JERREADER_ANDROID_REAL_RUBY_EPUB must name an existing .epub outside the repository, "
                              "for android-test with scope full, ruby or classes")
    # 2.10.0 R5: the developer's own photos (a folder of pictures) for PhotoScanFlowTest's real-photo test, kept outside
    # the repository and pushed only into the disposable guest for scope classes; android_device_validation.py reads it.
    photo_dir = env.get("JERREADER_ANDROID_PHOTO_DIR", "")
    if photo_dir:
        folder = Path(photo_dir)
        if (mode != "android-test" or android_scope != "classes" or not folder.is_absolute() or not folder.is_dir() or
                folder.resolve().is_relative_to(ROOT.resolve()) or
                not any(item.suffix.lower() in (".jpg", ".jpeg", ".png", ".heic") for item in folder.iterdir())):
            raise SafetyError("JERREADER_ANDROID_PHOTO_DIR must name an existing folder of pictures outside the repository, "
                              "for android-test with scope classes")
    android_variant = env.get("JERREADER_ANDROID_PACKAGE_VARIANT", "debug")
    if (android_variant not in ("debug", "release") or
        ("JERREADER_ANDROID_PACKAGE_VARIANT" in env and mode != "android")):
        raise SafetyError("Android package variant must be debug/release and only applies to Android builds")
    # Opt-in (2.6.0): keep compiling the app after a failing shared test, so one run shows every problem.
    # The build still fails and is still run once; this only adds Gradle's --continue.
    gradle_continue = env.get("JERREADER_GRADLE_CONTINUE", "0")
    if gradle_continue not in ("0", "1") or ("JERREADER_GRADLE_CONTINUE" in env and mode != "android"):
        raise SafetyError("JERREADER_GRADLE_CONTINUE must be 0/1 and only applies to Android builds")
    release_smoke = env.get("JERREADER_ANDROID_RELEASE_SMOKE", "0")
    if release_smoke not in ("0", "1") or ("JERREADER_ANDROID_RELEASE_SMOKE" in env and mode != "android-test"):
        raise SafetyError("Release smoke check must be 0/1 and only applies to Android device tests")
    udid = None
    if mode == "build-for-testing":
        if destination or env.get("JERREADER_ALLOW_SIMULATOR") or env.get("JERREADER_TEST_FILTER"):
            raise SafetyError("build-for-testing is generic and build-only; no device, approval or test filters")
        destination = "generic/platform=iOS Simulator"
        filters = []  # Build both testables from the shared scheme.
    elif mode in ("test", "ui-test"):
        if not extra["preview"] and env.get("JERREADER_ALLOW_SIMULATOR") != "1":
            raise SafetyError("simulator use requires explicit user approval and JERREADER_ALLOW_SIMULATOR=1")
        match = re.fullmatch(r"platform=iOS Simulator,id=(" + UDID_PATTERN.pattern + ")", destination)
        if not match and (destination or not extra["preview"]):
            raise SafetyError("set exactly one simulator destination: platform=iOS Simulator,id=<UDID>")
        udid = match[1].upper() if match else None
        if qa251 == "1" and udid not in PAIR_251_TARGETS:
            raise SafetyError("Screenreader 251 pairing requires a designated Jerreader Apple device")
        if moji == "1" and udid == MOJI_PHONE:
            raise SafetyError("the Moji phone cannot be a Jerreader destination")
        if env.get("JERREADER_TEST_FILTER"):
            selections = env["JERREADER_TEST_FILTER"].split(",")
            if len(selections) > 8 or any(not re.fullmatch(target + r"/[A-Za-z0-9_]+(?:/[A-Za-z0-9_]+)?", s) for s in selections):
                raise SafetyError("select at most 8 classes/methods in " + target)
            filters = ["-only-testing:" + s for s in selections]
    elif mode == "android-test":
        if not extra["preview"] and env.get("JERREADER_ALLOW_SIMULATOR") != "1":
            raise SafetyError("Android emulator requires explicit user approval and JERREADER_ALLOW_SIMULATOR=1")
        if (destination or not extra["preview"]) and not re.fullmatch(
                r"platform=Android,serial=emulator-5580,avd=[A-Za-z0-9_-]+", destination):
            raise SafetyError("set one Android destination: platform=Android,serial=emulator-5580,avd=<AVD>")
        if moji == "1" and destination and destination != "platform=Android,serial=emulator-5580,avd=" + PAIRED_AVD:
            raise SafetyError("Moji exception requires the dedicated Jerreader Android guest")
        if paired and (env.get("JERREADER_ANDROID_GUEST_CORES", "2") != "2" or
                       destination and destination != "platform=Android,serial=emulator-5580,avd=" + PAIRED_AVD):
            raise SafetyError("paired Android tests require two cores and " + PAIRED_AVD)
        if env.get("JERREADER_TEST_FILTER"):
            raise SafetyError("Android device tests use the reviewed offline test suite")
    elif env.get("JERREADER_TEST_FILTER"):
        raise SafetyError("test filters only apply to test/ui-test")
    if mode == "android" and extra["profile"] == "release":
        android_variant = "release"
    return dict(**extra, mode=mode, paired=paired, config=config, jobs=jobs, filters=filters,
                udid=udid, destination=destination, dry=env.get("JERREADER_DRY_RUN") == "1",
                queue_timeout=int(queue_timeout), simulator_keep=int(simulator_keep), android_scope=android_scope, android_variant=android_variant, gradle_continue=gradle_continue == "1", android_release_smoke=release_smoke == "1",
                allow_high_load=load_exception == "1",
                allow_screenreader=screenreader == "1", paired_screenreader=qa251 == "1", allow_moji=moji == "1",
                allow_external_compile=external_compile == "1",
                allow_external_activity=external_exception == "1")


class Supervisor:
    def __init__(self, opts, developer, env):
        self.opts, self.developer, self.env = opts, developer, env
        self.logdir = None
        self.sequence = 0
        self.owned_simulator = None
        # kept_simulator: this run reuses the device the previous test run left
        # booted. keepable: the device is in a state worth leaving to the next.
        self.kept_simulator = False
        self.keepable = False
        self.left_booted = False
        self.latest = None
        self.next_inventory_check = 0
        self.moji = MojiActivity() if opts["allow_moji"] else None
        self.owned_groups = set()
        self.build_stamp = None
        self.started = time.monotonic()
        self.timings = []
        self.queue_events = []
        self.cache_hits = []
        self.executed_suites = []
        self.selection = None
        self.pending = None
        self.artifacts = None
        self.host_wait = None
        self.project_root = ROOT
        self.ios_inputs = None
        self.capacity = None
        self.version = None

    @property
    def data(self):
        return inputs.data_root(ROOT, self.env)

    @property
    def paired_android(self):
        return self.opts["paired"] and self.opts["mode"] == "android-test"

    def publish_pair(self):
        if self.opts["paired"]:
            cache = "SafeHostTests" if self.opts["mode"] == "host-test" else "SafeDerivedData"
            inputs.atomic_json(lock_path(self.paired_android).with_suffix(".paired.json"),
                               dict(root=str(ROOT), pid=os.getpid(), mode=self.opts["mode"],
                                    cache=str(self.data / cache), udid=self.owned_simulator))

    @contextlib.contextmanager
    def lane_lock(self, wait=False):
        # Lock order is fixed. Ordinary commands also exclude the Android lane,
        # even during its cooldown when there is no emulator process to detect.
        with contextlib.ExitStack() as stack:
            for android in ([self.paired_android] if self.opts["paired"] else [False, True]):
                stack.enter_context(validation_lock(wait=wait, timeout=self.opts["queue_timeout"],
                                    on_wait=self.queued, quick=quick_check(self.opts), android_device=android))
            self.publish_pair()
            try:
                yield
            finally:
                if self.opts["paired"]:
                    lock_path(self.paired_android).with_suffix(".paired.json").unlink(missing_ok=True)

    def peer(self):
        return live_peer(not self.paired_android) if self.opts["paired"] else None

    def unexpected_devices(self, devices):
        allowed = self.owned_simulator
        if self.paired_android:
            peer = self.peer()
            allowed = peer and peer["udid"]
            if not allowed:
                lease = read_simulator_lease()
                if lease and lease.get("pair_root") == str(ROOT) and time.time() <= lease["expires"] + SIMULATOR_KEEP_GRACE:
                    allowed = lease["udid"]
        # Never filter the Apple inventory down to just the destination.
        if self.opts["paired_screenreader"]:
            if allowed and allowed not in PAIR_251_TARGETS:
                raise SafetyError("invalid Jerreader paired device identity")
            active = [d for d in devices if d["state"] != "Shutdown"]
            if len({d["udid"].upper() for d in active}) != len(active):
                raise SafetyError("duplicate active simulator identity")
            return [d for d in active if not (
                (d["udid"].upper() == allowed and d.get("name") == PAIR_251_TARGETS.get(allowed)) or
                (d["udid"].upper() == QA_251 and d.get("name") == QA_251_NAME))]
        others = [d for d in devices if d["state"] != "Shutdown" and d["udid"].upper() != allowed]
        if (self.opts["allow_screenreader"] and len(others) == 1 and
                str(others[0].get("name", "")).startswith("Screenreader") and
                others[0]["udid"].upper() != self.opts["udid"]):
            return []
        if (self.moji is not None and not self.moji.android and len(others) == 1
                and others[0]["udid"].upper() == MOJI_PHONE and others[0].get("name") == "iPhone 17 Pro"):
            return []
        return others

    def validate_destination(self, devices):
        if self.opts["udid"]:
            target = next((d for d in devices if d["udid"].upper() == self.opts["udid"]), None)
            if not target:
                raise SafetyError("the selected simulator is missing/unavailable")
            if self.opts["paired_screenreader"] and target.get("name") != PAIR_251_TARGETS.get(self.opts["udid"]):
                raise SafetyError("Screenreader 251 pairing requires matching Jerreader name and ID")
            if (self.opts["allow_screenreader"] or self.moji is not None) and not str(target.get("name", "")).startswith("Jerreader "):
                raise SafetyError("external device exception requires a named Jerreader destination")
            if self.opts["paired"] and target.get("name") not in PAIRED_IOS:
                raise SafetyError("paired Apple target must be the approved Jerreader iPhone or iPad")

    def register_pending(self):
        # Only explicitly coalescible quick requests with identical targets.
        # Never interrupt an already launched child or a delivery candidate.
        opts = self.opts
        if opts["pin"] or not opts["coalesce"] or not (opts["mode"] == "host-test" and (opts["suites"] or opts["changed"])
                or opts["mode"] == "android" and opts["profile"] in ("compile", "fast")):
            return
        lane = "android" if opts["mode"] == "android" else "host"
        key = inputs.digest([str(ROOT), opts, inputs.toolchain(ROOT, self.env, lane)])
        self.pending = self.data / "pending" / (key + ".json")
        inputs.atomic_json(self.pending, {"id": self.logdir.name})

    def check_pending(self):
        if self.pending and json.loads(self.pending.read_text())["id"] != self.logdir.name:
            raise Superseded("superseded by a newer queued quick check; nothing was launched")

    def queued(self, phase, reason, seconds):
        self.check_pending()
        if not self.logdir:
            return
        event = dict(phase=phase, reason=reason, seconds=round(seconds, 3),
                     free_gib=round((self.latest or {}).get("disk_gib", shutil.disk_usage(self.data).free / 1024**3), 2),
                     time=datetime.datetime.now().isoformat())
        if self.queue_events and (phase, reason) == (self.queue_events[-1]["phase"], self.queue_events[-1]["reason"]):
            self.queue_events[-1] = event
        else:
            self.queue_events.append(event)
        with (self.logdir / "queue.jsonl").open("a") as f:
            f.write(json.dumps(event) + "\n")

    def prepare_plan(self):
        mode = self.opts["mode"]
        if mode not in ("host-test", "android"):
            return
        lane = "host" if mode == "host-test" else "android"
        catalog = self.host_catalog() if lane == "host" else ()
        tools = inputs.toolchain(ROOT, self.env, lane)
        self.selection, self.files, self.baseline = plans.plan(ROOT, self.data, lane, tools, self.opts, catalog)
        say(plans.describe(self.selection))
        if self.logdir:
            inputs.atomic_json(self.logdir / "plan.json", self.selection)

    def finish_baseline(self):
        if not self.selection or self.logdir is None:
            return
        lane = self.selection["lane"]
        paths = plans.HOST_INPUTS if lane == "host" else plans.ANDROID_INPUTS
        if inputs.snapshot(ROOT, paths) != self.files:
            raise SafetyError("inputs changed during the run; no new baseline was recorded")
        if not self.selection["deferred"]:
            plans.save_baseline(self.baseline, self.files, self.selection["toolchain"])


    def simctl(self, *args):
        return ["/usr/bin/xcrun", "simctl", *args]

    def claim_kept_simulator(self):
        """First step under the host lock: take over the device a test run left booted.

        A test run for that device reuses it and skips boot and both settle
        waits. Every other run shuts it down first, so builds, host tests and
        Android work never run beside a simulator. A lease past its expiry and
        grace is dropped untouched: that device is not provably ours any more,
        and preflight treats it like any other active simulator.
        """
        if self.paired_android:
            return  # Only the host lock owner may claim or stop an Apple guest.
        lease = read_simulator_lease()
        if self.opts["paired_screenreader"] and lease:
            # Even a stale or forged lease must not make the external guest ours.
            identifier = lease["udid"].upper()
            if identifier not in PAIR_251_TARGETS or not any(
                    d["udid"].upper() == identifier and d.get("name") == PAIR_251_TARGETS[identifier]
                    for d in self.devices()):
                return
        drop_simulator_lease()  # Taken: the detached reaper sees it gone and exits.
        if lease is None or time.time() > lease["expires"] + SIMULATOR_KEEP_GRACE:
            return
        if self.moji is not None and lease["udid"].upper() == MOJI_PHONE:
            return
        if self.opts["allow_screenreader"] or self.moji is not None:
            # A stale lease is not proof of ownership of an external device.
            if not any(d["udid"].upper() == lease["udid"] and str(d.get("name", "")).startswith("Jerreader ")
                       for d in self.devices()):
                return
        if self.opts["udid"] == lease["udid"]:
            state = simulator_state(lease["udid"], self.env)
            if state == "Booted":
                self.owned_simulator = lease["udid"]
                self.kept_simulator = self.keepable = True
                self.publish_pair()
                say("reusing the simulator the previous test run left booted: " + lease["udid"])
                return
            if state == "Shutdown":
                return
        shut_down_kept_simulator(lease["udid"], lease["developer"])

    def tests_started(self):
        # A failed test leaves a working guest; a runner that never started one may not.
        try:
            log = self.logdir / ("%02d-%s.log" % (self.sequence, self.opts["mode"]))
            return "Test Case '-[" in log.read_text(errors="replace")
        except OSError:
            return False

    def release_simulator(self, keep):
        """End of a run: leave this run's simulator to the next test run, or shut it down.

        Kept only after a run that passed or failed in its own right (failing
        tests, a compile error) on a device that booted completely. A safety
        stop, an interrupt, an expired deadline or unsafe memory shuts it down.
        """
        if not self.owned_simulator:
            return
        seconds = self.opts["simulator_keep"]
        if keep and seconds and self.keepable:
            try:
                if (self.latest and not unsafe(self.latest) and
                        simulator_state(self.owned_simulator, self.env) == "Booted"):
                    expires = time.time() + seconds
                    write_simulator_lease(self.owned_simulator, expires, self.env["DEVELOPER_DIR"], self.opts["paired"])
                    subprocess.Popen([sys.executable, str(Path(__file__).resolve()), "_reap-simulator",
                                      self.owned_simulator, repr(expires)], cwd="/", env=self.env,
                                     stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                                     stderr=subprocess.DEVNULL, start_new_session=True)
                    say("simulator left booted for the next test run on it; any other run, or %s s without one, "
                        "shuts it down: %s" % (seconds, self.owned_simulator))
                    self.owned_simulator = None
                    self.left_booted = True
                    return
            except (SafetyError, OSError, subprocess.SubprocessError, KeyError) as error:
                drop_simulator_lease()
                say("could not leave the simulator booted (%s); shutting it down" % error)
        self.shutdown_owned()

    def devices(self):
        if self.developer is None:
            # Android-only hosts need no Xcode; process checks still detect booted
            # iOS guests via launchd_sim, plus Android emulators.
            rows = read(["/bin/ps", "-axo", "pid=,comm="]).splitlines()
            return [dict(udid="process-" + parts[0], state="Booted")
                    for parts in (row.strip().split(None, 1) for row in rows)
                    if len(parts) == 2 and Path(parts[1]).name == "launchd_sim"]
        try:
            data = json.loads(read(self.simctl("list", "devices", "available", "-j"), self.env))
            devices = [d for group in data["devices"].values() for d in group]
            if any("state" not in d or "udid" not in d for d in devices):
                raise ValueError()
            return devices
        except (ValueError, KeyError, TypeError) as error:
            raise MonitorUnavailable("cannot read simulator inventory") from error

    def record(self, phase, sample):
        self.latest = sample
        if self.logdir:
            with (self.logdir / "health.jsonl").open("a") as stream:
                stream.write(json.dumps(dict(time=datetime.datetime.now().isoformat(), phase=phase, **sample)) + "\n")

    def check(self, phase, starting=False, group=None):
        sample = health()
        self.record(phase, sample)
        reason = unsafe(sample, starting)
        if reason:
            raise SafetyError(reason + ": " + json.dumps(sample))
        if self.opts["allow_external_activity"]:
            if group:
                self.owned_groups.update(owned_process_groups(group))
        else:
            cache = str(self.data / "SafeDerivedData") if group and not self.paired_android else None
            self.owned_groups.update(check_foreign(group, cache, self.peer(), self.opts["allow_external_compile"],
                                                  self.opts["allow_screenreader"], self.moji,
                                                  paired_screenreader=self.opts["paired_screenreader"]))
        check_devices = self.opts["udid"] or not self.opts["allow_external_activity"]
        # With Moji, compare the whole Apple inventory with this same
        # process sample on every poll, including a switch between guests.
        if check_devices and self.logdir and (self.moji is not None or self.opts["paired_screenreader"]
                                              or time.monotonic() >= self.next_inventory_check):
            unexpected = self.unexpected_devices(self.devices())
            if unexpected:
                raise SafetyError("another simulator became active during validation")
            frequent = self.opts["allow_external_compile"] or self.opts["allow_screenreader"] or self.moji is not None
            self.next_inventory_check = time.monotonic() + (5 if frequent else 15)
        return sample

    def preflight(self):
        self.check("preflight", starting=True)
        if self.opts["allow_external_activity"] and not self.opts["udid"]:
            return
        devices = self.devices()
        # owned_simulator is set this early only for a device taken over from
        # the previous test run (claim_kept_simulator).
        booted = self.unexpected_devices(devices)
        if booted:
            raise SafetyError("a simulator is already active; shut down that specific device before validation: "
                              + ", ".join(d["udid"] for d in booted))
        self.validate_destination(devices)

    def admission(self, phase):
        sample = health()
        self.record(phase, sample)
        if sample["disk_gib"] < 12:
            raise SafetyError("less than 12 GiB of disk space remains")
        # A known queue condition already prevents launch. Avoid contacting
        # CoreSimulator while memory is short or a foreign build is starting it;
        # the full inventory is still required once these conditions clear.
        reason = unsafe(sample, starting=True)
        if reason:
            return reason
        if not self.opts["allow_external_activity"]:
            reason = foreign_reason(peer=self.peer(), allow_external_compile=self.opts["allow_external_compile"],
                                    allow_screenreader=self.opts["allow_screenreader"], moji=self.moji,
                                    paired_screenreader=self.opts["paired_screenreader"])
            if reason:
                return reason
        elif not self.opts["udid"]:
            return None
        devices = self.devices()
        self.validate_destination(devices)
        if self.unexpected_devices(devices):
            reason = reason or "another simulator is active"
        return reason

    def wait_for_turn(self, phase):
        started = time.monotonic()
        stable_since = None
        waited = False
        last_message = None
        while True:
            try:
                reason = self.admission(phase + "-queue")
            except MonitorUnavailable as error:
                # No child has been launched here. Keep the bounded queue
                # closed until telemetry is complete; runtime checks still
                # propagate this error and clean up an active task.
                reason = "system monitoring unavailable; waiting: " + str(error)
            now = time.monotonic()
            if reason or waited:
                self.queued(phase, reason or "confirming stable resources", now - started)
            if waited and now - started >= self.opts["queue_timeout"]:
                raise QueueTimeout(phase + " queue wait expired; this phase was not launched")
            if reason:
                waited = True
                stable_since = None
            elif not waited:
                return
            else:
                stable_since = stable_since if stable_since is not None else now
                if now - stable_since >= COOL_SECONDS:
                    say(phase + ": queue cleared; running one job")
                    return
            if now - started >= self.opts["queue_timeout"]:
                raise QueueTimeout(phase + " queue wait expired; this phase was not launched")
            if last_message is None or now - last_message >= 45:
                say(phase + " queued: " + (reason or "confirming 30 continuous seconds of stable resources")
                    + " (%.0fs elapsed, %.1f GiB free)" % (now - started, (self.latest or {}).get("disk_gib", 0)))
                last_message = now
            time.sleep(min(POLL_SECONDS, self.opts["queue_timeout"] - (now - started)))

    def stop_group(self, process):
        # Also track single-use Gradle JVMs which create their own group. Only
        # proven descendants are owned; never kill idle external daemons.
        try:
            if self.opts["allow_external_activity"]:
                self.owned_groups.update(owned_process_groups(process.pid))
            else:
                external_processes(read(["/bin/ps", "-axo", PROCESS_COLUMNS]),
                                   process.pid, self.owned_groups)
        except SafetyError:
            pass  # Still clean up the process group(s) already known to be ours.
        groups = self.owned_groups | {process.pid}
        for sig, delay in ((signal.SIGINT, 3), (signal.SIGTERM, 3), (signal.SIGKILL, 0)):
            # Reap a dead leader before signalling its group again. macOS can return
            # EPERM for a group containing only an unreaped zombie.
            process.poll()
            alive = False
            for group in groups:
                try:
                    os.killpg(group, sig)
                    alive = True
                except ProcessLookupError:
                    pass
                except PermissionError:
                    # EPERM after a finished Gradle run (2.5.0): the recorded
                    # group holds only zombies, or its id now belongs to a
                    # process that is not ours. Nothing of ours is left in it
                    # to signal, so it must not turn a passed phase into a stop.
                    pass
            if not alive:
                break
            if delay:
                time.sleep(delay)
        process.wait(timeout=8)
        self.owned_groups.clear()

    def android_stage_timeout(self):
        """30 minutes. With JERREADER_ANDROID_CONTINUE_ON_FAILURE=1 (one process per class, each with its own limit,
        2.10.0 R6) the stage is the whole set, so the deadline is JERREADER_ANDROID_STAGE_TIMEOUT_SECONDS (default 10800)."""
        if self.env.get("JERREADER_ANDROID_CONTINUE_ON_FAILURE") != "1": return 1800
        try: return max(1800, int(self.env.get("JERREADER_ANDROID_STAGE_TIMEOUT_SECONDS", "10800")))
        except ValueError: return 10800

    def run(self, phase, command, timeout=1800):
        queued_at = time.monotonic()
        self.wait_for_turn(phase)
        self.check_pending()
        self.pending = None
        self.check(phase + "-start", starting=True)
        self.sequence += 1
        logfile = self.logdir / ("%02d-%s.log" % (self.sequence, phase))
        say(phase + "; log=" + str(logfile))
        started = time.monotonic()
        timing = dict(phase=phase, waited=round(started - queued_at, 3), seconds=None)
        self.timings.append(timing)
        with (self.logdir / "phases.jsonl").open("a") as events:
            events.write(json.dumps(dict(phase=phase, start=datetime.datetime.now().isoformat())) + "\n")
        last_message = started
        with logfile.open("w") as stream:
            stream.write(shlex.join(command) + "\n")
            stream.flush()
            cwd = self.project_root if Path(command[0]).name == "xcodebuild" else ROOT
            if phase == "simulator-boot":
                # The queue may have waited since the post-compile check. Never
                # claim a device that somebody else booted in the meantime.
                self.preflight()
                self.owned_simulator = self.opts["udid"]
                self.publish_pair()
            process = subprocess.Popen(["/usr/bin/nice", "-n", "10", *command], cwd=cwd,
                                       env=self.env, stdout=stream, stderr=subprocess.STDOUT,
                                       start_new_session=True)
            try:
                while process.poll() is None:
                    self.check(phase, group=process.pid)
                    if time.monotonic() - started > timeout:
                        raise SafetyError(phase + " exceeded its wall-clock deadline")
                    if time.monotonic() - last_message >= 45:
                        say(phase + " running; load=%.2f memory_free=%s%%" %
                            (self.latest["load"], self.latest["memory_free"]))
                        last_message = time.monotonic()
                    remaining = timeout - (time.monotonic() - started)
                    if remaining <= 0:
                        raise SafetyError(phase + " exceeded its wall-clock deadline")
                    try:
                        process.wait(timeout=min(POLL_SECONDS, remaining))
                    except subprocess.TimeoutExpired:
                        if time.monotonic() - started >= timeout:
                            raise SafetyError(phase + " exceeded its wall-clock deadline")
                result = process.returncode
                if result != 0:
                    raise PhaseFailure(phase + " failed (exit %s); inspect %s; no retry" % (result, logfile))
            finally:
                # Also reap remaining same-group children after a failed/exited parent.
                with finish_cleanup():
                    self.stop_group(process)
                    timing.update(seconds=round(time.monotonic() - started, 3), exit=process.returncode)
                    with (self.logdir / "phases.jsonl").open("a") as events:
                        events.write(json.dumps(timing) + "\n")
        say(phase + " passed")

    def cooldown(self, phase):
        """Bounded settle wait before a simulator/emulator phase.

        Load never stops the run: after COOL_TIMEOUT the next phase starts
        anyway. Memory, disk and foreign work still stop it through check().
        """
        say(phase + (": wait for 30 continuous seconds of resource stability; session load exception active"
                     if self.opts["allow_high_load"] else ": wait up to 5 minutes for 30 continuous seconds of load <= %g/core" % COOL_LOAD_PER_CPU))
        started = time.monotonic()
        stable_since = None
        last_message = started
        sample = None
        while time.monotonic() - started < COOL_TIMEOUT:
            sample = self.check(phase)
            now = time.monotonic()
            stable_since = (stable_since if stable_since is not None else now) if cool(
                sample, allow_high_load=self.opts["allow_high_load"]) else None
            if stable_since is not None and now - stable_since >= COOL_SECONDS:
                return
            if now - last_message >= 45:
                say(phase + ": waiting; load=%.2f" % sample["load"])
                last_message = now
            time.sleep(POLL_SECONDS)
        say(phase + ": load did not settle within 5 minutes%s; continuing, load alone does not stop a run"
            % ("" if sample is None else " (load=%.2f)" % sample["load"]))

    def common(self):
        args = [str(self.developer / "usr/bin/xcodebuild"), "-project", str(self.project_root / "Jerreader.xcodeproj"),
                "-scheme", "Jerreader", "-configuration", self.opts["config"],
                "-derivedDataPath", str(self.data / "SafeDerivedData"), "-jobs", self.opts["jobs"],
                "CODE_SIGNING_ALLOWED=NO", "CODE_SIGNING_REQUIRED=NO", "COMPILER_INDEX_STORE_ENABLE=NO",
                "ONLY_ACTIVE_ARCH=YES"]
        if self.env.get("GITHUB_ACTIONS") == "true" and self.env.get("PILOT_RUNNER") == "github-hosted":
            args.append("-onlyUsePackageVersionsFromResolvedFile")
        if self.opts["no_cache"]:
            args.append("COMPILATION_CACHE_ENABLE_CACHING=NO")
        elif self.opts["xcode_cache"]:
            args.extend(["COMPILATION_CACHE_ENABLE_CACHING=YES", "COMPILATION_CACHE_ENABLE_DIAGNOSTIC_REMARKS=YES"])
        if self.build_stamp:
            args.append("JERREADER_BUILD_STAMP=" + self.build_stamp)
        if self.opts["jobs"] == "1":
            # The former serial compile: one Swift file at a time, no batches.
            args += ["SWIFT_ENABLE_BATCH_MODE=NO", "OTHER_SWIFT_FLAGS=$(inherited) -j1"]
        return args

    def gradle_arguments(self):
        # One Gradle invocation, no resident daemon and no project-level
        # parallelism, as before; --max-workers and the JVM's processor count
        # follow the build jobs. The heap grows with them because lint, dexing
        # and R8 then work side by side in this one JVM.
        jobs = self.opts["jobs"]
        jvm = ("-Xmx2g -Dfile.encoding=UTF-8 -XX:ActiveProcessorCount=1 -XX:ParallelGCThreads=1 -XX:ConcGCThreads=1"
               if jobs == "1" else "-Xmx4g -Dfile.encoding=UTF-8 -XX:ActiveProcessorCount=" + jobs)
        flags = (["--no-build-cache", "--no-configuration-cache", "--rerun-tasks"] if self.opts["no_cache"]
                 else ["--configuration-cache", "--configuration-cache-problems=fail"] if self.opts["config_cache"]
                 else ["--no-configuration-cache"])
        return flags + ["--no-daemon", "--no-parallel", "--max-workers=" + jobs, "-Dorg.gradle.jvmargs=" + jvm,
                "-Pkotlin.compiler.execution.strategy=in-process"]

    def test_arguments(self):
        return ["-parallel-testing-enabled", "NO", "-parallel-testing-worker-count", "1",
                "-maximum-concurrent-test-simulator-destinations", "1",
                "-enableCodeCoverage", "NO", *self.opts["filters"]]

    def test_build_command(self):
        args = self.common() + self.test_arguments()
        if self.opts["mode"] == "build-for-testing":
            # A generic destination has no active device to select the local simulator architecture.
            args.append("ARCHS=" + os.uname().machine)
        return args + ["-destination", self.opts["destination"], "build-for-testing"]

    def check_built_stamps(self, started):
        """After build-for-testing: the app and the test bundle of this mode carry this run's stamp."""
        products = self.data / IOS_PRODUCTS / (self.opts["config"] + "-iphonesimulator")
        wanted = {"the app": products / "Jerreader.app/Info.plist"}
        targets = {"test": ("JerreaderTests",), "ui-test": ("JerreaderUITests",),
                   "build-for-testing": ("JerreaderTests", "JerreaderUITests")}
        for name in targets[self.opts["mode"]]:
            bundles = [path for path in products.rglob(name + ".xctest") if path.is_dir()]
            if len(bundles) != 1:
                raise SafetyError("STALE_TEST_BINARY: expected exactly one %s.xctest under %s" % (name, products))
            wanted[name + ".xctest"] = bundles[0] / "Info.plist"
        for label, path in wanted.items():
            found = bundle_stamp(path)
            if found != self.build_stamp:
                raise SafetyError("STALE_TEST_BINARY: %s says build stamp %r, this run is %s (%s)" %
                                  (label, found, self.build_stamp, path))
            say("%s carries the stamp of this build; mtime %s" % (
                label, time.strftime("%H:%M:%S", time.localtime(path.stat().st_mtime))))

        self.artifacts = {label: inputs.digest(inputs.snapshot(path.parent, ["."])) for label, path in wanted.items()}

    def latest_xctestrun(self, started):
        # Only use a stale mtime if the file and both actual bundles match a
        # recorded build-for-testing. Fall back to scheme if ambiguous.
        products = self.data / IOS_PRODUCTS
        meta = self.data / ("xctestrun-" + self.opts["mode"] + ".json")
        runs = [p for p in products.glob("*.xctestrun") if p.is_file() and not p.is_symlink()]
        fresh = [p for p in runs if p.stat().st_mtime >= started - 2]
        if len(fresh) == 1:
            path = fresh[0]
            inputs.atomic_json(meta, dict(stamp=self.build_stamp, artifacts=self.artifacts,
                                         filename=path.name, sha256=inputs.file_sha(path)))
            return path
        if not fresh and self.artifacts:
            try:
                old = json.loads(meta.read_text())
                for path in runs:
                    if (old["filename"] == path.name and old["stamp"] == self.build_stamp and
                            old["artifacts"] == self.artifacts and old["sha256"] == inputs.file_sha(path)):
                        return path
            except (KeyError, TypeError, OSError, ValueError):
                pass
        return None

    def check_test_stamps(self, fatal):
        """The test run's log must say the test process is of this build."""
        log = self.logdir / ("%02d-%s.log" % (self.sequence, self.opts["mode"]))
        try:
            text = log.read_text(errors="replace")
        except OSError:
            text = ""
        lines = TEST_STAMP_LINE.findall(text)
        if not lines:
            message = "STALE_TEST_BINARY: the test run printed no JERREADER_TEST_STAMP line"
        elif any(found != self.build_stamp for found, _ in lines):
            message = "STALE_TEST_BINARY: the test process says %s, this run is %s" % (lines[0][0], self.build_stamp)
        elif self.opts["mode"] == "test" and any(app != self.build_stamp for _, app in lines):
            message = "STALE_TEST_BINARY: the app in the unit test says %s, this run is %s" % (lines[0][1], self.build_stamp)
        else:
            say("JERREADER_TEST_STAMP=%s matches this build (%d line%s)" % (lines[0][0], len(lines), "" if len(lines) == 1 else "s"))
            return
        if fatal:
            raise SafetyError(message)
        say("WARNING: " + message)

    def android_command(self):
        return ([str(ROOT / "gradlew")] + self.gradle_arguments()
                + ["-Pjerreader.buildStamp=" + (self.build_stamp or "local-check")]
                + (["--continue"] if self.opts["gradle_continue"] else [])
                + plans.android_tasks(self.opts))

    def android_build(self):
        variant = self.opts["android_variant"]
        packaging = self.opts["profile"] in ("device", "full", "release")
        stamp_file = ROOT / ANDROID_STAMP_FILE
        tools = self.selection["toolchain"]
        if packaging:
            before = inputs.snapshot(ROOT, ANDROID_STAMP_SOURCES)
            self.build_stamp = inputs.build_id(before, "android", variant, tools)
            say("JERREADER_BUILD_STAMP=" + self.build_stamp)
            stamp_file.unlink(missing_ok=True)
            stamp_file.with_suffix(".json").unlink(missing_ok=True)
        try:
            self.run("android", self.android_command())
        except PhaseFailure:
            if self.logdir:
                try:
                    import validation_report
                    validation_report.unit_evidence(ROOT, self.logdir, self.selection["selected"])
                except Exception as error:
                    say("WARNING: incomplete unit evidence: " + str(error))
            raise
        if self.logdir and any(t in self.selection["selected"] for t in plans.UNIT.values()):
            import validation_report
            try:
                evidence = validation_report.unit_evidence(ROOT, self.logdir, self.selection["selected"])
            except Exception as error:
                raise SafetyError("cannot read Gradle unit evidence: " + str(error)) from error
            if (not evidence or evidence["gaps"] or
                    any(c["status"] in ("failed", "error") for c in evidence["cases"]) or
                    any(not any(c["task"] == t and c["status"] == "passed" for c in evidence["cases"])
                        for t in plans.UNIT.values() if t in self.selection["selected"])):
                raise SafetyError("no usable Gradle unit results: " + str(evidence.get("gaps")))
        if not packaging:
            return
        if inputs.snapshot(ROOT, ANDROID_STAMP_SOURCES) != before:
            raise SafetyError("Android inputs changed during the build; refusing to publish a stamp")
        if self.logdir and inputs.snapshot(ROOT, plans.ANDROID_INPUTS) != self.files:
            raise SafetyError("validation scripts changed during Android build")
        self.artifacts = inputs.apk_hashes(stamp_file.parent, variant)
        record = dict(variant=variant, stamp=self.build_stamp, artifacts=self.artifacts,
                      profile=self.opts["profile"], run=self.logdir.name if self.logdir else None)
        inputs.atomic_json(stamp_file.with_suffix(".json"), record)
        stamp_file.write_text(self.build_stamp + "\n")
        say("verified APK manifest: " + str(stamp_file.with_suffix(".json")))

    def prepare_ios_project(self):
        self.ios_inputs = inputs.snapshot(ROOT, IOS_STAMP_SOURCES)
        self.project_root = inputs.prepare_ios_inputs(ROOT, self.data, self.ios_inputs)
        if self.project_root != ROOT:
            say("Xcode input copy verified: " + str(self.project_root))
            mirror = Path.home() / "Library/Caches/Jerreader/BackgroundBuild/worktree/.build"
            if inputs.seed_packages(ROOT, self.data, [mirror / "SafeDerivedData/SourcePackages"]):
                say("seeded the empty local package cache from matching SwiftPM revisions")

    def ios_stamp(self):
        if self.ios_inputs is not None and (inputs.snapshot(ROOT, IOS_STAMP_SOURCES) != self.ios_inputs or
                self.project_root != ROOT and inputs.snapshot(self.project_root, IOS_STAMP_SOURCES) != self.ios_inputs):
            raise SafetyError("iOS workspace or build copy changed during validation")
        lane = "simulator" if self.opts["mode"] in SIMULATOR_BUILDS else "device"
        return source_build_stamp(IOS_STAMP_SOURCES, lane=lane, config=self.opts["config"],
                                  tools=inputs.toolchain(ROOT, self.env, "ios"))

    def execute(self):
        mode = self.opts["mode"]
        if mode in ("android-test", "test", "ui-test"):
            verify_device_names(ROOT, named_device_tests(self.opts, self.env))
            device_requirements(self.opts, self.env)
        if mode in IOS_BUILDS:
            self.prepare_ios_project()
            self.build_stamp = self.ios_stamp()
            say("JERREADER_BUILD_STAMP=" + self.build_stamp)
        self.prepare_plan()
        if mode == "host-test":
            self.host_tests()
            self.finish_baseline()
        elif mode == "android":
            self.android_build()
            self.finish_baseline()
        elif mode == "android-test":
            # A quick compile never grants permission to test or distribute old APKs.
            try:
                record = inputs.verify_apks(ROOT / ANDROID_STAMP_FILE, inputs.snapshot(ROOT, ANDROID_STAMP_SOURCES),
                                            inputs.toolchain(ROOT, self.env, "android"),
                                            self.opts["android_scope"] == "startup" or self.opts["android_release_smoke"])
            except (OSError, KeyError, TypeError, ValueError) as error:
                raise SafetyError("STALE_TEST_BINARY: rebuild the requested APKs via safe_android_build.sh: "
                                  + str(error)) from error
            self.build_stamp = record["stamp"]
            self.artifacts = record["artifacts"]
            self.env["JERREADER_EXPECTED_BUILD_STAMP"] = self.build_stamp
            say("JERREADER_BUILD_STAMP=" + self.build_stamp)
            self.cooldown("before-android-emulator")
            self.run("android-device-tests", ["/usr/bin/python3", str(ROOT / "scripts/android_device_validation.py"),
                self.opts["destination"], str(self.logdir), self.opts["android_scope"]],
                timeout=self.android_stage_timeout())
            if (inputs.apk_hashes((ROOT / ANDROID_STAMP_FILE).parent, record["variant"]) != self.artifacts
                    or source_build_stamp(ANDROID_STAMP_SOURCES, lane="android", config=record["variant"],
                                          tools=inputs.toolchain(ROOT, self.env, "android")) != self.build_stamp):
                raise SafetyError("Android APKs or sources changed during the device run")
        elif mode in ("build", "analyze"):
            self.run(mode, self.common() + ["-destination", "generic/platform=iOS", mode])
            if self.ios_stamp() != self.build_stamp:
                raise SafetyError("iOS inputs changed during the build")
            if mode == "build":
                app = self.data / IOS_PRODUCTS / (self.opts["config"] + "-iphoneos") / "Jerreader.app"
                if bundle_stamp(app / "Info.plist") != self.build_stamp:
                    raise SafetyError("STALE_TEST_BINARY: generic app stamp does not match its inputs")
                self.artifacts = {"Jerreader.app": inputs.digest(inputs.snapshot(app, ["."]))}
        elif mode in SIMULATOR_BUILDS:
            # Compile once. Only test and ui-test may proceed to a device phase.
            compile_started = time.time()
            self.run("build-for-testing", self.test_build_command())
            if self.ios_stamp() != self.build_stamp:
                raise SafetyError("STALE_TEST_BINARY: iOS inputs changed during build-for-testing")
            self.check_built_stamps(compile_started)
            if mode == "build-for-testing":
                say("generic simulator build complete: app and both test bundles verified; no device started")
                return
            if self.kept_simulator and simulator_state(self.owned_simulator, self.env) != "Booted":
                say("the kept simulator is no longer booted; starting it the usual way")
                self.kept_simulator = False
                self.owned_simulator = None
                self.publish_pair()
            self.keepable = False
            if self.kept_simulator:
                # Nothing to boot and no boot surge to wait out. On a finished
                # boot bootstatus returns at once; on a broken guest it fails
                # this run, which then shuts the device down.
                self.run("simulator-ready", self.simctl("bootstatus", self.owned_simulator), timeout=180)
            else:
                self.cooldown("before-simulator-boot")
                self.preflight()  # Catch devices/foreign work started during compilation/cooldown.
                self.run("simulator-boot", self.simctl("boot", self.opts["udid"]), timeout=120)
                self.run("simulator-ready", self.simctl("bootstatus", self.owned_simulator, "-b"), timeout=180)
                self.cooldown("before-test-execution")
            if mode == "ui-test":
                # A device that held an earlier run keeps that run's UI-test runner; xcodebuild installs this
                # run's again. Only the runner is removed, never the app (and with it the app's data).
                subprocess.run(self.simctl("uninstall", self.owned_simulator, IOS_RUNNER_BUNDLE_ID), env=self.env,
                               stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=60, check=False)
                say("the UI-test runner of an earlier run was removed from " + self.owned_simulator + " (the app was left)")
            self.keepable = True
            # test-without-building takes this build's own xctestrun by absolute path (JERREADER_TEST_RUN=scheme
            # falls back to the scheme, as before).
            xctestrun = None if os.environ.get("JERREADER_TEST_RUN") == "scheme" else self.latest_xctestrun(compile_started)
            if xctestrun:
                say("xctestrun: " + str(xctestrun))
                run_args = [str(self.developer / "usr/bin/xcodebuild"), "-xctestrun", str(xctestrun),
                            *self.test_arguments()]
            else:
                run_args = self.common() + self.test_arguments()
            # The longest one test may run: 180 s, unless the command says so (at most 900).
            longest = os.environ.get("JERREADER_TEST_MAX_SECONDS", "180")
            if not longest.isdecimal() or not 60 <= int(longest) <= 900:
                raise SafetyError("JERREADER_TEST_MAX_SECONDS must be 60 to 900")
            try:
                self.run(mode, run_args + ["-destination", self.opts["destination"], "-destination-timeout", "30",
                    "-test-timeouts-enabled", "YES", "-default-test-execution-time-allowance", "120",
                    "-maximum-test-execution-time-allowance", longest,
                    "-collect-test-diagnostics", "never", "-resultBundlePath", str(self.logdir / (mode + ".xcresult")),
                    "test-without-building"], timeout=1800)
            except SafetyError:
                self.keepable = self.tests_started()
                self.check_test_stamps(fatal=False)
                raise
            self.check_test_stamps(fatal=True)
            if self.ios_stamp() != self.build_stamp:
                raise SafetyError("iOS inputs changed during test execution")
            report = json.loads(read(["/usr/bin/xcrun", "xcresulttool", "get", "test-results", "summary",
                                      "--path", str(self.logdir / (mode + ".xcresult")), "--compact"], self.env))
            (self.logdir / "test-summary.json").write_text(json.dumps(report, indent=2) + "\n")
            verify_test_report(report)
            say("XCTest: %s passed, %s skipped, %s failed" %
                (report["passedTests"], report["skippedTests"], report["failedTests"]))

    @staticmethod
    def host_catalog():
        learning = "Jerreader/Features/Learning/"
        suites = [
            ("translation-watchdog", ["StandaloneTranslationWatchdog"], "test_translation_watchdog"),
            ("learning-features", ["WordReviewState", "SentencePractice", "ReadingActivity"], "test_learning_features"),
            ("offline-dictionary", ["OfflineDictionaryPackage"], "test_offline_dictionary"),
            ("japanese-chinese-lexicon", ["JapaneseChineseLexicon"], "test_japanese_chinese_lexicon"),
            # The bundled ECDICT and JMdict files in shared/dictionaries/ (2.2.3),
            # the same cases as Android's bundled dictionary test.
            ("bundled-dictionary", ["BundledDictionary"], "test_bundled_dictionary"),
        ]
        suites = [(name, [learning + source + ".swift" for source in sources], harness)
                  for name, sources, harness in suites]
        # 2.10.0 (R3 batch 2): the bundled dictionary now carries ECDICT's exam tags (ExamTags.swift).
        suites = [(name, sources + ["Jerreader/Core/Services/ExamTags.swift"] if name == "bundled-dictionary" else sources, harness)
                  for name, sources, harness in suites]
        suites.append(("storefront", ["Jerreader/App/StoreTokens.swift", "Jerreader/App/StoreLayout.swift",
                                      "Jerreader/App/StoreTitlePaths.swift", "Jerreader/App/HomeDesk.swift",
                                      "Jerreader/App/SpineArt.swift"],
                       "test_storefront"))
        suites.append(("model-catalog", ["Jerreader/Data/Services/AIModelCatalogService.swift"], "test_model_catalog"))
        suites.append(("ai-providers", ["Jerreader/Core/Models/LanguageCode.swift",
                                        "Jerreader/Core/Models/TranslationPreferences.swift",
                                        "Jerreader/Core/Models/AIProviderSettings.swift"], "test_ai_providers"))
        # Sign in with ChatGPT; the loopback listener runs for real on 127.0.0.1, nothing leaves the Mac.
        suites.append(("chatgpt-plan", ["Jerreader/Data/Services/ChatGPTPlan.swift",
                                        "Jerreader/Data/Services/ChatGPTPlanLoopback.swift",
                                        "Jerreader/Core/Services/AIUsage.swift"], "test_chatgpt_plan"))
        # Same cases as the Android ParityFixturesTest, read from shared/parity/.
        suites.append(("parity-fixtures", ["Jerreader/Features/Library/QuotationColumns.swift",
                                           "Jerreader/Core/Services/LearningLoop.swift",
                                           "Jerreader/Core/Services/QuizQuality.swift",
                                           "Jerreader/Core/Services/JerreaderStrictJSON.swift",
                                           learning + "WordReviewState.swift", learning + "SentencePractice.swift",
                                           "Jerreader/Data/Services/LibraryBackupPruner.swift",
                                           "Jerreader/Core/Models/LanguageCode.swift",
                                           learning + "ReadingCompanion.swift",
                                           "Jerreader/Core/Services/ReadingLens.swift",
                                           "Jerreader/Core/Services/ReadingActions.swift",
                                           learning + "ReadingProgressHints.swift",
                                           learning + "WordEncounterRules.swift"], "test_parity_fixtures"))
        # Comic text (2.2.0): locating, crops and text rules, and MOBI/AZW3 page
        # images, against shared/parity/manga_text.json and mobi_comic.json.
        suites.append(("manga-text", ["Jerreader/Features/Reader/MangaTextGeometry.swift",
                                      "Jerreader/Features/Reader/MangaTextPolicy.swift",
                                      "Jerreader/Data/Services/MobiComicExtractor.swift"], "test_manga_text"))
        # The comic reader on drawn pages with a scripted recognizer (2.2.3): the
        # fullest crop, line-by-line reading, partial readings, the window read
        # before a page is analysed, and word/line selection.
        suites.append(("manga-reader", ["Jerreader/Features/Reader/MangaTextGeometry.swift",
                                        "Jerreader/Features/Reader/MangaTextPolicy.swift",
                                        "Jerreader/Features/Reader/MangaTextReader.swift"], "test_manga_reader"))
        # Ruby-aware selection tiles: the reader's JavaScript runs in JavaScriptCore
        # against shared/parity/selection_tiles.json, the same cases as Android.
        suites.append(("selection-tiles", ["Jerreader/Features/Reader/ReaderSelectionTileScript.swift"],
                       "test_selection_tiles"))
        # One outline per selection (2.5.0): the page script's jerreaderSelectionOutline in
        # JavaScriptCore and ReaderSelectionOutline.swift against shared/parity/selection_outline.json,
        # the same cases Android's SelectionOutlineParityTest runs.
        suites.append(("selection-outline", ["Jerreader/Features/Reader/ReaderSelectionTileScript.swift",
                                             "Jerreader/Features/Reader/ReaderSelectionOutline.swift"],
                       "test_selection_outline"))
        # Whole-page comic translation (2.5.0): the numbered-line request, batching and
        # streaming parser against shared/parity/page_translation_protocol.json, the same
        # cases as Android's PageTranslationProtocolParityTest.
        suites.append(("page-translation-protocol", ["Jerreader/Core/Models/LanguageCode.swift",
                                                     "Jerreader/Core/Models/ServiceError.swift",
                                                     "Jerreader/Core/Services/ReadingLens.swift",
                                                     "Jerreader/Core/Services/ReadingActions.swift",
                                                     learning + "ReadingCompanion.swift",
                                                     "Jerreader/Core/Services/MangaPageTranslationProtocol.swift"],
                       "test_page_translation_protocol"))
        # Whole-page comic translation (2.5.0): erasing a balloon's text and setting the
        # translation in its shape, against shared/parity/manga_erase.json and
        # manga_typeset.json, the same cases as Android's MangaPageRenderParityTest.
        suites.append(("manga-page-render", ["Jerreader/Features/Reader/MangaPageEraser.swift",
                                             "Jerreader/Features/Reader/MangaPageTypesetter.swift"],
                       "test_manga_page_render"))
        # Screenshot comics (2.6.0): sorting, crops, duplicates, blank pictures, overlaps
        # and vertical-strip pages against shared/parity/screenshot_comic.json, the same
        # cases as Android's ScreenshotComicParityTest.
        suites.append(("screenshot-comic", ["Jerreader/Data/Services/ScreenshotComicRules.swift"],
                       "test_screenshot_comic"))
        # AI usage counting (2.9.0): the usage of each wire format (a body and a stream, the
        # ChatGPT plan's too), the chat stream option, the estimate and the DeepSeek balance
        # against shared/parity/ai_usage.json, the same cases as Android's parity test.
        suites.append(("ai-usage", ["Jerreader/Core/Models/LanguageCode.swift",
                                    "Jerreader/Core/Models/ServiceError.swift",
                                    "Jerreader/Core/Models/TranslationResult.swift",
                                    "Jerreader/Core/Models/TranslationPreferences.swift",
                                    "Jerreader/Core/Models/AIProviderSettings.swift",
                                    "Jerreader/Core/Services/ReadingLens.swift",
                                    "Jerreader/Core/Services/ReadingActions.swift",
                                    "Jerreader/Core/Services/TranslationService.swift",
                                    "Jerreader/Core/Services/ContextExplanationService.swift",
                                    learning + "ReadingCompanion.swift",
                                    "Jerreader/Core/Services/AIUsage.swift",
                                    "Jerreader/Core/Services/AIUsageRules.swift",
                                    "Jerreader/Data/Services/AIStreaming.swift",
                                    "Jerreader/Data/Services/ChatGPTPlan.swift",
                                    "Jerreader/Data/Services/ChatGPTPlanLoopback.swift"],
                       "test_ai_usage"))
        # 拍照导入 settings and cloud suggestion (2.10.0): the two switches, the request to the
        # picture model (scripted network), the local check of the four corners, the shrinking.
        suites.append(("photo-scan-cloud", ["Jerreader/Core/Models/LanguageCode.swift",
                                            "Jerreader/Core/Models/ServiceError.swift",
                                            "Jerreader/Core/Models/TranslationResult.swift",
                                            "Jerreader/Core/Models/TranslationPreferences.swift",
                                            "Jerreader/Core/Models/AIProviderSettings.swift",
                                            "Jerreader/Core/Services/ReadingLens.swift",
                                            "Jerreader/Core/Services/ReadingActions.swift",
                                            "Jerreader/Core/Services/TranslationService.swift",
                                            "Jerreader/Core/Services/ContextExplanationService.swift",
                                            learning + "ReadingCompanion.swift",
                                            "Jerreader/Core/Services/AIUsage.swift",
                                            "Jerreader/Core/Services/AIUsageRules.swift",
                                            "Jerreader/Data/Services/AIStreaming.swift",
                                            "Jerreader/Data/Services/ChatGPTPlan.swift",
                                            "Jerreader/Data/Services/ChatGPTPlanLoopback.swift",
                                            "Jerreader/Core/Services/MangaPageTranslationProtocol.swift",
                                            "scripts/photo_scan_cloud_stubs.swift",
                                            "Jerreader/Data/Services/BackendTranslationService.swift",
                                            "Jerreader/Data/Services/ComicVisionAIService.swift",
                                            "Jerreader/Core/Services/PhotoScanSettings.swift",
                                            "Jerreader/Data/Services/PhotoScan/PhotoScanCloudAssist.swift"],
                       "test_photo_scan_cloud"))
        # Reader window rules (2.10.0): where the floating window goes and what one tap does,
        # against shared/parity/reader_window_placement.json and reader_tap_arbitration.json,
        # the same cases as Android's ReaderWindowParityTest.
        suites.append(("reader-window", ["Jerreader/Features/Reader/ReaderWindowPlacement.swift",
                                         "Jerreader/Features/Reader/ReaderTapArbitration.swift"],
                       "test_reader_window"))
        # The chapter ruler (3.0.0 SPEC 9.6), against shared/parity/reader_ruler.json.
        suites.append(("reader-ruler", ["Jerreader/Features/Reader/ReaderRuler.swift"], "test_reader_ruler"))
        # Tags typed into the batch organizer or the book editor (2.10.0): the four separators,
        # the same ones Android's batch organizer splits on.
        suites.append(("book-tags", ["Jerreader/Core/Services/BookTagInput.swift"], "test_book_tags"))
        # Photo scan core (2.10.0): the reference core's 15 files and PhotoScanBatch against the fixtures in
        # shared/parity/scan/ (the same ones the Android port's tests read). Pixel work, so these suites are
        # compiled with -O and may run longer (a debug build is about 270 times slower).
        scan_core_dir = ROOT / "Jerreader/Data/Services/PhotoScan/Core"
        scan_core = sorted(str(path.relative_to(ROOT)) for path in scan_core_dir.glob("*.swift"))
        suites.append(("scan-core", scan_core + ["Jerreader/Data/Services/PhotoScan/PhotoScanBatch.swift"], "test_scan_core"))
        # The photo-scan session on a Mac (2.10.0): the files PhotoScanSession stands on, the Core ML model and the
        # fixtures as stand-in photos; the recognizer is a stub, the checks are about the plumbing.
        scan_app = ["Jerreader/Data/Services/PhotoScan/" + name + ".swift" for name in (
            "PhotoScanBatch", "PhotoScanEngine", "PhotoScanFlattenModel", "PhotoScanImageIO", "PhotoScanModels",
            "PhotoScanSendable", "PhotoScanSession", "PhotoScanTextRecognizer")]
        suites.append(("photo-scan", scan_core + scan_app, "test_photo_scan"))
        # Photo scan frame page (2.10.0): the geometry of 调整边框 (convex, the 5 % rule, dragging a
        # corner or an edge, the magnifier's place), pure points with no interface.
        suites.append(("photo-scan-frame", ["Jerreader/Features/Library/PhotoScanFrameGeometry.swift"],
                       "test_photo_scan_frame"))
        # 2.10.0 R3: FSRS, the structured-call flow and the word-alignment prompts over their
        # shared/parity fixtures (the tests of prework/r3-swift behind an XCTest stand-in), and the
        # rules and backup shape of the learning foundation.
        suites.append(("r3-logic", ["Jerreader/Core/Services/JerreaderFSRS.swift",
                                    "Jerreader/Core/Services/JerreaderStrictJSON.swift",
                                    "Jerreader/Core/Services/JerreaderStructuredCall.swift",
                                    "Jerreader/Core/Services/JerreaderWordAlignment.swift",
                                    "scripts/r3_logic/R3XCTestShim.swift", "scripts/r3_logic/FixtureLoader.swift",
                                    "scripts/r3_logic/FSRSParityTests.swift",
                                    "scripts/r3_logic/StructuredCallParityTests.swift",
                                    "scripts/r3_logic/WindowWordAlignmentParityTests.swift"], "test_r3_logic"))
        # 2.10.0 R3 batch 2: the prompts, validators and planner of 整理、备题、分级 (the system sentences are compared with
        # Android's Kotlin file), 主动度, English exam levels, the JLPT list and its pinned hash, the reminder times, the
        # limits, the FSRS conversion of old records, and the structured-call flow over the real validators.
        suites.append(("learning-tasks", ["Jerreader/Core/Services/QuizQuality.swift", "Jerreader/Core/Services/QuizAuthor.swift",
                                          "Jerreader/Core/Services/LearningTaskLogic.swift",
                                          "Jerreader/Core/Services/ExamTags.swift",
                                          "Jerreader/Core/Services/LearningFoundationRules.swift",
                                          "Jerreader/Core/Services/JerreaderFSRS.swift",
                                          "Jerreader/Core/Services/JerreaderStrictJSON.swift",
                                          "Jerreader/Core/Services/JerreaderStructuredCall.swift"],
                       "test_learning_tasks"))
        suites.append(("learning-foundation", ["Jerreader/Core/Services/LearningFoundationRules.swift",
                                               "Jerreader/Data/Services/LibraryBackupLearningRecords.swift"],
                       "test_learning_foundation"))
        # 2.10.0 R3 learning UI: level labels, answer judging and grading, the weakest point, the Today-card rules,
        # the settings copy, the privacy facts, the sense-follow rules and the quiz scope.
        suites.append(("learning-ui-logic", ["Jerreader/Core/Services/LearningUIRules.swift",
                                             "Jerreader/Core/Services/QuizScope.swift",
                                             "Jerreader/Core/Services/QuizQuality.swift", "Jerreader/Core/Services/QuizAuthor.swift",
                                          "Jerreader/Core/Services/LearningTaskLogic.swift",
                                             "Jerreader/Core/Services/ExamTags.swift",
                                             "Jerreader/Core/Services/LearningFoundationRules.swift",
                                             "Jerreader/Core/Services/JerreaderFSRS.swift",
                                             "Jerreader/Core/Services/JerreaderStrictJSON.swift",
                                             "Jerreader/Core/Services/JerreaderStructuredCall.swift"],
                       "test_learning_ui_logic"))
        # 2.10.0 R3: the tap-word segmentation over shared/parity/tap_word_units.json, every case equal to
        # tap_word_units_reference.json (segment.py's output); also the data files' sha256, the timing per tap and the
        # reader's present NLTokenizer path on the same taps (accuracy only). Built with -O so the timing means something.
        suites.append(("tap-words", ["Jerreader/Features/Reader/TapWordSegmenter.swift",
                                     "Jerreader/Core/Models/LanguageCode.swift",
                                     "Jerreader/Features/Reader/ReaderSentenceSegmentation.swift",
                                     "scripts/r3_logic/FixtureLoader.swift"],
                       "test_tap_words"))
        return suites

    def host_tests(self):
        sdk = read(["/usr/bin/xcrun", "--sdk", "macosx", "--show-sdk-path"], self.env)
        compiler = read(["/usr/bin/xcrun", "--sdk", "macosx", "--find", "swiftc"], self.env)
        tool = Path(compiler).stat()
        out = self.data / "SafeHostTests"
        out.mkdir(parents=True, exist_ok=True, mode=0o700)
        optimized = {"scan-core", "photo-scan", "tap-words"}
        for name, sources, harness in self.host_catalog():
            if name not in self.selection["selected"]:
                continue
            binary = out / name
            files = [*sources, "scripts/" + harness + ".swift"]
            command = ["/usr/bin/xcrun", "--sdk", "macosx", "swiftc", "-j", self.opts["jobs"],
                       "-parse-as-library", "-sdk", sdk, "-target", os.uname().machine + "-apple-macosx13.0",
                       *(["-O"] if name in optimized else []), *files, "-o", str(binary)]
            # Cache only the compiler output. Runtime fixtures and assertions are always read again.
            key = inputs.digest([2, command, self.selection["toolchain"], compiler, tool.st_size, tool.st_mtime_ns,
                                 {path: self.files[path] for path in files}])
            if not self.opts["no_cache"] and inputs.binary_reusable(binary, key):
                self.cache_hits.append(name)
                say("compiler cache hit: " + name + " (running assertions)")
            else:
                meta = binary.with_suffix(".json")
                meta.unlink(missing_ok=True)
                if binary.is_symlink():
                    raise SafetyError("refusing a symlink as compiler output")
                self.run(name + "-compile", command, timeout=600 if name in optimized else 300)
                if inputs.snapshot(ROOT, files) != {path: self.files[path] for path in files}:
                    raise SafetyError("host inputs changed while compiling " + name)
                inputs.atomic_json(meta, {"key": key, "sha256": inputs.file_sha(binary)})
            self.run(name, [str(binary)], timeout=600 if name in optimized else 120)
            self.executed_suites.append(name)
        if set(self.executed_suites) != set(self.selection["selected"]):
            raise SafetyError("incomplete host suite selection")

    def shutdown_owned(self):
        if self.owned_simulator:
            say("shutting down only this run's simulator: " + self.owned_simulator)
            # Cleanup must run even when health is unsafe; it may only reduce work.
            result = subprocess.run(self.simctl("shutdown", self.owned_simulator), env=self.env,
                                    stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=30)
            if result.returncode != 0:
                # Boot may have failed before starting a device, or XCTest may
                # already have stopped it. Do not mask the original failure.
                if not any(d["udid"].upper() == self.owned_simulator and d["state"] == "Shutdown"
                           for d in self.devices()):
                    raise SafetyError("could not shut down this run's simulator: " + self.owned_simulator)
            self.owned_simulator = None


def main(argv):
    if argv in (["--help"], ["-h"], ["help"]):
        say("doctor | host-test [--suites a,b | --changed] | build | analyze | build-for-testing | test | ui-test")
        say("safe_android_build.sh compile | fast [app|shared [--tests package.Class] | --changed] | device | full | release | test")
        say("--plan previews a selection without starting a build. See docs/FAST_VALIDATION.md")
        return 0
    if argv[:1] == ["_reap-simulator"]:
        # Internal: started detached by release_simulator, never by hand.
        try:
            if len(argv) != 3 or not UDID_PATTERN.fullmatch(argv[1]):
                raise ValueError()
            return reap_simulator(argv[1].upper(), float(argv[2]))
        except ValueError:
            return 2
    supervisor = None
    outcome = "safety-stopped"
    reason = None
    try:
        opts = options(argv, os.environ)
        if opts["paired"]:
            say("paired devices: monitored Jerreader Apple lane + two-core Android 5580")
        if opts["paired_screenreader"]:
            say("Single-command exception: also allow one exact Screenreader QA 251 New; "
                "verify name, ID and complete inventory at every poll")
        if opts["allow_high_load"]:
            say("explicit session exception: the settle wait between simulator/emulator phases ignores load; serial lock and other checks remain active")
        if opts["allow_screenreader"]:
            say("Single-command exception: one Screenreader simulator and identified Screenreader work only; "
                "inventory every 5s; no Jerreader pairing")
        if opts["allow_moji"]:
            say("Single-command exception: Moji iPhone 17 Pro or Moji_API36 port 5590, never both; "
                "inventory every poll; no Screenreader or Jerreader pairing")
        if opts["allow_external_compile"]:
            say("Apple test: other projects' Swift/Xcode compilation allowed for this command only; "
                "Gradle, other emulators and unapproved external devices or tests remain conflicts (inventory every 5s)")
        if opts["allow_external_activity"]:
            say("explicit session exception: unrelated builds/devices do not block this command; own jobs remain serial and cleanup only owns descendants/selected device")
        if Path.cwd().resolve() != ROOT or not (ROOT / "Jerreader.xcodeproj/project.pbxproj").is_file():
            raise SafetyError("run from the repository root with a valid Jerreader.xcodeproj/project.pbxproj")
        read(["/usr/bin/plutil", "-lint", str(ROOT / "Jerreader.xcodeproj/project.pbxproj")])
        developer = Path(os.environ.get("DEVELOPER_DIR") or read(["/usr/bin/xcode-select", "-p"]))
        if not os.access(developer / "usr/bin/xcodebuild", os.X_OK) or not (developer / "Platforms/iPhoneOS.platform").is_dir():
            if opts["mode"] not in ("android", "android-test"):
                raise SafetyError("set DEVELOPER_DIR to a full Xcode Contents/Developer; global xcode-select is unchanged")
            developer = None
        env = dict(os.environ)
        if developer:
            env["DEVELOPER_DIR"] = str(developer)
        if opts["mode"] in ("android", "android-test"):
            env.update(LANG="en_US.UTF-8", LC_ALL="en_US.UTF-8")
            bundled_java = ROOT / ".tools/jdk17/Contents/Home"
            if not env.get("JAVA_HOME") and (bundled_java / "bin/java").is_file():
                env["JAVA_HOME"] = str(bundled_java)
        env.pop("SDKROOT", None)
        supervisor = Supervisor(opts, developer, env)
        say("validation root: " + str(supervisor.data))
        checked = named_device_tests(opts, env)
        if checked and not opts["dry"]:
            verify_device_names(ROOT, checked)
            from device_regression import recommendations
            platform = "android" if opts["mode"] == "android-test" else "ios"
            for msg in recommendations(supervisor.data / "SafeValidationLogs", platform, checked, env):
                say(msg)
        if opts["preview"]:
            supervisor.prepare_plan()
            if opts["mode"] == "android":
                if opts["profile"] in ("device", "full", "release"):
                    supervisor.build_stamp = source_build_stamp(ANDROID_STAMP_SOURCES, lane="android",
                            config=opts["android_variant"], tools=supervisor.selection["toolchain"])
                say("planned: " + shlex.join(supervisor.android_command()))
            elif opts["mode"] in IOS_BUILDS:
                if supervisor.data != ROOT / ".build":
                    supervisor.project_root = supervisor.data / "SafeIOSInputs"
                testing = opts["mode"] in ("test", "ui-test")
                if opts["mode"] == "build-for-testing":
                    say("planned (build only): " + shlex.join(supervisor.test_build_command()))
                else:
                    say("base: " + shlex.join(supervisor.common() + (supervisor.test_arguments() if testing else [])))
                if testing:
                    say("other targets and unselected methods are deferred; actual use requires explicit simulator approval")
            elif opts["mode"] == "android-test":
                say("device selection: " + opts["android_scope"] + " " + ",".join(checked))
                say("unselected tasks are deferred; actual use requires explicit simulator approval")
            say("preview only; no build, tests or simulator started")
            return 0
        if opts["mode"] == "doctor" or opts["dry"]:
            with validation_lock():
                lease = read_simulator_lease()
                if lease and time.time() <= lease["expires"] + SIMULATOR_KEEP_GRACE:
                    # Report only; the next real run reuses it or shuts it down.
                    supervisor.owned_simulator = lease["udid"]
                    say("a simulator kept by the previous test run may still be booted: " + lease["udid"])
                pending = supervisor.admission("doctor")
                say(("would queue: " + pending if pending else "ready for serial execution") + ": " + json.dumps(supervisor.latest))
                say("mode=" + opts["mode"] + "; jobs=" + opts["jobs"] + "; no build or simulator was started")
                if opts["dry"]:
                    supervisor.prepare_plan()
                if opts["dry"] and opts["mode"] in IOS_BUILDS:
                    say("base command: " + shlex.join(supervisor.common()))
                return 0
        if opts["mode"] == "android-test":
            inputs.device_tools(ROOT, env)  # Resolve before entering a potentially long queue.
        if opts["mode"] in ("android-test", "test", "ui-test"):
            device_requirements(opts, env)
        supervisor.logdir = inputs.run_directory(ROOT, supervisor.data, datetime.datetime.now().strftime("%Y%m%d-%H%M%S-"))
        if opts["pin"]:
            (supervisor.logdir / ".dev-gc-keep").touch()
        space = shutil.disk_usage(supervisor.data).free / (1024 ** 3)
        kind = opts["mode"] + "-" + (opts["profile"] if opts["mode"] == "android" else opts["config"])
        previous = supervisor.data / "capacity" / (kind + ".json")
        supervisor.capacity = dict(start_gib=round(space, 2), floor_gib=12)
        try:
            drop = float(json.loads(previous.read_text())["observed_drop_gib"])
            supervisor.capacity["last_drop_gib"] = drop
        except (KeyError, OSError, TypeError, ValueError):
            drop = None
        say("free %.1f GiB; safety floor 12 GiB; last observed decrease for %s: %s" %
            (space, kind, "unknown" if drop is None else "%.2f GiB" % drop))
        supervisor.version = inputs.project_version(ROOT, opts["mode"].startswith("android"))
        supervisor.register_pending()
        with supervisor.lane_lock(wait=True):
            supervisor.host_wait = round(time.monotonic() - supervisor.started, 3)
            supervisor.check_pending()
            keep = False
            try:
                supervisor.claim_kept_simulator()
                supervisor.wait_for_turn("preflight")
                supervisor.preflight()
                supervisor.execute()
                if checked:
                    import validation_report
                    missing = validation_report.missing_selectors(supervisor.logdir, checked)
                    if missing:
                        raise PhaseFailure("incomplete named device tests: " + ", ".join(missing))
                outcome = "passed"
                keep = True
            except PhaseFailure:
                # Failing tests or a compile error: the next run is the fix, so
                # a healthy device stays up for it.
                keep = True
                raise
            finally:
                # Keep the host lock until child processes are stopped and our
                # device is shut down or handed to the next test run.
                with finish_cleanup():
                    supervisor.release_simulator(keep)
        return 0
    except Superseded as error:
        outcome = "superseded"
        reason = str(error)
        say("DEFERRED: " + reason)
        return 3
    except PhaseFailure as error:
        outcome = "phase-failed"
        reason = str(error)
        say("FAIL: " + reason)
        return 1
    except QueueTimeout as error:
        outcome = "queue-timeout"
        reason = str(error)
        say("QUEUE: " + reason)
        return 2
    except (SafetyError, OSError, subprocess.SubprocessError, ValueError, KeyError) as error:
        outcome = "safety-stopped"
        reason = str(error)
        say("STOP: " + reason)
        return 1
    except KeyboardInterrupt:
        outcome = "interrupted"
        reason = "interrupted; no retry"
        say("STOP: " + reason)
        return 130
    finally:
        if supervisor and supervisor.logdir:
            summary = dict(mode=supervisor.opts["mode"], outcome=outcome, version=supervisor.version,
                           reason=reason, last_health=supervisor.latest,
                           allow_high_load=supervisor.opts["allow_high_load"],
                           allow_external_activity=supervisor.opts["allow_external_activity"],
                           allow_screenreader=supervisor.opts["allow_screenreader"],
                           paired_screenreader=supervisor.opts["paired_screenreader"],
                           allow_moji=supervisor.opts["allow_moji"],
                           allow_external_compile=supervisor.opts["allow_external_compile"],
                           paired_devices=opts["paired"], lock="android-device" if supervisor.paired_android else "host",
                           jobs=supervisor.opts["jobs"],
                           simulator_reused=supervisor.kept_simulator,
                           simulator_left_booted=supervisor.left_booted,
                           build_stamp=supervisor.build_stamp, run=supervisor.logdir.name,
                           elapsed=round(time.monotonic() - supervisor.started, 3),
                           host_lock_seconds=supervisor.host_wait,
                           queue=supervisor.queue_events, phases=supervisor.timings,
                           host_compiler_hits=supervisor.cache_hits, host_passed=supervisor.executed_suites,
                           plan=supervisor.selection, artifacts=supervisor.artifacts,
                           profile=opts["profile"] if opts["mode"] == "android" else None,
                           target=opts["destination"], configuration=opts["config"],
                           filters=opts["filters"] if opts["mode"] in ("test", "ui-test") else [],
                           android_scope=opts["android_scope"] if opts["mode"] == "android-test" else None,
                           android_classes=named_device_tests(opts, env) if opts["android_scope"] == "classes" else [],
                           fixture=env.get("JERREADER_DEVICE_FIXTURE"),
                           private_inputs=private_inputs(env, named_device_tests(opts, env)),
                           data_root=str(supervisor.data), capacity=supervisor.capacity,
                           ios_inputs=inputs.digest(supervisor.ios_inputs) if supervisor.ios_inputs else None)
            inputs.atomic_json(supervisor.logdir / "summary.json", summary)
            say("summary: " + str(supervisor.logdir / "summary.json"))
            try:
                import validation_report
                report = validation_report.record(supervisor.logdir)
                say("report: %s (evidence: %s)" % (supervisor.logdir / "report.md", report["evidence"]))
                if outcome == "passed" and report["disk_min_gib"] is not None:
                    inputs.atomic_json(previous, {"observed_drop_gib": round(max(0, space - report["disk_min_gib"]), 2)})
            except Exception as error:
                say("WARNING: report incomplete; keep raw logs: " + str(error))


def interrupt(signum, frame):
    raise KeyboardInterrupt()


if __name__ == "__main__":
    for sig in (signal.SIGINT, signal.SIGTERM, signal.SIGHUP):
        signal.signal(sig, interrupt)
    sys.exit(main(sys.argv[1:]))
