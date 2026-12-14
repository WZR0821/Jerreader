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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jerreader.shared.ui.JerreaderGlyph
import com.jerreader.shared.ui.JerreaderIcon
import com.jerreader.shared.ui.JerreaderTheme
import com.jerreader.shared.ui.jerreaderPalette

/**
 * Debug-only, unexported (2.10.0 R2 A7): the icon gallery laid out as iOS's
 * `IconGalleryDebug` is, so the two can be compared cell by cell. Extras: `page`
 * (1-based, 30 cells a page, three to a row) and `dark`. Each cell: the SF
 * symbol name iOS draws, its group (A: real SF where Android draws its own, B:
 * shared drawings, C: concepts that differ), then the Android drawing at 24dp,
 * 17dp and 17dp again (the stroke does not change with weight here, so the
 * third is the second). A dash means no Android drawing for that name yet.
 * The list and order come from `IconGalleryDebug.swift`.
 *
 * Open: `am start -n com.jerreader.android/.ui.IconGalleryActivity --ei page 1`.
 */
class IconGalleryActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val page = intent.getIntExtra("page", 1).coerceIn(1, PAGE_COUNT)
        val dark = intent.getBooleanExtra("dark", false)
        setContent {
            JerreaderTheme(dark = dark) { Gallery(page) }
        }
    }
}

private const val PAGE_SIZE = 30
private val PAGE_COUNT: Int get() = (iconGalleryEntries.size + PAGE_SIZE - 1) / PAGE_SIZE

