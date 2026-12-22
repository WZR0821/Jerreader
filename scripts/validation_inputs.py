"""Cache paths, immutable input manifests and artifact provenance. No build commands."""
import hashlib
import json
import os
from pathlib import Path
import platform
import re
import subprocess
import tempfile

SHARED = ("shared/data", "shared/dictionaries", "shared/parity")
IOS = ("Jerreader", "JerreaderTests", "JerreaderUITests", "Jerreader.xcodeproj/project.pbxproj",
       "Jerreader.xcodeproj/xcshareddata", "Jerreader.xcodeproj/project.xcworkspace/contents.xcworkspacedata", "Jerreader.xcodeproj/project.xcworkspace/xcshareddata/swiftpm/Package.resolved",
       "Packages", "Package.swift", "Package.resolved", *SHARED)
ANDROID = ("androidApp/src", "androidApp/schemas", "shared/src", "build.gradle.kts",
           "settings.gradle.kts", "androidApp/build.gradle.kts", "shared/build.gradle.kts",
           "androidApp/proguard-rules.pro", "gradle", "gradle.properties", "gradlew",
           "gradle.lockfile", "androidApp/gradle.lockfile", "shared/gradle.lockfile", "buildSrc", *SHARED)
ANDROID_APKS = ("apk/debug/androidApp-x86_64-debug.apk", "apk/debug/androidApp-arm64-v8a-debug.apk",
                "apk/androidTest/debug/androidApp-debug-androidTest.apk")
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
    path = path.resolve()
    if path.is_relative_to(root):
        raise ValueError("use legacy for the repository-local output directory")
    return path / hashlib.sha256(os.fsencode(root)).hexdigest()[:16]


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


def android_sdk(root, env):
    """Gradle, the device preflight and the release tools must use the same SDK."""
    local = root / "local.properties"
    if local.is_file():
        for line in local.read_text().splitlines():
            key, sep, value = line.partition("=")
            if sep and key.strip() == "sdk.dir" and value.strip():
                sdk = Path(value.strip().replace("\\ ", " "))
                return (root / sdk).resolve()
    candidate = env.get("ANDROID_HOME") or env.get("ANDROID_SDK_ROOT")
    return Path(candidate or Path.home() / "Library/Android/sdk").resolve()


def device_tools(root, env):
    sdk = android_sdk(root, env)
    for path in (sdk / "platform-tools/adb", sdk / "emulator/emulator"):
        if not path.is_file() or not os.access(path, os.X_OK):
            raise ValueError("Android SDK tool unavailable: " + str(path) + " (check sdk.dir or ANDROID_HOME)")
    return sdk


def toolchain(root, env, platform_name):
    identity = {"machine": platform.machine(), "os": platform.mac_ver()[0]}
    if platform_name == "android":
        java = Path(env.get("JAVA_HOME") or root / ".tools/jdk17/Contents/Home")
        sdk = android_sdk(root, env)
        files = [java / "release", *sorted(sdk.glob("platforms/android-*/source.properties")),
                 *sorted(sdk.glob("build-tools/*/source.properties"))]
        identity["java"] = str(java.resolve())
        identity["sdk"] = str(sdk.resolve())
    else:
        selected = env.get("DEVELOPER_DIR")
        source = "DEVELOPER_DIR"
        if not selected:
            source = "xcode-select -p"
            try:
                selected = subprocess.check_output(
                    ["/usr/bin/xcode-select", "-p"], text=True, stderr=subprocess.PIPE, timeout=30
                ).strip()
            except (OSError, subprocess.SubprocessError) as error:
                raise ValueError("xcode-select -p failed; set DEVELOPER_DIR to Xcode Contents/Developer") from error
        dev = Path(selected)
        if (not dev.is_absolute() or not (dev / "usr/bin/xcodebuild").is_file()
                or not os.access(dev / "usr/bin/xcodebuild", os.X_OK)
                or not (dev / "Platforms/iPhoneOS.platform").is_dir()):
            raise ValueError(f"Invalid Xcode Contents/Developer from {source}: {selected!r}")
        identity["developer"] = str(dev.resolve())
        if env.get("TOOLCHAINS"):
            identity["toolchains"] = env["TOOLCHAINS"]
        files = [dev.parent / "version.plist", dev.parent / "Info.plist"]
        for p in ("iPhoneOS", "iPhoneSimulator", "MacOSX"):
            files.append(dev / ("Platforms/%s.platform/Developer/SDKs/%s.sdk/SDKSettings.json" % (p, p)))
    # Never read the contents of signing configuration, passwords or API settings.
    identity["tools"] = [file_sha(p) if p.is_file() else None for p in files]
    return identity


def project_version(root, android):
    try:
        if android:
            text = (root / "androidApp/build.gradle.kts").read_text()
            version = re.search(r'versionName\s*=\s*"([^"]+)"', text)
            code = re.search(r"versionCode\s*=\s*(\d+)", text)
        else:
            text = (root / "Jerreader.xcodeproj/project.pbxproj").read_text()
            version = re.search(r"MARKETING_VERSION\s*=\s*([0-9.]+)", text)
            code = re.search(r"CURRENT_PROJECT_VERSION\s*=\s*(\d+)", text)
        if version and code:
            return version[1] + " (" + code[1] + ")"
    except OSError:
        pass
    return None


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



