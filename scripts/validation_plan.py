"""Conservative selection for quick checks. Full verification is always explicit."""
import json
from pathlib import Path
import re

from validation_inputs import IOS, ANDROID, snapshot, digest, atomic_json

SCRIPT_INPUTS = ("scripts", "AGENTS.md")
HOST_EXTRA = ("shared/src/commonMain/kotlin/com/jerreader/shared/ai/LearningTasks.kt",
              "shared/src/commonMain/kotlin/com/jerreader/shared/ai/StructuredCall.kt",
              "androidApp/src/main/assets/jlpt_levels.tsv")
HOST_INPUTS = (*IOS, *HOST_EXTRA, *SCRIPT_INPUTS)
ANDROID_INPUTS = (*ANDROID, *SCRIPT_INPUTS)
PROFILES = ("compile", "fast", "device", "full", "release")
UNIT = {"shared": ":shared:testAndroidHostTest", "app": ":androidApp:testDebugUnitTest"}
APKS = [":androidApp:assembleDebug", ":androidApp:assembleDebugAndroidTest"]
FULL = [*UNIT.values(), ":androidApp:lintDebug", *APKS]


def parse(argv, env):
    """Only validated options reach Gradle or a host test. No arbitrary arguments."""
    mode = argv[0] if argv else "build"
    tail = list(argv[1:])
    profile = "release" if env.get("JERREADER_ANDROID_PACKAGE_VARIANT") == "release" else "full"
    if mode == "android" and tail and tail[0] in PROFILES:
        profile = tail.pop(0)
        if "JERREADER_ANDROID_PACKAGE_VARIANT" in env and (
                (profile == "release") != (env["JERREADER_ANDROID_PACKAGE_VARIANT"] == "release")):
            raise ValueError("conflicting Android profile and package variant")
    fast = mode == "android" and profile == "fast"
    module = "both"
    if fast and tail and tail[0] in ("app", "shared", "both"):
        module = tail.pop(0)
    choices = {}
    while tail:
        flag = tail.pop(0)
        if flag in choices:
            raise ValueError("duplicate argument " + flag)
        if flag in ("--plan", "--no-cache", "--changed"):
            if flag == "--changed" and not (fast or mode == "host-test"):
                raise ValueError("--changed is only available for host-test and android fast")
            if flag == "--no-cache" and mode not in ("host-test", "build", "analyze", "test", "ui-test", "android"):
                raise ValueError("unsupported --no-cache")
            choices[flag] = True
        elif flag in ("--tests", "--suites") and tail:
            choices[flag] = tail.pop(0)
        else:
            raise ValueError("unknown or incomplete argument " + flag)
    names = choices.get("--suites", env.get("JERREADER_HOST_SUITES"))
    if "--suites" in choices and "JERREADER_HOST_SUITES" in env:
        raise ValueError("choose --suites or JERREADER_HOST_SUITES")
    if names is not None and (mode != "host-test" or not re.fullmatch(r"[a-z0-9-]+(?:,[a-z0-9-]+)*", names)):
        raise ValueError("host-test requires a nonempty list of suite names")
    tests = choices.get("--tests")
    if tests is not None and (not fast or module == "both" or
                              not re.fullmatch(r"[A-Za-z_][\w]*(?:\.[A-Za-z_][\w]*)+", tests, re.ASCII)):
        raise ValueError("--tests requires fast app/shared and one fully qualified class or method")
    if "--changed" in choices and (names or tests or module != "both"):
        raise ValueError("do not combine --changed with explicit filters")
    flags = {}
    for opt, var, default in (("pin", "JERREADER_KEEP_EVIDENCE", False),
                              ("config_cache", "JERREADER_GRADLE_CONFIG_CACHE", profile in ("fast", "compile")),
                              ("xcode_cache", "JERREADER_XCODE_CACHE", False),
                              ("coalesce", "JERREADER_COALESCE", False)):
        raw = env.get(var, "1" if default else "0")
        if raw not in ("0", "1"):
            raise ValueError(var + " must be 0 or 1")
        flags[opt] = raw == "1"
    return dict(profile=profile, module=module, unit_filter=tests, suites=names.split(",") if names else [],
                changed="--changed" in choices, no_cache="--no-cache" in choices, preview="--plan" in choices,
                **flags)


def android_tasks(opts):
    profile = "release" if opts["android_variant"] == "release" else opts["profile"]
    if profile == "compile":
        return [":shared:compileAndroidMain", ":androidApp:compileDebugKotlin"]
    if profile == "fast":
        module = opts["module"]
        args = list(UNIT.values()) if module == "both" else [UNIT[module]]
        if opts["unit_filter"]:
            args += ["--tests", opts["unit_filter"]]
        return args
    if profile == "device":
        return list(APKS)
    if profile == "release":
        return FULL + [":androidApp:lintRelease", ":androidApp:assembleRelease"]
    if profile == "full":
        return list(FULL)
    raise ValueError("unsupported validation profile")


def changed_files(baseline, files, tools):
    try:
        previous = json.loads(baseline.read_text())
        if previous["version"] != 1 or previous["tools"] != tools:
            return None
        old = previous["files"]
        if not isinstance(old, dict) or previous["digest"] != digest(old):
            return None
        return sorted(k for k in set(old) | set(files) if old.get(k) != files.get(k))
    except (OSError, ValueError, TypeError, KeyError):
        return None