@Composable
private fun Gallery(page: Int) {
    val colors = jerreaderPalette
    val entries = iconGalleryEntries.drop((page - 1) * PAGE_SIZE).take(PAGE_SIZE)
    Column(
        Modifier.fillMaxSize().background(colors.canvas).statusBarsPadding().padding(horizontal = 12.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
            Text("图标画廊 $page/$PAGE_COUNT", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text("24 常规 | 17 常规 | 17 半粗", style = MaterialTheme.typography.labelSmall, color = colors.secondaryText)
        }
        entries.chunked(3).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { (name, group, icon) -> Cell(name, group, icon, Modifier.weight(1f)) }
                repeat(3 - row.size) { Box(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun Cell(name: String, group: String, icon: JerreaderIcon?, modifier: Modifier) {
    val colors = jerreaderPalette
    Column(
        modifier.height(60.dp).background(colors.mutedSurface, RoundedCornerShape(10.dp)).padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Text(name, fontFamily = FontFamily.Monospace, fontSize = 10.sp, maxLines = 1)
        Text("$group·安卓", fontSize = 9.sp, color = colors.secondaryText)
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            if (icon == null) {
                Text("—", color = colors.secondaryText)
            } else {
                val tint = androidx.compose.material3.MaterialTheme.colorScheme.onSurface
                JerreaderGlyph(icon, tint, Modifier.size(24.dp))
                JerreaderGlyph(icon, tint, Modifier.size(17.dp))
                JerreaderGlyph(icon, tint, Modifier.size(17.dp))
            }
        }
    }
}

/** (SF name as iOS lists it, group, the Android drawing or null). */
private val iconGalleryEntries: List<Triple<String, String, JerreaderIcon?>> = listOf(
    Triple("arrow.clockwise", "A", JerreaderIcon.RESTORE),
    Triple("arrow.counterclockwise", "A", JerreaderIcon.RESTORE),
    Triple("arrow.left.arrow.right", "A", JerreaderIcon.SWAP),
    Triple("doc.on.doc", "A", JerreaderIcon.COPY),
    Triple("gearshape", "A", JerreaderIcon.GEAR),
    Triple("star", "A", JerreaderIcon.STAR_OUTLINE),
    Triple("star.fill", "A", JerreaderIcon.STAR_FILLED),
    Triple("star.slash", "A", JerreaderIcon.STAR_SLASH),
    Triple("speaker.wave.2", "A", JerreaderIcon.SPEAKER),
    Triple("stop.fill", "A", JerreaderIcon.STOP),
    Triple("sparkle.magnifyingglass", "A", JerreaderIcon.SPARKLE_MAGNIFYINGGLASS),
    Triple("highlighter", "A", JerreaderIcon.HIGHLIGHTER),
    Triple("pencil.line", "A", JerreaderIcon.PENCIL_LINE),
    Triple("pencil", "A", JerreaderIcon.PENCIL),
    Triple("character.book.closed", "A", JerreaderIcon.DICTIONARY),
    Triple("quote.opening", "A", JerreaderIcon.QUOTE_OPENING),
    Triple("circle.lefthalf.filled", "A", JerreaderIcon.CIRCLE_LEFTHALF_FILLED),
    Triple("photo", "A", JerreaderIcon.PHOTO),
    Triple("crop", "A", JerreaderIcon.CROP),
    Triple("eye", "A", JerreaderIcon.EYE),
    Triple("eye.slash", "A", JerreaderIcon.EYE_SLASH),
    Triple("xmark.circle", "A", JerreaderIcon.CLOSE_CIRCLE),
    Triple("xmark.circle.fill", "A", JerreaderIcon.CLOSE_CIRCLE),
    Triple("textformat.size.smaller", "A", JerreaderIcon.TEXTFORMAT_SIZE_SMALLER),
    Triple("books.vertical", "A", JerreaderIcon.BOOKS),
    Triple("arrow.right", "A", JerreaderIcon.ARROW_RIGHT),
    Triple("arrow.up", "A", JerreaderIcon.ARROW_UP),
    Triple("arrow.up.right", "A", JerreaderIcon.ARROW_UP_RIGHT),
    Triple("chevron.up", "A", JerreaderIcon.CHEVRON_UP),
    Triple("chevron.right", "A", JerreaderIcon.CHEVRON_RIGHT),
    Triple("chevron.left", "A", JerreaderIcon.CHEVRON_LEFT),
    Triple("chevron.down", "A", JerreaderIcon.CHEVRON_DOWN),
    Triple("checkmark", "A", JerreaderIcon.CHECK),
    Triple("checkmark.circle.fill", "A", JerreaderIcon.CHECK_CIRCLE),
    Triple("circle", "A", null),
    Triple("checklist", "A", JerreaderIcon.CHECKLIST),
    Triple("list.bullet.rectangle", "A", null),
    Triple("list.bullet", "A", JerreaderIcon.TABLE_OF_CONTENTS),
    Triple("magnifyingglass", "A", JerreaderIcon.SEARCH),
    Triple("text.magnifyingglass", "A", JerreaderIcon.TEXT_LINE_MAGNIFY),
    Triple("bookmark", "A", JerreaderIcon.BOOKMARK_OUTLINE),
    Triple("note.text", "A", JerreaderIcon.NOTE),
    Triple("trash", "A", JerreaderIcon.TRASH),
    Triple("ellipsis", "A", JerreaderIcon.MORE),
    Triple("ellipsis.circle", "A", JerreaderIcon.MORE_CIRCLE),
    Triple("square.and.arrow.up", "A", JerreaderIcon.SHARE),
    Triple("sparkles", "A", JerreaderIcon.SPARKLES),
    Triple("person.crop.circle.badge.checkmark", "A", JerreaderIcon.PERSON_CROP_CIRCLE_BADGE_CHECKMARK),
    Triple("questionmark.circle", "A", JerreaderIcon.QUESTION),
    Triple("exclamationmark.triangle", "A", JerreaderIcon.WARNING),
    Triple("externaldrive.badge.exclamationmark", "A", null),
    Triple("character.bubble", "A", JerreaderIcon.SPEECH_BUBBLE),
    Triple("books.vertical.fill", "B", JerreaderIcon.BOOKS),
    Triple("character.book.closed.fill", "B", JerreaderIcon.DICTIONARY),
    Triple("gearshape.fill", "B", JerreaderIcon.GEAR),
    Triple("clock", "B", JerreaderIcon.CLOCK),
    Triple("clock.arrow.circlepath", "B", JerreaderIcon.CLOCK),
    Triple("chart.line.uptrend.xyaxis", "B", JerreaderIcon.TREND),
    Triple("square.grid.2x2.fill", "B", JerreaderIcon.GRID),
    Triple("folder", "B", JerreaderIcon.FOLDER),
    Triple("folder.fill", "B", JerreaderIcon.FOLDER),
    Triple("arrow.up.arrow.down", "B", JerreaderIcon.SORT),
    Triple("plus", "B", JerreaderIcon.PLUS),
    Triple("xmark", "B", JerreaderIcon.CLOSE),
    Triple("slider.horizontal.3", "B", JerreaderIcon.SLIDERS),
    Triple("paintpalette.fill", "B", JerreaderIcon.PALETTE_FILLED),
    Triple("PALETTE_FILLED", "B", JerreaderIcon.PALETTE_FILLED),
    Triple("textformat", "B", JerreaderIcon.TEXT_FORMAT),
    Triple("textformat.size", "B", JerreaderIcon.TEXT_FORMAT),
    Triple("doc.richtext", "B", JerreaderIcon.DOC_PDF),
    Triple("doc.text.fill", "B", JerreaderIcon.DOC_WORD),
    Triple("text.document.fill", "B", JerreaderIcon.DOC_PLAIN),
    Triple("book.closed", "B", JerreaderIcon.BOOK_CLOSED),
    Triple("lock", "B", JerreaderIcon.LOCK),
    Triple("checkmark.shield", "B", JerreaderIcon.SHIELD),
    Triple("externaldrive", "B", JerreaderIcon.EXTERNAL_DRIVE),
    Triple("EXTERNAL_DRIVE_FILLED", "B", JerreaderIcon.EXTERNAL_DRIVE_FILLED),
    Triple("hand.raised", "B", JerreaderIcon.HAND),
    Triple("HAND_FILLED", "B", JerreaderIcon.HAND_FILLED),
    Triple("SPARKLES", "B", JerreaderIcon.SPARKLES),
    Triple("info.circle", "B", JerreaderIcon.INFO),
    Triple("arrow.down.to.line", "B", JerreaderIcon.DOWNLOAD),
    Triple("square.and.arrow.down", "B", JerreaderIcon.DOWNLOAD),
    Triple("rectangle.on.rectangle", "B", JerreaderIcon.REVIEW),
    Triple("text.quote", "B", JerreaderIcon.SENTENCES),
    Triple("chart.bar", "B", JerreaderIcon.CHART),
    Triple("photo.fill", "B", JerreaderIcon.PHOTO_FILLED),
    Triple("character.bubble.fill", "B", JerreaderIcon.TRANSLATION_BUBBLE_FILLED),
    Triple("bubble.left.fill", "B", JerreaderIcon.SPEECH_BUBBLE_FILLED),
    Triple("bookmark.fill", "B", JerreaderIcon.BOOKMARK_FILLED),
    Triple("chevron.forward", "B", JerreaderIcon.CHEVRON_FORWARD),
    Triple("chevron.up.chevron.down", "B", JerreaderIcon.CHEVRON_UP_DOWN),
    Triple("chevron.backward.2", "B", JerreaderIcon.CHEVRON_DOUBLE_LEFT),
    Triple("chevron.forward.2", "B", JerreaderIcon.CHEVRON_DOUBLE_RIGHT),
    Triple("checkmark.circle", "B", JerreaderIcon.CHECK_CIRCLE),
    Triple("sun.max", "C", JerreaderIcon.SUN_MAX),
    Triple("timer", "C", JerreaderIcon.TIMER),
    Triple("arrow.forward.circle", "C", JerreaderIcon.ARROW_FORWARD_CIRCLE),
    Triple("apple.logo", "C", null),
    Triple("network", "C", null),
    Triple("textformat.abc", "C", null),
    Triple("text.alignleft", "C", JerreaderIcon.TEXT_ALIGN_LEFT),
    Triple("line.3.horizontal.decrease.circle", "C", JerreaderIcon.FUNNEL),
    Triple("bolt.horizontal.circle", "C", JerreaderIcon.BOLT_HORIZONTAL_CIRCLE),
    Triple("arrow.clockwise.circle", "C", JerreaderIcon.ARROW_TRIANGLE_CIRCLEPATH),
    Triple("play.fill", "C", null),
    Triple("book.pages.fill", "C", null),
    Triple("lock.shield", "C", null),
    Triple("photo.on.rectangle.angled", "C", null),
    Triple("rectangle.split.2x1", "C", JerreaderIcon.RECTANGLE_SPLIT),
    Triple("laptopcomputer.and.iphone", "C", null),
    Triple("text.line.magnify", "C", JerreaderIcon.TEXT_LINE_MAGNIFY),
    Triple("folder.badge.plus", "C", null),
    Triple("waveform", "C", null),
    Triple("wifi.slash", "C", null),
    Triple("cpu", "C", null),
    Triple("keyboard", "C", null),
    Triple("selection.pin.in.out", "C", null),
    Triple("rectangle.stack", "C", null),
    Triple("rectangle.portrait.on.rectangle.portrait", "C", null),
    Triple("rectangle.inset.filled.and.person.filled", "C", null),
    Triple("externaldrive.badge.timemachine", "C", null),
    Triple("exclamationmark.book.closed.fill", "C", null),
    Triple("lock.doc.fill", "C", null),
    Triple("text.book.closed.fill", "C", null),
    Triple("square.and.arrow.down.fill", "C", null),
)
