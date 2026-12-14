package com.jerreader.android.comic

import android.graphics.Bitmap
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.translation.MangaPageBlockTranslation
import com.jerreader.shared.translation.MangaPageContextLine
import com.jerreader.shared.translation.MangaPageTextBlock
import com.jerreader.shared.translation.MangaPageTranslationInput
import com.jerreader.shared.translation.MangaPageTranslationPlan
import com.jerreader.shared.translation.MangaPageTranslationPolicy
import com.jerreader.shared.translation.MangaPageTranslationResult
import com.jerreader.shared.translation.PageTranslationService
import com.jerreader.shared.translation.TranslationFailure
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 整页翻译这一页？ for [page]; [message] gains the plan once the page has been
 * read. [hint] is said under it while there is no plan (as iOS): 正在识字…
 * while the page is still being read ([isReading]), or that it could not be read.
 */
data class ComicPageTranslationConfirmation(
    val page: Int,
    val message: String,
    val hint: String? = null,
    val isReading: Boolean = false
)

/** 这一页没翻成，可以再试一次 with 重试, for [page]. */
data class ComicPageTranslationFailureNotice(val page: Int)

/**
 * 整页翻译 in the comic reader (2.5.0, as iOS): the user asks, is told what
 * it sends and costs, and chooses 只翻这一页 or 本次阅读一直开着 (for as long
 * as this comic stays open; never saved). The page is then read in full
 * (through 预扫's round, which gives way to taps and stops with the page),
 * its balloons and caption boxes are sent as text only, and each translated
 * block is drawn over the page in place of its text. Translations are kept
 * by page picture and block, so a page seen again costs nothing; a corrected
 * block is the only one translated again.
 *
 * Only finished translations count: what streams in is shown as it comes but
 * kept apart ([PageRecord.provisional]) and dropped when the page is stopped,
 * turned away from or fails. A page that comes back with some blocks done and
 * then fails keeps those (and keeps them on disk) and offers 重试 for the rest.
 *
 * Everything here runs on the main thread; the service and the drawing go
 * to other threads and come back. Saving goes on [Host.persistScope], which
 * outlives the reader.
 */
