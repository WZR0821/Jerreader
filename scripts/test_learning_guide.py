"""Offline check for the learning instructions and all three entry points."""
import unittest

import learning_guide


class LearningGuideTest(unittest.TestCase):
    def test_generated_sections_and_button_labels(self):
        learning_guide.verify()

    def test_only_deliberate_learning_shortcuts_jump_to_the_section(self):
        root = learning_guide.ROOT
        swift = (learning_guide.SWIFT / "LearningTodayView.swift").read_text()
        android = (learning_guide.ANDROID / "LearningScreen.kt").read_text()
        self.assertEqual(swift.count("AppGuideView(learning: true)"), 2)
        self.assertEqual(android.count('onGuide = { studyTool = "guide" }'), 2)
        self.assertIn("AppGuideView()", (root / "Jerreader/App/AppSettingsView.swift").read_text())
        self.assertIn("AppGuideScreen(onBack = back", (learning_guide.ANDROID / "SettingsScreen.kt").read_text())
        # Check the visible label on the practice action, not a mention in guide copy.
        self.assertRegex(swift, r'secondaryLabel\("试一题"\)\s*\}\s*\.accessibilityIdentifier\("practice-try"\)')
        practice = (learning_guide.ANDROID / "DirectPractice.kt").read_text()
        self.assertIn('PracticeChoice("试一题", "practice-try")', practice)


if __name__ == "__main__":
    unittest.main()
