package com.jerreader.android.ui

import com.jerreader.shared.ui.JerreaderMenu
import com.jerreader.shared.ui.JerreaderMenuDivider
import com.jerreader.shared.ui.JerreaderMenuItem
import com.jerreader.shared.ui.JerreaderMenuLead
import com.jerreader.shared.ui.readerAnswerDisplay
import com.jerreader.android.data.toDomain
import android.content.Context
import android.content.Intent
import com.jerreader.android.data.PersonalCardNote
import com.jerreader.shared.ui.JerreaderConfirmPopover
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import com.jerreader.shared.ui.StoreShelf
import com.jerreader.shared.ui.StorePanelKind
import com.jerreader.shared.ui.storePanel
import com.jerreader.shared.ui.SettingsPage
import com.jerreader.shared.ui.SettingsGroup
import com.jerreader.shared.ui.SettingsInsetRow
import com.jerreader.shared.ui.SettingsActionRow
import com.jerreader.shared.ui.LocalJerreaderReduceMotion
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import com.jerreader.android.learning.DemoLearningSeed
import com.jerreader.android.learning.QuizQuestionView
import com.jerreader.android.learning.QuizRepository
import com.jerreader.android.data.LearningAnswer
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.BlendMode
import com.jerreader.shared.ui.CabinetSpine
import com.jerreader.shared.ui.SpineArt
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.selection.SelectionContainer
import com.jerreader.shared.ui.SettingsValueRow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jerreader.android.AppGraph
import com.jerreader.android.learning.EncounterSummary
import com.jerreader.shared.learning.VocabularyStatus
import com.jerreader.shared.ui.JerreaderLearningChip
import com.jerreader.shared.ui.JerreaderEmptyState
import com.jerreader.shared.ui.JerreaderIconTile
import com.jerreader.shared.ui.JerreaderGlyph
import com.jerreader.shared.ui.JerreaderIcon
import com.jerreader.shared.ui.JerreaderKindDot
import com.jerreader.shared.ui.JerreaderLearningDayHeading
import com.jerreader.shared.ui.JerreaderLearningType
import com.jerreader.shared.ui.JerreaderSegmentedPicker
import com.jerreader.shared.ui.LocalJerreaderColors
import com.jerreader.shared.ui.jerreaderPressScale
import com.jerreader.shared.ui.JerreaderRadius
import com.jerreader.shared.ui.JerreaderRecordCard
import com.jerreader.shared.ui.JerreaderSearchField
import com.jerreader.shared.ui.JerreaderToolbarIconButton
import com.jerreader.shared.ui.jerreaderPalette
import com.jerreader.shared.ui.jerreaderSerifFamily
import com.jerreader.shared.ui.jerreaderTabularDigits
import com.jerreader.shared.ui.plainSecondary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private enum class NotebookSegment(val title: String, val tag: String) {
    WORDS("词语", "notebook-segment-words"),
    SENTENCES("句子与台词", "notebook-segment-sentences"),
    GRAMMAR("语法", "notebook-segment-grammar"),
    NOTES("笔记", "notebook-segment-notes")
}

/**
 * 学习 › 词句本 (SPEC 7.2), the Android twin of iOS `VocabularyView`: 词语｜句子与台词｜语法, a shelf strip of
 * books, a status bar and one filter menu (全部／已忽略／最近查过／拟声词, 最近查过 being the old 历史).
 *
 * [initialStatus] opens 词语 filtered to that status (the status counts of 今天 jump here); [bookIdRequest]
 * selects a book on the shelf. Both are applied on entry and again whenever they change. [onOpenWord] gets a
 * word's lookupKey; [onStartReview] is 练这本 (the caller opens the review group of that book).
 */
@Composable
fun LearningNotebookScreen(
    graph: AppGraph,
    initialStatus: VocabularyStatus? = null,
    onOpenWord: (String) -> Unit,
    onStartReview: (bookId: String?, bookTitle: String?) -> Unit,
    bookIdRequest: String? = null
) {
    var segment by rememberSaveable { mutableStateOf(NotebookSegment.WORDS) }
    var bookId by rememberSaveable { mutableStateOf(bookIdRequest) }
    var status by rememberSaveable { mutableStateOf(initialStatus?.takeIf { it != VocabularyStatus.IGNORED }) }
    var menu by rememberSaveable {
        mutableStateOf(if (initialStatus == VocabularyStatus.IGNORED) NotebookWordMenuFilter.IGNORED else NotebookWordMenuFilter.NONE)
    }
    var sentenceSource by rememberSaveable { mutableStateOf(NotebookSentenceSource.ALL) }
    var wordLevel by rememberSaveable { mutableStateOf<String?>(null) }
    var wordSource by rememberSaveable { mutableStateOf(NotebookWordSource.ALL) }
    var search by rememberSaveable { mutableStateOf("") }
    // A later request replaces the selection; the first one is the initial value above (and survives rotation).
    var lastStatusRequest by remember { mutableStateOf(initialStatus) }
    LaunchedEffect(initialStatus) {
        if (initialStatus != lastStatusRequest) {
            lastStatusRequest = initialStatus
            if (initialStatus != null) {
                segment = NotebookSegment.WORDS
                if (initialStatus == VocabularyStatus.IGNORED) {
                    menu = NotebookWordMenuFilter.IGNORED
                    status = null
                } else {
                    menu = NotebookWordMenuFilter.NONE
                    status = initialStatus
                }
            }
        }
    }
    var lastBookRequest by remember { mutableStateOf(bookIdRequest) }
    LaunchedEffect(bookIdRequest) {
        if (bookIdRequest != lastBookRequest) {
            lastBookRequest = bookIdRequest
            if (bookIdRequest != null) bookId = bookIdRequest
        }
    }

    // Every source starts as null: the notebook is built only once all four have really emitted, so a first,
    // empty value can neither build an empty shelf nor make the selected book look gone.
    val loadedWords by remember(graph) { graph.learningRecords.observeWords() }.collectAsStateWithLifecycle(null)
    val loadedEncounters by remember(graph) { graph.learningRecords.observeEncounters() }.collectAsStateWithLifecycle(null)
    val loadedFavorites by remember(graph) { graph.learningRecords.observeTranslationFavorites() }.collectAsStateWithLifecycle(null)
    val loadedBooks by remember(graph) { graph.database.bookDao().observeAll() }.collectAsStateWithLifecycle(null)
    val words = loadedWords.orEmpty()
    val encounters = loadedEncounters.orEmpty()
    val favorites = loadedFavorites.orEmpty()
    val books = loadedBooks.orEmpty()
    val ready = loadedWords != null && loadedEncounters != null && loadedFavorites != null && loadedBooks != null
    val now = rememberNotebookNow()
    val shelfIds = remember(books) { books.map { it.id }.toSet() }
    // 级别 and 来源 (2.10.0): the list's level of each word (cached by key) and the words 整理 put in.
    val learningItems by remember(graph) { graph.database.learningAiDao().observeAllItems() }.collectAsStateWithLifecycle(emptyList())
    val levelCache = remember(graph) { HashMap<String, String?>() }
    val levelInfo by produceState<Pair<Map<String, String>, Set<String>>>(emptyMap<String, String>() to emptySet(), loadedWords, learningItems) {
        val aiKeys = learningItems.filter { it.kind == "word" && it.status == "accepted" }.mapNotNull { it.lookupKey }.toSet()
        val byItem = learningItems.filter { it.lookupKey != null && it.level != null }.associate { it.lookupKey!! to it.level!! }
        value = withContext(Dispatchers.Default) {
            val levels = HashMap<String, String>()
            for (word in loadedWords.orEmpty()) {
                if (!word.isFavorite && !word.isInHistory) continue
                val label = levelCache.getOrPut(word.lookupKey) {
                    byItem[word.lookupKey] ?: runCatching {
                        graph.learningLexicon.wordInfo(
                            word.language, com.jerreader.android.learning.LearningItemKeys.canonical(word.language, word.lemma ?: word.surfaceForm)
                        ).level
                    }.getOrNull()
                }
                if (label != null) levels[word.lookupKey] = label
            }
            levels to aiKeys
        }
    }
    val homographKeys = remember(learningItems) { learningItems.filter { it.isHomograph }.mapNotNull { it.lookupKey }.toSet() }
    val loaded by produceState<NotebookData?>(null, loadedWords, loadedEncounters, loadedFavorites, loadedBooks, now, levelInfo, homographKeys) {
        if (!ready) return@produceState
        val titles = books.associate { it.id to it.title }
        value = withContext(Dispatchers.Default) {
            buildNotebookData(words, encounters, favorites, titles, now, levelInfo.first, levelInfo.second, homographKeys)
        }
    }
    val data = loaded ?: NotebookData()
    // A selected book that left the shelf, and has nothing in the notebook, is dropped.
    LaunchedEffect(loaded, loadedBooks) {
        val id = bookId
        if (id != null && loaded != null && loadedBooks != null && data.shelf.none { it.bookId == id } && id !in shelfIds) bookId = null
    }
    val canPracticeBook by produceState(false, bookId, loaded, books) {
        val id = bookId
        value = id != null && graph.learningRecords.reviewSession(id, books.map { it.id }).isNotEmpty()
    }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val palette = jerreaderPalette
    var notice by remember { mutableStateOf<Pair<String, String>?>(null) }

    val openSource: (String, String?, String?, Int?) -> Unit = { id, locator, region, page ->
        scope.launch {
            if (!openLearningSource(context, graph, id, locator, region, page)) notice = "无法打开" to "这本书已不在书架上。"
        }
    }
    val onExport: (NotebookExportFormat) -> Unit = { format ->
        val contexts = encounters.groupBy { it.lookupKey }.mapValues { (_, list) -> EncounterSummary.of(list).best?.sentence }
        val text = NotebookExport.text(words.filterNot { it.lookupKey.startsWith("demo|") },
            contexts, favorites.filterNot { it.favoriteKey.startsWith("demo|") }, format)
        scope.launch {
            try { shareNotebookExport(context, text, format) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { notice = "无法导出" to "文件没有保存成功，请重新选择位置。" }
        }
    }
    val canExport = data.words.any { it.isFavorite && !it.lookupKey.startsWith("demo|") } ||
        data.sentences.any { !it.favoriteKey.startsWith("demo|") }
    val titleOf = remember(books) { books.associate { it.id to it.title } }
    val bookOf = remember(books) { books.associate { it.id to it.toDomain() } }

    LearningCollectionTypography {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                JerreaderSegmentedPicker(
                    options = NotebookSegment.entries.map { it to it.title },
                    selected = segment,
                    onSelect = {
                        if (it != segment) {
                            segment = it
                            search = ""
                        }
                    },
                    modifier = Modifier.widthIn(max = 720.dp).padding(start = 20.dp, top = 8.dp, end = 20.dp, bottom = 4.dp)
                )
            }
            if (segment == NotebookSegment.NOTES) {
                QuizNotebook(graph, search, { search = it })
            } else if (segment == NotebookSegment.GRAMMAR) {
                GrammarNotebookScreen(graph)
            } else if (loaded == null) {
                Box(Modifier.fillMaxSize())
            } else {
                val shelfSection: LazyListScope.() -> Unit = {
                    notebookShelfItems(
                        graph = graph,
                        shelf = data.shelf,
                        bookOf = bookOf,
                        selectedBookId = bookId,
                        onSelectBook = { bookId = it },
                        counts = if (segment == NotebookSegment.WORDS && (menu == NotebookWordMenuFilter.NONE ||
                            menu == NotebookWordMenuFilter.SOUND_EFFECT)) NotebookWordFilter.statusCounts(data.words, bookId) else null,
                        selectedStatus = status, onStatus = { status = it },
                        canPractice = canPracticeBook,
                        onPractice = { entry -> onStartReview(entry.bookId, entry.title) },
                        onContinue = { entry -> openSource(entry.bookId, null, null, null) }
                    )
                }
                if (segment == NotebookSegment.WORDS) {
                    NotebookWordsList(
                        graph = graph,
                        data = data,
                        query = NotebookWordQuery(bookId, status, menu, search, wordLevel, wordSource),
                        level = wordLevel,
                        onLevel = { wordLevel = it },
                        wordSource = wordSource,
                        onWordSource = { wordSource = it },
                        search = search,
                        onSearch = { search = it },
                        menu = menu,
                        onMenu = { menu = it },
                        status = status,
                        shelfSection = shelfSection,
                        canExport = canExport,
                        onExport = onExport,
                        onOpenWord = onOpenWord,
                        onClearHistory = {
                            graph.applicationScope.launch {
                                try { graph.learningRecords.clearHistory() }
                                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                                catch (_: Exception) { notice = "无法清空历史" to "请稍后重试。" }
                            }
                        },
                        onContinueSelected = { id -> openSource(id, null, null, null) },
                        selectedBookId = bookId,
                        nowMillis = now
                    )
                } else {
                    NotebookSentencesList(
                        graph = graph,
                        data = data,
                        bookId = bookId,
                        source = sentenceSource,
                        onSource = { sentenceSource = it },
                        search = search,
                        onSearch = { search = it },
                        shelfSection = shelfSection,
                        shelfIds = shelfIds,
                        canExport = canExport,
                        onExport = onExport,
                        onOpenSource = openSource,
                        bookTitleOf = titleOf
                    )
                }
            }
        }
        notice?.let { (title, message) -> NotebookFailureAlert(title, message) { notice = null } }
    }
}

