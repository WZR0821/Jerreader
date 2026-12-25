package com.jerreader.android.ui

import com.jerreader.android.data.PersonalCardNote
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jerreader.android.AppGraph
import com.jerreader.android.JerreaderApplication
import com.jerreader.android.data.GrammarNoteEntity
import com.jerreader.android.data.WordEncounterEntity
import com.jerreader.android.data.WordLookupEntity
import com.jerreader.android.learning.LearningRecordRepository
import com.jerreader.android.learning.WordReviewCodec
import com.jerreader.shared.learning.MARK_IGNORED
import com.jerreader.shared.learning.MARK_KNOWN
import com.jerreader.shared.learning.VocabularyStatusRules
import com.jerreader.shared.learning.WordEncounterRules
import com.jerreader.shared.lexical.WordExample
import com.jerreader.shared.ui.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/**
 * A read-only view of the saved record; opening it never performs another
 * lookup. iOS `WordRecordDetailView`: the word card, then the dates panel;
 * VStack(16), padding h20, top 16, bottom 32, at most 760 wide.
 *
 * 2.7.0: a word in the notebook shows its status and the menu that marks it under the header, and the
 * word's 出处 (where it was met, the latest first, the earliest tagged 初见, a source slides left to be
 * deleted) after the meanings. [graph] is what 回到原文 and the crops need; null takes the application's.
 * [showOpenSource] is false where the book itself is already open (a reader's own sheet).
 */
