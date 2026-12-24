package com.jerreader.android.reader

import org.junit.Test

/** Focused window regressions, independent JUnit results in the same instrumentation process. */
class ReaderWindowAcceptanceTest {
    @Test fun translationCorners() = ReaderWindowTest().dragBothTranslationCorners()
    @Test fun wordCorners() = ReaderWindowTest().dragBothWordCorners()
    @Test fun selection() = ReaderWindowTest().textInsideTheWindowSelectsAPartOfItself()
    @Test fun paper() = ReaderWindowTest().theOpacityPanelInMoreChangesTheSharedSetting()
    @Test fun background() = ReaderWindowTest().webViewBackgroundSample()
}
