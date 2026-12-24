package com.jerreader.android.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.Crossfade
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jerreader.android.AppGraph
import com.jerreader.android.data.TranslationFavoriteEntity
import com.jerreader.android.data.WordLookupEntity
import com.jerreader.android.learning.LearningRecordRepository
import com.jerreader.android.translation.AIProviderSettings
import com.jerreader.android.translation.StandaloneTranslationOverride
import com.jerreader.android.translation.StandaloneWordLookupSession
import com.jerreader.android.translation.TranslationToolSession
import com.jerreader.android.translation.runCatchingActive
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.lexical.WordExplanation
import com.jerreader.shared.translation.ContextExplanationRequest
import com.jerreader.shared.translation.ContextExplanationService
import com.jerreader.shared.translation.StandaloneLexicalLookupPolicy
import com.jerreader.shared.translation.StandaloneTranslationInput
import com.jerreader.shared.translation.StandaloneTranslationMode
import com.jerreader.shared.translation.StandaloneTranslationRequestPolicy
import com.jerreader.shared.translation.TranslationProviderMode
import com.jerreader.shared.translation.TranslationRequest
import com.jerreader.shared.translation.TranslationResult
import com.jerreader.shared.translation.TranslationSourceChoice
import com.jerreader.shared.translation.textCharacterCount
import com.jerreader.shared.ui.JerreaderCacheChip
import com.jerreader.shared.ui.JerreaderCollectionControls
import com.jerreader.shared.ui.JerreaderCountBadge
import com.jerreader.shared.ui.JerreaderEmptyState
import com.jerreader.shared.ui.JerreaderErrorCard
import com.jerreader.shared.ui.JerreaderFuriganaToggle
import com.jerreader.shared.ui.JerreaderGlyph
import com.jerreader.shared.ui.JerreaderIcon
import com.jerreader.shared.ui.JerreaderInlineAction
import com.jerreader.shared.ui.JerreaderInlineMenu
import com.jerreader.shared.ui.JerreaderLanguageBar
import com.jerreader.shared.ui.JerreaderLearningDayHeading
import com.jerreader.shared.ui.JerreaderLearningLegend
import com.jerreader.shared.ui.JerreaderLearningListHeading
import com.jerreader.shared.ui.JerreaderLearningMotion
import com.jerreader.shared.ui.JerreaderLearningSectionHeading
import com.jerreader.shared.ui.JerreaderLearningType
import com.jerreader.shared.ui.JerreaderMenuField
import com.jerreader.shared.ui.JerreaderNavigationBar
import com.jerreader.shared.ui.JerreaderPillOption
import com.jerreader.shared.ui.JerreaderPillPicker
import com.jerreader.shared.ui.JerreaderRadius
import com.jerreader.shared.ui.JerreaderRecordCard
import com.jerreader.shared.ui.JerreaderRelativeTime
import com.jerreader.shared.ui.JerreaderSearchField
import com.jerreader.shared.ui.JerreaderSegmentedPicker
import com.jerreader.shared.ui.JerreaderSheetDialog
import com.jerreader.shared.ui.LocalDockClearance
import com.jerreader.shared.ui.JerreaderSwapButton
import com.jerreader.shared.ui.JerreaderToolbarIconButton
import com.jerreader.shared.ui.JerreaderTranslationFavoriteRow
import com.jerreader.shared.ui.JerreaderTranslationResultHeader
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.clip
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import com.jerreader.shared.ui.glassSurface
import com.jerreader.shared.ui.GlassRole
import com.jerreader.shared.ui.LocalJerreaderReduceMotion
import com.jerreader.shared.ui.LocalJerreaderBackdropGlow
import com.jerreader.shared.ui.storeTexture
import com.jerreader.shared.ui.JerreaderWordRecordRow
import com.jerreader.shared.ui.StoreLintel
import com.jerreader.shared.ui.StoreTitle
import com.jerreader.shared.ui.jerreaderCanvasBackground
import com.jerreader.shared.ui.jerreaderPalette
import com.jerreader.shared.ui.jerreaderTabularDigits
import com.jerreader.shared.ui.plainSecondary
import com.jerreader.shared.ui.plainTertiary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.max
import kotlin.math.min

/**
 * The iOS learning hub's four pages (2.7.0): 今天｜词句本｜练习｜翻译. Manual lookup is no longer its
 * own tab, it is the word mode of the translate page, so one entry point both translates a term and
 * shows its dictionary entry. The old 历史 page is a filter of 词句本.
 */
private enum class LearningTab(val title: String) {
    TODAY("今天"),
    NOTEBOOK("词句本"),
    PRACTICE("练习"),
    TRANSLATE("翻译")
}

/** iOS stops the section bar's type at xLarge, so the bar stays 72 tall. */
private const val LEARNING_BAR_FONT_SCALE_CAP = 1.15f

/**
 * The learning hub (2.7.0): 今天｜词句本｜练习｜翻译.
 *
 * [initialSection] "translate" opens 翻译, anything else 今天. [initialWordKey] (the reader's 上次见)
 * opens 词句本 with that word's detail; that detail has no 回到原文, as the reader is already
 * open under it. [onGoLibrary] is 今天's 去书架.
 */
@Composable
fun LearningScreen(
    graph: AppGraph,
    initialSection: String = "practice",
    initialWordKey: String? = null,
    /** The 复习提醒 notification's tap (2.10.0): opens the review of due words at once. */
    openReview: Boolean = false,
    onGoLibrary: () -> Unit = {},
    bottomBar: @Composable () -> Unit
) {
    com.jerreader.shared.ui.DockPage(bottomBar) { reserve ->
        LearningContent(graph, initialSection, initialWordKey, openReview, onGoLibrary, reserve)
    }
}

