package com.jerreader.android.reader

import com.jerreader.android.data.WordEncounterEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 上次见 (2.7.0 spec 7.2): which encounter the card shows and how its line reads. */
class PreviousEncounterLineTest {
    private fun encounter(
        key: String,
        lastSeen: Long,
        sentence: String? = "パンを食べる。",
        book: String? = "小说",
        crop: String? = null
    ) = WordEncounterEntity(
        id = "id-$key", encounterKey = key, lookupKey = "ja|食べる", bookId = "b1", bookTitle = book,
        sourceKind = "book", isSoundEffect = false, sentence = sentence, translation = null, locatorJson = null,
        pageIndex = null, regionJson = null, cropFileName = crop, firstSeenAtEpochMillis = lastSeen,
        lastSeenAtEpochMillis = lastSeen, seenCount = 1
    )

    @Test fun theSnippetIsTheFirstTwentyCharactersWithAnEllipsisOnlyWhenCut() {
        assertEquals("パンを食べる。", PreviousEncounterLine.snippetOf("パンを食べる。"))
        val twenty = "あ".repeat(20)
        assertEquals(twenty, PreviousEncounterLine.snippetOf(twenty))
        assertEquals(twenty + "…", PreviousEncounterLine.snippetOf(twenty + "い"))
        assertEquals("", PreviousEncounterLine.snippetOf(null))
        assertEquals("", PreviousEncounterLine.snippetOf("  \n "))
    }

    @Test fun theSnippetKeepsOnOneLineAndCountsWholeCharacters() {
        assertEquals("一行目 二行目", PreviousEncounterLine.snippetOf("一行目\n二行目\n"))
        // A character outside the BMP is one character, not two.
        val astral = "𠮷".repeat(20)
        assertEquals(astral, PreviousEncounterLine.snippetOf(astral))
        assertEquals(astral + "…", PreviousEncounterLine.snippetOf(astral + "a"))
    }

    @Test fun theLineReadsWithQuotesAndTheBookTitle() {
        val line = PreviousEncounterLine.of(encounter("a", 1))
        assertEquals("上次见：「パンを食べる。」《小说》", line.text)
        assertEquals("上次见：「パンを食べる。」", line.copy(bookTitle = null).text)
        assertEquals("上次见：「パンを食べる。」", line.copy(bookTitle = " ").text)
        assertEquals("上次见：《小说》", line.copy(snippet = "").text)
    }

    @Test fun theNewestOtherEncounterIsPickedNotTheCardsOwn() {
        val own = encounter("own", 300)
        val newest = encounter("newest", 200)
        val oldest = encounter("oldest", 100)
        val all = listOf(oldest, own, newest)
        assertEquals("newest", PreviousEncounterLine.pick(all, "own")?.encounterKey)
        // Without a place of its own, the card shows the newest of all.
        assertEquals("own", PreviousEncounterLine.pick(all, null)?.encounterKey)
        assertEquals("oldest", PreviousEncounterLine.pick(listOf(oldest, own), "own")?.encounterKey)
    }

    @Test fun aWordMetOnlyHereHasNoLine() {
        assertNull(PreviousEncounterLine.of(listOf(encounter("own", 1)), "own"))
        assertNull(PreviousEncounterLine.of(emptyList(), "own"))
    }

    @Test fun aComicPlaceKeepsItsCropForTheThumbnail() {
        val line = PreviousEncounterLine.of(listOf(encounter("c", 5, crop = "crop-1.jpg"), encounter("own", 9)), "own")!!
        assertEquals("crop-1.jpg", line.cropFileName)
        assertEquals("ja|食べる", line.lookupKey)
    }

    @Test fun theOwnKeyFollowsTheWriteRule() {
        val key = PreviousEncounterLine.ownKey("ja|食べる", "b1", null, "パン を\n食べる。")
        assertEquals(key, PreviousEncounterLine.ownKey("ja|食べる", "b1", null, "パンを食べる。"))
        assertNotEquals(key, PreviousEncounterLine.ownKey("ja|食べる", "b2", null, "パンを食べる。"))
        assertNotEquals(key, PreviousEncounterLine.ownKey("ja|食べる", "b1", 3, "パンを食べる。"))
    }
}
