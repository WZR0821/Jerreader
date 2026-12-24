"""Offline resource and code-generation contracts for the storefronts."""
import json
import math
from pathlib import Path
import struct
import unittest

import generate_storefront as generator


ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "shared/data/Storefront"
# 原生 draws no scene, desk or signboard, so it ships no artwork.
PLAIN = {"native"}


def jpeg_size(path):
    with path.open("rb") as stream:
        if stream.read(2) != b"\xff\xd8":
            raise ValueError(path)
        while stream.read(1) == b"\xff":
            marker = stream.read(1)
            while marker == b"\xff":
                marker = stream.read(1)
            length, = struct.unpack(">H", stream.read(2))
            if length < 2:
                break
            if marker in (b"\xc0", b"\xc1", b"\xc2"):
                _, h, w = struct.unpack(">BHH", stream.read(5))
                return w, h
            stream.seek(length - 2, 1)
    raise ValueError(path)


class StorefrontAssets(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tokens = json.loads((ROOT / "shared/parity/design_tokens.json").read_text())
        cls.titles = json.loads((ASSETS / "titles.json").read_text())
        cls.themes = cls.tokens["themes"]

    def test_android_launch_background_matches_the_default(self):
        from xml.etree import ElementTree
        key = self.tokens["defaultTheme"]
        self.assertEqual(key, "native")
        for folder, mode in (("values", "light"), ("values-night", "dark")):
            resource = ROOT / "androidApp/src/main/res" / folder / "colors.xml"
            canvas = ElementTree.parse(resource).find("color[@name='jerreader_window_background']")
            self.assertEqual(canvas.text, self.themes[key][mode]["canvas"]["hex"])

    def test_platform_sources_are_current(self):
        for path in [generator.SWIFT, generator.KOTLIN]:
            self.assertEqual((ROOT / path).read_text(), generator.generate(self.tokens, self.titles, path == generator.SWIFT))

    def test_persisted_names_map_uniquely_to_the_five_choices(self):
        aliases = []
        self.assertEqual(list(self.themes), ["glass", "library", "wisteria", "concrete", "native"])
        for key, theme in self.themes.items():
            for name in [theme["storedAs"], *theme["alsoReads"]]:
                aliases.append(name)
                accent = self.tokens["accents"][name]
                self.assertEqual(accent["theme"], key)
                for mode in ["light", "dark"]:
                    self.assertEqual(accent[mode], theme[mode]["accent"])
            self.assertNotIn(None, theme["radii"].values())
        self.assertCountEqual(aliases, ["ocean", "forest", "wisteria", "amber", "berry", "teal", "terracotta", "graphite", "native"])

    def test_scenes_and_desks_have_the_final_dimensions(self):
        dimensions = {"scene_phone": (1320, 2868), "scene_tablet": (2752, 2752),
                      "desk_phone": (1320, 1010), "desk_tablet": (2752, 1000)}
        expected = {f"{theme}_{asset}_{mode}.jpg": size for theme in self.themes if theme not in PLAIN
                    for asset, size in dimensions.items() for mode in ("light", "dark")}
        self.assertEqual({path.name: jpeg_size(path) for path in ASSETS.glob("*.jpg")}, expected)

    def test_noise_is_baked_at_three_pixels_per_point(self):
        for name, width, height in [("wood", 420, 120), ("paper", 160, 160), ("cloth", 90, 90), ("fibres", 480, 480)]:
            with (ASSETS / (name + ".png")).open("rb") as image:
                header = image.read(26)
            self.assertEqual(header[:8], b"\x89PNG\r\n\x1a\n")
            self.assertEqual(struct.unpack(">IIBB", header[16:]), (width * 3, height * 3, 8, 6))

    def test_all_six_signs_have_independent_parseable_cells(self):
        signs = ["书架", "学习", "设置", "今天复习", "全部小说", "全部漫画"]
        self.assertEqual(set(self.titles["themes"]), set(self.themes) - PLAIN)
        for theme, font in self.titles["themes"].items():
            self.assertEqual(set(font["glyphs"]), set("".join(signs)))
            self.assertEqual(self.titles["metrics"][theme].get("strokeEm", 0), 30 if theme == "wisteria" else 0)
            for glyph, cell in font["glyphs"].items():
                path = cell["d"]
                with self.subTest(theme=theme, glyph=glyph):
                    self.assertTrue(path.startswith("M ") and path.endswith(" Z"))
                    words = iter(path.split(" "))
                    for command in words:
                        count = {"M": 2, "L": 2, "Q": 4, "C": 6, "Z": 0}[command]
                        for _ in range(count):
                            self.assertTrue(math.isfinite(float(next(words))))
        for family in ["lxgw", "notosanssc", "notoserifsc"]:
            self.assertIn("OPEN FONT LICENSE", (ASSETS / f"OFL_{family}.txt").read_text().upper())


if __name__ == "__main__":
    unittest.main()
