package com.jerreader.android.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.translation.TranslationResult
import com.jerreader.shared.ui.GlassEdge
import com.jerreader.shared.ui.GlassLevel
import com.jerreader.shared.ui.GlassRole
import com.jerreader.shared.ui.JerreaderGlassScope
import com.jerreader.shared.ui.JerreaderIcon
import com.jerreader.shared.ui.JerreaderPillOption
import com.jerreader.shared.ui.JerreaderPillPicker
import com.jerreader.shared.ui.JerreaderTabBar
import com.jerreader.shared.ui.JerreaderTheme
import com.jerreader.shared.ui.LibraryToolbarButton
import com.jerreader.shared.ui.LocalGlassLevelOverride
import com.jerreader.shared.ui.ReaderBottomChrome
import com.jerreader.shared.ui.ReaderTopChrome
import com.jerreader.shared.ui.TranslationCard
import com.jerreader.shared.ui.TranslationCardState
import com.jerreader.shared.ui.TranslationCardSurface
import com.jerreader.shared.ui.glassSource
import com.jerreader.shared.ui.glassSurface
import com.jerreader.shared.ui.jerreaderPalette
import com.jerreader.shared.ui.scrollUnderBars

/**
 * Debug-only, unexported (2.9.0). Draws one of the glass scenes of
 * `ui.GlassSurfacesScreenshotTest` over a busy background, so the screenshots
 * show what the bars, cards and tracks do with what is behind them.
 *
 * Extras: `scene` (reader-flat, reader-glass, card-flat, card-glass, shelf,
 * learning), `dark`, and `level` (a [GlassLevel] name; absent: the device's).
 * The "flat" scenes sit in no scope, as the book reader does (its page is a
 * WebView); the "glass" scenes sit in one, as the comic reader does.
 */
class GlassFixtureActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scene = intent.getStringExtra("scene") ?: "reader-glass"
        val dark = intent.getBooleanExtra("dark", false)
        val pinned = intent.getStringExtra("level")?.let { runCatching { GlassLevel.valueOf(it) }.getOrNull() }
        setContent {
            JerreaderTheme(dark = dark) {
                CompositionLocalProvider(LocalGlassLevelOverride provides pinned) {
                    when (scene) {
                        "reader-flat" -> ReaderScene(scoped = false)
                        "reader-glass" -> ReaderScene(scoped = true)
                        "card-flat" -> CardScene(scoped = false)
                        "card-glass" -> CardScene(scoped = true)
                        "shelf" -> ShelfScene()
                        "learning" -> LearningScene()
                    }
                }
            }
        }
    }
}

private val Stripes = listOf(0xFFD9534FL, 0xFF4F8FD9L, 0xFF3FA66BL, 0xFFE0A030L, 0xFF8E5CC9L).map { Color(it) }

