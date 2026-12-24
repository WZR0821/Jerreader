package com.jerreader.android.reader

import android.graphics.PointF
import android.graphics.RectF
import android.net.Uri
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.webkit.WebMessage
import android.webkit.WebMessagePort
import android.webkit.WebView
import com.jerreader.android.translation.AndroidTranslationSettingsStore
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.library.ReaderAppearance
import com.jerreader.shared.library.ReaderSelectionRect
import com.jerreader.shared.library.ReaderSelectionRectMerger
import com.jerreader.shared.library.ReaderSelectionVisualStyle
import com.jerreader.shared.library.ReaderTapArbitration
import com.jerreader.shared.library.ReaderTextOrientation
import com.jerreader.shared.translation.QuickTranslationUnit
import com.jerreader.shared.translation.ReaderSentenceSegmenter
import com.jerreader.shared.translation.ReaderTextNormalizer
import com.jerreader.shared.translation.ReaderTranslationContext
import com.jerreader.shared.translation.TranslationFailure
import com.jerreader.shared.translation.TranslationInputPolicy
import com.jerreader.shared.translation.ReadingOrigin
import com.jerreader.shared.translation.TranslationRequest
import com.jerreader.shared.translation.TranslationService
import com.jerreader.shared.ui.TranslationCardState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.json.JSONTokener
import org.readium.r2.navigator.Selection
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.navigator.input.InputListener
import org.readium.r2.navigator.input.TapEvent
import org.readium.r2.navigator.util.BaseActionModeCallback
import org.readium.r2.shared.ExperimentalReadiumApi

