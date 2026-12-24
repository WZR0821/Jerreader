#!/usr/bin/env python3
"""Regenerate or verify the two native learning sections and their action labels."""
import argparse
import json
import re
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SWIFT = ROOT / "Jerreader/Features/Learning"
ANDROID = ROOT / "androidApp/src/main/kotlin/com/jerreader/android/ui"
COMMON = ROOT / "shared/src/commonMain/kotlin/com/jerreader/shared"
COPY = json.loads((ROOT / "shared/parity/learning_guide.json").read_text())
ACTIONS = {
    "加入生词本": ("LookupView", "ContextualLookupSheet"),
    "收藏": ("WordRecordViews", "LearningNotebook"),
    "开始复习": ("WordReviewView", "LearningReviewSession"),
    "自己选": ("LearningTodayView", "LearningTodayScreen"),
    "不认识": ("WordReviewState", "WordReview"),
    "模糊": ("WordReviewState", "WordReview"),
    "认识": ("WordReviewState", "WordReview"),
    "回到原文": ("WordReviewView", "LearningReviewSession"),
    "题有问题": ("QuizSessionView", "LearningQuiz"),
    "继续读": ("LearningTodayView", "LearningTodayScreen"),
    "练这本": ("LearningTodayView", "LearningTodayScreen"),
}


def literal(text):
    return json.dumps(text, ensure_ascii=False)


def render(swift):
    rows = []
    for step in COPY["steps"]:
        n, title, detail = step["number"], literal(step["title"]), literal(step["detail"])
        rows.append(f"GuideStepRow(number: {n}, title: {title}, detail: {detail})" if swift else
                    f"GuideStepRow({n}, {title}, {detail})")
    for i, item in enumerate(COPY["items"]):
        title, detail = literal(item["title"]), literal(item["detail"])
        divider = ", showDivider = false" if i == len(COPY["items"]) - 1 else ""
        rows.append(f'GuideItem(title: {title}, detail: {detail}, systemImage: "book.closed", tint: JerreaderTheme.jade)'
                    if swift else f"GuideItem({title}, {detail}, JerreaderIcon.DICTIONARY, GuideTint.learning{divider})")
    return "".join(("            " if swift else "        ") + row + "\n" for row in rows)


def verify(write=False):
    for file in [ROOT / "Jerreader/App/AppGuideView.swift", COMMON / "ui/AppGuideScreen.kt"]:
        content = file.read_text()
        begin = content.index("// BEGIN learning_guide.json\n") + len("// BEGIN learning_guide.json\n")
        end = content.rindex("\n", 0, content.index("// END learning_guide.json")) + 1
        expected = content[:begin] + render(file.suffix == ".swift") + content[end:]
        if write:
            file.write_text(expected)
        elif content != expected:
            raise SystemExit(f"Run scripts/learning_guide.py --write to refresh {file.name}")
        if expected.count(literal(COPY["title"])) != 1 or any(
                literal(old) in expected for old in ("学习页的四个页签", "词典与生词本", "学习内容导出", "管理学习隐私")):
            raise SystemExit(f"Missing or duplicated section in {file.name}")
    guide = "".join(item["detail"] for item in COPY["steps"] + COPY["items"])
    if set(COPY["buttons"]) != set(ACTIONS):
        raise SystemExit("Update the UI sources in ACTIONS for the new button names")
    for label, (ios, android) in ACTIONS.items():
        target = COMMON / "learning/WordReview.kt" if android == "WordReview" else ANDROID / (android + ".kt")
        for file in (SWIFT / (ios + ".swift"), target):
            source = re.sub(r"(?m)^\s*//.*$", "", file.read_text())
            if literal(label) not in source or "“" + label + "”" not in guide and label not in ("不认识", "模糊", "认识"):
                raise SystemExit(f"{label} differs from {file.name}")
        if label in ("不认识", "模糊", "认识") and "“不认识、模糊、认识”" not in guide:
            raise SystemExit("Review ratings differ from the guide")
    print(f'checked {len(COPY["steps"])} steps, {len(COPY["items"])} guide items and {len(ACTIONS)} actions on both platforms')


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--write", action="store_true")
    verify(parser.parse_args().write)