/** Lines of text over bands of colour: what a bar has to cope with. */
@Composable
private fun Body(modifier: Modifier = Modifier) {
    val page = jerreaderPalette.paper
    Column(modifier.fillMaxSize().background(page).padding(horizontal = 18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        repeat(26) { index ->
            if (index % 5 == 2) {
                Box(Modifier.fillMaxWidth().height(34.dp).background(Stripes[index / 5 % Stripes.size]))
            } else {
                Text("吾輩は猫である。名前はまだ無い。どこで生れたかとんと見当がつかぬ。", maxLines = 1)
            }
        }
    }
}

@Composable
private fun ReaderScene(scoped: Boolean) {
    val page = jerreaderPalette.paper
    val content: @Composable () -> Unit = {
        Box(Modifier.fillMaxSize()) {
            Body(if (scoped) Modifier.glassSource() else Modifier)
            ReaderTopChrome(
                chapterTitle = "第一章",
                bookTitle = "吾輩は猫である",
                isBookmarked = false,
                onClose = {},
                onTableOfContents = {},
                onToggleBookmark = {},
                onAppearance = {},
                pageColor = page,
                topInset = 24.dp,
                modifier = Modifier.align(Alignment.TopCenter)
            )
            ReaderBottomChrome(
                chapterLabel = "第一章",
                progress = 0.3,
                showProgress = true,
                chapterLabelAt = { "第一章" },
                onSeek = {},
                canGoToAdjacentChapter = true,
                onPreviousChapter = {},
                onNextChapter = {},
                onPreviousPage = {},
                onNextPage = {},
                isQuickTranslationEnabled = true,
                onToggleQuickTranslation = {},
                pageColor = page,
                bottomInset = 16.dp,
                modifier = Modifier.align(Alignment.BottomCenter)
            )
        }
    }
    if (scoped) JerreaderGlassScope(content) else content()
}

@Composable
private fun CardScene(scoped: Boolean) {
    val content: @Composable () -> Unit = {
        Box(Modifier.fillMaxSize()) {
            Body(if (scoped) Modifier.glassSource() else Modifier)
            TranslationCardSurface(
                modifier = Modifier.align(Alignment.Center).padding(horizontal = 16.dp).widthIn(max = 420.dp)
            ) {
                TranslationCard(
                    state = TranslationCardState.Success(
                        sourceText = "吾輩は猫である。",
                        result = TranslationResult(
                            translatedText = "我是猫。",
                            sourceLanguage = LanguageCode.JAPANESE,
                            targetLanguage = LanguageCode.CHINESE_SIMPLIFIED,
                            providerIdentifier = "fixture"
                        )
                    ),
                    onDismiss = {},
                    onRetry = {},
                    onCopy = {},
                    onOpenSettings = {}
                )
            }
        }
    }
    if (scoped) JerreaderGlassScope(content) else content()
}

/** The shelf's pieces: a title area and a tab bar of glass over covers scrolling under them. */
@Composable
private fun ShelfScene() {
    JerreaderGlassScope {
        val canvas = jerreaderPalette.canvas
        Box(Modifier.fillMaxSize().background(canvas)) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                modifier = Modifier.scrollUnderBars(96.dp, 80.dp).glassSource().fillMaxSize(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                    start = 20.dp, end = 20.dp, top = 96.dp + 24.dp, bottom = 80.dp + 12.dp
                ),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items((0 until 30).toList()) { index ->
                    Box(Modifier.fillMaxWidth().height(150.dp).background(Stripes[index % Stripes.size], RoundedCornerShape(8.dp)))
                }
            }
            Row(
                Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .height(96.dp)
                    .glassSurface(androidx.compose.ui.graphics.RectangleShape, GlassRole.Bar, canvas, edge = GlassEdge.Bottom)
                    .padding(top = 40.dp, end = 20.dp),
                horizontalArrangement = Arrangement.End
            ) {
                LibraryToolbarButton(JerreaderIcon.PLUS, onClick = {})
                LibraryToolbarButton(JerreaderIcon.MORE_CIRCLE, onClick = {})
            }
            JerreaderTabBar(
                tabs = listOf("书架", "学习", "设置"),
                selected = "书架",
                onSelect = {},
                title = { it },
                icon = { when (it) { "书架" -> JerreaderIcon.BOOKS; "学习" -> JerreaderIcon.DICTIONARY; else -> JerreaderIcon.GEAR } },
                modifier = Modifier.align(Alignment.BottomCenter)
            )
        }
    }
}

/** The learning hub's section bar, and the tab bar, over the plain canvas (no scope, as the learning page is). */
@Composable
private fun LearningScene() {
    val canvas = jerreaderPalette.canvas
    Box(Modifier.fillMaxSize().background(canvas)) {
        Column(Modifier.fillMaxSize().padding(top = 60.dp)) {
            JerreaderPillPicker(
                options = listOf(
                    JerreaderPillOption("今天", "今天", JerreaderIcon.CHECKLIST),
                    JerreaderPillOption("词句本", "词句本", JerreaderIcon.BOOKMARK_FILLED),
                    JerreaderPillOption("练习", "练习", JerreaderIcon.REVIEW),
                    JerreaderPillOption("翻译", "翻译", JerreaderIcon.SPEECH_BUBBLE)
                ),
                selected = "词句本",
                onSelect = {},
                modifier = Modifier.padding(horizontal = 20.dp),
                stacked = true,
                minHeight = 44.dp,
                glass = true
            )
        }
        JerreaderTabBar(
            tabs = listOf("书架", "学习", "设置"),
            selected = "学习",
            onSelect = {},
            title = { it },
            icon = { when (it) { "书架" -> JerreaderIcon.BOOKS; "学习" -> JerreaderIcon.DICTIONARY; else -> JerreaderIcon.GEAR } },
            modifier = Modifier.align(Alignment.BottomCenter)
        )
    }
}
