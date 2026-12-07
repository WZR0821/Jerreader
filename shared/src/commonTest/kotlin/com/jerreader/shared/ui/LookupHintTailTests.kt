package com.jerreader.shared.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The line under a word card's translation takes what the caption (第 N 次查) leaves of the hint (2.7.0). */
class LookupHintTailTests {
    @Test
    fun theTailIsTheHintWithoutItsFirstPart() {
        assertEquals("上次 昨天 · 学习中", lookupHintTail("第 3 次查 · 上次 昨天 · 学习中"))
        assertEquals(
            "上次 昨天 · 学习中 · 已排进今天的复习",
            lookupHintTail("第 3 次查 · 上次 昨天 · 学习中 · 已排进今天的复习")
        )
        assertEquals("上次 12-05", lookupHintTail("第 2 次查 · 上次 12-05"))
    }

    @Test
    fun aHintOfOnePartHasNoTail() {
        assertNull(lookupHintTail("第 2 次查"))
        assertNull(lookupHintTail(""))
        assertNull(lookupHintTail(null))
        assertNull(lookupHintTail("第 2 次查 · "))
    }
}
