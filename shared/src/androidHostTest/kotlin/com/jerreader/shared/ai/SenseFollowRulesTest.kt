package com.jerreader.shared.ai

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 本句义 and the word card's rows (2.10.0 R3 第一组补齐): the rules and the prompt, word for word the iOS ones. */
class SenseFollowRulesTest {
    @Test fun thePromptIsTheIosOne() {
        assertEquals("用一句中文说明这个词在这句话里的意思，不超过20个字，不要解释语法，只回答意思。", SenseFollowRules.SYSTEM)
        assertEquals(60, SenseFollowRules.MAX_OUTPUT_TOKENS)
        assertEquals("词：散歩\n句：朝早く起きて、公園を散歩した。", SenseFollowRules.user("散歩", "朝早く起きて、公園を散歩した。"))
    }

    @Test fun quietNoAiAndTheCapStopTheCallButNothingElseDoes() {
        assertFalse(SenseFollowRules.shouldFollow(LearningProactivity.Quiet, true, 0, 0))
        assertFalse(SenseFollowRules.shouldFollow(LearningProactivity.Normal, false, 0, 0))
        assertFalse(SenseFollowRules.shouldFollow(LearningProactivity.Active, true, 200_000, 200_000))
        assertFalse(SenseFollowRules.shouldFollow(LearningProactivity.Normal, true, 250_000, 200_000))
        assertTrue(SenseFollowRules.shouldFollow(LearningProactivity.Normal, true, 199_999, 200_000))
        assertTrue(SenseFollowRules.shouldFollow(LearningProactivity.Active, true, 9_000_000, 0))
    }

    @Test fun theCacheKeyIgnoresWhiteSpaceInTheSentence() {
        assertEquals(SenseFollowRules.cacheKey("犬", "犬が 走る。"), SenseFollowRules.cacheKey("犬", "犬が\n走る。"))
        assertTrue(SenseFollowRules.cacheKey("犬", "a") != SenseFollowRules.cacheKey("猫", "a"))
    }

    @Test fun anAnswerIsOneLineWithoutQuotesAtMostFortyCharacters() {
        assertEquals("散步", SenseFollowRules.clean("  「散步」\n第二行"))
        assertEquals("散步", SenseFollowRules.clean("\n\n\"散步\"\n"))
        assertEquals("a".repeat(40), SenseFollowRules.clean("a".repeat(60)))
        assertNull(SenseFollowRules.clean("   "))
        assertNull(SenseFollowRules.clean("「」\n"))
        assertNull(SenseFollowRules.clean(""))
    }

    @Test fun thePreviousRowIsOnlyForAWordBeingLearnedThatWasMetElsewhere() {
        assertTrue(WordCardRules.isPreviousOffered(isFavorite = true, status = "new", hasOtherEncounter = true))
        assertTrue(WordCardRules.isPreviousOffered(isFavorite = false, status = "learning", hasOtherEncounter = true))
        assertTrue(WordCardRules.isPreviousOffered(isFavorite = false, status = "familiar", hasOtherEncounter = true))
        assertFalse(WordCardRules.isPreviousOffered(isFavorite = true, status = "known", hasOtherEncounter = true))
        assertFalse(WordCardRules.isPreviousOffered(isFavorite = true, status = "ignored", hasOtherEncounter = true))
        assertFalse(WordCardRules.isPreviousOffered(isFavorite = true, status = "learning", hasOtherEncounter = false))
        assertFalse(WordCardRules.isPreviousOffered(isFavorite = false, status = "new", hasOtherEncounter = true))
    }

    @Test fun thePreviousLineCutsTheMeaningAtSixteenAndTheSentenceAtTwenty() {
        assertEquals("上次：散步 · 朝早く起きて、公園を散歩した。", WordCardRules.previousLine("散步", "朝早く起きて、公園を散歩した。"))
        assertEquals("上次：" + "あ".repeat(16) + "… · " + "い".repeat(20) + "…", WordCardRules.previousLine("あ".repeat(17), "い".repeat(21)))
        assertEquals("上次：散步", WordCardRules.previousLine("散步", null))
        assertEquals("上次：一 行", WordCardRules.previousLine("一\n行", " "))
        assertNull(WordCardRules.previousLine(null, ""))
        assertEquals("本句里：散步", WordCardRules.senseLine("散步"))
        assertEquals("中日同形异义", WordCardRules.HOMOGRAPH_LABEL)
    }
}
