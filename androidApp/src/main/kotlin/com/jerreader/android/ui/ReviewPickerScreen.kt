package com.jerreader.android.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.shape.RoundedCornerShape
import com.jerreader.shared.ui.JerreaderGlyph
import com.jerreader.shared.ui.JerreaderIcon
import com.jerreader.shared.ui.JerreaderMenu
import com.jerreader.shared.ui.JerreaderMenuItem
import com.jerreader.shared.ui.JerreaderMenuLead
import com.jerreader.shared.ui.storePanel
import com.jerreader.shared.ui.jerreaderPalette
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.jerreader.android.AppGraph
import com.jerreader.android.learning.WordReviewCodec
import com.jerreader.shared.learning.*

internal data class ReviewPick(
    val candidate: ReviewCandidate, val title: String, val books: Set<String>, val due: Boolean, val learning: Boolean
) {
    val key get() = candidate.kind.name + ":" + candidate.id
}

private suspend fun reviewOptions(graph: AppGraph): List<ReviewPick> {
    val db = graph.database
    val dao = db.learningDao()
    val ai = db.learningAiDao()
    val now = System.currentTimeMillis()
    val words = dao.allWords().associateBy { it.lookupKey }
    val sentences = dao.allTranslationFavorites().associateBy { it.favoriteKey }
    val encounters = dao.allEncounters().groupBy { it.lookupKey }
    val result = mutableListOf<ReviewPick>()
    for (candidate in graph.learningRecords.reviewCandidates()) {
        if (candidate.id.startsWith("demo|")) continue
        val word = if (candidate.kind == ReviewItemKind.WORD) words[candidate.id] else null
        val sentence = if (candidate.kind == ReviewItemKind.SENTENCE) sentences[candidate.id] else null
        val state = WordReviewCodec.decode(word?.reviewJson ?: sentence?.reviewJson)
        if (!reviewStateInQueue(state)) continue
        val title = word?.lemma?.takeIf(String::isNotBlank) ?: word?.surfaceForm ?: sentence?.sourceText ?: continue
        val books = if (word == null) setOfNotNull(sentence?.bookId) else
            encounters[word.lookupKey].orEmpty().mapNotNull { it.bookId }.toSet() + setOfNotNull(word.sourceBookId)
        result += ReviewPick(candidate, title, books, candidate.isDue(now), VocabularyStatusRules.of(state) == VocabularyStatus.LEARNING)
    }
    val sources = ai.allItemSources().groupBy { it.itemKey }
    val byKey = ai.allSentences().associateBy { it.sentenceKey }
    val states = ai.allFsrsStates().filter { it.itemKind == "grammar" }.associateBy { it.itemKey }
    for (item in ai.allItems()) {
        if (item.kind != "grammar" || item.status != "accepted" || item.itemKey.startsWith("demo|")) continue
        val books = sources[item.itemKey].orEmpty().mapNotNull { byKey[it.sentenceKey]?.bookId }.toSet()
        val schedule = states[item.itemKey]
        val candidate = ReviewCandidate(item.itemKey, ReviewItemKind.GRAMMAR, books.firstOrNull(),
            schedule?.reps ?: 0, schedule?.dueAtEpochMillis ?: Long.MAX_VALUE, item.createdAtEpochMillis)
        result += ReviewPick(candidate, item.canonical, books, candidate.isDue(now), schedule != null && schedule.state != "review")
    }
    return result.sortedWith(compareByDescending<ReviewPick> { it.due }.thenBy(com.jerreader.shared.library.LibraryNaturalOrder) { it.title })
}