internal class ComicPageTranslationController(
    private val scope: CoroutineScope,
    private val host: Host
) {
    /** What the reader around it provides. */
    interface Host {
        val bookId: String
        val bookTitle: String?
        val currentPage: Int
        val rightToLeft: Boolean
        val store: ComicPageTranslationStore
        /** Where translations are saved: the app's scope, so closing the comic does not cut a save short. */
        val persistScope: CoroutineScope
        fun service(): PageTranslationService
        /** The cache identity of [service]'s answers. */
        fun identity(service: PageTranslationService): String
        /** The AI service's name for the confirmation; null when the device translates. */
        fun providerName(): String?
        fun targetLanguage(): LanguageCode
        /** The source language fixed in the translation settings; null: judged from the page. */
        fun fixedSourceLanguage(): LanguageCode?
        /** The language [text] (what [block] reads, or its 改字) is in, as the card judges it. */
        fun languageOf(block: MangaReadBlock, text: String): LanguageCode
        fun isNotText(page: Int, bounds: ComicUnitRect): Boolean
        fun correction(page: Int, bounds: ComicUnitRect, recognized: String): String?
        suspend fun pageBitmap(page: Int): Bitmap?
        /** The fingerprint of [page]'s picture once it is prepared (cheap; no reading); null when it cannot be. */
        suspend fun pageFingerprint(page: Int): String?
        /** Has [page] read in full even with 预扫 off; [releaseText] lets it go. */
        fun requireText(page: Int)
        fun releaseText(page: Int)
        fun showNotice(message: String, forMillis: Long)
        /**
         * The blocks of [page] the service translated, each with its translation (2.10.0 读过的句子); the
         * saved ones shown again later are not announced again.
         */
        fun blocksTranslated(page: Int, blocks: List<Pair<ComicPageTranslationItem, String>>, providerIdentifier: String) {}
    }

    var confirmation by mutableStateOf<ComicPageTranslationConfirmation?>(null)
        private set

    /** 本次阅读一直开着: every page turned to is translated, for as long as this comic is open. */
    var continuous by mutableStateOf(false)
        private set

    var progress by mutableStateOf<ComicPageTranslationProgress?>(null)
        private set

    var failure by mutableStateOf<ComicPageTranslationFailureNotice?>(null)
        private set

    /** Pages showing their pictures as they are (原图), translation or not. */
    var originalPages by mutableStateOf<Set<Int>>(emptySet())
        private set

    private val tilesByPage = mutableStateMapOf<Int, List<ComicPageTranslationTile>>()

    /** A page as read for translation, and what it has been translated into. */
    private class PageRecord(var scan: ComicPageScan, var items: List<ComicPageTranslationItem>) {
        /** Block key → finished translation (from the service's final answer, or kept on disk). */
        val texts = HashMap<String, String>()
        /** Block key → translation still arriving: shown, never kept, sent as context or given to a card. */
        val provisional = HashMap<String, String>()
        /** Block key → who translated it (the result's or kept entry's provider), for the card. */
        val answeredBy = HashMap<String, String>()
        /** The service and language [texts] came from. */
        var source: ComicPageTranslationKey? = null
        /** Block key → the text a tile was drawn with, and the tile. */
        val drawn = HashMap<String, Pair<String, ComicPageTranslationTile>>()
        /** A box came back (撤销 of 这不是字, 重置) that was never read: the page is read again before it is used. */
        var stale = false

        /** What the page shows: the finished translations, and those still arriving. */
        fun shown(): Map<String, String> {
            if (provisional.isEmpty()) return texts
            val all = HashMap(provisional)
            all.putAll(texts)
            return all
        }
    }

    private val records = LinkedHashMap<Int, PageRecord>()
    /** Pages the reader had translated, shown again when turned back to. */
    private val translatedPages = HashSet<Int>()
    /** Pages whose last translation finished without failing or being stopped: only these translate edits on their own. */
    private val completedPages = HashSet<Int>()
    /** Translated pages whose record went: read again and drawn from what is kept on disk, sending nothing. */
    private val restoringPages = HashSet<Int>()
    /** Pages edited while they were being translated: looked at again once that finishes. */
    private val recheckPages = HashSet<Int>()
    /** The page being translated (or read for it), once confirmed. */
    private var target: Int? = null
    private var job: Job? = null
    private var run = 0L
    /** Looking up what the page has kept on disk before asking. */
    private var askJob: Job? = null
    /** The page being asked about and the blocks kept for it on disk (not shown until confirmed). */
    private var askedSaved: Pair<Int, Set<String>>? = null
    /**
     * A page with translations kept on disk, being read before asking: once
     * read, it is shown at once if everything is kept, otherwise the
     * confirmation counts only what is left.
     */
    private var deferredAsk: Int? = null
    private val drawing = Mutex()
    private val drawJobs = HashMap<Int, Job>()
    private val drawRequested = HashSet<Int>()
    private val stopTracker = ComicPageTranslationStopTracker()

    // MARK: What the page shows

    /** The tiles to lay over [page]: none while it shows 原图. */
    fun tiles(page: Int): List<ComicPageTranslationTile> =
        if (page in originalPages) emptyList() else tilesByPage[page].orEmpty()

    /** Whether [page] has a translation to switch to (原图／译文 shows only then). */
    fun hasTranslation(page: Int): Boolean = tilesByPage[page].orEmpty().isNotEmpty()

    fun showsTranslation(page: Int): Boolean = hasTranslation(page) && page !in originalPages

    /** Whether [page] is being read or translated now (its pill offers 停止). */
    fun isWorking(page: Int): Boolean = target == page

    /** 原图／译文. */
    fun toggle(page: Int) {
        originalPages = if (page in originalPages) originalPages - page else originalPages + page
    }

    /** A long press selects on the picture as it is. */
    fun showOriginal(page: Int) {
        if (hasTranslation(page) && page !in originalPages) originalPages = originalPages + page
    }

    /**
     * Where the translation of the block at [bounds] is set on [page] (unit
     * coordinates) while the page shows 译文, for the card's highlight to go
     * round instead of the original's columns (2.5.0, as iOS); null on 原图
     * or for a block without a tile.
     */
    fun translatedTextBounds(page: Int, bounds: ComicUnitRect): ComicUnitRect? {
        val shown = tiles(page)
        if (shown.isEmpty()) return null
        val record = records[page] ?: return null
        val item = record.items.firstOrNull { ComicPageTranslationPolicy.sameBlock(it.bounds, bounds) } ?: return null
        val tile = shown.firstOrNull { it.key == item.key } ?: return null
        return tile.textUnit ?: tile.unit
    }

    /** A block's finished translation, for its card, and who made it. */
    data class BlockTranslation(val text: String, val providerIdentifier: String)

    /**
     * The finished translation the page gave the block at [bounds] reading
     * [text], for its card; null when it has none, or when it came from
     * another service or language than the ones now set.
     */
    fun translationFor(page: Int, bounds: ComicUnitRect, text: String): BlockTranslation? {
        val record = records[page] ?: return null
        if (record.source == null || record.source != currentKey(record)) return null
        val item = ComicPageTranslationPolicy.item(record.items, bounds, text) ?: return null
        val translated = record.texts[item.key] ?: return null
        return BlockTranslation(translated, record.answeredBy[item.key] ?: DEFAULT_PROVIDER)
    }

    /**
     * 重新翻译 on the card of a block the page translated: the new answer
     * replaces the page's, on screen and on disk.
     */
    fun replaceTranslation(page: Int, bounds: ComicUnitRect, text: String, translated: String, providerIdentifier: String) {
        if (translated.isBlank()) return
        val record = records[page] ?: return
        val key = record.source ?: return
        if (key != currentKey(record)) return
        val item = ComicPageTranslationPolicy.item(record.items, bounds, text) ?: return
        if (item.key !in record.texts) return
        record.texts[item.key] = translated
        record.answeredBy[item.key] = providerIdentifier
        draw(page)
        persist(mapOf(item.key to translated), providerIdentifier, key)
    }

    // MARK: Asking

    /**
     * 整页翻译 on the top bar. While 本次阅读一直开着 is on, it turns it off.
     * Otherwise it asks first, every time, unless every block of the page is
     * already kept on this device, which is shown at once. Reading the page
     * starts meanwhile; nothing is sent.
     */
    fun request() {
        if (continuous) {
            continuous = false
            host.showNotice(ComicPageTranslationPolicy.CONTINUOUS_CLOSED, NOTICE_MILLIS)
            return
        }
        val page = host.currentPage
        if (failure?.page == page) failure = null
        askedSaved = null
        cancelDeferredAsk()
        askJob?.cancel()
        val record = records[page]?.takeUnless { it.stale }
        if (record != null) {
            checkSavedThenAsk(page, record)
            return
        }
        // Not read yet: reading starts now. A page with translations kept on
        // disk is read before asking; any other is asked about at once.
        host.requireText(page)
        askJob = scope.launch {
            val fingerprint = runCatching { host.pageFingerprint(page) }.getOrNull()
            val hasSaved = fingerprint != null && run {
                val service = host.service()
                val key = ComicPageTranslationKey(fingerprint, host.targetLanguage(), host.identity(service))
                val bookId = host.bookId
                val store = host.store
                withContext(Dispatchers.IO) {
                    runCatching { store.translations(key, bookId).isNotEmpty() }.getOrDefault(false)
                }
            }
            if (host.currentPage != page) return@launch
            val read = records[page]?.takeUnless { it.stale }
            when {
                read != null -> checkSavedThenAsk(page, read)
                hasSaved -> {
                    deferredAsk = page
                    if (target == null) progress = ComicPageTranslationProgress.Reading(page, 0, 0)
                }
                else -> confirmation = confirmationOf(page)
            }
        }
    }

    /** Stops waiting to ask about a page being read; nothing was sent. */
    private fun cancelDeferredAsk() {
        val page = deferredAsk ?: return
        deferredAsk = null
        askJob?.cancel()
        if (target == null) progress = null
        if (target != page && page !in restoringPages && confirmation?.page != page) host.releaseText(page)
    }

    /**
     * Looks up what [page] keeps on disk: all of it is shown without asking;
     * otherwise the confirmation counts only what is left to send.
     */
    private fun checkSavedThenAsk(page: Int, record: PageRecord) {
        askJob?.cancel()
        askJob = scope.launch {
            val key = currentKey(record)
            val bookId = host.bookId
            val store = host.store
            val saved = withContext(Dispatchers.IO) {
                runCatching { store.translations(key, bookId) }.getOrDefault(emptyMap())
            }
            if (host.currentPage != page || records[page] !== record) return@launch
            val itemKeys = record.items.map { it.key }.toSet()
            val known = saved.keys.filter { it in itemKeys }.toMutableSet()
            if (record.source == key) known += record.texts.keys
            val targetLanguage = key.targetLanguage
            if (record.items.isNotEmpty() &&
                ComicPageTranslationPolicy.pending(record.items, known, targetLanguage).isEmpty()
            ) {
                // Everything is kept on this device: shown at once, nothing is sent.
                confirmation = null
                askedSaved = null
                start(page)
                return@launch
            }
            askedSaved = page to known
            // Read by now: the plan replaces any hint.
            confirmation = confirmationOf(page)
        }
    }

    /** 只翻这一页 ([keepsOn] false) or 本次阅读一直开着. */
    fun confirm(keepsOn: Boolean) {
        val asked = confirmation ?: return
        confirmation = null
        askJob?.cancel()
        askedSaved = null
        continuous = keepsOn
        stopTracker.reset()
        if (asked.page == host.currentPage) start(asked.page)
    }

    /** 取消: nothing is sent; the reading started for it stops unless something else wants it. */
    fun cancelConfirmation() {
        val asked = confirmation ?: return
        confirmation = null
        askJob?.cancel()
        askedSaved = null
        if (target != asked.page && asked.page !in restoringPages) host.releaseText(asked.page)
    }

    /** 重试 on 这一页没翻成: only the blocks still without a translation are sent. */
    fun retry() {
        val failed = failure ?: return
        failure = null
        if (failed.page == host.currentPage) start(failed.page)
    }

    /**
     * 停止 on the progress pill: the page stops being read or translated; what
     * was still arriving goes, what was finished stays.
     */
    fun stop() {
        if (deferredAsk != null) {
            cancelDeferredAsk()
            return
        }
        val page = target ?: return
        abandonTarget()
        completedPages -= page
        draw(page)
    }

    private fun message(page: Int): String {
        val name = host.providerName()
        return ComicPageTranslationPolicy.confirmationMessage(name, if (name == null) null else plan(page))
    }

    /**
     * The confirmation for [page] (as iOS): its message and, while there is no
     * plan, a hint under it: 正在识字… while the page is still being read for an
     * AI service (the device shows no plan, so says nothing), or that the page
     * could not be read ([unreadable]).
     */
    private fun confirmationOf(page: Int, unreadable: Boolean = false): ComicPageTranslationConfirmation {
        val isReading = !unreadable && records[page]?.takeUnless { it.stale } == null
        val hint: String? = when {
            unreadable -> ComicPageTranslationPolicy.UNREADABLE_HINT
            isReading && host.providerName() != null -> ComicPageTranslationPolicy.READING_HINT
            else -> null
        }
        return ComicPageTranslationConfirmation(page, message(page), hint, isReading)
    }

    /** What the page would cost, the blocks kept on disk left out; null until it has been read. */
    private fun plan(page: Int): MangaPageTranslationPlan? {
        val record = records[page]?.takeUnless { it.stale } ?: return null
        val key = currentKey(record)
        val known = HashSet<String>()
        if (record.source == key) known += record.texts.keys
        askedSaved?.takeIf { it.first == page }?.let { known += it.second }
        val source = ComicPageTranslationPolicy.sourceLanguage(host.fixedSourceLanguage(), record.items, key.targetLanguage)
            ?: return null
        if (source == key.targetLanguage) return null
        val pending = ComicPageTranslationPolicy.pending(record.items, known, key.targetLanguage)
        if (pending.isEmpty()) return null
        return runCatching { host.service().pageTranslationPlan(input(page, pending, record, source)) }.getOrNull()
    }

    // MARK: Pages

    /** The pager settled on [page]: another page's work stops; 一直开着 starts this one. */
    fun pageSettled(page: Int) {
        confirmation?.takeIf { it.page != page }?.let { cancelConfirmation() }
        if (deferredAsk != null && deferredAsk != page) cancelDeferredAsk()
        if (target != null && target != page) abandonTarget()
        restoringPages.filter { it != page }.forEach { far ->
            restoringPages.remove(far)
            host.releaseText(far)
        }
        recheckPages.retainAll { it == page }
        if (failure?.page != page) failure = null
        // Tiles still being drawn for other pages: no longer wanted.
        drawJobs.keys.filter { it != page }.forEach { other ->
            drawJobs.remove(other)?.cancel()
            drawRequested.remove(other)
        }
        // Only the pages around this one keep their pictures.
        tilesByPage.keys.filter { it !in page - 1..page + 1 }.forEach { far ->
            tilesByPage.remove(far)
            records[far]?.drawn?.clear()
        }
        when {
            continuous && target != page -> start(page)
            page in translatedPages && target != page -> restore(page)
        }
    }

    /**
     * Shows [page]'s translation again: from memory when its record is still
     * there (checked against the service and language now set), otherwise the
     * page is read again and drawn from what is kept on disk. Nothing is sent.
     */
    private fun restore(page: Int) {
        val record = records[page]
        if (record != null && !record.stale) {
            translate(page, sends = false)
        } else {
            restoringPages += page
            host.requireText(page)
        }
    }

    /** The reading of [page] has done [done] of [total] blocks. */
    fun scanProgress(page: Int, done: Int, total: Int) {
        if ((target == page || deferredAsk == page) && records[page]?.stale != false) {
            progress = ComicPageTranslationProgress.Reading(page, done, total)
        }
    }

    /** [scan] is the page read in full. */
    fun scanned(scan: ComicPageScan) {
        val page = scan.page
        host.releaseText(page)
        val items = itemsOf(scan, page)
        val existing = records[page]
        // The record keeps its translations and tiles only for the same picture;
        // its scan and blocks are always replaced together.
        val record = if (existing != null && existing.scan.fingerprint == scan.fingerprint) {
            existing.scan = scan
            existing.items = items
            existing.stale = false
            existing
        } else {
            PageRecord(scan, items)
        }
        records.remove(page)
        records[page] = record
        while (records.size > KEPT_PAGES) {
            val oldest = records.keys.firstOrNull { it != host.currentPage && it != target } ?: break
            records.remove(oldest)
            tilesByPage.remove(oldest)
        }
        if (deferredAsk == page) {
            deferredAsk = null
            if (target == null) progress = null
            checkSavedThenAsk(page, record)
        } else if (confirmation?.page == page) {
            checkSavedThenAsk(page, record)
        }
        when {
            target == page -> translate(page, sends = true)
            restoringPages.remove(page) -> translate(page, sends = false)
        }
    }

    /**
     * Reading [page] for 整页翻译 failed (the page could not be prepared, the
     * reader gave up): the progress does not hang, the page offers 重试.
     */
    fun scanFailed(page: Int) {
        host.releaseText(page)
        if (deferredAsk == page) {
            // Could not read it: ask anyway, without the plan.
            deferredAsk = null
            if (target == null) progress = null
            confirmation = confirmationOf(page, unreadable = true)
            return
        }
        // Asked while it was being read: 正在识字… gives way to saying it
        // could not be read (confirming reads it again).
        if (confirmation?.page == page) confirmation = confirmationOf(page, unreadable = true)
        if (restoringPages.remove(page)) return
        if (target != page) return
        job?.cancel()
        job = null
        run += 1
        target = null
        progress = null
        completedPages -= page
        failure = ComicPageTranslationFailureNotice(page)
    }

    // MARK: Edits (改字, 这不是字, their 撤销, 重置, the direction)

    /**
     * A block of [page] was marked as not text: its translation goes from the
     * page, but stays on disk, so 撤销 brings it straight back.
     */
    fun markedNotText(page: Int) {
        refresh(page, invalidates = false)
    }

    /** A block of [page] was corrected: its old translation is forgotten and, on a page translated in full, the new text is sent. */
    fun corrected(page: Int) {
        refresh(page, invalidates = true)
    }

    /** 撤销 of 这不是字 at [bounds]: the block's kept translation comes back (read again if the box never was). */
    fun undidNotText(page: Int, bounds: ComicUnitRect) {
        val record = records[page] ?: return
        if (record.scan.blocks.any { ComicPageTranslationPolicy.sameBlock(it.bounds, bounds) }) {
            refresh(page, invalidates = false)
            return
        }
        // The box was left out when the page was read: read the page again;
        // the tiles stay until the new ones are drawn.
        record.stale = true
        followUp(page)
    }

    /** 重置: every 改字 and 这不是字 went. Corrected blocks are forgotten; pages are read again before they are used. */
    fun reset() {
        for (page in records.keys.toList()) {
            refresh(page, invalidates = true, followsUp = false)
            records[page]?.stale = true
        }
        followUp(host.currentPage)
    }

    /** The reading direction changed: the blocks are numbered again; nothing else changes. */
    fun directionChanged() {
        for (page in records.keys.toList()) refresh(page, invalidates = false, followsUp = false)
    }

    private fun refresh(page: Int, invalidates: Boolean, followsUp: Boolean = true) {
        val record = records[page] ?: return
        val before = record.items
        val after = itemsOf(record.scan, page)
        record.items = after
        val stale = ComicPageTranslationPolicy.staleKeys(before, after)
        if (stale.isNotEmpty()) {
            record.texts.keys.removeAll(stale)
            record.provisional.keys.removeAll(stale)
            record.answeredBy.keys.removeAll(stale)
            record.drawn.keys.removeAll(stale)
            if (invalidates) {
                val fingerprint = record.scan.fingerprint
                val bookId = host.bookId
                val store = host.store
                host.persistScope.launch(Dispatchers.IO) {
                    runCatching { store.invalidate(stale, fingerprint, bookId) }
                }
            }
        }
        draw(page)
        if (followsUp) followUp(page)
    }

    /**
     * After an edit of [page] on screen: a page being translated looks again
     * once it finishes; a page translated in full sends what is new (blocks
     * kept on disk come back without a request); any other translated page
     * shows what is kept and sends nothing.
     */
    private fun followUp(page: Int) {
        if (page != host.currentPage || page !in translatedPages) return
        if (target == page) {
            recheckPages += page
            return
        }
        val record = records[page]
        if (page in completedPages) {
            val pending = record?.let { ComicPageTranslationPolicy.pending(it.items, it.texts.keys, host.targetLanguage()) }
            if (record == null || record.stale || !pending.isNullOrEmpty()) start(page)
        } else {
            restore(page)
        }
    }

    fun close() {
        job?.cancel()
        job = null
        askJob?.cancel()
        deferredAsk = null
        drawJobs.values.forEach { it.cancel() }
        drawJobs.clear()
        drawRequested.clear()
        target = null
        progress = null
    }

    private fun itemsOf(scan: ComicPageScan, page: Int): List<ComicPageTranslationItem> =
        ComicPageTranslationPolicy.items(
            scan,
            rightToLeft = host.rightToLeft,
            isNotText = { bounds -> host.isNotText(page, bounds) },
            correction = { bounds, recognized -> host.correction(page, bounds, recognized) },
            languageOf = { block, text -> host.languageOf(block, text) }
        )

    private fun currentKey(record: PageRecord): ComicPageTranslationKey {
        val service = host.service()
        return ComicPageTranslationKey(
            pageFingerprint = record.scan.fingerprint,
            targetLanguage = host.targetLanguage(),
            providerVersion = host.identity(service)
        )
    }

    private fun persist(texts: Map<String, String>, source: String, key: ComicPageTranslationKey) {
        if (texts.isEmpty()) return
        val bookId = host.bookId
        val store = host.store
        host.persistScope.launch(Dispatchers.IO) {
            runCatching { store.save(texts, source, key, bookId) }
        }
    }

    // MARK: Translating

    private fun start(page: Int) {
        job?.cancel()
        job = null
        run += 1
        failure = null
        target = page
        translatedPages += page
        completedPages -= page
        restoringPages -= page
        originalPages = originalPages - page
        val record = records[page]
        if (record != null && !record.stale) {
            translate(page, sends = true)
        } else {
            progress = ComicPageTranslationProgress.Reading(page, 0, 0)
            host.requireText(page)
        }
    }

    /** Leaves the page being worked on: its request stops, what was still arriving goes. */
    private fun abandonTarget() {
        val page = target ?: return
        job?.cancel()
        job = null
        run += 1
        records[page]?.provisional?.clear()
        host.releaseText(page)
        target = null
        progress = null
        recheckPages -= page
    }

    private fun input(
        page: Int,
        blocks: List<ComicPageTranslationItem>,
        record: PageRecord,
        source: LanguageCode
    ): MangaPageTranslationInput = MangaPageTranslationInput(
        blocks = blocks.map { MangaPageTextBlock(it.number, it.text, it.isVertical, it.isCaption) },
        sourceLanguage = source,
        targetLanguage = host.targetLanguage(),
        bookTitle = host.bookTitle,
        previousPageTail = previousTail(page)
    )

    /** The previous page's last three blocks, with their finished translations. */
    private fun previousTail(page: Int): List<MangaPageContextLine> {
        val previous = records[page - 1] ?: return emptyList()
        return ComicPageTranslationPolicy.tail(previous.items, previous.texts)
    }

    /** Shows what is kept for [page], then ([sends]) sends the blocks with no translation yet. */
    private fun translate(page: Int, sends: Boolean) {
        val record = records[page] ?: return
        job?.cancel()
        val serial = ++run
        job = scope.launch {
            val service = host.service()
            val targetLanguage = host.targetLanguage()
            val key = ComicPageTranslationKey(
                pageFingerprint = record.scan.fingerprint,
                targetLanguage = targetLanguage,
                providerVersion = host.identity(service)
            )
            if (record.source != key) {
                // Another service or language: what was shown came from elsewhere.
                record.texts.clear()
                record.answeredBy.clear()
                record.drawn.clear()
                record.source = key
            }
            record.provisional.clear()
            val bookId = host.bookId
            val store = host.store
            val saved = withContext(Dispatchers.IO) {
                runCatching { store.translations(key, bookId) }.getOrDefault(emptyMap())
            }
            if (serial != run || records[page] !== record) return@launch
            val keys = record.items.map { it.key }.toSet()
            saved.forEach { (blockKey, entry) ->
                if (blockKey in keys) {
                    record.texts[blockKey] = entry.text
                    record.answeredBy[blockKey] = entry.source
                }
            }
            draw(page)
            if (!sends) return@launch
            if (record.items.isEmpty()) {
                finish(page, completed = true)
                host.showNotice(NOTHING_TO_TRANSLATE, NOTICE_MILLIS)
                return@launch
            }
            if (ComicPageTranslationPolicy.pending(record.items, record.texts.keys).isEmpty()) {
                stopTracker.succeeded()
                finish(page, completed = true)
                return@launch
            }
            val source = ComicPageTranslationPolicy.sourceLanguage(host.fixedSourceLanguage(), record.items, targetLanguage)
            val pending = ComicPageTranslationPolicy.pending(record.items, record.texts.keys, targetLanguage)
            if (source == null || source == targetLanguage) {
                finish(page, completed = true)
                host.showNotice(SAME_LANGUAGE, NOTICE_MILLIS)
                return@launch
            }
            if (pending.isEmpty()) {
                // What is left is already in the target language.
                stopTracker.succeeded()
                finish(page, completed = true)
                return@launch
            }
            val input = input(page, pending, record, source)
            progress = ComicPageTranslationProgress.Translating(page)
            val byNumber = pending.associateBy { it.number }
            val lastActivity = AtomicLong(System.nanoTime())
            val onPartial: (List<MangaPageBlockTranslation>) -> Unit = { blocks ->
                // A finished block gives the service its idle time again.
                lastActivity.set(System.nanoTime())
                // Possibly off the main thread: back onto it, in order.
                scope.launch { applyPartial(page, serial, byNumber, blocks) }
            }
            val idleMillis = if (host.providerName() == null) DEVICE_IDLE_TIMEOUT_MILLIS else AI_IDLE_TIMEOUT_MILLIS
            val result = try {
                withinLimits(idleMillis, lastActivity) {
                    // The service reaches the network, and ML Kit blocks while it prepares.
                    withContext(Dispatchers.IO) { service.translatePage(input, onPartial) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                if (serial != run) return@launch
                run += 1
                Log.w(LOG_TAG, "page $page was not translated", error)
                record.provisional.clear()
                draw(page)
                finish(page, completed = false)
                failed(page, error, service)
                return@launch
            }
            if (serial != run || records[page] !== record) return@launch
            run += 1
            finished(page, record, key, byNumber, result, service)
        }
    }

    /**
     * The service's final answer: its blocks replace what was arriving and are
     * kept; a block that did not come back keeps its original text. A failure
     * after some blocks ([MangaPageTranslationResult.failure]) keeps those and
     * offers 重试 for the rest.
     */
    private fun finished(
        page: Int,
        record: PageRecord,
        key: ComicPageTranslationKey,
        byNumber: Map<Int, ComicPageTranslationItem>,
        result: MangaPageTranslationResult,
        service: PageTranslationService
    ) {
        val done = HashMap<String, String>()
        result.translations.forEach { (number, text) ->
            val item = byNumber[number] ?: return@forEach
            if (text.isNotBlank()) done[item.key] = text
        }
        record.provisional.clear()
        record.texts.putAll(done)
        done.keys.forEach { record.answeredBy[it] = result.providerIdentifier }
        draw(page)
        persist(done, result.providerIdentifier, key)
        host.blocksTranslated(
            page,
            byNumber.values.mapNotNull { item -> done[item.key]?.let { item to it } },
            result.providerIdentifier
        )
        val error = result.failure
        if (error != null) {
            Log.w(LOG_TAG, "page $page was translated in part", error)
            finish(page, completed = false)
            failed(page, error, service)
        } else {
            stopTracker.succeeded()
            finish(page, completed = true)
        }
    }

    /**
     * Runs [work] within the page's limits: [PAGE_TIMEOUT_MILLIS] in all, and
     * [idleMillis] without a block finishing ([lastActivity] is touched by each).
     */
    private suspend fun withinLimits(
        idleMillis: Long,
        lastActivity: AtomicLong,
        work: suspend () -> MangaPageTranslationResult
    ): MangaPageTranslationResult {
        val result = withTimeoutOrNull(PAGE_TIMEOUT_MILLIS) {
            coroutineScope {
                val watchdog = launch {
                    while (true) {
                        val quietMillis = (System.nanoTime() - lastActivity.get()) / 1_000_000
                        val left = idleMillis - quietMillis
                        if (left <= 0) throw ComicPageTranslationTimeout()
                        delay(left)
                    }
                }
                try {
                    work()
                } finally {
                    watchdog.cancel()
                }
            }
        }
        return result ?: throw ComicPageTranslationTimeout()
    }

    private fun applyPartial(
        page: Int,
        serial: Long,
        byNumber: Map<Int, ComicPageTranslationItem>,
        blocks: List<MangaPageBlockTranslation>
    ) {
        if (serial != run || target != page) return
        val record = records[page] ?: return
        var changed = false
        for (block in blocks) {
            val item = byNumber[block.number] ?: continue
            if (block.text.isBlank() || item.key in record.texts || record.provisional[item.key] == block.text) continue
            record.provisional[item.key] = block.text
            changed = true
        }
        if (changed) draw(page)
    }

    /**
     * [page] failed with [error]. A lasting failure (or, while 一直开着, the
     * same kind on two pages in a row) stops 整页翻译 and says why; any
     * other offers 重试.
     */
    private fun failed(page: Int, error: Throwable, service: PageTranslationService) {
        val lasting = runCatching { service.stopsContinuousTranslation(error) }.getOrDefault(false) ||
            MangaPageTranslationPolicy.stopsContinuousTranslation(error)
        val category = runCatching { MangaPageTranslationPolicy.failureCategory(error) }
            .getOrDefault(error::class.java.name)
        val repeated = stopTracker.failed(page, category, lasting)
        if (lasting || (continuous && repeated)) {
            continuous = false
            val reason = error.message?.trim()?.takeIf(String::isNotEmpty)
                ?: TranslationFailure.ServiceUnavailable.message
                ?: "翻译服务暂时不可用。"
            host.showNotice(ComicPageTranslationPolicy.stoppedMessage(reason), STOP_NOTICE_MILLIS)
        } else {
            failure = ComicPageTranslationFailureNotice(page)
        }
    }

    private fun finish(page: Int, completed: Boolean) {
        if (target == page) {
            target = null
            progress = null
        }
        if (completed) completedPages += page else completedPages -= page
        // Edits made while the page was translated: what they changed is sent now.
        if (recheckPages.remove(page) && completed && page == host.currentPage) {
            val record = records[page]
            val pending = record?.let { ComicPageTranslationPolicy.pending(it.items, it.texts.keys, host.targetLanguage()) }
            if (record == null || record.stale || !pending.isNullOrEmpty()) start(page)
        }
    }

    // MARK: Drawing

    /**
     * Draws the tiles [page] lacks (new or changed text) and drops those of
     * blocks gone; one page at a time. Requests while a pass runs are folded
     * into one more pass.
     */
    private fun draw(page: Int) {
        if (records[page] == null) return
        drawRequested += page
        if (drawJobs[page]?.isActive == true) return
        drawJobs[page] = scope.launch {
            while (drawRequested.remove(page)) {
                drawing.withLock { drawPass(page) }
            }
            if (drawJobs[page] === coroutineContext[Job]) drawJobs.remove(page)
        }
    }

    private suspend fun drawPass(page: Int) {
        val record = records[page] ?: run {
            tilesByPage.remove(page)
            return
        }
        // The scan and its blocks are replaced together; keep the pair this pass started with.
        val scan = record.scan
        val items = record.items
        val keys = items.map { it.key }.toSet()
        val shownAtStart = record.shown()
        record.drawn.keys.retainAll { it in keys && it in shownAtStart }
        publish(page, record)
        if (shownAtStart.isEmpty()) return
        val bitmap = host.pageBitmap(page) ?: return
        val language = record.source?.targetLanguage ?: host.targetLanguage()
        for (item in items) {
            if (records[page] !== record || record.scan !== scan) return
            val text = record.shown()[item.key] ?: continue
            // 2.9.0: a block already in the target language (已是中文) stays as the page has it, whatever was kept for it.
            if (ComicPageTranslationPolicy.isAlreadyInTarget(item.language, language)) continue
            if (record.drawn[item.key]?.first == text) continue
            val erase = scan.blocks.getOrNull(item.scanIndex)?.erase ?: continue
            val tile = withContext(Dispatchers.Default) {
                runCatching {
                    ComicPageTranslationRenderer.render(bitmap, scan, erase, item.key, text, language)
                }.onFailure { Log.w(LOG_TAG, "block ${item.number} of page $page was not drawn", it) }
                    .getOrNull()
            } ?: continue
            if (records[page] !== record || record.shown()[item.key] != text) continue
            record.drawn[item.key] = text to tile
            publish(page, record)
        }
        // Blocks whose translation went meanwhile (改字, 这不是字, a stopped page).
        val shown = record.shown()
        record.drawn.keys.retainAll { it in shown }
        publish(page, record)
    }

    private fun publish(page: Int, record: PageRecord) {
        if (records[page] !== record) return
        val tiles = record.items.mapNotNull { record.drawn[it.key]?.second }
        if (tiles.isEmpty()) tilesByPage.remove(page) else tilesByPage[page] = tiles
    }

    private class ComicPageTranslationTimeout : Exception("请求超时")

    companion object {
        private const val LOG_TAG = "JerreaderPageTranslate"
        /** Who a kept translation came from when nothing says. */
        const val DEFAULT_PROVIDER = "comic-page-translation"
        /** The whole page, every request included. */
        const val PAGE_TIMEOUT_MILLIS = 240_000L
        /** How long an AI service may go without finishing a block (as iOS). */
        const val AI_IDLE_TIMEOUT_MILLIS = 70_000L
        /** The same for on-device translation, whose models may still be preparing. */
        const val DEVICE_IDLE_TIMEOUT_MILLIS = 180_000L
        /** Pages whose reading and translations are kept in memory. */
        private const val KEPT_PAGES = 6
        private const val NOTICE_MILLIS = 2_400L
        private const val STOP_NOTICE_MILLIS = 5_000L
        const val NOTHING_TO_TRANSLATE = "这一页没有找到要翻译的对白框。"
        const val SAME_LANGUAGE = "原文已经是目标语言，不需要翻译。"
    }
}
