package com.jerreader.android.learning

import com.jerreader.shared.learning.*
import org.junit.Assert.*
import org.junit.Test

class WordReviewCodecTest {
    @Test fun oldBackupAndCorruptPayloadBecomeNewWords() {
        assertEquals(WordReviewState(), WordReviewCodec.decode(null))
        assertEquals(WordReviewState(), WordReviewCodec.decode("broken"))
    }
    @Test fun restoreKeepsPauseScheduleAndAnswers() {
        val state = WordReviewState(paused = true).grade(ReviewGrade.KNOWN, 100)
        assertEquals(state, WordReviewCodec.decode(WordReviewCodec.encode(state)))
    }
    @Test fun markRoundTripsAndOldDataHasNone() {
        val marked = WordReviewState(mark = MARK_KNOWN).grade(ReviewGrade.KNOWN, 5)
        assertEquals(MARK_KNOWN, WordReviewCodec.decode(WordReviewCodec.encode(marked)).mark)
        assertEquals(marked, WordReviewCodec.decode(WordReviewCodec.encode(marked)))
        val old = """{"step":2,"dueAt":7,"paused":false,"answers":[]}"""
        assertNull(WordReviewCodec.decode(old).mark)
        assertFalse(WordReviewCodec.encode(WordReviewState()).contains("mark"))
    }
}
