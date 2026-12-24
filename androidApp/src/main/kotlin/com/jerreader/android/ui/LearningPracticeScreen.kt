package com.jerreader.android.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import com.jerreader.shared.learning.LearningLoop
import kotlinx.coroutines.launch
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jerreader.android.learning.LearningRecordRepository
import com.jerreader.shared.learning.ReadingConfusionItem
import com.jerreader.shared.learning.ReadingConfusionKind
import com.jerreader.shared.learning.ReadingConfusionMap
import com.jerreader.shared.ui.JerreaderGlyph
import com.jerreader.shared.ui.JerreaderIcon
import com.jerreader.shared.ui.JerreaderIconTile
import com.jerreader.shared.ui.JerreaderLearningChip
import com.jerreader.shared.ui.JerreaderLearningMotion
import com.jerreader.shared.ui.JerreaderLearningType
import com.jerreader.shared.ui.JerreaderRadius
import com.jerreader.shared.ui.jerreaderPalette
import com.jerreader.shared.ui.jerreaderPaperCard
import com.jerreader.shared.ui.jerreaderQuoteBar
import com.jerreader.shared.ui.plainSecondary
import com.jerreader.shared.ui.plainTertiary

/** The tools of 练习 and what [LearningPracticeScreen] passes to `onOpen` for each. */
object LearningPracticeTool {
    const val REVIEW_WORDS = "review-words"
    const val REVIEW_SENTENCES = "review-sentences"
    const val CLOZE = "cloze"
    const val GROWTH = "growth"
    const val HISTORY = "history"
    const val QUIZ = "quiz"
}

/**
 * iOS `LearningPracticeView` (2.7.0, SPEC §7.2): the single-kind reviews with a scope, then the
 * cloze cards, the growth report and the 困惑地图 when the reading left one. What is due today is
 * on 今天; [counts] only fills the two review rows' detail lines.
 */
@Composable
fun LearningPracticeScreen(
    graph: com.jerreader.android.AppGraph,
    counts: LearningRecordRepository.ReviewCounts?,
    modifier: Modifier = Modifier,
    confusion: ReadingConfusionMap? = null,
    favorites: Set<String> = emptySet(),
    openWord: (String) -> Unit = {},
    onGuide: () -> Unit = {},
    onOpen: (String) -> Unit
) {
    val palette = jerreaderPalette
    LearningPage(modifier) {
        item(key = "local") {
            Column {
                Text(LearningLoop.LOCAL, style = JerreaderLearningType.headline)
                RecentPracticePanel(graph, onGuide)
                PracticeToolRow(
                    "原句挖空", "用收藏的原句回忆词语与表达", JerreaderIcon.NOTE, palette.vermilion,
                    { onOpen(LearningPracticeTool.CLOZE) }, Modifier.testTag("practice-cloze")
                )
            }
        }
        item(key = "ai-label") { Text(LearningLoop.AI, style = JerreaderLearningType.headline) }
        item(key = "tools") {
            val shape = RoundedCornerShape(JerreaderRadius.card)
            Column(Modifier.fillMaxWidth().jerreaderPaperCard(shape).clip(shape)) {
                PracticeToolRow(
                    "AI 出题", "选择翻译缓存或收藏，联网可能产生费用", JerreaderIcon.SPARKLES, palette.accent,
                    { onOpen(LearningPracticeTool.QUIZ) }, Modifier.testTag("practice-quiz"),
                    customIcon = { QuestionBubbleGlyph(it, Modifier.size(20.dp)) }
                )
                PracticeToolDivider()
                PracticeToolRow(
                    "练习记录", "继续未完成的题组，查看答卷和讲解", JerreaderIcon.NOTE, palette.jade,
                    { onOpen(LearningPracticeTool.HISTORY) }, Modifier.testTag("practice-history")
                )
                PracticeToolDivider()
                PracticeToolRow(
                    "词语复习",
                    counts?.let { "到期 ${it.dueWords} · 新 ${it.newWords}，范围可选全部或某本书" } ?: "范围可选全部或某本书",
                    JerreaderIcon.REVIEW, palette.accent, { onOpen(LearningPracticeTool.REVIEW_WORDS) },
                    Modifier.testTag("practice-words")
                )
                PracticeToolDivider()
                PracticeToolRow(
                    "句子与台词复习",
                    counts?.let { "到期 ${it.dueSentences} · 新 ${it.newSentences}，原句或漫画那一格" } ?: "原句或漫画那一格",
                    JerreaderIcon.SENTENCES, palette.jade, { onOpen(LearningPracticeTool.REVIEW_SENTENCES) },
                    Modifier.testTag("practice-sentences")
                )
                PracticeToolDivider()
                PracticeToolRow(
                    "阅读成长报告", "回顾本周阅读与复习记录", JerreaderIcon.CHART, palette.gold,
                    { onOpen(LearningPracticeTool.GROWTH) }, Modifier.testTag("practice-growth")
                )
            }
        }
        if (confusion != null) {
            item(key = "confusion") {
                LearningConfusionMapCard(confusion, favorites, openWord) { key ->
                    graph.applicationScope.launch { graph.learningRecords.setWordFavorite(key, true) }
                }
            }
        }
    }
}