@Composable
internal fun ReviewPickerScreen(graph: AppGraph, start: (String?, List<ReviewCandidate>) -> Unit) {
    var rows by remember { mutableStateOf(emptyList<ReviewPick>()) }
    var shelf by remember { mutableStateOf(emptyList<Pair<String, String>>()) }
    var chosen by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var book by rememberSaveable { mutableStateOf("") }
    var kind by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf("all") }
    var expanded by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(graph) {
        try {
            rows = reviewOptions(graph)
            shelf = graph.database.bookDao().allBooks().map { it.id to it.title }
                .sortedWith(compareBy(com.jerreader.shared.library.LibraryNaturalOrder) { it.second })
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
        loading = false
    }
    val visible = remember(rows, book, kind, filter) {
        rows.filter { LearningLoop.matches(book, it.books, it.candidate.kind.name.lowercase(), kind, filter, it.due, it.learning) }
    }
    val selected = if (chosen.isEmpty()) visible else rows.filter { it.key in chosen }
    val palette = jerreaderPalette.store
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            item(key = "filters") {
                Column(Modifier.fillMaxWidth().storePanel().padding(12.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("按书", modifier = Modifier.weight(1f))
                        Box {
                            TextButton({ expanded = true }) {
                                Text(shelf.firstOrNull { it.first == book }?.second ?: "全部书籍",
                                    modifier = Modifier.weight(1f, fill = false))
                                Spacer(Modifier.width(6.dp))
                                JerreaderGlyph(JerreaderIcon.CHEVRON_DOWN, LocalContentColor.current, Modifier.size(14.dp))
                            }
                            JerreaderMenu(expanded, { expanded = false }) {
                                for ((id, title) in listOf("" to "全部书籍") + shelf)
                                    JerreaderMenuItem(title, { book = id; expanded = false },
                                        lead = JerreaderMenuLead.CHECK, checked = id == book)
                            }
                        }
                    }
                    ReviewFilters(listOf("" to "全部", "word" to "词", "sentence" to "句子", "grammar" to "语法"), kind) { kind = it }
                    ReviewFilters(listOf("due" to "到期", "learning" to "学习中", "all" to "全部"), filter) { filter = it }
                    Text("可跨筛选勾选。不勾时复习当前筛选的全部卡片。", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.height(12.dp))
            }
            if (loading) item { CircularProgressIndicator() }
            else if (failed) item { Text("未能载入复习内容。", Modifier.fillMaxWidth().storePanel().padding(16.dp),
                color = MaterialTheme.colorScheme.error) }
            else if (visible.isEmpty()) item { Text("这个范围内还没有卡片。", Modifier.fillMaxWidth().storePanel().padding(16.dp)) }
            items(visible, key = { it.key }) { row ->
                val radius = palette.radii.panel.dp
                val top = if (row.key == visible.first().key) radius else 0.dp
                val foot = if (row.key == visible.last().key) radius else 0.dp
                val checked = row.key in chosen
                // iOS: a round mark, the text and a caption 到期, hairlines between the rows.
                Column(Modifier.fillMaxWidth().background(palette.homePaper, RoundedCornerShape(top, top, foot, foot))
                    .toggleable(value = checked, role = Role.Checkbox) { chosen = if (checked) chosen - row.key else chosen + row.key }) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (checked) JerreaderGlyph(JerreaderIcon.CHECK_CIRCLE_FILLED, palette.paperText, Modifier.size(20.dp))
                        else Box(Modifier.padding(1.dp).size(18.dp).border(1.5.dp, palette.paperText, CircleShape))
                        Text(row.title, Modifier.weight(1f), color = palette.paperText, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        if (row.due) Text("到期", style = MaterialTheme.typography.labelMedium, color = palette.paperText)
                    }
                    if (row.key != visible.last().key) com.jerreader.shared.ui.JerreaderRowSeparator(start = 12.dp)
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (chosen.isNotEmpty()) TextButton({ chosen = emptyList() }) { Text("清空勾选") }
            LearningButton(onClick = { start(book.ifBlank { null }, selected.take(LearningLoop.batchSize(selected.size)).map { it.candidate }) }, enabled = selected.isNotEmpty(),
                kind = LearningButtonKind.FILLED, fullWidth = true, modifier = Modifier.weight(1f).testTag("review-manual-start")) {
                Text(if (selected.size > LearningLoop.batchSize(selected.size)) "先复习前 50 张" else "开始复习 · ${selected.size} 张")
            }
        }
    }
}

@Composable
private fun ReviewFilters(options: List<Pair<String, String>>, selected: String, choose: (String) -> Unit) {
    // iOS 是分段控件。
    com.jerreader.shared.ui.JerreaderSegmentedPicker(options, selected, choose)
}
