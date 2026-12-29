#!/usr/bin/env python3
"""Internal child of the shared safety supervisor. Runs precompiled offline tests only."""
import os
import json
import hashlib
from contextlib import contextmanager
from pathlib import Path
import re
import shutil
import subprocess
import sys
import time
import xml.etree.ElementTree as ElementTree
import zipfile
import io
import safe_ios_validation as guard

ROOT = Path(__file__).resolve().parent.parent
# The 2.7.0 data-layer classes. Scope "data" runs only these (JERREADER_ANDROID_VALIDATION_SCOPE=data).
DATA_CLASSES = ["learning.LearningMigrationTest", "backup.LearningBackupRoundTripTest", "learning.AIUsageMigrationTest"]
# 2.7.0 SPEC 3.2 (2026-12-07): vertical scanned PDF pages by columns (ML Kit's pass rebuilt from its
# characters) with the real ML Kit model, on four synthetic pages (4 tests; a fifth, recording, is
# @Ignore'd and run by hand). Logs CER and tap numbers to logcat, tag PdfVerticalEval.
# Scope "pdf" runs only this (JERREADER_ANDROID_VALIDATION_SCOPE=pdf).
PDF_CLASSES = ["reader.PdfVerticalColumnEvalTest"]
REGRESSION_CLASSES = [
    "library.LibraryMilestoneOneTest", "library.DocumentImportTest",
    "reader.ReadiumPublicationIntegrityTest", "reader.ReaderTapTranslationTest",
    "reader.PdfLocatorFormatTest",
    "learning.AndroidOfflineExperienceTest",
    "backup.BackupInheritanceTest",
    # 2.2.2: comic 改字/误标/方向 restored onto the book with the same content.
    "backup.ComicStateBackupRestoreTest",
    # 2026-12-07, 2.7.0 §2.5–2.6: Room 9 -> 10 on a database built from 9.json,
    # and the encounters, crops and saved-sentence reviews through a backup.
    *DATA_CLASSES,
    "translation.AIProviderSettingsStoreTest",
    # 2026-11-16: these were in androidTest from the start but never listed, so
    # no device run had executed them.
    "learning.BookCoverCacheTest", "learning.ContextualAnalysisPersistenceTest",
    "reader.ReaderMilestoneTwoTest", "reader.ReaderWordLookupTest",
    "translation.TranslationCacheTest",
    # 2026-11-18, GitHub issue #2: sideways swipes while a book scrolls.
    "reader.ReaderScrollGestureTest",
    # 2026-11-22, 2.1.0: furigana painted as one region with their kanji.
    "reader.ReaderRubySelectionTest",
    # 2026-12-02, 2.2.2 §6.3: one progress figure for a comic's footer, shelf,
    # bookmark and locator, through a real session and Room, files unchanged.
    "comic.ComicReaderProgressTest",
    # 2026-12-02, 2.2.2 P1 导入完整性: every picture of an image EPUB through
    # both entrances, refused layouts, no half book, and 从原 EPUB 重新生成.
    "library.ComicEpubImportTest",
    # 2026-12-03, 2.2.3: the bundled ECDICT and JMdict through real SQLite
    # (asset copy, lookups, and their place ahead of the older dictionaries).
    "lexical.BundledDictionaryStoreTest",
    # 2026-12-04, 2.5.0 §3: a text PDF in the reader, a comic session turning
    # pages and reading, and a PDF switched to 按漫画阅读 and back leave the
    # picked file and the library copy unchanged; a changed copy is refused.
    "comic.ComicPublicationIntegrityTest",
    # 2026-12-05, 2.6.0 截图成册: drawn screenshots picked as files become a
    # comic (order, black one left out, pages at their own size, 竖向条漫 as
    # planned), and pictures added after the page read keep position,
    # bookmarks, 原文修订 and 这不是字 on their pages; picked files unchanged.
    "library.ScreenshotComicImportTest",
    # 2026-12-09, 2.10.0 §2.5 安卓导入筛选: a test provider offers one sample of every
    # format under plain-binary and ZIP types (4 tests): all import through the pick's
    # entrance, files made of another format than their name say are refused with the
    # reason and nothing is imported, the same for a file handed over by another app, and
    # the folder list on a provider tree (formats, subfolders, newest first, import).
    "library.ImportFileSelectionTest",
    *PDF_CLASSES,
    # 2026-11-21: 2.0.1's PDF fixes on a generated text PDF (last: it closes
    # the reader mid-OCR, and a crash there would end the run).
    "reader.ReaderPdfTapTranslationTest",
]
UI_CLASSES = [
    # 3.0 U0. Keep the rendering probes out of the Release application.
    "ui.U0ProbeTest#shelfAndColumns",
    "ui.U0ProbeTest#lensDockAndReveal",
    "ui.U0ProbeTest#shelfTouchAndMenu",
    "ui.U0ProbeTest#projection",
    "ui.U0ProbeTest#learningScroll",
    # (First in the list so a failure shows at once.) 2026-12-10, 2.10.0 SPEC 2.3 and 2.4: the reading window on the synthetic book (8 tests, real
    # touches): a tap on a word opens the word window and only 详细 opens the panel; a tap away
    # only closes (the page stays); the back gesture closes the window first; a long press opens
    # the window at once with no system menu, 划线 and 拷贝; text in the window still selects a
    # part of itself; the slider in 更多 writes the shared setting; a flick of the header throws
    # the window away; the edge strips turn pages by the reading direction (vertical reversed).
    # U5 synthetic home first, theme settings read back by a separate process.
    "learning.LearningUiParityTest#nativeHomeBothAppearances",
    "learning.LearningUiParityTest#nativeStudyBothAppearances",
    "learning.LearningUiParityTest#nativeThemeChoicesPersist",
    "learning.LearningUiParityTest#savedThemeOnProcessStart",
    "learning.FirstGroupUiTest#suggestionsWaitForReleaseInBothDirections",
    "learning.LearningUiParityTest#savingSheetResistsBackPullAndScrim",
    "learning.LearningUiParityTest#folderBrowserKeepsTheImportSheetUnderIt",
    "reader.ReaderWindowTest",
    # 2026-12-07, 2.7.0 学习页 (SPEC §5): the four tabs on the learning seed, one task per
    # test as the other UI tasks; the same data and numbers as iOS JerreaderLearningUITests.
    # japaneseLearningWorkflow was split into these.
    "learning.LearningUiParityTest#fourTabsOpenOnTodayWithItsNumbers",
    "learning.LearningUiParityTest#todayFitsOneScreen",
    "learning.LearningUiParityTest#todayReviewGroupRunsFromTheSourceToTheEnd",
    "learning.LearningUiParityTest#practiceOnlyThisBookAndOpeningTheSource",
    "learning.LearningUiParityTest#notebookSegmentsStatusBarAndFilters",
    "learning.LearningUiParityTest#shelfStripFiltersToOneBookAndOpensItsReview",
    "learning.LearningUiParityTest#sentenceRowOpensTheSourceAtItsPlaceAndPage",
    "learning.LearningUiParityTest#wordDetailMarksStatusListsSourcesAndOpensThem",
    "learning.LearningUiParityTest#comicWordDetailShowsItsCropAndSoundEffectTag",
    "learning.LearningUiParityTest#wordDetailKeepsItsCopyAndFavoriteActions",
    "learning.LearningUiParityTest#practicePageListsTheTwoReviewsClozeAndTheReport",
    "learning.LearningUiParityTest#grammarNotebookEditsAndDeletes",
    "learning.LearningUiParityTest#libraryListsTheFixtureBooksAndEditsOne",
    # 2.10.0 R2 (R1-导入-1/2): the import page stays open and says why on a wrong pick; the new footnote.
    "learning.LearningUiParityTest#importPageStaysOpenAndSaysWhyOnAWrongPick",
    "learning.LearningUiParityTest#emptyLearningPages",
    "learning.LearningUiParityTest#darkLearningPages",
    "learning.LearningUiParityTest#largeDarkLearningPages",
    "learning.LearningUiParityTest#primaryTabsAndLocalModels",
    "learning.LearningUiParityTest#aiModelsProvidersAndModels",
    "learning.LearningUiParityTest#thousandLearningRecordsRemainSearchableAndScrollable",
    # Unlisted until 2026-11-16, like the regression classes above.
    "learning.LearningUiParityTest#contextualLookupActionsAndAI",
    "learning.LearningUiParityTest#contextualInputEditingClearsPreviousResult",
    "learning.LearningUiParityTest#contextualLargeFont",
    "learning.LearningUiParityTest#contextualPersistenceFailure",
    "learning.LearningUiParityTest#japaneseAndChineseLookupWorkWithoutNetwork",
    "learning.LearningUiParityTest#bundledDictionaryFindsNonCoreWordsAndHandlesMisses",
    # 2.5.0: a tapped sentence, the card's caption and short 更多, AI 解读's
    # lens sheet, 划线与笔记; the card in dark and vertical text (2.1.0 §11).
    "reader.ReaderAIActionBarTest#aiReadingOpensTheLensSheetFromAShortMenu",
    # 原文 on a book's card (after 2.6.0, as the comic card's): opens the passage,
    # 修订 edits it in the card (the dialog without room), 取消 drops what was
    # typed, 重新翻译 translates the typed text with 原文 still open and no
    # 划线与笔记 on it, and closing the card puts 原文 away.
    "reader.ReaderAIActionBarTest#aBookCardsSourceOpensIsRevisedAndTranslatedAgain",
    # 2026-12-08, 2.9.0 SPEC 1: the top bar's title (book over chapter, with a small
    # arrow) is the one control that opens 目录与阅读导航; the 目录 button is gone.
    "reader.ReaderTitleNavigationTest#theTitleOpensTheReadingNavigationAndIsTheOnlyWayToIt",
    # 2026-12-08, 2.9.0 SPEC 6.2 liquid glass on Android: screenshots only, light and dark
    # (the reader's bars and the translation card over text, flat and blurred; the shelf's
    # title area and tab bar over scrolling covers; the learning hub's section bar). They
    # show whether the glass reads; the main session looks at them.
    "ui.GlassSurfacesScreenshotTest#readerBarsAndCardsOverTheText",
    "ui.GlassSurfacesScreenshotTest#shelfLearningAndTabBar",
    # 2.9.0 SPEC 3: the 语言 row in a book card's 原文; changing 目标语言, then 源语言,
    # translates this card again between the new pair (mock service), 自动 shows what it
    # found, the settings stay and the next card starts from them.
    "reader.ReaderCardLanguagesTest#changingEitherLanguageTranslatesThisCardAgainBetweenTheNewPair",
    # 2026-12-04, 2.5.0 整页翻译: 整页翻译 asks first, 只翻这一页 draws the
    # mock translation over a real balloon, 原图／译文 switches both ways, a tap
    # opens the card from the page's translation; the book files unchanged;
    # opened again, the page kept on the device shows without asking.
    "comic.ComicPageTranslationTest#aPageTranslatedOnceSwitchesToItsPictureAndBackAndOpensACard",
    # 本次阅读一直开着, 停止 on the progress pill, and the button again turning
    # 一直开着 off without asking.
    "comic.ComicPageTranslationTest#stopEndsThePageAndThePressAgainTurnsKeepingItOnOff",
    # 2.9.0: the usage page shows what Mock requests recorded (today, the
    # provider and model, the feature, the latest entry).
    "translation.AIUsagePageTest#theUsagePageShowsWhatMockRequestsRecorded",
    # 2.10.0 R5 拍照导入 (last: it leaves nothing on the shelf, but opens pages over it): 拍照扫描 beside 截图／图片 on
    # the import page of 漫画 (拍照 only with a camera, 从相册选择), and four pictures drawn by the test through the
    # debug hook to 校对照片, 调整边框 (a corner with the magnifier, an edge, 整张, 自动, 完成), 转 90 度, 删除, 继续 to
    # 确认照片 and 取消 back. The real photos and the system photo picker run by scope classes (see PHOTO_DIR_*).
    "library.PhotoScanFlowTest#importSheetOffersPhotoScanOnComics",
    "library.PhotoScanFlowTest#syntheticPhotosThroughReviewFrameRotateDeleteAndConfirm",
]
# The UI tasks that run at the large system font; every other one runs at 1.0.
LARGE_FONT_UI_CLASSES = ("#largeDarkLearningPages", "#contextualLargeFont", "#homeLargeFontHint", "#readerLargeFontRevise")

