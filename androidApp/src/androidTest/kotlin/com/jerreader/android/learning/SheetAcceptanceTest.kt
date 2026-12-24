package com.jerreader.android.learning

import org.junit.Test

/** Focused set for a single guest visit. Each case still launches its own isolated fixture. */
class SheetAcceptanceTest {
    @Test fun saving() = LearningUiParityTest().savingSheetResistsBackPullAndScrim()
    @Test fun folders() = LearningUiParityTest().folderBrowserKeepsTheImportSheetUnderIt()
    @Test fun cover() = LearningUiParityTest().libraryListsTheFixtureBooksAndEditsOne()
    @Test fun replay() = LearningUiParityTest().studyOfflineQuizToSingleBookReview()
}
