package com.jerreader.android.reader

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import com.jerreader.android.AppGraph
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.translation.ReaderTextNormalizer
import com.jerreader.shared.ui.SourceAlignment

/**
 * One 点词对照 controller for a translate card (2.10.0), made again whenever the source, the translation, its language
 * or who translated it changes. Null while either text is empty (nothing to compare). [revising]: 原文修订 is open.
 */
@Composable
fun rememberWindowAlignment(
    graph: AppGraph,
    sourceText: String,
    translatedText: String,
    sourceLanguage: LanguageCode?,
    isAiTranslation: Boolean,
    revising: Boolean
): WindowWordAlignmentController? {
    val scope = rememberCoroutineScope()
    val shownSource = remember(sourceText) { ReaderTextNormalizer.normalized(sourceText) }
    val controller = remember(shownSource, translatedText, sourceLanguage, isAiTranslation) {
        if (shownSource.isBlank() || translatedText.isBlank()) null else WindowWordAlignmentController(
            scope = scope,
            source = shownSource,
            translation = translatedText,
            sourceLanguage = sourceLanguage ?: LanguageCode.JAPANESE,
            isAiTranslation = isAiTranslation,
            unitAt = { text, language, offset -> graph.tapWords.unitAt(text, language, offset) },
            ai = graph.alignmentAI,
            glossOf = { word, language ->
                runCatching {
                    graph.localLexicalLookupService.lookup(
                        word, null, if (language == "en") LanguageCode.ENGLISH else LanguageCode.JAPANESE, emptyList()
                    ).definitions.joinToString("；").ifBlank { null }
                }.getOrNull()
            },
            dailyLimit = { graph.learningAISettings.current().dailyLimitOrNull },
            tokensToday = { graph.aiUsage.tokensOn() }
        )
    }
    SideEffect { controller?.revising = revising }
    return controller
}

/** What the card's 原文 reading needs from the controller. */
fun WindowWordAlignmentController.asSourceAlignment(): SourceAlignment = SourceAlignment(
    highlights = sourceHighlights,
    onTap = ::onTap,
    onCompare = ::onCompare,
    noCorrespondenceLine = noCorrespondenceLine
)