# 2026-12-10, 2.10.0 R2 SPEC 3.2/3.7: two scopes that run on the parity display (1080 x 2340 at
# 440 dpi, the same 430 dp logical width as the iOS parity simulator), not the 1206 x 2622 / 480 of
# the other scopes (which stay as they were).
#  "screens"  only the UI tasks that write screenshots of whole screens (library, learning pages,
#             settings, theme, AI models, the glass surfaces, the reader window and card), one task
#             per process as in "ui"; the pictures are pulled back like the other scopes'.
#  "startup"  cold-start and tab-switch measurements on the Release APK (no instrumentation, no books).
PARITY_SIZE = "1080x2340"
PARITY_DENSITY = "440"
SCREEN_CLASSES = [
    "learning.LearningUiParityTest#fourTabsOpenOnTodayWithItsNumbers",
    "learning.LearningUiParityTest#todayFitsOneScreen",
    "learning.LearningUiParityTest#notebookSegmentsStatusBarAndFilters",
    "learning.LearningUiParityTest#wordDetailMarksStatusListsSourcesAndOpensThem",
    "learning.LearningUiParityTest#practicePageListsTheTwoReviewsClozeAndTheReport",
    "learning.LearningUiParityTest#libraryListsTheFixtureBooksAndEditsOne",
    "learning.LearningUiParityTest#emptyLearningPages",
    "learning.LearningUiParityTest#darkLearningPages",
    "learning.LearningUiParityTest#primaryTabsAndLocalModels",
    "learning.LearningUiParityTest#aiModelsProvidersAndModels",
    "learning.LearningUiParityTest#contextualLookupActionsAndAI",
    "ui.GlassSurfacesScreenshotTest#readerBarsAndCardsOverTheText",
    "ui.GlassSurfacesScreenshotTest#shelfLearningAndTabBar",
    "reader.ReaderWindowTest",
    "reader.ReaderAIActionBarTest#aiReadingOpensTheLensSheetFromAShortMenu",
    "reader.ReaderAIActionBarTest#aBookCardsSourceOpensIsRevisedAndTranslatedAgain",
    # 2.10.0 R5: library-import-sheet / library-photo-review / library-photo-frame / library-screenshot-confirm.
    "library.PhotoScanFlowTest#importSheetOffersPhotoScanOnComics",
    "library.PhotoScanFlowTest#syntheticPhotosThroughReviewFrameRotateDeleteAndConfirm",
    # 3.0.0 U6 page-by-page pictures of the settings area (parity/U6ShotsSupport.kt); each test walks light and dark
    # on its own in-memory graph. One area alone runs by scope classes with JERREADER_ANDROID_PARITY_DISPLAY=1.
    *("parity.U6SettingsShotsTest#" + name for name in (
        "homeThemeAndFonts", "readerDefaults", "readerDefaultsVariantsAndFailure", "translation", "learningAI",
        "learningAIDialogs", "backupPage", "backupMoreOptions", "backupRowsAndResults", "privacyAndPhotoScan", "guide")),
    # 3.0.0 U6 pictures of the learning and translate area (today, notebook, practice, quiz, review, translate).
    *("parity.U6LearnShotsTest#" + name for name in (
        "todayPage", "todayDialogs", "emptyStates", "demoSuggestions", "recentPracticePanelAndGrowth",
        "practiceSession", "sentencePractice", "notebookMenus", "notebookWords", "wordDetailAndNotes", "notebookSentencesAndGrammar",
        "quizSetupHistoryAndAnswerSheet", "quizWalk", "reviewWords", "reviewSentencesAndComic", "reviewPicker",
        "translateSentence", "translateWordAndNoAI", "offlineResources", "contextualLookup")),
    # The reader area (parity/U6ReaderShotsTest.kt); readerLargeFontRevise runs at the large system font.
    *("parity.U6ReaderShotsTest#" + name for name in (
        "textPages", "picturePages", "translationWindow", "sourceSection", "readerLargeFontRevise",
        "cardFailureAndLoading", "cardLongAndResize", "wordWindow", "previousEncounter", "aiReading",
        "aiReadingStates", "navigationEmpty", "navigationRecords", "navigationSearch", "ruler", "settings",
        "settingsMenus", "settingsPages", "settingsSubpages", "comicWindow", "comicNavigationAndSettings", "comicPageTranslation",
        "comicAlreadyChinese", "textPdf", "scannedPdf", "openFailure")),
    *("parity.U6HomeShotsTest#" + name for name in (
        "home", "homeMenus", "cardMenusAndDelete", "allPageMenus", "allPageSearch", "dockSearch",
        "emptyLibrary", "importSheet", "importWrongFile", "folderBrowser", "importing", "batchImport",
        "importResults", "comicRefusal", "regenerateConfirm", "editBook", "batchEdit", "photoReview",
        "photoReviewStates", "photoFrame", "photoFrameDark", "confirmAndEdit", "confirmAndEditDark", "targetChoice", "readFailure"
    )),
    # 设置 → AI 大模型 (parity/U6AIModelsShotsTest.kt).
    *("parity.U6AIModelsShotsTest#" + name for name in (
        "home", "switcherAndHelp", "addPreset", "addCustom", "customFetch", "providerDetail", "credentials", "addModel",
        "modelDetail", "deleteConfirms", "usage", "planPage", "planWelcome", "planDetail", "planConfirms")),
]
# Single-boot U6 review. Keep every probe and every screenshot method in its
# own instrumentation process. Reuse the existing font, motion and evidence handling.
U6_RECHECK_CLASSES = [
    "reader.ReaderPdfTapTranslationTest#textPdfTranslatesOnEveryVisiblePageAndTheSelectionFollowsTheView",
    "comic.ComicPageTranslationTest#aPageTranslatedOnceSwitchesToItsPictureAndBackAndOpensACard",
    "reader.ReaderWindowAcceptanceTest#english",
    "reader.ReaderWindowAcceptanceTest#englishFifty",
    "reader.ReaderWindowAcceptanceTest#japanese",
    "reader.ReaderWindowAcceptanceTest#selection",
    "learning.FirstGroupUiTest#suggestionsWaitForReleaseInBothDirections",
    "reader.ReaderWindowAcceptanceTest#paper",
    "reader.ReaderWindowAcceptanceTest#translationCorners",
    "reader.ReaderWindowAcceptanceTest#wordCorners",
    "reader.ReaderPdfTapTranslationTest#longPressMenuTranslatesThePressedSentence",
]
U6_SCREEN_CLASSES = [
    test for area in ("Settings", "Home", "Learn", "Reader", "AIModels")
    for test in SCREEN_CLASSES if test.startswith("parity.U6" + area + "ShotsTest#")
]
U6_ROUND = U6_RECHECK_CLASSES + U6_SCREEN_CLASSES
U6_FIFTY = "reader.ReaderWindowAcceptanceTest#englishFifty"
# Each method stays in its own instrumentation. The per-frame subset is
# applied by U6ShotsCase, including the two transient frame capture paths.
U6_RETAKE_METHODS = {
    "Settings": "translation learningAI learningAIDialogs backupPage backupMoreOptions backupRowsAndResults",
    "Home": ("cardMenusAndDelete allPageMenus allPageSearch dockSearch emptyLibrary importSheet importWrongFile folderBrowser editBook batchEdit photoReview "
             "photoFrame photoFrameDark confirmAndEdit confirmAndEditDark"),
    "Learn": ("todayPage todayDialogs demoSuggestions notebookMenus notebookWords notebookSentencesAndGrammar wordDetailAndNotes "
              "quizSetupHistoryAndAnswerSheet quizWalk reviewWords reviewSentencesAndComic reviewPicker "
              "translateSentence translateWordAndNoAI contextualLookup"),
    "Reader": ("textPages openFailure translationWindow sourceSection cardFailureAndLoading wordWindow previousEncounter "
               "navigationRecords ruler aiReading aiReadingStates settings settingsMenus settingsPages comicWindow comicNavigationAndSettings "
               "comicAlreadyChinese scannedPdf"),
    "AIModels": ("home switcherAndHelp addPreset addCustom customFetch credentials addModel modelDetail usage "
                 "planPage planWelcome planDetail"),
}


# A method can finish while a screenshot still shows a layout problem.
# Check just that changed control, without repeating the full passing flow.
U6_VISUAL_CHECKS = {
    "parity.U6SettingsShotsTest#modelMenuPosition": ("G07-learning-ai__model-menu",),
    "parity.U6HomeShotsTest#focusedSearchLayout": ("H07-all-search__", "H08-dock-search__"),
    "parity.U6LearnShotsTest#grammarEditorActions": ("N08-save-grammar__",),
    "parity.U6ReaderShotsTest#japaneseSerif": ("D00-page-novel__", "D00-page-vertical__"),
    "parity.U6ReaderShotsTest#lookupDefinition": ("D33-lookup__",),
    "parity.U6ReaderShotsTest#navigationSwipeButtons": ("D12-nav-bookmarks__swipe", "D13-nav-notes__swipe-"),
    "parity.U6LearnShotsTest#practicePanel": ("L12-practice__", "L13-replace-question-confirm__"),
    "parity.U6LearnShotsTest#pickedOrder": ("Q12-review-picker__",),
    "parity.U6ReaderShotsTest#creditedTranslation": ("D19-card-caption__",),
    "parity.U6ReaderShotsTest#cardBounds": ("D26-card-resize__small",),
    "parity.U6ReaderShotsTest#pageSheetStops": ("D27-page-translate-confirm__large",),
    "parity.U6ReaderShotsTest#comicLookupEvidence": ("D28-comic-card__other",),
    "parity.U6LearnShotsTest#grammarGuidance": ("N00-notebook__grammar",),
    "parity.U6LearnShotsTest#contextualBundledEntry": ("T01-contextual-lookup__",),
    "parity.U6ReaderShotsTest#navigationSearchKeyboard": ("D11-nav-search__",),
}


def u6_frame_args(env):
    """Optional allowlist of individual missed frames within selected methods."""
    frames = env.get("JERREADER_U6_RETAKE_FRAMES", "")
    if not frames:
        return []
    names = frames.split(",")
    if (env.get("JERREADER_U6_RETAKE") != "1" or len(frames) > 8192
            or len(names) != len(set(names))
            or not all(re.fullmatch(r"[A-Z][0-9]{2}[a-z]?-[a-z0-9-]+__[a-z0-9-]+", n) for n in names)):
        raise ValueError("Expected unique U6 frame names without platform suffixes")
    return ["-e", "jerreaderU6RetakeFrames", frames]


def u6_round(env):
    u6_frame_args(env)
    if env.get("JERREADER_U6_RETAKE") != "1":
        return list(U6_ROUND)
    selected = [U6_FIFTY] + [
        f"parity.U6{area}ShotsTest#{method}"
        for area, methods in U6_RETAKE_METHODS.items() for method in methods.split()
    ]
    frames = env.get("JERREADER_U6_RETAKE_FRAMES", "").split(",")
    extras = [test for test, prefixes in U6_VISUAL_CHECKS.items()
              if any(frame.startswith(prefixes) for frame in frames)]
    if extras:
        selected = extras + selected
    # A safety stop can leave a partial run. Omit only explicitly listed,
    # previously verified methods. Neither the order nor the limits change.
    completed = env.get("JERREADER_U6_RETAKE_COMPLETED", "")
    if not completed:
        return selected
    done = completed.split(",")
    if len(set(done)) != len(done) or not set(done) < set(selected):
        raise ValueError("Completed methods must be a unique, proper subset of the U6 retake")
    return [method for method in selected if method not in done]


def u6_limit(scope, names, normal):
    if scope == "u6" and names == [U6_FIFTY]:
        return 600
    if scope == "u6" and names[0].startswith("parity.U6AIModelsShotsTest#"):
        return min(normal, 240)
    return normal

# The instrumentation runner of the test package (androidApp/src/androidTest/.../test/JerreaderTestRunner.kt).
TEST_RUNNER = "com.jerreader.android.test/com.jerreader.android.test.JerreaderTestRunner"
STARTUP_RUNS = 11          # the first of every group is dropped
TAB_ROUNDS = 20            # one round: 学习, 设置, 书架
STARTUP_ACTIVITY = "com.jerreader.android/.MainActivity"