// region 词语

@Composable
private fun NotebookFailureAlert(title: String, message: String, onDismiss: () -> Unit) {
    com.jerreader.shared.ui.JerreaderAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = { TextButton(onClick = onDismiss) { Text("好") } }
    )
}

@Composable
private fun NotebookWordsList(
    graph: AppGraph,
    data: NotebookData,
    query: NotebookWordQuery,
    search: String,
    onSearch: (String) -> Unit,
    menu: NotebookWordMenuFilter,
    onMenu: (NotebookWordMenuFilter) -> Unit,
    status: VocabularyStatus?,
    shelfSection: LazyListScope.() -> Unit,
    canExport: Boolean,
    onExport: (NotebookExportFormat) -> Unit,
    onOpenWord: (String) -> Unit,
    onClearHistory: () -> Unit,
    onContinueSelected: (String) -> Unit,
    selectedBookId: String?,
    nowMillis: Long,
    level: String?,
    onLevel: (String?) -> Unit,
    wordSource: NotebookWordSource,
    onWordSource: (NotebookWordSource) -> Unit
) {
    val palette = jerreaderPalette
    val haptics = LocalHapticFeedback.current
    var confirmingClear by remember { mutableStateOf(false) }
    var askKnowAll by remember { mutableStateOf(false) }
    val rows = remember(data, query) { NotebookWordFilter.apply(data.words, query) }
    val days = remember(rows, menu, nowMillis) {
        if (menu == NotebookWordMenuFilter.RECENT) notebookHistoryDays(rows, nowMillis) else emptyList()
    }
    // iOS `Color.secondary.opacity(0.4)`.
    val quiet = palette.secondaryText.copy(alpha = palette.secondaryText.alpha * 0.4f)
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val list = rememberLazyListState()
        LazyColumn(
            state = list,
            modifier = Modifier.widthIn(max = 960.dp).fillMaxSize().imePadding().measureLearningList(list).testTag("notebook-words"),
            contentPadding = PaddingValues(top = 8.dp, bottom = com.jerreader.shared.ui.LocalDockClearance.current)
        ) {
            shelfSection()
            item(key = "controls", contentType = "controls") {
                var filterOpen by remember { mutableStateOf(false) }
                // With no cabinet above it, the search strip is the top of the paper.
                NotebookControlsRow(listOf(selectedBookId, status, menu, level, wordSource),
                    first = data.shelf.isEmpty() && menu != NotebookWordMenuFilter.NONE && menu != NotebookWordMenuFilter.SOUND_EFFECT) {
                    JerreaderSearchField(
                        value = search,
                        onValueChange = onSearch,
                        placeholder = "搜索词语、原文或译文",
                        modifier = Modifier.weight(1f).testTag("notebook-search")
                    )
                    Box {
                        NotebookFilterButton(
                            label = "筛选：${menu.title}",
                            onClick = { filterOpen = true },
                            modifier = Modifier.testTag("notebook-filter-menu"),
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                        if (confirmingClear) JerreaderConfirmPopover(
                            title = "清空查词历史？",
                            message = "未收藏的记录会被删除；已收藏词条仍会保留在词句本中。",
                            action = "清空历史",
                            destructive = true,
                            onConfirm = onClearHistory,
                            onDismissRequest = { confirmingClear = false }
                        )
                        if (askKnowAll) JerreaderConfirmPopover(
                            title = "这些词都已经认识？",
                            message = "当前筛选出的 ${rows.size} 个词会标为“已掌握”，不再进入复习。可以在词条里恢复。",
                            action = "标为已掌握",
                            actionModifier = Modifier.testTag("notebook-know-all-confirm"),
                            onDismissRequest = { askKnowAll = false },
                            onConfirm = {
                                val keys = rows.map { it.lookupKey }
                                graph.applicationScope.launch {
                                    keys.forEach { graph.learningRecords.setMark(it, com.jerreader.shared.learning.MARK_KNOWN) }
                                }
                            }
                        )
                        JerreaderMenu(expanded = filterOpen, onDismissRequest = { filterOpen = false }) {
                            NotebookWordMenuFilter.entries.forEach { filter ->
                                JerreaderMenuItem(filter.title, onClick = {
                                    filterOpen = false
                                    onMenu(filter)
                                }, lead = JerreaderMenuLead.ICON, checked = menu == filter)
                            }
                            JerreaderMenuDivider()
                            // iOS keeps the check's room in a group only while something in it is checked.
                            val group = if (level != null || wordSource != NotebookWordSource.ALL) JerreaderMenuLead.ICON
                                else JerreaderMenuLead.NONE
                            JerreaderMenuItem("级别：${level ?: "全部"}（点一下换）", onClick = {
                                filterOpen = false
                                onLevel(NOTEBOOK_LEVEL_CYCLE[(NOTEBOOK_LEVEL_CYCLE.indexOf(level) + 1) % NOTEBOOK_LEVEL_CYCLE.size])
                            }, lead = group, checked = level != null)
                            JerreaderMenuItem("来源：${wordSource.title}（点一下换）", onClick = {
                                filterOpen = false
                                onWordSource(NotebookWordSource.entries[(wordSource.ordinal + 1) % NotebookWordSource.entries.size])
                            }, lead = group, checked = wordSource != NotebookWordSource.ALL)
                            if (menu != NotebookWordMenuFilter.RECENT && rows.isNotEmpty()) {
                                JerreaderMenuItem("这些我都认识（${rows.size}）", onClick = {
                                    filterOpen = false
                                    askKnowAll = true
                                }, lead = group)
                            }
                            if (menu == NotebookWordMenuFilter.RECENT) {
                                JerreaderMenuItem("清空历史", onClick = {
                                    filterOpen = false
                                    confirmingClear = true
                                    haptics.performHapticFeedback(HapticFeedbackType.Reject)
                                }, lead = group, destructive = true)
                            }
                        }
                    }
                    NotebookExportButton(enabled = canExport, onExport = onExport)
                }
            }
            if (rows.isEmpty()) {
                item(key = "empty", contentType = "empty") {
                    Box(Modifier.notebookPaper(last = true)) {
                        NotebookWordsEmpty(
                            bookSelected = selectedBookId != null && search.isEmpty() && menu == NotebookWordMenuFilter.NONE && status == null,
                            search = search,
                            menu = menu,
                            status = status,
                            onContinue = { selectedBookId?.let(onContinueSelected) }
                        )
                    }
                }
            } else if (menu == NotebookWordMenuFilter.RECENT) {
                days.forEach { day ->
                    item(key = "day:${day.date}", contentType = "day") { Box(Modifier.notebookPaper()) { JerreaderLearningDayHeading(day.title) } }
                    items(day.items, key = { "word:${it.lookupKey}" }, contentType = { "word" }) { word ->
                        NotebookWordCard(
                            graph = graph,
                            item = word,
                            showsStatus = word.isFavorite,
                            dotTint = if (word.isFavorite) palette.accent else quiet,
                            recent = true, last = word.lookupKey == days.last().items.last().lookupKey,
                            onOpen = { onOpenWord(word.lookupKey) }
                        )
                    }
                }
            } else {
                items(rows, key = { "word:${it.lookupKey}" }, contentType = { "word" }) { word ->
                    NotebookWordCard(
                        graph = graph,
                        item = word,
                        showsStatus = word.isFavorite,
                        dotTint = null,
                        recent = false, last = word.lookupKey == rows.last().lookupKey,
                        onOpen = { onOpenWord(word.lookupKey) }
                    )
                }
            }
        }
    }
}

