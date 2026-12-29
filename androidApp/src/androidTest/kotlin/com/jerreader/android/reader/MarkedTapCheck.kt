package com.jerreader.android.reader

import android.graphics.PointF
import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import com.jerreader.android.JerreaderApplication
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.lexical.LemmaConfidence
import com.jerreader.shared.lexical.WordAnalysis
import com.jerreader.shared.lexical.WordExplanation
import com.jerreader.shared.lexical.WordSelectionSource
import com.jerreader.shared.library.ReaderTapArbitration.OutsideTapSetting
import com.jerreader.shared.translation.MockTranslationService
import com.jerreader.shared.translation.TranslationRequest
import com.jerreader.shared.translation.TranslationService
import com.jerreader.shared.ui.TranslationCardState
import com.jerreader.shared.ui.WordLookupCardState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger

internal class CountingTapService : TranslationService {
    override val identifier = "uncached-marked-tap"
    val calls = AtomicInteger()
    override suspend fun translate(request: TranslationRequest) =
        MockTranslationService().also { calls.incrementAndGet() }.translate(request)
}

internal fun previousWordCard(meaning: String = "散步，步行") = WordLookupCardState.Success(
    WordAnalysis("散歩", "散歩", "散歩", listOf("散歩"), LanguageCode.JAPANESE,
        LemmaConfidence.EXACT, 0, 2, WordSelectionSource.SHORT_TAP, "散歩した。"),
    WordExplanation("散歩", "散歩", "さんぽ", LanguageCode.JAPANESE, "名词", listOf(meaning),
        providerIdentifier = "mock")
)

/** Real taps on the rendered mark. The prior card has an unrelated source and no cache. */
internal suspend fun checkMarkedTap(
    activity: ReaderActivity, label: String, service: CountingTapService, id: String,
    point: suspend () -> PointF, tap: (PointF) -> Unit
) {
    val settings = (activity.application as JerreaderApplication).graph.translationSettings
    val original = settings.preferences.value
    try {
        for (prior in listOf("none", "translation", "word", "close")) {
            val close = prior == "close"
            settings.updateWindowOutsideTap(if (close) OutsideTapSetting.CLOSE_ONLY else OutsideTapSetting.LOOKUP_NEW)
            settings.updateQuickTranslationEnabled(prior != "word")
            withContext(Dispatchers.Main) { activity.closeReaderWindow() }
            delay(550)
            val target = point()
            withContext(Dispatchers.Main) {
                when (prior) {
                    "none" -> Unit
                    "word" -> activity.showWordLookupForTesting(previousWordCard())
                    else -> activity.showTranslationForTesting(TranslationCardState.Loading("An unrelated sentence."))
                }
            }
            delay(750)
            withContext(Dispatchers.Main) {
                check(activity.isReaderWindowOpen() == (prior != "none"))
                if (prior != "none") {
                    val box = checkNotNull(activity.translationCardFrameForTesting)
                    if (box.contains(target.x, target.y)) {
                        val viewport = checkNotNull(activity.translationViewportForTesting)
                        val top = if (target.y < viewport.centerY()) viewport.bottom - box.height() else viewport.top
                        activity.dragTranslationCardForTesting(0f, top - box.top)
                    }
                }
            }
            delay(500)
            withContext(Dispatchers.Main) {
                if (prior != "none") check(!checkNotNull(activity.translationCardFrameForTesting).contains(target.x, target.y))
            }
            val before = service.calls.get()
            withContext(Dispatchers.Main) {
                check(!activity.annotationEditorVisibleForTesting && activity.annotationEditorForTesting == null)
            }
            tap(target)
            withTimeout(5000) {
                while (!withContext(Dispatchers.Main) { if (close) !activity.isReaderWindowOpen() else activity.annotationEditorForTesting != null })
                    delay(80)
            }
            delay(850)
            withContext(Dispatchers.Main) {
                check(activity.annotationEditorVisibleForTesting == !close) { "$label $prior: dialog visibility" }
                val opened = activity.annotationEditorForTesting?.second
                check(if (close) opened == null else opened == id) { "$label $prior: $opened != $id" }
                check(!activity.isReaderWindowOpen()) { "$label $prior: card under note" }
                check(service.calls.get() == before) { "$label $prior: translated a saved note" }
                if (!close) activity.dismissAnnotationEditorForTesting()
            }
            withTimeout(5_000) {
                while (withContext(Dispatchers.Main) {
                    activity.annotationEditorVisibleForTesting || activity.annotationEditorForTesting != null
                }) delay(80)
            }
            InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply {
                putString("markedTap", "$label prior=$prior expected=$id editor=${!close} card=false requests=$before->${service.calls.get()}")
            })
        }
    } finally {
        settings.updateWindowOutsideTap(original.windowOutsideTap)
        settings.updateQuickTranslationEnabled(original.quickTranslationEnabled)
    }
}
