package com.jerreader.android.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.room.withTransaction
import com.jerreader.android.AppGraph
import com.jerreader.android.data.*
import com.jerreader.android.learning.*
import com.jerreader.android.translation.StructuredModelChoice
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.learning.ReaderPracticeRules
import com.jerreader.shared.review.Fsrs
import com.jerreader.shared.review.FsrsScheduler
import com.jerreader.shared.review.ReviewGrade
import com.jerreader.shared.translation.*
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONArray

internal data class PracticeLine(
    val source: String, val result: TranslationResult, val bookId: String? = null, val title: String? = null,
    val locator: String? = null, val page: Int? = null, val region: String? = null,
    val storedKey: String? = null, val at: Long = 0
) {
    val key = storedKey ?: locatedSentenceKey(bookId, page, source, result.sourceLanguage.tag, result.targetLanguage.tag, locator, region)
    val kind get() = if (page == null) "book" else "comic"
    suspend fun record(graph: AppGraph) {
        graph.readSentences.write(ReadSentenceInput(ReadingOrigin(bookId, title, kind, locatorJson = locator, pageIndex = page, regionJson = region),
            source, result.translatedText, result.sourceLanguage, result.targetLanguage, result.providerIdentifier))
    }
    suspend fun enroll(graph: AppGraph) = graph.database.withTransaction {
        val dao = graph.database.learningAiDao()
        if (dao.sentenceByKey(key) == null) record(graph)
        check(dao.sentenceByKey(key) != null)
        val now = System.currentTimeMillis()
        dao.insertFsrsStatesIgnoringExisting(listOf(FsrsRows.row("direct", key, Fsrs.newCard(now), 0, 0, false, now)))
    }
    suspend fun grade(graph: AppGraph, rating: ReviewGrade, reviewing: Boolean, hinted: Boolean, objective: Boolean?, attempt: String) {
        graph.database.withTransaction {
            val dao = graph.database.learningAiDao()
            val now = System.currentTimeMillis()
            if (dao.quizSet(attempt) != null) return@withTransaction
            if (reviewing) {
                val row = checkNotNull(dao.fsrsState("direct|$key"))
                check(row.dueAtEpochMillis <= now)
                val next = FsrsScheduler().review(if (row.reps == 0) Fsrs.newCard(now) else FsrsRows.card(row), rating, now)
                dao.upsertFsrsState(FsrsRows.row("direct", key, next, row.reps + 1, row.lapses + (if (rating == ReviewGrade.Unknown) 1 else 0), false, now))
            }
            val scope = if (reviewing) """{"direct":"review"}""" else """{"direct":"practice"}"""
            val q = UUID.randomUUID().toString()
            val payload = JSONArray(listOf(source, result.translatedText)).toString()
            val set = QuizSetEntity(attempt, now, scope, "done", 1, false, null, null, now)
            val question = QuizQuestionEntity(q, attempt, 0, if (objective == null) "recall" else "restore_source", null,
                key, payload, key, "answered", now)
            val answer = QuizAnswerEntity(UUID.randomUUID().toString(), q, attempt, now, objective == true, hinted,
                rating.name.lowercase(), null, null, null, null)
            check(dao.insertQuizSetsIgnoringExisting(listOf(set)).single() >= 0)
            check(dao.insertQuizQuestionsIgnoringExisting(listOf(question)).single() >= 0)
            check(dao.insertQuizAnswersIgnoringExisting(listOf(answer)).single() >= 0)
        }
    }
}

private fun ReadSentenceEntity.practiceLine(): PracticeLine? {
    val src = LanguageCode.fromTag(sourceLanguage) ?: return null
    val dst = LanguageCode.fromTag(targetLanguage) ?: return null
    return PracticeLine(sourceText, TranslationResult(translatedText, src, dst, providerIdentifier), bookId, bookTitle,
        locatorJson, pageIndex, regionJson, sentenceKey, lastReadAtEpochMillis)
}