@Composable
private fun LearningContent(
    graph: AppGraph, initialSection: String, initialWordKey: String?, openReview: Boolean,
    onGoLibrary: () -> Unit, bottomBar: @Composable () -> Unit
) {
    // 去配置 AI (出题、讲题、AI 整理 when none is set up): the AI 大模型 panel over this page, as on iOS.
    var showAISetup by rememberSaveable { mutableStateOf(false) }
    val onOpenAISettings = { showAISetup = true }
    if (showAISetup) AIModelsPanel(graph) { showAISetup = false }
    val sectionStates = rememberSaveableStateHolder()
    var studyTool by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedSentence by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedWordKey by rememberSaveable { mutableStateOf(initialWordKey) }
    var detailFromReader by rememberSaveable { mutableStateOf(initialWordKey != null) }
    // The review screen being shown, as the pieces of its request (all null: none).
    var reviewMode by rememberSaveable { mutableStateOf<String?>(if (openReview) ReviewMode.WORDS.name else null) }
    var manualGroup by remember { mutableStateOf<List<com.jerreader.shared.learning.ReviewCandidate>?>(null) }
    var reviewBookId by rememberSaveable { mutableStateOf<String?>(null) }
    var reviewBookTitle by rememberSaveable { mutableStateOf<String?>(null) }
    var reviewIntro by rememberSaveable { mutableStateOf(false) }
    var historySet by rememberSaveable { mutableStateOf<String?>(null) }
    var quizAutoStart by rememberSaveable { mutableStateOf(false) }
    val toolTitles = linkedMapOf("pick" to "自己选", "history" to "练习记录", "cloze" to "原句挖空", "growth" to "阅读成长报告", "quiz" to "AI 出题",
        "suggestions" to "整理结果")
    // iOS QuizSessionView: the bar title of a quiz in play is its position ("第 1 / 3 题"); null elsewhere.
    var quizPlayTitle by remember { mutableStateOf<String?>(null) }
    var tab by rememberSaveable {
        mutableStateOf(
            when {
                initialWordKey != null -> LearningTab.NOTEBOOK
                initialSection == "translate" -> LearningTab.TRANSLATE
                else -> LearningTab.TODAY
            }
        )
    }
    fun openWord(key: String) {
        selectedWordKey = key
        detailFromReader = false
    }
    fun closeWord() {
        selectedWordKey = null
        detailFromReader = false
    }
    fun openReview(mode: ReviewMode, bookId: String?, bookTitle: String?, showsIntro: Boolean) {
        manualGroup = null
        reviewMode = mode.name
        reviewBookId = bookId
        reviewBookTitle = bookTitle
        reviewIntro = showsIntro
    }
    BackHandler(enabled = studyTool != null || selectedWordKey != null || reviewMode != null) {
        when {
            selectedWordKey != null -> closeWord()
            reviewMode != null -> reviewMode = null
            studyTool == "cloze" && selectedSentence != null -> selectedSentence = null
            else -> studyTool = null
        }
    }
    val words by remember(graph) { graph.learningRecords.observeWords() }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val translationFavorites by remember(graph) { graph.learningRecords.observeTranslationFavorites() }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    // Decoding every review history is kept off the main thread, as the review screen does.
    val confusion by produceState<com.jerreader.shared.learning.ReadingConfusionMap?>(null, words) {
        value = withContext(Dispatchers.Default) {
            com.jerreader.shared.learning.ReadingConfusionMapPolicy.build(
                com.jerreader.android.learning.ReadingErrorSignals.from(words)
            )
        }
    }
    // 练习's two review rows say what is due; only worked out while that page is the one shown.
    val tick = learningClock()
    val reviewCounts by produceState<LearningRecordRepository.ReviewCounts?>(null, words, translationFavorites, tab, tick) {
        if (tab == LearningTab.PRACTICE) {
            value = withContext(Dispatchers.Default) { graph.learningRecords.reviewCounts() }
        }
    }
    // 每天第一次打开学习页：按主动度排整理、备题（函数内部自己去重；没同意、没内容时什么也不排）.
    LaunchedEffect(graph) { runCatching { graph.learningAutomation.onLearningPageOpened() } }
    val focusManager = LocalFocusManager.current
    val shownWordKey = selectedWordKey
    val dock = com.jerreader.shared.ui.LocalHomeDock.current
    androidx.compose.runtime.DisposableEffect(dock, reviewMode != null) {
        dock?.reviewing = reviewMode != null
        if (reviewMode != null) dock?.reset()
        onDispose { dock?.reviewing = false }
    }
    val shownReviewMode = reviewMode
    if (studyTool == "guide") {
        androidx.activity.compose.BackHandler { studyTool = null }
        com.jerreader.shared.ui.AppGuideScreen(onBack = { studyTool = null }, learning = true, bottomBar = bottomBar)
        return
    }
    if (studyTool == "settings") {
        androidx.activity.compose.BackHandler { studyTool = null }
        LearningAISettingsPage(graph, backTitle = "学习", onBack = { studyTool = null }, bottomBar = bottomBar,
            aiModels = { close ->
                AIModelsScreen(store = graph.translationSettings,
                    requests = remember(graph) { AIProviderRequests.live(graph.configuredTranslationService) },
                    backTitle = "学习与 AI", onBack = close, bottomBar = bottomBar)
            })
        return
    }
    Scaffold(
        // The hub and its tools sit on the canvas, as on iOS.
        modifier = Modifier.jerreaderCanvasBackground(),
        containerColor = Color.Transparent,
        topBar = {
            if (shownWordKey != null) {
                JerreaderNavigationBar("词条详情", "学习", { closeWord() })
            } else if (shownReviewMode != null) {
                JerreaderNavigationBar(
                    title = reviewScreenTitle(shownReviewMode, reviewBookTitle),
                    backTitle = "学习",
                    onBack = { reviewMode = null }
                )
            } else if (studyTool != null) {
                JerreaderNavigationBar(
                    title = if (studyTool == "cloze" && selectedSentence != null) "原句自测"
                        else if (studyTool == "quiz" && quizPlayTitle != null) quizPlayTitle.orEmpty()
                        else toolTitles[studyTool].orEmpty(),
                    backTitle = if (studyTool == "cloze" && selectedSentence != null) "原句挖空" else "学习",
                    onBack = { if (studyTool == "cloze" && selectedSentence != null) selectedSentence = null else studyTool = null })
            } else StoreLintel(StoreTitle.LEARNING)
        },
        bottomBar = bottomBar
    ) { padding ->
        if (shownWordKey != null) {
            Box(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding())) {
                val selected = words.firstOrNull { it.lookupKey == shownWordKey }
                if (selected != null) WordRecordDetailScreen(
                    record = selected,
                    repository = graph.learningRecords,
                    graph = graph,
                    showOpenSource = !detailFromReader,
                    onFavorite = { favorite ->
                        graph.learningRecords.setWordFavorite(selected.lookupKey, favorite)
                        if (!favorite && !selected.isInHistory) closeWord()
                    }
                ) else JerreaderEmptyState("这个词已不在词句本里", "", JerreaderIcon.QUESTION)
            }
        } else if (shownReviewMode != null) {
            Box(Modifier.fillMaxSize().padding(padding)) {
                val mode = ReviewMode.entries.firstOrNull { it.name == shownReviewMode } ?: ReviewMode.MIXED
                // A new request (another book, another scope) starts a fresh session.
                androidx.compose.runtime.key(shownReviewMode, reviewBookId, reviewIntro) {
                    ReviewSessionScreen(
                        graph = graph,
                        mode = mode,
                        bookId = reviewBookId,
                        bookTitle = reviewBookTitle,
                        showsIntro = reviewIntro, selection = manualGroup
                    )
                }
            }
        } else if (studyTool != null) {
            Box(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding(),
                bottom = if (studyTool == "pick") padding.calculateBottomPadding() else 0.dp)) {
                when (studyTool) {
                    "pick" -> ReviewPickerScreen(graph) { book, entries ->
                        openReview(ReviewMode.MIXED, book, null, false)
                        manualGroup = entries
                    }
                    "cloze" -> SentencePracticeScreen(translationFavorites, graph.learningRecords, selectedSentence) { selectedSentence = it }
                    "growth" -> ReadingGrowthScreen(graph)
                    "suggestions" -> LearningSuggestionsScreen(graph)
                    "history" -> QuizHistory(graph) { id ->
                        historySet = id
                        quizAutoStart = false
                        studyTool = "quiz"
                    }
                    "quiz" -> LearningQuizScreen(
                        initialSet = historySet,
                        graph = graph,
                        autoStartPrepared = quizAutoStart,
                        onOpenAISettings = onOpenAISettings,
                        onClose = { studyTool = null; historySet = null },
                        onReview = { openReview(ReviewMode.MIXED, null, null, false) },
                        onPlayTitle = { quizPlayTitle = it }
                    )
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = padding.calculateTopPadding(),
                        bottom = if (tab == LearningTab.TRANSLATE) padding.calculateBottomPadding() else 0.dp)
                    // The translate page pads itself for the keyboard only by what
                    // the tab bar does not already cover.
                    .consumeWindowInsets(padding)
            ) {
                LearningSectionBar(
                    selected = tab,
                    onSelect = {
                        if (it != tab) {
                            // iOS dismisses the keyboard before the section changes.
                            focusManager.clearFocus()
                            tab = it
                            studyTool = null
                        }
                    }
                )
                // The new section fades in and grows from 98.8% at its top edge
                // with the state-change spring, as the iOS section transition.
                AnimatedContent(
                    targetState = tab,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    transitionSpec = {
                        val origin = TransformOrigin(0.5f, 0f)
                        (fadeIn(JerreaderLearningMotion.stateChange()) +
                            scaleIn(JerreaderLearningMotion.stateChange(), initialScale = 0.988f, transformOrigin = origin))
                            .togetherWith(
                                fadeOut(JerreaderLearningMotion.stateChange()) +
                                    scaleOut(JerreaderLearningMotion.stateChange(), targetScale = 0.988f, transformOrigin = origin)
                            )
                            .using(SizeTransform(clip = false))
                    },
                    label = "learning-section"
                ) { section ->
                    sectionStates.SaveableStateProvider(section.name) {
                        when (section) {
                            LearningTab.TODAY -> LearningTodayScreen(
                                graph = graph,
                                onStartReview = { bookId, bookTitle -> openReview(ReviewMode.MIXED, bookId, bookTitle, false) },
                                onOpenWord = { openWord(it) },
                                onOpenNotebook = {
                                    focusManager.clearFocus()
                                    tab = LearningTab.NOTEBOOK
                                },
                                onGoLibrary = onGoLibrary,
                                onGuide = { studyTool = "guide" },
                                onPickReview = { studyTool = "pick" },
                                onOpenQuiz = { id -> historySet = id; quizAutoStart = false; studyTool = "quiz" },
                                onOpenPractice = { tab = LearningTab.PRACTICE },
                                onOpenGrowth = { studyTool = "growth" },
                                onOpenSettings = { studyTool = "settings" },
                                onOpenSuggestions = { studyTool = "suggestions" },
                                onOpenAISettings = onOpenAISettings
                            )
                            LearningTab.NOTEBOOK -> LearningNotebookScreen(
                                graph = graph,
                                onOpenWord = { openWord(it) },
                                onStartReview = { bookId, bookTitle -> openReview(ReviewMode.MIXED, bookId, bookTitle, false) }
                            )
                            LearningTab.PRACTICE -> LearningPracticeScreen(
                                graph = graph,
                                counts = reviewCounts,
                                confusion = confusion,
                                favorites = words.filter { it.isFavorite }.map { it.lookupKey }.toSet(),
                                openWord = { openWord(it) },
                                onGuide = { studyTool = "guide" },
                                onOpen = { tool ->
                                    when (tool) {
                                        LearningPracticeTool.REVIEW_WORDS -> openReview(ReviewMode.WORDS, null, null, true)
                                        LearningPracticeTool.REVIEW_SENTENCES -> openReview(ReviewMode.SENTENCES, null, null, true)
                                        LearningPracticeTool.CLOZE -> studyTool = "cloze"
                                        LearningPracticeTool.GROWTH -> studyTool = "growth"
                                        LearningPracticeTool.HISTORY -> studyTool = "history"
                                        LearningPracticeTool.QUIZ -> { historySet = null; quizAutoStart = false; studyTool = "quiz" }
                                    }
                                }
                            )
                            LearningTab.TRANSLATE -> {
                                // As on iOS: the hint shows whenever the active AI
                                // provider is the ChatGPT plan, signed in or not.
                                val aiProviders by graph.translationSettings.aiProviders.collectAsStateWithLifecycle()
                                TranslationTool(
                                    graph,
                                    showsChatGPTPlanIndicator = aiProviders.active.kind.usesAccountSignIn
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The AI 大模型 pages in a large panel (iOS `showAISetup`). The pages bring their own navigation bar. */
@Composable
private fun AIModelsPanel(graph: AppGraph, onClose: () -> Unit) {
    JerreaderSheetDialog(title = "", onDismiss = onClose, allowMedium = false, actionLabel = null) {
        val requests = remember(graph) { AIProviderRequests.live(graph.configuredTranslationService) }
        CompositionLocalProvider(LocalDockClearance provides 0.dp) {
            Box(Modifier.fillMaxSize().consumeWindowInsets(WindowInsets.statusBars)) {
                AIModelsScreen(store = graph.translationSettings, requests = requests, backTitle = "学习", onBack = onClose)
            }
        }
    }
}

/** 「已配置 AI」, worked out again when a provider or its key changes, so the panel's result shows at once. */
@Composable
internal fun rememberAIConfigured(graph: AppGraph): Boolean {
    val providers by graph.translationSettings.aiProviders.collectAsStateWithLifecycle()
    val keyed by graph.translationSettings.keyedProviderIDs.collectAsStateWithLifecycle()
    val preferences by graph.translationSettings.preferences.collectAsStateWithLifecycle()
    return remember(graph, providers, keyed, preferences) {
        runCatching { graph.translationSettings.isAIFeatureConfigured() }.getOrDefault(false)
    }
}

/** The navigation bar title of a review screen: 复习, 词语复习, 句子与台词复习, or 练这本 for one book. */
private fun reviewScreenTitle(modeName: String, bookTitle: String?): String {
    if (bookTitle != null) return "练这本"
    return when (ReviewMode.entries.firstOrNull { it.name == modeName } ?: ReviewMode.MIXED) {
        ReviewMode.MIXED -> "复习"
        ReviewMode.WORDS -> "词语复习"
        ReviewMode.SENTENCES -> "句子与台词复习"
    }
}

/**
 * The iOS hub's section bar: a stacked pill picker (min 44) padded h20, top 8,
 * bottom 12, at most 680 wide, over a 0.5 `line` hairline. Its type stops
 * growing at about xLarge, so the bar keeps one height.
 */
@Composable
private fun LearningSectionBar(
    selected: LearningTab,
    onSelect: (LearningTab) -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val capped = remember(density) { Density(density.density, min(density.fontScale, LEARNING_BAR_FONT_SCALE_CAP)) }
    CompositionLocalProvider(LocalDensity provides capped) {
        Box(modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            JerreaderPillPicker(
                options = listOf(
                    JerreaderPillOption(LearningTab.TODAY, LearningTab.TODAY.title, JerreaderIcon.SUN_MAX),
                    JerreaderPillOption(LearningTab.NOTEBOOK, LearningTab.NOTEBOOK.title, JerreaderIcon.BOOKMARK_FILLED),
                    JerreaderPillOption(LearningTab.PRACTICE, LearningTab.PRACTICE.title, JerreaderIcon.REVIEW),
                    JerreaderPillOption(LearningTab.TRANSLATE, LearningTab.TRANSLATE.title, JerreaderIcon.SPEECH_BUBBLE)
                ),
                selected = selected,
                onSelect = onSelect,
                modifier = Modifier
                    .widthIn(max = 680.dp)
                    .fillMaxWidth()
                    .padding(start = 20.dp, top = 8.dp, end = 20.dp, bottom = 12.dp),
                stacked = false,
                minHeight = 36.dp,
                glass = true
            )
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(0.5.dp)
                    .background(jerreaderPalette.line)
            )
        }
    }
}

/**
 * The standalone translator, ported from the iOS `TranslateToolView`. It owns
 * its direction, mode and provider so experimenting here never rewrites the
 * settings the reader uses, and word mode follows a successful translation with
 * a real dictionary entry instead of leaving the user to look the word up again.
 *
 * [showsChatGPTPlanIndicator]: true while the active AI provider is the ChatGPT
 * plan (`providers.active.kind.usesAccountSignIn`). The result header then shows
 * the plan indicator whenever this page translates with AI 大模型, as on iOS.
 */
@Composable
private fun TranslationTool(graph: AppGraph, showsChatGPTPlanIndicator: Boolean = false) {
    val interfacePreferences by graph.appSettings.preferences.collectAsStateWithLifecycle()
    val preferences by graph.translationSettings.preferences.collectAsStateWithLifecycle()
    var mode by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(StandaloneTranslationMode.SENTENCE) }
    var providerMode by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(preferences.providerMode) }
    var sourceChoice by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(preferences.sourceChoice) }
    var targetLanguage by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(preferences.targetLanguage) }
    var input by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    val inputCharacterCount = remember(input) { textCharacterCount(input.trim()) }
    var result by remember { mutableStateOf<TranslationResult?>(null) }
    var translatedSourceText by remember { mutableStateOf<String?>(null) }
    var explanation by remember { mutableStateOf<WordExplanation?>(null) }
    var dictionaryNote by remember { mutableStateOf<String?>(null) }
    var dictionaryLoading by remember { mutableStateOf(false) }
    var dictionaryInput by remember { mutableStateOf<StandaloneTranslationInput?>(null) }
    var analysis by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var analyzing by remember { mutableStateOf(false) }
    var savedFavorite by remember { mutableStateOf(false) }
    var addedToVocabulary by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val session = remember(scope) { TranslationToolSession(scope) }
    val wordLookupSession = remember(scope, graph) {
        StandaloneWordLookupSession(scope, graph.localLexicalLookupService,
            record = { graph.learningRecords.recordLookup(it) },
            onlineDictionary = graph.lexicalLookupService)
    }
    val context = LocalContext.current

    val runWordLookup: (StandaloneTranslationInput, Boolean) -> Unit = { prepared, online ->
        dictionaryInput = prepared
        dictionaryNote = null
        dictionaryLoading = true
        wordLookupSession.start(prepared, available = explanation, online = online,
            onFound = { explanation = it },
            onIssue = { dictionaryNote = it },
            onFinished = { dictionaryLoading = false })
    }

    val clearOutput = {
        session.invalidate()
        wordLookupSession.invalidate()
        dictionaryLoading = false
        dictionaryInput = null
        loading = false
        analyzing = false
        result = null
        translatedSourceText = null
        explanation = null
        dictionaryNote = null
        analysis = null
        savedFavorite = false
        addedToVocabulary = false
        copied = false
        status = null
    }

    val runTranslation: () -> Unit = {
        clearOutput()
        session.launch(
            timeoutMillis = 30_000,
            onTimeout = {
                status = if (providerMode == TranslationProviderMode.ON_DEVICE) {
                    "本机翻译等待超时，请检查离线语言包后重试。"
                } else {
                    "翻译等待超时，请检查网络后重试。"
                }
            },
            onFinished = { loading = false }
        ) {
            loading = true
            val prepared = runCatchingActive {
                StandaloneTranslationRequestPolicy.makeInput(
                    text = input,
                    sourceChoice = sourceChoice,
                    targetLanguage = targetLanguage,
                    mode = mode
                )
            }.getOrElse { error ->
                status = error.message ?: "请检查输入后重试。"
                return@launch
            }
            runCatchingActive {
                if (providerMode == TranslationProviderMode.ON_DEVICE &&
                    prepared.mode == StandaloneTranslationMode.WORD &&
                    prepared.sourceLanguage == LanguageCode.CHINESE_SIMPLIFIED &&
                    prepared.targetLanguage == LanguageCode.JAPANESE) {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        graph.offlineDictionary.japaneseChinese.chinese(prepared.text)
                    }?.let {
                        return@runCatchingActive TranslationResult(it, prepared.sourceLanguage, prepared.targetLanguage, "中日词典 · 离线")
                    }
                }
                if (providerMode == TranslationProviderMode.ON_DEVICE &&
                    prepared.mode == StandaloneTranslationMode.WORD &&
                    prepared.sourceLanguage != LanguageCode.CHINESE_SIMPLIFIED &&
                    prepared.targetLanguage == LanguageCode.CHINESE_SIMPLIFIED) {
                    val local = try { graph.offlineDictionary.lookup(prepared.text, null, prepared.sourceLanguage, emptyList()) }
                    catch (_: com.jerreader.shared.lexical.LexicalLookupFailure.ResultNotFound) { null }
                    if (local != null) {
                        explanation = local
                        // One sense a line and iOS's source labels (2.2.3, iOS `TranslateToolView`).
                        return@runCatchingActive TranslationResult(local.definitions.joinToString("\n"), prepared.sourceLanguage,
                            LanguageCode.CHINESE_SIMPLIFIED, if (prepared.sourceLanguage == LanguageCode.JAPANESE) "中日词典 · 离线" else "ECDICT 离线词库")
                    }
                }
                graph.cachedTranslationService.translate(
                    TranslationRequest(
                        text = prepared.text,
                        sourceLanguage = prepared.sourceLanguage,
                        targetLanguage = prepared.targetLanguage
                    ),
                    StandaloneTranslationOverride(
                        providerMode = providerMode,
                        promptTemplate = mode.promptTemplate(
                            preferences.translationPromptTemplate
                        )
                    )
                )
            }.onSuccess { translated ->
                savedFavorite = runCatchingActive {
                    graph.learningRecords.isTranslationFavorited(prepared.text, translated)
                }.getOrDefault(false)
                result = translated
                translatedSourceText = prepared.text
                loading = false
                if (StandaloneLexicalLookupPolicy.supports(
                        prepared.mode,
                        prepared.sourceLanguage
                    )
                ) {
                    runWordLookup(prepared, false)
                }
            }.onFailure { status = it.message ?: "翻译没有完成，请稍后重试。" }
        }
    }

    val providers by graph.translationSettings.aiProviders.collectAsStateWithLifecycle()
    val wordMode = mode == StandaloneTranslationMode.WORD
    val haptics = LocalHapticFeedback.current
    val providerOptions = listOf(
        TranslationProviderMode.ON_DEVICE to "本机翻译",
        TranslationProviderMode.DIRECT_API to "AI 大模型",
        TranslationProviderMode.BACKEND_PROXY to "AI 代理"
    )
    val translated = result
    val output = when {
        loading -> TranslationOutput.Loading
        translated != null -> TranslationOutput.Shown(translated, translatedSourceText)
        else -> TranslationOutput.Placeholder
    }

    LearningTypography {
    val palette = jerreaderPalette
    val secondary = MaterialTheme.colorScheme.plainSecondary
    val noteStyle = JerreaderLearningType.caption
    val noteLine = with(LocalDensity.current) { noteStyle.lineHeight.toDp() }
    val resultLeast = if (wordMode) 104.dp else 126.dp
    val reducedMotion = LocalJerreaderReduceMotion.current
    val outer = palette.store.radii.translateOuter.dp
    val inner = palette.store.radii.translateInner.dp
    val sheetShape = RoundedCornerShape(outer, outer, inner, inner)
    val lowerShape = RoundedCornerShape(inner, inner, outer, outer)
    var turnTarget by remember { mutableStateOf(0f) }
    var turningText by remember { mutableStateOf("") }
    val turn = remember { Animatable(0f) }
    val sweep = remember { Animatable(1f) }
    LaunchedEffect(turnTarget, reducedMotion) {
        if (reducedMotion || turnTarget == 0f) turn.snapTo(turnTarget)
        else turn.animateTo(turnTarget, tween(620, easing = CubicBezierEasing(.45f, .05f, .2f, 1f)))
    }
    LaunchedEffect(translated, reducedMotion) {
        if (translated != null && !reducedMotion) {
            sweep.snapTo(0f)
            sweep.animateTo(1f, tween(460))
        } else sweep.snapTo(1f)
    }

    // The page fills the room between the section bar and the tab bar
    // exactly, as on iOS: the result card takes whatever height is left over,
    // and a long result or dictionary entry scrolls inside it, so the page
    // itself never moves. With the keyboard up, large text or a short screen
    // it scrolls as usual.
    OneScreenPage(
        tag = "standalone-translation-page",
        modifier = Modifier.imePadding(),
        horizontalPadding = 20.dp
    ) {
        Spacer(Modifier.height(12.dp))

        // Mode and service sit above the cards on iOS.
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            JerreaderSegmentedPicker(
                options = StandaloneTranslationMode.entries.map { it to it.title },
                selected = mode,
                onSelect = {
                    if (it != mode) {
                        mode = it
                        clearOutput()
                    }
                }
            )
            JerreaderMenuField(
                label = "服务",
                icon = providerSymbol(providerMode),
                options = providerOptions,
                selected = providerMode,
                onSelect = {
                    if (it != providerMode) {
                        providerMode = it
                        clearOutput()
                    }
                },
                accessibilityLabel = "翻译服务：" + providerOptions.first { it.first == providerMode }.second
            )
        }

        // Three paper cards 8 apart: languages, input, result.
        JerreaderLanguageBar(Modifier.padding(top = 12.dp)) {
            JerreaderInlineMenu(
                options = TranslationSourceChoice.entries.map { it to sourceChoiceName(it) },
                selected = sourceChoice,
                onSelect = {
                    sourceChoice = it
                    clearOutput()
                },
                modifier = Modifier.weight(1f),
                accessibilityLabel = "原文语言：${sourceChoiceName(sourceChoice)}"
            )
            Text("→", color = secondary)
            JerreaderInlineMenu(
                options = LanguageCode.entries.map { it to languageName(it) },
                selected = targetLanguage,
                onSelect = {
                    targetLanguage = it
                    clearOutput()
                },
                modifier = Modifier.weight(1f),
                accessibilityLabel = "译文语言：${languageName(targetLanguage)}"
            )
        }

        Column(Modifier.padding(top = 6.dp).stretch(110.dp).fillMaxWidth().clip(sheetShape)
            .background(palette.store.homePaper)
            .then(if (LocalJerreaderBackdropGlow.current) Modifier.storeTexture("paper", .24f) else Modifier)
            .drawWithContent {
                drawContent()
                if (sweep.value < 1f) {
                    val x = (sweep.value * 1.38f - .38f) * size.width
                    drawRect(androidx.compose.ui.graphics.Brush.horizontalGradient(
                        listOf(Color.Transparent, palette.accent.copy(alpha = .14f), Color.Transparent), x, x + size.width * .38f))
                }
            }) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .heightIn(min = if (wordMode) 62.dp else 86.dp)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(Modifier.fillMaxWidth().weight(1f)) {
                    if (input.isEmpty()) {
                        Text(
                            mode.placeholder,
                            style = JerreaderLearningType.body,
                            color = palette.store.placeholder
                        )
                    }
                    BasicTextField(
                        value = input,
                        onValueChange = {
                            if (input != it) {
                                input = it
                                clearOutput()
                            }
                        },
                        // The field covers the whole area, so a tap on its
                        // empty part starts typing too.
                        modifier = Modifier.fillMaxSize(),
                        textStyle = JerreaderLearningType.body.copy(color = MaterialTheme.colorScheme.onSurface),
                        cursorBrush = SolidColor(palette.accent),
                        singleLine = wordMode,
                        maxLines = if (wordMode) 1 else 10,
                        minLines = if (wordMode) 1 else 3
                    )
                }

            }
        }

        InputFooter(Modifier.fillMaxWidth().drawWithContent {
            val half = size.height / 2
            drawRect(palette.store.homePaper, size = androidx.compose.ui.geometry.Size(size.width, half + 1))
            drawRect(palette.store.homePaper.copy(alpha = .74f), topLeft = androidx.compose.ui.geometry.Offset(0f, half),
                size = androidx.compose.ui.geometry.Size(size.width, half))
            drawContent()
        }.padding(horizontal = 8.dp)
            .glassSurface(RoundedCornerShape(palette.store.radii.translateBar.dp), GlassRole.Track, palette.store.homePaper)
            .padding(7.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            JerreaderSwapButton(
                enabled = sourceChoice.language != null,
                onClick = onClick@{
                    val previousSource = sourceChoice.language ?: return@onClick
                    val next = result?.translatedText ?: input
                    clearOutput()
                    turningText = next
                    if (!reducedMotion) turnTarget += 180f
                    sourceChoice = when (targetLanguage) {
                        LanguageCode.CHINESE_SIMPLIFIED -> TranslationSourceChoice.CHINESE_SIMPLIFIED
                        LanguageCode.ENGLISH -> TranslationSourceChoice.ENGLISH
                        LanguageCode.JAPANESE -> TranslationSourceChoice.JAPANESE
                    }
                    targetLanguage = previousSource
                    input = next
                }
            )

                    Text(
                        "${inputCharacterCount} / ${groupedCount(mode.maximumCharacterCount)}",
                        style = JerreaderLearningType.caption.jerreaderTabularDigits(),
                        color = if (inputCharacterCount > mode.maximumCharacterCount) palette.vermilion else secondary
                    )
            }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (input.isNotEmpty()) {
                            LearningButton(onClick = {
                                input = ""
                                clearOutput()
                            }) { Text("清空", style = JerreaderLearningType.subheadline) }
                        }
                        // The screen's one filled accent action.
                        LearningButton(
                            onClick = runTranslation,
                            enabled = input.isNotBlank() &&
                                inputCharacterCount <= mode.maximumCharacterCount && !loading,
                            kind = LearningButtonKind.FILLED
                        ) {
                            if (loading) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(15.dp),
                                    color = palette.onAccent,
                                    strokeWidth = 2.dp
                                )
                            }
                            Text(if (loading) "翻译中" else "翻译")
                        }
                    }
                }
        Box(Modifier.fillMaxWidth().stretch().squeezes(resultLeast)) {
            Column(Modifier.fillMaxWidth()
                .glassSurface(lowerShape, GlassRole.Track, palette.store.homePaper, opacity = .74f).clip(lowerShape)) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .heightIn(min = resultLeast)
                    .padding(top = 12.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // One line at least 28 high whichever of its parts show, so
                // nothing under it moves.
                JerreaderTranslationResultHeader(
                    languageLabel = languageName(targetLanguage),
                    modifier = Modifier.padding(horizontal = 16.dp),
                    planIndicator = {
                        if (showsChatGPTPlanIndicator && providerMode == TranslationProviderMode.DIRECT_API) {
                            ChatGPTPlanIndicator()
                        }
                    },
                    accessory = {
                        if (translated?.sourceLanguage == LanguageCode.JAPANESE || targetLanguage == LanguageCode.JAPANESE) {
                            JerreaderFuriganaToggle(
                                checked = interfacePreferences.japaneseFuriganaEnabled,
                                onCheckedChange = { graph.appSettings.updateJapaneseFurigana(it) }
                            )
                        }
                    }
                )

                // A long result or dictionary entry scrolls here; the page
                // stays put. The scroll area spans the card's width so the
                // dictionary card's shadow is not cut off at its sides.
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(start = 16.dp, end = 16.dp, bottom = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Crossfade(
                        targetState = output,
                        animationSpec = if (translated != null && !reducedMotion) tween(340, delayMillis = 300)
                            else JerreaderLearningMotion.stateChange(),
                        label = "translation-output"
                    ) { shown ->
                        when (shown) {
                            TranslationOutput.Loading -> Row(
                                horizontalArrangement = Arrangement.spacedBy(9.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    color = palette.accent,
                                    strokeWidth = 2.dp
                                )
                                Text(
                                    loadingNote(providerMode, wordMode),
                                    style = JerreaderLearningType.subheadline,
                                    color = secondary
                                )
                            }
                            TranslationOutput.Placeholder -> Text(
                                "译文会显示在这里",
                                style = JerreaderLearningType.body,
                                color = secondary
                            )
                            is TranslationOutput.Shown -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                val furigana = interfacePreferences.japaneseFuriganaEnabled
                                if (furigana && shown.result.sourceLanguage == LanguageCode.JAPANESE) {
                                    Text("原文注音", style = JerreaderLearningType.caption, color = secondary)
                                    JapaneseFuriganaText(shown.sourceText.orEmpty(), graph.offlineDictionary, Modifier.fillMaxWidth())
                                }
                                if (furigana && shown.result.targetLanguage == LanguageCode.JAPANESE) {
                                    JapaneseFuriganaText(shown.result.translatedText, graph.offlineDictionary, Modifier.fillMaxWidth())
                                } else {
                                    SelectionContainer {
                                        Text(shown.result.translatedText, style = JerreaderLearningType.body)
                                    }
                                }
                            }
                        }
                    }

                    if (translated != null && !loading) {
                        val hasContextExplanation =
                            graph.translationService is ContextExplanationService
                        if (mode == StandaloneTranslationMode.WORD || hasContextExplanation) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(18.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                if (mode == StandaloneTranslationMode.WORD) {
                                    JerreaderInlineAction(
                                        text = if (addedToVocabulary) "已加入生词本" else "加入生词本",
                                        icon = JerreaderIcon.BOOKMARK_OUTLINE,
                                        modifier = Modifier.testTag("standalone-translation-add"),
                                        enabled = !addedToVocabulary,
                                        onClick = {
                                            session.launch {
                                                val sourceText = translatedSourceText
                                                    ?: return@launch
                                                val entry = explanation ?: WordExplanation(
                                                    surfaceForm = sourceText,
                                                    lemma = null,
                                                    reading = null,
                                                    language = translated.sourceLanguage,
                                                    partOfSpeech = null,
                                                    definitions = listOf(translated.translatedText),
                                                    usageNote = "释义来自本次译文。",
                                                    providerIdentifier = translated.providerIdentifier
                                                )
                                                status = null
                                                runCatchingActive {
                                                    graph.learningRecords.recordLookup(
                                                        entry,
                                                        favorite = true,
                                                        counted = false
                                                    )
                                                }.onSuccess { addedToVocabulary = true }
                                                    .onFailure { error ->
                                                        status = "加入生词本失败：" +
                                                            (error.message ?: "请稍后重试。")
                                                    }
                                            }
                                        }
                                    )
                                }
                                if (hasContextExplanation) {
                                    JerreaderInlineAction(
                                        text = if (analyzing) "解析中…" else "AI 结构分析",
                                        icon = JerreaderIcon.TREND,
                                        modifier = Modifier.testTag("standalone-translation-analyse"),
                                        enabled = !analyzing,
                                        onClick = {
                                            val service = graph.translationService
                                                as? ContextExplanationService
                                            if (service != null) {
                                                session.launch(
                                                    timeoutMillis = 70_000,
                                                    onTimeout = { status = "AI 解析等待超时，请稍后重试。" },
                                                    onFinished = { analyzing = false }
                                                ) {
                                                    analyzing = true
                                                    status = null
                                                    runCatchingActive {
                                                        service.explain(
                                                            ContextExplanationRequest(
                                                                focusedText = translatedSourceText
                                                                    .orEmpty(),
                                                                contextText = null,
                                                                sourceLanguage =
                                                                    translated.sourceLanguage
                                                            )
                                                        )
                                                    }.onSuccess { analysis = it.explanation }
                                                        .onFailure {
                                                            status = it.message
                                                                ?: "AI 解析不可用，请先配置 AI 服务。"
                                                        }
                                                }
                                            }
                                        }
                                    )
                                }
                            }
                        }
                        analysis?.let {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("语法与结构分析", style = JerreaderLearningType.headline)
                                SelectionContainer { Text(it, style = JerreaderLearningType.subheadline) }
                                SaveGrammarNoteButton(com.jerreader.android.data.GrammarNoteEntity(
                                    title = com.jerreader.android.data.grammarNoteTitle(translatedSourceText ?: input), sentence = translatedSourceText ?: input,
                                    explanation = it, language = translated.sourceLanguage.tag), graph.learningRecords)
                            }
                        }
                    }

                    if (dictionaryLoading) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(
                                    palette.mutedSurface.copy(alpha = palette.mutedSurface.alpha * 0.72f),
                                    RoundedCornerShape(14.dp)
                                )
                                .padding(14.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                color = palette.accent,
                                strokeWidth = 2.dp
                            )
                            Text("正在补充词典形、读音和释义…", style = JerreaderLearningType.subheadline, color = secondary)
                        }
                    }

                    dictionaryNote?.let { note ->
                        Column(
                            Modifier.fillMaxWidth()
                                .background(
                                    palette.mutedSurface.copy(alpha = palette.mutedSurface.alpha * 0.72f),
                                    RoundedCornerShape(14.dp)
                                )
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                JerreaderGlyph(JerreaderIcon.BOOK_CLOSED, secondary, Modifier.size(15.dp))
                                Text(note, style = JerreaderLearningType.subheadline, color = secondary)
                            }
                            dictionaryInput?.let { prepared ->
                                LearningButton(onClick = { runWordLookup(prepared, true) }, enabled = !dictionaryLoading) {
                                    Text(
                                        "查询在线词典",
                                        style = JerreaderLearningType.subheadline.copy(fontWeight = FontWeight.SemiBold)
                                    )
                                }
                            }
                        }
                    }

                    // The same word card as 词条详情 (iOS `WordRecordCard`).
                    explanation?.let { entry ->
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                JerreaderGlyph(JerreaderIcon.DICTIONARY, palette.accent, Modifier.size(17.dp))
                                Text("词典详情", style = JerreaderLearningType.headline, color = palette.accent)
                            }
                            WordEntryCard(
                                surfaceForm = entry.surfaceForm,
                                languageName = languageName(entry.language),
                                eyebrow = wordEntryEyebrow(entry.usageNote),
                                definitions = entry.definitions,
                                lemma = entry.lemma,
                                reading = entry.reading,
                                partOfSpeech = entry.partOfSpeech
                            ) {
                                entry.usageNote?.takeIf(String::isNotBlank)?.let { WordEntrySection("来源与用法", JerreaderIcon.INFO, it) }
                                entry.inflectionNote?.takeIf(String::isNotBlank)?.let { WordEntrySection("活用说明", JerreaderIcon.SWAP, it) }
                                if (entry.examples.isNotEmpty()) WordEntryExamples(entry.examples)
                            }
                            Text(
                                "词典结果已自动记入历史；收藏后会保留在生词本。",
                                style = JerreaderLearningType.caption,
                                color = secondary,
                                modifier = Modifier.padding(horizontal = 4.dp)
                            )
                        }
                    }
                }

                // Speak, copy and favourite stay at the foot of the output, under a
                // result of any length; 缓存 is a chip at the trailing end.
                if (translated != null) {
                    val isSpeaking by graph.speechService.isSpeaking.collectAsStateWithLifecycle()
                    val speakingText by graph.speechService.speakingText.collectAsStateWithLifecycle()
                    val sourceToSpeak = (translatedSourceText ?: input).trim()
                    if (!wordMode) {
                        val practice = PracticeLine(sourceToSpeak, translated)
                        androidx.compose.runtime.LaunchedEffect(practice) { practice.record(graph) }
                    }
                    val speakingThis = isSpeaking && speakingText == sourceToSpeak
                    DisposableEffect(Unit) { onDispose { graph.speechService.stop() } }
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FlowRow(
                            modifier = Modifier.weight(1f),
                            horizontalArrangement = Arrangement.spacedBy(18.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            if (com.jerreader.android.speech.SpeechFeatureAvailability.IS_ENABLED &&
                                sourceToSpeak.isNotEmpty()
                            ) {
                                JerreaderInlineAction(
                                    text = if (speakingThis) "停止" else "朗读",
                                    icon = if (speakingThis) JerreaderIcon.STOP else JerreaderIcon.SPEAKER,
                                    onClick = {
                                        if (speakingThis) {
                                            graph.speechService.stop()
                                        } else {
                                            session.launch {
                                                runCatchingActive {
                                                    graph.speechService.speak(sourceToSpeak, translated.sourceLanguage)
                                                }.onFailure { error ->
                                                    status = error.message ?: "无法朗读，请检查系统语音。"
                                                }
                                            }
                                        }
                                    }
                                )
                            }
                            JerreaderInlineAction(
                                text = if (copied) "已复制" else "复制",
                                icon = if (copied) JerreaderIcon.CHECK else JerreaderIcon.COPY,
                                onClick = {
                                    val clipboard = context
                                        .getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    clipboard.setPrimaryClip(
                                        ClipData.newPlainText(
                                            "Jerreader 译文",
                                            translated.translatedText
                                        )
                                    )
                                    copied = true
                                }
                            )
                            // Stays accent once saved, as on iOS; a second tap does nothing.
                            JerreaderInlineAction(
                                text = if (savedFavorite) "已收藏" else "收藏",
                                icon = if (savedFavorite) {
                                    JerreaderIcon.STAR_FILLED
                                } else {
                                    JerreaderIcon.STAR_OUTLINE
                                },
                                bounceTrigger = savedFavorite,
                                onClick = {
                                    if (!savedFavorite) session.launch {
                                        val sourceText = translatedSourceText ?: return@launch
                                        runCatchingActive {
                                            graph.learningRecords.saveTranslationFavorite(
                                                sourceText,
                                                translated
                                            )
                                        }.onSuccess {
                                            savedFavorite = true
                                            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                                        }.onFailure { error ->
                                            status = error.message ?: "收藏没有保存成功，请稍后重试。"
                                        }
                                    }
                                }
                            )
                        }
                        if (translated.isFromCache) JerreaderCacheChip()
                    }
                }
            }
            }
            if (!reducedMotion && turnTarget > 0f) {
                Box(Modifier.matchParentSize().clearAndSetSemantics { }.graphicsLayer {
                    val angle = turn.value % 180f
                    transformOrigin = TransformOrigin(.5f, 0f)
                    cameraDistance = 18f * density
                    rotationX = -angle
                    alpha = minOf(1f, angle / 12f, (180f - angle) / 22f)
                }.clip(sheetShape).background(palette.store.homePaper)) {
                    Text(turningText, Modifier.fillMaxSize().graphicsLayer {
                        rotationX = if (turn.value % 180f > 90f) 180f else 0f
                    }.padding(16.dp), color = palette.store.paperText, maxLines = 9)
                }
            }
        }

        status?.let { JerreaderErrorCard(it, Modifier.padding(top = 12.dp)) }

        // On a short screen the note keeps one line and ends in an ellipsis.
        Row(
            modifier = Modifier.padding(top = 12.dp).shrinks(12.dp + noteLine).padding(horizontal = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.Top
        ) {
            JerreaderGlyph(
                icon = providerSymbol(providerMode),
                tint = secondary,
                modifier = Modifier.padding(top = 1.dp).size(13.dp)
            )
            Text(
                providerNote(providerMode, providers),
                style = noteStyle,
                color = palette.store.text,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.height(16.dp))
    }
    }
}

