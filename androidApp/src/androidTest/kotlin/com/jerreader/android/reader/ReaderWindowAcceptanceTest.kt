package com.jerreader.android.reader

import org.junit.Test

/** Focused window regressions, independent JUnit results in the same instrumentation process. */
class ReaderWindowAcceptanceTest {
    @Test fun translationCorners() = ReaderWindowTest().dragBothTranslationCorners()
    @Test fun wordCorners() = ReaderWindowTest().dragBothWordCorners()
    @Test fun selection() = ReaderWindowTest().textInsideTheWindowSelectsAPartOfItself()
    @Test fun paper() = ReaderWindowTest().theOpacityPanelInMoreChangesTheSharedSetting()
    @Test fun aiSelection() = ReaderWindowTest().selectTextInOfflineReadingAnswer()
    @Test fun sentenceClip() = ReaderWindowTest().sentenceOpeningClip()
    @Test fun comicRuler() = com.jerreader.android.comic.ComicPageTranslationTest().cancelPaperTurnThenAdvanceAndGoBackOnePage()
    @Test fun ruler() = ReaderWindowTest().rulerDragAndReturn()
    @Test fun chapters() = ReaderWindowTest().turnAcrossChaptersAndBack()
    @Test fun defaultPaging() = ReaderWindowTest().theEdgeStripsTurnPagesTowardsTheReadingDirection()
    @Test fun englishFifty() = ReaderWindowTest().turnEnglishFifty()
    @Test fun english() = ReaderWindowTest().turnEnglishPaper()
    @Test fun japanese() = ReaderWindowTest().turnJapanesePaper()
    @Test fun originalSelection() = ReaderWindowTest().theWindowFollowsAMovedSelectionByTheChannelAndStaysQuietWhileItStandsStill()
    @Test fun background() = ReaderWindowTest().webViewBackgroundSample()
}
