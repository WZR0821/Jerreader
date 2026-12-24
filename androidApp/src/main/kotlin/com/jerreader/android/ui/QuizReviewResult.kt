package com.jerreader.android.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.jerreader.android.AppGraph
import com.jerreader.android.data.BookEntity
import com.jerreader.android.data.WordLookupEntity
import com.jerreader.android.learning.LearningRecordRepository
import com.jerreader.android.learning.QuizQuestionView
import com.jerreader.android.learning.QuizReview
import com.jerreader.android.learning.QuizReviewCandidate
import com.jerreader.android.learning.QuizReviewUndo
import com.jerreader.shared.learning.LearningLoop
import com.jerreader.shared.ui.JerreaderNavigationBar
import com.jerreader.shared.ui.jerreaderCanvasBackground
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun QuizReviewResult(
    graph: AppGraph, setId: String, wrong: Int, onReview: () -> Unit, onRetry: suspend () -> Boolean
) {
    val review = remember(graph) { QuizReview(graph.database, graph.bundledDictionaries) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var rows by remember(setId) { mutableStateOf(emptyList<QuizReviewCandidate>()) }
    var unchecked by rememberSaveable(setId) { mutableStateOf(emptyList<String>()) }
    val selected = rows.filterNot { it.id in unchecked }
    var added by rememberSaveable(setId) { mutableStateOf(false) }
    var undo by remember(setId) { mutableStateOf<QuizReviewUndo?>(null) }
    var failure by remember(setId) { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var latest by remember { mutableStateOf<BookEntity?>(null) }
    var due by remember { mutableIntStateOf(0) }
    var detail by remember { mutableStateOf<QuizReviewCandidate?>(null) }

    fun perform(failed: String = "操作未能完成，请重试。", block: suspend () -> Unit) {
        if (busy) return
        busy = true
        failure = null
        scope.launch {
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { failure = failed }
            finally { busy = false }
        }
    }
    LaunchedEffect(setId) {
        rows = review.candidates(setId)
        latest = graph.database.bookDao().allBooks().filter { it.lastOpenedAtEpochMillis != null }
            .maxByOrNull { it.lastOpenedAtEpochMillis ?: 0L }
    }
    LaunchedEffect(setId, added) { due = graph.learningRecords.reviewCounts().due }
    LaunchedEffect(undo) { if (undo != null) { delay(5000L); undo = null } }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (rows.isNotEmpty()) LearningCard {
            val mistakes = rows.filterNot { it.correct }.groupBy { it.label }
            if (LearningLoop.showWeakest(mistakes.size)) {
                Text("最薄弱的点", style = MaterialTheme.typography.titleMedium)
                val weakest = mistakes.values.sortedByDescending { it.size }.take(3)
                for (group in weakest) {
                    LearningButton({ detail = group.first() }, tint = MaterialTheme.colorScheme.onSurface) { Text(group.first().label) }
                }
            }
            Text("答错或用过提示", style = MaterialTheme.typography.titleMedium)
            for (row in rows) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = row.id !in unchecked, onCheckedChange = { checked ->
                        unchecked = if (checked) unchecked - row.id else unchecked + row.id
                    }, enabled = !added && !busy, modifier = Modifier.testTag("quiz-select-" + row.question.position))
                    TextButton(onClick = { detail = row }, modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(row.label)
                            Text(row.preview, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text(if (row.correct) "用过提示" else "答错了", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (!added) LearningButton(onClick = {
                perform("未能保存复习，请重试。") { undo = review.add(selected); added = true }
            }, enabled = !busy && selected.isNotEmpty(), kind = LearningButtonKind.TINTED, modifier = Modifier.testTag("quiz-review-add")) {
                Text("把选中的 ${selected.size} 条加进今天的复习")
            } else Row(verticalAlignment = Alignment.CenterVertically) {
                Text("已加进今天的复习")
                undo?.let { previous ->
                    TextButton(onClick = {
                        perform("未能撤销，请重试。") { previous.undo(); undo = null; added = false }
                    }, modifier = Modifier.testTag("quiz-review-undo")) { Text("撤销") }
                }
            }
        }
        failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        val next = LearningLoop.next(wrong, due, latest != null)
        if (next.isNotEmpty()) Text("接下来", style = MaterialTheme.typography.titleMedium)
        when (next) {
            "retry" -> LearningButton(onClick = {
                perform { if (!onRetry()) failure = "这组错题已不可用，请换个范围。" }
            }, enabled = !busy, kind = LearningButtonKind.FILLED, modifier = Modifier.testTag("quiz-retry")) {
                Text("重练错的 $wrong 道")
            }
            "review" -> LearningButton(onClick = onReview, kind = LearningButtonKind.FILLED) { Text("开始今天的复习（到期 $due）") }
            "read" -> latest?.let { book ->
                LearningButton(onClick = {
                    perform { if (!openLearningSource(context, graph, book.id, null)) failure = "这本书已不在书架上。" }
                }, kind = LearningButtonKind.FILLED) { Text("继续读《${book.title}》") }
            }
        }
    }
    detail?.let { row ->
        val name = when (LearningLoop.detail(row.kind)) { "word" -> "词语详情"; "grammar" -> "语法详情"; else -> "题目详情" }
        val question = QuizQuestionView.parse(row.question.type, row.question.payloadJson)
        val book = row.origin?.bookId ?: row.favorite?.bookId
        val locator = row.origin?.locatorJson ?: row.favorite?.locatorJson
        val page = row.origin?.pageIndex ?: row.favorite?.pageIndex
        val key = row.original?.lookupKey ?: row.entry?.let { LearningRecordRepository.wordKey(it) } ?: row.word?.lookupKey
        var record by remember(row.id) { mutableStateOf<WordLookupEntity?>(null) }
        var loaded by remember(row.id) { mutableStateOf(false) }
        LaunchedEffect(key) {
            if (row.kind == "w" && key != null) record = graph.database.learningDao().word(key)
            loaded = true
        }
        // iOS pushes a page. A dialog window reads the system density again, so hand the app's in.
        val density = androidx.compose.ui.platform.LocalDensity.current
        androidx.compose.ui.window.Dialog(onDismissRequest = { detail = null },
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
            CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides density) {
                Scaffold(modifier = Modifier.jerreaderCanvasBackground(), containerColor = androidx.compose.ui.graphics.Color.Transparent,
                    contentColor = MaterialTheme.colorScheme.onBackground,
                    topBar = { JerreaderNavigationBar(name, "", { detail = null }) }) { padding ->
                    Box(Modifier.fillMaxSize().padding(padding)) {
                        val word = record
                        if (!loaded) LinearProgressIndicator()
                        else if (word != null) WordRecordDetailScreen(word, graph.learningRecords, graph) { favorite ->
                            graph.learningRecords.setWordFavorite(word.lookupKey, favorite)
                            record = graph.database.learningDao().word(word.lookupKey)
                        }
                        else Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (row.focus.isNotEmpty()) Text(row.focus + " · " + row.meaning)
                            Text(row.source)
                            if (row.translation.isNotBlank()) Text(row.translation)
                            if (question is QuizQuestionView.Choice) {
                                Text(question.prompt)
                                question.options.forEachIndexed { i, option -> Text(if (i == question.answer) "✓ $option" else option) }
                                question.explanation?.let { Text(it) }
                            }
                            if (book != null && (page != null || locator != null)) TextButton({
                                perform { openLearningSource(context, graph, book, locator, row.origin?.regionJson ?: row.favorite?.regionJson, page) }
                            }) { Text("回到原文") }
                        }
                    }
                }
            }
        }
    }
}