/** What the result card's text area shows; the result cross-fade runs between these. */
private sealed interface TranslationOutput {
    data object Placeholder : TranslationOutput
    data object Loading : TranslationOutput
    data class Shown(val result: TranslationResult, val sourceText: String?) : TranslationOutput
}

/**
 * The count at the start and the actions at the end of one row; when that row
 * would be too wide, the count goes above the actions, which keep to the end.
 * This is the iOS tool's `ViewThatFits`. Its intrinsic height is the height it
 * is laid out at, so the one-screen stack never hands it too little. A
 * [FlowRow] holding a weighted item did not do that: it sized the item as if
 * both buttons wrapped onto lines of their own, found no room, and dropped
 * 清空 and 翻译 once a long dictionary entry took the spare height.
 */
@Composable
private fun InputFooter(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    val policy = remember(density) {
        InputFooterPolicy(
            gap = with(density) { 10.dp.roundToPx() },
            stackGap = with(density) { 6.dp.roundToPx() }
        )
    }
    Layout(content = content, modifier = modifier, measurePolicy = policy)
}

/** Lays out exactly two children: the count, then the actions. */
private class InputFooterPolicy(private val gap: Int, private val stackGap: Int) : MeasurePolicy {
    private fun inline(countWidth: Int, actionsWidth: Int, width: Int) =
        countWidth + gap + actionsWidth <= width