/**
 * iOS `LearningConfusionMapCard`: the map on the practice page, naming each
 * item's book. The reader keeps its own card.
 */
@Composable
private fun LearningConfusionMapCard(confusion: ReadingConfusionMap, favorites: Set<String>, openWord: (String) -> Unit,
                                     modifier: Modifier = Modifier, saveWord: (String) -> Unit) {
    val palette = jerreaderPalette
    val secondary = MaterialTheme.colorScheme.plainSecondary
    Column(
        modifier = modifier
            .fillMaxWidth()
            .jerreaderPaperCard(RoundedCornerShape(JerreaderRadius.card))
            .padding(16.dp)
            .testTag("reading_confusion_map"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            JerreaderIconTile(JerreaderIcon.QUESTION, tint = palette.vermilion)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(text = "困惑地图", style = JerreaderLearningType.headline)
                Text(text = confusion.summary, style = JerreaderLearningType.subheadline, color = secondary)
            }
        }
        confusion.items.forEach { item ->
            Box(Modifier.fillMaxWidth().height(0.5.dp).background(palette.line))
            ConfusionMapItem(item, Modifier.clickable(onClickLabel = "词语详情") { openWord(item.lookupKey) })
            if (item.lookupKey !in favorites) LearningButton(onClick = { saveWord(item.lookupKey) }, kind = LearningButtonKind.TINTED) {
                Text(LearningLoop.mapAction(false))
            }
        }
        Text(
            text = "只根据重复查词、真实原句和复习结果生成，不调用网络。",
            style = JerreaderLearningType.caption2,
            color = secondary
        )
    }
}