@Composable
internal fun PracticeButton(graph: AppGraph, line: PracticeLine, inReader: Boolean = false) {
    if (line.result.providerIdentifier == "local-dictionary" || line.source.isBlank() || line.result.translatedText.isBlank()) return
    var playing by remember(line.key, line.result.translatedText) { mutableStateOf(false) }
    TextButton({ playing = true }, modifier = Modifier.testTag("practice-this-sentence")) { Text("用这句练习") }
    if (playing) PracticeDialog(graph, listOf(line), false, inReader) { playing = false }
}

@Composable
internal fun RecentPracticePanel(graph: AppGraph) {
    val dao = remember(graph) { graph.database.learningAiDao() }
    val rows by remember(dao) { dao.recentTranslations() }.collectAsStateWithLifecycle(emptyList())
    val cached by remember(dao) { dao.practiceCache() }.collectAsStateWithLifecycle(emptyList())
    val states by remember(dao) { dao.directStates() }.collectAsStateWithLifecycle(emptyList())
    var filter by remember { mutableStateOf<String?>(null) }
    var playing by remember { mutableStateOf<List<PracticeLine>>(emptyList()) }
    var reviewing by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var help by remember { mutableStateOf(false) }
    var listing by remember { mutableStateOf(false) }
    val history = remember(rows) {
        rows.filter { it.providerIdentifier != "local-dictionary" && it.sourceText.isNotBlank() && it.translatedText.isNotBlank() }
            .mapNotNull { it.practiceLine() }
    }
    val cacheLines = remember(cached, history) {
        val places = history.filter { it.bookId != null }.groupBy { it.source }
        cached.mapNotNull { row ->
            val src = LanguageCode.entries.firstOrNull { it.name == row.sourceLanguage || it.tag == row.sourceLanguage } ?: return@mapNotNull null
            val dst = LanguageCode.entries.firstOrNull { it.name == row.targetLanguage || it.tag == row.targetLanguage } ?: return@mapNotNull null
            val text = row.normalizedSourceText.trim()
            if (text.isBlank() || row.translatedText.isBlank() || text == row.translatedText.trim()) return@mapNotNull null
            val matches = places[text].orEmpty().filter { it.result.sourceLanguage == src && it.result.targetLanguage == dst &&
                it.result.translatedText == row.translatedText && it.bookId != null }
            matches.singleOrNull()?.copy(at = row.lastAccessedAtEpochMillis) ?: PracticeLine(text,
                TranslationResult(row.translatedText, src, dst, row.providerIdentifier, isFromCache = true), at = row.lastAccessedAtEpochMillis)
        }.distinctBy { it.key }
    }
    // Only a deliberate tap on the cache button reads the separate cache as a question set.
    val lines = history
    LaunchedEffect(filter, lines) {
        if (filter != null && lines.none { it.bookId == filter }) filter = null
    }
    val locations = remember(history) {
        history.filter { it.bookId != null && !it.locator.isNullOrBlank() }.groupBy { it.source }
    }
    var cacheOffset by remember(cacheLines.firstOrNull()?.key, cacheLines.firstOrNull()?.at) { mutableIntStateOf(0) }
    val filtered = remember(lines, filter) { lines.filter { filter == null || it.bookId == filter } }
    val dueKeys = states.filter { it.dueAtEpochMillis <= System.currentTimeMillis() }.map { it.itemKey }.toSet()
    val due = history.filter { it.key in dueKeys }
    fun start(selection: List<PracticeLine>, review: Boolean = false) { playing = selection; reviewing = review }
    Column {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton({ start(filtered.take(5)) }, enabled = filtered.isNotEmpty(), modifier = Modifier.testTag("practice-recent")) { Text("练最近译句") }
            TextButton({ help = true }, modifier = Modifier.testTag("practice-help")) { Text("使用说明") }
        }
        if (cacheLines.isNotEmpty()) Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            TextButton({
                cacheOffset = 0
                start(cacheLines.take(5))
            }, modifier = Modifier.testTag("practice-cache")) { Text("从翻译缓存出题 · 本机练习") }
            if (cacheLines.size > 5) TextButton({
                cacheOffset = (cacheOffset + 5).takeIf { it < cacheLines.size } ?: 0
                start(cacheLines.drop(cacheOffset).take(5))
            }) { Text("换一组") }
        }
        if (due.isNotEmpty()) TextButton({ start(due, true) }) { Text("今天复习 · 已译句 ${due.size}") }
        if (lines.isNotEmpty()) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Box(Modifier.weight(1f)) {
                TextButton({ menu = true }) { Text(if (filter == null) "按书练" else filtered.firstOrNull()?.title ?: "清除筛选", maxLines = 1) }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text("全部书籍") }, { filter = null; menu = false })
                    lines.filter { it.bookId != null }.distinctBy { it.bookId }.forEach { item ->
                        DropdownMenuItem({ Text(item.title ?: "未命名") }, { filter = item.bookId; menu = false })
                    }
                }
            }
            val monday = LocalDate.now().with(java.time.DayOfWeek.MONDAY).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
            val week = filtered.filter { it.at >= monday }.take(5)
            TextButton({ start(week) }, enabled = week.isNotEmpty()) { Text("本周重练") }
            TextButton({ listing = true }) { Text("已译句") }
        }
    }
    if (listing) Dialog({ listing = false }) {
        Surface(shape = MaterialTheme.shapes.large) {
            Column(Modifier.padding(16.dp)) {
                TextButton({ listing = false }) { Text("完成") }
                androidx.compose.foundation.lazy.LazyColumn {
                    items(filtered.size) { i ->
                        val item = filtered[i]
                        TextButton({ start(listOf(item)) }) { Text(item.source + "\n" + (item.title ?: "来源未知"), maxLines = 3) }
                    }
                }
            }
        }
    }
    if (help) AlertDialog(onDismissRequest = { help = false }, title = { Text("使用说明") },
        text = { Text("每次点译都会更新缓存顺序。缓存出题每组最多五句，按译文补全原句，留在本机。清空已译句后，仍可手动从独立的翻译缓存出题。翻译后也可点「用这句练习」。先想意思，再看译文自评。收藏方便查找，加入复习后才安排到期。普通练习不改复习间隔。AI 换一道只发送这句和译文，可能计费。") },
        confirmButton = { TextButton({
            help = false
            start(listOf(PracticeLine("雨がやんだ。", TranslationResult("雨停了。", LanguageCode.JAPANESE, LanguageCode.CHINESE_SIMPLIFIED, "demo"))))
        }) { Text("试一题") } }, dismissButton = { TextButton({ help = false }) { Text("完成") } })
    if (playing.isNotEmpty()) PracticeDialog(graph, playing, reviewing, false, locations) { playing = emptyList() }
}