    override fun MeasureScope.measure(measurables: List<Measurable>, constraints: Constraints): MeasureResult {
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val count = measurables[0].measure(loose)
        val actions = measurables[1].measure(loose)
        val width = if (constraints.hasBoundedWidth) {
            constraints.maxWidth
        } else {
            (count.width + gap + actions.width).coerceAtLeast(constraints.minWidth)
        }
        return if (inline(count.width, actions.width, width)) {
            val height = max(count.height, actions.height)
            layout(width, height.coerceIn(constraints.minHeight, constraints.maxHeight)) {
                count.place(0, (height - count.height) / 2)
                actions.place(width - actions.width, (height - actions.height) / 2)
            }
        } else {
            val height = count.height + stackGap + actions.height
            layout(width, height.coerceIn(constraints.minHeight, constraints.maxHeight)) {
                count.place(0, 0)
                actions.place(width - actions.width, count.height + stackGap)
            }
        }
    }

    private fun height(measurables: List<IntrinsicMeasurable>, width: Int): Int {
        val (count, actions) = measurables
        val countWidth = count.maxIntrinsicWidth(Constraints.Infinity)
        val actionsWidth = actions.maxIntrinsicWidth(Constraints.Infinity)
        return if (inline(countWidth, actionsWidth, width)) {
            max(count.maxIntrinsicHeight(countWidth), actions.maxIntrinsicHeight(actionsWidth))
        } else {
            count.maxIntrinsicHeight(width) + stackGap + actions.maxIntrinsicHeight(width)
        }
    }