@OptIn(ExperimentalReadiumApi::class)
class ReaderTapTranslationController(
    private val scope: CoroutineScope,
    private val translationService: TranslationService,
    private val settings: AndroidTranslationSettingsStore,
    private val bookLanguageHint: () -> LanguageCode?,
    private val onStateChanged: (TranslationCardState) -> Unit,
    private val onLookupRequested: (() -> Unit)? = null,
    private val onShortTapWordRequested: (() -> Unit)? = null,
    private val onAnnotateRequested: (() -> Unit)? = null,
    private val onHapticFeedback: (() -> Unit)? = null,
    private val onHighlightChanged: ((List<RectF>) -> Unit)? = null,
    private val onSelectionInvalidated: (() -> Unit)? = null,
    private val appearance: () -> ReaderAppearance = { ReaderAppearance() },
    /**
     * A quick-translation tap that found nothing to translate, so the reader
     * can show or hide its bars the way iOS does for an empty hit.
     */
    private val onBlankTap: (() -> Unit)? = null,
    /**
     * 2.10.0: what a tap does while a window is open, and the edges that turn
     * the page, are decided by [ReaderTapArbitration] through this gate (it
     * replaced the 16% edge zone and the 同一下既关又译 of earlier versions).
     * Null in tests that drive the controller without a reader.
     */
    private val tapGate: ReaderWindowTapGate? = null,
    /**
     * Where the finger of the last press on a page came down (the page WebView's pixels), or null.
     * A long press on a vertical page selects several columns, and its window keeps clear of
     * the one under this point, not of the whole selection (2.10.0).
     */
    private val longPressPoint: () -> PointF? = { null },
    private val timeSource: () -> Long = System::currentTimeMillis,
    /** Where the reader is, for 读过的句子 (2.10.0): the book and its position; null in tests without a reader. */
    private val readingOrigin: (() -> ReadingOrigin?)? = null,
    private val onTranslationStarted: () -> Unit = {},
    /** 减弱动态效果: a tapped sentence takes its colour at once. */
    private val reducesMotion: () -> Boolean = { false }
) {
    private var navigator: EpubNavigatorFragment? = null
    private var translationJob: Job? = null
    private var lastRequest: TranslationRequest? = null
    /**
     * The request the card on screen was made from (or null without one): its
     * languages are what the card's 语言 row shows against what was picked there (2.9.0).
     */
    internal val activeRequest: TranslationRequest? get() = lastRequest
    private var lastTapPoint: PointF? = null
    private var requestToken = 0L
    private var currentIdentity: String? = null
    private var currentState: TranslationCardState? = null
    private val manualRetryAt = mutableMapOf<String, Long>()

    /**
     * WebView's selection menus opened so far, and the one open now. Tests
     * use them to tell that a long press kept WebView's own selection: one
     * made from script gets no menu.
     */
    var selectionMenusOpened = 0
        private set
    private var openSelectionMenu: ActionMode? = null

    internal fun closeSelectionMenuForTesting() {
        openSelectionMenu?.finish()
    }

    /**
     * 2.10.0 长按直接出窗口: a long press selects as before, but its system menu
     * (翻译、查词、划线/批注) is gone. The action mode is still made, empty,
     * because WebView drops the selection (and its handles) when none can be
     * started; the window opens at once, with 划线 and 拷贝 in its action row,
     * and follows the selection while its handles are dragged
     * ([followSelection]).
     */
    val selectionActionModeCallback: ActionMode.Callback = object : BaseActionModeCallback() {
        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
            // The system action mode is created after WebView has a native
            // Range. Install our ruby-aware overlay at that point as well as
            // during attach, because a selection can be created by a long
            // press before the Readium page finishes settling.
            installNativeSelectionBridge()
            // A selection by hand: the wash of an earlier tap must not lie over it (SPEC 9.4).
            navigator?.let { reader -> scope.launch { reader.evaluateJavascript(ReaderTapEffect.STOP_SCRIPT) } }
            tapGate?.noteLongPress()
            selectionMenusOpened += 1
            openSelectionMenu = mode
            menu.clear()
            // Some WebView builds make the action mode again after a handle is let go: the
            // window already following this selection stays as it is (and where the reader put it).
            if (selectionFollowJob?.isActive != true) openSelectionWindow()
            else selectionSignals?.trySend(Unit)
            return true
        }

        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean = false

        override fun onDestroyActionMode(mode: ActionMode) {
            // Android can rebuild ActionMode when a handle moves or our card appears.
            // The DOM range owns the session, not the transient system menu.
            if (openSelectionMenu !== mode) return
            openSelectionMenu = null
            selectionSignals?.trySend(Unit)
        }
    }

    /** What opened the window on screen: a tap on a sentence, or a selection (long press and its handles). */
    var trigger: ReaderWindowTrigger = ReaderWindowTrigger.TAP
        private set

    private var selectionFollowJob: Job? = null
    private var selectionSignals: Channel<Unit>? = null
    private var selectionSession = 0L
    internal val selecting get() = selectionFollowJob?.isActive == true

    private fun stopFollowing() {
        selectionSession++
        selectionSignals = null
        selectionFollowJob?.cancel()
        selectionFollowJob = null
    }

    /**
     * The tile (device px, page coordinates as the highlight's) of the line or
     * column a tap landed on; null for a selection, which has no tapped line.
     */
    var focusRect: RectF? = null
        private set

    /** The long press's window: this selection translated, then followed while its handles move. */
    private fun openSelectionWindow() {
        trigger = ReaderWindowTrigger.SELECTION
        focusRect = null
        // As the 翻译 item did: the window of an earlier tap goes first.
        invalidateForNewTap()
        translationJob = scope.launch {
            anchorToSelectedColumn()
            translateCurrentSelection()
        }
        stopFollowing()
        val session = selectionSession
        val signals = Channel<Unit>(Channel.CONFLATED)
        selectionSignals = signals
        selectionFollowJob = scope.launch { followSelection(session, signals) }
    }

    /**
     * The handles change the selection with no event Readium passes on, so the page tells us itself
     * (2.10.0, replacing a read every 300 ms): the selection bridge's script posts a note through a
     * message channel this opens on each page WebView ([openSelectionMoves]) whenever the page's
     * selection changes or the page scrolls or resizes (`selectionchange`, `scroll`, `resize`). A
     * move is acted on once no further one has come for [SELECTION_SETTLE_MILLIS], when the text is
     * read and, if it is new, translated again, which the window answers by changing its content,
     * not its place (a reader who dragged it keeps it there, [ReaderWindowFollow]). Nothing runs
     * while the selection stands still; a selection that is gone ends the following.
     */
    private suspend fun followSelection(session: Long, moves: Channel<Unit>) {
        val reader = navigator ?: return
        val resource = reader.currentLocator.value.href
        var shown = reader.currentSelection()?.locator?.text?.highlight
        val ports = openSelectionMoves(moves)
        try {
            // Catch a change between the opening read and delivery of the message port.
            moves.trySend(Unit)
            while (session == selectionSession && reader === navigator) {
                moves.receive()
                while (withTimeoutOrNull(SELECTION_SETTLE_MILLIS) { moves.receive() } != null) { /* coalesce */ }
                if (resource != reader.currentLocator.value.href) return
                val selection = reader.currentSelection()
                val now = selection?.locator?.text?.highlight
                followDiagnosticsForTesting = "read ${++followReadsForTesting}: selection=${selection != null} length=${now?.length} " +
                    "shownLength=${shown?.length} same=${now == shown}"
                if (now.isNullOrBlank()) {
                    // A collapsed interim range is normal during a handle handoff.
                    if (openSelectionMenu == null) {
                        if (withTimeoutOrNull(450L) { moves.receive() } == null && reader.currentSelection() == null) return
                        moves.trySend(Unit)
                    }
                    continue
                }
                if (now == shown && (lastRequest != null || translationJob?.isActive == true)) continue
                shown = now
                requestToken++
                translationJob?.cancel()
                translationJob = scope.launch {
                    anchorToSelectedColumn()
                    if (session == selectionSession && reader === navigator && reader.currentLocator.value.href == resource) {
                        translateSelection(selection)
                    }
                }
            }
        } finally {
            if (selectionSignals === moves) selectionSignals = null
            ports.forEach { port -> runCatching { port.close() } }
        }
    }

    /** What the last read of the followed selection found (lengths only), and how many reads there were, for the device tests. */
    internal var followDiagnosticsForTesting = ""
        private set
    private var followReadsForTesting = 0

    /** Notes the page has posted about its selection moving, for the device tests. */
    internal var selectionMovesForTesting = 0
        private set

    /**
     * Opens a message channel to every page WebView of the reader and hands the page the other end
     * (the selection bridge's script keeps it as `__jerreaderSelectionPort`, see
     * [nativeSelectionBridgeScript]); what the pages post on it lands in [moves]. A page without
     * the bridge ignores the message. Posting works on a page that is already showing, which
     * `addJavascriptInterface` does not.
     */
    private suspend fun openSelectionMoves(moves: Channel<Unit>): List<WebMessagePort> {
        val target = navigator ?: return emptyList()
        // A page the bridge has not reached yet gets it first (as ensureNativeSelectionBridge does).
        if (target.evaluateJavascript("typeof globalThis.__jerreaderSelectionPortListener === 'function'") != "true") {
            target.evaluateJavascript(nativeSelectionBridgeScript())
        }
        val ports = mutableListOf<WebMessagePort>()
        fun visit(view: View) {
            if (view is WebView) {
                val channel = view.createWebMessageChannel()
                channel[0].setWebMessageCallback(object : WebMessagePort.WebMessageCallback() {
                    override fun onMessage(port: WebMessagePort, message: WebMessage?) {
                        if (selectionSignals !== moves || !view.isShown) return
                        selectionMovesForTesting += 1
                        moves.trySend(Unit)
                    }
                })
                view.postWebMessage(WebMessage(SELECTION_PORT_MESSAGE, arrayOf(channel[1])), Uri.parse("*"))
                ports += channel[0]
                return
            }
            if (view is ViewGroup) for (index in 0 until view.childCount) visit(view.getChildAt(index))
        }
        visit(target.publicationView)
        return ports
    }

    /**
     * 竖排 long press (2.10.0): a selection across several columns is one tall frame, and a
     * window beside it would cover the column the finger is on. The page says where the
     * selection's boxes are; the one nearest the press becomes [focusRect] and the boxes
     * anchor the window, as a tap's tiles do. A horizontal page is left as it was: its
     * window is anchored by Readium's selection rectangle.
     */
    private suspend fun anchorToSelectedColumn() {
        val navigator = navigator ?: return
        val raw = navigator.evaluateJavascript(selectionBoxesScript()) ?: return
        val json = decodeJson(raw) ?: return
        val vertical = json.optBoolean("vertical") || appearance().orientation == ReaderTextOrientation.VERTICAL
        if (!vertical) return
        val tiles = ReaderSelectionRectMerger.merge(parseSelectionRects(json.optJSONArray("rects")), vertical = true)
            .map(::toDeviceRect)
        if (tiles.isEmpty()) return
        val press = longPressPoint()
        focusRect = press?.let { point ->
            tiles.minByOrNull { tile ->
                val dx = maxOf(tile.left - point.x, 0f, point.x - tile.right)
                val dy = maxOf(tile.top - point.y, 0f, point.y - tile.bottom)
                dx * dx + dy * dy
            }
        }
        onHighlightChanged?.invoke(tiles)
    }

    /** The native selection's client boxes (CSS pixels) and whether the page runs top to bottom. */
    private fun selectionBoxesScript(): String = """
        (() => {
          const selection = window.getSelection();
          if (!selection || !selection.rangeCount) return null;
          const range = selection.getRangeAt(0);
          const node = range.commonAncestorContainer;
          const element = node.nodeType === Node.ELEMENT_NODE ? node : node.parentElement;
          const style = element ? getComputedStyle(element) : null;
          const mode = style ? (style.writingMode || style.webkitWritingMode || '').toString() : '';
          const rects = Array.from(range.getClientRects())
            .filter((rect) => rect.width > 0.5 || rect.height > 0.5)
            .map((rect) => ({x: rect.left, y: rect.top, w: rect.width, h: rect.height}));
          return JSON.stringify({vertical: /^(vertical|sideways|tb)/i.test(mode), rects: rects});
        })()
    """.trimIndent()

    /** Test evidence: the taps Readium handed to this controller. */
    internal var tapEventsForTesting = 0
        private set

    private val inputListener = object : InputListener {
        override fun onTap(event: TapEvent): Boolean {
            tapEventsForTesting += 1
            val preferences = settings.preferences.value
            if (!preferences.quickTranslationEnabled) return false
            tapGate?.let { gate ->
                val view = navigator?.publicationView ?: return false
                val density = view.resources.displayMetrics.density.takeIf { it > 0f } ?: 1f
                if (view.width <= 0) return false
                val action = gate.handle(
                    xDp = (event.point.x / density).toDouble(),
                    viewWidthDp = (view.width / density).toDouble(),
                    tapTranslate = true,
                    edgeTapNoPageTurn = preferences.disablesTapPageTurnsDuringQuickTranslation
                )
                when (action) {
                    ReaderTapArbitration.Action.TRANSLATE,
                    ReaderTapArbitration.Action.TOGGLE_BARS,
                    ReaderTapArbitration.Action.LOOKUP_WORD -> Unit
                    // Readium filters links before this listener; if it ever got one, it is not ours.
                    ReaderTapArbitration.Action.FOLLOW_LINK -> return false
                    // Closed the window, turned the page, or a tap that does nothing (a protection window).
                    else -> return true
                }
            }
            val cssPoint = toCssPoint(event.point)
            invalidateForNewTap()
            lastTapPoint = cssPoint
            translationJob?.cancel()
            translationJob = scope.launch {
                if (tapGate?.turnOnEpubBlank(event.point, navigator) == true) return@launch
                translateAt(cssPoint, preferences.quickTranslationUnit, reportsBlankTap = true)
            }
            // A plain body tap is reserved for quick translation. Links and
            // controls are filtered by Readium before reaching this listener.
            // Swipes remain available for page turning.
            return true
        }
    }

    fun attach(navigator: EpubNavigatorFragment) {
        detach()
        this.navigator = navigator
        navigator.addInputListener(inputListener)
        installNativeSelectionBridge()
    }

    /** Re-applies the Android selection colours after a reader theme change. */
    fun refreshSelectionAppearance() {
        installNativeSelectionBridge()
    }

    private fun installNativeSelectionBridge() {
        val target = navigator ?: return
        scope.launch { target.evaluateJavascript(nativeSelectionBridgeScript()) }
    }

    /**
     * Puts the selection bridge into the page Readium is showing unless it is
     * there already, so its style is in a page before the first long press.
     * A selection WebView painted before the style arrived kept its stock blue
     * on the base text of every ruby once the style came (the rest of the text
     * was repainted), a darker block on each annotated kanji inside the one
     * selection tile. Called as each page loads and when the reader moves to
     * another resource; attach() alone is too early, because Readium's
     * evaluateJavascript runs nothing while it has no page.
     */
    fun ensureNativeSelectionBridge() {
        val target = navigator ?: return
        scope.launch {
            val installed = target.evaluateJavascript(
                "typeof globalThis.__jerreaderNativeSelectionSchedule === 'function'"
            )
            if (installed == "false" && navigator === target) {
                target.evaluateJavascript(nativeSelectionBridgeScript())
            }
        }
    }

    fun detach() {
        navigator?.removeInputListener(inputListener)
        stopFollowing()
        val target = navigator
        scope.launch { target?.evaluateJavascript(clearHighlightScript()) }
        navigator = null
        translationJob?.cancel()
        translationJob = null
        requestToken++
        lastRequest = null
        currentIdentity = null
        currentState = null
        manualRetryAt.clear()
        onHighlightChanged?.invoke(emptyList())
    }

    fun clearSelection() {
        val target = navigator
        stopFollowing()
        translationJob?.cancel()
        translationJob = null
        requestToken++
        lastRequest = null
        navigator?.clearSelection()
        scope.launch { target?.evaluateJavascript(clearHighlightScript()) }
        onHighlightChanged?.invoke(emptyList())
        currentIdentity = null
        currentState = null
    }

    /** Invalidates only transient translation UI for a new tap. */
    private fun invalidateForNewTap() {
        onTranslationStarted()
        val hadVisibleState = currentState != null || lastRequest != null
        translationJob?.cancel()
        translationJob = null
        requestToken++
        lastRequest = null
        currentIdentity = null
        currentState = null
        onHighlightChanged?.invoke(emptyList())
        if (hadVisibleState) onSelectionInvalidated?.invoke()
    }

    /** A new word tap owns the DOM range. Stop following the previous
     * selection before the lookup script moves it, even during a retry. */
    fun forgetVisibleTranslation() {
        stopFollowing()
        requestToken++
        translationJob?.cancel()
        translationJob = null
        if (currentState != null || lastRequest != null) onSelectionInvalidated?.invoke()
        currentIdentity = null
        currentState = null
        lastRequest = null
    }

    fun retry() {
        val request = lastRequest ?: return
        startTranslation(request)
    }

    /**
     * Issues exactly one request for a locally completed cross-page segment.
     * The sentence's own request stops first, as PDF's does: its pieces were
     * dropped once the card moved on, but it kept the connection and the
     * provider's quota until it ended.
     */
    suspend fun translateExpanded(request: TranslationRequest): TranslationCardState {
        translationJob?.cancel()
        translationJob = null
        return translateNow(request)
    }

    fun focusPoint(): PointF? = lastTapPoint?.let { PointF(it.x, it.y) }

    /**
     * Readium reports taps in navigator view pixels, while the injected script
     * resolves a caret with `caretRangeFromPoint`, which is CSS pixels. Reflowable
     * EPUB pages use `width=device-width`, so one CSS pixel is one dp.
     */
    private fun toCssPoint(point: PointF): PointF {
        val density = navigator?.publicationView?.resources?.displayMetrics?.density ?: 0f
        if (density <= 0f) return PointF(point.x, point.y)
        return PointF(point.x / density, point.y / density)
    }

    /**
     * Tap selection now runs in three steps instead of duplicating sentence
     * rules in JavaScript: the page returns the tapped block's text and caret
     * offset, `ReaderSentenceSegmenter` decides the range with the same rules
     * the cross-page expansion uses (quotation particles, quoted terminators,
     * abbreviations), then the page selects exactly that range and returns its
     * client rects so the reader can draw its own highlight.
     */
    internal suspend fun translateAt(
        point: PointF,
        unit: QuickTranslationUnit = settings.preferences.value.quickTranslationUnit,
        reportsBlankTap: Boolean = false
    ): TranslationCardState? {
        val navigator = navigator ?: return null
        lastTapPoint = PointF(point.x, point.y)
        trigger = ReaderWindowTrigger.TAP
        stopFollowing()
        // Nothing under the finger to translate: iOS lets such a tap show or
        // hide the bars instead of doing nothing.
        fun blank(): TranslationCardState? {
            if (reportsBlankTap) onBlankTap?.invoke()
            return null
        }
        // Drop the previous tiles here, in the same awaited sequence that draws
        // the new ones, so a tap that resolves to nothing cannot leave the old
        // sentence highlighted underneath.
        navigator.evaluateJavascript(clearHighlightScript())
        val raw = navigator.evaluateJavascript(blockTextScript(point)) ?: return blank()
        val block = decodeJson(raw) ?: return blank()
        val text = block.optString("text")
        if (text.isBlank()) return blank()
        val caret = block.optInt("offset").coerceIn(0, (text.length - 1).coerceAtLeast(0))

        val range = if (unit == QuickTranslationUnit.PARAGRAPH) {
            text.indices
        } else {
            ReaderSentenceSegmenter.sentenceRange(text, caret, bookLanguageHint()) ?: return blank()
        }
        var start = range.first
        var end = range.last + 1
        while (start < end && text[start].isWhitespace()) start++
        while (end > start && text[end - 1].isWhitespace()) end--
        if (end <= start) return blank()

        val selectedRaw = navigator.evaluateJavascript(selectRangeScript(point, start, end)) ?: return blank()
        val selected = decodeJson(selectedRaw) ?: return blank()
        if (!selected.optBoolean("ok")) return blank()

        // The page paints the tiles itself; these are the same tiles, only so
        // the card can be anchored clear of the selected text. They go through
        // the merger a second time because the page probes its writing mode
        // from CSS, which some WebView builds report as horizontal for
        // `-epub-writing-mode` — here the reader knows what it configured.
        val merged = ReaderSelectionRectMerger.merge(
            parseSelectionRects(selected.optJSONArray("rects")),
            vertical = selected.optBoolean("vertical") ||
                appearance().orientation == ReaderTextOrientation.VERTICAL
        )
        // 2.10.0: the tile of the tapped line or column (the nearest one to the finger),
        // so a window clears that column and not just the sentence's frame.
        focusRect = merged.map(::toDeviceRect).let { tiles ->
            val density = navigator.publicationView.resources.displayMetrics.density
            val px = point.x * density
            val py = point.y * density
            tiles.minByOrNull { tile ->
                val dx = maxOf(tile.left - px, 0f, px - tile.right)
                val dy = maxOf(tile.top - py, 0f, py - tile.bottom)
                dx * dx + dy * dy
            }
        }
        onHighlightChanged?.invoke(merged.map(::toDeviceRect))

        val selection = navigator.currentSelection()
        if (selection == null) {
            // The page selected the sentence but Readium has no selection to
            // hand back (the two are not updated together). Without a card
            // the marker would be left on the page with nothing to close it.
            navigator.evaluateJavascript(clearHighlightScript())
            onHighlightChanged?.invoke(emptyList())
            return null
        }
        return translateSelection(selection, TappedSentence(text, start, end))
    }

    /** The base text of a tapped block and where its sentence lies in it. */
    private class TappedSentence(val paragraph: String, val start: Int, val end: Int)

    private fun decodeJson(raw: String): JSONObject? {
        if (raw == "null") return null
        return runCatching {
            when (val decoded = JSONTokener(raw).nextValue()) {
                is JSONObject -> decoded
                is String -> JSONObject(decoded)
                else -> null
            }
        }.getOrNull()
    }

    private fun parseSelectionRects(array: org.json.JSONArray?): List<ReaderSelectionRect> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            ReaderSelectionRect(
                x = item.optDouble("x"),
                y = item.optDouble("y"),
                width = item.optDouble("w"),
                height = item.optDouble("h")
            )
        }
    }

    /** CSS pixels to device pixels, for anchoring views outside the WebView. */
    private fun toDeviceRect(rect: ReaderSelectionRect): RectF {
        val density = navigator?.publicationView?.resources?.displayMetrics?.density ?: 1f
        return RectF(
            (rect.x * density).toFloat(),
            (rect.y * density).toFloat(),
            (rect.right * density).toFloat(),
            (rect.bottom * density).toFloat()
        )
    }

    /** Reads the tapped block's text and caret offset, excluding ruby. */
    private fun blockTextScript(point: PointF): String = """
        (() => {
              ${ReaderBlockScript.FUNCTION}
              const textNodes = (root) => {
                const walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT, {
                  acceptNode(node) {
                    const parent = node.parentElement;
                    if (!parent || parent.closest('rt,rp,script,style,noscript')) {
                      return NodeFilter.FILTER_REJECT;
                    }
                    return NodeFilter.FILTER_ACCEPT;
                  }
                });
                const list = [];
                let node = walker.nextNode();
                while (node) { list.push(node); node = walker.nextNode(); }
                return list;
              };
              const rubyBaseNodes = (ruby) => {
                if (!ruby) return [];
                const walker = document.createTreeWalker(ruby, NodeFilter.SHOW_TEXT, {
                  acceptNode(node) {
                    return node.parentElement?.closest?.('rt,rp')
                      ? NodeFilter.FILTER_REJECT
                      : NodeFilter.FILTER_ACCEPT;
                  }
                });
                const list = [];
                let node = walker.nextNode();
                while (node) {
                  if (node.data?.length) list.push(node);
                  node = walker.nextNode();
                }
                return list;
              };
              const pointDistance = (rect, x, y) => {
                const dx = Math.max(rect.left - x, 0, x - rect.right);
                const dy = Math.max(rect.top - y, 0, y - rect.bottom);
                return dx * dx + dy * dy;
              };
              const rubyAnnotationAtPoint = (x, y) => {
                let best = null;
                let bestDistance = Number.POSITIVE_INFINITY;
                document.querySelectorAll('rt,rp').forEach((annotation) => {
                  Array.from(annotation.getClientRects()).forEach((rect) => {
                    const distance = pointDistance(rect, x, y);
                    if (distance <= 400 && distance < bestDistance) {
                      best = annotation;
                      bestDistance = distance;
                    }
                  });
                });
                return best;
              };
              const caretForRuby = (ruby, x, y) => {
                const candidates = rubyBaseNodes(ruby);
                let bestNode = null;
                let bestDistance = Number.POSITIVE_INFINITY;
                candidates.forEach((node) => {
                  const range = document.createRange();
                  range.selectNodeContents(node);
                  Array.from(range.getClientRects()).forEach((rect) => {
                    const distance = pointDistance(rect, x, y);
                    if (distance < bestDistance) {
                      bestNode = node;
                      bestDistance = distance;
                    }
                  });
                });
                const node = bestNode || candidates[0];
                if (!node) return null;
                const resolved = document.createRange();
                resolved.setStart(node, Math.floor(node.data.length / 2));
                resolved.collapse(true);
                return resolved;
              };
              const blockAt = (x, y) => {
                let caret = null;
                if (document.caretRangeFromPoint) {
                  caret = document.caretRangeFromPoint(x, y);
                } else if (document.caretPositionFromPoint) {
                  const position = document.caretPositionFromPoint(x, y);
                  if (position) {
                    caret = document.createRange();
                    caret.setStart(position.offsetNode, position.offset);
                    caret.collapse(true);
                  }
                }
                if (!caret || !caret.startContainer ||
                    caret.startContainer.nodeType !== Node.TEXT_NODE) return null;
                const element = caret.startContainer.parentElement;
                const annotation = element?.closest?.('rt,rp') || rubyAnnotationAtPoint(x, y);
                const ruby = annotation?.closest?.('ruby') || element?.closest?.('ruby');
                if (annotation && ruby) {
                  caret = caretForRuby(ruby, x, y) || caret;
                }
                const hitNode = caret.startContainer;
                if (!hitNode || hitNode.nodeType !== Node.TEXT_NODE || !hitNode.data || !hitNode.data.length) return null;
                if (!annotation) {
                  $RESOLVE_TAPPED_GLYPH
                }
                const resolvedElement = caret.startContainer.parentElement;
                if (!resolvedElement || resolvedElement.closest(
                      'a,button,input,textarea,select,option,video,audio,canvas,svg,rt,rp,script,style'
                    )) return null;
                // The paragraph as iOS finds it: in a book whose paragraphs
                // are div, a tap on a ruby, rb or em takes the whole paragraph,
                // not that element. With no block below the body (text set
                // straight into it) the element stays, as before 2.1.0.
                const block = readerBlockOf(resolvedElement) || resolvedElement;
                return {block: block, caret: caret};
              };
          const hit = blockAt(${point.x}, ${point.y});
          if (!hit) return null;
          const nodes = textNodes(hit.block);
          if (!nodes.length || nodes.indexOf(hit.caret.startContainer) < 0) return null;
          let text = '';
          let offset = 0;
          for (const node of nodes) {
            if (node === hit.caret.startContainer) {
              offset = text.length +
                Math.max(0, Math.min(hit.caret.startOffset, node.data.length));
            }
            text += node.data;
          }
          return JSON.stringify({text: text, offset: offset});
        })()
    """.trimIndent()

    /**
     * Selects the resolved range, paints the highlight and returns the tiles it
     * painted, in CSS pixels.
     *
     * Measuring and painting have to happen in one evaluation: `addRange`
     * scrolls the selection into view, so client rects read before that scroll
     * no longer line up with the page by the time a second call could paint
     * them, and the highlight lands next to the text instead of on it.
     */
    private fun selectRangeScript(point: PointF, start: Int, end: Int): String {
        val palette = ReaderSelectionVisualStyle.palette(appearance())
        val paint = selectionOutlinePaintScript(fill = palette.fillCss, stroke = palette.strokeCss)
        val configuredVertical = appearance().orientation == ReaderTextOrientation.VERTICAL
        // 3.0.0 SPEC 9.4: what jerreaderTapEffect needs besides the marker itself.
        val effect = "{x: ${point.x}, y: ${point.y}, characters: ${end - start}, " +
            "fill: '${palette.fillCss}', stroke: '${palette.strokeCss}', reduced: ${reducesMotion()}}"
        return """
        (() => {
              ${ReaderSelectionTileScript.ALL}
              ${ReaderTapEffect.SCRIPT}
              ${ReaderBlockScript.FUNCTION}
              const textNodes = (root) => {
                const walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT, {
                  acceptNode(node) {
                    const parent = node.parentElement;
                    if (!parent || parent.closest('rt,rp,script,style,noscript')) {
                      return NodeFilter.FILTER_REJECT;
                    }
                    return NodeFilter.FILTER_ACCEPT;
                  }
                });
                const list = [];
                let node = walker.nextNode();
                while (node) { list.push(node); node = walker.nextNode(); }
                return list;
              };
              const rubyBaseNodes = (ruby) => {
                if (!ruby) return [];
                const walker = document.createTreeWalker(ruby, NodeFilter.SHOW_TEXT, {
                  acceptNode(node) {
                    return node.parentElement?.closest?.('rt,rp')
                      ? NodeFilter.FILTER_REJECT
                      : NodeFilter.FILTER_ACCEPT;
                  }
                });
                const list = [];
                let node = walker.nextNode();
                while (node) {
                  if (node.data?.length) list.push(node);
                  node = walker.nextNode();
                }
                return list;
              };
              const pointDistance = (rect, x, y) => {
                const dx = Math.max(rect.left - x, 0, x - rect.right);
                const dy = Math.max(rect.top - y, 0, y - rect.bottom);
                return dx * dx + dy * dy;
              };
              const rubyAnnotationAtPoint = (x, y) => {
                let best = null;
                let bestDistance = Number.POSITIVE_INFINITY;
                document.querySelectorAll('rt,rp').forEach((annotation) => {
                  Array.from(annotation.getClientRects()).forEach((rect) => {
                    const distance = pointDistance(rect, x, y);
                    if (distance <= 400 && distance < bestDistance) {
                      best = annotation;
                      bestDistance = distance;
                    }
                  });
                });
                return best;
              };
              const caretForRuby = (ruby, x, y) => {
                const candidates = rubyBaseNodes(ruby);
                let bestNode = null;
                let bestDistance = Number.POSITIVE_INFINITY;
                candidates.forEach((node) => {
                  const range = document.createRange();
                  range.selectNodeContents(node);
                  Array.from(range.getClientRects()).forEach((rect) => {
                    const distance = pointDistance(rect, x, y);
                    if (distance < bestDistance) {
                      bestNode = node;
                      bestDistance = distance;
                    }
                  });
                });
                const node = bestNode || candidates[0];
                if (!node) return null;
                const resolved = document.createRange();
                resolved.setStart(node, Math.floor(node.data.length / 2));
                resolved.collapse(true);
                return resolved;
              };
              const blockAt = (x, y) => {
                let caret = null;
                if (document.caretRangeFromPoint) {
                  caret = document.caretRangeFromPoint(x, y);
                } else if (document.caretPositionFromPoint) {
                  const position = document.caretPositionFromPoint(x, y);
                  if (position) {
                    caret = document.createRange();
                    caret.setStart(position.offsetNode, position.offset);
                    caret.collapse(true);
                  }
                }
                if (!caret || !caret.startContainer ||
                    caret.startContainer.nodeType !== Node.TEXT_NODE) return null;
                const element = caret.startContainer.parentElement;
                const annotation = element?.closest?.('rt,rp') || rubyAnnotationAtPoint(x, y);
                const ruby = annotation?.closest?.('ruby') || element?.closest?.('ruby');
                if (annotation && ruby) {
                  caret = caretForRuby(ruby, x, y) || caret;
                }
                const hitNode = caret.startContainer;
                if (!hitNode || hitNode.nodeType !== Node.TEXT_NODE || !hitNode.data || !hitNode.data.length) return null;
                if (!annotation) {
                  $RESOLVE_TAPPED_GLYPH
                }
                const resolvedElement = caret.startContainer.parentElement;
                if (!resolvedElement || resolvedElement.closest(
                      'a,button,input,textarea,select,option,video,audio,canvas,svg,rt,rp,script,style'
                    )) return null;
                // The paragraph as iOS finds it: in a book whose paragraphs
                // are div, a tap on a ruby, rb or em takes the whole paragraph,
                // not that element. With no block below the body (text set
                // straight into it) the element stays, as before 2.1.0.
                const block = readerBlockOf(resolvedElement) || resolvedElement;
                return {block: block, caret: caret};
              };
          const hit = blockAt(${point.x}, ${point.y});
          if (!hit) return JSON.stringify({ok: false});
          const nodes = textNodes(hit.block);
          if (!nodes.length) return JSON.stringify({ok: false});
          const locate = (offset, isEnd) => {
            let consumed = 0;
            for (let index = 0; index < nodes.length; index++) {
              const length = nodes[index].data.length;
              if (offset < consumed + length ||
                  (offset === consumed + length && (isEnd || index === nodes.length - 1))) {
                return {node: nodes[index], offset: offset - consumed};
              }
              consumed += length;
            }
            const last = nodes[nodes.length - 1];
            return {node: last, offset: last.data.length};
          };
          const from = locate($start, false);
          const to = locate($end, true);
          const range = document.createRange();
          range.setStart(from.node, from.offset);
          range.setEnd(to.node, to.offset);
          const selection = window.getSelection();
          if (!selection) return JSON.stringify({ok: false});
          // The Android-side overlay owns quick-tap painting. Suppress the
          // native-selection bridge for this range so the base text is not
          // tinted twice while the ruby annotation tiles are drawn outside
          // the WebView.
          globalThis.__jerreaderQuickSelectionActive = true;
          selection.removeAllRanges();
          selection.addRange(range);
          // Measure one sub-range per text node rather than the sentence range
          // as a whole. `getClientRects()` on the outer range also reports the
          // box of every `ruby` element it crosses, and that box sits on top of
          // the base characters it contains, so painting the raw list stacks
          // the fill and the outline over every annotated word.
          const pieces = [];
          let consumed = 0;
          for (const node of nodes) {
            const nodeStart = consumed;
            consumed += node.data.length;
            const from = Math.max($start, nodeStart);
            const to = Math.min($end, consumed);
            if (to <= from) continue;
            const piece = document.createRange();
            piece.setStart(node, from - nodeStart);
            piece.setEnd(node, to - nodeStart);
            pieces.push(piece);
          }

          const vertical = jerreaderSelectionIsVertical(hit.block, $configuredVertical);

          // WebView's stock ::selection is transparent so it cannot tint the
          // <rt> line consistently. Paint the selection inside the document
          // instead; the overlay follows the CSS client-rect space, covers both
          // kanji and furigana, and stays click-through.
          const quickOverlayId = 'jerreader-quick-selection-highlight';
          document.getElementById(quickOverlayId)?.remove();
          const overlay = document.createElement('div');
          overlay.id = quickOverlayId;
          overlay.setAttribute('aria-hidden', 'true');
          // A zero-sized anchor, then measure where it actually landed.
          // `scrollX`/`scrollY` were the wrong correction: in `vertical-rl`
          // the scroll origin sits at the right edge and Readium paginates
          // the columns with its own offset, so adding the window scroll put
          // the tiles a page-column away from the text they belong to.
          // `getBoundingClientRect()` on the anchor reports the viewport
          // position of its own (0, 0), which is exactly the correction the
          // client rects need, whatever the writing mode or pagination does.
          overlay.style.cssText =
            'position:absolute;left:0;top:0;width:0;height:0;' +
            'pointer-events:none;z-index:2147483645;';
          (document.body || document.documentElement)?.appendChild(overlay);

          // A ruby reading is deliberately not part of the selectable text,
          // but the selected kanji and its furigana are painted as one region,
          // as on iOS. Since 2.5.0 that region is one rounded outline per
          // block, filled once and stroked round its outer edge only, each
          // reading sticking out over its kanji (jerreaderSelectionOutline,
          // cases in shared/parity/selection_outline.json). The tiles of the
          // same measurement, one per line run, still go back for the card.
          const shapes = jerreaderSelectionShapes(
            pieces, vertical, [], jerreaderSelectionPages(overlay)
          );
          const tiles = shapes.tiles;
          if (!jerreaderPaintSelectionOutline(overlay, shapes.outline.rings, $paint)) {
            overlay.remove();
          } else {
            jerreaderTapEffect(overlay, shapes.outline.rings, tiles,
              Object.assign($effect, {vertical: vertical}));
          }

          // Keep the native range for handles and accessibility, but make its
          // stock paint transparent so the document overlay above is the only
          // visual layer and can include ruby annotations.
          const styleId = 'jerreader-selection-style';
          document.getElementById(styleId)?.remove();
          const style = document.createElement('style');
          style.id = styleId;
          style.textContent =
            '::selection { background: transparent !important; color: inherit !important; }' +
            '::-moz-selection { background: transparent !important; color: inherit !important; }';
          (document.head || document.documentElement).appendChild(style);

          return JSON.stringify({
            ok: selection.toString().trim().length > 0,
            vertical: vertical,
            rects: tiles
          });
        })()
        """.trimIndent()
    }

    /**
     * Makes Android's native WebView selection look like the iOS overlay.
     *
     * WebView's stock blue paint does not include the furigana line because
     * `rt` is intentionally not selectable. The bridge keeps the native
     * handles and action mode, hides only the stock paint, and draws a
     * click-through outline over the selected base text (2.5.0): one rounded
     * block, filled once and stroked round its outer edge only, with each
     * paired ruby annotation sticking out over its kanji
     * (ReaderSelectionTileScript). A selectionchange listener keeps the
     * outline aligned while either handle moves.
     */
    private fun nativeSelectionBridgeScript(): String {
        val palette = ReaderSelectionVisualStyle.palette(appearance())
        val paint = selectionOutlinePaintScript(fill = palette.fillCss, stroke = palette.strokeCss)
        val configuredVertical = appearance().orientation == ReaderTextOrientation.VERTICAL
        return """
        (() => {
          ${ReaderSelectionTileScript.ALL}
          const styleId = 'jerreader-native-selection-style';
          const overlayId = 'jerreader-native-selection-highlight';
          const oldSchedule = globalThis.__jerreaderNativeSelectionSchedule;
          if (oldSchedule) document.removeEventListener('selectionchange', oldSchedule);
          const oldViewportSchedule = globalThis.__jerreaderNativeSelectionViewportSchedule;
          if (oldViewportSchedule) {
            document.removeEventListener('scroll', oldViewportSchedule, true);
            globalThis.removeEventListener('resize', oldViewportSchedule);
          }

          // 2.10.0: a tap while a window is open must reach the reader. Two things stand in
          // the way, both in Readium: its page script forwards a tap only while the selection
          // is collapsed, and its native side (R2BasicWebView.onTap) drops a tap while its
          // `isSelecting` flag is set, which only the page's selectionchange -> onSelectionEnd
          // clears, and that event comes after the click that collapsed the selection. So this
          // listener runs first (capture phase on window): it drops the selection the quick
          // tap made (a real one, painted by our own overlay) and tells Readium's native side the
          // selection is over, so that this very tap is a tap. The probe records what the page
          // saw, for the device tests.
          const oldTapCapture = globalThis.__jerreaderTapCapture;
          if (oldTapCapture) globalThis.removeEventListener('click', oldTapCapture, true);
          const tapCapture = () => {
            const selection = globalThis.getSelection?.();
            const before = !!selection && !selection.isCollapsed;
            const quick = !!globalThis.__jerreaderQuickSelectionActive;
            const probe = globalThis.__jerreaderClickProbe || {count: 0};
            if (quick && before) selection.removeAllRanges();
            const ended = !selection || selection.isCollapsed;
            if (ended) {
              try { globalThis.Android?.onSelectionEnd?.(); } catch (error) {}
            }
            globalThis.__jerreaderClickProbe = {
              count: probe.count + 1, selectionBefore: before, quick: quick, ended: ended
            };
          };
          globalThis.__jerreaderTapCapture = tapCapture;
          globalThis.addEventListener('click', tapCapture, true);

          let style = document.getElementById(styleId);
          if (!style) {
            style = document.createElement('style');
            style.id = styleId;
          }
          style.textContent =
            '::selection { background: transparent !important; color: inherit !important; }' +
            '::-moz-selection { background: transparent !important; color: inherit !important; }' +
            'rt, rp { -webkit-user-select: none !important; user-select: none !important;' +
            ' pointer-events: none !important; }';
          (document.head || document.documentElement)?.appendChild(style);

          const clear = () => {
            document.getElementById(overlayId)?.remove();
          };

          const isBaseTextNode = (node) => {
            if (!node || node.nodeType !== Node.TEXT_NODE || !node.data) return false;
            const parent = node.parentElement;
            if (!parent || parent.closest('rt,rp,script,style,noscript,svg')) return false;
            const computed = getComputedStyle(parent);
            return computed.display !== 'none' &&
              computed.visibility !== 'hidden' && computed.opacity !== '0';
          };

          // Ruby pairing and the tile merge live in ReaderSelectionTileScript.
          const selectedBaseNodes = (range) => {
            const root = document.body || document.documentElement;
            if (!root) return [];
            const nodes = [];
            const walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT, {
              acceptNode(node) {
                if (!isBaseTextNode(node)) return NodeFilter.FILTER_REJECT;
                try {
                  return range.intersectsNode(node)
                    ? NodeFilter.FILTER_ACCEPT
                    : NodeFilter.FILTER_REJECT;
                } catch (_) {
                  return NodeFilter.FILTER_REJECT;
                }
              }
            });
            while (walker.nextNode()) nodes.push(walker.currentNode);
            return nodes;
          };

          // WebView can leave the native range on an <rt> node even though the
          // annotation is user-select:none.  Recover the corresponding base
          // text for that transient range so a long press on furigana still
          // paints and translates the kanji, matching the iOS ruby policy.
          const rubyBaseNodes = (annotation) => {
            const ruby = annotation?.closest?.('ruby');
            if (!ruby) return [];
            const children = Array.from(ruby.childNodes);
            const directChild = children.find((child) =>
              child === annotation || child.contains?.(annotation)
            );
            const annotationIndex = children.indexOf(directChild);
            let segmentStart = 0;
            for (let index = annotationIndex - 1; index >= 0; index -= 1) {
              const child = children[index];
              const element = child.nodeType === Node.ELEMENT_NODE ? child : null;
              if (element?.matches?.('rt,rp') || element?.querySelector?.('rt,rp')) {
                segmentStart = index + 1;
                break;
              }
            }
            const roots = annotationIndex > 0
              ? children.slice(segmentStart, annotationIndex)
              : children;
            const nodes = [];
            roots.forEach((rootNode) => {
              if (rootNode.nodeType === Node.TEXT_NODE) {
                if (rootNode.data?.length) nodes.push(rootNode);
                return;
              }
              const walker = document.createTreeWalker(rootNode, NodeFilter.SHOW_TEXT, {
                acceptNode(node) {
                  return node.parentElement?.closest?.('rt,rp')
                    ? NodeFilter.FILTER_REJECT
                    : NodeFilter.FILTER_ACCEPT;
                }
              });
              while (walker.nextNode()) {
                if (walker.currentNode.data?.length) nodes.push(walker.currentNode);
              }
            });
            return nodes;
          };

          const selectionAnnotations = (selection, range) => {
            const annotations = new Set();
            [selection?.anchorNode, selection?.focusNode].forEach((node) => {
              const element = node?.nodeType === Node.ELEMENT_NODE
                ? node
                : node?.parentElement;
              const annotation = element?.closest?.('rt,rp');
              if (annotation) annotations.add(annotation);
            });
            if (!annotations.size) {
              document.querySelectorAll('rt,rp').forEach((annotation) => {
                try {
                  if (range.intersectsNode(annotation)) annotations.add(annotation);
                } catch (_) {}
              });
            }
            return annotations;
          };

          const selectionShapes = (selection, options) => {
            if (!selection || !selection.rangeCount || selection.isCollapsed) return null;
            const range = selection.getRangeAt(0).cloneRange();
            const annotations = selectionAnnotations(selection, range);
            const nodes = selectedBaseNodes(range);
            if (!nodes.length) {
              annotations.forEach((annotation) => {
                rubyBaseNodes(annotation).forEach((node) => {
                  if (!nodes.includes(node)) nodes.push(node);
                });
              });
            }
            const pieces = [];
            nodes.forEach((node) => {
              const start = range.startContainer === node ? range.startOffset : 0;
              const end = range.endContainer === node ? range.endOffset : node.data.length;
              const effectiveStart = end > start ? start : 0;
              const effectiveEnd = end > start ? end : node.data.length;
              if (effectiveEnd <= effectiveStart) return;
              const piece = document.createRange();
              piece.setStart(node, effectiveStart);
              piece.setEnd(node, effectiveEnd);
              pieces.push(piece);
            });
            // Each selected kanji's paired reading is painted with it, even
            // when the native range only exposed the base node, and sticks out
            // over the kanji as one region, as on iOS. Readings the range
            // touched directly join the base they belong to.
            return jerreaderSelectionShapes(
              pieces,
              jerreaderSelectionIsVertical(nodes[0], $configuredVertical),
              annotations,
              options
            );
          };

          const render = () => {
            if (globalThis.__jerreaderQuickSelectionActive) {
              clear();
              return;
            }
            const selection = globalThis.getSelection?.();
            if (!selection || !selection.rangeCount || selection.isCollapsed) {
              clear();
              return;
            }
            let overlay = document.getElementById(overlayId);
            if (!overlay) {
              overlay = document.createElement('div');
              overlay.id = overlayId;
              overlay.setAttribute('aria-hidden', 'true');
              // Zero-sized anchor; the outline is placed relative to where it
              // actually lands rather than by adding the window scroll. See the
              // quick-tap overlay for why the scroll offset is wrong in
              // `vertical-rl`.
              overlay.style.cssText =
                'position:absolute;left:0;top:0;width:0;height:0;' +
                'pointer-events:none;z-index:2147483646;';
              (document.body || document.documentElement)?.appendChild(overlay);
            }
            overlay.replaceChildren();
            const shapes = selectionShapes(selection, jerreaderSelectionPages(overlay));
            if (!shapes || !jerreaderPaintSelectionOutline(overlay, shapes.outline.rings, $paint)) {
              clear();
            }
          };

          let pending = false;
          const schedule = () => {
            if (pending) return;
            pending = true;
            globalThis.requestAnimationFrame?.(() => {
              pending = false;
              render();
            }) || render();
          };
          globalThis.__jerreaderNativeSelectionSchedule = schedule;
          globalThis.__jerreaderNativeSelectionViewportSchedule = schedule;
          document.addEventListener('selectionchange', schedule);
          document.addEventListener('scroll', schedule, true);
          globalThis.addEventListener('resize', schedule);
          schedule();

          // 2.10.0: the reader opens a message channel on a long press and hands the page its port;
          // the page notes every move of the selection (a handle dragged), scroll or resize on it, so
          // the window follows without the reader asking over and over (followSelection).
          const oldPortListener = globalThis.__jerreaderSelectionPortListener;
          if (oldPortListener) globalThis.removeEventListener('message', oldPortListener);
          const portListener = (event) => {
            if (event.data !== '$SELECTION_PORT_MESSAGE' || !event.ports || !event.ports[0]) return;
            try { globalThis.__jerreaderSelectionPort?.close(); } catch (error) {}
            globalThis.__jerreaderSelectionPort = event.ports[0];
          };
          globalThis.__jerreaderSelectionPortListener = portListener;
          globalThis.addEventListener('message', portListener);
          const oldNote = globalThis.__jerreaderSelectionNote;
          if (oldNote) {
            document.removeEventListener('selectionchange', oldNote);
            document.removeEventListener('scroll', oldNote, true);
            globalThis.removeEventListener('resize', oldNote);
          }
          const note = () => {
            try { globalThis.__jerreaderSelectionPort?.postMessage('moved'); } catch (error) {}
          };
          globalThis.__jerreaderSelectionNote = note;
          document.addEventListener('selectionchange', note);
          document.addEventListener('scroll', note, true);
          globalThis.addEventListener('resize', note);
          return true;
        })()
        """.trimIndent()
    }

    /**
     * Drops the highlight by clearing the selection that carries it and the
     * rule that tints it, so the page keeps its own colour for any selection
     * the user makes by hand afterwards.
     */
    private fun clearHighlightScript(): String = """
        (() => {
          globalThis.__jerreaderQuickSelectionActive = false;
          ${ReaderTapEffect.STOP_SCRIPT}
          document.getElementById('jerreader-selection-style')?.remove();
          document.getElementById('jerreader-quick-selection-highlight')?.remove();
          document.getElementById('jerreader-native-selection-highlight')?.remove();
          window.getSelection()?.removeAllRanges();
          return true;
        })()
    """.trimIndent()

    /**
     * Reads the visible Readium document as plain text around [sourceText],
     * excluding ruby annotations, so a sentence cut by a screen boundary can be
     * completed locally before any translation request is made.
     */
    suspend fun crossPageContext(sourceText: String): String? {
        val source = ReaderTextNormalizer.normalized(sourceText)
        if (source.isEmpty()) return null
        val raw = navigator?.evaluateJavascript(crossPageContextScript(source)) ?: return null
        if (raw == "null") return null
        val decoded = runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull()
            ?: raw.trim('"')
        val context = ReaderTextNormalizer.normalized(decoded)
        return context.takeIf { it.length > source.length && it.contains(source) }
    }

    /** Same entry point as a real Readium tap, including the pixel conversion. */
    internal suspend fun translateAtDevicePoint(
        point: PointF,
        unit: QuickTranslationUnit = settings.preferences.value.quickTranslationUnit
    ): TranslationCardState? = translateAt(toCssPoint(point), unit)

    private suspend fun translateCurrentSelection(): TranslationCardState? {
        val selection = navigator?.currentSelection() ?: return null
        return translateSelection(selection)
    }

    private suspend fun translateSelection(
        selection: Selection,
        tapped: TappedSentence? = null
    ): TranslationCardState? {
        val highlight = selection.locator.text.highlight ?: return null
        // Readium's text carries the <rt> readings of a ruby selection, and so
        // does its text before and after it, which also runs on into other
        // paragraphs; the card and the request use the base text, as on iOS.
        val page = navigator?.let { reader ->
            ReaderRubySelectionText.read { script -> reader.evaluateJavascript(script) }
        }
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        val sourceText = page?.text ?: highlight
        if (onShortTapWordRequested != null && isSingleWord(sourceText)) {
            // A single word gets the word window, not a washed page.
            navigator?.evaluateJavascript(ReaderTapEffect.STOP_SCRIPT)
            // The word lookup card takes over this selection. Invalidate any
            // previous translation identity so a late retry cannot resurrect
            // the dismissed translation card.
            requestToken++
            lastRequest = null
            currentIdentity = null
            currentState = null
            onShortTapWordRequested.invoke()
            return null
        }
        val normalized = try {
            TranslationInputPolicy.validate(sourceText)
        } catch (error: TranslationFailure) {
            return TranslationCardState.Failure(
                sourceText = sourceText.trim(),
                message = TranslationCardStreaming.cardMessage(error) ?: "翻译失败，请重试。"
            ).also(onStateChanged)
        }
        val preferences = settings.preferences.value
        val request = TranslationRequest(
            text = normalized,
            sourceLanguage = preferences.sourceChoice.language ?: bookLanguageHint(),
            targetLanguage = preferences.targetLanguage,
            // 2.1.0: the text around the sentence, taken as iOS takes it.
            context = when {
                // A tap: the paragraph the sentence was found in.
                tapped != null -> ReaderTranslationContext.paragraph(tapped.paragraph, tapped.start, tapped.end)
                // A selection: the rest of its paragraph, none across paragraphs.
                page != null -> ReaderTranslationContext.window(sourceText, page.before, page.after)
                // The page could not be read: Readium's own text, as iOS falls back to it.
                else -> ReaderTranslationContext.window(
                    highlight = sourceText,
                    before = selection.locator.text.before,
                    after = selection.locator.text.after
                )
            }
        )
        return translateNow(request)
    }

    private fun isSingleWord(text: String): Boolean {
        val value = text.trim()
        // Only treat ASCII/Latin single words as automatic dictionary shortcuts.
        // CJK titles and unpunctuated Japanese/Chinese phrases have no whitespace
        // and must stay on the sentence translation path.
        return value.length in 1..32 &&
            !value.any(Char::isWhitespace) &&
            value.any { it in 'a'..'z' || it in 'A'..'Z' } &&
            value.all { it in 'a'..'z' || it in 'A'..'Z' || it == '\'' || it == '-' }
    }

    private fun startTranslation(request: TranslationRequest, forceRetry: Boolean = false) {
        translationJob?.cancel()
        translationJob = scope.launch { translateNow(request, forceRetry = forceRetry) }
    }

    /**
     * Manual retry, mirroring iOS: the same text may be retried at most once
     * every five seconds, and the cooldown key deliberately excludes the
     * provider so switching to a fallback cannot bypass it.
     */
    fun retryManually(): Boolean {
        val request = lastRequest ?: return false
        val key = cooldownKey(request)
        val now = timeSource()
        val previous = manualRetryAt[key]
        if (previous != null && now - previous < MANUAL_RETRY_COOLDOWN_MILLIS) return false
        val visible = currentState
        if (visible is TranslationCardState.Loading) return false
        if (visible is TranslationCardState.Success && visible.isStreaming) return false
        manualRetryAt[key] = now
        if (manualRetryAt.size > RETRY_KEY_LIMIT) {
            manualRetryAt.minByOrNull { it.value }?.key?.let(manualRetryAt::remove)
        }
        startTranslation(request.copy(ignoreCache = true), forceRetry = true)
        return true
    }

    private fun requestIdentity(request: TranslationRequest): String = buildString {
        append(navigator?.currentLocator?.value?.href?.toString().orEmpty())
        append('|')
        append(ReaderTextNormalizer.normalized(request.text))
        append('|')
        append(request.sourceLanguage?.tag ?: "auto")
        append("->")
        append(request.targetLanguage.tag)
        append('|')
        append(settings.cacheNamespace())
        append('|')
        append(translationService.identifier)
    }

    private fun cooldownKey(request: TranslationRequest): String = buildString {
        append(ReaderTextNormalizer.normalized(request.text))
        append('|')
        append(request.sourceLanguage?.tag ?: "auto")
        append("->")
        append(request.targetLanguage.tag)
    }

    private suspend fun translateNow(
        asked: TranslationRequest,
        forceRetry: Boolean = false
    ): TranslationCardState {
        // 读过的句子 (2.10.0): every request of a card carries the book it was read in.
        val request = if (asked.reading == null) asked.copy(reading = readingOrigin?.invoke()) else asked
        val identity = requestIdentity(request)
        // The same sentence tapped again while it is loading, or already shown
        // as a success, must not spend another request (unless manually retried).
        val visible = currentState
        if (!forceRetry && identity == currentIdentity && visible != null &&
            visible !is TranslationCardState.Failure
        ) {
            onStateChanged(visible)
            return visible
        }

        lastRequest = request.copy(ignoreCache = false)
        currentIdentity = identity
        val token = ++requestToken
        publish(token, TranslationCardState.Loading(request.text))
        // 2.1.0: the translation shows while it arrives, and each piece is
        // checked against the token, so a closed card or a card that moved on
        // to another sentence never gets a late piece of this one.
        return TranslationCardStreaming.translate(
            request = request,
            service = translationService,
            isCurrent = { token == requestToken },
            publish = { state -> publish(token, state) },
            unavailableMessage = "翻译服务暂时不可用，请稍后重试。"
        )
    }

    /** Drops results from superseded requests so a late reply cannot win. */
    private fun publish(token: Long, state: TranslationCardState) {
        if (token != requestToken) return
        currentState = state
        onStateChanged(state)
        // Text still arriving is not a result yet: the haptic plays once, at the end.
        val isFinal = state !is TranslationCardState.Loading &&
            !(state is TranslationCardState.Success && state.isStreaming)
        if (isFinal && settings.preferences.value.translationHapticsEnabled) {
            onHapticFeedback?.invoke()
        }
    }

    private fun crossPageContextScript(source: String): String {
        val encoded = JSONObject.quote(source)
        return """
            (() => {
              const source = ($encoded || '').replace(/\s+/gu, ' ').trim();
              if (!source) return null;
              const root = document.body || document.documentElement;
              const walker = document.createTreeWalker(
                root,
                NodeFilter.SHOW_TEXT,
                {
                  acceptNode(node) {
                    const parent = node.parentElement;
                    if (!parent || parent.closest('rt,rp,script,style,noscript')) {
                      return NodeFilter.FILTER_REJECT;
                    }
                    return NodeFilter.FILTER_ACCEPT;
                  }
                }
              );
              // Paragraphs are told apart as iOS tells them apart, so a book
              // whose paragraphs are div gets a space between them too.
              ${ReaderBlockScript.FUNCTION}
              let raw = '';
              let previousBlock = null;
              let node = walker.nextNode();
              while (node) {
                const block = readerBlockOf(node.parentElement) || root;
                if (raw && previousBlock && block !== previousBlock) raw += ' ';
                raw += node.data;
                previousBlock = block;
                node = walker.nextNode();
              }
              const text = raw.replace(/\s+/gu, ' ').trim();
              if (!text) return null;

              const matches = [];
              let cursor = 0;
              while (cursor <= text.length - source.length) {
                const index = text.indexOf(source, cursor);
                if (index < 0) break;
                matches.push(index);
                cursor = index + Math.max(source.length, 1);
              }
              if (!matches.length) return null;
              const middle = text.length / 2;
              matches.sort(
                (left, right) => Math.abs(left - middle) - Math.abs(right - middle)
              );

              const selected = matches[0];
              const maximum = Math.max(1200, Math.min(source.length + 240, 2000));
              const remaining = Math.max(maximum - source.length, 0);
              let start = Math.max(0, selected - Math.floor(remaining / 2));
              let end = Math.min(
                text.length,
                selected + source.length + (remaining - Math.floor(remaining / 2))
              );
              if (end - start < maximum) {
                start = Math.max(0, start - (maximum - (end - start)));
                end = Math.min(text.length, start + maximum);
              }
              return text.slice(start, end);
            })()
        """.trimIndent()
    }

    private companion object {
        // Use the same glyph for paragraph lookup and painting. A caret
        // after a line's final glyph also points at the next line's start.
        const val RESOLVE_TAPPED_GLYPH = """
            const probe = document.createRange();
            let best = Infinity;
            for (let start of [caret.startOffset, caret.startOffset - 1]) {
              if (start < 0 || start >= hitNode.length) continue;
              const unit = hitNode.data.charCodeAt(start);
              if (start > 0 && unit >= 0xDC00 && unit <= 0xDFFF &&
                  hitNode.data.codePointAt(start - 1) > 0xFFFF) start--;
              probe.setStart(hitNode, start);
              probe.setEnd(hitNode, start + (hitNode.data.codePointAt(start) > 0xFFFF ? 2 : 1));
              for (const rect of probe.getClientRects()) {
                if (rect.width <= 0.5 || rect.height <= 0.5) continue;
                const dx = Math.max(rect.left - x, 0, x - rect.right);
                const dy = Math.max(rect.top - y, 0, y - rect.bottom);
                const distance = dx * dx + dy * dy;
                if (distance < best) {
                  best = distance;
                  caret = probe.cloneRange();
                }
              }
            }
            if (!(best <= 784)) return null;
        """
        const val TRANSLATE_MENU_ITEM_ID = 0x4A455254
        const val LOOKUP_MENU_ITEM_ID = 0x4A455257
        const val ANNOTATE_MENU_ITEM_ID = 0x4A455241
        const val MANUAL_RETRY_COOLDOWN_MILLIS = 5_000L
        /** The handles' moves are acted on once none has come for this long. */
        const val SELECTION_SETTLE_MILLIS = 300L
        /** What the reader posts to a page to hand it the selection channel's port. */
        const val SELECTION_PORT_MESSAGE = "jerreader-selection-port"
        const val RETRY_KEY_LIMIT = 128
    }
}

/**
 * The paint of the selection outline (2.5.0) as the object literal
 * `jerreaderPaintSelectionOutline` takes: the theme's fill and stroke and a
 * 0.75 px stroke, as the per-line markers had before it.
 *
 * ReadiumCSS declares `background-color: transparent !important` for every
 * element under the sepia and night themes and under any explicit page colour
 * (cool grey, a custom background), and `border-color: currentColor !important`
 * at night; it also sizes every svg like an image and blends it with multiply
 * in sepia. A plain inline declaration loses to those rules, which is why the
 * selection once showed only its outline, in the text colour, and no fill on
 * every page but plain white. The painter therefore writes every declaration
 * of the SVG and its path inline and `!important`, the one declaration that
 * outranks them. The colours are `rgba(...)` from [ReaderSelectionVisualStyle]
 * and need no escaping inside the single quotes.
 */
internal fun selectionOutlinePaintScript(fill: String, stroke: String): String =
    "{ fill: '$fill', stroke: '$stroke', strokeWidth: 0.75 }"
