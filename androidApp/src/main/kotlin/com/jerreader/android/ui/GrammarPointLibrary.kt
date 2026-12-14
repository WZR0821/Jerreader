package com.jerreader.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
fun GrammarPointLibrarySection(graph: AppGraph) {
    val dao = remember(graph) { graph.database.learningAiDao() }
    val actions = remember(graph) { LearningItemActions(dao, graph.learningRecords) }
    val points by remember(dao) { dao.observeAcceptedGrammar() }.collectAsStateWithLifecycle(emptyList())
    val suggestions by produceState(emptyList<com.jerreader.android.learning.LearningSuggestion>(), points) { value = actions.suggestions(points) }
    val scope = rememberCoroutineScope()
    var confirmKnown by remember { mutableStateOf(false) }
    val secondary = MaterialTheme.colorScheme.plainSecondary
    if (points.isEmpty()) return
    LearningCard(Modifier.testTag("grammar-library")) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("语法点库", Modifier.weight(1f), style = JerreaderLearningType.headline)
            LearningButton(
                onClick = { confirmKnown = true }, kind = LearningButtonKind.TINTED, compact = true,
                modifier = Modifier.testTag("grammar-all-known")
            ) { Text("这些我都认识") }
        }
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
            }
        }
    }
    if (confirmKnown) {
        AlertDialog(
            onDismissRequest = { confirmKnown = false },
            title = { Text("把这些语法点都标为已认识？") },
            text = { Text("它们不会再出现在语法点库和出题里。") },
            confirmButton = {
                TextButton(onClick = { confirmKnown = false; scope.launch { actions.dismissAll(points) } }) { Text("都认识，移出语法点库") }
            },
            dismissButton = { TextButton(onClick = { confirmKnown = false }) { Text("取消") } }
        )
    }
}