@Composable
private fun NotebookWordsEmpty(
    bookSelected: Boolean,
    search: String,
    menu: NotebookWordMenuFilter,
    status: VocabularyStatus?,
    onContinue: () -> Unit
) {
    if (bookSelected) {
        Column(
            Modifier.fillMaxWidth().padding(vertical = 40.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("这本还没有收下的词句", style = JerreaderLearningType.headline, modifier = Modifier.testTag("notebook-empty-book"))
            NotebookOutlineButton("继续读", onContinue, Modifier.testTag("notebook-empty-continue"))
        }
    } else {
        val searching = search.isNotEmpty()
        val title = if (searching) "没有匹配内容" else when (menu) {
            NotebookWordMenuFilter.RECENT -> "还没有查词记录"
            NotebookWordMenuFilter.IGNORED -> "没有忽略的词"
            NotebookWordMenuFilter.SOUND_EFFECT -> "没有拟声词"
            NotebookWordMenuFilter.NONE -> if (status == null) "词语还是空的" else "这一类还没有词"
        }
        val message = if (searching) "请尝试搜索其他词语、读音、释义、原句或书名。" else when (menu) {
            NotebookWordMenuFilter.RECENT -> "在“翻译”的词语模式或阅读中查词后，结果会自动保存在这里。"
            NotebookWordMenuFilter.IGNORED -> "在词条详情里选择“忽略这个词”，它就不再进入复习。"
            NotebookWordMenuFilter.SOUND_EFFECT -> "在漫画里点拟声词，查到的词会出现在这里。"
            NotebookWordMenuFilter.NONE -> "在书或漫画的卡片里点“加入生词本”，词就会出现在这里。"
        }
        JerreaderEmptyState(
            title = title,
            message = message,
            icon = if (searching) JerreaderIcon.SEARCH else JerreaderIcon.BOOKMARK_OUTLINE,
            modifier = Modifier.padding(vertical = 40.dp)
        )
    }
}

/** 新词｜学习中｜熟悉｜已掌握 with their counts; a tap selects, a second tap clears. */
@Composable
private fun NotebookStatusBar(
    counts: Map<VocabularyStatus, Int>,
    selected: VocabularyStatus?,
    onSelect: (VocabularyStatus?) -> Unit
) {
    val palette = jerreaderPalette
    val p = palette.store
    val shape = RoundedCornerShape(p.radii.drawer.dp)
    val brass = p.theme == com.jerreader.shared.ui.StoreTheme.LIBRARY
    val handle = if (brass) p.gold else p.paperSecondary
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        learningStatusBarOrder.chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                pair.forEach { item ->
                    val isSelected = selected == item
                    val number = counts[item] ?: 0
                    val tint = item.tint()
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 61.dp)
                            .shadow(if (isSelected) 5.dp else 2.dp, shape)
                            .background(p.homePaper)
                            .background(Brush.verticalGradient(listOf(
                                if (isSelected) tint.copy(alpha = .18f) else Color.White.copy(alpha = .10f),
                                (if (brass) p.gold else p.accent).copy(alpha = if (brass) .23f else .08f))))
                            .border(if (isSelected) 1.5.dp else .8.dp, if (isSelected) p.text else handle.copy(alpha = .45f), shape)
                            .clickable(role = Role.Button) { onSelect(if (isSelected) null else item) }
                            .semantics { contentDescription = "${item.title} $number"; this.selected = isSelected }
                            .testTag("notebook-status-${item.storageId}"),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text(
                            text = "$number",
                            style = JerreaderLearningType.title3.copy(fontWeight = FontWeight.Bold).jerreaderTabularDigits(),
                            color = tint
                        )
                        Text(
                            text = item.title,
                            style = JerreaderLearningType.caption,
                            color = jerreaderPalette.store.text
                        )
                        Box(Modifier.padding(top = 3.dp, bottom = 4.dp).size(24.dp, 6.dp)
                            .shadow(2.dp, RoundedCornerShape(bottomStart = 3.dp, bottomEnd = 3.dp))
                            .background(Brush.verticalGradient(listOf(
                                if (brass) Color(0xfff5d78c) else p.homePaper, if (brass) Color(0xffb8832c) else handle))))
                    }
                }
            }
        }
    }
}

/**
 * A word of 词语: the word, its status chip (only for a word in the notebook), reading, meaning,
 * 在 X 本书里见过 Y 次, and the crop thumbnail when an encounter has one. A swipe or a long press for its actions.
 */
