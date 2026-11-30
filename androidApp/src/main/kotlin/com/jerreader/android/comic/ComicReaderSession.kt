package com.jerreader.android.comic

import android.graphics.Bitmap
import android.graphics.RectF
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import com.jerreader.android.AppGraph
import com.jerreader.android.data.GrammarNoteEntity
import com.jerreader.android.data.ReadingBookmarkEntity
import com.jerreader.android.data.grammarNoteTitle
import com.jerreader.android.reader.ReaderAIActions
import com.jerreader.android.reader.TranslationCardStreaming
import com.jerreader.android.reader.decodeStoredReaderPreferences
import com.jerreader.android.reader.encodeStoredReaderPreferences
import com.jerreader.android.ui.ContextualLookupInput
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.learning.ReadingCompanionMode
import com.jerreader.shared.lexical.WordExplanation
import com.jerreader.shared.library.ReaderAppearance
import com.jerreader.shared.manga.MangaTextLanguage
import com.jerreader.shared.manga.MangaTextPolicy
import com.jerreader.shared.translation.AIAnswerSource
import com.jerreader.shared.translation.AIReadingLensMode
import com.jerreader.shared.translation.ContextExplanationRequest
import com.jerreader.shared.translation.ContextExplanationService
import com.jerreader.shared.translation.ReadingLensOptions
import com.jerreader.shared.translation.TranslationRequest
import com.jerreader.shared.translation.TranslationResult
import com.jerreader.shared.ui.TranslationCardState
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.readium.r2.navigator.epub.EpubPreferences

sealed interface ComicLoadState {
    data object Loading : ComicLoadState
    data class Ready(val pageCount: Int) : ComicLoadState
    data class Failed(val message: String) : ComicLoadState
}

enum class ComicTapZone { LEFT, MIDDLE, RIGHT }

sealed interface ComicVisionPhase {
    data object Loading : ComicVisionPhase
    data class Answer(val answer: ComicVisionAnswer) : ComicVisionPhase
    data class Failed(val message: String) : ComicVisionPhase
}

/** Dictionary entry shown inline on a comic sound-effect card, aligned 1:1 with iOS `ReaderComicSoundLookup`. */
data class ComicSoundLookup(
    val headword: String,
    val reading: String?,
    val definitions: List<String>,
    val explanation: WordExplanation
)

data class ComicSourceModalData(
    val sourceText: String,
    val source: AIAnswerSource
)

data class ComicFullTextModalData(
    val title: String,
    val text: String
)

/** 改字 in progress: the card it belongs to and what has been typed so far. */
data class ComicCorrectionDraft(
    val cardId: Long,
    val text: String
)

data class ComicCardState(
    val id: Long,
    val page: Int,
    val block: MangaReadBlock,
    val context: String?,
    val sourceLanguage: LanguageCode,
    val translationState: TranslationCardState,
    val soundLookup: ComicSoundLookup? = null,
    val prefersSoundLookup: Boolean = false,
    val vision: ComicVisionPhase? = null
)

