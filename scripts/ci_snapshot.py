#!/usr/bin/env python3
"""Export a clean private CI snapshot. No Git writes, credentials, repository history or network access."""
import argparse
import json
import os
from pathlib import Path
import re
import sys

import ci_validate as ci
import validation_inputs as inputs
from safe_ios_validation import Supervisor

ROOT = ci.ROOT
EXTRA = (ci.WORKFLOW, "LICENSE", ".gitignore", "scripts/safe_xcodebuild.sh", "scripts/safe_ios_validation.py",
         "scripts/validation_inputs.py", "scripts/validation_plan.py", "scripts/validation_report.py", "scripts/ci_validate.py")
TEXT = set(".kt .swift .json .xml .txt .tsv .kts .plist .properties .md .xcstrings .pro .toml .pbxproj .xcscheme .xcworkspacedata .resolved".split())
FORBIDDEN = re.compile(r"(/Users/|/Volumes/|/private/var/|/home/[^/]+/|-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----|"
                       r"\b(?:gh[pousr]_|github_pat_|sk-(?:proj-)?)[a-zA-Z0-9_-]{22,}|"
                       r"^\s*DEVELOPMENT_TEAM\s*=\s*[0-9A-Z]{10}\s*;)", re.MULTILINE)
NOTE = "Jerreader/Features/Reader/ReaderWindowPlacement.swift"


def selected(root):
    files = set(EXTRA)
    for _, sources, harness in Supervisor.host_catalog():
        files.update([*sources, "scripts/" + harness + ".swift"])
    for item in set(inputs.IOS + inputs.ANDROID):
        path = root / item
        if path.is_symlink():
            raise ValueError("unexpected link " + item)
        if path.is_dir():
            for parent, dirs, names in os.walk(path, onerror=lambda e: sys.exit(str(e))):
                for d in dirs:
                    if (Path(parent) / d).is_symlink() or d.startswith(".") or d in ("PrivateTestFixtures", "xcuserdata"):
                        raise ValueError("unreviewed directory in " + item)
                for name in names:
                    if name != ".DS_Store":
                        files.add((Path(parent) / name).relative_to(root).as_posix())
        elif path.is_file():
            files.add(item)
    return sorted(files)


def sanitize(name, content, approved):
    if name in approved:
        import hashlib
        if hashlib.sha256(content).hexdigest() != approved[name]:
            raise ValueError("binary changed, review locally: " + name)
        return content
    if name not in EXTRA and Path(name).suffix not in TEXT and name != "gradlew":
        raise ValueError("unreviewed file type: " + name)
    text = content.decode("utf-8")
    if name == NOTE:
        text = text.replace("/// /Users/Shared/JerreaderBuilds/2.10.0/notes/", "/// ")
    if FORBIDDEN.search(text) or "\0" in text:
        raise ValueError("check possible machine-specific or confidential value: " + name)
    return text.encode("utf-8")


def export(root, out):
    if out.exists() or out.is_relative_to(root):
        raise ValueError("choose a fresh directory outside the repository")
    approved = json.loads((root / "scripts/ci_assets.json").read_text())
    names = selected(root)
    out.mkdir(parents=True, mode=0o700)
    before = {}
    for name in names:
        f = root / name
        if f.is_symlink() or not f.is_file() or f.resolve() != f or not f.is_relative_to(root):
            raise ValueError("expected a regular local source: " + name)
        before[name] = inputs.file_sha(f)
        cleaned = sanitize(name, f.read_bytes(), approved)
        dest = out / name
        dest.parent.mkdir(parents=True, exist_ok=True)
        dest.write_bytes(cleaned)
        dest.chmod(0o755 if name in ("scripts/safe_xcodebuild.sh", "gradlew") else 0o644)
    if names != selected(root) or before != inputs.snapshot(root, names):
        raise ValueError("input list or files changed while exporting")
    hashes = inputs.snapshot(out, names)
    changes = [n for n in names if hashes[n] != before[n]]
    if set(changes) - {NOTE}:
        raise ValueError("unexpected snapshot difference")
    print(json.dumps(dict(version=ci.verify_inputs(out)[0], files=len(names), sanitized=changes,
                          sha256=inputs.digest(hashes), bytes=sum((out / n).stat().st_size for n in names))))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("out", type=Path)
    export(ROOT, parser.parse_args().out.resolve())