@Composable
fun WordRecordDetailScreen(
    record: WordLookupEntity,
    repository: LearningRecordRepository,
    graph: AppGraph? = null,
    showOpenSource: Boolean = true,
    onFavorite: suspend (Boolean) -> Unit
) {
    val appGraph = graph ?: (LocalContext.current.applicationContext as? JerreaderApplication)?.graph
    val clipboard = LocalClipboardManager.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    var busy by remember(record.lookupKey) { mutableStateOf(false) }
    var notice by remember(record.lookupKey) { mutableStateOf<Pair<String, String>?>(null) }
    val language = when (record.language) { "ja" -> "日语"; "en" -> "英语"; else -> "简体中文" }
    val definitions = remember(record.definitionsText) {
        record.definitionsText.split(LearningRecordRepository.DEFINITION_SEPARATOR).filter(String::isNotBlank)
    }
    val favorite = record.isFavorite
    // iOS: success when the word is saved, a light tick when it is removed.
    var shownFavorite by remember(record.lookupKey) { mutableStateOf(favorite) }
    LaunchedEffect(favorite) {
        if (favorite != shownFavorite) {
            shownFavorite = favorite
            haptics.performHapticFeedback(if (favorite) HapticFeedbackType.Confirm else HapticFeedbackType.SegmentTick)
        }
    }
    val palette = jerreaderPalette
    val secondary = MaterialTheme.colorScheme.plainSecondary
    LearningTypography {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 760.dp).fillMaxSize().verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp).padding(top = 16.dp, bottom = maxOf(32.dp, com.jerreader.shared.ui.LocalDockClearance.current)),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                WordEntryCard(
                    surfaceForm = record.surfaceForm,
                    languageName = language,
                    eyebrow = wordEntryEyebrow(record.usageNote),
                    definitions = definitions,
                    lemma = record.lemma,
                    reading = record.reading,
                    partOfSpeech = record.partOfSpeech,
                    statusHeader = if (record.isFavorite) {
                        { WordStatusHeader(record, repository, onError = { notice = "无法更新状态" to "请稍后重试。" }) }
                    } else {
                        null
                    },
                    afterMeanings = {
                        WordSourcesSection(
                            record = record,
                            repository = repository,
                            graph = appGraph,
                            showOpenSource = showOpenSource,
                            onNotice = { title, message -> notice = title to message }
                        )
                    }
                ) {
                    record.usageNote?.takeIf(String::isNotBlank)?.let { WordEntrySection("来源与用法", JerreaderIcon.INFO, it) }
                    record.inflectionNote?.takeIf(String::isNotBlank)?.let { WordEntrySection("活用说明", JerreaderIcon.SWAP, it) }
                    record.aiAnalysis?.takeIf(String::isNotBlank)?.let { analysis ->
                        WordEntryDisclosure("展开 AI 语境建议") {
                            WordEntrySection("AI 语境建议（需结合原句核对）", JerreaderIcon.NOTE, analysis)
                            SaveGrammarNoteButton(GrammarNoteEntity(title = record.lemma ?: record.surfaceForm,
                                sentence = record.sentenceContext ?: record.surfaceForm, explanation = analysis,
                                language = record.language, bookId = record.sourceBookId, bookTitle = record.sourceBookTitle), repository)
                        }
                    }
                    record.sentenceContext?.takeIf(String::isNotBlank)?.let { WordEntrySection("查询上下文", JerreaderIcon.SENTENCES, it) }
                    record.sourceBookTitle?.takeIf(String::isNotBlank)?.let {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            JerreaderGlyph(JerreaderIcon.BOOK_CLOSED, secondary, Modifier.size(16.dp))
                            Text("来源：《$it》", style = JerreaderLearningType.subheadline, color = secondary)
                        }
                    }
                    WordEntryHairline()
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        WordEntryActionTile("复制", JerreaderIcon.COPY, modifier = Modifier.weight(1f), onClick = {
                            clipboard.setText(AnnotatedString(listOfNotNull(record.surfaceForm, record.surfaceReading,
                                record.definitionsText.replace(LearningRecordRepository.DEFINITION_SEPARATOR, "；").replace("。；", "。"),
                                record.usageNote, record.inflectionNote, record.sentenceContext, record.aiAnalysis).joinToString("\n")))
                            notice = "已复制" to "词条内容已复制到剪贴板。"
                        })
                        WordEntryActionTile(
                            title = if (favorite) "已收藏" else "收藏",
                            icon = if (favorite) JerreaderIcon.STAR_FILLED else JerreaderIcon.STAR_OUTLINE,
                            modifier = Modifier.weight(1f),
                            active = favorite,
                            enabled = !busy,
                            onClick = {
                                busy = true
                                scope.launch {
                                    try { onFavorite(!record.isFavorite) }
                                    catch (error: CancellationException) { throw error }
                                    catch (_: Exception) { notice = "无法更新收藏" to "请稍后重试。" }
                                    finally { busy = false }
                                }
                            }
                        )
                    }
                }
                if (appGraph != null && !record.lookupKey.startsWith("demo|")) {
                    CardNoteButton(appGraph, PersonalCardNote(true, record.lookupKey, record.surfaceForm, record.sourceBookTitle.orEmpty()))
                }
                // Dates: two items with a hairline between, on a muted panel.
                Row(
                    Modifier.fillMaxWidth().height(IntrinsicSize.Min)
                        .background(palette.mutedSurface, RoundedCornerShape(JerreaderRadius.control))
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    SavedWordDate("首次查询", record.createdAtEpochMillis, Modifier.weight(1f))
                    Box(Modifier.width(0.5.dp).fillMaxHeight().background(palette.line))
                    SavedWordDate("最近查询 · ${record.lookupCount} 次", record.lastLookedUpAtEpochMillis, Modifier.weight(1f))
                }
            }
        }
        notice?.let { (title, message) -> com.jerreader.shared.ui.JerreaderAlertDialog(onDismissRequest = { notice = null },
            title = { Text(title) }, text = { Text(message) }, confirmButton = { TextButton(onClick = { notice = null }) { Text("好") } }) }
    }
}

/** iOS: a note that mentions 译文 or AI marks the meanings as a reference, not a dictionary's. */
internal fun wordEntryEyebrow(usageNote: String?): String =
    if (usageNote?.contains("译文") == true || usageNote?.contains("AI") == true) "参考释义 · 中文" else "词典释义 · 中文"