# ReaderRealRubyBookTest checks furigana selections in a real Japanese book.
# It runs only when JERREADER_ANDROID_REAL_RUBY_EPUB names the developer's own
# copy, kept outside the repository (safe_ios_validation.py checks the path).
# The book is pushed into the disposable guest for that one class and removed
# right after it.
# The probe methods require different local books, selected one per classes run.
U0_BOOK_PROBES = ("reader.U0BookProbeTest#japanese", "reader.U0BookProbeTest#english", "reader.U0BookProbeTest#cold")
REAL_RUBY_CLASS = "reader.ReaderRealRubyBookTest"
REAL_RUBY_DEVICE_PATH = "/data/local/tmp/JerreaderRealRubyBook.epub"
# 2.10.0: the writing-direction checks on the same book (cold starts, chapter
# jumps, page turns and 排版方向 switches, paginated and scrolling). It reads
# the book from the same staged path, so it runs between the push and the removal.
REAL_WRITING_MODE_CLASS = "reader.ReaderRealBookWritingModeTest"
# 2.10.0 the reading window on the same book, for the user's two pictures (2 tests):
# a tapped sentence's window in vertical text keeps clear of the tapped column, stays on the
# screen and shows whole rows, and a sentence that begins with a one-kanji ruby at the end of
# a line (horizontal) is painted as one outline. The page names the sentences by geometry;
# nothing of the book's text is written down. Runs between the push and the removal as well.
REAL_WINDOW_CLASS = "reader.ReaderRealBookWindowTest"
# 2.10.0 R5: the developer's own photos for PhotoScanFlowTest's real-photo test (31 of them), a folder of pictures given
# by JERREADER_ANDROID_PHOTO_DIR (scope classes only; safe_ios_validation.py checks it is outside the repository). The
# files are pushed into the disposable guest's /data/local/tmp for the classes named, handed to the test as
# `-e jerreaderPhotoDir <that folder>`, and removed right after. Name the class with
# JERREADER_ANDROID_TEST_CLASSES=library.PhotoScanFlowTest#realPhotosThroughReviewFrameRotateDeleteAndConfirm.
PHOTO_DIR_DEVICE_PATH = "/data/local/tmp/jerreader-photos"


def review_first_screenshots(output, timeout=180):
    """Opt-in checkpoint inside the existing monitored job, scoped to its fresh output directory."""
    pictures = output / "screenshots"
    if not pictures.is_dir() or not any(pictures.glob("*.png")):
        raise RuntimeError("First task supplied no screenshots to review")
    approval = output / "screenshots-approved"
    if approval.exists():
        raise RuntimeError("Stale screenshot approval")
    print("Review first screenshots in %s, then create %s within %ss" % (pictures, approval, timeout), flush=True)
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if approval.is_file() and not approval.is_symlink():
            return
        time.sleep(1)
    raise RuntimeError("First screenshot review timed out")


def preserve_screenshots(command, output, label):
    # Pull into a fresh path: adb nests the remote directory when its target
    # already exists. Merge only after a successful pull, keeping earlier
    # evidence if a later task or its cleanup is interrupted.
    snapshot = output / ("screenshot-snapshot-" + label)
    command(["pull", "/sdcard/Android/data/com.jerreader.android/files/learning-ui", str(snapshot)])
    destination = output / "screenshots"
    destination.mkdir(exist_ok=True)
    # Android returns every file from previous tasks at every pull. Reuse
    # identical bytes within this completed run and publish new versions by
    # rename, never by truncating an earlier snapshot. A partial pull above
    # leaves the published directory alone.
    import tempfile
    with tempfile.TemporaryDirectory(dir=output) as scratch:
        for path in snapshot.iterdir():
            if path.is_symlink() or not path.is_file():
                continue
            current = destination / path.name
            temp = Path(scratch) / path.name
            if (current.is_file() and not current.is_symlink()
                    and current.stat().st_size == path.stat().st_size
                    and current.read_bytes() == path.read_bytes()):
                try:
                    os.link(current, temp)
                except OSError:
                    continue  # A volume without hard links still has both copies.
                os.replace(temp, path)
                continue
            # The pulled snapshot itself remains a separate copy.
            shutil.copyfile(path, temp)
            os.replace(temp, current)

def prepare_font(command, desired):
    """Query the live guest even if the previous test requested the same scale."""
    def current():
        return command(["shell", "settings", "get", "system", "font_scale"]).strip()
    if current() == desired:
        return False
    command(["shell", "settings", "put", "system", "font_scale", desired])
    time.sleep(2)  # System UI may restart after a real configuration change.
    if current() != desired:
        raise RuntimeError("Android font scale did not settle at " + desired)
    return True


@contextmanager
def probe_back_gesture(command, test_class):
    """A swipe in three-button mode cannot rule out a back-gesture conflict."""
    if test_class != "ui.U0ProbeTest#lensDockAndReveal":
        yield
        return
    target = "com.android.internal.systemui.navbar.gestural"
    listing = command(["shell", "cmd", "overlay", "list"])
    # AOSP can use the framework's three-button default with no selected
    # mode overlay. Transparency belongs to a different overlay category.
    def active(text):
        return [m[1] for line in text.splitlines() if (m := re.fullmatch(
            r"\[x\] (com\.android\.internal\.systemui\.navbar\.(?:threebutton|twobutton|gestural\w*))",
            line.strip()))]

    enabled = active(listing)
    print("U0 navbar overlays:", [s.strip() for s in listing.splitlines() if ".navbar." in s], flush=True)
    if len(enabled) > 1 or target not in listing.split():
        print("U0 gesture mode unavailable; retain current navigation and report it", flush=True)
        yield
        return

    def switch(package):
        if package:
            command(["shell", "cmd", "overlay", "enable-exclusive", "--category", package])
        else:
            command(["shell", "cmd", "overlay", "disable", target])
        time.sleep(2)
        if active(command(["shell", "cmd", "overlay", "list"])) != ([package] if package else []):
            raise RuntimeError("Navigation overlay did not settle at " + (package or "default"))

    try:
        if enabled != [target]:
            switch(target)
        mode = command(["shell", "settings", "get", "secure", "navigation_mode"]).strip()
        print("U0 navigation_mode=" + mode + " overlay=" + target, flush=True)
        yield
    finally:
        if enabled != [target]:
            switch(enabled[0] if enabled else None)
            print("U0 restored navigation overlay=" + (enabled[0] if enabled else "default"), flush=True)


@contextmanager
def probe_animation_scale(command, test_class):
    """Only the motion probes in this disposable guest need real animator time."""
    if test_class not in ("ui.U0ProbeTest#lensDockAndReveal", "ui.U0ProbeTest#shelfTouchAndMenu",
                          "reader.U0BookProbeTest#cold", "reader.ReaderWindowAcceptanceTest",
                          U6_FIFTY, "reader.ReaderWindowAcceptanceTest#english", "reader.ReaderWindowAcceptanceTest#japanese",
                          "reader.ReaderWindowAcceptanceTest#sentenceClip", "reader.ReaderWindowAcceptanceTest#chapters",
                          "reader.ReaderWindowTest#turnEnglishPaper", "reader.ReaderWindowTest#turnJapanesePaper",
                          "reader.ReaderWindowTest#sentenceOpeningClip", "reader.ReaderWindowTest#turnAcrossChaptersAndBack",
                          "learning.LearningUiParityTest#nativeThemeChoicesPersist",
                          "parity.U6ReaderShotsTest#selectInkTwentyTimes",
                          "parity.U6LearnShotsTest#remainingDarkWeeks",
                          "parity.U6LearnShotsTest#remainingAmberWeeks",
                          "parity.U6LearnShotsTest#remainingGraphiteWeeks",
                          "parity.U6LearnShotsTest#weeksNative", "parity.U6LearnShotsTest#weeksOcean",
                          "parity.U6LearnShotsTest#weeksWisteria", "parity.U6LearnShotsTest#weeksAmber",
                          "parity.U6LearnShotsTest#weeksGraphite",
                          "parity.U6LearnShotsTest#weeksNativeDark", "parity.U6LearnShotsTest#weeksOceanDark",
                          "parity.U6LearnShotsTest#weeksWisteriaDark", "parity.U6LearnShotsTest#weeksAmberDark",
                          "parity.U6LearnShotsTest#weeksGraphiteDark",
                          "parity.U6ReaderShotsTest#inkNative", "parity.U6ReaderShotsTest#inkOcean",
                          "parity.U6ReaderShotsTest#inkWisteria", "parity.U6ReaderShotsTest#inkAmber",
                          "parity.U6ReaderShotsTest#inkGraphite"):
        yield
        return

    def current():
        return command(["shell", "settings", "get", "global", "animator_duration_scale"]).strip()

    def set_checked(scale):
        command(["shell", "settings", "put", "global", "animator_duration_scale", scale])
        if float(current()) != float(scale):
            raise RuntimeError("Animator scale did not settle at " + scale)
        print(test_class + " animator_duration_scale=" + scale, flush=True)

    original = current()
    if original not in ("0", "0.0", "1", "1.0"):
        raise RuntimeError("Unexpected test animator scale " + original)
    try:
        set_checked("1")
        yield
    finally:
        set_checked(original)


def save_class_results(output, rows):
    # Publish a complete prefix even if a later class times out or the host stops.
    lines = ["class\tpassed\tfailed\tcrash\ttimeout\tskipped\tseconds\tstatus"]
    lines += ["\t".join(str(item) for item in row) for row in rows]
    tmp = output / ".class-results.tmp"
    tmp.write_text("\n".join(lines) + "\n")
    tmp.replace(output / "class-results.tsv")


def verify_report(text, minimum_tests=None):
    matches = re.findall(r"OK \((\d+) tests?\)", text)
    if not matches or sum(map(int, matches)) < 1 or text.count("INSTRUMENTATION_CODE: -1") != len(matches) or any(
        value in text for value in ("FAILURES!!!", "INSTRUMENTATION_FAILED", "Process crashed")):
        raise RuntimeError("Android instrumentation did not report passing tests with zero failures")
    count = sum(map(int, matches))
    if minimum_tests is not None and (count < minimum_tests or
        len(re.findall(r"^INSTRUMENTATION_STATUS_CODE: 0\s*$", text, re.MULTILINE)) != count):
        raise RuntimeError("The reviewed Android test set was not fully executed without skips")
    return count

def verify_build_stamp(text, expected):
    """2.10.0 R2: every instrumentation process prints JERREADER_TEST_STAMP=<test package> APP=<app package>
    (JerreaderTestRunner); both must be the stamp the build left, else the run went to an old package."""
    found = re.findall(r"JERREADER_TEST_STAMP=(\S+) APP=(\S+)", text)
    if not found:
        raise RuntimeError("STALE_TEST_BINARY: the instrumentation output has no JERREADER_TEST_STAMP line")
    for test_stamp, app_stamp in found:
        if test_stamp != expected or app_stamp != expected:
            raise RuntimeError("STALE_TEST_BINARY: test package %s, app %s, but this build is %s" % (test_stamp, app_stamp, expected))
    return found

def verify_guest_startup(windows, events):
    if "WINDOW MANAGER WINDOWS" not in windows or "DUMP TIMEOUT" in windows or not events.strip():
        raise RuntimeError("Android guest startup diagnostics were incomplete; no tests were launched")
    if "Application Not Responding" in windows or re.search(r"\bam_anr\s*:", events):
        raise RuntimeError("Android guest reported a boot/service ANR; no tests were launched")

def prepare_offline_guest(command):
    # ConnectivityService supports airplane mode even on AOSP guests without
    # a telephony Binder service. Wi-Fi may remain enabled in airplane mode.
    command(["shell", "cmd", "connectivity", "airplane-mode", "enable"])
    command(["shell", "svc", "wifi", "disable"])

def verify_offline_guest(command):
    airplane = command(["shell", "settings", "get", "global", "airplane_mode_on"]).strip()
    wifi = command(["shell", "settings", "get", "global", "wifi_on"]).strip()
    if airplane != "1" or wifi != "0":
        raise RuntimeError("Offline guest preparation was not confirmed; tests were not launched")

def prepare_followup_batch(command, process, check_startup, number):
    """Reset only this run's two packages, keeping the owned guest and the same instrumentation APKs."""
    if process.poll() is not None:
        raise RuntimeError("The owned Android guest exited between batches")
    issue = guard.unsafe(guard.health(), starting=True)
    if issue:
        raise RuntimeError(issue)
    verify_offline_guest(command)
    check_startup("batch-" + str(number))
    for package in ("com.jerreader.android.test", "com.jerreader.android"):
        if command(["shell", "pm", "clear", package]).strip() != "Success":
            raise RuntimeError("Could not reset temporary Android batch data: " + package)
    verify_offline_guest(command)


