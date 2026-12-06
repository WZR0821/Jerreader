package com.jerreader.android.reader

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * The book card's 原文 section and its 修订 (what the comic card has
 * since 2.6.0): whether 原文 is open, 注音 on it, and the text being revised.
 *
 * Unlike the comic's 原文修订 a book's revision is not kept for the book:
 * 重新翻译 only translates what was typed, as a new request of the same card,
 * so the revised card has no selection of its own to keep a note on (see
 * [isRevisionResult]). What was typed is kept for this reading session per
 * source text, so putting 修订 away and opening it again on the same card
 * finds it as it was left; 取消 drops it.
 */
class BookSourceRevisionState {
    /** The edit in progress: [original] is what the card read when it began. */
    data class Draft(val id: Int, val original: String, val text: String) {
        /** 重新翻译 waits for text, and for something other than what was read. */
        val canCommit: Boolean get() = text.isNotBlank() && text.trim() != original.trim()
    }

    /** The 原文 section is open. */
    var isExpanded by mutableStateOf(false)
        private set

    /** 注音 on the open 原文; it holds for the reading session, as the comic's. */
    var showsFurigana by mutableStateOf(false)
        private set

    /** The edit in progress, null while the section only shows the reading. */
    var draft by mutableStateOf<Draft?>(null)
        private set

    private val kept = mutableMapOf<String, String>()
    private var nextId = 0

    /** What the last 重新翻译 sent: the card showing it has no selection to anchor a note to. */
    private var revisedTo: String? = null

    fun toggleExpanded() {
        if (isExpanded) {
            // Putting 原文 away ends 修订 too; what was typed stays in [kept].
            isExpanded = false
            draft = null
        } else {
            isExpanded = true
        }
    }

    fun toggleFurigana() {
        showsFurigana = !showsFurigana
    }

    /** 修订 on a card whose reading is [sourceText]: opens the section, with what was typed before if anything. */
    fun begin(sourceText: String) {
        val original = sourceText.trim()
        if (original.isEmpty()) return
        isExpanded = true
        draft = Draft(id = nextId++, original = original, text = kept[key(original)] ?: original)
    }

    fun update(text: String) {
        val current = draft ?: return
        draft = current.copy(text = text)
        kept[key(current.original)] = text
    }

    /** 取消: the edit and what was typed are dropped; the section stays as it was. */
    fun cancel() {
        val current = draft ?: return
        kept.remove(key(current.original))
        draft = null
    }

    /**
     * 重新翻译: ends 修订 and returns the text to translate, null when there is
     * nothing to send (blank, or as it was read). The section stays open.
     */
    fun commit(): String? {
        val current = draft ?: return null
        val text = current.text.trim()
        if (text.isEmpty() || text == current.original.trim()) return null
        kept.remove(key(current.original))
        draft = null
        revisedTo = text
        return text
    }

    /** Whether [sourceText] is what 重新翻译 sent, which no selection on the page holds. */
    fun isRevisionResult(sourceText: String): Boolean = revisedTo != null && sourceText.trim() == revisedTo

    /**
     * A card for [sourceText] was shown after [previousSourceText]. The same
     * passage (a retry, the translation streaming in) and the card 重新翻译
     * made keep the section; a different passage opens with 原文 closed.
     */
    fun onCardShown(previousSourceText: String?, sourceText: String) {
        if (previousSourceText != null && previousSourceText.trim() == sourceText.trim()) return
        if (isRevisionResult(sourceText)) return
        reset()
    }

    /** The card closed or another passage came: the section is put away. 注音 and what was typed stay. */
    fun reset() {
        isExpanded = false
        draft = null
        revisedTo = null
    }

    private fun key(text: String) = text.trim().split(Regex("\\s+")).joinToString(" ")
}