def save_baseline(path, files, tools):
    atomic_json(path, dict(version=1, tools=tools, files=files, digest=digest(files)))


def host_selection(catalog, changed, explicit=()):
    names = [name for name, _, _ in catalog]
    if explicit:
        unknown = set(explicit) - set(names)
        if unknown:
            raise ValueError("Unknown host suite: " + ", ".join(sorted(unknown)))
        return list(dict.fromkeys(explicit)), "手动指定套件"
    if not changed:
        return names, "无可用完整基线或未发现变化，保留整套检查"
    selected = set()
    for path in changed:
        matches = {name for name, sources, harness in catalog
                   if path in sources or path == "scripts/" + harness + ".swift"}
        if path in HOST_EXTRA:
            matches.add("learning-tasks")
        if path.startswith("shared/dictionaries/"):
            matches.update(("bundled-dictionary", "japanese-chinese-lexicon"))
        if path.startswith("shared/data/Storefront/"):
            matches.add("storefront")
        elif path.startswith("shared/data/"):
            matches.update(("learning-tasks", "tap-words", "learning-foundation"))
        if path.startswith("shared/parity/"):
            # A fixture can be read indirectly via a loader. Run all consumers
            # until a reviewed, exhaustive per-resource map is available.
            return names, "共享规则变化，需要两端对照测试"
        if not matches:
            return names, "存在未映射的输入，回退全套主机测试 " + path
        selected.update(matches)
    return [name for name in names if name in selected], "按源文件、测试驱动和运行时输入匹配"


def android_selection(changed):
    if not changed:
        return "both", "无完整基线或未发现变化，保留两组单测"
    if all(p.startswith("androidApp/src/") and p not in HOST_EXTRA for p in changed):
        return "app", "只涉及 Android 应用源码"
    if all(p.startswith(("shared/src/androidHostTest/", "shared/src/commonTest/")) for p in changed):
        return "shared", "只涉及共享模块测试"
    return "both", "共享输入、配置或未知影响，保留两组单测"


def followups(changed, lane):
    """Hints only. Never grant a device check or a release from a quick result."""
    paths = [p.lower() for p in changed or ()]
    notes = []
    if any(p.startswith(("shared/parity/", "shared/data/", "shared/dictionaries/")) for p in paths):
        notes.append("核对 Swift parity-fixtures、Android ParityFixturesTest 和两端资源入包")
    if any("readium" in p or "htmlrootstyle" in p or "epub" in p for p in paths):
        notes.append("检查 EPUB 章节切换、重开、原件字节和修改时间")
        if lane == "android":
            notes.append("先测 HtmlRootStyleNormalizerTest，获授权后再测 reader.ReadiumPublicationIntegrityTest")
    if any("photoscan" in p or "/scan/" in p for p in paths):
        notes.append("用合成图检查调框返回，正式验收保留真实照片矩阵")
    if lane == "android" and any(p.startswith("androidapp/src/androidtest/") for p in paths):
        notes.append("设备测试源码需要 device 或 full 编译，普通单测不覆盖")
    if lane == "host" and any(p.startswith(("jerreadertests/", "jerreaderuitests/")) for p in paths):
        notes.append("XCTest 与界面测试需单独验收")
    return notes


def plan(root, data, lane, tools, opts, catalog=()):
    paths = HOST_INPUTS if lane == "host" else ANDROID_INPUTS
    files = snapshot(root, paths)
    baseline = data / "baselines" / (lane + ".json")
    changes = changed_files(baseline, files, tools)
    result = dict(lane=lane, changed=changes, inputs=digest(files), toolchain=tools,
                  followups=followups(changes, lane))
    if lane == "host":
        names, why = host_selection(catalog, changes if opts["changed"] else None, opts["suites"])
        if not names:
            raise ValueError("empty host test selection")
        result.update(selected=names, deferred=[n for n, _, _ in catalog if n not in names],
                      reason=why if opts["changed"] or opts["suites"] else "完整 Swift 主机测试")
    else:
        why = "按指定档位运行"
        if opts["changed"]:
            opts["module"], why = android_selection(changes)
        tasks = android_tasks(opts)
        if opts["unit_filter"]:
            why = "手动筛选单测，其余方法未覆盖"
        result.update(profile=opts["profile"], selected=tasks,
                      deferred=[t for t in FULL if t not in tasks], reason=why)
    return result, files, baseline


def describe(result):
    change = result["changed"]
    return "\n".join(["选择依据  " + result["reason"],
                      "较上次完整验证  " + ("无可信基线" if change is None else "%d 个输入变化" % len(change)),
                      *(["变化  " + ", ".join(change[:12]) + (" … 详见 plan.json" if len(change) > 12 else "")] if change else []),
                      "执行  " + ", ".join(result["selected"]),
                      *["后续  " + note for note in result["followups"]],
                      "本轮未覆盖  " + (", ".join(result["deferred"]) or "同档无遗漏") +
                      "。设备和发布验收须单独核对。"])