/** The comic reader's state and actions; the activity renders the paper shell and floating card. */
@OptIn(org.readium.r2.shared.ExperimentalReadiumApi::class)
class ComicReaderSession(
    internal val graph: AppGraph,
    val bookId: String,
    private val scope: CoroutineScope
) {
    var loadState by mutableStateOf<ComicLoadState>(ComicLoadState.Loading)
        private set
    var title by mutableStateOf("")
        private set
    var currentPage by mutableIntStateOf(0)
        private set
    var direction by mutableStateOf(ComicReadingDirection.RIGHT_TO_LEFT)
        private set
    var appearance by mutableStateOf(graph.appSettings.preferences.value.defaultReaderAppearance)
        private set
    var chromeVisible by mutableStateOf(true)
        private set
    var card by mutableStateOf<ComicCardState?>(null)
        private set
    var isCurrentCardFavorited by mutableStateOf(false)
        private set

    fun showChrome() {
        chromeVisible = true
    }
    var notice by mutableStateOf<String?>(null)
        private set
    var highlight by mutableStateOf<Pair<Int, ComicUnitRect>?>(null)
        private set
    var flash by mutableStateOf<Pair<Int, ComicUnitRect>?>(null)
        private set
    var markers by mutableStateOf<Map<Int, List<ComicUnitRect>>>(emptyMap())
        private set
    var bookmarks by mutableStateOf<List<ReadingBookmarkEntity>>(emptyList())
        private set
    var showsSettings by mutableStateOf(false)
        private set
    var openSettingsAtTranslation by mutableStateOf(false)
        private set
    var showsBookmarks by mutableStateOf(false)
    var prescans by mutableStateOf(graph.comicDefaults.prescansBalloons)
        private set
    var showsMarkers by mutableStateOf(graph.comicDefaults.showsBalloonMarkers)
        private set
    var hasLearnedChanges by mutableStateOf(false)
        private set

    /** Viewport pixel bounds of the currently highlighted comic block, reported by the page composable. */
    var selectionViewportBounds by mutableStateOf<RectF?>(null)

    /** Auxiliary reader modals matching `ReaderActivity`. */
    var contextualLookupInput by mutableStateOf<ContextualLookupInput?>(null)
    var grammarDraft by mutableStateOf<GrammarNoteEntity?>(null)
    var aiSourceModal by mutableStateOf<ComicSourceModalData?>(null)
    var aiFullTextModal by mutableStateOf<ComicFullTextModalData?>(null)
    var aiSetupOnReady by mutableStateOf<(() -> Unit)?>(null)

    /**
     * The 改字 dialog of the current card, kept here so the translation
     * arriving (which redraws the card) neither closes it nor loses the text.
     */
    var correctionDraft by mutableStateOf<ComicCorrectionDraft?>(null)
        private set

    /**
     * A page the edge taps, bottom bar or bookmarks asked for; the pager
     * scrolls to it and clears it through [pageRequestEnded]. While it is set,
     * further turns count from it, so quick taps add up.
     */
    var pageRequest by mutableStateOf<Int?>(null)
        private set

    internal val aiActions = ReaderAIActions(
        scope = scope,
        service = { graph.translationService },
        lensOptions = { mode -> ReadingLensOptions(mode = mode, companionMode = ReadingCompanionMode.FICTION) }
    )

    private var storedEpubPreferences: EpubPreferences = EpubPreferences()
    private var source: ComicPageSource? = null
    private var language: String? = null
    private var textReader: MangaPageTextReader? = null
    private val bitmaps = LruCache<Int, Bitmap>(3)
    private val bitmapLock = Mutex()
    private var readJob: Job? = null
    private var scanJob: Job? = null
    private var translateJob: Job? = null
    private var visionJob: Job? = null
    private var flashJob: Job? = null
    private var noticeJob: Job? = null
    private var saveJob: Job? = null
    private var cardCounter = 0L
    private var resumedAt = System.currentTimeMillis()

    val isCurrentPageBookmarked: Boolean
        get() = bookmarkForPage(currentPage) != null

    init {
        scope.launch {
            graph.readerRecords.observeBookmarks(bookId).collect { items ->
                bookmarks = items
            }
        }
        scope.launch { load() }
    }

    private suspend fun load() {
        val book = graph.repository.book(bookId)
        if (book == null) {
            loadState = ComicLoadState.Failed("找不到这本漫画，请从书架删除后重新导入。")
            return
        }
        title = book.title
        language = book.language
        val decodedPrefs = decodeStoredReaderPreferences(
            book.preferencesJson,
            graph.appSettings.preferences.value.defaultReaderAppearance
        )
        storedEpubPreferences = decodedPrefs.epub
        appearance = decodedPrefs.appearance

        val file = graph.publicationStore.resolvePublication(book.publicationFileName)
        val opened = withContext(Dispatchers.IO) { runCatching { ComicPageSource.open(file) }.getOrNull() }
        if (opened == null || opened.pageCount == 0) {
            opened?.close()
            loadState = ComicLoadState.Failed("这本漫画无法打开，文件可能已经损坏。可以从书架删除后重新导入。")
            return
        }
        source = opened
        textReader = MangaPageTextReader(book.language)
        // The direction the file declares (a CBZ's ComicInfo.xml), by the same
        // rule as at import; it also corrects one recorded before that rule.
        val declared = withContext(Dispatchers.IO) { runCatching { opened.declaredRightToLeft }.getOrNull() }
        var bookState = graph.comicStates.state(bookId)
        if (declared != null) {
            val detected = ComicReadingDirection.resolved(declared, book.language)
            if (bookState.detectedDirection != detected) {
                graph.comicStates.update(bookId) { it.copy(detectedDirection = detected) }
                bookState = graph.comicStates.state(bookId)
            }
        }
        direction = bookState.direction(book.language)
        hasLearnedChanges = bookState.hasLearnedChanges
        currentPage = book.locatorJson
            ?.let { runCatching { JSONObject(it).optInt("page", -1).takeIf { p -> p >= 0 } }.getOrNull() }
            ?.coerceIn(0, opened.pageCount - 1) ?: 0
        loadState = ComicLoadState.Ready(opened.pageCount)
        saveProgress(immediate = true)
    }

    suspend fun bitmap(page: Int): Bitmap? = bitmapLock.withLock {
        bitmaps.get(page) ?: source?.bitmap(page)?.also { bitmaps.put(page, it) }
    }

    // MARK: Appearance & Settings

    fun updateAppearance(next: ReaderAppearance) {
        appearance = next
        val encoded = encodeStoredReaderPreferences(next, storedEpubPreferences)
        graph.applicationScope.launch {
            runCatching { graph.repository.updatePreferences(bookId, encoded) }
        }
    }

    fun openSettings(atTranslation: Boolean = false) {
        openSettingsAtTranslation = atTranslation
        showsSettings = true
    }

    fun closeSettings() {
        showsSettings = false
        openSettingsAtTranslation = false
    }

    fun toggleChromeVisibility() {
        chromeVisible = !chromeVisible
    }

    // MARK: Bookmarks

    private fun bookmarkKeyForPage(page: Int): String = "$bookId:comic:$page"

    private fun bookmarkForPage(page: Int): ReadingBookmarkEntity? {
        val key = bookmarkKeyForPage(page)
        return bookmarks.firstOrNull { record ->
            record.bookmarkKey == key ||
                runCatching { JSONObject(record.locatorJson).optInt("page", -1) }.getOrNull() == page
        }
    }

    fun toggleBookmark() {
        val count = (loadState as? ComicLoadState.Ready)?.pageCount ?: return
        val page = currentPage
        val progress = if (count > 1) page.toDouble() / (count - 1) else 0.0
        val key = bookmarkForPage(page)?.bookmarkKey ?: bookmarkKeyForPage(page)
        val locator = pageLocatorJson(page, count)
        scope.launch {
            val added = graph.readerRecords.toggleBookmark(
                key = key,
                bookId = bookId,
                bookTitle = title.ifEmpty { "漫画" },
                locatorJson = locator,
                chapterTitle = "第 ${page + 1} 页",
                excerpt = "第 ${page + 1} / $count 页",
                progress = progress
            )
            showNotice(if (added) "已添加书签" else "已移除书签", forMillis = 1_600)
        }
    }

    fun deleteBookmark(id: String) {
        scope.launch { graph.readerRecords.deleteBookmark(id) }
    }

    fun jumpToBookmark(record: ReadingBookmarkEntity) {
        val count = (loadState as? ComicLoadState.Ready)?.pageCount ?: return
        val target = runCatching {
            val json = JSONObject(record.locatorJson)
            if (json.has("page")) json.getInt("page") else ((count - 1) * record.progress).toInt()
        }.getOrDefault(((count - 1) * record.progress).toInt()).coerceIn(0, count - 1)
        showsBookmarks = false
        jumpToPage(target)
    }

    // MARK: Pages

    fun pageSettled(page: Int) {
        if (page != currentPage) {
            dismissCard()
            currentPage = page
        }
        saveProgress()
        scanJob?.cancel()
        scanJob = scope.launch {
            delay(450)
            val reader = textReader ?: return@launch
            val image = bitmap(page) ?: return@launch
            reader.prepare(page, image)
            // The balloons by geometry first: from here an edge tap knows at
            // once whether it is on one, before anything has been read.
            reader.findEnclosedBounds(page)
            if (!prescans) return@launch
            reader.scanEnclosedText(page)
            refreshMarkers(page)
        }
    }

    private fun refreshMarkers(page: Int) {
        val reader = textReader ?: return
        val state = graph.comicStates.state(bookId)
        markers = markers + (page to reader.knownBlocks(page)
            .filter { it.isEnclosed && !state.isNotText(page, it.bounds) }
            .map { it.bounds })
    }

    fun jumpToPage(target: Int) {
        val count = (loadState as? ComicLoadState.Ready)?.pageCount ?: return
        val clamped = target.coerceIn(0, count - 1)
        if (clamped != (pageRequest ?: currentPage)) {
            dismissCard()
            pageRequest = clamped
        }
    }

    /** The pager reached [target], or its scroll there was cut short. */
    fun pageRequestEnded(target: Int) {
        if (pageRequest == target) pageRequest = null
    }

    fun turnFromLeftButton() {
        val rightToLeft = direction == ComicReadingDirection.RIGHT_TO_LEFT
        turn(forward = rightToLeft)
    }

    fun turnFromRightButton() {
        val rightToLeft = direction == ComicReadingDirection.RIGHT_TO_LEFT
        turn(forward = !rightToLeft)
    }

    private fun turn(forward: Boolean) {
        val count = (loadState as? ComicLoadState.Ready)?.pageCount ?: return
        // A tap while the last turn still animates counts from the page it
        // is heading to; past the first or last page nothing happens.
        val base = pageRequest ?: currentPage
        val target = if (forward) base + 1 else base - 1
        if (target in 0 until count) {
            dismissCard()
            pageRequest = target
        }
    }

    // MARK: Taps & Manual Boxing

    fun tap(page: Int, unit: Offset?, zone: ComicTapZone) {
        val reader = textReader
        if (unit == null || reader == null) {
            turnOrToggle(zone)
            return
        }
        // An edge tap turns at once unless it lands on text this page already
        // knows (a pre-scanned balloon or a block read before); finding and
        // reading text first made turning slow, and missed taps did nothing.
        if (zone != ComicTapZone.MIDDLE &&
            (pageRequest != null || !isOnKnownText(reader, page, unit))
        ) {
            turnOrToggle(zone)
            return
        }
        readJob?.cancel()
        readJob = scope.launch {
            val outcome = withActivity {
                bitmap(page)?.let { reader.prepare(page, it) }
                reader.read(page, unit.x.toDouble(), unit.y.toDouble())
            }
            if (page == currentPage) handle(outcome, page, zone, manual = false)
        }
    }

    fun box(page: Int, rect: ComicUnitRect) {
        val reader = textReader ?: return
        readJob?.cancel()
        readJob = scope.launch {
            val outcome = withActivity {
                bitmap(page)?.let { reader.prepare(page, it) }
                reader.read(page, rect)
            }
            if (page == currentPage) handle(outcome, page, ComicTapZone.MIDDLE, manual = true)
        }
    }

    private fun isOnKnownText(reader: MangaPageTextReader, page: Int, unit: Offset): Boolean {
        val state = graph.comicStates.state(bookId)
        val x = unit.x.toDouble()
        val y = unit.y.toDouble()
        val blocks = reader.knownBlocks(page).map { it.bounds } + reader.enclosedBounds(page).orEmpty()
        return blocks.any { bounds -> bounds.contains(x, y) && !state.isNotText(page, bounds) }
    }

    private suspend fun withActivity(read: suspend () -> MangaReadOutcome): MangaReadOutcome {
        val activity = scope.launch {
            delay(350)
            showNotice("正在识别这里的字…", forMillis = null)
        }
        try {
            return read()
        } finally {
            activity.cancel()
            if (notice == "正在识别这里的字…") notice = null
        }
    }

    private fun handle(outcome: MangaReadOutcome, page: Int, zone: ComicTapZone, manual: Boolean) {
        val state = graph.comicStates.state(bookId)
        when (outcome) {
            is MangaReadOutcome.Found -> {
                if (!manual && state.isNotText(page, outcome.block.bounds)) {
                    turnOrToggle(zone)
                    return
                }
                val block = state.correction(page, outcome.block.bounds)
                    ?.let { corrected ->
                        outcome.block.copy(
                            text = corrected,
                            isSoundEffect = false,
                            language = textReader?.languageOf(corrected) ?: outcome.block.language
                        )
                    } ?: outcome.block
                present(block, page)
            }
            is MangaReadOutcome.Unreadable -> {
                if (!manual && state.isNotText(page, outcome.bounds)) {
                    turnOrToggle(zone)
                    return
                }
                flashJob?.cancel()
                flash = page to outcome.bounds
                flashJob = scope.launch {
                    delay(900)
                    if (flash?.second == outcome.bounds) flash = null
                }
                showNotice(
                    if (manual) "框里没认出字。框得紧一点、只框住字再试一次。"
                    else "这里没认出字。可以长按后拖出一个框，只框住字再试。"
                )
            }
            MangaReadOutcome.PageFurniture, MangaReadOutcome.Nothing -> {
                if (manual) showNotice("框里没认出字。框得紧一点、只框住字再试一次。") else turnOrToggle(zone)
            }
        }
    }

    private fun turnOrToggle(zone: ComicTapZone) {
        val rightToLeft = direction == ComicReadingDirection.RIGHT_TO_LEFT
        when (zone) {
            ComicTapZone.LEFT -> turn(forward = rightToLeft)
            ComicTapZone.RIGHT -> turn(forward = !rightToLeft)
            ComicTapZone.MIDDLE -> if (card != null) dismissCard() else chromeVisible = !chromeVisible
        }
    }

    internal fun showNotice(message: String, forMillis: Long? = 2_400) {
        noticeJob?.cancel()
        notice = message
        if (forMillis != null) {
            noticeJob = scope.launch {
                delay(forMillis)
                if (notice == message) notice = null
            }
        }
    }

    // MARK: Floating Translation Card & Sound Lookup

    private fun present(block: MangaReadBlock, page: Int) {
        val reader = textReader ?: return
        aiActions.reset()
        correctionDraft = null
        highlight = page to block.bounds
        chromeVisible = false
        val context = reader.context(page, block, direction == ComicReadingDirection.RIGHT_TO_LEFT)
        val detectedSource = detectSourceLanguage(block.text, block.language)
        val policyLanguage = when (detectedSource) {
            LanguageCode.JAPANESE -> MangaTextLanguage.JAPANESE
            LanguageCode.CHINESE_SIMPLIFIED -> MangaTextLanguage.CHINESE
            LanguageCode.ENGLISH -> MangaTextLanguage.ENGLISH
        }
        val trySoundLookup = detectedSource == LanguageCode.JAPANESE &&
            MangaTextPolicy.prefersDictionaryLookup(block.text, block.isSoundEffect, policyLanguage)
        val next = ComicCardState(
            id = ++cardCounter,
            page = page,
            block = block,
            context = context,
            sourceLanguage = detectedSource,
            translationState = TranslationCardState.Loading(block.text),
            soundLookup = null,
            prefersSoundLookup = trySoundLookup
        )
        card = next
        startCardWork(next)
    }

    private fun startCardWork(target: ComicCardState, ignoreCache: Boolean = false) {
        translateJob?.cancel()
        translateJob = scope.launch {
            if (target.prefersSoundLookup && !ignoreCache) {
                val word = MangaPageTextReader.soundEffectLookupForm(target.block.text)
                val entry = runCatching {
                    withContext(Dispatchers.IO) {
                        graph.lexicalLookupService.lookup(
                            word = word,
                            sentenceContext = target.context ?: target.block.text,
                            language = LanguageCode.JAPANESE
                        )
                    }
                }.getOrNull()?.takeIf { it.definitions.isNotEmpty() }

                if (card?.id != target.id) return@launch
                if (entry != null) {
                    val preferences = graph.translationSettings.preferences.value
                    val synthetic = TranslationResult(
                        translatedText = entry.definitions.joinToString("；"),
                        sourceLanguage = LanguageCode.JAPANESE,
                        targetLanguage = preferences.targetLanguage,
                        providerIdentifier = entry.providerIdentifier
                    )
                    val lookup = ComicSoundLookup(
                        headword = entry.lemma?.takeIf(String::isNotBlank) ?: entry.surfaceForm,
                        reading = entry.reading,
                        definitions = entry.definitions,
                        explanation = entry
                    )
                    card = card?.copy(
                        soundLookup = lookup,
                        translationState = TranslationCardState.Success(
                            sourceText = target.block.text,
                            result = synthetic,
                            context = target.context
                        )
                    )
                    scope.launch {
                        runCatching {
                            graph.learningRecords.recordLookup(
                                explanation = entry,
                                sourceBookId = bookId,
                                sourceBookTitle = title.ifEmpty { null }
                            )
                        }
                    }
                    return@launch
                }
                // Dictionary miss: seamlessly fall back to full sentence streaming translation.
                card = card?.copy(prefersSoundLookup = false)
            }
            streamTranslation(target, ignoreCache = ignoreCache)
        }
    }

    private suspend fun streamTranslation(target: ComicCardState, ignoreCache: Boolean = false) {
        val preferences = graph.translationSettings.preferences.value
        if (target.sourceLanguage == preferences.targetLanguage) {
            if (card?.id == target.id) {
                card = card?.copy(
                    translationState = TranslationCardState.Failure(
                        sourceText = target.block.text,
                        message = "原文已经是目标语言，不需要翻译。",
                        canRetry = false
                    )
                )
            }
            return
        }
        val request = TranslationRequest(
            text = target.block.text,
            sourceLanguage = target.sourceLanguage,
            targetLanguage = preferences.targetLanguage,
            context = target.context,
            ignoreCache = ignoreCache
        )
        TranslationCardStreaming.translate(
            request = request,
            service = graph.translationService,
            isCurrent = { card?.id == target.id },
            publish = { nextState ->
                if (card?.id == target.id) {
                    card = card?.copy(soundLookup = null, translationState = nextState)
                    if (nextState is TranslationCardState.Success && !nextState.isStreaming) {
                        scope.launch {
                            val saved = runCatching {
                                graph.learningRecords.isTranslationFavorited(target.block.text, nextState.result)
                            }.getOrDefault(false)
                            if (card?.id == target.id) {
                                isCurrentCardFavorited = saved
                            }
                        }
                    }
                }
            },
            unavailableMessage = "暂时无法翻译，请检查翻译设置后重试。"
        )
    }

    /**
     * The language to translate [text] from. A book without a language tag
     * goes by what was read ([MangaTextLanguage.resolved], as the text reader
     * tidied and judged it: [readLanguage] when the block came from it); a
     * tagged book keeps its rule: kana is Japanese, Latin without CJK is
     * English, otherwise the book's language.
     */
    private fun detectSourceLanguage(text: String, readLanguage: MangaTextLanguage? = null): LanguageCode {
        val bookTag = language?.trim()?.takeIf(String::isNotEmpty)
        if (bookTag == null) {
            return (readLanguage ?: MangaTextLanguage.resolved(null, text)).languageCode
        }
        if (text.any { it in '\u3040'..'\u30FF' }) return LanguageCode.JAPANESE
        val hasLatin = text.any { it in 'A'..'Z' || it in 'a'..'z' }
        val hasCjk = text.any { it in '\u4E00'..'\u9FFF' }
        if (hasLatin && !hasCjk) return LanguageCode.ENGLISH
        return when (MangaPageTextReader.language(bookTag)) {
            MangaPageTextReader.Language.ENGLISH -> LanguageCode.ENGLISH
            MangaPageTextReader.Language.CHINESE -> LanguageCode.CHINESE_SIMPLIFIED
            MangaPageTextReader.Language.JAPANESE -> LanguageCode.JAPANESE
        }
    }

    private val MangaTextLanguage.languageCode: LanguageCode
        get() = when (this) {
            MangaTextLanguage.JAPANESE -> LanguageCode.JAPANESE
            MangaTextLanguage.CHINESE -> LanguageCode.CHINESE_SIMPLIFIED
            MangaTextLanguage.ENGLISH -> LanguageCode.ENGLISH
        }

    fun retry() {
        val current = card ?: return
        aiActions.reset()
        val next = current.copy(
            soundLookup = null,
            translationState = TranslationCardState.Loading(current.block.text)
        )
        card = next
        startCardWork(next, ignoreCache = true)
    }

    fun dismissCard() {
        graph.speechService.stop()
        readJob?.cancel()
        translateJob?.cancel()
        visionJob?.cancel()
        aiActions.reset()
        correctionDraft = null
        card = null
        isCurrentCardFavorited = false
        highlight = null
        selectionViewportBounds = null
    }

    fun toggleSpeakCurrentCard() {
        val current = card ?: return
        val text = current.block.text.trim()
        if (text.isEmpty()) return
        if (graph.speechService.isSpeaking.value && graph.speechService.speakingText.value == text) {
            graph.speechService.stop()
            return
        }
        scope.launch {
            try {
                graph.speechService.speak(text, current.sourceLanguage)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showNotice(e.message ?: "无法朗读，请检查系统语音。", forMillis = 2_000)
            }
        }
    }

    fun changeCurrentSourceLanguage(language: LanguageCode?) {
        val current = card ?: return
        val resolved = language ?: detectSourceLanguage(current.block.text, current.block.language)
        aiActions.reset()
        isCurrentCardFavorited = false
        val next = current.copy(
            sourceLanguage = resolved,
            soundLookup = null,
            prefersSoundLookup = false,
            translationState = TranslationCardState.Loading(current.block.text)
        )
        card = next
        startCardWork(next, ignoreCache = true)
    }

    // MARK: Card Learning & AI Actions

    fun favoriteCurrentTranslation(result: TranslationResult) {
        val current = card ?: return
        val count = (loadState as? ComicLoadState.Ready)?.pageCount ?: 1
        val locator = pageLocatorJson(current.page, count)
        val willBeFavorite = !isCurrentCardFavorited
        isCurrentCardFavorited = willBeFavorite
        scope.launch {
            if (willBeFavorite) {
                graph.learningRecords.saveTranslationFavorite(
                    sourceText = current.block.text,
                    result = result,
                    bookId = bookId,
                    bookTitle = title.ifEmpty { null },
                    locatorJson = locator
                )
                showNotice("已收藏到学习页", forMillis = 1_800)
            } else {
                graph.learningRecords.deleteTranslationFavorite(
                    sourceText = current.block.text,
                    result = result
                )
                showNotice("已取消收藏", forMillis = 1_800)
            }
        }
    }

    fun addCurrentToVocabulary() {
        val current = card ?: return
        val word = current.block.text.trim()
        if (word.isEmpty()) return
        scope.launch {
            val existingLookup = current.soundLookup?.explanation
            val explanation = existingLookup ?: runCatching {
                withContext(Dispatchers.IO) {
                    graph.lexicalLookupService.lookup(
                        word = word,
                        sentenceContext = current.context,
                        language = current.sourceLanguage
                    )
                }
            }.getOrNull() ?: (current.translationState as? TranslationCardState.Success)
                ?.takeIf { !it.isStreaming && it.result.translatedText.isNotBlank() }
                ?.let { success ->
                    WordExplanation(
                        surfaceForm = word,
                        lemma = null,
                        reading = null,
                        language = current.sourceLanguage,
                        partOfSpeech = null,
                        definitions = listOf(success.result.translatedText),
                        usageNote = "从漫画阅读加入；释义来自本次译文。",
                        providerIdentifier = success.result.providerIdentifier
                    )
                }
            if (explanation == null) {
                showNotice("词典暂时不可用，未加入生词本。", forMillis = 2_000)
                return@launch
            }
            graph.learningRecords.recordLookup(
                explanation = explanation,
                sourceBookId = bookId,
                sourceBookTitle = title.ifEmpty { null },
                favorite = true,
                counted = existingLookup == null
            )
            showNotice("已加入生词本", forMillis = 1_800)
        }
    }

    fun openContextualLookupForCurrentCard(wordOverride: String? = null) {
        val current = card ?: return
        val word = (wordOverride ?: current.soundLookup?.headword ?: current.block.text).trim()
        if (word.isEmpty()) return
        contextualLookupInput = ContextualLookupInput(
            word = word,
            context = current.context ?: current.block.text,
            language = current.sourceLanguage
        )
    }

    fun openGrammarDraft(explanationText: String) {
        val current = card ?: return
        val count = (loadState as? ComicLoadState.Ready)?.pageCount ?: 1
        grammarDraft = GrammarNoteEntity(
            title = grammarNoteTitle(current.block.text),
            sentence = current.block.text,
            explanation = explanationText,
            language = current.sourceLanguage.tag,
            bookId = bookId,
            bookTitle = title.ifEmpty { null },
            locatorJson = pageLocatorJson(current.page, count)
        )
    }

    fun explainCurrentSentence(lensMode: AIReadingLensMode? = null) {
        val current = card ?: return
        val success = current.translationState as? TranslationCardState.Success ?: return
        val service = graph.translationService as? ContextExplanationService ?: run {
            aiSetupOnReady = { explainCurrentSentence(lensMode) }
            return
        }
        if (!graph.translationSettings.isAIFeatureConfigured()) {
            aiSetupOnReady = { explainCurrentSentence(lensMode) }
            return
        }
        scope.launch {
            showNotice(if (lensMode == null) "正在请求 AI 解析…" else "正在生成「${lensMode.title}」…", forMillis = 1_800)
            val lens = lensMode?.let { ReadingLensOptions(mode = it, companionMode = ReadingCompanionMode.FICTION) }
            val outcome = runCatching {
                withContext(Dispatchers.IO) {
                    service.explain(
                        ContextExplanationRequest(
                            focusedText = current.block.text,
                            contextText = current.context,
                            sourceLanguage = current.sourceLanguage,
                            lens = lens
                        )
                    )
                }
            }
            if (card?.id != current.id) return@launch
            outcome.fold(
                onSuccess = { explained ->
                    card = card?.copy(
                        translationState = success.copy(
                            analysisTitle = lensMode?.title ?: "句子结构解析",
                            analysisText = explained.explanation
                        )
                    )
                },
                onFailure = { error ->
                    if (error is CancellationException) throw error
                    showNotice(error.message ?: "AI 解析暂时不可用。", forMillis = 2_400)
                }
            )
        }
    }

    /** 这不是字: remembered for this book. */
    fun markNotText() {
        val current = card ?: return
        graph.comicStates.update(bookId) { state ->
            state.copy(notText = state.notText + (current.page to (state.notText[current.page].orEmpty() + current.block.bounds)))
        }
        hasLearnedChanges = graph.comicStates.state(bookId).hasLearnedChanges
        textReader?.forget(current.page, current.block.bounds)
        refreshMarkers(current.page)
        dismissCard()
        showNotice("已记住：这里不是字", forMillis = 2_000)
    }

    fun beginCorrection() {
        val current = card ?: return
        correctionDraft = ComicCorrectionDraft(cardId = current.id, text = current.block.text)
    }

    fun updateCorrectionDraft(text: String) {
        correctionDraft = correctionDraft?.copy(text = text)
    }

    fun cancelCorrection() {
        correctionDraft = null
    }

    fun confirmCorrection() {
        val draft = correctionDraft ?: return
        correctionDraft = null
        if (card?.id == draft.cardId) correct(draft.text)
    }

    /** 改字: remembered for this book and translated beside the same balloons. */
    fun correct(text: String) {
        val corrected = text.trim()
        val current = card ?: return
        if (corrected.isEmpty()) return
        val old = current.block
        graph.comicStates.update(bookId) { state ->
            val kept = state.corrections[current.page].orEmpty().filterNot { it.first.matches(old.bounds) }
            state.copy(corrections = state.corrections + (current.page to (kept + (old.bounds to corrected))))
        }
        hasLearnedChanges = graph.comicStates.state(bookId).hasLearnedChanges
        textReader?.correct(current.page, old, corrected)
        aiActions.reset()
        correctionDraft = null
        val correctedLanguage = textReader?.languageOf(corrected) ?: old.language
        val newSourceLanguage = detectSourceLanguage(corrected, correctedLanguage)
        val next = current.copy(
            id = ++cardCounter,
            block = old.copy(text = corrected, isSoundEffect = false, language = correctedLanguage),
            sourceLanguage = newSourceLanguage,
            translationState = TranslationCardState.Loading(corrected),
            soundLookup = null,
            prefersSoundLookup = false,
            vision = null
        )
        card = next
        startCardWork(next)
    }

    /** 让 AI 看图: the block's picture goes to the AI model set up, this once. */
    fun askAIToRead() {
        val current = card ?: return
        val aiConfiguration = graph.translationSettings.aiFeatureConfiguration()
        if (aiConfiguration == null) {
            card = current.copy(vision = ComicVisionPhase.Failed(ComicVisionException.NoModel.message.orEmpty()))
            return
        }
        val direct = aiConfiguration.direct
        if (direct == null || !ComicVisionAIService.canSendPictures(direct)) {
            card = current.copy(vision = ComicVisionPhase.Failed(ComicVisionException.UnsupportedProvider.message.orEmpty()))
            return
        }
        visionJob?.cancel()
        card = current.copy(vision = ComicVisionPhase.Loading)
        visionJob = scope.launch {
            val phase = try {
                val jpeg = blockJpeg(current) ?: throw IllegalStateException("这块图已经不在屏幕上了，请重新点一下这里的字。")
                val answer = ComicVisionAIService(direct).read(
                    imageJpeg = jpeg,
                    recognized = current.block.text,
                    context = current.context,
                    targetLanguage = graph.translationSettings.preferences.value.targetLanguage
                )
                ComicVisionPhase.Answer(answer)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                ComicVisionPhase.Failed(error.message ?: ComicVisionException.Failed.message.orEmpty())
            }
            if (card?.id == current.id) card = card?.copy(vision = phase)
        }
    }

    /** The block, a little larger than its outline, at most 1024 px a side. */
    private suspend fun blockJpeg(target: ComicCardState): ByteArray? {
        val page = bitmap(target.page) ?: return null
        val bounds = target.block.bounds
        val padX = maxOf(bounds.width * 0.08, 0.01)
        val padY = maxOf(bounds.height * 0.08, 0.01)
        val left = ((bounds.x - padX).coerceIn(0.0, 1.0) * page.width).toInt()
        val top = ((bounds.y - padY).coerceIn(0.0, 1.0) * page.height).toInt()
        val right = ((bounds.x + bounds.width + padX).coerceIn(0.0, 1.0) * page.width).toInt()
        val bottom = ((bounds.y + bounds.height + padY).coerceIn(0.0, 1.0) * page.height).toInt()
        if (right - left < 2 || bottom - top < 2) return null
        return withContext(Dispatchers.Default) {
            val crop = Bitmap.createBitmap(page, left, top, right - left, bottom - top)
            val side = maxOf(crop.width, crop.height)
            val scaled = if (side > 1_024) {
                val factor = 1_024f / side
                Bitmap.createScaledBitmap(crop, maxOf((crop.width * factor).toInt(), 1), maxOf((crop.height * factor).toInt(), 1), true)
            } else crop
            ByteArrayOutputStream().use { output ->
                scaled.compress(Bitmap.CompressFormat.JPEG, 85, output)
                output.toByteArray()
            }
        }
    }

    // MARK: Comic Settings

    fun chooseDirection(newDirection: ComicReadingDirection) {
        if (newDirection == direction) return
        dismissCard()
        direction = newDirection
        graph.comicStates.update(bookId) { state ->
            state.copy(directionOverride = if (newDirection == state.detectedDirection) null else newDirection)
        }
    }

    fun changePrescans(value: Boolean) {
        prescans = value
        graph.comicDefaults.prescansBalloons = value
        if (value) pageSettled(currentPage)
    }

    fun changeShowsMarkers(value: Boolean) {
        showsMarkers = value
        graph.comicDefaults.showsBalloonMarkers = value
        refreshMarkers(currentPage)
    }

    fun resetLearnedChanges() {
        graph.comicStates.update(bookId) { state ->
            state.copy(corrections = emptyMap(), notText = emptyMap())
        }
        hasLearnedChanges = graph.comicStates.state(bookId).hasLearnedChanges
        dismissCard()
        textReader?.clearCache()
        markers = emptyMap()
        pageSettled(currentPage)
        showNotice("已重置本书的改字与误标记录", forMillis = 2_000)
    }

    // MARK: Lifecycle

    private fun pageLocatorJson(page: Int, count: Int): String {
        val progress = if (count > 1) page.toDouble() / (count - 1) else 0.0
        return JSONObject()
            .put("page", page)
            .put("title", "第 ${page + 1} / $count 页")
            .put("totalProgression", progress)
            .toString()
    }

    private fun saveProgress(immediate: Boolean = false) {
        val count = (loadState as? ComicLoadState.Ready)?.pageCount ?: return
        val page = currentPage
        val progress = if (count > 1) page.toDouble() / (count - 1) else 0.0
        val locator = pageLocatorJson(page, count)
        saveJob?.cancel()
        if (immediate) {
            graph.applicationScope.launch {
                runCatching {
                    graph.repository.updateReadingProgress(bookId, locator, System.currentTimeMillis(), progress)
                }
            }
        } else {
            saveJob = scope.launch {
                delay(700)
                runCatching {
                    graph.repository.updateReadingProgress(bookId, locator, System.currentTimeMillis(), progress)
                }
            }
        }
    }

    fun resume() {
        resumedAt = System.currentTimeMillis()
    }

    fun pause() {
        val seconds = (System.currentTimeMillis() - resumedAt) / 1000.0
        resumedAt = System.currentTimeMillis()
        if (seconds in 1.0..(6 * 60 * 60.0)) {
            graph.applicationScope.launch { runCatching { graph.repository.addReadingTime(bookId, seconds) } }
        }
        saveProgress(immediate = true)
    }

    fun close() {
        readJob?.cancel()
        scanJob?.cancel()
        translateJob?.cancel()
        visionJob?.cancel()
        flashJob?.cancel()
        noticeJob?.cancel()
        aiActions.reset()
        textReader?.close()
        source?.let { runCatching { it.close() } }
        source = null
        bitmaps.evictAll()
    }
}