def clean_temporary_test_apps(command):
    # Called only after creating our owned read-only guest. A base AVD can hold
    # a newer Jerreader; replacing its temporary overlay avoids downgrades and
    # signature conflicts without changing the original AVD or other packages.
    packages = command(["shell", "pm", "list", "packages"]).splitlines()
    for package in ("com.jerreader.android.test", "com.jerreader.android"):
        if "package:" + package in packages:
            if command(["uninstall", package]).strip() != "Success":
                raise RuntimeError("Could not reset a test package in the temporary guest")

PACKAGE = "com.jerreader.android"
SMOKE_TITLE = "读鼠发布冒烟测试"
# Release is split by ABI. The x86_64 split is what this Mac's emulator can run;
# packaging delivers the arm64-v8a split only after checking that both carry
# identical DEX, resources and assets.
DEBUG_APK = "androidApp/build/outputs/apk/debug/androidApp-x86_64-debug.apk"
RELEASE_APK = "androidApp/build/outputs/apk/release/androidApp-x86_64-release.apk"

def smoke_epub():
    """A tiny valid EPUB 3 with Japanese and Chinese text, built in memory."""
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, "w") as archive:
        archive.writestr(zipfile.ZipInfo("mimetype"), "application/epub+zip", compress_type=zipfile.ZIP_STORED)
        def add(name, text):
            archive.writestr(name, text.encode("utf-8"), compress_type=zipfile.ZIP_DEFLATED)
        add("META-INF/container.xml", '<?xml version="1.0" encoding="UTF-8"?>'
            '<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles>'
            '<rootfile full-path="EPUB/package.opf" media-type="application/oebps-package+xml"/>'
            '</rootfiles></container>')
        add("EPUB/package.opf", '<?xml version="1.0" encoding="UTF-8"?>'
            '<package version="3.0" unique-identifier="id" xmlns="http://www.idpf.org/2007/opf">'
            '<metadata xmlns:dc="http://purl.org/dc/elements/1.1/">'
            '<dc:identifier id="id">jerreader-release-smoke</dc:identifier>'
            '<dc:title>' + SMOKE_TITLE + '</dc:title><dc:language>ja</dc:language>'
            '<meta property="dcterms:modified">2026-01-01T00:00:00Z</meta></metadata>'
            '<manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>'
            '<item id="c1" href="c1.xhtml" media-type="application/xhtml+xml"/></manifest>'
            '<spine><itemref idref="c1"/></spine></package>')
        add("EPUB/nav.xhtml", '<?xml version="1.0" encoding="UTF-8"?><html xmlns="http://www.w3.org/1999/xhtml" '
            'xmlns:epub="http://www.idpf.org/2007/ops"><head><title>目次</title></head><body>'
            '<nav epub:type="toc"><ol><li><a href="c1.xhtml">第一章</a></li></ol></nav></body></html>')
        add("EPUB/c1.xhtml", '<?xml version="1.0" encoding="UTF-8"?><html xmlns="http://www.w3.org/1999/xhtml" '
            'xml:lang="ja"><head><title>第一章</title></head><body><h1>第一章</h1>'
            '<p>吾輩は猫である。名前はまだ無い。</p><p>这是发布前的冒烟测试。</p></body></html>')
    return buffer.getvalue()

def smoke_pdf():
    """A one-page PDF with a correct cross-reference table."""
    content = b"BT /F1 24 Tf 72 760 Td (Jerreader release smoke PDF) Tj ET"
    objects = [
        b"<< /Type /Catalog /Pages 2 0 R >>",
        b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
        b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Contents 4 0 R "
        b"/Resources << /Font << /F1 5 0 R >> >> >>",
        b"<< /Length " + str(len(content)).encode() + b" >>\nstream\n" + content + b"\nendstream",
        b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
        b"<< /Title (Jerreader release smoke PDF) >>",
    ]
    data = bytearray(b"%PDF-1.4\n")
    offsets = []
    for number, body in enumerate(objects, 1):
        offsets.append(len(data))
        data += str(number).encode() + b" 0 obj\n" + body + b"\nendobj\n"
    start = len(data)
    data += b"xref\n0 " + str(len(objects) + 1).encode() + b"\n0000000000 65535 f \n"
    for offset in offsets:
        data += ("%010d 00000 n \n" % offset).encode()
    data += (b"trailer\n<< /Size " + str(len(objects) + 1).encode() + b" /Root 1 0 R /Info 6 0 R >>\n"
             b"startxref\n" + str(start).encode() + b"\n%%EOF\n")
    return bytes(data)

def resumed_activity(activities):
    """Name of the resumed Jerreader activity in `dumpsys activity activities`, if any."""
    match = re.search(r"(?:topResumedActivity=|ResumedActivity: ?)ActivityRecord\{[^}]*?\b"
                      + re.escape(PACKAGE) + r"/([.\w$]+)", activities)
    return match[1] if match else None

def node_center(hierarchy, label):
    """Centre of the first on-screen node whose text or description is exactly `label`."""
    for node in ElementTree.fromstring(hierarchy).iter("node"):
        if label in (node.get("text"), node.get("content-desc")):
            bounds = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.get("bounds", ""))
            if bounds:
                left, top, right, bottom = map(int, bounds.groups())
                if right > left and bottom > top:
                    return (left + right) // 2, (top + bottom) // 2
    raise RuntimeError("Release UI did not show " + label)