@Composable
private fun PracticeDialog(graph: AppGraph, lines: List<PracticeLine>, review: Boolean, fromReader: Boolean,
                           locations: Map<String, List<PracticeLine>> = emptyMap(), close: () -> Unit) {
    val outcomes = remember { mutableStateListOf<String>() }
    var showingResult by remember { mutableStateOf(false) }
    var index by remember { mutableStateOf(0) }
    val context = LocalContext.current
    if (showingResult) AlertDialog(onDismissRequest = { showingResult = false }, title = { Text("本次结果") },
        text = { Column {
            for (category in listOf("与原句一致", "提示后还原", "与原句不同", "只看答案后自评")) {
                Text(category + "  " + outcomes.count { it == category })
            }
        } }, confirmButton = { TextButton({ showingResult = false }) { Text("返回") } })
    Dialog(close) {
        key(index) {
            val line = lines[index]
            val alternatives = remember(line, locations) {
                if (line.bookId != null) emptyList() else locations[line.source].orEmpty().filter {
                    it.result.translatedText == line.result.translatedText && it.result.sourceLanguage == line.result.sourceLanguage &&
                        it.result.targetLanguage == line.result.targetLanguage
                }
            }
            var choose by remember { mutableStateOf(false) }
            val scope = rememberCoroutineScope()
            val attempt = remember { UUID.randomUUID().toString() }
            val canSave = graph.learningAISettings.current().savesHistory && line.result.providerIdentifier != "demo"
            val term = remember { ReaderPracticeRules.missingWord(line.source).takeIf { it.length >= 2 && it != line.source.trim() }.orEmpty() }
            var entry by remember { mutableStateOf("") }
            var hint by remember { mutableStateOf(0) }
            var revealed by remember { mutableStateOf(false) }
            var graded by remember { mutableStateOf(false) }
            var busy by remember { mutableStateOf(false) }
            var preparing by remember { mutableStateOf(false) }
            var enrolled by remember { mutableStateOf(false) }
            var pieces by remember { mutableStateOf(if (review) emptyList() else graph.preparedOrders.lookup(line.key, line.result.translatedText)) }
            var ordered by remember { mutableStateOf<List<Int>>(emptyList()) }
            var right by remember { mutableStateOf<Boolean?>(null) }
            var note by remember { mutableStateOf("") }
            LaunchedEffect(line.key) { enrolled = graph.database.learningAiDao().fsrsState("direct|" + line.key) != null }
            fun save(action: suspend () -> Unit) {
                if (busy) return
                busy = true
                scope.launch {
                    try { action() } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { note = "操作未完成，请重试。" } finally { busy = false }
                }
            }
            Surface(shape = MaterialTheme.shapes.large) {
                Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text((if (review) "今天复习 " else "练习 ") + "${index + 1} / ${lines.size}")
                        TextButton(close) { Text("完成") }
                    }
                    Text(line.title ?: "来源未知", style = MaterialTheme.typography.labelMedium)
                    if (revealed || (pieces.isEmpty() && term.isEmpty())) Text(line.source, style = MaterialTheme.typography.titleLarge)
                    if (!revealed) {
                        if (pieces.isEmpty() && term.isNotEmpty()) {
                            Text(line.result.translatedText, style = MaterialTheme.typography.titleMedium)
                            Text(line.source.replace(term, "［____］"))
                            OutlinedTextField(entry, { entry = it }, label = { Text("按译文补全原句") }, modifier = Modifier.testTag("practice-entry"))
                            Button({ right = entry.trim() == term; revealed = true }, enabled = entry.isNotBlank()) { Text("确认答案") }
                        } else if (pieces.isEmpty()) Text("先想一想这句话的意思。")
                        else {
                            Text("排回书里的原句")
                            Text(ordered.joinToString("") { pieces[it] })
                            pieces.forEachIndexed { i, part ->
                                OutlinedButton({ ordered = ordered + i }, enabled = i !in ordered) { Text(part) }
                            }
                            TextButton({ ordered = ordered.dropLast(1) }, enabled = ordered.isNotEmpty()) { Text("撤回") }
                            Button({ right = ordered.joinToString("") { pieces[it] } == line.source; revealed = true },
                                enabled = ordered.size == pieces.size) { Text("确认答案") }
                        }
                        if (hint > 0) Text(if (term.isNotEmpty()) "首字  " + term.take(1) else "意思提示  " + line.result.translatedText.take(1) + "…")
                        if (hint > 1) Text(if (term.isNotEmpty()) "原句开头  " + line.source.take(6) + "…" else line.result.translatedText.take(3) + "…")
                        Row {
                            TextButton({ hint++ }, enabled = hint < 2) { Text("提示") }
                            Button({ revealed = true }, modifier = Modifier.testTag("practice-reveal")) { Text(if (term.isEmpty() && pieces.isEmpty()) "看译文" else "看答案") }
                        }
                        if (!review && pieces.isEmpty()) {
                            TextButton({
                                preparing = true
                                scope.launch {
                                    val parts = runCatching {
                                        val response = graph.structuredAI.runText(AIFeature.QUIZ,
                                            "只返回由原句按原顺序切成的 3 至 8 个意义片段组成的 JSON 字符串数组。保留空格，标点不单列，不改字。",
                                            line.source + "\n译文 " + line.result.translatedText, 450, model = StructuredModelChoice.Learning)
                                        val array = JSONArray(requireNotNull(response))
                                        List(array.length()) { array.getString(it) }
                                    }.getOrNull()
                                    preparing = false
                                    if (!revealed && hint == 0 && entry.isEmpty()) {
                                        if (parts != null && ReaderPracticeRules.validOrder(line.source, parts)) pieces = parts.drop(1) + parts.first()
                                        else note = "没有可用的新题，继续本机练习。"
                                    }
                                }
                            }, enabled = !preparing && hint == 0 && entry.isEmpty()) { Text(if (preparing) "正在换题…" else "AI 换一道") }
                            Text("只发送原句与译文，可能计费。", style = MaterialTheme.typography.bodySmall)
                        }
                    } else {
                        right?.let { Text(if (it) (if (hint == 0) "与原句一致" else "提示后还原") else "与原句不同") }
                        Text(line.result.translatedText, style = MaterialTheme.typography.titleMedium)
                        if (!graded) {
                            Text(if (review) "复习评级" else "本次自评，不调整复习间隔")
                            Row {
                                listOf("不认识" to ReviewGrade.Unknown, "模糊" to ReviewGrade.Fuzzy, "认识" to ReviewGrade.Known).forEach { (label, value) ->
                                    TextButton({
                                        save {
                                            if (canSave || review) line.grade(graph, value, review, hint > 0, right, attempt)
                                            outcomes.add(right?.let { if (!it) "与原句不同" else if (hint > 0) "提示后还原" else "与原句一致" }
                                                ?: "只看答案后自评")
                                            graded = true
                                            note = if (review) "已安排下次复习。" else if (canSave) "已记录本次练习。" else "本次练习不留记录。"
                                        }
                                    }, enabled = !busy) { Text(label) }
                                }
                            }
                        }
                        if (canSave && !review) {
                            Button({ save { line.enroll(graph); enrolled = true } }, enabled = !enrolled && !busy, modifier = Modifier.testTag("practice-enroll")) {
                                Text(if (enrolled) "已加入复习" else "加入复习")
                            }
                            TextButton({ save {
                                graph.learningRecords.saveTranslationFavorite(line.source, line.result, line.bookId, line.title, line.locator, line.kind, line.page, line.region)
                                note = "已收藏译文。"
                            } }) { Text("收藏译文") }
                        }
                        if (fromReader) TextButton(close) { Text("回到原文") }
                        else if (line.bookId != null && line.locator != null) TextButton({ save {
                            if (!openLearningSource(context, graph, line.bookId, line.locator, line.region)) note = "原书已移除。"
                        } }) { Text("回到原文") }
                        else if (alternatives.isNotEmpty()) Box {
                            TextButton({ choose = true }) { Text("选择出处") }
                            DropdownMenu(choose, { choose = false }) {
                                alternatives.forEachIndexed { i, place ->
                                    DropdownMenuItem({ Text((i+1).toString() + " · " + (place.title ?: "未命名") +
                                        (place.page?.let { " · 第 " + (it + 1) + " 页" } ?: "")) }, {
                                        choose = false
                                        save {
                                            if (!openLearningSource(context, graph, requireNotNull(place.bookId), place.locator, place.region))
                                                note = "原书已移除。"
                                        }
                                    })
                                }
                            }
                        } else Text("没有原书位置，可继续练习。")
                        if (graded && index < lines.lastIndex) Button({ index++ }) { Text("下一题") }
                        else if (graded) Button({ showingResult = true }) { Text("看结果") }
                    }
                    if (note.isNotEmpty()) Text(note)
                }
            }
        }
    }
}