@Composable
private fun NotebookWordCard(
    graph: AppGraph,
    item: NotebookWordItem,
    showsStatus: Boolean,
    dotTint: Color?,
    recent: Boolean,
    last: Boolean,
    onOpen: () -> Unit
) {
    var menuOpen by remember(item.lookupKey) { mutableStateOf(false) }
    val secondary = MaterialTheme.colorScheme.plainSecondary
    val large = com.jerreader.shared.ui.largeInterfaceLayout
    // The swipe buttons and the long-press menu hold the same entries (iOS has both).
    // A card whose change failed is still on the list, so it says so itself (iOS's alerts).
    var failure by remember(item.lookupKey) { mutableStateOf<String?>(null) }
    failure?.let { title -> NotebookFailureAlert(title, "请稍后重试。") { failure = null } }
    val toggle: () -> Unit = {
        graph.applicationScope.launch {
            try { graph.learningRecords.setWordFavorite(item.lookupKey, !item.isFavorite) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { failure = "无法更新收藏" }
        }
    }
    val delete: () -> Unit = {
        graph.applicationScope.launch {
            try {
                if (recent) graph.learningRecords.removeFromHistory(item.lookupKey)
                else graph.learningRecords.setWordFavorite(item.lookupKey, false)
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { failure = if (recent) "无法删除记录" else "无法取消收藏" }
        }
    }
    val toggleTitle = if (item.isFavorite) "取消收藏" else "收藏"
    val deleteTitle = if (recent) "删除历史" else "取消收藏"
    Box(Modifier.notebookPaper(last).testTag("notebook-word-"+item.lookupKey)) {
        SwipeActionRow(
            leading = if (recent) SwipeAction(toggleTitle, if (item.isFavorite) JerreaderIcon.STAR_SLASH else JerreaderIcon.STAR_OUTLINE,
                jerreaderPalette.accent, toggle) else null,
            trailing = SwipeAction(deleteTitle, if (recent) JerreaderIcon.TRASH else JerreaderIcon.STAR_SLASH,
                if (recent) jerreaderPalette.vermilion else jerreaderPalette.accent, delete)
            ) {
            Row(Modifier.fillMaxWidth().combinedClickable(onClick = onOpen, onLongClick = { menuOpen = true })
                .heightIn(min = 68.dp).padding(horizontal = 10.dp, vertical = 7.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    val marked: @Composable () -> Unit = {
                        if (item.lookupKey.startsWith("demo|")) JerreaderLearningChip("演示", tint = jerreaderPalette.secondaryText)
                        if (showsStatus) LearningStatusChip(item.status)
                        item.levelLabel?.let {
                            JerreaderLearningChip(it, Modifier.testTag("notebook-level-"+item.lookupKey), tint = jerreaderPalette.secondaryText)
                        }
                        if (item.isHomograph) JerreaderLearningChip(com.jerreader.shared.ai.WordCardRules.HOMOGRAPH_LABEL,
                            Modifier.testTag("notebook-homograph-tag"), tint = jerreaderPalette.vermilion)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (dotTint != null) JerreaderKindDot(dotTint)
                        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(item.surface, Modifier.weight(1.5f, fill = false), maxLines = if (large) 3 else 1,
                                overflow = TextOverflow.Ellipsis, style = JerreaderLearningType.title3.copy(
                                    fontFamily = jerreaderSerifFamily(item.surface), fontWeight = FontWeight.Bold))
                            item.reading?.takeIf(String::isNotBlank)?.let {
                                Text(it, Modifier.weight(1f, fill = false), style = JerreaderLearningType.caption,
                                    color = secondary, maxLines = if (large) 2 else 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        if (!large) marked()
                    }
                    if (large) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) { marked() }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(item.definition, Modifier.weight(1f), style = JerreaderLearningType.subheadline,
                            maxLines = if (large) 3 else 1, overflow = TextOverflow.Ellipsis)
                        learningSeenLine(item.bookCount, item.seenTotal)?.let { full ->
                            Text("见过 " + item.seenTotal + " 次", style = JerreaderLearningType.caption, color = secondary,
                                modifier = Modifier.semantics { contentDescription = full }.testTag("notebook-seen-line"))
                        }
                    }
                }
                item.cropFileName?.let { crop -> LearningCropImage(graph, crop, thumbnail = true) }
            }
        }
        JerreaderMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            if (recent) JerreaderMenuItem(toggleTitle, onClick = {
                menuOpen = false
                toggle()
            }, lead = JerreaderMenuLead.ICON, icon = if (item.isFavorite) JerreaderIcon.STAR_SLASH else JerreaderIcon.STAR_OUTLINE)
            JerreaderMenuItem(deleteTitle, onClick = {
                menuOpen = false
                delete()
            }, lead = JerreaderMenuLead.ICON, icon = if (recent) JerreaderIcon.TRASH else JerreaderIcon.STAR_SLASH, destructive = true)
        }
    }
}

// endregion

// region 句子与台词

@Composable
private fun NotebookSentencesList(
    graph: AppGraph,
    data: NotebookData,
    bookId: String?,
    source: NotebookSentenceSource,
    onSource: (NotebookSentenceSource) -> Unit,
    search: String,
    onSearch: (String) -> Unit,
    shelfSection: LazyListScope.() -> Unit,
    shelfIds: Set<String>,
    canExport: Boolean,
    onExport: (NotebookExportFormat) -> Unit,
    onOpenSource: (bookId: String, locatorJson: String?, regionJson: String?, page: Int?) -> Unit,
    bookTitleOf: Map<String, String>
) {
    val palette = jerreaderPalette
    val rows = remember(data, bookId, source, search) { NotebookSentenceFilter.apply(data.sentences, bookId, source, search) }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val list = rememberLazyListState()
        LazyColumn(
            state = list,
            modifier = Modifier.widthIn(max = 960.dp).fillMaxSize().imePadding().measureLearningList(list).testTag("notebook-sentences"),
            contentPadding = PaddingValues(top = 8.dp, bottom = com.jerreader.shared.ui.LocalDockClearance.current)
        ) {
            shelfSection()
            item(key = "controls", contentType = "controls") {
                var sourceOpen by remember { mutableStateOf(false) }
                // Cards follow as sheets of their own, so a bare strip also closes its bottom before them.
                NotebookControlsRow(listOf(bookId, source), first = data.shelf.isEmpty(),
                    last = data.shelf.isEmpty() && rows.isNotEmpty()) {
                    JerreaderSearchField(
                        value = search,
                        onValueChange = onSearch,
                        placeholder = "搜索原文、译文或书名",
                        modifier = Modifier.weight(1f).testTag("notebook-search")
                    )
                    Box {
                        NotebookFilterButton(
                            label = "来源：${source.title}",
                            onClick = { sourceOpen = true },
                            modifier = Modifier.testTag("notebook-source-menu"),
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                        JerreaderMenu(expanded = sourceOpen, onDismissRequest = { sourceOpen = false }) {
                            NotebookSentenceSource.entries.forEach { choice ->
                                JerreaderMenuItem(choice.title, onClick = {
                                    sourceOpen = false
                                    onSource(choice)
                                }, lead = JerreaderMenuLead.ICON, checked = source == choice)
                            }
                        }
                    }
                    NotebookExportButton(enabled = canExport, onExport = onExport)
                }
            }
            if (rows.isEmpty()) {
                item(key = "empty", contentType = "empty") {
                    Box(Modifier.notebookPaper(last = true)) {
                        if (bookId != null && search.isEmpty() && source == NotebookSentenceSource.ALL) {
                            Text(
                                "这本还没有收下的词句",
                                Modifier.fillMaxWidth().padding(vertical = 40.dp).testTag("notebook-empty-book"),
                                style = JerreaderLearningType.headline,
                                textAlign = TextAlign.Center
                            )
                        } else {
                            val searching = search.isNotEmpty()
                            JerreaderEmptyState(
                                title = if (searching) "没有匹配内容" else "还没有收藏的句子",
                                message = if (searching) "请尝试搜索其他原文、译文或书名。"
                                else "阅读中在译文卡片的“更多”里点“收藏译文”，原句或漫画台词就会出现在这里。",
                                icon = if (searching) JerreaderIcon.SEARCH else JerreaderIcon.SENTENCES,
                                modifier = Modifier.padding(vertical = 40.dp)
                            )
                        }
                    }
                }
            } else {
                items(rows, key = { "sentence:${it.favoriteKey}" }, contentType = { "sentence" }) { sentence ->
                    NotebookSentenceCard(
                        graph = graph,
                        item = sentence,
                        canOpen = notebookCanOpen(sentence.bookId, sentence.locatorJson, shelfIds, sentence.pageIndex),
                        bookTitle = sentence.bookTitle ?: sentence.bookId?.let { bookTitleOf[it] },
                        onOpen = {
                            sentence.bookId?.let { onOpenSource(it, sentence.locatorJson, sentence.regionJson, sentence.pageIndex) }
                        }
                    )
                }
            }
        }
    }
}

/** A sentence or line of 句子与台词: its crop thumbnail, the text, the translation, the book and 回到原文. */
@Composable
private fun NotebookSentenceCard(
    graph: AppGraph,
    item: NotebookSentenceItem,
    canOpen: Boolean,
    bookTitle: String?,
    onOpen: () -> Unit
) {
    var menuOpen by remember(item.favoriteKey) { mutableStateOf(false) }
    val secondary = MaterialTheme.colorScheme.plainSecondary
    var expanded by remember(item.favoriteKey) { mutableStateOf(false) }
    var sourceClipped by remember(item.sourceText) { mutableStateOf(false) }
    var translationClipped by remember(item.translatedText) { mutableStateOf(false) }
    var failed by remember(item.favoriteKey) { mutableStateOf(false) }
    if (failed) NotebookFailureAlert("无法取消收藏", "译文收藏暂时无法更新，请稍后重试。") { failed = false }
    val delete: () -> Unit = {
        graph.applicationScope.launch {
            try { graph.learningRecords.deleteTranslationFavorite(item.favoriteKey) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { failed = true }
        }
    }
    Box(Modifier.testTag("notebook-sentence-${item.favoriteKey}")) {
        SwipeActionRow(leading = null, trailing = SwipeAction("取消收藏", JerreaderIcon.STAR_SLASH, jerreaderPalette.accent, delete)) {
            JerreaderRecordCard(onLongClick = { menuOpen = true }) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
                    item.cropFileName?.let { crop -> LearningCropImage(graph, crop, thumbnail = true) }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = item.sourceText,
                            style = JerreaderLearningType.body.copy(
                                fontFamily = jerreaderSerifFamily(item.sourceText),
                                fontWeight = FontWeight.SemiBold
                            ),
                            maxLines = if (expanded) Int.MAX_VALUE else 3,
                            onTextLayout = { if (!expanded) sourceClipped = it.hasVisualOverflow },
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = item.translatedText,
                            style = JerreaderLearningType.subheadline,
                            color = secondary,
                            maxLines = if (expanded) Int.MAX_VALUE else 3,
                            onTextLayout = { if (!expanded) translationClipped = it.hasVisualOverflow },
                            overflow = TextOverflow.Ellipsis
                        )
                        if (expanded || sourceClipped || translationClipped) {
                            TextButton(onClick = { expanded = !expanded }) {
                                Text(if (expanded) "收起原文" else "展开原文")
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (item.favoriteKey.startsWith("demo|")) JerreaderLearningChip("演示", tint = jerreaderPalette.secondaryText)
                            if (!bookTitle.isNullOrBlank()) {
                                Row(
                                    Modifier.weight(1f),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    JerreaderGlyph(JerreaderIcon.BOOK_CLOSED, secondary, Modifier.size(13.dp))
                                    Text(
                                        text = bookTitle,
                                        style = JerreaderLearningType.caption,
                                        color = secondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            } else {
                                Spacer(Modifier.weight(1f))
                            }
                            if (!item.favoriteKey.startsWith("demo|")) {
                                CardNoteButton(graph, PersonalCardNote(false, item.favoriteKey, item.sourceText, bookTitle.orEmpty()))
                                Spacer(Modifier.weight(1f))
                            }
                            if (canOpen) {
                                NotebookOutlineButton(
                                    text = "回到原文",
                                    onClick = onOpen,
                                    modifier = Modifier.testTag("notebook-open-source"),
                                    minHeight = 34.dp,
                                    compact = true
                                )
                            }
                        }
                    }
                }
            }
        }
        JerreaderMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            JerreaderMenuItem("取消收藏", onClick = {
                menuOpen = false
                delete()
            }, lead = JerreaderMenuLead.ICON, icon = JerreaderIcon.STAR_SLASH, destructive = true)
        }
    }
}

