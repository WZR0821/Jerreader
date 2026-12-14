package com.jerreader.shared.lexical

/**
 * English levels from ECDICT's exam tag column (2.10.0 R3 batch 2; notes/R3-schema.md 第 2 节 `level` for English):
 * `CET4`, `CET6`, `考研`, `IELTS`, `TOEFL`, `GRE`. A word's level is the easiest exam that lists it. 中考 and 高考 are not levels.
 */
object ExamTags {
    /** ECDICT tag text -> level label, easiest first. */
    private val ladder = listOf("四级" to "CET4", "六级" to "CET6", "考研" to "考研", "雅思" to "IELTS", "托福" to "TOEFL", "GRE" to "GRE")

    /** The tags of a stored `tags` cell (space separated). */
    fun split(cell: String?): List<String> = cell.orEmpty().split(' ', '\t', ',').map(String::trim).filter(String::isNotEmpty)

    /** The level label of [tags], or null when no listed exam has the word. */
    fun level(tags: List<String>): String? = ladder.firstOrNull { it.first in tags }?.second

    /** The labels of every listed exam, for showing next to a word. */
    fun labels(tags: List<String>): List<String> = ladder.filter { it.first in tags }.map { it.second }
}