/**
 * iOS `WordRecordCard`, shared by 词条详情 and the translator's 词典详情: a raised
 * paper card (e2), padding 20, radius 20, VStack(20) — the header, a hairline,
 * the numbered meanings, then [content] (sections, disclosures, actions).
 */
@Composable
internal fun WordEntryCard(
    surfaceForm: String,
    languageName: String,
    eyebrow: String,
    definitions: List<String>,
    modifier: Modifier = Modifier,
    lemma: String? = null,
    reading: String? = null,
    partOfSpeech: String? = null,
    /** 2.7.0: the word's status and its menu, between the header and the meanings. */
    statusHeader: (@Composable ColumnScope.() -> Unit)? = null,
    /** 2.7.0: the word's 出处, between the meanings and the notes. */
    afterMeanings: (@Composable ColumnScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit = {}
) {
    val palette = jerreaderPalette
    val secondary = MaterialTheme.colorScheme.plainSecondary
    Column(
        modifier = modifier
            .fillMaxWidth()
            .jerreaderPaperCard(RoundedCornerShape(JerreaderRadius.card), raised = true)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth()) {
                SelectionContainer(Modifier.weight(1f).alignByBaseline()) {
                    Text(surfaceForm, style = JerreaderLearningType.largeTitle.copy(fontFamily = jerreaderSerifFamily(surfaceForm)))
                }
                Spacer(Modifier.width(12.dp))
                JerreaderLearningChip(languageName, Modifier.alignByBaseline())
            }
            if (!lemma.isNullOrBlank() && lemma != surfaceForm) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    JerreaderGlyph(JerreaderIcon.SWAP, MaterialTheme.colorScheme.onSurface, Modifier.size(18.dp))
                    // iOS `reviewReading ?? "基本形：…"`: here the lemma differs, so a reading belongs to the lemma.
                    val line = reading?.takeIf(String::isNotBlank)?.let { "基本形 $lemma（$it）" } ?: "基本形：$lemma"
                    SelectionContainer { Text(line, style = JerreaderLearningType.headline) }
                }
            }
            val shownReading = com.jerreader.shared.learning.LearningSessionRules.faceReading(surfaceForm, lemma, reading)
            val shownPartOfSpeech = partOfSpeech?.takeIf(String::isNotBlank)
            if (shownReading != null || shownPartOfSpeech != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (shownReading != null) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            JerreaderGlyph(JerreaderIcon.DICTIONARY, secondary, Modifier.size(18.dp))
                            Text(shownReading, style = JerreaderLearningType.title3, color = secondary)
                        }
                    }
                    // iOS tints this chip with `Color.secondary` itself, not the row's half-strength style.
                    if (shownPartOfSpeech != null) JerreaderLearningChip(shownPartOfSpeech, tint = palette.secondaryText)
                }
            }
        }
        statusHeader?.invoke(this)
        WordEntryHairline()
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            JerreaderEyebrow(eyebrow)
            if (definitions.isEmpty()) Text("暂无释义", style = JerreaderLearningType.body, color = secondary)
            definitions.forEachIndexed { index, definition ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(
                        Modifier.alignByBaseline().size(24.dp).background(palette.accentFill, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("${index + 1}", style = JerreaderLearningType.caption.copy(fontWeight = FontWeight.Bold), color = palette.accent)
                    }
                    SelectionContainer(Modifier.weight(1f).alignByBaseline()) {
                        Text(definition, style = JerreaderLearningType.title3.copy(fontFamily = jerreaderSerifFamily(definition)))
                    }
                }
            }
        }
        afterMeanings?.invoke(this)
        content()
    }
}

