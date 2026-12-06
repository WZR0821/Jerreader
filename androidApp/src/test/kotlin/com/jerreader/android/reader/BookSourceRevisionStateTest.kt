package com.jerreader.android.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The book card's 原文 section and 修订: opening, drafts kept per passage, 重新翻译 and what resets. */
class BookSourceRevisionStateTest {
    @Test
    fun beginOpensTheSectionWithTheReadingAsTheDraft() {
        val state = BookSourceRevisionState()
        assertFalse(state.isExpanded)
        assertNull(state.draft)

        state.begin("  She went home.  ")

        assertTrue(state.isExpanded)
        val draft = checkNotNull(state.draft)
        assertEquals("She went home.", draft.original)
        assertEquals("She went home.", draft.text)
        // Nothing to send until the text differs from what was read.
        assertFalse(draft.canCommit)
        state.update("She came home.")
        assertTrue(checkNotNull(state.draft).canCommit)
        state.update("   ")
        assertFalse(checkNotNull(state.draft).canCommit)
    }

    @Test
    fun beginIgnoresABlankReading() {
        val state = BookSourceRevisionState()
        state.begin("   ")
        assertFalse(state.isExpanded)
        assertNull(state.draft)
    }

    @Test
    fun closingTheSectionEndsReviseButKeepsWhatWasTyped() {
        val state = BookSourceRevisionState()
        state.begin("She went home.")
        state.update("She came home.")

        state.toggleExpanded()
        assertFalse(state.isExpanded)
        assertNull(state.draft)

        // Opened again on the same passage, 修订 finds it as it was left.
        state.toggleExpanded()
        assertTrue(state.isExpanded)
        assertNull("opening 原文 does not start 修订", state.draft)
        state.begin("She went home.")
        assertEquals("She came home.", checkNotNull(state.draft).text)
    }

    @Test
    fun draftsAreKeptPerPassageIgnoringWhitespaceDifferences() {
        val state = BookSourceRevisionState()
        state.begin("First  line\nof it")
        state.update("First line of that")
        state.begin("Another passage")
        assertEquals("Another passage", checkNotNull(state.draft).text)
        state.update("Another one")

        state.begin("First line of it")
        assertEquals("First line of that", checkNotNull(state.draft).text)
        state.begin("Another passage")
        assertEquals("Another one", checkNotNull(state.draft).text)
    }

    @Test
    fun cancelDropsTheDraftAndWhatWasTyped() {
        val state = BookSourceRevisionState()
        state.begin("She went home.")
        state.update("She came home.")

        state.cancel()

        assertNull(state.draft)
        assertTrue("取消 leaves 原文 open", state.isExpanded)
        state.begin("She went home.")
        assertEquals("She went home.", checkNotNull(state.draft).text)
    }

    @Test
    fun cancelWithoutADraftChangesNothing() {
        val state = BookSourceRevisionState()
        state.toggleExpanded()
        state.cancel()
        assertTrue(state.isExpanded)
    }

    @Test
    fun commitReturnsTheTrimmedTextAndKeepsTheSectionOpen() {
        val state = BookSourceRevisionState()
        state.begin("She went home.")
        state.update("  She came home.  ")

        assertEquals("She came home.", state.commit())

        assertNull(state.draft)
        assertTrue(state.isExpanded)
        assertTrue(state.isRevisionResult("She came home."))
        assertTrue(state.isRevisionResult(" She came home. "))
        assertFalse(state.isRevisionResult("She went home."))
        // What was typed is spent: 修订 on the original starts from the original.
        state.begin("She went home.")
        assertEquals("She went home.", checkNotNull(state.draft).text)
    }

    @Test
    fun commitSendsNothingForBlankTextOrTheReadingAsItWas() {
        val state = BookSourceRevisionState()
        assertNull("no draft", state.commit())

        state.begin("She went home.")
        assertNull("as it was read", state.commit())
        assertNotNull("still editing", state.draft)

        state.update("   ")
        assertNull("blank", state.commit())
        assertNotNull(state.draft)
        assertFalse(state.isRevisionResult("   "))
    }

    @Test
    fun theCardRevisionMadeKeepsTheSectionAndAnotherPassageResetsIt() {
        val state = BookSourceRevisionState()
        state.begin("She went home.")
        state.update("She came home.")
        state.commit()

        // Loading, then the streaming and final states of the revised passage.
        state.onCardShown("She went home.", "She came home.")
        state.onCardShown("She came home.", "She came home.")
        assertTrue(state.isExpanded)
        // A PDF's selection is dropped first, so the card has no previous one.
        state.onCardShown(null, "She came home.")
        assertTrue(state.isExpanded)

        state.onCardShown("She came home.", "A different sentence.")
        assertFalse(state.isExpanded)
        assertFalse(state.isRevisionResult("She came home."))
    }

    @Test
    fun theSamePassageAgainKeepsTheSectionOpen() {
        val state = BookSourceRevisionState()
        state.begin("She went home.")

        // 重新翻译 of the card (a retry) or its stream: the same passage.
        state.onCardShown("She went home.", "She went home.")

        assertTrue(state.isExpanded)
        assertNotNull(state.draft)
    }

    @Test
    fun aCardAfterNoneOpensWithTheSectionClosed() {
        val state = BookSourceRevisionState()
        state.begin("She went home.")

        state.onCardShown(null, "She went home.")

        assertFalse(state.isExpanded)
        assertNull(state.draft)
    }

    @Test
    fun resetClosesTheSectionButKeepsFuriganaAndTypedText() {
        val state = BookSourceRevisionState()
        state.toggleFurigana()
        state.begin("She went home.")
        state.update("She came home.")

        state.reset()

        assertFalse(state.isExpanded)
        assertNull(state.draft)
        assertTrue("注音 holds for the reading session", state.showsFurigana)
        state.begin("She went home.")
        assertEquals("She came home.", checkNotNull(state.draft).text)
        state.toggleFurigana()
        assertFalse(state.showsFurigana)
    }

    @Test
    fun eachEditGetsItsOwnId() {
        val state = BookSourceRevisionState()
        state.begin("One.")
        val first = checkNotNull(state.draft).id
        state.cancel()
        state.begin("One.")
        assertTrue(checkNotNull(state.draft).id != first)
    }
}
