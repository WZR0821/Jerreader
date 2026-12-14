"""Cache paths, immutable input manifests and artifact provenance. No build commands."""
import hashlib
import json
import os
from pathlib import Path
import platform
import tempfile

SHARED = ("shared/data", "shared/dictionaries", "shared/parity")
IOS = ("Jerreader", "JerreaderTests", "JerreaderUITests", "Jerreader.xcodeproj/project.pbxproj",
       "Jerreader.xcodeproj/xcshareddata", "Jerreader.xcodeproj/project.xcworkspace/xcshareddata/swiftpm/Package.resolved",
       "Packages", "Package.swift", "Package.resolved", *SHARED)
ANDROID = ("androidApp/src", "androidApp/schemas", "shared/src", "build.gradle.kts",
           "settings.gradle.kts", "androidApp/build.gradle.kts", "shared/build.gradle.kts",
           "androidApp/proguard-rules.pro", "gradle", "gradle.properties", "gradlew",
           "gradle.lockfile", "androidApp/gradle.lockfile", "shared/gradle.lockfile", "buildSrc", *SHARED)
ANDROID_APKS = ("apk/debug/androidApp-x86_64-debug.apk", "apk/androidTest/debug/androidApp-debug-androidTest.apk")
RELEASE_APKS = ("apk/release/androidApp-x86_64-release.apk", "apk/release/androidApp-arm64-v8a-release.apk")


def data_root(root, env=None):
    """Background mirrors stay independent. Never delete or relocate existing builds."""
    env = os.environ if env is None else env
    root = Path(root).resolve()
    base = Path.home() / "Library/Caches/Jerreader"
    if root == (base / "BackgroundBuild/worktree").resolve():
        return root / ".build"
    setting = env.get("JERREADER_BUILD_ROOT", "")
    if setting == "legacy" or (not setting and not root.is_relative_to((Path.home() / "Documents").resolve())):
        return root / ".build"
    path = Path(setting).expanduser() if setting else base / "Validation"
    if not path.is_absolute():
        raise ValueError("JERREADER_BUILD_ROOT must be absolute or legacy")
    return path.resolve() / hashlib.sha256(os.fsencode(root)).hexdigest()[:16]


def run_directory(root, data, prefix):
    logs = data / "SafeValidationLogs"
    logs.mkdir(exist_ok=True, parents=True, mode=0o700)
    run = Path(tempfile.mkdtemp(prefix=prefix, dir=logs))
    # Keep old consumers that enumerate .build/SafeValidationLogs working. Only a
    # link is created in Documents. Never replace an existing file or directory.
    old = root / ".build/SafeValidationLogs"
    if old.resolve() != logs.resolve():
        try:
            old.mkdir(parents=True, exist_ok=True)
            (old / run.name).symlink_to(run, target_is_directory=True)
        except OSError as error:
            print("Could not create optional log link:", error)
    return run


def atomic_json(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile("w", dir=path.parent, delete=False) as f:
        tmp = Path(f.name)
        try:
            json.dump(value, f, indent=2, ensure_ascii=False, sort_keys=True)
            f.write("\n")
            f.close()
            tmp.replace(path)
        finally:
            tmp.unlink(missing_ok=True)


def file_sha(path):
    sha = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            sha.update(block)
    return sha.hexdigest()


def digest(value):
    return hashlib.sha256(json.dumps(value, sort_keys=True, separators=(",", ":")).encode()).hexdigest()


def snapshot(root, paths):
    """No Git operations. Track actual contents, including untracked files and removals."""
    result = {}
    for item in paths:
        base = root / item
        if not base.exists():
            if base.is_symlink():
                raise OSError("Dangling input: " + str(item))
            continue
        if base.is_dir():
            def fail(error):
                raise error
            for parent, dirs, files in os.walk(base, onerror=fail):
                dirs[:] = [d for d in dirs if d not in ("__pycache__", ".git", ".gradle", ".build")]
                for d in dirs:
                    if (Path(parent) / d).is_symlink():
                        raise OSError("Input directory symlink needs explicit mapping: " + str(Path(parent) / d))
                for name in files:
                    if name != ".DS_Store":
                        path = Path(parent) / name
                        result[path.relative_to(root).as_posix()] = file_sha(path)
        else:
            result[Path(item).as_posix()] = file_sha(base)
    return result


def toolchain(root, env, platform_name):
    identity = {"machine": platform.machine(), "os": platform.mac_ver()[0]}
    if platform_name == "android":
        java = Path(env.get("JAVA_HOME") or root / ".tools/jdk17/Contents/Home")
        sdk = env.get("ANDROID_HOME") or env.get("ANDROID_SDK_ROOT")
        local = root / "local.properties"
        if local.exists():
            for line in local.read_text().splitlines():
                if line.startswith("sdk.dir="):
                    sdk = line.split("=", 1)[1]
        sdk = Path(sdk or Path.home() / "Library/Android/sdk")
        files = [java / "release", *sorted(sdk.glob("platforms/android-37*/source.properties")),
                 *sorted(sdk.glob("build-tools/*/source.properties"))]
        identity["java"] = str(java.resolve())
        identity["sdk"] = str(sdk.resolve())
    else:
        dev = Path(env.get("DEVELOPER_DIR", "/Applications/Xcode.app/Contents/Developer"))
        identity["developer"] = str(dev.resolve())
        files = [dev.parent / "version.plist", dev.parent / "Info.plist"]
        for p in ("iPhoneOS", "iPhoneSimulator", "MacOSX"):
            files.append(dev / ("Platforms/%s.platform/Developer/SDKs/%s.sdk/SDKSettings.json" % (p, p)))
    # Never read the contents of signing configuration, passwords or API settings.
    identity["tools"] = [file_sha(p) if p.is_file() else None for p in files]
    return identity


def build_id(files, lane, config, tools):
    # A stable build identity is distinct from the per-invocation log ID.
    return "src-" + digest([2, lane, config, tools, files])[:32]


def apk_hashes(outputs, variant):
    files = ANDROID_APKS + (RELEASE_APKS if variant == "release" else ())
    return {name: file_sha(outputs / name) for name in files}


def verify_apks(stamp_file, inputs, tools, require_release=False):
    metadata = json.loads(stamp_file.with_suffix(".json").read_text())
    variant = metadata["variant"]
    if variant not in ("debug", "release") or (require_release and variant != "release"):
        raise ValueError("this device check requires a verified Release build")
    stamp = build_id(inputs, "android", variant, tools)
    if stamp_file.read_text().strip() != stamp or stamp != metadata["stamp"]:
        raise ValueError("current inputs or toolchain differ from the packaged build")
    if apk_hashes(stamp_file.parent, variant) != metadata["artifacts"]:
        raise ValueError("APK contents do not match the build record")
    return metadata


def binary_reusable(path, key):
    try:
        if path.is_symlink() or not path.is_file() or not os.access(path, os.X_OK):
            return False
        info = json.loads(path.with_suffix(".json").read_text())
        return info["key"] == key and info["sha256"] == file_sha(path)
    except (ValueError, OSError, TypeError, KeyError):
        return False

