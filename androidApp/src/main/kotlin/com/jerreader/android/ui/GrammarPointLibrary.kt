package com.jerreader.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.translation.TranslationResult
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jerreader.android.AppGraph
import com.jerreader.android.learning.LearningItemActions
import com.jerreader.shared.ui.JerreaderLearningChip
import com.jerreader.shared.ui.JerreaderLearningType
import com.jerreader.shared.ui.jerreaderPalette
import com.jerreader.shared.ui.plainSecondary
import kotlinx.coroutines.launch

/**
 * 语法点库 (2.10.0 R3 第一组补齐, iOS `GrammarPointLibrarySection`): the grammar points the reader accepted, with the
 * level (AI 估 or the reader's), a one-line meaning and one example sentence; shown above the hand-written notes of
 * 语法. 这些我都认识 sets them aside (they leave the library and the quizzes). Nothing is drawn while there are none.
 */
@Composable
fun GrammarPointLibrarySection(graph: AppGraph, points: List<com.jerreader.android.data.LearningItemEntity>) {
    val dao = remember(graph) { graph.database.learningAiDao() }
    val actions = remember(graph) { LearningItemActions(dao, graph.learningRecords) }
    val suggestions by produceState(emptyList<com.jerreader.android.learning.LearningSuggestion>(), points) { value = actions.suggestions(points) }
    val scope = rememberCoroutineScope()
    var confirmKnown by remember { mutableStateOf(false) }
    val secondary = MaterialTheme.colorScheme.plainSecondary
    val favorites by remember(graph) { graph.learningRecords.observeTranslationFavorites() }.collectAsStateWithLifecycle(emptyList())
    val examples by produceState<Map<String, com.jerreader.android.data.ReadSentenceEntity>>(emptyMap(), points) {
        val ids = points.associate { it.itemKey to dao.sourcesOf(it.itemKey).firstOrNull()?.sentenceKey }
        val sentences = dao.sentencesByKeys(ids.values.filterNotNull()).associateBy { it.sentenceKey }
        value = ids.mapNotNull { (key, id) -> sentences[id]?.let { key to it } }.toMap()
    }
    var failure by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    if (points.isEmpty()) return
    LearningCard(Modifier.testTag("grammar-library")) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("语法点库", Modifier.weight(1f), style = JerreaderLearningType.headline)
            // iOS: a plain footnote-sized text button.
            LearningButton(
                onClick = { confirmKnown = true }, modifier = Modifier.testTag("grammar-all-known")
            ) { Text("这些我都认识", style = JerreaderLearningType.footnote) }
        }
        if (failure) Text("未能保存收藏，请重试。")
        suggestions.forEach { suggestion ->
            val point = suggestion.item
            Column(Modifier.fillMaxWidth().testTag("grammar-point-${point.canonical}"), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(point.canonical, style = JerreaderLearningType.subheadline.copy(fontWeight = FontWeight.SemiBold), modifier = Modifier.weight(1f, fill = false))
                    LearningItemActions.levelText(point)?.let { JerreaderLearningChip(it, tint = jerreaderPalette.accent) }
                }
                if (point.meaning.isNotEmpty()) Text(point.meaning, style = JerreaderLearningType.footnote, color = secondary)
                suggestion.sentence?.let {
                    Text(it, style = JerreaderLearningType.caption, color = secondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                val line = examples[point.itemKey]
                if (line != null && line.providerIdentifier != "demo" && !point.itemKey.startsWith("demo|") && line.translatedText.isNotBlank()) {
                    val saved = favorites.any { it.sourceText == line.sourceText && it.sourceLanguage == line.sourceLanguage &&
                        it.bookId == line.bookId && (line.sourceText.trim().length > 8 || it.pageIndex == line.pageIndex) }
                    LearningButton(enabled = !saved && !busy, onClick = {
                        busy = true
                        scope.launch {
                            try {
                                val result = TranslationResult(line.translatedText, requireNotNull(LanguageCode.fromTag(line.sourceLanguage)),
                                    requireNotNull(LanguageCode.fromTag(line.targetLanguage)), line.providerIdentifier, isFromCache = true)
                                graph.learningRecords.saveTranslationFavorite(line.sourceText, result, line.bookId, line.bookTitle,
                                    line.locatorJson, line.sourceKind, line.pageIndex, line.regionJson)
                                failure = false
                            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                            catch (_: Exception) { failure = true }
                            finally { busy = false }
                        }
                    }, compact = true, kind = LearningButtonKind.TINTED) { Text(if (saved) "例句已收藏" else "收藏例句并复习") }
                }
            }
        }
    }
    if (confirmKnown) {
        com.jerreader.shared.ui.JerreaderAlertDialog(
            onDismissRequest = { confirmKnown = false },
            title = { Text("把这些语法点都标为已认识？") },
            text = { Text("这些语法点将移出语法点库，已收藏的例句和复习进度会保留。") },
            confirmButton = {
                TextButton(onClick = { confirmKnown = false; scope.launch { actions.dismissAll(points) } }) { Text("都认识，移出语法点库") }
            },
            dismissButton = { TextButton(onClick = { confirmKnown = false }) { Text("取消") } },
            // iOS 的确认菜单上下排按钮，这一条字长，并排放不下。
            extraButtons = {}
        )
    }
}
