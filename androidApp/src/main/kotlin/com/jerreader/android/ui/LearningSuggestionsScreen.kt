package com.jerreader.android.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jerreader.android.AppGraph
import com.jerreader.android.data.LearningItemEntity
import com.jerreader.android.learning.LearningItemActions
import com.jerreader.shared.ui.JerreaderLearningChip
import com.jerreader.shared.ui.JerreaderLearningType
import com.jerreader.shared.ui.JerreaderMotion
import com.jerreader.shared.ui.JerreaderRadius
import com.jerreader.shared.ui.JerreaderRowSeparator
import com.jerreader.shared.ui.LocalDockClearance
import com.jerreader.shared.ui.jerreaderPalette
import com.jerreader.shared.ui.plainSecondary
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

/**
 * 整理结果 (iOS `LearningSuggestionsView`): swipe right to accept, left to ignore, tap a row for the sentences it was
 * found in. TalkBack offers the two swipes as actions of the row.
 */
@Composable
internal fun LearningSuggestionsScreen(graph: AppGraph) {
    val dao = remember(graph) { graph.database.learningAiDao() }
    val actions = remember(graph) { LearningItemActions(dao, graph.learningRecords) }
    val loaded by remember(dao) { dao.observeItemsByStatus("suggested") }
        .collectAsStateWithLifecycle<List<LearningItemEntity>?>(null)
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    var failed by rememberSaveable { mutableStateOf<String?>(null) }
    val suggested = loaded ?: return
    val secondary = MaterialTheme.colorScheme.plainSecondary

    LearningTypography {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                Modifier.widthIn(max = 720.dp).fillMaxSize().testTag("learning-suggestions"),
                contentPadding = PaddingValues(start = 20.dp, top = 16.dp, end = 20.dp, bottom = maxOf(25.dp, LocalDockClearance.current))
            ) {
                if (suggested.isEmpty()) {
                    item(key = "empty") {
                        Text("没有等你确认的内容了。", Modifier.testTag("suggestions-empty"), color = secondary)
                    }
                } else {
                    item(key = "header") {
                        Column(Modifier.fillMaxWidth().padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            LearningActions {
                                LearningButton(
                                    onClick = { graph.applicationScope.launch { actions.acceptAll(suggested) } },
                                    kind = LearningButtonKind.FILLED, modifier = Modifier.testTag("suggestions-accept-all")
                                ) {
                                    Text(
                                        if (suggested.all { it.kind == "word" }) "收藏全部词"
                                        else if (suggested.all { it.kind == "grammar" }) "全部存入语法库"
                                        else "收藏词并存入语法库"
                                    )
                                }
                                LearningButton(
                                    onClick = { graph.applicationScope.launch { actions.dismissAll(suggested) } },
                                    kind = LearningButtonKind.TINTED, modifier = Modifier.testTag("suggestions-dismiss-all")
                                ) { Text("全部忽略") }
                            }
                            Text("右滑收藏词或存入语法库，左滑忽略。", style = JerreaderLearningType.footnote, color = secondary)
                        }
                    }
                    itemsIndexed(suggested, key = { _, item -> "item:" + item.itemKey }) { index, item ->
                        val top = if (index == 0) JerreaderRadius.card else 0.dp
                        val bottom = if (index == suggested.lastIndex) JerreaderRadius.card else 0.dp
                        SuggestionSwipeRow(
                            graph = graph,
                            actions = actions,
                            item = item,
                            expanded = expanded == item.itemKey,
                            onToggle = { expanded = if (expanded == item.itemKey) null else item.itemKey },
                            onFailed = { failed = it },
                            shape = RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom),
                            divider = index != suggested.lastIndex
                        )
                    }
                }
                failed?.let {
                    item(key = "failed") {
                        Text(it, Modifier.padding(top = 16.dp), style = JerreaderLearningType.footnote, color = jerreaderPalette.vermilion)
                    }
                }
            }
        }
    }
}