/** A labelled detail: icon 14 and caption semibold in accent over serif body, beside a 3pt accent 35% bar (leading 14). */
@Composable
internal fun WordEntrySection(title: String, icon: JerreaderIcon, text: String, modifier: Modifier = Modifier) {
    val accent = jerreaderPalette.accent
    Column(
        modifier = modifier.fillMaxWidth().jerreaderQuoteBar(accent.copy(alpha = 0.35f), inset = 14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            JerreaderGlyph(icon, accent, Modifier.size(14.dp))
            Text(title, style = JerreaderLearningType.caption.copy(fontWeight = FontWeight.SemiBold), color = accent)
        }
        SelectionContainer { Text(text, style = JerreaderLearningType.body.copy(fontFamily = jerreaderSerifFamily(text))) }
    }
}

/** The card's 0.5pt `line` hairline. */
@Composable
internal fun WordEntryHairline(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(0.5.dp).background(jerreaderPalette.line))
}

/** iOS `DisclosureGroup` tinted accent: the title with a turning chevron; the content opens under it. */
@Composable
internal fun WordEntryDisclosure(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val accent = jerreaderPalette.accent
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().clickable(role = Role.Button) { expanded = !expanded }
                .semantics { stateDescription = if (expanded) "已展开" else "已收起" },
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(title, Modifier.weight(1f), style = JerreaderLearningType.body, color = accent)
            JerreaderDisclosureChevron(expanded, tint = accent)
        }
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(JerreaderLearningMotion.stateChange()) + fadeIn(JerreaderLearningMotion.stateChange()),
            exit = shrinkVertically(JerreaderLearningMotion.stateChange()) + fadeOut(JerreaderLearningMotion.stateChange())
        ) {
            Column(Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
        }
    }
}

/** 展开词典例句: the 例句 label, then each example (label, serif text, translation) beside a quote bar. */
@Composable
internal fun WordEntryExamples(examples: List<WordExample>, modifier: Modifier = Modifier) {
    val accent = jerreaderPalette.accent
    val secondary = MaterialTheme.colorScheme.plainSecondary
    WordEntryDisclosure("展开词典例句", modifier) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            JerreaderGlyph(JerreaderIcon.SENTENCES, accent, Modifier.size(14.dp))
            Text("例句", style = JerreaderLearningType.caption.copy(fontWeight = FontWeight.SemiBold), color = accent)
        }
        examples.forEach { example ->
            Column(
                Modifier.fillMaxWidth().jerreaderQuoteBar(accent.copy(alpha = 0.35f), inset = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                example.sourceLabel?.takeIf(String::isNotBlank)?.let {
                    Text(it, style = JerreaderLearningType.caption2.copy(fontWeight = FontWeight.SemiBold), color = secondary)
                }
                SelectionContainer {
                    Text(example.sourceText, style = JerreaderLearningType.body.copy(fontFamily = jerreaderSerifFamily(example.sourceText)))
                }
                example.translatedText?.takeIf(String::isNotBlank)?.let {
                    SelectionContainer { Text(it, style = JerreaderLearningType.subheadline, color = secondary) }
                }
            }
        }
    }
}

/**
 * A 44 × 44 tile (radius 14; muted, or accentFill when active) with its caption
 * semibold title under it, equal widths, pressing to 0.96. The icon bounces when
 * the state changes; colours follow with the quick curve.
 */
@Composable
private fun WordEntryActionTile(
    title: String,
    icon: JerreaderIcon,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    enabled: Boolean = true
) {
    val palette = jerreaderPalette
    val interaction = remember { MutableInteractionSource() }
    val fill by animateColorAsState(
        if (active) palette.accentFill else palette.mutedSurface, JerreaderLearningMotion.quick(), label = "word-action-fill"
    )
    val tint by animateColorAsState(
        if (active) palette.accent else MaterialTheme.colorScheme.onSurface, JerreaderLearningMotion.quick(), label = "word-action-tint"
    )
    Column(
        modifier = modifier
            .jerreaderPressScale(interaction, pressedScale = 0.96f)
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(Modifier.size(44.dp).background(fill, RoundedCornerShape(JerreaderRadius.control)), contentAlignment = Alignment.Center) {
            JerreaderGlyph(icon, tint, Modifier.size(18.dp).jerreaderBounce(active))
        }
        Text(title, style = JerreaderLearningType.caption.copy(fontWeight = FontWeight.SemiBold), color = tint)
    }
}

