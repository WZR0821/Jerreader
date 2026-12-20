package com.jerreader.android.reader

import com.jerreader.android.ui.interfaceDensity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jerreader.android.JerreaderApplication
import com.jerreader.android.library.PublicationIntegrity
import com.jerreader.android.test.createSyntheticEpub
import com.jerreader.shared.library.ReaderAppearance
import com.jerreader.shared.library.ReaderLayoutMode
import com.jerreader.shared.library.ReaderTextOrientation
import com.jerreader.shared.library.ReaderThemeOption
import com.jerreader.shared.translation.MockTranslationService
import com.jerreader.shared.translation.QuickTranslationUnit
import com.jerreader.shared.translation.TranslationProviderMode
import com.jerreader.shared.ui.TranslationCardState
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONTokener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.shared.ExperimentalReadiumApi

/**
 * The translation card's 2.5.0 menu on a device, offline with the mock
 * service, as iOS `testCardMenuIsShortAndAIReadingOpensTheExplanationPage`:
 * tap a sentence; the caption (the direction and who translated) sits on one
 * line between 更多 and 关闭; 更多 is the short menu, without the entries
 * 2.5.0 took out; AI 解读 opens the lens sheet on 读懂这段, whose lens row
 * switches to 语境词义, and no answer opens on the card; 划线与笔记 opens the
 * note editor, whose 保存 keeps the highlight with its note. The card stays
 * within half of the safe area without covering the selection.
 *
 * The other three of light and dark, horizontal and vertical follow (2.1.0
 * §11), each with its caption checked and AI 解读 opening its sheet.
 *
 * The menu and its entries are tapped through accessibility, the way TalkBack
 * would, so the test goes through the same click handlers as a finger.
 */
