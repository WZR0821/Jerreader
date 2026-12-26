package com.jerreader.android.ui

import com.jerreader.shared.ai.QuizTextGate
import com.jerreader.shared.ui.JerreaderConfirmPopover
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontFamily
import com.jerreader.shared.ui.JerreaderMenu
import com.jerreader.shared.ui.JerreaderMenuItem
import com.jerreader.shared.ui.StorePanelKind
import com.jerreader.shared.ui.storePanel
import com.jerreader.shared.ui.LocalJerreaderReduceMotion
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.room.withTransaction
import com.jerreader.android.AppGraph
import com.jerreader.android.data.*
import com.jerreader.android.learning.*
import com.jerreader.android.translation.StructuredModelChoice
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.ui.jerreaderPalette
import com.jerreader.shared.ui.JerreaderSheetDialog
import com.jerreader.shared.ui.JerreaderGlyph
import com.jerreader.shared.ui.JerreaderIcon
import com.jerreader.shared.ui.SettingsGroup
import com.jerreader.shared.ui.SettingsValueRow
import com.jerreader.shared.ui.plainSecondary
import com.jerreader.shared.ui.largeInterfaceLayout
import androidx.compose.ui.text.style.TextAlign
import com.jerreader.shared.learning.ReaderPracticeRules
import com.jerreader.shared.review.Fsrs
import com.jerreader.shared.review.FsrsScheduler
import com.jerreader.shared.review.ReviewForecast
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
    suspend fun grade(database: JerreaderDatabase, rating: ReviewGrade, reviewing: Boolean, hinted: Boolean, objective: Boolean?, attempt: String, forecast: ReviewForecast? = null): Boolean =
        database.withTransaction {
            val dao = database.learningAiDao()
            val now = System.currentTimeMillis()
            if (dao.quizSet(attempt) != null) return@withTransaction false
            if (reviewing) {
                val row = dao.fsrsState("direct|$key") ?: return@withTransaction false
                if (row.dueAtEpochMillis > now) return@withTransaction false
                val start = if (row.reps == 0) null else FsrsRows.card(row)
                if (forecast != null && forecast.original != start) return@withTransaction false
                val next = forecast?.answer(rating, now) ?: FsrsScheduler().review(start ?: Fsrs.newCard(now), rating, now)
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
            true
        }
}

private fun ReadSentenceEntity.practiceLine(): PracticeLine? {
    val src = LanguageCode.fromTag(sourceLanguage) ?: return null
    val dst = LanguageCode.fromTag(targetLanguage) ?: return null
    return PracticeLine(sourceText, TranslationResult(translatedText, src, dst, providerIdentifier), bookId, bookTitle,
        locatorJson, pageIndex, regionJson, sentenceKey, lastReadAtEpochMillis)
}

private class PracticeChoice(val label: String, val tag: String? = null, val enabled: Boolean = true, val run: () -> Unit)