// endregion

// region 书架条和这本书的一行

/** 全部 and a cover for each book with words or sentences, by recent activity; then 《书名》 48 词 · 7 句 · 待复习 6. */
private fun LazyListScope.notebookShelfItems(
    graph: AppGraph,
    shelf: List<NotebookShelfEntry>,
    bookOf: Map<String, com.jerreader.shared.library.LibraryBook>,
    selectedBookId: String?,
    onSelectBook: (String?) -> Unit,
    counts: Map<VocabularyStatus, Int>?, selectedStatus: VocabularyStatus?, onStatus: (VocabularyStatus?) -> Unit,
    canPractice: Boolean,
    onPractice: (NotebookShelfEntry) -> Unit,
    onContinue: (NotebookShelfEntry) -> Unit
) {
    if (shelf.isNotEmpty() || counts != null) {
        item(key = "shelf", contentType = "shelf") {
            val books: @Composable (Modifier) -> Unit = { modifier ->
                val state = rememberLazyListState()
                LazyRow(
                    state = state,
                    contentPadding = PaddingValues(vertical = 2.dp, horizontal = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    verticalAlignment = Alignment.Bottom,
                    modifier = modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                        .drawWithContent {
                            drawContent()
                            if (state.canScrollForward) drawRect(Brush.horizontalGradient(
                                listOf(Color.Black, Color.Transparent), (size.width - 21.dp.toPx()).coerceAtLeast(0f),
                                size.width), blendMode = BlendMode.DstIn)
                        }
                ) {
                    item(key = "all") {
                        NotebookShelfChip(
                            graph = graph,
                            title = "全部",
                            count = null,
                            selected = selectedBookId == null,
                            tag = "notebook-shelf-all",
                            description = "全部书籍",
                            onClick = { onSelectBook(null) }
                        )
                    }
                    items(shelf, key = { it.bookId }) { entry ->
                        NotebookShelfChip(
                            graph = graph,
                            title = entry.title,
                            count = entry.count,
                            sourceId = entry.bookId,
                            book = bookOf[entry.bookId],
                            selected = selectedBookId == entry.bookId,
                            tag = "notebook-shelf-${entry.bookId}",
                            description = "${entry.title}，${entry.count} 条",
                            onClick = { onSelectBook(entry.bookId) }
                        )
                    }
                }
            }
            Column(Modifier.padding(horizontal = 20.dp).fillMaxWidth().storePanel(StorePanelKind.HERO)) {
                if (com.jerreader.shared.ui.largeInterfaceLayout) {
                    books(Modifier.fillMaxWidth().padding(horizontal = 10.dp))
                    if (counts != null) NotebookStatusBar(counts, selectedStatus, onStatus)
                } else Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    books(Modifier.weight(1f))
                    if (counts != null) Box(Modifier.weight(1f)) { NotebookStatusBar(counts, selectedStatus, onStatus) }
                }
                StoreShelf()
            }
        }
    }
    val entry = shelf.firstOrNull { it.bookId == selectedBookId }
    if (entry != null) {
        item(key = "book-line", contentType = "book-line") {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 4.dp)
                    .background(jerreaderPalette.mutedSurface, RoundedCornerShape(JerreaderRadius.control))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = entry.summaryLine,
                    style = JerreaderLearningType.subheadline.copy(fontWeight = FontWeight.SemiBold),
                    modifier = Modifier.testTag("notebook-book-line")
                )
                LearningActions {
                    NotebookOutlineButton(
                        text = "练这本",
                        onClick = { onPractice(entry) },
                        modifier = Modifier.testTag("notebook-practice-book"),
                        enabled = canPractice
                    )
                    NotebookOutlineButton(
                        text = "继续读",
                        onClick = { onContinue(entry) },
                        modifier = Modifier.testTag("notebook-continue-book")
                    )
                }
            }
        }
    }
}

@Composable
private fun NotebookShelfChip(
    graph: AppGraph,
    title: String,
    count: Int?,
    sourceId: String? = null,
    book: com.jerreader.shared.library.LibraryBook? = null,
    selected: Boolean,
    tag: String,
    description: String,
    onClick: () -> Unit
) {
    val palette = jerreaderPalette
    val frame = RoundedCornerShape(4.dp)
    Column(
        Modifier.clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description; this.selected = selected }
            .testTag(tag).then(if (selected) Modifier.border(1.4.dp, palette.store.text, frame) else Modifier)
            .padding(3.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (sourceId == null) {
            Box(Modifier.size(32.dp, 105.dp).background(palette.store.homePaper, frame), contentAlignment = Alignment.Center) {
                Text("全\n部", style = JerreaderLearningType.footnote.copy(fontWeight = FontWeight.Bold), color = palette.store.text)
            }
        } else {
            // Keep a named spine even when the source book was removed from the library.
            val source = book ?: com.jerreader.shared.library.LibraryBook(
                sourceId, title, null, null, "", null, sourceId, 0L, 0L, 0L, null, null, null)
            val cache = LocalContext.current.cacheDir
            val art by produceState(SpineArt.from(source.fingerprint), book, graph) {
                if (book != null) value = com.jerreader.android.library.SpineCache.load(book, graph.publicationStore, cache)
            }
            CabinetSpine(source, art) { text, size, ink, box -> HomeColumn(text, size, ink, box) }
        }
        if (count != null) Text(count.toString(), style = JerreaderLearningType.caption2.jerreaderTabularDigits(),
            color = palette.store.text, maxLines = 1)
    }
}