@OptIn(ExperimentalReadiumApi::class)
class ReaderAIActionBarTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Test
    fun aiReadingOpensTheLensSheetFromAShortMenu() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val graph = (context.applicationContext as JerreaderApplication).graph
        val originalService = graph.translationService
        val originalTranslation = graph.translationSettings.preferences.value
        val originalInterface = graph.appSettings.preferences.value
        val source = File(context.cacheDir, "jerreader-ai-actions-${UUID.randomUUID()}.epub")
        createSyntheticEpub(source)
        source.setLastModified(1_700_600_000_000)
        val sourceSnapshot = PublicationIntegrity.capture(source)
        val book = graph.importService.importPublication(Uri.fromFile(source)).book
        val stored = graph.publicationStore.resolvePublication(book.publicationFileName)
        val storedSnapshot = PublicationIntegrity.capture(stored)

        try {
            graph.appSettings.updateLayoutMode(ReaderLayoutMode.STANDARD)
            graph.translationService = MockTranslationService()
            // With a provider set up AI 解读 asks instead of failing with
            // 「请先配置」. Every answer still comes from the mock.
            graph.translationSettings.updateProviderMode(TranslationProviderMode.DIRECT_API)
            graph.translationSettings.updateQuickTranslationEnabled(true)
            graph.translationSettings.updateQuickTranslationUnit(QuickTranslationUnit.SENTENCE)
            val intent = Intent(context, ReaderActivity::class.java)
                .putExtra(ReaderActivity.EXTRA_BOOK_ID, book.id)

            ActivityScenario.launch<ReaderActivity>(intent).use { scenario ->
                val activity = waitForActivityAndNavigator(scenario)
                val point = elementCenter(activity, "english-word")

                // 1. Tap a sentence.
                val sentence = withContext(Dispatchers.Main) { activity.translateAtForTesting(point) }
                assertTrue("Expected a sentence translation, got $sentence", sentence is TranslationCardState.Success)
                sentence as TranslationCardState.Success
                assertEquals("She went home.", sentence.sourceText)
                assertFalse("The card must hold the whole translation", sentence.isStreaming)

                // 2. The caption names the direction and who translated, on
                // one line between 更多 and 关闭.
                assertCaptionFitsTheHeader("translation", mentions = listOf(MockTranslationService.MODEL_NAME))
                assertHalfScreenAndClear(activity, "translation")
                captureReader("android-card-caption")

                click("收藏译文")
                waitForNode("filled favorite") { it.says("取消收藏译文") }
                waitForState("stored favorite") {
                    true.takeIf { graph.learningRecords.isTranslationFavorited(sentence.sourceText, sentence.result, book.id) }
                }
                captureReader("android-card-starred")
                click("取消收藏译文")
                waitForNode("cleared favorite") { it.says("收藏译文") }
                waitForState("favorite removed") {
                    true.takeUnless { graph.learningRecords.isTranslationFavorited(sentence.sourceText, sentence.result, book.id) }
                }
                captureReader("android-card-unstarred")

                // 3. Keep the first level short. Retry and model details live in 其他操作.
                click("更多翻译操作")
                waitForNode("其他操作 in 更多") { it.says("其他操作") }
                assertNull("retry leaked into first level", findNode { it.says("重新翻译") })
                captureReader("android-card-menu")
                click("其他操作")
                waitForNode("retry in secondary menu") { it.says("重新翻译") }
                waitForNode("model in secondary menu") { it.mentions(MockTranslationService.MODEL_NAME) }
                captureReader("android-card-actions")
                for (removed in ENTRIES_TAKEN_OUT) {
                    assertNull("其他操作 still offers $removed", findNode { it.says(removed) })
                }
                click("返回")
                for (removed in ENTRIES_TAKEN_OUT) {
                    assertNull("更多 still offers $removed", findNode { it.says(removed) })
                }
                waitForNode("复制译文 in 更多") { it.says("复制译文") }

                click("复制译文")
                val clipboard = checkNotNull(activity.getSystemService(android.content.ClipboardManager::class.java))
                waitForState("copied translation") {
                    withContext(Dispatchers.Main) {
                        clipboard.primaryClip?.getItemAt(0)?.text?.toString()?.takeIf { it == sentence.result.translatedText }
                    }
                }
                captureReader("android-card-copied")
                click("更多翻译操作")

                // 4. AI 解读 opens the lens sheet on 读懂这段; its lens row
                // switches to 语境词义. No answer opens on the card.
                click("AI 解读")
                waitForNode("the 读懂这段 answer in the sheet") { it.mentions(MockTranslationService.COMPREHENSION_TEXT) }
                waitForNode("the sheet's title AI 解读") { it.says("AI 解读") }
                captureReader("android-ai-reading-comprehension")
                click("语境词义")
                waitForNode("the 语境词义 answer in the sheet") { it.mentions("[测试解析]") }
                captureReader("android-ai-reading-context-meaning")
                click("完成")
                waitForGone("the AI 解读 sheet") { it.mentions(MockTranslationService.COMPREHENSION_TEXT) || it.mentions("[测试解析]") }
                val snapshot = withContext(Dispatchers.Main) { activity.aiActionsSnapshotsForTesting.value }
                assertNull("an AI answer opened on the card: ${snapshot.selected}", snapshot.selected)

                // 5. 划线与笔记 opens the note editor for the passage; 保存
                // keeps the highlight with its note.
                click("更多翻译操作")
                click("划线与笔记")
                val editor = waitForState("the note editor") {
                    withContext(Dispatchers.Main) { activity.annotationEditorForTesting }
                }
                assertEquals("She went home.", editor.first)
                assertNull("划线与笔记 opened an existing note", editor.second)
                captureReader("android-annotation-editor")
                withContext(Dispatchers.Main) { activity.saveAnnotationEditorForTesting("测试笔记") }
                val saved = waitForState("the saved highlight") {
                    graph.readerRecords.observeAnnotations(book.id).first().singleOrNull()
                }
                assertEquals("She went home.", saved.selectedText)
                assertEquals("测试笔记", saved.noteText)

                // 6. §11 also wants the card dark and in vertical text: the
                // other three of light and dark, horizontal and vertical.
                // Across the page the card keeps within half of the safe
                // area; beside a vertical column its header, caption
                // included, still fits the narrow card, and it keeps clear of
                // the sentence. AI 解读 opens its sheet each time.
                val original = withContext(Dispatchers.Main) { activity.currentAppearance }
                try {
                    for ((theme, orientation) in listOf(
                        ReaderThemeOption.DARK to ReaderTextOrientation.HORIZONTAL,
                        ReaderThemeOption.LIGHT to ReaderTextOrientation.VERTICAL,
                        ReaderThemeOption.DARK to ReaderTextOrientation.VERTICAL
                    )) {
                        val vertical = orientation == ReaderTextOrientation.VERTICAL
                        val label = "${theme.name.lowercase()}-${orientation.name.lowercase()}"
                        setAppearance(activity, original.copy(theme = theme, orientation = orientation))
                        val target = elementCenter(activity, if (vertical) "japanese-word" else "english-word")
                        val tapped = withContext(Dispatchers.Main) { activity.translateAtForTesting(target) }
                        assertTrue("$label: expected a sentence translation, got $tapped", tapped is TranslationCardState.Success)
                        assertHeaderFitsTheCard(activity, label)
                        assertCaptionFitsTheHeader(label)
                        // 2.6.1: the side card has no room for 原文 in its header.
                        if (vertical) assertNull("$label: 原文 in the side card's header", findNode { it.says("原文") })
                        if (vertical) assertClearOfTheSentence(activity, label)
                        else assertHalfScreenAndClear(activity, label)
                        captureReader("android-card-$label")
                        click("更多翻译操作")
                        click("AI 解读")
                        waitForNode("the 读懂这段 answer, $label") { it.mentions(MockTranslationService.COMPREHENSION_TEXT) }
                        captureReader("android-ai-reading-$label")
                        click("完成")
                        waitForGone("the AI 解读 sheet, $label") { it.mentions(MockTranslationService.COMPREHENSION_TEXT) }
                        if (vertical) checkSideCardSource(activity, label)
                        withContext(Dispatchers.Main) { activity.dismissTranslationForTesting() }
                    }
                } finally {
                    withContext(Dispatchers.Main) { activity.applyAppearance(original) }
                }
            }

            assertTrue(PublicationIntegrity.isUnchanged(sourceSnapshot))
            assertTrue(PublicationIntegrity.isUnchanged(storedSnapshot))
        } finally {
            graph.translationService = originalService
            graph.translationSettings.updateProviderMode(originalTranslation.providerMode)
            graph.translationSettings.updateQuickTranslationEnabled(originalTranslation.quickTranslationEnabled)
            graph.translationSettings.updateQuickTranslationUnit(originalTranslation.quickTranslationUnit)
            graph.appSettings.updateLayoutMode(originalInterface.layoutMode)
            graph.bookService.delete(book.id)
            source.delete()
        }
    }

    /**
     * 原文 on a book's card, offline with the mock service, as the comic card's
     * (2.6.0): 原文 before 关闭 opens the passage under the translation with 修订;
     * 修订 edits it in the card (the dialog when the card has no room), 取消
     * puts it back, and 重新翻译 translates the typed text with 原文 still open
     * on it. Such a card has no selection of its own: its 更多 offers no
     * 划线与笔记. Closing the card puts 原文 away.
     *
     * Every control is tapped through accessibility, as in the test above.
     */
    @Test
    fun aBookCardsSourceOpensIsRevisedAndTranslatedAgain() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val graph = (context.applicationContext as JerreaderApplication).graph
        val originalService = graph.translationService
        val originalTranslation = graph.translationSettings.preferences.value
        val originalInterface = graph.appSettings.preferences.value
        val source = File(context.cacheDir, "jerreader-book-source-${UUID.randomUUID()}.epub")
        createSyntheticEpub(source)
        source.setLastModified(1_700_600_000_000)
        val sourceSnapshot = PublicationIntegrity.capture(source)
        val book = graph.importService.importPublication(Uri.fromFile(source)).book
        val stored = graph.publicationStore.resolvePublication(book.publicationFileName)
        val storedSnapshot = PublicationIntegrity.capture(stored)

        try {
            graph.appSettings.updateLayoutMode(ReaderLayoutMode.STANDARD)
            graph.translationService = MockTranslationService()
            graph.translationSettings.updateProviderMode(TranslationProviderMode.DIRECT_API)
            graph.translationSettings.updateQuickTranslationEnabled(true)
            graph.translationSettings.updateQuickTranslationUnit(QuickTranslationUnit.SENTENCE)
            val intent = Intent(context, ReaderActivity::class.java)
                .putExtra(ReaderActivity.EXTRA_BOOK_ID, book.id)

            ActivityScenario.launch<ReaderActivity>(intent).use { scenario ->
                val activity = waitForActivityAndNavigator(scenario)
                val point = elementCenter(activity, "english-word")

                // 1. A tapped sentence: 原文 is in the header, closed.
                val sentence = withContext(Dispatchers.Main) { activity.translateAtForTesting(point) }
                assertTrue("Expected a sentence translation, got $sentence", sentence is TranslationCardState.Success)
                assertEquals("She went home.", (sentence as TranslationCardState.Success).sourceText)
                assertFalse(withContext(Dispatchers.Main) { activity.bookSource.isExpanded })
                assertNull("原文 is open before it was asked for", findNode { it.mentions("原文：She went home.") })

                // 2. 原文 opens the passage, with 修订 under it (English: no 注音).
                click("原文")
                waitForNode("the opened 原文") { it.says("原文：She went home.") }
                assertTrue(withContext(Dispatchers.Main) { activity.bookSource.isExpanded })
                captureReader("android-book-source-open")

                // 3. 修订 starts from what was read; 取消 drops what was typed.
                click(REVISE_LABEL)
                waitForNode("the 原文修订 field") { it.isEditField() }
                assertEquals("She went home.", withContext(Dispatchers.Main) { activity.bookSource.draft?.text })
                typeIntoField("She went to school.")
                waitForState("the typed draft") {
                    withContext(Dispatchers.Main) { activity.bookSource.draft?.text?.takeIf { it == "She went to school." } }
                }
                // In the card 取消修订, in the dialog (no room above the keyboard) 取消.
                clickFirstOf("取消修订", "取消")
                waitForState("修订 put away") {
                    withContext(Dispatchers.Main) { true.takeIf { activity.bookSource.draft == null } }
                }
                assertTrue("取消 closed 原文", withContext(Dispatchers.Main) { activity.bookSource.isExpanded })
                waitForNode("the reading again") { it.says("原文：She went home.") }
                click(REVISE_LABEL)
                waitForNode("the 原文修订 field again") { it.isEditField() }
                assertEquals(
                    "取消 dropped what was typed and the next 修订 starts from the reading",
                    "She went home.",
                    withContext(Dispatchers.Main) { activity.bookSource.draft?.text }
                )

                // 4. The edit, and 重新翻译: the card shows the typed text as
                // its 原文 and its translation, with 原文 still open.
                typeIntoField("She came home.")
                waitForState("the typed draft") {
                    withContext(Dispatchers.Main) { activity.bookSource.draft?.text?.takeIf { it == "She came home." } }
                }
                captureReader("android-book-source-revising")
                click("重新翻译")
                val revised = waitForState("the translation of the typed text") {
                    withContext(Dispatchers.Main) {
                        (activity.currentTranslationState as? TranslationCardState.Success)
                            ?.takeIf { it.sourceText == "She came home." && !it.isStreaming }
                    }
                }
                assertEquals("[测试译文] She came home.", revised.result.translatedText)
                waitForNode("the typed text as 原文") { it.says("原文：She came home.") }
                assertTrue("原文 closed with the new translation", withContext(Dispatchers.Main) { activity.bookSource.isExpanded })
                assertNull("修订 ended with 重新翻译", withContext(Dispatchers.Main) { activity.bookSource.draft })
                waitForNode("the displayed revised answer") { it.mentions(revised.result.translatedText) }
                captureReader("android-book-source-revised")

                // 5. No selection of its own: 更多 offers no 划线与笔记.
                click("更多翻译操作")
                waitForNode("复制译文 in 更多") { it.says("复制译文") }
                assertNull("划线与笔记 on a revised card", findNode { it.says("划线与笔记") })
                click("其他操作")
                waitForNode("retry revised passage") { it.says("重新翻译") }
                assertNull("secondary annotation on a revision", findNode { it.says("划线与笔记") })
                assertNull("quick highlight on a revision", findNode { it.says("快速划线") })
                captureReader("android-book-source-secondary")
                click("返回")
                waitForNode("primary actions after Back") { it.says("复制译文") }

                // 6. Closing the card puts 原文 away.
                withContext(Dispatchers.Main) { activity.dismissTranslationForTesting() }
                assertFalse(withContext(Dispatchers.Main) { activity.bookSource.isExpanded })
                assertNull(withContext(Dispatchers.Main) { activity.bookSource.draft })
            }

            assertTrue(PublicationIntegrity.isUnchanged(sourceSnapshot))
            assertTrue(PublicationIntegrity.isUnchanged(storedSnapshot))
        } finally {
            graph.translationService = originalService
            graph.translationSettings.updateProviderMode(originalTranslation.providerMode)
            graph.translationSettings.updateQuickTranslationEnabled(originalTranslation.quickTranslationEnabled)
            graph.translationSettings.updateQuickTranslationUnit(originalTranslation.quickTranslationUnit)
            graph.appSettings.updateLayoutMode(originalInterface.layoutMode)
            graph.bookService.delete(book.id)
            source.delete()
        }
    }

    /**
     * 2.6.1: on the side card beside a vertical column 原文 is the first
     * entry of 更多 (展开原文, then 收起原文), and 修订 types in the dialog,
     * not in the narrow card; its 取消 leaves 原文 open.
     */
    private suspend fun checkSideCardSource(activity: ReaderActivity, label: String) {
        click("更多翻译操作")
        click("展开原文")
        waitForNode("the opened 原文, $label") { it.mentions("原文：") }
        assertTrue("$label: 展开原文 left 原文 closed", withContext(Dispatchers.Main) { activity.bookSource.isExpanded })
        captureReader("android-card-$label-source")
        click(REVISE_LABEL)
        waitForNode("the 原文修订 dialog, $label") { it.isEditField() }
        assertNotNull("$label: 修订 did not start", withContext(Dispatchers.Main) { activity.bookSource.draft })
        assertNull("$label: 修订 typed in the narrow card", findNode { it.says("取消修订") })
        captureReader("android-card-$label-source-dialog")
        click("取消")
        waitForState("修订 put away, $label") {
            withContext(Dispatchers.Main) { true.takeIf { activity.bookSource.draft == null } }
        }
        assertTrue("$label: 取消 closed 原文", withContext(Dispatchers.Main) { activity.bookSource.isExpanded })
        click("更多翻译操作")
        click("收起原文")
        waitForState("原文 put away, $label") {
            withContext(Dispatchers.Main) { true.takeIf { !activity.bookSource.isExpanded } }
        }
    }

    /** The 原文修订 field, in the card or in the dialog: Compose's text field is an EditText to accessibility. */
    private fun AccessibilityNodeInfo.isEditField(): Boolean = className?.toString() == "android.widget.EditText"

    /** Replaces the text of the 原文修订 field through accessibility, as a keyboard's commit would. */
    private suspend fun typeIntoField(text: String) {
        val field = waitForNode("the 原文修订 field") { it.isEditField() }
        val arguments = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        check(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)) { "Could not type into the field" }
        delay(300)
    }

    /**
     * 2.8.0: the caption is one node over the grabber (it was a line between
     * the buttons from 2.5.0): inside the header's row, clear of 更多 and
     * 关闭 on both sides (so the grabber is too), one line high, and TalkBack
     * reads it from the direction, 「…译为…」 (and each of [mentions]).
     */
    private suspend fun assertCaptionFitsTheHeader(step: String, mentions: List<String> = emptyList()) {
        val density = instrumentation.targetContext.interfaceDensity
        val captionNode = waitForNode("the caption, $step") { it.isCaption() }
        val caption = Rect().also(captionNode::getBoundsInScreen)
        val more = Rect().also { bounds ->
            waitForNode("更多翻译操作, $step") { it.says("更多翻译操作") }.getBoundsInScreen(bounds)
        }
        val close = Rect().also { bounds ->
            waitForNode("关闭翻译, $step") { it.says("关闭翻译") }.getBoundsInScreen(bounds)
        }
        for ((name, button) in listOf("更多" to more, "关闭" to close)) {
            assertTrue(
                "$step: the caption ($caption) runs into $name ($button)",
                caption.right <= button.left + 1 || caption.left >= button.right - 1
            )
        }
        assertTrue("$step: the caption ($caption) takes more than one line", caption.height() < 22f * density)
        assertTrue(
            "$step: the caption ($caption) is not in the buttons' row ($more)",
            kotlin.math.abs(caption.exactCenterY() - more.exactCenterY()) <= 4f * density
        )
        val spoken = captionNode.contentDescription?.toString().orEmpty()
        for (part in mentions) {
            assertTrue("$step: the caption「$spoken」lacks $part", spoken.contains(part))
        }
    }

    /**
     * Waits until the card stops moving (a translation grows it, and the
     * collision step may move it once more), then checks it against the safe
     * area and the selection it was opened from.
     */
    private suspend fun assertHalfScreenAndClear(activity: ReaderActivity, step: String) {
        val (card, safe, _) = settledCard(activity, step)
        assertTrue(
            "$step: the card ($card) is taller than half of the safe area ($safe)",
            card.height() <= safe.height() / 2f + 2f
        )
        assertClearOfTheSentence(activity, step)
    }

    /** The settled card stays in the safe area and off the selection it was opened from. */
    private suspend fun assertClearOfTheSentence(activity: ReaderActivity, step: String) {
        val (card, safe, selection) = settledCard(activity, step)
        assertTrue(
            "$step: the card ($card) leaves the safe area ($safe)",
            card.top >= safe.top - 1f && card.bottom <= safe.bottom + 1f
        )
        checkNotNull(selection) { "$step: the card has no selection to keep clear of" }
        assertFalse(
            "$step: the card ($card) covers the selection ($selection)",
            RectF.intersects(card, selection)
        )
    }

    /**
     * The side card beside a vertical column is narrow (§4, 144–220), and its
     * 2.2.3 header must still fit it: 更多 on the left and 关闭 on the right,
     * apart, inside the card's width, with room for the 36dp grabber and the
     * caption's node (2.8.0) between them.
     */
    private suspend fun assertHeaderFitsTheCard(activity: ReaderActivity, step: String) {
        val (card, _, _) = settledCard(activity, step)
        val density = instrumentation.targetContext.interfaceDensity
        val more = Rect().also { bounds ->
            waitForNode("更多翻译操作, $step") { it.says("更多翻译操作") }.getBoundsInScreen(bounds)
        }
        val close = Rect().also { bounds ->
            waitForNode("关闭翻译, $step") { it.says("关闭翻译") }.getBoundsInScreen(bounds)
        }
        assertTrue("$step: a header button is not laid out: $more $close", !more.isEmpty && !close.isEmpty)
        assertTrue("$step: 更多 ($more) is not left of 关闭 ($close)", more.right <= close.left)
        assertTrue(
            "$step: the header ($more … $close) is wider than the card (${card.width()} px)",
            close.right - more.left <= card.width() + 2f
        )
        // 2.8.0: a card too narrow for 原文 has 更多 on the left and 关闭 on
        // the right, with the 36dp grabber between them; a wider one has both
        // on the right, side by side. Either way the buttons are 44dp targets.
        assertTrue("$step: 更多 ($more) is not a 44dp target", more.width() >= 44f * density - 1f)
        assertTrue("$step: 关闭 ($close) is not a 44dp target", close.width() >= 44f * density - 1f)
        if (close.left - more.right > 2f * density) {
            assertTrue(
                "$step: no room for the grabber between 更多 ($more) and 关闭 ($close)",
                close.left - more.right >= 36f * density - 1f
            )
        }
    }

    /**
     * Waits until the card stops moving and returns it with the safe area and
     * the selection, all in window pixels.
     */
    private suspend fun settledCard(activity: ReaderActivity, step: String): Triple<RectF, RectF, RectF?> {
        var previous: RectF? = null
        for (attempt in 0 until 30) {
            instrumentation.waitForIdleSync()
            delay(200)
            val frames = withContext(Dispatchers.Main) {
                val card = activity.translationCardFrameForTesting?.let { RectF(it) }
                val safe = activity.translationSafeAreaForTesting?.let { RectF(it) }
                if (card == null || safe == null) null
                else Triple(card, safe, activity.translationSelectionFrameForTesting())
            }
            if (frames != null && frames.first == previous) return frames
            previous = frames?.first
        }
        error("$step: the card did not settle")
    }

    /** Applies [appearance]; a new 排版方向 rebuilds the navigator, so the chapter is waited for again. */
    private suspend fun setAppearance(activity: ReaderActivity, appearance: ReaderAppearance) {
        withContext(Dispatchers.Main) { activity.applyAppearance(appearance) }
        val vertical = appearance.orientation == ReaderTextOrientation.VERTICAL
        repeat(100) {
            val ready = withContext(Dispatchers.Main) {
                val navigator = navigator(activity)
                navigator != null && navigator.settings.value.verticalText == vertical &&
                    navigator.evaluateJavascript("document.getElementById('japanese-word') !== null") == "true"
            }
            if (ready) {
                // A freshly laid out chapter gets a moment before it is measured.
                delay(600)
                return
            }
            delay(100)
        }
        error("Readium did not lay the book out as $appearance")
    }

    private fun navigator(activity: ReaderActivity): EpubNavigatorFragment? =
        activity.supportFragmentManager.fragments
            .filterIsInstance<EpubNavigatorFragment>()
            .firstOrNull { it.view != null }

    private fun AccessibilityNodeInfo.says(label: String): Boolean =
        text?.toString()?.lineSequence()?.any { it.trim() == label } == true ||
            contentDescription?.toString() == label

    /** The caption's node: TalkBack reads it from the direction, 「…译为…」 or 翻译未完成 (2.5.0). */
    private fun AccessibilityNodeInfo.isCaption(): Boolean {
        val spoken = contentDescription?.toString() ?: return false
        return spoken.substringBefore("，").contains("译为") || spoken.startsWith("翻译未完成")
    }

    private fun AccessibilityNodeInfo.mentions(value: String): Boolean =
        text?.toString()?.contains(value) == true || contentDescription?.toString()?.contains(value) == true

    private fun findNode(matches: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (android.os.Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.clearCache()
        fun visit(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            if (matches(node)) return node
            for (index in 0 until node.childCount) visit(node.getChild(index))?.let { return it }
            return null
        }
        return visit(instrumentation.uiAutomation.rootInActiveWindow)
    }

    private suspend fun waitForNode(what: String, matches: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo {
        repeat(80) {
            instrumentation.waitForIdleSync()
            findNode(matches)?.let { return it }
            delay(100)
        }
        fail("Not on screen: $what")
    }

    private suspend fun waitForGone(what: String, matches: (AccessibilityNodeInfo) -> Boolean) {
        repeat(80) {
            instrumentation.waitForIdleSync()
            if (findNode(matches) == null) return
            delay(100)
        }
        fail("Still on screen: $what")
    }

    /** Taps whichever of [labels] is on screen first. */
    private suspend fun clickFirstOf(vararg labels: String) {
        var node: AccessibilityNodeInfo? = waitForNode(labels.joinToString(" or ")) { candidate ->
            labels.any { label -> candidate.says(label) }
        }
        while (node != null && !node.isClickable) node = node.parent
        check(node?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) { "Could not tap ${labels.toList()}" }
        com.jerreader.android.test.recordControl(instrumentation, node?.text ?: node?.contentDescription)
        delay(300)
    }

    /** Taps the control named [label] through accessibility. */
    private suspend fun click(label: String) {
        var node: AccessibilityNodeInfo? = waitForNode(label) { it.says(label) }
        while (node != null && !node.isClickable) node = node.parent
        check(node?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) { "Could not tap $label" }
        com.jerreader.android.test.recordControl(instrumentation, label)
        delay(300)
    }

    private suspend fun <T : Any> waitForState(what: String, read: suspend () -> T?): T {
        repeat(100) {
            read()?.let { return it }
            delay(100)
        }
        fail("Timed out waiting for $what")
    }

    /** Leaves the screen and the accessibility tree behind for the report, then fails. */
    private fun fail(message: String): Nothing {
        val nodes = mutableListOf<String>()
        fun collect(node: AccessibilityNodeInfo?) {
            if (node == null) return
            nodes += "text=${node.text}; description=${node.contentDescription}; clickable=${node.isClickable}; visible=${node.isVisibleToUser}"
            for (index in 0 until node.childCount) collect(node.getChild(index))
        }
        runCatching {
            collect(instrumentation.uiAutomation.rootInActiveWindow)
            File(instrumentation.targetContext.getExternalFilesDir(null), "learning-ui").apply { mkdirs() }
                .resolve("ai-actions-accessibility.txt").writeText(nodes.joinToString("\n"))
            captureReader("android-ai-actions-failure")
        }
        error(message)
    }

    private fun captureReader(name: String) {
        instrumentation.waitForIdleSync()
        // An idle main thread is not a drawn frame: the emulator renders in
        // software, at 300 ms to over a second a frame.
        SystemClock.sleep(1_500)
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        val directory = File(instrumentation.targetContext.getExternalFilesDir(null), "learning-ui").apply { mkdirs() }
        try { File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        finally { bitmap.recycle() }
    }

    private fun waitForActivityAndNavigator(scenario: ActivityScenario<ReaderActivity>): ReaderActivity {
        var ready: ReaderActivity? = null
        repeat(100) {
            scenario.onActivity { activity ->
                if (activity.supportFragmentManager.fragments.any { it is EpubNavigatorFragment && it.view != null }) {
                    ready = activity
                }
            }
            ready?.let { return it }
            SystemClock.sleep(100)
        }
        error("ReaderActivity did not attach Readium's EPUB navigator")
    }

    private suspend fun elementCenter(activity: ReaderActivity, id: String): PointF {
        repeat(100) {
            val raw = withContext(Dispatchers.Main) {
                navigator(activity)?.evaluateJavascript(
                    """
                    (() => {
                      const element = document.getElementById('$id');
                      if (!element) return null;
                      const rect = element.getBoundingClientRect();
                      return JSON.stringify({x: rect.left + rect.width / 2, y: rect.top + rect.height / 2});
                    })()
                    """.trimIndent()
                )
            }
            raw?.let(::decodeJsonObject)?.let { json ->
                return PointF(json.getDouble("x").toFloat(), json.getDouble("y").toFloat())
            }
            SystemClock.sleep(100)
        }
        error("Readium did not expose the test element position")
    }

    private fun decodeJsonObject(raw: String): JSONObject? {
        if (raw == "null") return null
        return when (val decoded = JSONTokener(raw).nextValue()) {
            is JSONObject -> decoded
            is String -> JSONObject(decoded)
            else -> null
        }
    }

    private companion object {
        /** 修订 in the card's 原文 section, as TalkBack reads it. */
        const val REVISE_LABEL = "原文修订，改正识别错的字，改好后重新翻译"

        /**
         * What 2.5.0 took out of the card's 更多, as iOS
         * `entriesTakenOutOfTheCardMenu`: 句子结构, 读懂这段, 省略与指代 and
         * AI 阅读透镜 are AI 解读 now; 划线 and 添加笔记 are 划线与笔记;
         * 直译对照, 追问, 语境查词 and 查看翻译来源 are gone.
         */
        val ENTRIES_TAKEN_OUT = listOf(
            "句子结构", "读懂这段", "省略与指代", "直译对照", "追问", "AI 阅读透镜",
            "语境查词 / 修改词语", "查看翻译来源", "划线", "添加笔记", "编辑划线与批注"
        )
    }
}