    override fun IntrinsicMeasureScope.minIntrinsicHeight(measurables: List<IntrinsicMeasurable>, width: Int) =
        height(measurables, width)

    override fun IntrinsicMeasureScope.maxIntrinsicHeight(measurables: List<IntrinsicMeasurable>, width: Int) =
        height(measurables, width)

    override fun IntrinsicMeasureScope.minIntrinsicWidth(measurables: List<IntrinsicMeasurable>, height: Int) =
        measurables.maxOf { it.minIntrinsicWidth(Constraints.Infinity) }

    override fun IntrinsicMeasureScope.maxIntrinsicWidth(measurables: List<IntrinsicMeasurable>, height: Int) =
        measurables[0].maxIntrinsicWidth(Constraints.Infinity) + gap +
            measurables[1].maxIntrinsicWidth(Constraints.Infinity)
}

/** `0 / 2,000`, the way the iOS counter groups its limit. */
private fun groupedCount(value: Int): String =
    value.toString().reversed().chunked(3).joinToString(",").reversed()

private fun providerSymbol(mode: TranslationProviderMode): JerreaderIcon = when (mode) {
    TranslationProviderMode.ON_DEVICE -> JerreaderIcon.LOCK
    TranslationProviderMode.DIRECT_API -> JerreaderIcon.SLIDERS
    TranslationProviderMode.BACKEND_PROXY -> JerreaderIcon.SHIELD
}