/** Caption secondary over subheadline semibold with tabular digits (iOS `monospacedDigit`). */
@Composable
private fun SavedWordDate(title: String, timestamp: Long, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = JerreaderLearningType.caption, color = MaterialTheme.colorScheme.plainSecondary)
        Text(DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, Locale.SIMPLIFIED_CHINESE).format(Date(timestamp)),
            style = JerreaderLearningType.subheadline.copy(fontWeight = FontWeight.SemiBold).jerreaderTabularDigits())
    }
}

/** The status of a word in 词句本 and the menu that marks it (2.7.0 spec 1.1): 标为已掌握, 忽略这个词, 恢复自动. */
@Composable
private fun WordStatusHeader(
    record: WordLookupEntity,
    repository: LearningRecordRepository,
    onError: () -> Unit
) {
    val palette = jerreaderPalette
    val state = remember(record.reviewJson) { WordReviewCodec.decode(record.reviewJson) }
    val status = VocabularyStatusRules.of(state)
    var menuOpen by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun mark(value: String?) {
        scope.launch {
            try {
                if (value == null) repository.clearMark(record.lookupKey) else repository.setMark(record.lookupKey, value)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                onError()
            }
        }
    }
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        LearningStatusChip(status, Modifier.testTag("word-status"))
        Spacer(Modifier.weight(1f))
        Box {
            Row(
                Modifier
                    .heightIn(min = 36.dp)
                    .background(palette.accentFill, CircleShape)
                    .clickable(role = Role.Button) { menuOpen = true }
                    .padding(horizontal = 12.dp)
                    .testTag("word-status-menu"),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("状态", style = JerreaderLearningType.subheadline.copy(fontWeight = FontWeight.SemiBold), color = palette.accent)
                JerreaderGlyph(JerreaderIcon.CHEVRON_DOWN, palette.accent, Modifier.size(11.dp))
            }
            JerreaderMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                if (state.mark != MARK_KNOWN) {
                    JerreaderMenuItem("标为已掌握", onClick = { menuOpen = false; mark(MARK_KNOWN) })
                }
                if (state.mark != MARK_IGNORED) {
                    JerreaderMenuItem("忽略这个词", onClick = { menuOpen = false; mark(MARK_IGNORED) })
                }
                if (state.mark != null) {
                    JerreaderMenuItem("恢复自动", onClick = { menuOpen = false; mark(null) })
                }
            }
        }
    }
}

/**
 * 出处 (2.7.0 spec 1.1, 7.2): where the word was met, the latest first (at most 30); the earliest is tagged
 * 初见, a source slides left to be deleted (with its crop), and 回到原文 reopens the book (a comic's page, with the
 * balloon outlined). Nothing is drawn for a word without a source.
 */