@Composable
private fun SuggestionSwipeRow(
    graph: AppGraph,
    actions: LearningItemActions,
    item: LearningItemEntity,
    expanded: Boolean,
    onToggle: () -> Unit,
    onFailed: (String) -> Unit,
    shape: Shape,
    divider: Boolean
) {
    var busy by remember { mutableStateOf(false) }
    val acceptLabel = if (item.kind == "word") "收藏这个词" else "存入语法库"
    fun decide(accept: Boolean) {
        if (busy) return
        busy = true
        // The row leaves the list once the item is decided, so the write runs outside the row's own scope.
        graph.applicationScope.launch {
            try {
                if (accept) actions.accept(item) else actions.dismiss(item)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (accept) onFailed("没能加入「${item.canonical}」，稍后再试。")
            } finally {
                busy = false
            }
        }
    }
    val latest by rememberUpdatedState<(Boolean) -> Unit> { decide(it) }
    // A tentative anchor can change while a finger is still down. Only a
    // completed horizontal drag may write to the notebook.
    val scope = rememberCoroutineScope()
    val slide = remember(item.itemKey) { Animatable(0f) }
    fun returnToRest() { scope.launch { slide.animateTo(0f, JerreaderMotion.stateChange()) } }
    val secondary = MaterialTheme.colorScheme.plainSecondary
    val sentences by produceState(emptyList<String>(), expanded, item.itemKey) {
        value = if (!expanded) emptyList() else {
            val dao = graph.database.learningAiDao()
            val keys = dao.sourcesOf(item.itemKey).map { it.sentenceKey }
            val rows = dao.sentencesByKeys(keys)
            keys.mapNotNull { key -> rows.firstOrNull { it.sentenceKey == key }?.sourceText }.take(2)
        }
    }

    Box(Modifier.fillMaxWidth().clip(shape)) {
        if (slide.value != 0f) {
            val accept = slide.value > 0f
            Box(
                Modifier.matchParentSize().background(if (accept) jerreaderPalette.jade else Color.Gray)
                    .padding(horizontal = 20.dp),
                contentAlignment = if (accept) Alignment.CenterStart else Alignment.CenterEnd
            ) {
                Text(
                    if (accept) acceptLabel else "忽略",
                    style = JerreaderLearningType.subheadline.copy(fontWeight = FontWeight.SemiBold), color = Color.White
                )
            }
        }
        Column(
            Modifier.fillMaxWidth().offset { IntOffset(slide.value.roundToInt(), 0) }
                .background(jerreaderPalette.raisedPaper)
                .pointerInput(item.itemKey) {
                    val threshold = 56.dp.toPx()
                    detectHorizontalDragGestures(
                        onDragCancel = { returnToRest() },
                        onDragEnd = {
                            val distance = slide.value
                            returnToRest()
                            if (abs(distance) >= threshold) latest(distance > 0f)
                        }
                    ) { change, delta ->
                        change.consume()
                        val width = size.width.toFloat()
                        scope.launch(start = CoroutineStart.UNDISPATCHED) {
                            slide.snapTo((slide.value + delta).coerceIn(-width, width))
                        }
                    }
                }
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .testTag("suggestion-${item.itemKey}")
                    .semantics {
                        stateDescription = if (expanded) "已展开" else "已收起"
                        customActions = listOf(
                            CustomAccessibilityAction(acceptLabel) { decide(true); true },
                            CustomAccessibilityAction("忽略") { decide(false); true }
                        )
                    }
                    .clickable(onClickLabel = if (expanded) "收起原句" else "查看原句", onClick = onToggle)
                    .heightIn(min = 52.dp)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            if (item.kind == "grammar") item.canonical else item.surface.ifEmpty { item.canonical },
                            style = JerreaderLearningType.headline
                        )
                        item.reading?.takeIf { it.isNotEmpty() && item.kind == "word" }
                            ?.let { Text(it, style = JerreaderLearningType.subheadline, color = secondary) }
                    }
                    item.level?.takeIf { it.isNotEmpty() }?.let {
                        JerreaderLearningChip(if (item.kind == "grammar" && item.levelSource == "ai") "$it · AI 估" else it)
                    }
                    if (item.isHomograph) JerreaderLearningChip("中日同形异义", tint = jerreaderPalette.vermilion)
                }
                if (item.meaning.isNotEmpty()) Text(item.meaning, style = JerreaderLearningType.subheadline, color = secondary)
                sentences.forEach { Text(it, Modifier.padding(top = 2.dp), style = JerreaderLearningType.footnote, color = secondary) }
            }
            if (divider) JerreaderRowSeparator(start = 16.dp)
        }
    }
}