@Composable
internal fun RecentPracticePanel(graph: AppGraph, onGuide: () -> Unit) {
    val dao = remember(graph) { graph.database.learningAiDao() }
    val rows by remember(dao) { dao.recentTranslations() }.collectAsStateWithLifecycle(emptyList())
    val cached by remember(dao) { dao.practiceCache() }.collectAsStateWithLifecycle(emptyList())
    val states by remember(dao) { dao.directStates() }.collectAsStateWithLifecycle(emptyList())
    var filter by remember { mutableStateOf<String?>(null) }
    var playing by remember { mutableStateOf<List<PracticeLine>>(emptyList()) }
    var reviewing by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var listing by remember { mutableStateOf(false) }
    val reports by remember(graph) { graph.database.sessionDao().observeBlockedSources() }
        .collectAsStateWithLifecycle(initialValue = null)
    val blocked = remember(reports) { reports?.toSet() }
    fun allows(text: String, translation: String, language: String) = blocked != null &&
        QuizTextGate.admits(text, translation, language) && QuizTextGate.blockedKey(text) !in blocked
    val history = remember(rows) {
        rows.filter { it.origin != "page" && it.providerIdentifier !in setOf("local-dictionary", "demo") && it.sourceText.isNotBlank() && it.translatedText.isNotBlank() }
            .mapNotNull { it.practiceLine() }
    }
    val cacheLines = remember(cached, history, filter, rows, blocked) {
        val pages = rows.filter { it.origin == "page" }.map { it.sourceText }.toSet()
        val places = history.filter { it.bookId != null }.groupBy { it.source }
        cached.mapNotNull { row ->
            val src = LanguageCode.entries.firstOrNull { it.name == row.sourceLanguage || it.tag == row.sourceLanguage } ?: return@mapNotNull null
            val dst = LanguageCode.entries.firstOrNull { it.name == row.targetLanguage || it.tag == row.targetLanguage } ?: return@mapNotNull null
            val text = row.normalizedSourceText.trim()
            if (!allows(text, row.translatedText, src.tag)) return@mapNotNull null
            val matches = places[text].orEmpty().filter { it.result.sourceLanguage == src && it.result.targetLanguage == dst &&
                it.result.translatedText == row.translatedText && it.result.providerIdentifier == row.providerIdentifier &&
                it.bookId != null && (filter == null || it.bookId == filter) }
            if (matches.isEmpty() && (filter != null || text in pages)) return@mapNotNull null
            matches.singleOrNull()?.copy(at = row.lastAccessedAtEpochMillis) ?: PracticeLine(text,
                TranslationResult(row.translatedText, src, dst, row.providerIdentifier, isFromCache = true), at = row.lastAccessedAtEpochMillis)
        }.distinctBy { it.key }
    }
    // Only a deliberate tap on the cache button reads the separate cache as a question set.
    val lines = history
    val locations = remember(history, filter) {
        history.filter { it.bookId != null && (filter == null || it.bookId == filter) &&
            (!it.locator.isNullOrBlank() || it.page != null) }.groupBy { it.source }
    }
    var cacheOffset by remember(cacheLines.firstOrNull()?.key, cacheLines.firstOrNull()?.at) { mutableIntStateOf(0) }
    val listed = remember(lines, filter) { lines.filter { filter == null || it.bookId == filter } }
    val filtered = remember(listed, blocked) {
        listed.filter { allows(it.source, it.result.translatedText, it.result.sourceLanguage.tag) }
    }
    val now = learningClock()
    val dueKeys = states.filter { it.dueAtEpochMillis <= now }.map { it.itemKey }.toSet()
    val due = filtered.filter { it.key in dueKeys }
    fun start(selection: List<PracticeLine>, review: Boolean = false) { playing = selection; reviewing = review }
    val reduce = LocalJerreaderReduceMotion.current
    val rotation = remember { Animatable(0f) }
    val turnScope = rememberCoroutineScope()
    val current = cacheLines.getOrNull(cacheOffset) ?: filtered.firstOrNull()
    val sample = current?.source ?: "雨がやんだ。"
    val prompt = current?.result?.translatedText ?: "雨停了。"
    Column(Modifier.fillMaxWidth().storePanel(StorePanelKind.HERO).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // In the dark the clip bar is a board of the theme, not the pale label.
        val dark = jerreaderPalette.isDark
        val labelColors = ButtonDefaults.textButtonColors(
            contentColor = if (dark) jerreaderPalette.store.text else jerreaderPalette.store.shelfLabelText)
        val labelStyle = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
        Row(Modifier.fillMaxWidth().storePanel(if (dark) StorePanelKind.PANEL else StorePanelKind.LABEL).heightIn(min = 44.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (lines.isNotEmpty()) {
                Box(Modifier.weight(1f, fill = false)) {
                    TextButton(colors = labelColors, onClick = { menu = true }) { Text(if (filter == null) "按书练" else filtered.firstOrNull()?.title ?: "清除筛选", style = labelStyle, maxLines = 1) }
                    JerreaderMenu(menu, { menu = false }) {
                        JerreaderMenuItem("全部书籍", { filter = null; menu = false })
                        lines.filter { it.bookId != null }.distinctBy { it.bookId }.forEach { item ->
                            JerreaderMenuItem(item.title ?: "未命名", { filter = item.bookId; menu = false })
                        }
                    }
                }
                TextButton(colors = labelColors, onClick = { listing = true }) { Text("已译句", style = labelStyle) }
            }
            Spacer(Modifier.weight(1f))
            TextButton(colors = labelColors, onClick = onGuide, modifier = Modifier.testTag("practice-help")) {
                Text("使用说明", style = labelStyle, textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline)
            }
        }
        PracticeManuscript(sample, prompt, Modifier.fillMaxWidth().graphicsLayer {
            rotationX = rotation.value
            transformOrigin = TransformOrigin(.5f, 0f)
            cameraDistance = 15 * density
            alpha = ((88f - rotation.value) / 24f).coerceIn(0f, 1f)
        })
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LearningButton(onClick = { start(filtered.take(5)) }, enabled = filtered.isNotEmpty(), kind = LearningButtonKind.FILLED,
                height = 46.dp, modifier = Modifier.weight(1f).testTag("practice-recent")) { Text("练最近译句") }
            if (cacheLines.size > 5) FilledTonalIconButton(onClick = {
                turnScope.launch {
                    if (!reduce) rotation.animateTo(88f, tween(420, easing = CubicBezierEasing(.4f, 0f, .6f, 1f)))
                    cacheOffset = (cacheOffset + 5).takeIf { it < cacheLines.size } ?: 0
                    rotation.snapTo(0f)
                    start(cacheLines.drop(cacheOffset).take(5))
                }
            }, enabled = !rotation.isRunning, shape = CircleShape,
                modifier = Modifier.size(46.dp).semantics { contentDescription = "换一组" }) {
                JerreaderGlyph(JerreaderIcon.ARROW_TRIANGLE_CIRCLEPATH, LocalContentColor.current, Modifier.size(22.dp))
            }
        }
        // Two to a row at one width; large text takes a single column.
        val more = buildList {
            if (cacheLines.isNotEmpty()) add(PracticeChoice("从翻译缓存出题", "practice-cache") {
                cacheOffset = 0
                start(cacheLines.take(5))
            })
            if (lines.isNotEmpty()) {
                val monday = LocalDate.now().with(java.time.DayOfWeek.MONDAY).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
                val week = filtered.filter { it.at >= monday }.take(5)
                add(PracticeChoice("本周重练", enabled = week.isNotEmpty()) { start(week) })
            }
            if (due.isNotEmpty()) add(PracticeChoice("今天复习 · 已译句 ${due.size}") { start(due, true) })
            add(PracticeChoice("试一题", "practice-try") {
                start(listOf(PracticeLine("雨がやんだ。", TranslationResult("雨停了。", LanguageCode.JAPANESE, LanguageCode.CHINESE_SIMPLIFIED, "demo"))))
            })
        }
        val columns = if (largeInterfaceLayout) 1 else 2
        more.chunked(columns).forEach { row ->
            Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { choice ->
                    LearningButton(onClick = choice.run, enabled = choice.enabled, kind = LearningButtonKind.TINTED, height = 36.dp,
                        inset = 6.dp, modifier = Modifier.weight(1f).fillMaxHeight()
                            .then(choice.tag?.let { Modifier.testTag(it) } ?: Modifier)) {
                        Text(choice.label, maxLines = 2, textAlign = TextAlign.Center, fontSize = 14.sp)
                    }
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
    // 已译句: a picked line is practised inside the same sheet, and 完成 there returns to the list (iOS pushes it).
    if (listing) {
        var picked by remember { mutableStateOf<PracticeLine?>(null) }
        val listState = androidx.compose.foundation.lazy.rememberLazyListState()
        PracticeDialog(graph, listOfNotNull(picked), false, locations,
            onDone = picked?.let { { picked = null } },
            list = {
                androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxSize().padding(horizontal = 20.dp), state = listState,
                    contentPadding = PaddingValues(vertical = 16.dp)) {
                    items(listed.size) { i ->
                        val item = listed[i]
                        GroupedListRow(i == 0, i == listed.lastIndex, { picked = item }, enabled = item in filtered) {
                            Text(item.source, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(item.title ?: "来源未知", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }) { listing = false }
    }
    if (playing.isNotEmpty()) PracticeDialog(graph, playing, reviewing, locations) { playing = emptyList() }
}

/** The practice sheet; with no [lines] it holds [list] under the title 已译句. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PracticeDialog(graph: AppGraph, lines: List<PracticeLine>, review: Boolean,
                           locations: Map<String, List<PracticeLine>> = emptyMap(), onDone: (() -> Unit)? = null,
                           list: @Composable () -> Unit = {}, close: () -> Unit) {
    val outcomes = remember(lines) { mutableStateListOf<String>() }
    var showingResult by remember(lines) { mutableStateOf(false) }
    var index by remember(lines) { mutableStateOf(0) }
    val context = LocalContext.current
    JerreaderSheetDialog(
        title = if (lines.isEmpty()) "已译句" else (if (review) "今天复习 " else "练习 ") + "${index + 1} / ${lines.size}",
        onDismiss = close,
        allowMedium = false,
        onAction = onDone,
        scene = true
    ) {
        if (onDone != null) androidx.activity.compose.BackHandler(onBack = onDone)
        if (lines.isEmpty()) list()
        else key(index) {
            val line = lines[index]
            val alternatives = remember(line, locations) {
                if (line.bookId != null) emptyList() else locations[line.source].orEmpty().filter {
                    it.result.translatedText == line.result.translatedText && it.result.sourceLanguage == line.result.sourceLanguage &&
                        it.result.targetLanguage == line.result.targetLanguage &&
                        it.result.providerIdentifier == line.result.providerIdentifier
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
            var forecast by remember { mutableStateOf<ReviewForecast?>(null) }
            LaunchedEffect(review, line.key, revealed) {
                if (review && revealed) {
                    val row = graph.database.learningAiDao().fsrsState("direct|" + line.key)
                    val start = row?.takeIf { it.reps > 0 }?.let(FsrsRows::card)
                    forecast = ReviewForecast(start, System.currentTimeMillis())
                }
            }
            var busy by remember { mutableStateOf(false) }
            var preparing by remember { mutableStateOf(false) }
            var favorite by remember { mutableStateOf<Boolean?>(null) }
            var confirmChange by remember { mutableStateOf(false) }
            var pieces by remember { mutableStateOf(if (review) emptyList() else graph.preparedOrders.lookup(line.key, line.result.translatedText)) }
            var ordered by remember { mutableStateOf<List<Int>>(emptyList()) }
            var right by remember { mutableStateOf<Boolean?>(null) }
            var note by remember { mutableStateOf("") }
            LaunchedEffect(line.key) {
                favorite = graph.learningRecords.isTranslationFavorited(line.source, line.result, line.bookId, line.page)
            }
            fun save(failed: String = "操作未完成，请重试。", action: suspend () -> Unit) {
                if (busy) return
                busy = true
                scope.launch {
                    try { action() } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { note = failed } finally { busy = false }
                }
            }
            Surface(Modifier.fillMaxSize(), color = androidx.compose.ui.graphics.Color.Transparent, contentColor = MaterialTheme.colorScheme.onSurface) {
                // One board on the scene holds the question, the input and the feedback.
                Column(Modifier.imePadding().wrapContentHeight(Alignment.Top).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp)
                    .fillMaxWidth().storePanel().padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    val secondary = MaterialTheme.colorScheme.plainSecondary
                    val title3 = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Normal)
                    Text(line.title ?: "来源未知", style = MaterialTheme.typography.labelMedium, color = secondary)
                    if (pieces.isEmpty()) {
                        if (!revealed && term.isNotEmpty()) {
                            Text(line.result.translatedText, style = title3)
                            Text(line.source.replace(term, "［____］"))
                            LearningTextField("按译文补全原句", entry, Modifier.testTag("practice-entry")) { entry = it }
                            PracticeButton("确认答案", { right = entry.trim() == term; revealed = true }, Modifier.fillMaxWidth(),
                                enabled = entry.isNotBlank(), primary = true)
                        } else {
                            Text(line.source, style = title3)
                            if (!revealed) Text("先想一想这句话的意思。", color = secondary)
                        }
                    } else {
                        // What was arranged stays on screen after the answer, as on iOS.
                        Text("排回书里的原句", style = MaterialTheme.typography.titleMedium)
                        Text(ordered.joinToString("") { pieces[it] })
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            pieces.forEachIndexed { i, part ->
                                PracticeButton(part, { ordered = ordered + i }, enabled = !revealed && !preparing && i !in ordered)
                            }
                        }
                        if (!revealed) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PracticeButton("撤回", { ordered = ordered.dropLast(1) }, Modifier.weight(1f),
                                enabled = !preparing && ordered.isNotEmpty())
                            PracticeButton("确认答案", { right = ordered.joinToString("") { pieces[it] } == line.source; revealed = true },
                                Modifier.weight(1f), enabled = ordered.size == pieces.size, primary = true)
                        }
                    }
                    if (!revealed) {
                        if (hint > 0) Text(if (term.isNotEmpty()) "首字  " + term.take(1) else "意思提示  " + line.result.translatedText.take(1) + "…")
                        if (hint > 1) Text(if (term.isNotEmpty()) "原句开头  " + line.source.take(6) + "…" else line.result.translatedText.take(3) + "…")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PracticeButton("提示", { hint++ }, Modifier.weight(1f), enabled = hint < 2)
                            // The main button only where there is no 确认答案 above.
                            PracticeButton(if (term.isEmpty() && pieces.isEmpty()) "看译文" else "看答案", { revealed = true },
                                modifier = Modifier.weight(1f).testTag("practice-reveal"), primary = term.isEmpty() && pieces.isEmpty())
                        }
                        if (!review && line.result.providerIdentifier != "demo" && ReaderPracticeRules.canOrder(line.source)) {
                            fun replaceQuestion() {
                                if (preparing) return
                                val previousOrder = ordered
                                val previousEntry = entry
                                preparing = true
                                scope.launch {
                                    val parts = runCatching {
                                        val response = graph.structuredAI.runText(AIFeature.QUIZ,
                                            ReaderPracticeRules.ORDER_PROMPT,
                                            line.source + "\n译文 " + line.result.translatedText, 450, model = StructuredModelChoice.Learning)
                                        response?.let { ReaderPracticeRules.order(line.source, it) }
                                    }.getOrNull()
                                    preparing = false
                                    if (!revealed && ordered == previousOrder && entry == previousEntry) {
                                        if (parts != null) {
                                            pieces = parts.drop(1) + parts.first()
                                            entry = ""
                                            ordered = emptyList()
                                            hint = 0
                                            note = ""
                                        }
                                        else note = "没有可用的新题，继续本机练习。"
                                    }
                                }
                            }
                            Box {
                                PracticeButton(if (preparing) "正在换题…" else "AI 换一道", {
                                    if (entry.isNotEmpty() || ordered.isNotEmpty()) confirmChange = true else replaceQuestion()
                                }, enabled = !preparing)
                                if (confirmChange) JerreaderConfirmPopover(
                                    title = "换题成功后放弃当前输入？",
                                    message = "将发送本句和译文，可能产生费用。换题失败会保留你的答案。",
                                    action = "确认换题",
                                    onConfirm = { replaceQuestion() },
                                    onDismissRequest = { confirmChange = false }
                                )
                            }
                            Text("只发送原句与译文，可能计费。", style = MaterialTheme.typography.bodySmall, color = secondary)
                        }
                    } else {
                        if (pieces.isNotEmpty()) Text(line.source)
                        right?.let { Text(if (it) (if (hint == 0) "与原句一致" else "提示后还原") else "与原句不同") }
                        Text(line.result.translatedText, style = MaterialTheme.typography.titleMedium)
                        if (!graded) {
                            Text(if (review) "复习评级" else "本次自评，不调整复习间隔", style = MaterialTheme.typography.labelMedium)
                            fun rate(value: ReviewGrade) {
                                save("保存失败，请重试。") {
                                    if ((canSave || review) && !line.grade(graph.database, value, review, hint > 0, right, attempt, forecast)) {
                                        graded = true
                                        note = "本句已评过或已移出复习，已跳过。"
                                        return@save
                                    }
                                    outcomes.add(right?.let { if (!it) "与原句不同" else if (hint > 0) "提示后还原" else "与原句一致" }
                                        ?: "只看答案后自评")
                                    graded = true
                                    note = if (review) "已安排下次复习。" else if (canSave) "已记录本次练习。" else "本次练习不留记录。"
                                }
                            }
                            if (review) {
                                forecast?.let { ReviewGradeButtons(busy, it) { choice -> rate(choice.rating()) } }
                            } else {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    com.jerreader.shared.learning.ReviewGrade.entries.forEach { grade ->
                                        PracticeButton(grade.title, { rate(grade.rating()) }, Modifier.weight(1f), enabled = !busy)
                                    }
                                }
                            }
                        }
                        LearningActions {
                            if (!review && line.result.providerIdentifier != "demo") {
                                PracticeButton(if (favorite == true) "取消收藏" else "收藏译文", { save("未能收藏，请重试。") {
                                    if (favorite == true) {
                                        graph.learningRecords.deleteTranslationFavorite(line.source, line.result, line.bookId, line.page)
                                        favorite = false
                                        note = "已取消收藏。"
                                    } else {
                                        graph.learningRecords.saveTranslationFavorite(line.source, line.result, line.bookId, line.title, line.locator, line.kind, line.page, line.region)
                                        favorite = true
                                        note = "已收藏，可在今天复习。"
                                    }
                                } }, enabled = favorite != null && !busy, modifier = Modifier.testTag("practice-favorite"))
                            }
                            if (line.bookId != null && (line.locator != null || line.page != null)) PracticeButton("回到原文", { save {
                                if (!openLearningSource(context, graph, line.bookId, line.locator, line.region, line.page)) note = "原书已移除。"
                            } })
                            else if (alternatives.isNotEmpty()) Box {
                                PracticeButton("选择出处", { choose = true })
                                JerreaderMenu(choose, { choose = false }) {
                                    alternatives.forEachIndexed { i, place ->
                                        JerreaderMenuItem((i+1).toString() + " · " + (place.title ?: "未命名") +
                                            (place.page?.let { " · 第 " + (it + 1) + " 页" } ?: ""), {
                                            choose = false
                                            save {
                                                if (!openLearningSource(context, graph, requireNotNull(place.bookId), place.locator, place.region, place.page))
                                                    note = "原书已移除。"
                                            }
                                        })
                                    }
                                }
                            } else Text("没有原书位置，可继续练习。", style = MaterialTheme.typography.bodySmall)
                        }
                        if (graded && index < lines.lastIndex) PracticeButton("下一题", { index++ }, Modifier.fillMaxWidth(), primary = true)
                        else if (graded) PracticeButton("看结果", { showingResult = true }, Modifier.fillMaxWidth(), primary = true)
                    }
                    if (note.isNotEmpty()) Text(note, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
    // After the sheet above so it opens on top of it.
    if (showingResult) JerreaderSheetDialog(title = "本次结果", onDismiss = { showingResult = false }, allowMedium = false, actionLabel = "返回",
        scene = true) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp)) {
            val categories = listOf("与原句一致", "提示后还原", "与原句不同", "只看答案后自评")
            SettingsGroup("") {
                categories.forEach { category ->
                    SettingsValueRow(category, outcomes.count { it == category }.toString(), compact = false,
                        showDivider = category != categories.last())
                }
            }
        }
    }
}

/** The practice sheet's buttons: the themed main button for [primary], the themed secondary one otherwise. */
@Composable
private fun PracticeButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
                           primary: Boolean = false) {
    LearningButton(onClick = onClick, modifier = modifier, enabled = enabled,
        kind = if (primary) LearningButtonKind.FILLED else LearningButtonKind.TINTED) { Text(label) }
}

@Composable
private fun PracticeManuscript(source: String, prompt: String, modifier: Modifier) {
    val p = jerreaderPalette.store
    val reduced = LocalJerreaderReduceMotion.current
    val sample = remember(source) {
        val term = ReaderPracticeRules.missingWord(source)
        if (term.length >= 2 && term != source) source.replace(term, "＿".repeat(term.codePointCount(0, term.length))) else source
    }
    val letters = remember(sample) { sample.codePoints().limit(20).toArray().map { String(Character.toChars(it)) } }
    var visible by remember { mutableIntStateOf(0) }
    LaunchedEffect(sample, reduced) {
        visible = if (reduced) letters.size else 0
        if (!reduced) for (index in letters.indices) { visible = index + 1; kotlinx.coroutines.delay(46) }
    }
    val rule = when (p.theme) {
        com.jerreader.shared.ui.StoreTheme.GLASS -> p.danger
        com.jerreader.shared.ui.StoreTheme.LIBRARY -> p.gold
        com.jerreader.shared.ui.StoreTheme.WISTERIA -> p.accent
        else -> p.paperSecondary
    }.copy(alpha = .48f)
    Column(modifier.shadow(3.dp, RoundedCornerShape(bottomStart = 12.dp, bottomEnd = 12.dp))
        .background(p.homePaper).heightIn(min = 143.dp).padding(horizontal = 12.dp, vertical = 14.dp)
        .clearAndSetSemantics { contentDescription = prompt + " " + sample }, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(prompt, color = p.paperText, fontSize = 16.sp, fontWeight = FontWeight.Medium,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        Box(Modifier.fillMaxWidth().height(1.dp).background(rule))
        repeat(2) { row ->
            Row(Modifier.fillMaxWidth()) {
                repeat(10) { col ->
                    val i = row * 10 + col
                    val ch = letters.getOrNull(i).orEmpty()
                    Box(Modifier.weight(1f).heightIn(min = 30.dp)
                        .then(if (ch == "＿") Modifier.background(p.highlight) else Modifier)
                        .border(.5.dp, rule), contentAlignment = Alignment.Center) {
                        Text(if (i < visible && ch != "＿") ch else "", color = p.paperText, maxLines = 1,
                            fontSize = 20.sp, fontFamily = FontFamily.Serif)
                    }
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(rule))
    }
}