// endregion

// region 共同的部分

@Composable
private fun Modifier.notebookPaper(last: Boolean = false, first: Boolean = false): Modifier {
    val palette = jerreaderPalette
    val radius = if (last) palette.store.radii.drawer.dp else 0.dp
    val top = if (first) palette.store.radii.drawer.dp else 0.dp
    return fillMaxWidth().padding(horizontal = 31.dp)
        .clip(RoundedCornerShape(topStart = top, topEnd = top, bottomStart = radius, bottomEnd = radius))
        .background(palette.store.homePaper).drawWithContent {
            drawContent()
            if (!last) drawLine(palette.line, androidx.compose.ui.geometry.Offset(10.dp.toPx(), size.height - .5f),
                androidx.compose.ui.geometry.Offset(size.width - 10.dp.toPx(), size.height - .5f), 1f)
        }
}

@Composable
private fun NotebookControlsRow(filter: Any? = null, first: Boolean = false, last: Boolean = false,
                                content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    val offset = remember { Animatable(0f) }
    val reduced = LocalJerreaderReduceMotion.current
    var previous by remember { mutableStateOf(filter) }
    LaunchedEffect(filter, reduced) {
        if (reduced) offset.snapTo(0f)
        else if (previous != filter) {
            previous = filter
            offset.animateTo(-76f, tween(170, easing = CubicBezierEasing(.5f, 0f, .9f, .5f)))
            offset.animateTo(0f, tween(380))
        }
    }
    Row(
        Modifier.notebookPaper(last = last, first = first).graphicsLayer { translationY = offset.value * density }
            .padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content
    )
}

/**
 * iOS `line.3.horizontal.decrease.circle` in the 44 × 44 muted toolbar tile (same tile as
 * [JerreaderToolbarIconButton]): a ring with three bars of falling length.
 */
@Composable
private fun NotebookFilterButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, tint: Color) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .size(44.dp)
            .jerreaderPressScale(interaction, pressedScale = 0.94f)
            .background(LocalJerreaderColors.current.mutedSurface, RoundedCornerShape(JerreaderRadius.control))
            .semantics { contentDescription = label }
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        // iOS draws the symbol image scaled to fill its 18pt box (the ring reaches the edge), in the body colour.
        Canvas(Modifier.size(22.dp)) {
            val u = size.minDimension / 24f
            val stroke = Stroke(width = 1.65f * u, cap = StrokeCap.Round)
            drawCircle(tint, radius = 9f * u, center = Offset(12f * u, 12f * u), style = stroke)
            drawLine(tint, Offset(7.5f * u, 9.2f * u), Offset(16.5f * u, 9.2f * u), strokeWidth = stroke.width, cap = StrokeCap.Round)
            drawLine(tint, Offset(9.2f * u, 12f * u), Offset(14.8f * u, 12f * u), strokeWidth = stroke.width, cap = StrokeCap.Round)
            drawLine(tint, Offset(10.8f * u, 14.8f * u), Offset(13.2f * u, 14.8f * u), strokeWidth = stroke.width, cap = StrokeCap.Round)
        }
    }
}

@Composable
private fun NotebookExportButton(enabled: Boolean, onExport: (NotebookExportFormat) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        JerreaderToolbarIconButton(
            icon = JerreaderIcon.SHARE,
            label = "导出生词与译文收藏",
            onClick = { open = true },
            modifier = Modifier.testTag("notebook-export-menu"),
            enabled = enabled
        )
        JerreaderMenu(expanded = open, onDismissRequest = { open = false }) {
            NotebookExportFormat.entries.forEach { format ->
                JerreaderMenuItem(format.menuTitle, onClick = {
                    open = false
                    onExport(format)
                }, lead = JerreaderMenuLead.ICON, icon = format.icon())
            }
        }
    }
}

private fun NotebookExportFormat.icon(): JerreaderIcon = when (this) {
    NotebookExportFormat.CSV -> JerreaderIcon.GRID
    NotebookExportFormat.MARKDOWN -> JerreaderIcon.DOC_PLAIN
    NotebookExportFormat.ANKI_TSV -> JerreaderIcon.REVIEW
}

/** An outlined capsule: 继续读, 练这本, 回到原文. */
@Composable
internal fun NotebookOutlineButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    minHeight: androidx.compose.ui.unit.Dp = 40.dp,
    /** iOS `LearningOutlineButtonStyle(compact: true)`: footnote (13) semibold, side padding 11. */
    compact: Boolean = false
) {
    val accent = jerreaderPalette.accent
    Box(
        modifier = modifier
            .alpha(if (enabled) 1f else 0.4f)
            .heightIn(min = minHeight)
            .border(1.dp, accent.copy(alpha = 0.55f), CircleShape)
            .clip(CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = if (compact) 11.dp else 14.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = (if (compact) JerreaderLearningType.footnote else JerreaderLearningType.subheadline).copy(fontWeight = FontWeight.SemiBold),
            color = accent,
            maxLines = 1
        )
    }
}

/** A clock that only ticks once a minute: due counts never need finer resolution. */
@Composable
private fun rememberNotebookNow(): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000)
            now = System.currentTimeMillis()
        }
    }
    return now
}

private suspend fun shareNotebookExport(context: Context, text: String, format: NotebookExportFormat) {
    val file = withContext(Dispatchers.IO) {
        File(context.cacheDir, "jerreader-learning-${System.currentTimeMillis()}.${format.extension}")
            .apply { writeText(text, Charsets.UTF_8) }
    }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    withContext(Dispatchers.Main.immediate) {
        context.startActivity(
            Intent.createChooser(
                Intent(Intent.ACTION_SEND)
                    .setType(format.mimeType)
                    .putExtra(Intent.EXTRA_SUBJECT, "Jerreader 学习导出·${format.title}")
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                "导出学习记录"
            )
        )
    }
}

// endregion

@Composable
internal fun AnswerOrigin(graph: AppGraph, row: LearningAnswer) {
    val id = row.bookId ?: return
    if (row.locator.isNullOrBlank() && row.page == null) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var missing by remember(id) { mutableStateOf(false) }
    if (missing) Text("这本书已不在书架上。") else LearningButton(onClick = {
        scope.launch { missing = !openLearningSource(context, graph, id, row.locator, row.region, row.page) }
    }) { Text("回到原文") }
}

@Composable
private fun QuizNotebook(graph: AppGraph, search: String, setSearch: (String) -> Unit) {
    val dao = graph.database.sessionDao()
    val all by remember(dao) { dao.answers(DemoLearningSeed.DEMO_SCOPE_JSON) }.collectAsStateWithLifecycle(emptyList())
    val links by remember(dao) { dao.observeCardNotes() }.collectAsStateWithLifecycle(emptyList())
    val cards = remember(links, search) {
        links.mapNotNull { PersonalCardNote.read(it) }.filter { note ->
            listOf(note.title, note.book, note.text).any { it.contains(search.trim(), ignoreCase = true) }
        }
    }
    val notes = remember(all, search) {
        all.asReversed().filter { row ->
            val note = row.answer.explanationNote ?: return@filter false
            if (search.isBlank()) return@filter true
            val question = QuizQuestionView.parse(row.type, row.payloadJson)
            val sentence = when (question) {
                is QuizQuestionView.Order -> question.correctText
                is QuizQuestionView.Choice -> question.sentence
                null -> null
            }
            listOfNotNull(note, row.bookTitle, row.answer.explanationText, question?.prompt, sentence)
                .any { it.contains(search.trim(), ignoreCase = true) }
        }
    }
    var current by rememberSaveable { mutableStateOf<String?>(null) }
    // iOS `LearningPage`: the search field, then a paper card for every note, 16 apart.
    val list = rememberLazyListState()
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 20.dp).imePadding().measureLearningList(list), state = list,
        verticalArrangement = Arrangement.spacedBy(16.dp),
        contentPadding = PaddingValues(top = 16.dp, bottom = com.jerreader.shared.ui.LocalDockClearance.current)) {
        item { LearningTextField("搜索书名、笔记、标签、原题或讲解", search, Modifier.fillMaxWidth().testTag("quiz-note-search"),
            icon = JerreaderIcon.SEARCH, onValueChange = setSearch) }
        items(cards, key = { it.key }) { note -> CardNoteButton(graph, note, preview = true) }
        if (notes.isEmpty() && cards.isEmpty()) item {
            LearningCard {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    JerreaderIconTile(if (search.isBlank()) JerreaderIcon.NOTE else JerreaderIcon.SEARCH)
                    Text(if (search.isBlank()) "在词条、收藏句或答题讲解中保存笔记后，可在这里查看。" else "没有匹配的笔记。",
                        color = MaterialTheme.colorScheme.plainSecondary)
                }
            }
        }
        items(notes, key = { it.answer.id }) { row ->
            LearningCard(Modifier.clickable { current = row.answer.id }) {
                QuizQuestionView.parse(row.type, row.payloadJson)?.let {
                    Text(it.prompt, style = JerreaderLearningType.headline, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                row.bookTitle?.takeIf { it.isNotBlank() }?.let {
                    Text(it, style = JerreaderLearningType.caption, color = MaterialTheme.colorScheme.plainSecondary)
                }
                Text(row.answer.explanationNote.orEmpty(), maxLines = 3, overflow = TextOverflow.Ellipsis)
                Text(java.text.SimpleDateFormat("yyyy年M月d日", java.util.Locale.CHINA).format(java.util.Date(row.answer.answeredAtEpochMillis)),
                    style = JerreaderLearningType.caption, color = MaterialTheme.colorScheme.plainSecondary)
            }
        }
    }
    all.firstOrNull { it.answer.id == current && it.answer.explanationNote != null }?.let { row ->
        QuizNoteEditor(graph, row) { current = null }
    }
}