/** The line beside the result card's spinner, worded as on iOS. */
private fun loadingNote(mode: TranslationProviderMode, wordMode: Boolean): String = when {
    wordMode -> "正在查词或准备翻译…"
    mode == TranslationProviderMode.ON_DEVICE -> "正在使用本机翻译…"
    else -> "正在请求 AI 翻译…"
}

/** The line under the card, worded as on iOS; AI 大模型 names the provider and model in use. */
private fun providerNote(mode: TranslationProviderMode, providers: AIProviderSettings): String = when (mode) {
    TranslationProviderMode.ON_DEVICE ->
        "基础查词无需联网或 API Key。句段翻译请先在“设置 → 翻译与 AI”准备离线语言包。"
    TranslationProviderMode.DIRECT_API -> {
        val entry = providers.active
        val model = entry.model.trim()
        val name = if (model.isEmpty()) entry.displayName else "${entry.displayName} · $model"
        "AI 大模型 · $name；可在「设置 → AI 大模型」换模型或添加供应商。"
    }
    TranslationProviderMode.BACKEND_PROXY ->
        "AI 代理；使用你在「设置 → 翻译与 AI」中配置的 HTTPS 服务。"
}

private fun sourceChoiceName(choice: TranslationSourceChoice): String = when (choice) {
    TranslationSourceChoice.AUTOMATIC -> "自动识别"
    TranslationSourceChoice.JAPANESE -> "日语"
    TranslationSourceChoice.ENGLISH -> "英语"
    // iOS names it like the target menu does (TranslationSourceLanguageChoice.title).
    TranslationSourceChoice.CHINESE_SIMPLIFIED -> "简体中文"
}

private fun languageName(language: LanguageCode): String = when (language) {
    LanguageCode.CHINESE_SIMPLIFIED -> "简体中文"
    LanguageCode.ENGLISH -> "英语"
    LanguageCode.JAPANESE -> "日语"
}

@Composable
internal fun learningClock(): Long {
    val ticks = remember {
        kotlinx.coroutines.flow.flow {
            while (true) {
                emit(System.currentTimeMillis())
                kotlinx.coroutines.delay(30_000L)
            }
        }
    }
    val current by ticks.collectAsStateWithLifecycle(initialValue = System.currentTimeMillis())
    return current
}