@Composable
private fun WordSourcesSection(
    record: WordLookupEntity,
    repository: LearningRecordRepository,
    graph: AppGraph?,
    showOpenSource: Boolean,
    onNotice: (String, String) -> Unit
) {
    val all by remember(repository) { repository.observeEncounters() }.collectAsStateWithLifecycle(emptyList())
    val shown = remember(all, record.lookupKey) {
        all.filter { it.lookupKey == record.lookupKey }.take(WordEncounterRules.CAP)
    }
    if (shown.isEmpty()) return
    val books by remember(graph) { graph?.database?.bookDao()?.observeAll() ?: kotlinx.coroutines.flow.flowOf<List<com.jerreader.android.data.BookEntity>>(emptyList()) }
        .collectAsStateWithLifecycle(emptyList())
    val shelfIds = remember(books) { books.map { it.id }.toSet() }
    val first = remember(shown) {
        shown.minWithOrNull(compareBy<WordEncounterEntity> { it.firstSeenAtEpochMillis }.thenBy { it.id })
    }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val secondary = MaterialTheme.colorScheme.plainSecondary
    Column(Modifier.fillMaxWidth().testTag("word-sources"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        JerreaderEyebrow("出处")
        learningSeenLine(shown.mapNotNull { it.bookId }.distinct().size, shown.sumOf { it.seenCount })?.let {
            Text(it, style = JerreaderLearningType.subheadline, color = secondary, modifier = Modifier.testTag("word-sources-summary"))
        }
        shown.forEach { source ->
            key(source.id) {
                SwipeDeleteRow(
                    label = "删除",
                    onDelete = {
                        scope.launch {
                            try {
                                repository.deleteEncounter(source.id)
                            } catch (error: CancellationException) {
                                throw error
                            } catch (_: Exception) {
                                onNotice("无法删除出处", "请稍后重试。")
                            }
                        }
                    }
                ) {
                    WordSourceRow(
                        record = record,
                        source = source,
                        isFirst = source.id == first?.id,
                        graph = graph,
                        canOpen = showOpenSource && graph != null && source.bookId != null &&
                            notebookCanOpen(source.bookId, source.locatorJson, shelfIds, source.pageIndex),
                        onOpen = {
                            val id = source.bookId
                            if (graph != null && id != null) {
                                scope.launch {
                                    if (!openLearningSource(context, graph, id, source.locatorJson, source.regionJson, source.pageIndex)) {
                                        onNotice("无法打开", "这本书已不在书架上。")
                                    }
                                }
                            }
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun WordSourceRow(
    record: WordLookupEntity,
    source: WordEncounterEntity,
    isFirst: Boolean,
    graph: AppGraph?,
    canOpen: Boolean,
    onOpen: () -> Unit
) {
    val palette = jerreaderPalette
    val secondary = MaterialTheme.colorScheme.plainSecondary
    val date = remember(source.lastSeenAtEpochMillis) {
        DateFormat.getDateInstance(DateFormat.MEDIUM, Locale.SIMPLIFIED_CHINESE).format(Date(source.lastSeenAtEpochMillis))
    }
    val caption = source.bookTitle?.takeIf(String::isNotBlank)?.let { "《$it》 · $date" } ?: date
    Column(
        Modifier
            .fillMaxWidth()
            .background(palette.mutedSurface, RoundedCornerShape(JerreaderRadius.control))
            .padding(12.dp)
            .testTag("word-source-${source.id}"),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        val crop = source.cropFileName
        val sentence = source.sentence
        if (crop != null && graph != null) {
            LearningCropImage(graph, crop, modifier = Modifier.testTag("word-source-crop"), maxHeight = 180.dp)
            if (sentence != null) {
                Text(sentence, style = JerreaderLearningType.subheadline.copy(fontFamily = jerreaderSerifFamily(sentence)))
            }
        } else if (sentence != null) {
            Text(
                text = learningHighlighted(sentence, source.surface, record.surfaceForm, tint = palette.accent),
                modifier = Modifier.fillMaxWidth().jerreaderQuoteBar(palette.accent.copy(alpha = 0.35f)),
                style = JerreaderLearningType.body.copy(fontFamily = jerreaderSerifFamily(sentence))
            )
        }
        SourceFooter(
            caption = {
                Text(
                    text = caption,
                    style = JerreaderLearningType.caption,
                    color = secondary,
                    maxLines = 2,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                )
            },
            chips = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (isFirst) JerreaderLearningChip("初见", tint = palette.gold)
                    if (source.isSoundEffect) JerreaderLearningChip("拟声词", tint = palette.secondaryText)
                }
            },
            open = {
                if (canOpen) {
                    NotebookOutlineButton(
                        text = "回到原文",
                        onClick = onOpen,
                        modifier = Modifier.testTag("word-source-open-${source.id}"),
                        minHeight = 34.dp,
                        compact = true
                    )
                }
            }
        )
    }
}

/**
 * The line under a source: 《书名》 · 日期, its chips (初见, 拟声词) and 回到原文 on one line when they fit,
 * otherwise the caption on a line of its own (up to two lines) with the chips and the button below it, as iOS's
 * `ViewThatFits` does. With large text the single line used to cut the title and drop the date entirely.
 */
@Composable
private fun SourceFooter(
    caption: @Composable () -> Unit,
    chips: @Composable () -> Unit,
    open: @Composable () -> Unit
) {
    androidx.compose.ui.layout.Layout(
        contents = listOf(caption, chips, open),
        modifier = Modifier.fillMaxWidth()
    ) { (captionPart, chipsPart, openPart), constraints ->
        val gap = 6.dp.roundToPx()
        val rowGap = 8.dp.roundToPx()
        val width = constraints.maxWidth
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val chipRow = chipsPart.firstOrNull()?.measure(loose.copy(maxWidth = width))
        val chipsWidth = chipRow?.width?.takeIf { it > 0 } ?: 0
        val openPlaceable = openPart.firstOrNull()?.measure(loose.copy(maxWidth = width))
        val openWidth = openPlaceable?.width ?: 0
        val captionMeasurable = captionPart.first()
        val captionWanted = captionMeasurable.maxIntrinsicWidth(constraints.maxHeight)
        val actions = chipsWidth + (if (chipsWidth > 0 && openWidth > 0) gap else 0) + openWidth
        val oneLine = captionWanted + (if (actions > 0) gap else 0) + actions <= width
        if (oneLine) {
            val captionPlaceable = captionMeasurable.measure(loose.copy(maxWidth = width - actions - (if (actions > 0) gap else 0)))
            val height = maxOf(captionPlaceable.height, chipRow?.height ?: 0, openPlaceable?.height ?: 0)
            layout(width, height) {
                captionPlaceable.placeRelative(0, (height - captionPlaceable.height) / 2)
                chipRow?.placeRelative(captionPlaceable.width + gap, (height - chipRow.height) / 2)
                openPlaceable?.placeRelative(width - openWidth, (height - openPlaceable.height) / 2)
            }
        } else {
            val captionPlaceable = captionMeasurable.measure(loose.copy(maxWidth = width))
            // Chips and the button share the second line when they fit beside each other; else the button goes
            // to a third line, still at the trailing edge.
            val shareLine = actions <= width
            val secondHeight = if (shareLine) maxOf(chipRow?.height ?: 0, openPlaceable?.height ?: 0) else (chipRow?.height ?: 0)
            val thirdHeight = if (shareLine) 0 else (openPlaceable?.height ?: 0)
            val secondTop = captionPlaceable.height + if (secondHeight > 0) rowGap else 0
            val thirdTop = secondTop + secondHeight + if (thirdHeight > 0) rowGap else 0
            val height = thirdTop + thirdHeight
            layout(width, height) {
                captionPlaceable.placeRelative(0, 0)
                chipRow?.placeRelative(0, secondTop + (secondHeight - chipRow.height) / 2)
                if (shareLine) openPlaceable?.placeRelative(width - openWidth, secondTop + (secondHeight - openPlaceable.height) / 2)
                else openPlaceable?.placeRelative(width - openWidth, thirdTop)
            }
        }
    }
}

/** A row that slides left to show 删除 (iOS `learningSwipeDelete`); the delete runs when the slide completes. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SwipeDeleteRow(label: String, onDelete: () -> Unit, content: @Composable () -> Unit) {
    val latest by rememberUpdatedState(onDelete)
    val state = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            if (value == SwipeToDismissBoxValue.EndToStart) {
                latest()
                true
            } else {
                false
            }
        }
    )
    SwipeToDismissBox(
        state = state,
        enableDismissFromStartToEnd = false,
        backgroundContent = {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(jerreaderPalette.vermilion, RoundedCornerShape(JerreaderRadius.control))
                    .padding(end = 20.dp),
                contentAlignment = Alignment.CenterEnd
            ) {
                Text(label, style = JerreaderLearningType.subheadline.copy(fontWeight = FontWeight.SemiBold), color = Color.White)
            }
        }
    ) {
        content()
    }
}