// Push detail pages inside DockPage. A child can be a lazy list row,
// so its page must use the learning viewport, not the row's constraints.
private typealias FormLayer = @Composable () -> Unit
private val LocalFormStack = androidx.compose.runtime.staticCompositionLocalOf<
    androidx.compose.runtime.snapshots.SnapshotStateList<FormLayer>?> { null }

@Composable
internal fun LearningFormHost(content: @Composable () -> Unit) {
    val pages = remember { androidx.compose.runtime.mutableStateListOf<FormLayer>() }
    androidx.compose.runtime.CompositionLocalProvider(LocalFormStack provides pages) {
        Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().then(if (pages.isEmpty()) Modifier else Modifier.clearAndSetSemantics {})) {
                content()
            }
            pages.forEachIndexed { index, page ->
                androidx.compose.runtime.key(page) {
                    Box(Modifier.fillMaxSize().imePadding()
                        .then(if (index == pages.lastIndex) Modifier else Modifier.clearAndSetSemantics {})) {
                        page()
                    }
                }
            }
        }
    }
}

@Composable
internal fun LearningFormPage(title: String, onBack: () -> Unit, content: @Composable () -> Unit) {
    val pages = LocalFormStack.current
    val current by androidx.compose.runtime.rememberUpdatedState<FormLayer> {
        androidx.activity.compose.BackHandler(onBack = onBack)
        SettingsPage(title = title, onBack = onBack, backTitle = "", content = content)
    }
    if (pages == null) {
        // Some standalone quiz hosts have no learning navigation stack.
        androidx.compose.ui.window.Dialog(onDismissRequest = onBack,
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) { current() }
        return
    }
    val layer: FormLayer = remember { @Composable { current() } }
    androidx.compose.runtime.DisposableEffect(pages, layer) {
        pages.add(layer)
        onDispose { pages.remove(layer) }
    }
}

/** One row of an iOS inset-grouped `List`: the rows share a card, its ends rounded, inset hairlines between. */
@Composable
internal fun GroupedListRow(first: Boolean, last: Boolean, onClick: (() -> Unit)?, enabled: Boolean = true,
                           content: @Composable ColumnScope.() -> Unit) {
    val top = if (first) com.jerreader.shared.ui.FormCardRadius else 0.dp
    val bottom = if (last) com.jerreader.shared.ui.FormCardRadius else 0.dp
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(top, top, bottom, bottom)).background(jerreaderPalette.paper)
        .then(if (onClick != null) Modifier.clickable(enabled = enabled, onClick = onClick) else Modifier)) {
        Row(Modifier.fillMaxWidth().heightIn(min = com.jerreader.shared.ui.FormRowMinHeight).padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f).alpha(if (enabled) 1f else .45f), verticalArrangement = Arrangement.spacedBy(6.dp), content = content)
            if (onClick != null) com.jerreader.shared.ui.JerreaderNavigationChevron()
        }
        if (!last) com.jerreader.shared.ui.JerreaderRowSeparator(start = 20.dp)
    }
}

@Composable
internal fun QuizHistory(graph: AppGraph, resume: (String) -> Unit) {
    val dao = graph.database.sessionDao()
    val groups by remember(dao) { dao.history(DemoLearningSeed.DEMO_SCOPE_JSON) }.collectAsStateWithLifecycle(emptyList())
    var sheet by rememberSaveable { mutableStateOf<String?>(null) }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 20.dp),
        contentPadding = PaddingValues(top = 16.dp, bottom = com.jerreader.shared.ui.LocalDockClearance.current)) {
        if (groups.isEmpty()) item {
            GroupedListRow(true, true, null) { Text("练习后，答卷和讲解会保存在这里。", color = MaterialTheme.colorScheme.plainSecondary) }
        }
        itemsIndexed(groups, key = { _, set -> set.id }) { index, set ->
            // iOS：本机练习和已译句复习只写名字，其余带题数。
            val label = when (runCatching { org.json.JSONObject(set.scopeJson).optString("direct") }.getOrNull()) {
                "review" -> "已译句复习"
                "practice" -> "本机练习"
                else -> (if (set.status == "done") "查看答卷" else "继续答题") + " · ${set.questionCount} 题"
            }
            GroupedListRow(index == 0, index == groups.lastIndex,
                { if (set.status == "done") sheet = set.id else resume(set.id) }) {
                Text(label)
                Text(java.text.SimpleDateFormat("M月d日 HH:mm", java.util.Locale.CHINA).format(java.util.Date(set.createdAtEpochMillis)),
                    style = JerreaderLearningType.caption, color = MaterialTheme.colorScheme.plainSecondary)
            }
        }
    }
    sheet?.let { QuizAnswerSheet(graph, it) { sheet = null } }
}

/** iOS `QuizAnswerSheet`, a pushed page over the history or the result. */
@Composable
internal fun QuizAnswerSheet(graph: AppGraph, setId: String, close: () -> Unit) {
    val dao = graph.database.sessionDao()
    var unreadable by remember(setId) { mutableStateOf(false) }
    val all by remember(dao, setId) {
        dao.answers(DemoLearningSeed.DEMO_SCOPE_JSON, setId).catch { unreadable = true; emit(emptyList()) }
    }.collectAsStateWithLifecycle(emptyList())
    var current by rememberSaveable { mutableStateOf<String?>(null) }
    val rows = all.filter { it.answer.setId == setId && it.status != "removed" }.distinctBy { it.answer.questionId }
    LearningFormPage("答卷", close) {
        Column {
            if (unreadable) GroupedListRow(true, true, null) { Text("暂时无法读取答卷。") }
            else if (rows.isEmpty()) GroupedListRow(true, true, null) { Text("没有有效答题记录。") }
            rows.forEachIndexed { index, row ->
                val view = QuizQuestionView.parse(row.type, row.payloadJson)
                val local = if (view == null) runCatching { org.json.JSONArray(row.payloadJson) }.getOrNull() else null
                val note = row.answer.explanationNote
                // A local practice row opens only when it already carries a note, so that note stays reachable.
                val open: (() -> Unit)? = if (view != null || note != null) ({ current = row.answer.id }) else null
                GroupedListRow(index == 0, index == rows.lastIndex, open) {
                    if (local != null) {
                        Text(local.optString(0))
                        Text(local.optString(1), color = MaterialTheme.colorScheme.plainSecondary)
                        AnswerOrigin(graph, row)
                    } else {
                        Text((view as? QuizQuestionView.Choice)?.sentence?.takeIf { it.isNotBlank() } ?: view?.prompt.orEmpty())
                        Text(if (row.answer.correct) "答对" else "答错",
                            color = if (row.answer.correct) jerreaderPalette.jade else jerreaderPalette.vermilion)
                    }
                    note?.let { Text(readerAnswerDisplay(it), maxLines = 2, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.plainSecondary) }
                }
            }
        }
    }
    all.firstOrNull { it.answer.id == current && it.answer.setId == setId }?.let { row ->
        QuizNoteEditor(graph, row) { current = null }
    }
}

