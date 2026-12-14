package com.jerreader.android.learning

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Paths
import java.security.MessageDigest
import java.time.LocalDateTime
import java.time.ZoneId

class ReviewReminderRulesTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private fun ms(h: Int, m: Int, day: Int = 10) = LocalDateTime.of(2026, 12, day, h, m).atZone(zone).toInstant().toEpochMilli()

    @Test fun theNextTriggerIsTodayIfNotPassedElseTomorrow() {
        assertEquals(ms(20, 0), ReviewReminderRules.nextTriggerMs(ms(9, 30), 20, 0, zone))
        assertEquals(ms(20, 0, 11), ReviewReminderRules.nextTriggerMs(ms(20, 0), 20, 0, zone)) // at the minute: the next day
        assertEquals(ms(7, 5, 11), ReviewReminderRules.nextTriggerMs(ms(22, 0), 7, 5, zone))
        assertEquals(ms(23, 59), ReviewReminderRules.nextTriggerMs(ms(1, 0), 99, 99, zone)) // out of range values are clamped
    }

    @Test fun theMessageSaysOnlyTheCount() {
        assertEquals("今天有 12 个词要复习", ReviewReminderRules.message(12))
    }

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun findUp(relative: String): java.nio.file.Path {
        var dir = Paths.get("").toAbsolutePath()
        while (true) {
            val candidate = dir.resolve(relative)
            if (Files.exists(candidate)) return candidate
            dir = dir.parent ?: error("$relative not found")
        }
    }

    @Test fun theBundledJlptListIsTheSameFileAsSharedData() {
        val shared = Files.readAllBytes(findUp("shared/data/jlpt_levels.tsv"))
        val bundled = Files.readAllBytes(findUp("shared/data/jlpt_levels.tsv"))
        assertEquals(JLPT_SHA256, sha(shared))
        assertEquals(JLPT_SHA256, sha(bundled))
        val table = JlptLevelTable.parse(String(bundled, Charsets.UTF_8))
        assertEquals(7_747, table.size)
        assertEquals("N1", table.level(1000225)); assertEquals(null, table.level(1L)); assertEquals(null, table.level(null))
        assertTrue(table.size > 7_000)
    }

    private companion object {
        const val JLPT_SHA256 = "9a66973b7ecc4e93024573ec1b5d123b8cf4c7c9c914196450fce1d34d9186f7"
    }
}