/** One item of the map: the term and its kind chip, the book and reason, then the sentence behind a quote bar. */
@Composable
private fun ConfusionMapItem(item: ReadingConfusionItem, modifier: Modifier = Modifier) {
    val tint = confusionTint(item.kind)
    val secondary = MaterialTheme.colorScheme.plainSecondary
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = item.displayTerm,
                modifier = Modifier.weight(1f).alignByBaseline(),
                style = JerreaderLearningType.body.copy(fontWeight = FontWeight.SemiBold)
            )
            JerreaderLearningChip(text = item.kind.title, modifier = Modifier.alignByBaseline(), tint = tint)
        }
        Text(
            text = if (item.sourceBookTitle.isEmpty()) item.reason else "《${item.sourceBookTitle}》 · ${item.reason}",
            style = JerreaderLearningType.footnote,
            color = secondary
        )
        if (item.sentenceContext.isNotEmpty()) {
            Text(
                text = item.sentenceContext,
                modifier = Modifier.jerreaderQuoteBar(tint.copy(alpha = 0.45f), inset = 10.dp, width = 2.dp),
                style = JerreaderLearningType.footnote,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun confusionTint(kind: ReadingConfusionKind): Color {
    val palette = jerreaderPalette
    return when (kind) {
        ReadingConfusionKind.GRAMMAR -> palette.vermilion
        ReadingConfusionKind.RECALL -> palette.gold
        ReadingConfusionKind.WORD_MEANING -> palette.accent
    }
}

/**
 * A tool row inside its card: a 40 tile, headline over a footnote, and the
 * disclosure chevron; a muted wash while pressed and no scaling, as on iOS.
 */
@Composable
private fun PracticeToolRow(
    title: String,
    detail: String,
    icon: JerreaderIcon,
    tint: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    customIcon: (@Composable (Color) -> Unit)? = null
) {
    val palette = jerreaderPalette
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val wash by animateFloatAsState(
        targetValue = if (pressed) 1f else 0f,
        animationSpec = JerreaderLearningMotion.quick(),
        label = "tool-row-wash"
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .drawBehind {
                drawRect(palette.mutedSurface.copy(alpha = palette.mutedSurface.alpha * 0.7f * wash))
            }
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .heightIn(min = 68.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (customIcon == null) {
            JerreaderIconTile(icon, tint = tint, size = 40.dp)
        } else {
            // Same tile as JerreaderIconTile (tint at 14%, radius 0.28 of the side) around a glyph the shared set lacks.
            Box(
                Modifier.size(40.dp).background(tint.copy(alpha = 0.14f), RoundedCornerShape(40.dp * 0.28f)),
                contentAlignment = Alignment.Center
            ) { customIcon(tint) }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(text = title, style = JerreaderLearningType.headline)
            Text(text = detail, style = JerreaderLearningType.footnote, color = MaterialTheme.colorScheme.plainSecondary)
        }
        JerreaderGlyph(JerreaderIcon.CHEVRON_FORWARD, MaterialTheme.colorScheme.plainTertiary, Modifier.size(13.dp))
    }
}

/** The hairline between tool rows, inset past the tile. */
@Composable
private fun PracticeToolDivider(modifier: Modifier = Modifier) {
    Box(
        modifier
            .padding(start = 68.dp)
            .fillMaxWidth()
            .height(0.5.dp)
            .background(jerreaderPalette.line)
    )
}

/** iOS `questionmark.bubble`: a speech bubble with its tail at the bottom left and a question mark inside. */
@Composable
private fun QuestionBubbleGlyph(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val u = size.minDimension / 24f
        val stroke = Stroke(width = 1.65f * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val bubble = Path().apply {
            moveTo(7.5f * u, 3f * u)
            lineTo(16.5f * u, 3f * u)
            quadraticTo(21f * u, 3f * u, 21f * u, 7.5f * u)
            lineTo(21f * u, 12.5f * u)
            quadraticTo(21f * u, 17f * u, 16.5f * u, 17f * u)
            lineTo(11f * u, 17f * u)
            lineTo(7f * u, 20.8f * u)
            lineTo(7f * u, 17f * u)
            quadraticTo(3f * u, 17f * u, 3f * u, 12.5f * u)
            lineTo(3f * u, 7.5f * u)
            quadraticTo(3f * u, 3f * u, 7.5f * u, 3f * u)
            close()
        }
        drawPath(bubble, tint, style = stroke)
        // The "?" of the shared QUESTION glyph, scaled to 55% and centred in the bubble.
        fun x(v: Float) = (12f + (v - 12f) * 0.55f) * u
        fun y(v: Float) = (10f + (v - 11f) * 0.55f) * u
        val mark = Path().apply {
            moveTo(x(9f), y(8f))
            cubicTo(x(9f), y(4f), x(17f), y(5f), x(15f), y(10f))
            cubicTo(x(14f), y(12f), x(12f), y(11f), x(12f), y(14f))
        }
        drawPath(mark, tint, style = stroke)
        drawLine(tint, Offset(x(12f), y(18f)), Offset(x(12f), y(18.1f)), strokeWidth = stroke.width, cap = StrokeCap.Round)
    }
}