@Composable
internal fun QuizNoteEditor(graph: AppGraph, row: LearningAnswer, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    val answer = row.answer
    val view = remember(row) { QuizQuestionView.parse(row.type, row.payloadJson) }
    var draft by rememberSaveable(answer.id) { mutableStateOf(answer.explanationNote.orEmpty()) }
    var remove by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    fun save(value: String?) {
        scope.launch {
            try {
                check(graph.database.sessionDao().editNote(answer.id, value) == 1)
                close()
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { failed = true }
        }
    }
    // iOS `QuizNoteDetail`: a pushed `Form`.
    LearningFormPage("笔记详情", close) {
        val context = LocalContext.current
        var missing by remember(answer.id) { mutableStateOf(false) }
        val bookId = row.bookId
        val hasSource = bookId != null && (!row.locator.isNullOrBlank() || row.page != null)
        @Composable
        fun source() {
            if (bookId == null || !hasSource) return
            if (missing) SettingsInsetRow(showDivider = false) { Text("这本书已不在书架上。") }
            else SettingsActionRow("回到原文", onClick = {
                scope.launch { missing = !openLearningSource(context, graph, bookId, row.locator, row.region, row.page) }
            }, showDivider = false)
        }
        @Composable
        fun NoteDivider() {
            com.jerreader.shared.ui.JerreaderRowSeparator(20.dp, Modifier.padding(end = 20.dp))
        }
        @Composable
        fun NoteRow(showDivider: Boolean = true, content: @Composable () -> Unit) {
            SettingsInsetRow(showDivider = false) { content() }
            if (showDivider) NoteDivider()
        }
        if (view != null) SettingsGroup("原题") {
            val chosen = QuizRepository.chosenText(answer)
            val sentence = (view as? QuizQuestionView.Choice)?.sentence?.takeIf { it.isNotBlank() }
            NoteRow { Text(view.prompt, style = MaterialTheme.typography.bodyLarge) }
            sentence?.let {
                NoteRow { SelectionContainer { Text(it, style = MaterialTheme.typography.bodyLarge) } }
            }
            if (chosen.isNotEmpty()) {
                SettingsValueRow("我的回答", chosen, compact = false, showDivider = false)
                NoteDivider()
            }
            when (view) {
                is QuizQuestionView.Choice -> {
                    SettingsValueRow("正确答案", view.correctText, compact = false, showDivider = false)
                    if (hasSource) NoteDivider()
                }
                is QuizQuestionView.Order -> NoteRow(showDivider = hasSource) {
                    Text(view.correctText, style = MaterialTheme.typography.bodyLarge)
                }
            }
            source()
        } else SettingsGroup("") {
            val pair = runCatching { org.json.JSONArray(row.payloadJson) }.getOrNull()
            NoteRow { Text(pair?.optString(0).orEmpty(), style = MaterialTheme.typography.bodyLarge) }
            NoteRow(showDivider = hasSource) { Text(pair?.optString(1).orEmpty(), style = MaterialTheme.typography.bodyLarge) }
            source()
        }
        answer.explanationText?.let { text ->
            SettingsGroup("AI 讲解") {
                SettingsInsetRow(showDivider = false) { SelectionContainer { Text(text, style = MaterialTheme.typography.bodyLarge) } }
            }
        }
        SettingsGroup("我的笔记") {
            NoteRow {
                androidx.compose.foundation.text.BasicTextField(
                    value = draft, onValueChange = { draft = it },
                    modifier = Modifier.fillMaxWidth()
                        .background(MaterialTheme.colorScheme.onSurface.copy(alpha = .055f), RoundedCornerShape(12.dp))
                        .padding(8.dp).heightIn(min = 120.dp).semantics { contentDescription = "我的笔记" },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = androidx.compose.ui.graphics.SolidColor(MaterialTheme.colorScheme.primary)
                )
            }
            NoteRow {
                Text("可在正文中写 #标签，方便查找。", style = JerreaderLearningType.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (failed) NoteRow { Text("笔记未保存，请重试。", color = MaterialTheme.colorScheme.error) }
            SettingsActionRow("保存", onClick = { save(draft) }, enabled = draft.isNotBlank(), showDivider = false)
            if (answer.explanationNote != null) NoteDivider()
            if (answer.explanationNote != null) SettingsActionRow("删除笔记", onClick = { remove = true }, destructive = true, showDivider = false)
        }
    }
    if (remove) com.jerreader.shared.ui.JerreaderAlertDialog(onDismissRequest = { remove = false },
        title = { Text("只删除这条笔记，保留原题、讲解和评分。") },
        confirmButton = { TextButton(onClick = { remove = false; save(null) }) { Text("删除笔记", color = com.jerreader.shared.ui.jerreaderPalette.destructive) } },
        dismissButton = { TextButton(onClick = { remove = false }) { Text("取消") } })
}

@Composable
internal fun CardNoteButton(graph: AppGraph, seed: PersonalCardNote, preview: Boolean = false) {
    var editing by rememberSaveable(seed.key) { mutableStateOf(false) }
    if (preview) {
        LearningCard(Modifier.clickable { editing = true }) {
            Text(seed.title, style = JerreaderLearningType.headline, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (seed.book.isNotBlank()) Text(seed.book, style = JerreaderLearningType.caption, color = MaterialTheme.colorScheme.plainSecondary)
            Text(seed.text, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
    } else {
        TextButton(onClick = { editing = true }) {
            Text(if (seed.word) "个人笔记与标签" else "笔记", style = JerreaderLearningType.body)
            if (!seed.word) com.jerreader.shared.ui.JerreaderNavigationChevron()
        }
    }
    if (!editing) return
    val dao = graph.database.sessionDao()
    val scope = rememberCoroutineScope()
    var original by rememberSaveable(seed.key) { mutableStateOf("") }
    var draft by rememberSaveable(seed.key) { mutableStateOf<String?>(null) }
    var hasNote by rememberSaveable(seed.key) { mutableStateOf(false) }
    var deleting by rememberSaveable(seed.key) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(seed.key) {
        if (draft == null) {
            try {
                val value = dao.value(seed.key).orEmpty()
                val note = PersonalCardNote.read(com.jerreader.android.data.LearningLink(seed.key, value))
                hasNote = note != null
                original = note?.text.orEmpty()
                draft = original
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { failed = true }
        }
    }
    fun save(remove: Boolean) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                val value = if (remove) "" else seed.copy(text = draft.orEmpty().trim()).json().toString()
                dao.save(com.jerreader.android.data.LearningLink(seed.key, value))
                editing = false
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { failed = true }
            finally { busy = false }
        }
    }
    LearningFormPage("个人笔记", { if (!busy) editing = false }) {
        SettingsGroup(if (seed.word) "词" else "句子与台词") {
            SettingsInsetRow(showDivider = seed.book.isNotBlank()) { Text(seed.title, style = MaterialTheme.typography.bodyLarge) }
            if (seed.book.isNotBlank()) SettingsInsetRow(showDivider = false) {
                Text(seed.book, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        SettingsGroup("个人笔记") {
            SettingsInsetRow {
                androidx.compose.foundation.text.BasicTextField(
                    value = draft.orEmpty(), onValueChange = { draft = it }, enabled = !busy && draft != null,
                    modifier = Modifier.fillMaxWidth()
                        .background(MaterialTheme.colorScheme.onSurface.copy(alpha = .055f), RoundedCornerShape(12.dp))
                        .padding(8.dp).heightIn(min = 120.dp).semantics { contentDescription = "个人笔记" },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = androidx.compose.ui.graphics.SolidColor(MaterialTheme.colorScheme.primary)
                )
            }
            SettingsInsetRow {
                Text("用 #标签 方便查找。笔记不会发给 AI。", style = JerreaderLearningType.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (failed) SettingsInsetRow { Text("无法读写笔记，请返回后重试。", color = MaterialTheme.colorScheme.error) }
            SettingsActionRow("保存修改", onClick = { save(false) }, enabled = !busy && !draft.isNullOrBlank() && draft.orEmpty().trim() != original.trim())
            SettingsActionRow("取消", onClick = { editing = false }, enabled = !busy, showDivider = hasNote)
            if (hasNote) SettingsActionRow("删除笔记", onClick = { deleting = true }, enabled = !busy, destructive = true, showDivider = false)
        }
    }
    if (deleting) com.jerreader.shared.ui.JerreaderAlertDialog(
        onDismissRequest = { deleting = false },
        title = { Text("只删除这条笔记，保留收藏和进度。") },
        confirmButton = { TextButton(onClick = { deleting = false; save(true) }) { Text("删除笔记", color = com.jerreader.shared.ui.jerreaderPalette.destructive) } },
        dismissButton = { TextButton(onClick = { deleting = false }) { Text("取消") } }
    )
}