def localize_package_repositories(clone, dest):
    # SwiftPM checkout alternates and origins often contain absolute paths.
    # Rebase only the newly cloned private copy, never touch the donor.
    for checkout in (clone / "checkouts").iterdir():
        git = checkout / ".git"
        alt = git / "objects/info/alternates"
        if not alt.exists():
            continue
        config = git / "config"
        if not all(p.resolve().is_relative_to(clone.resolve()) for p in (config, alt)):
            raise ValueError("linked Git metadata")
        old = Path(alt.read_text().strip())
        rel = Path("repositories") / old.parent.name
        if (old.name != "objects" or old.parent.parent.name != "repositories"
                or not (clone / rel / "objects").is_dir() or not (clone / rel).resolve().is_relative_to(clone.resolve())):
            raise ValueError("unrecognized SwiftPM alternate")
        for file, content in ((alt, str(dest / rel / "objects") + "\n"),
                              (config, config.read_text().replace(str(old.parent), str(dest / rel)))):
            mode = file.stat().st_mode & 0o777
            file.chmod(mode | 0o200)
            file.write_text(content)
            file.chmod(mode)


def seed_packages(root, data, candidates):
    """Bootstrap an empty package cache only from a matching local checkout.
    No DerivedData database, build products, Git alternates or links to old outputs are reused.
    """
    dest = data / "SafeDerivedData/SourcePackages"
    lock = root / "Jerreader.xcodeproj/project.xcworkspace/xcshareddata/swiftpm/Package.resolved"
    if dest.exists() or dest.is_symlink() or not lock.is_file():
        return False
    pins = {p["identity"]: (p["location"], p["state"]["revision"])
            for p in json.loads(lock.read_text())["pins"]}
    for source in candidates:
        state = source / "workspace-state.json"
        if not pins or not state.is_file() or source.is_symlink():
            continue
        try:
            deps = json.loads(state.read_text())["object"]["dependencies"]
            found = {p["packageRef"]["identity"]: (p["packageRef"]["location"],
                     p["state"]["checkoutState"]["revision"]) for p in deps}
            if found != pins or len(deps) != len(pins):
                continue
            for p in deps:
                checkout = source / "checkouts" / p["subpath"]
                if (not checkout.resolve().is_relative_to((source / "checkouts").resolve())
                        or not (checkout / "Package.swift").is_file()
                        or (checkout / ".git/HEAD").read_text().strip() != found[p["packageRef"]["identity"]][1]):
                    break
            else:
                dest.parent.mkdir(parents=True, exist_ok=True)
                with tempfile.TemporaryDirectory(dir=dest.parent) as tmp:
                    clone = Path(tmp) / "SourcePackages"
                    subprocess.run(["/bin/cp", "-cR", str(source), str(clone)], check=True, timeout=120)
                    localize_package_repositories(clone, dest)
                    if dest.exists() or dest.is_symlink():
                        return False
                    clone.rename(dest)
                return True
        except (KeyError, TypeError, ValueError, OSError, subprocess.SubprocessError):
            continue  # Optional acceleration only. Xcode will resolve the locked packages.
    return False


def prepare_ios_inputs(root, data, files):
    """Mirror only the hashed Xcode inputs, keeping unchanged files and mtimes.
    An unmanaged file never becomes an implicit source of a build.
    """
    if data == root / ".build":
        return root
    mirror = data / "SafeIOSInputs"
    if mirror.is_symlink() or mirror.resolve().is_relative_to((root / "Jerreader").resolve()):
        raise ValueError("invalid local iOS input location")
    marker = data / "ios-inputs.json"
    old = json.loads(marker.read_text()) if marker.exists() else {}
    if mirror.exists() and not old and any(mirror.iterdir()):
        raise ValueError("unmanaged iOS input directory")
    mirror.mkdir(mode=0o700, parents=True, exist_ok=True)
    for name in set(files) | set(old):
        dest = mirror / name
        if Path(name).is_absolute() or ".." in Path(name).parts or dest.is_symlink() or not dest.resolve().is_relative_to(mirror.resolve()):
            raise ValueError("invalid path in iOS inputs")
    # Even an interrupted sync leaves a manifest of the managed paths.
    atomic_json(marker, {**old, **files})
    for name in set(old) - set(files):
        stale = mirror / name
        if stale.is_file() and file_sha(stale) != old[name]:
            raise ValueError("modified file in local iOS input cache: " + name)
        stale.unlink(missing_ok=True)
    for name, sha in files.items():
        dest = mirror / name
        if dest.is_file() and file_sha(dest) == sha:
            continue
        dest.parent.mkdir(parents=True, exist_ok=True)
        with tempfile.NamedTemporaryFile(dir=dest.parent, delete=False) as f:
            tmp = Path(f.name)
            try:
                with (root / name).open("rb") as src:
                    for block in iter(lambda: src.read(1024 * 1024), b""):
                        f.write(block)
                f.close()
                if file_sha(tmp) != sha:
                    raise ValueError("iOS input changed while preparing " + name)
                tmp.replace(dest)
            finally:
                tmp.unlink(missing_ok=True)
    if snapshot(mirror, IOS) != files:
        raise ValueError("iOS input mirror differs from the workspace")
    atomic_json(marker, files)
    return mirror