def node_centers(hierarchy, label):
    """Centres of every on-screen node whose text or description is exactly `label`, as (x, y, bounds)."""
    found = []
    for node in ElementTree.fromstring(hierarchy).iter("node"):
        if label in (node.get("text"), node.get("content-desc")):
            bounds = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.get("bounds", ""))
            if bounds:
                left, top, right, bottom = map(int, bounds.groups())
                if right > left and bottom > top:
                    found.append(((left + right) // 2, (top + bottom) // 2, node.get("bounds")))
    return found

def tab_center(hierarchy, label):
    """The tab bar's node for `label`: of several nodes with the same words (a page title, say) the lowest one."""
    found = node_centers(hierarchy, label)
    if not found: raise RuntimeError("Release UI did not show " + label)
    return max(found, key=lambda item: item[1])

def release_tab_center(hierarchy, label, expand):
    """A collapsed dock only expands on first tap. Never treat a page title as the tab."""
    if node_centers(hierarchy, "展开底栏"):
        hierarchy = expand(*node_center(hierarchy, "展开底栏"))
        if node_centers(hierarchy, "展开底栏"):
            raise RuntimeError("Release dock did not expand")
    return tab_center(hierarchy, label)[:2]

def release_learning_records(command, output, version):
    """Use the offline sample in the previous Release only. Read the notebook in both."""
    prefix = "release-%d-" % version
    package = command(["shell", "dumpsys", "package", PACKAGE])
    if not re.search(r"\bversionCode=" + str(version) + r"\b", package):
        raise RuntimeError("Wrong installed version for " + prefix)
    evidence = [line.strip() for line in package.splitlines() if line.strip().startswith(
        ("versionCode=", "versionName=", "dataDir=", "firstInstallTime=", "appId=", "userId="))]
    (output / (prefix + "installed.txt")).write_text("\n".join(evidence) + "\n")

    def read(label, *required, absent=None):
        target = "/data/local/tmp/jerreader-release-learning.xml"
        deadline = time.monotonic() + 30
        while True:
            command(["shell", "rm", "-f", target])
            command(["shell", "uiautomator", "dump", target])
            xml = command(["shell", "cat", target])
            (output / (prefix + label + ".xml")).write_text(xml)
            if (all(node_centers(xml, item) for item in required) and
                    not (absent and node_centers(xml, absent))):
                return xml
            if time.monotonic() >= deadline:
                raise RuntimeError("Unexpected Release notebook state: " + prefix + label)
            time.sleep(0.4)

    def capture(label):
        name = prefix + label + ".png"
        temp = "/data/local/tmp/" + name
        command(["shell", "screencap", "-p", temp])
        command(["pull", temp, str(output / "screenshots" / ("android-" + name))])

    def tap(x, y):
        command(["shell", "input", "tap", str(x), str(y)])
        time.sleep(0.5)

    def expand(x, y):
        tap(x, y)
        return read("expanded", "学习", "书架")

    tap(*release_tab_center(read("shelf"), "学习", expand))
    if version == 95:
        tap(*node_center(read("empty", "看演示"), "看演示"))
        save = "收藏词并存入语法库"
        tap(*node_center(read("suggestions", "找到 6 个词、2 个语法点", save), save))
    today = read("today", "词句本", absent="整理建议")
    tap(*node_center(today, "词句本"))
    words = {"散歩", "約束", "守る", "試合", "手紙", "慣れる"}
    missing = words.copy()
    for page in range(4):
        label = "words-%d" % page
        xml = read(label, "语法", "新词")
        capture(label)
        missing -= {word for word in words if node_centers(xml, word)}
        if not missing:
            break
        if page < 3:
            # Scroll inside the list, away from the fixed tabs and the dock.
            root = ElementTree.fromstring(xml).find("node")
            left, top, right, bottom = map(int, re.findall(r"\d+", root.get("bounds")))
            x = str((left + right) // 2)
            y = lambda pct: str(top + (bottom - top) * pct // 100)
            command(["shell", "input", "swipe", x, y(72), x, y(44), "450"])
    if missing:
        raise RuntimeError("Missing Release words: " + str(sorted(missing)))
    tap(*node_center(xml, "语法"))
    grammar = ("〜にもかかわらず", "〜そうに見える")
    xml = read("grammar", "语法点库", *grammar)
    capture("grammar")
    tap(*release_tab_center(xml, "书架", expand))
    if SMOKE_TITLE not in read("returned", "书架", "导入电子书"):
        raise RuntimeError("Missing Release book after checking the notebook")
    print("Release %d notebook: " % version + ", ".join(sorted(words) + list(grammar)), flush=True)

def parse_start_report(text):
    """am start -W: TotalTime, WaitTime (ms) and LaunchState; refuses a start that was not ok."""
    if "Status: ok" not in text: raise RuntimeError("am start -W did not report Status: ok")
    values = {}
    for key in ("TotalTime", "WaitTime"):
        match = re.search(r"^" + key + r": (\d+)\s*$", text, re.MULTILINE)
        if not match: raise RuntimeError("am start -W did not report " + key)
        values[key] = int(match[1])
    state = re.search(r"^LaunchState: (\w+)", text, re.MULTILINE)
    values["LaunchState"] = state[1] if state else None
    return values

def parse_displayed(logcat):
    """The last 'Displayed com.jerreader.android/...: +1s234ms' line of a logcat dump, in ms (None if absent)."""
    last = None
    for line in logcat.splitlines():
        match = re.search(r"Displayed " + re.escape(PACKAGE) + r"/\S+: \+(?:(\d+)s)?(?:(\d+)ms)?", line)
        if match and (match[1] or match[2]):
            last = int(match[1] or 0) * 1000 + int(match[2] or 0)
    return last

def parse_gfxinfo(text):
    """Frame statistics of `dumpsys gfxinfo <package>` (total, janky count and percent, percentiles in ms)."""
    def number(pattern, kind=int):
        match = re.search(pattern, text)
        return kind(match[1]) if match else None
    return dict(
        total_frames=number(r"Total frames rendered: (\d+)"),
        janky_frames=number(r"Janky frames: (\d+)"),
        janky_percent=number(r"Janky frames: \d+ \(([\d.]+)%\)", float),
        p50_ms=number(r"50th percentile: (\d+)ms"), p90_ms=number(r"90th percentile: (\d+)ms"),
        p95_ms=number(r"95th percentile: (\d+)ms"), p99_ms=number(r"99th percentile: (\d+)ms"),
        missed_vsync=number(r"Number Missed Vsync: (\d+)"), slow_ui_thread=number(r"Number Slow UI thread: (\d+)"),
        slow_draw=number(r"Number Slow issue draw commands: (\d+)"),
        frame_deadline_missed=number(r"Number Frame deadline missed: (\d+)"),
    )

def median(values):
    ordered = sorted(values)
    middle = len(ordered) // 2
    return ordered[middle] if len(ordered) % 2 else (ordered[middle - 1] + ordered[middle]) / 2

def verify_no_release_crash(crashes, pid_before, pid_after):
    if "Process: " + PACKAGE in crashes or ("FATAL EXCEPTION" in crashes and PACKAGE in crashes):
        raise RuntimeError("Release APK crashed during the smoke test")
    if not re.fullmatch(r"[0-9]+", pid_after.strip()) or pid_after.strip() != pid_before.strip():
        raise RuntimeError("Release APK process restarted or died during the smoke test")

def verify_release_launch(start, hierarchy, pid):
    if "Status: ok" not in start or not re.fullmatch(r"[0-9]+", pid.strip()):
        raise RuntimeError("Release APK did not stay running after launch")
    if not all(value in hierarchy for value in ("com.jerreader.android", "书架", "导入电子书")):
        raise RuntimeError("Release APK did not render its initial library")

def verify_release_reader(hierarchy, label):
    """ReaderActivity alone is not proof: a book that fails to open still lands
    there and shows ReaderFailureView (1.7.0–1.7.1 Release PDFs did)."""
    if PACKAGE not in hierarchy or "无法打开这本书" in hierarchy:
        raise RuntimeError("Release reader could not open the smoke " + label)

def verify_release_components(logcat):
    """ML Kit (OCR, on-device translation) finds its parts through Firebase
    component registrars created by reflection. If R8 strips their
    constructors the app still launches, but every ML Kit call fails later."""
    if "InvalidRegistrarException" in logcat or "Invalid component registrar" in logcat:
        raise RuntimeError("Release APK could not create an ML Kit component registrar")


def upgrade_inputs(folder, candidate, apksigner):
    """Accept only the two x86_64 artifacts of one previous signed build."""
    from package_release_apk import certificate
    proof = json.loads((folder / "build-stamp.json").read_text())
    if proof.get("profile") != "release" or not proof.get("run"):
        raise RuntimeError("Missing previous release provenance")
    signer = certificate(apksigner, candidate)
    pair = []
    for variant in ("debug", "release"):
        apk = folder / ("androidApp-x86_64-" + variant + ".apk")
        expected = proof["artifacts"]["apk/" + variant + "/" + apk.name]
        if (apk.is_symlink() or not apk.is_file() or hashlib.sha256(apk.read_bytes()).hexdigest() != expected
                or certificate(apksigner, apk) != signer):
            raise RuntimeError("Previous APK identity mismatch: " + variant)
        pair.append(apk)
    return pair


# The ordinary selector still runs its file-compatibility test. Only this
# explicit, single-method invocation may install the verified 95/97 test pair.
PAPER_TEST = "reader.ReaderPaperUpgradeTest#persistentReaderPaper"


def paper_upgrade_levels(env, scope, avd, cores):
    if "JERREADER_ANDROID_PAPER_UPGRADE_FROM" not in env:
        return ()
    if (scope != "classes" or avd != guard.PAIRED_AVD or cores != 2 or
            not Path(env["JERREADER_ANDROID_PAPER_UPGRADE_FROM"]).is_absolute() or
            guard.android_test_batches(env) != [[PAPER_TEST]] or
            env.get("JERREADER_SESSION_ALLOW_EXTERNAL_ACTIVITY") == "1" or
            any(env.get("JERREADER_ANDROID_" + key) for key in (
                "UPGRADE_FROM", "REAL_RUBY_EPUB", "PHOTO_DIR")) or
            any(env.get("JERREADER_ANDROID_" + key) == "1" for key in (
                "RELEASE_SMOKE", "CONTINUE_ON_FAILURE", "REVIEW_FIRST"))):
        raise RuntimeError("Paper upgrade requires the isolated QA guest and only " + PAPER_TEST)
    # A diagnosed interruption can be followed by just the unverified levels.
    levels = env.get("JERREADER_ANDROID_PAPER_LEVELS", "0123")
    if not re.fullmatch(r"[0-3]{1,4}", levels) or levels != "".join(sorted(set(levels))):
        raise RuntimeError("Expected distinct ascending paper levels 0 through 3")
    return tuple(map(int, levels))


def paper_upgrade_builds(previous, sdk, expected_stamp):
    from package_release_apk import certificate
    signer = next(p / "apksigner" for p in sorted((sdk / "build-tools").iterdir(), reverse=True)
                  if (p / "apksigner").is_file())
    identity = None
    builds = {}
    for version, root in ((97, ROOT), (95, previous)):
        stamp = root / guard.ANDROID_STAMP_FILE
        tools = guard.inputs.toolchain(root, dict(os.environ, ANDROID_HOME=str(sdk)), "android")
        record = guard.inputs.verify_apks(stamp, guard.inputs.snapshot(root, guard.ANDROID_STAMP_SOURCES), tools)
        if (guard.inputs.project_version(root, True) != "3.0.0 (%d)" % version or
                record.get("profile") != "device" or record["variant"] != "debug" or not record.get("run") or
                (record["stamp"] == expected_stamp) != (version == 97)):
            raise RuntimeError("Unexpected paper upgrade build: %d" % version)
        for name in guard.inputs.ANDROID_APKS:
            apk = stamp.parent / name
            if apk.is_symlink() or not apk.is_file():
                raise RuntimeError("Expected a regular paper upgrade APK")
            signed = certificate(signer, apk)
            if identity is None:
                identity = signed
            if not signed or signed != identity:
                raise RuntimeError("Paper upgrade signing identity mismatch")
        builds[version] = (stamp.parent, record)
    return builds


def install_paper_build(command, build):
    folder, record = build
    for name in (guard.inputs.ANDROID_APKS[0], guard.inputs.ANDROID_APKS[2]):
        apk = folder / name
        if apk.is_symlink() or guard.inputs.file_sha(apk) != record["artifacts"][name]:
            raise RuntimeError("Paper upgrade APK changed before installation")
        if "Success" not in command(["install", "-r", "-t", str(apk)], timeout=120).splitlines():
            raise RuntimeError("Paper upgrade installation failed: " + apk.name)


def run_paper_upgrade(command, output, builds, levels, check_startup):
    """One owned guest. Never clear, uninstall or inject data within a 95 -> 97 pair."""
    for version, (_, record) in builds.items():
        guard.inputs.atomic_json(output / ("paper-%d-build.json" % version), record)
    selector = PACKAGE + "." + PAPER_TEST
    reports = []
    for index, level in enumerate(levels):
        prefix = "paper-%d-" % level
        if index:
            # The previous pair is complete. Only reset the two temporary
            # packages between independent levels, never downgrade in place.
            issue = guard.unsafe(guard.health(), starting=True)
            if issue:
                raise RuntimeError(issue)
            verify_offline_guest(command)
            check_startup("paper-%d" % level)
            clean_temporary_test_apps(command)
            install_paper_build(command, builds[95])
        before = None
        processes = set()
        for phase in ("seed", "installed", "first", "restart"):
            version = 95 if phase == "seed" else 97
            verify_offline_guest(command)
            if phase in ("installed", "restart"):
                command(["shell", "am", "force-stop", PACKAGE])
            if phase == "installed":
                install_paper_build(command, builds[97])
            # run-as only reads the existing directory and preference bytes.
            # No app component is started between install -r and this snapshot.
            home = command(["shell", "run-as", PACKAGE, "pwd"]).strip()
            inode = command(["shell", "run-as", PACKAGE, "stat", "-c", "%d:%i", "."]).strip()
            if not re.fullmatch(r"/data/(?:user/0|data)/" + re.escape(PACKAGE), home) or not re.fullmatch(r"\d+:\d+", inode):
                raise RuntimeError("Unexpected paper upgrade data directory")
            if phase != "installed":
                report = command(["shell", "am", "instrument", "-w", "-r", "-e", "class", selector,
                                  "-e", "installedPaperLevel", str(level), "-e", "paperPhase", phase,
                                  TEST_RUNNER], timeout=1200)
                (output / (prefix + phase + ".txt")).write_text(report)
                reports.append(report)
                (output / "instrumentation.txt").write_text("\n".join(reports))
                print(report, flush=True)
                if verify_report(report, minimum_tests=1) != 1:
                    raise RuntimeError("Expected one paper upgrade method")
                verify_build_stamp(report, builds[version][1]["stamp"])
                cls, method = selector.split("#")
                for key, expected in (("class", cls), ("test", method)):
                    if set(re.findall(r"^INSTRUMENTATION_STATUS: " + key + r"=(.+)$", report, re.M)) != {expected}:
                        raise RuntimeError("Unexpected paper upgrade method")
            data = command(["exec-out", "run-as", PACKAGE, "cat", "shared_prefs/reader.surface.xml"]).encode()
            (output / (prefix + phase + ".xml")).write_bytes(data)
            digest = hashlib.sha256(data).hexdigest()
            if before is None:
                before = (home, inode, data)
            if before != (home, inode, data):
                raise RuntimeError("Paper data directory or preference bytes changed: " + prefix + phase)
            print("PAPER level=%d phase=%s build=%d directory=%s inode=%s sha256=%s" %
                  (level, phase, version, home, inode, digest), flush=True)
            if phase == "installed":
                continue
            status = re.findall(r"^INSTRUMENTATION_STATUS: installedPaper=(.+)$", report, re.M)
            if len(status) != 1:
                raise RuntimeError("Missing unique installed paper reading")
            stage, code, receipt, pid, actual, *readers = status[0].split()
            if phase == "seed":
                identity = receipt
                baseline = readers
            if (stage != phase or code != str(version) or actual != digest or receipt != identity or
                    not re.fullmatch(str(level) + r"/\d+/\d+", receipt) or not pid.isdigit() or pid in processes or
                    readers != baseline or [item.partition("=")[0] for item in readers] != ["novel", "pdf", "comic"]):
                raise RuntimeError("Inconsistent installed paper evidence: " + prefix + phase)
            processes.add(pid)
        check_startup("paper-%d-done" % level)
        print("PAPER level=%d verified in place" % level, flush=True)
    for folder, record in builds.values():
        if guard.inputs.apk_hashes(folder, record["variant"]) != record["artifacts"]:
            raise RuntimeError("Paper upgrade artifacts changed during the test")


def dexopt_state(command):
    """The package's compiler filter lines from `dumpsys package` (recorded with each measured group)."""
    lines = command(["shell", "dumpsys", "package", PACKAGE], timeout=60).splitlines()
    for index, line in enumerate(lines):
        if "Dexopt state" in line:
            return [item.strip() for item in lines[index:index + 8]]
    return []

def measure_startup(command, output, release_app):
    """2.10.0 SPEC 3.7: cold starts of the Release APK (default dexopt state, then after
    `cmd package compile -m speed-profile -f`) and tab-switch frame times. Numbers are for before/after
    comparison on this emulator (software renderer, CPU count in android-device.json); they are not a phone's. The Release shelf
    is empty, so shelf scrolling is not measured here."""
    scales = {name: command(["shell", "settings", "get", "global", name]).strip()
              for name in ("window_animation_scale", "transition_animation_scale", "animator_duration_scale")}
    result = dict(scope="startup", package=PACKAGE, activity=STARTUP_ACTIVITY, apk=release_app.name,
                  apk_bytes=release_app.stat().st_size,
                  screen=command(["shell", "wm", "size"]).strip(), density=command(["shell", "wm", "density"]).strip(),
                  animation_scales=scales, runs_per_group=STARTUP_RUNS, runs_dropped=1, tab_rounds=TAB_ROUNDS,
                  shelf_scrolling="not measured: the Release package's shelf is empty", groups={}, tabs={})
    sha = hashlib.sha256()
    with release_app.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""): sha.update(block)
    result["apk_sha256"] = sha.hexdigest()
    command(["logcat", "-b", "crash", "-c"])
    installed = command(["install", "-r", str(release_app)], timeout=180)
    if "Success" not in installed: raise RuntimeError("Release APK installation was not confirmed")
    # The first start builds the database and installs the baseline profile; it is not counted.
    command(["shell", "am", "start", "-W", "-S", "-n", STARTUP_ACTIVITY], timeout=90)
    time.sleep(15)
    def dump():
        command(["shell", "rm", "-f", "/data/local/tmp/jerreader-startup-ui.xml"])
        command(["shell", "uiautomator", "dump", "/data/local/tmp/jerreader-startup-ui.xml"], timeout=60)
        return command(["shell", "cat", "/data/local/tmp/jerreader-startup-ui.xml"])
    def cold_starts(group):
        runs = []
        for index in range(STARTUP_RUNS):
            command(["logcat", "-c"])
            command(["shell", "am", "force-stop", PACKAGE])
            time.sleep(2)
            start = parse_start_report(command(["shell", "am", "start", "-W", "-S", "-n", STARTUP_ACTIVITY], timeout=90))
            displayed = None
            for _ in range(6):
                time.sleep(1)
                displayed = parse_displayed(command(["logcat", "-d"], timeout=60))
                if displayed is not None: break
            runs.append(dict(index=index + 1, counted=index > 0, displayed_ms=displayed, **start))
            time.sleep(3)
        kept = [run for run in runs if run["counted"]]
        summary = dict(runs=runs, dexopt=dexopt_state(command))
        for key in ("TotalTime", "WaitTime", "displayed_ms"):
            values = [run[key] for run in kept if run[key] is not None]
            summary[key + "_values"] = values
            summary[key + "_median"] = median(values) if values else None
            summary[key + "_min_max"] = [min(values), max(values)] if values else None
        summary["not_cold"] = [run["index"] for run in kept if run["LaunchState"] != "COLD"]
        result["groups"][group] = summary
        print("STARTUP_MEDIAN group=%s TotalTime=%s WaitTime=%s Displayed=%s n=%d" % (
            group, summary["TotalTime_median"], summary["WaitTime_median"], summary["displayed_ms_median"], len(kept)), flush=True)
    def tab_switching(label):
        command(["shell", "am", "start", "-W", "-n", STARTUP_ACTIVITY], timeout=90)
        time.sleep(3)
        hierarchy = dump()
        spots = {tab: tab_center(hierarchy, tab) for tab in ("书架", "学习", "设置")}
        command(["shell", "dumpsys", "gfxinfo", PACKAGE, "reset"])
        for _ in range(TAB_ROUNDS):
            for tab in ("学习", "设置", "书架"):
                command(["shell", "input", "tap", str(spots[tab][0]), str(spots[tab][1])])
                time.sleep(0.6)
        time.sleep(1)
        text = command(["shell", "dumpsys", "gfxinfo", PACKAGE], timeout=60)
        (output / ("startup-gfxinfo-" + label + ".txt")).write_text(text)
        if "导入电子书" not in dump(): raise RuntimeError("Tab switching did not end on the shelf")
        verify_no_release_crash(command(["logcat", "-b", "crash", "-d"]), "1", "1")
        stats = parse_gfxinfo(text)
        stats["tab_positions"] = {tab: spot[2] for tab, spot in spots.items()}
        result["tabs"][label] = stats
        print("STARTUP_TABS label=%s %s" % (label, json.dumps({k: v for k, v in stats.items() if k != "tab_positions"})), flush=True)
    cold_starts("default")
    tab_switching("default")
    compiled = command(["shell", "cmd", "package", "compile", "-m", "speed-profile", "-f", PACKAGE], timeout=300)
    result["compile_speed_profile"] = compiled.strip()
    cold_starts("speed-profile")
    tab_switching("speed-profile")
    # Extra, outside the brief: the same tab switches with animations on (the guest runs with them off).
    for name in scales: command(["shell", "settings", "put", "global", name, "1"])
    tab_switching("speed-profile-animations-1")
    for name in scales: command(["shell", "settings", "put", "global", name, "0"])
    (output / "startup-result.json").write_text(json.dumps(result, indent=2, ensure_ascii=False) + "\n")
    lines = ["Cold start of the Release APK (%s, %s, %s), %d runs per group, first dropped; animation scales %s" % (
        release_app.name, result["screen"], result["density"], STARTUP_RUNS, scales)]
    for group, summary in result["groups"].items():
        lines.append("%s: TotalTime median %s ms %s; WaitTime median %s ms %s; Displayed median %s ms %s" % (
            group, summary["TotalTime_median"], summary["TotalTime_values"], summary["WaitTime_median"],
            summary["WaitTime_values"], summary["displayed_ms_median"], summary["displayed_ms_values"]))
    for label, stats in result["tabs"].items():
        lines.append("tabs %s (%d switches): janky %s (%s%%), p50 %s p90 %s p95 %s p99 %s ms, total frames %s" % (
            label, TAB_ROUNDS * 3, stats["janky_frames"], stats["janky_percent"], stats["p50_ms"], stats["p90_ms"],
            stats["p95_ms"], stats["p99_ms"], stats["total_frames"]))
    lines.append("shelf scrolling: not measured (the Release shelf is empty)")
    (output / "startup-summary.txt").write_text("\n".join(lines) + "\n")
    print("\n".join(lines), flush=True)

def guest_cores(env):
    """Pick the CPU count for one read-only emulator, without editing the AVD."""
    value = env.get("JERREADER_ANDROID_GUEST_CORES", "2")
    if value not in ("2", "4"):
        raise RuntimeError("JERREADER_ANDROID_GUEST_CORES must be 2 or 4")
    return int(value)


def main():
    destination, output_arg, scope = sys.argv[1:]
    if scope not in ("full", "ui", "ruby", "data", "pdf", "regression", "startup", "screens", "u6", "classes"): raise RuntimeError("Unexpected Android validation scope")
    match = re.fullmatch(r"platform=Android,serial=(emulator-5580),avd=([A-Za-z0-9_-]+)", destination)
    if not match or os.environ.get("JERREADER_ALLOW_SIMULATOR") != "1":
        raise RuntimeError("Missing approved single emulator destination")
    # Inherit the process group created by Supervisor.run; its monitor owns all descendants.
    parent = subprocess.check_output(["/bin/ps", "-p", str(os.getppid()), "-o", "args="], text=True)
    if "safe_ios_validation.py" not in parent:
        raise RuntimeError("Use scripts/safe_android_build.sh test; never run this helper directly")
    output = Path(output_arg).resolve()
    if output.parent != (guard.inputs.data_root(ROOT) / "SafeValidationLogs").resolve():
        raise RuntimeError("Unexpected report directory")
    serial, avd = match.groups()
    batches = guard.android_test_batches(os.environ) if scope == "classes" else []
    # Never take ownership of an already running guest. Group boundaries are
    # offsets in the same ordered, uniquely numbered instrumentation reports.
    boundaries = {}
    offset = 0
    for number, batch in enumerate(batches, 1):
        boundaries[offset] = number
        offset += len(batch)
    cores = guest_cores(os.environ)
    sdk = guard.inputs.device_tools(ROOT, os.environ)
    adb = sdk / "platform-tools/adb"
    emulator = sdk / "emulator/emulator"
    app = ROOT / DEBUG_APK
    test = ROOT / "androidApp/build/outputs/apk/androidTest/debug/androidApp-debug-androidTest.apk"
    release_smoke = os.environ.get("JERREADER_ANDROID_RELEASE_SMOKE") == "1"
    release_app = ROOT / RELEASE_APK
    upgrade = os.environ.get("JERREADER_ANDROID_UPGRADE_FROM")
    check_learning = os.environ.get("JERREADER_ANDROID_UPGRADE_LEARNING") == "1"
    if check_learning and (not upgrade or avd != guard.PAIRED_AVD or cores != 2):
        raise RuntimeError("The Release learning check needs an in-place upgrade on the QA guest")
    if upgrade:
        if not release_smoke or scope != "classes":
            raise RuntimeError("Upgrade verification requires classes and the Release smoke")
        signer = next(p / "apksigner" for p in sorted((sdk / "build-tools").iterdir(), reverse=True)
                      if (p / "apksigner").is_file())
        previous_debug, previous_release = upgrade_inputs(Path(upgrade), release_app, signer)
    startup = scope == "startup"
    expected_stamp = os.environ.get("JERREADER_EXPECTED_BUILD_STAMP", "")
    if not startup and not expected_stamp: raise RuntimeError("STALE_TEST_BINARY: no expected build stamp from the entry")
    if expected_stamp: (output / "build-stamp.txt").write_text(expected_stamp + "\n")
    # "startup" measures the Release package alone, so it needs neither the Debug package nor the test package.
    for path in (adb, emulator, *([] if startup else [app, test]), *([release_app] if release_smoke or startup else [])):
        if not path.is_file(): raise RuntimeError("Required prebuilt artifact or SDK tool missing: " + str(path))
    real_ruby = os.environ.get("JERREADER_ANDROID_REAL_RUBY_EPUB", "")
    real_ruby_book = Path(real_ruby) if real_ruby else None
    if real_ruby_book and (scope not in ("full", "ruby", "classes") or not real_ruby_book.is_file()):
        raise RuntimeError("The real ruby EPUB needs scope full or ruby and an existing file")
    photo_dir = os.environ.get("JERREADER_ANDROID_PHOTO_DIR", "")
    photo_folder = Path(photo_dir) if photo_dir else None
    if photo_folder and (scope != "classes" or not photo_folder.is_dir()):
        raise RuntimeError("The real photos need scope classes and an existing folder")
    paper_levels = paper_upgrade_levels(os.environ, scope, avd, cores)
    if paper_levels:
        paper_builds = paper_upgrade_builds(Path(os.environ["JERREADER_ANDROID_PAPER_UPGRADE_FROM"]), sdk, expected_stamp)

    def command(args, timeout=60):
        if (len(batches) > 1 or paper_levels) and process.poll() is not None:
            raise RuntimeError("The owned Android guest exited; refusing to address another process")
        kind = ("instrument" if args[:3] == ["shell", "am", "instrument"] else
                "evidence" if args[:1] in (["pull"], ["exec-out"]) else
                "installation" if args[:1] == ["install"] else
                "fixture" if args[:1] == ["push"] else None)
        start = time.monotonic()
        try:
            result = subprocess.run([str(adb), "-s", serial, *args], text=True, stdout=subprocess.PIPE,
                                    stderr=subprocess.STDOUT, timeout=timeout)
            if result.returncode:
                raise RuntimeError(result.stdout)
            return result.stdout
        finally:
            if kind:
                timing(kind, start)
    def timing(kind, start, **details):
        with (output / "device-times.jsonl").open("a") as stream:
            stream.write(json.dumps(dict(phase=kind, seconds=round(time.monotonic() - start, 3), **details)) + "\n")
    def wait_for_stable_resources(label):
        started = time.monotonic()
        # Same rule as Supervisor.cooldown: memory/disk stop the run, load only
        # delays it for a bounded time (user decision, 2026-11-13).
        print(label + "; waiting up to 5 minutes for 30 continuous seconds of stable resources", flush=True)
        stable_since = None
        deadline = time.monotonic() + guard.COOL_TIMEOUT
        while True:
            sample = guard.health()
            reason = guard.unsafe(sample, starting=True)
            if reason: raise RuntimeError(reason)
            now = time.monotonic()
            stable_since = (stable_since if stable_since is not None else now) if guard.cool(
                sample, allow_high_load=os.environ.get("JERREADER_SESSION_ALLOW_HIGH_LOAD") == "1") else None
            if stable_since is not None and now - stable_since >= guard.COOL_SECONDS: break
            if now >= deadline:
                print(label + "; load did not settle (load=%.2f); continuing" % sample["load"], flush=True)
                break
            time.sleep(guard.POLL_SECONDS)
        timing("settle", started, label=label)
    def check_guest_startup(label):
        windows = command(["shell", "dumpsys", "window", "windows"])
        events = command(["logcat", "-b", "events", "-d"])
        (output / ("android-" + label + "-windows.txt")).write_text(windows)
        (output / ("android-" + label + "-events.txt")).write_text(events)
        verify_guest_startup(windows, events)
    inventory = subprocess.check_output([str(adb), "-s", serial, "devices"], text=True)
    if serial in inventory: raise RuntimeError("Selected emulator is already active; nothing was changed")
    with (output / "emulator.log").open("w") as stream:
        process = subprocess.Popen([str(emulator), "-avd", avd, "-port", "5580", "-read-only",
            "-no-snapshot", "-no-window", "-no-audio", "-no-boot-anim", "-gpu", "swiftshader",
            "-feature", "-Vulkan", "-cores", str(cores), "-memory", "2048"], stdout=stream, stderr=subprocess.STDOUT)
        try:
            command(["wait-for-device"], timeout=180)
            deadline = time.monotonic() + 180
            while command(["shell", "getprop", "sys.boot_completed"]).strip() != "1":
                if process.poll() is not None or time.monotonic() > deadline: raise RuntimeError("Emulator boot failed/timed out")
                time.sleep(2)
            # boot_completed does not guarantee that cold system services have
            # settled. Do not compete with their startup by installing APKs or
            # sending connectivity broadcasts immediately after this property.
            wait_for_stable_resources("Android boot completed")
            check_guest_startup("boot")
            # Dedicated read-only guest, network disabled: regression tests cannot rely on services.
            prepare_offline_guest(command)
            # Match iPhone 16 Pro's 402 x 874 logical viewport in this disposable guest.
            # Keeping equal logical width avoids mistaking different line wrapping for a UI bug.
            # The "screens" and "startup" scopes use the parity display instead: 1080 x 2340 at 440 dpi (430 dp wide).
            # Scope "classes" (2.10.0 R2) uses it only when JERREADER_ANDROID_PARITY_DISPLAY=1.
            parity = scope in ("screens", "u6", "startup") or (scope == "classes" and os.environ.get("JERREADER_ANDROID_PARITY_DISPLAY") == "1")
            command(["shell", "wm", "size", PARITY_SIZE if parity else "1206x2622"])
            command(["shell", "wm", "density", PARITY_DENSITY if parity else "480"])
            for setting in ("window_animation_scale", "transition_animation_scale", "animator_duration_scale"):
                command(["shell", "settings", "put", "global", setting, "0"])
            command(["shell", "input", "keyevent", "82"])
            clean_temporary_test_apps(command)
            if not startup:
                if paper_levels:
                    install_paper_build(command, paper_builds[95])
                else:
                    command(["install", "-r", "-t", str(app)], timeout=120)
                    command(["install", "-r", "-t", str(test)], timeout=120)
                # Only this owned read-only guest's temporary overlay is reset. The
                # original AVD data stays intact; UI comparison starts with an empty shelf.
                if command(["shell", "pm", "clear", "com.jerreader.android"]).strip() != "Success":
                    raise RuntimeError("Could not prepare a clean temporary test app")
            wait_for_stable_resources("Android ready before tests")
            verify_offline_guest(command)
            print("Offline guest confirmed: airplane mode enabled, Wi-Fi disabled", flush=True)
            check_guest_startup("startup")
            print("Guest startup verified: no boot/service ANR or blocking ANR window", flush=True)
            (output / "android-device.json").write_text(json.dumps(dict(
                avd=avd, scope=scope, cores=cores, memory_mib_requested=2048, renderer="swiftshader", guest_vulkan=False,
                memory_total=command(["shell", "cat", "/proc/meminfo"]).splitlines()[0],
                android_release=command(["shell", "getprop", "ro.build.version.release"]).strip(),
                sdk=command(["shell", "getprop", "ro.build.version.sdk"]).strip(),
                screen=command(["shell", "wm", "size"]).strip(),
                density=command(["shell", "wm", "density"]).strip(),
            ), indent=2) + "\n")
            reports = []
            if startup:
                measure_startup(command, output, release_app)
                return
            if paper_levels:
                prepare_font(command, "1.0")
                run_paper_upgrade(command, output, paper_builds, paper_levels, check_guest_startup)
                return
            def instrument(names, label, minimum, managed_font=False, extra=()):
                classes = ",".join("com.jerreader.android." + name for name in names)
                args = ["shell", "am", "instrument", "-w", "-r", "-e", "class", classes]
                if managed_font: args += ["-e", "jerreaderFontScaleManaged", "true"]
                args += list(extra)
                started = time.monotonic()
                report = command(args + [TEST_RUNNER], timeout=1200)
                (output / ("instrumentation-" + label + ".txt")).write_text(report)
                reports.append(report)
                (output / "instrumentation.txt").write_text("\n".join(reports))
                print(report, flush=True)
                passed = verify_report(report, minimum_tests=minimum)
                stamps = verify_build_stamp(report, expected_stamp)
                if len(names) == 1:
                    elapsed = round(time.monotonic() - started)
                    class_results.append((names[0], passed, 0, 0, 0, 0, elapsed, "ok"))
                    save_class_results(output, class_results)
                    print("CLASS RESULT %s: ok (passed %s, %ss)" % (names[0], passed, elapsed), flush=True)
                print("Build stamp confirmed for %s: JERREADER_TEST_STAMP=%s APP=%s" % (label, stamps[-1][0], stamps[-1][1]), flush=True)
            # JERREADER_ANDROID_CONTINUE_ON_FAILURE=1 (2.10.0 R6 T3): the package is installed once (above); then each class
            # gets its own `am instrument -e class <class>`, and a class that fails, crashes or runs past its limit
            # (JERREADER_ANDROID_CLASS_TIMEOUT_SECONDS, default 900) is noted while the next one still runs. At the
            # end class-results.tsv has been saved incrementally, a coverage line is printed, and the run fails if any class was not ok.
            # Unset: nothing below is used and the first failure stops the run as before.
            continue_on_failure = os.environ.get("JERREADER_ANDROID_CONTINUE_ON_FAILURE") == "1"
            class_limit = int(os.environ.get("JERREADER_ANDROID_CLASS_TIMEOUT_SECONDS", "900"))
            class_results = []
            def run_class(names, label, managed_font=False, extra=()):
                classes = ",".join("com.jerreader.android." + name for name in names)
                args = ["shell", "am", "instrument", "-w", "-r", "-e", "class", classes]
                if managed_font: args += ["-e", "jerreaderFontScaleManaged", "true"]
                args += list(extra)
                started = time.monotonic()
                timed_out = False
                try:
                    # Model screenshots install a process-wide offline HTTPS handler.
                    # Each has its own invocation and the four-minute U6 allowance.
                    limit = u6_limit(scope, names, class_limit)
                    report = command(args + [TEST_RUNNER], timeout=limit)
                except subprocess.TimeoutExpired as error:
                    timed_out = True
                    partial = error.stdout or ""
                    report = partial.decode("utf-8", "replace") if isinstance(partial, bytes) else partial
                    for package in ("com.jerreader.android.test", "com.jerreader.android"):
                        try: command(["shell", "am", "force-stop", package], timeout=30)
                        except (RuntimeError, subprocess.TimeoutExpired): pass
                except RuntimeError as error:
                    report = str(error)
                seconds = time.monotonic() - started
                (output / ("instrumentation-" + label + ".txt")).write_text(report)
                reports.append(report)
                print(report, flush=True)
                def codes(value): return len(re.findall(r"^INSTRUMENTATION_STATUS_CODE: %s\s*$" % value, report, re.MULTILINE))
                passed, failed, skipped = codes("0"), codes("-1") + codes("-2"), codes("-3") + codes("-4")
                crashed = (not timed_out) and ("Process crashed" in report or "INSTRUMENTATION_FAILED" in report)
                finished = bool(re.search(r"OK \(\d+ tests?\)", report)) or "FAILURES!!!" in report
                if not timed_out and not crashed and not finished: crashed = True  # ended without a result line
                found = re.findall(r"JERREADER_TEST_STAMP=(\S+) APP=(\S+)", report)
                # A passing class without process identity must never count as current.
                if found or passed and not (timed_out or crashed or failed or skipped):
                    verify_build_stamp(report, expected_stamp)
                ok = not (timed_out or crashed or failed or skipped) and passed > 0
                if ok:
                    try:
                        verify_report(report, minimum_tests=1)
                    except RuntimeError:
                        ok = False
                status = "ok" if ok else "timeout" if timed_out else "crash" if crashed else "skip" if skipped and not failed else "fail"
                class_results.append((",".join(names), passed, failed, int(crashed), int(timed_out), skipped, round(seconds), status))
                save_class_results(output, class_results)
                print("CLASS RESULT %s: %s (passed %s, failed %s, crash %s, timeout %s, skipped %s, %ss)" % (
                    ",".join(names), status, passed, failed, int(crashed), int(timed_out), skipped, round(seconds)), flush=True)
            def conclude():
                if not continue_on_failure or not class_results: return
                bad = [row for row in class_results if row[7] != "ok"]
                total = sum(row[1] + row[2] + row[5] for row in class_results)
                print("COVERAGE: %s classes run, %s tests run, %s passed, %s classes not ok (failed %s, crash %s, timeout %s, skipped %s)" % (
                    len(class_results), total, sum(row[1] for row in class_results), len(bad),
                    sum(row[2] for row in class_results), sum(row[3] for row in class_results),
                    sum(row[4] for row in class_results), sum(row[5] for row in class_results)), flush=True)
                class_results.clear()
                if bad:
                    raise RuntimeError("%s of the classes were not ok: %s" % (len(bad), ", ".join(row[0] + "=" + row[7] for row in bad)))
            # "regression" is the regression set alone. Since 2.7.0 (80 tests, 29 UI tasks) "full" with the
            # Release smoke needs about 31 minutes, past the 30-minute device stage; the stage limit stays and
            # the set runs as "regression" + "ui" (with the Release smoke) + "ruby" (with the real book).
            if scope in ("full", "regression"):
                if continue_on_failure:
                    for index, name in enumerate(REGRESSION_CLASSES): run_class([name], "regression-" + str(index + 1))
                else: instrument(REGRESSION_CLASSES, "regression", 17 + len(DATA_CLASSES))
            if scope == "data": instrument(DATA_CLASSES, "data", len(DATA_CLASSES))
            if scope == "pdf": instrument(PDF_CLASSES, "pdf", 4)
            if scope == "ruby":
                # Only the furigana selection checks: the synthetic book here,
                # the real one below when it is given.
                instrument(["reader.ReaderRubySelectionTest"], "ruby", 1)
                preserve_screenshots(command, output, "ruby")
            # Global font changes can restart System UI while UiAutomation is
            # attached. Prepare each size outside instrumentation, then run
            # each reviewed UI task once in its own fresh process, serially.
            # Scope "classes": the classes (or Class#method) named in JERREADER_ANDROID_TEST_CLASSES, in that order,
            # one process each as in "ui" (the entry already checked the names); a real book, when given, is pushed
            # once for all of them and removed at the end.
            named = [name for batch in batches for name in batch]
            ui_classes = SCREEN_CLASSES if scope == "screens" else UI_CLASSES if scope in ("full", "ui") else named
            if scope == "u6":
                ui_classes = u6_round(os.environ)
            if scope == "classes" and not all(named): raise RuntimeError("Scope classes needs JERREADER_ANDROID_TEST_CLASSES")
            if any(test in U0_BOOK_PROBES for test in named) and not real_ruby_book:
                raise RuntimeError("U0 reading probes need their staged EPUB")
            named_book = scope == "classes" and real_ruby_book
            if named_book:
                command(["push", str(real_ruby_book), REAL_RUBY_DEVICE_PATH], timeout=180)
            book_extra = ["-e", "jerreaderRealRubyBytes", str(real_ruby_book.stat().st_size)] if named_book else []
            if scope == "u6" and os.environ.get("JERREADER_U6_RETAKE") == "1":
                book_extra += ["-e", "jerreaderU6Retake", "true"]
                book_extra += u6_frame_args(os.environ)
            named_photos = scope == "classes" and photo_folder
            if named_photos:
                command(["shell", "rm", "-rf", PHOTO_DIR_DEVICE_PATH], timeout=60)
                command(["push", str(photo_folder), PHOTO_DIR_DEVICE_PATH], timeout=900)
                book_extra += ["-e", "jerreaderPhotoDir", PHOTO_DIR_DEVICE_PATH]
            try:
                for index, test_class in enumerate(ui_classes):
                    if len(batches) > 1 and index in boundaries:
                        number = boundaries[index]
                        if index:
                            prepare_followup_batch(command, process, check_guest_startup, number)
                        batch_started = time.monotonic()
                        print("Android batch %d/%d, first task %d, owned guest pid %d" %
                              (number, len(batches), index + 1, process.pid), flush=True)
                    font = "1.5" if test_class.endswith(LARGE_FONT_UI_CLASSES) else "1.0"
                    started = time.monotonic()
                    changed = prepare_font(command, font)
                    timing("font-change" if changed else "font-confirmed", started, font=font)
                    print("Prepared UI task %s with system font scale %s" % (index + 1, font), flush=True)
                    with probe_back_gesture(command, test_class), probe_animation_scale(command, test_class):
                        if continue_on_failure:
                            run_class([test_class], "ui-" + str(index + 1), managed_font=True, extra=book_extra)
                        else:
                            instrument([test_class], "ui-" + str(index + 1), 1, managed_font=True, extra=book_extra)
                    try: preserve_screenshots(command, output, "ui-" + str(index + 1))
                    except RuntimeError as error:
                        # A named class need not write pictures: nothing to pull is not a failure there.
                        if continue_on_failure: print("No pictures pulled for ui-%s: %s" % (index + 1, str(error)[:200]), flush=True)
                        elif scope != "classes" or ("does not exist" not in str(error) and "No such file" not in str(error)): raise
                    if index == 0 and scope == "classes" and os.environ.get("JERREADER_ANDROID_REVIEW_FIRST") == "1":
                        if continue_on_failure and class_results[-1][-1] != "ok":
                            raise RuntimeError("First screenshot task failed")
                        review_first_screenshots(output)
                    if len(batches) > 1 and (index + 1 in boundaries or index + 1 == len(ui_classes)):
                        timing("batch-complete", batch_started, batch=number, guest_pid=process.pid,
                               last_task=index + 1, selectors=batches[number - 1])
            finally:
                if named_book:
                    try: command(["shell", "rm", "-f", REAL_RUBY_DEVICE_PATH], timeout=30)
                    except (RuntimeError, subprocess.TimeoutExpired): pass
                if named_photos:
                    try: command(["shell", "rm", "-rf", PHOTO_DIR_DEVICE_PATH], timeout=60)
                    except (RuntimeError, subprocess.TimeoutExpired): pass
            conclude()
            if ui_classes and not continue_on_failure:
                verify_report("\n".join(reports), minimum_tests=len(ui_classes) + (17 + len(DATA_CLASSES) if scope == "full" else 0))
            if real_ruby_book and scope != "classes":
                command(["push", str(real_ruby_book), REAL_RUBY_DEVICE_PATH], timeout=180)
                try:
                    instrument([REAL_RUBY_CLASS], "real-ruby", 1,
                               extra=["-e", "jerreaderRealRubyBytes", str(real_ruby_book.stat().st_size)])
                    preserve_screenshots(command, output, "real-ruby")
                    instrument([REAL_WRITING_MODE_CLASS], "real-writing-mode", 1,
                               extra=["-e", "jerreaderRealRubyBytes", str(real_ruby_book.stat().st_size)])
                    instrument([REAL_WINDOW_CLASS], "real-window", 2,
                               extra=["-e", "jerreaderRealRubyBytes", str(real_ruby_book.stat().st_size)])
                finally:
                    try: command(["shell", "rm", "-f", REAL_RUBY_DEVICE_PATH], timeout=30)
                    except (RuntimeError, subprocess.TimeoutExpired): pass
                preserve_screenshots(command, output, "real-writing-mode")
            if release_smoke:
                if upgrade:
                    # Only in this disposable offline guest. Prepare the fixtures before
                    # opening the previous release, never downgrade a populated library.
                    clean_temporary_test_apps(command)
                    if "Success" not in command(["install", "-t", str(previous_debug)], timeout=120):
                        raise RuntimeError("Could not prepare the previous version")
                # Same owned disposable guest; use the actual deliverable after the
                # instrumented Debug suite. An in-place upgrade also verifies that
                # the deliverable retains the established signing identity.
                # No private signing material is read here.
                # Stage two small books inside the app's private files while the
                # debuggable build still allows run-as; `install -r` keeps them.
                # Opening them in the R8-shrunk Release exercises Readium's
                # EPUB and PDF navigators, which have no consumer keep rules.
                books = []
                for name, mime, data in (("jerreader-release-smoke.epub", "application/epub+zip", smoke_epub()),
                                         ("jerreader-release-smoke.pdf", "application/pdf", smoke_pdf())):
                    (output / name).write_bytes(data)
                    command(["push", str(output / name), "/data/local/tmp/" + name], timeout=60)
                    command(["shell", "cat /data/local/tmp/%s | run-as %s sh -c 'mkdir -p files/release-smoke && "
                             "cat > files/release-smoke/%s'" % (name, PACKAGE, name)])
                    size = command(["shell", "run-as", PACKAGE, "stat", "-c", "%s", "files/release-smoke/" + name])
                    if size.strip() != str(len(data)): raise RuntimeError("Release smoke book was not staged")
                    books.append((name, mime))
                home = command(["shell", "run-as", PACKAGE, "pwd"]).strip()
                if not re.fullmatch(r"/data/(?:user/0|data)/" + re.escape(PACKAGE), home):
                    raise RuntimeError("Unexpected app data directory for the release smoke")
                if upgrade:
                    if "Success" not in command(["install", "-r", str(previous_release)], timeout=120):
                        raise RuntimeError("Could not install the previous release")
                    name, mime = books[0]
                    command(["shell", "am", "start", "-W", "-a", "android.intent.action.VIEW",
                             "-d", "file://%s/files/release-smoke/%s" % (home, name), "-t", mime,
                             "-n", PACKAGE + "/.MainActivity"])
                    deadline = time.monotonic() + 90
                    while resumed_activity(command(["shell", "dumpsys", "activity", "activities"])) != ".reader.ReaderActivity":
                        if time.monotonic() > deadline:
                            raise RuntimeError("Previous release did not import the fixture")
                        time.sleep(2)
                    time.sleep(8)
                    command(["shell", "input", "keyevent", "4"])
                    time.sleep(3)
                    command(["shell", "uiautomator", "dump", "/data/local/tmp/jerreader-before-upgrade.xml"])
                    before = command(["shell", "cat", "/data/local/tmp/jerreader-before-upgrade.xml"])
                    (output / "before-upgrade.xml").write_text(before)
                    if SMOKE_TITLE not in before:
                        raise RuntimeError("No book on the previous shelf before the upgrade")
                    if check_learning:
                        release_learning_records(command, output, 95)
                command(["logcat", "-b", "crash", "-c"])
                installed = command(["install", "-r", str(release_app)], timeout=120)
                if "Success" not in installed: raise RuntimeError("Release APK installation was not confirmed")
                start = command(["shell", "am", "start", "-W", "-n", "com.jerreader.android/.MainActivity"])
                command(["shell", "uiautomator", "dump", "/data/local/tmp/jerreader-release-ui.xml"])
                hierarchy = command(["shell", "cat", "/data/local/tmp/jerreader-release-ui.xml"])
                pid = command(["shell", "pidof", "com.jerreader.android"])
                verify_release_launch(start, hierarchy, pid)
                if upgrade and SMOKE_TITLE not in hierarchy:
                    raise RuntimeError("Upgraded shelf did not retain the previous book")
                (output / "release-launch.txt").write_text(installed + start + "pid=" + pid)
                sha = hashlib.sha256()
                with release_app.open("rb") as stream:
                    for block in iter(lambda: stream.read(1024 * 1024), b""): sha.update(block)
                (output / "release-apk.sha256").write_text(sha.hexdigest() + "  " + release_app.name + "\n")
                (output / "release-ui.xml").write_text(hierarchy)
                shot = subprocess.run([str(adb), "-s", serial, "exec-out", "screencap", "-p"],
                    stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=True, timeout=30).stdout
                if not shot.startswith(bytes.fromhex("89504e470d0a1a0a")): raise RuntimeError("Release screenshot was not PNG")
                (output / "screenshots/android-release-library.png").write_bytes(shot)
                check_guest_startup("release")
                print("Release APK upgraded in place, launched and rendered its library offline", flush=True)
                def screenshot(label):
                    shot = subprocess.run([str(adb), "-s", serial, "exec-out", "screencap", "-p"],
                        stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=True, timeout=30).stdout
                    if not shot.startswith(bytes.fromhex("89504e470d0a1a0a")): raise RuntimeError("Release screenshot was not PNG")
                    (output / "screenshots" / ("android-release-" + label + ".png")).write_bytes(shot)
                def wait_for_activity(name, label):
                    deadline = time.monotonic() + 90
                    while True:
                        activities = command(["shell", "dumpsys", "activity", "activities"], timeout=30)
                        if resumed_activity(activities) == name: return
                        if time.monotonic() > deadline:
                            (output / ("release-" + label + "-activities.txt")).write_text(activities)
                            raise RuntimeError("Release APK did not reach " + name + " for " + label)
                        time.sleep(2)
                def dump(label):
                    # Remove the last dump first so a failed one cannot pass stale UI.
                    command(["shell", "rm", "-f", "/data/local/tmp/jerreader-release-ui.xml"])
                    command(["shell", "uiautomator", "dump", "/data/local/tmp/jerreader-release-ui.xml"], timeout=60)
                    text = command(["shell", "cat", "/data/local/tmp/jerreader-release-ui.xml"])
                    (output / ("release-" + label + "-ui.xml")).write_text(text)
                    return text
                def still_healthy():
                    verify_no_release_crash(command(["logcat", "-b", "crash", "-d"]), pid,
                                            command(["shell", "pidof", PACKAGE]))
                smoke = ["retained previous Release book before reopening"] if upgrade else []
                if check_learning:
                    release_learning_records(command, output, 97)
                    still_healthy()
                    smoke.append("retained 6 saved words and 2 grammar points from Release 95")
                for name, mime in books:
                    label = name.rsplit(".", 1)[1]
                    command(["shell", "am", "start", "-W", "-a", "android.intent.action.VIEW",
                             "-d", "file://%s/files/release-smoke/%s" % (home, name), "-t", mime,
                             "-n", PACKAGE + "/.MainActivity"])
                    wait_for_activity(".reader.ReaderActivity", label)
                    time.sleep(8)  # let the navigator render its first page
                    still_healthy()
                    screenshot("reader-" + label)
                    verify_release_reader(dump("reader-" + label), label)
                    command(["shell", "input", "keyevent", "4"])
                    wait_for_activity(".MainActivity", label + "-back")
                    still_healthy()
                    smoke.append("opened " + label + " in ReaderActivity and returned to the library")
                release_log = command(["logcat", "-d", "--pid=" + pid.strip()], timeout=60)
                (output / "release-process-logcat.txt").write_text(release_log)
                verify_release_components(release_log)
                smoke.append("created every ML Kit component registrar")
                for index, tab in enumerate(("学习", "设置", "书架"), 1):
                    def expand(x, y):
                        command(["shell", "input", "tap", str(x), str(y)])
                        time.sleep(0.4)
                        return dump("expanded-" + tab)
                    x, y = release_tab_center(dump("before-" + tab), tab, expand)
                    command(["shell", "input", "tap", str(x), str(y)])
                    time.sleep(3)
                    if tab not in dump("after-" + tab): raise RuntimeError("Release tab did not render: " + tab)
                    still_healthy()
                    screenshot("tab-" + str(index))
                    smoke.append("opened the " + tab + " tab")
                if SMOKE_TITLE not in dump("final-library"):
                    raise RuntimeError("Imported smoke EPUB is not on the Release library shelf")
                if upgrade:
                    command(["shell", "am", "start", "-W", "-a", "android.settings.APPLICATION_DETAILS_SETTINGS",
                             "-d", "package:" + PACKAGE])
                    time.sleep(2)
                    screenshot("system-app-icon")
                (output / "release-smoke.txt").write_text("\n".join(smoke) + "\n")
                print("Release smoke passed: " + "; ".join(smoke), flush=True)

        finally:
            if process.poll() is None:
                try: preserve_screenshots(command, output, "cleanup")
                except (RuntimeError, subprocess.TimeoutExpired): pass
                # Preserve guest-side evidence before destroying its temporary overlay.
                # Host resource samples alone cannot identify a System UI ANR.
                for filename, args in (
                    ("android-logcat.txt", ["logcat", "-b", "all", "-d"]),
                    ("android-last-anr.txt", ["shell", "dumpsys", "activity", "lastanr"]),
                    ("android-windows.txt", ["shell", "dumpsys", "window", "windows"]),
                    ("android-memory.txt", ["shell", "dumpsys", "meminfo"]),
                ):
                    try: (output / filename).write_text(command(args, timeout=20))
                    except (RuntimeError, subprocess.TimeoutExpired) as error:
                        (output / filename).write_text("Diagnostic unavailable: " + str(error))
                try: command(["emu", "kill"], timeout=15)
                except (RuntimeError, subprocess.TimeoutExpired): process.terminate()
            try: process.wait(timeout=30)
            except subprocess.TimeoutExpired: process.kill(); process.wait(timeout=10)

if __name__ == "__main__": main()
