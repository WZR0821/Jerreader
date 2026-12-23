package com.jerreader.android.ui

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.jerreader.android.AppGraph
import com.jerreader.android.comic.ComicReadingDirection
import com.jerreader.android.reader.ReaderPublicationLayout
import com.jerreader.android.reader.decodeStoredReaderPreferences
import com.jerreader.shared.library.LibraryBook
import com.jerreader.shared.library.ReaderTextOrientation
import com.jerreader.shared.ui.DeskContent
import org.json.JSONObject

@Composable
internal fun deskContent(graph: AppGraph, book: LibraryBook): DeskContent {
    val settings by graph.learningAISettings.settings.collectAsState()
    val line = if (settings.savesHistory && book.lastOpenedAtEpochMillis != null) {
        key(book.id) {
            remember(book.id) { graph.database.learningAiDao().deskLine(book.id) }
                .collectAsState(initial = null).value
        }
    } else null
    val comic = book.sourceFormat.equals("comic", true)
    val (vertical, rtl) = remember(book) {
        val stored = graph.appSettings.publicationLayout(book.id)
        val japanese = book.language?.startsWith("ja", ignoreCase = true) == true
        val reading = if (comic) {
            if (graph.comicStates.state(book.id).direction(book.language) == ComicReadingDirection.RIGHT_TO_LEFT)
                ReaderPublicationLayout.VERTICAL_RTL else ReaderPublicationLayout.HORIZONTAL_LTR
        } else {
            val detected = ReaderPublicationLayout.entries.firstOrNull { it.name == stored }
                ?: if (japanese) ReaderPublicationLayout.VERTICAL_RTL else ReaderPublicationLayout.HORIZONTAL_LTR
            when (decodeStoredReaderPreferences(book.preferencesJson,
                graph.appSettings.preferences.value.defaultReaderAppearance).appearance.orientation) {
                ReaderTextOrientation.HORIZONTAL -> ReaderPublicationLayout.HORIZONTAL_LTR
                ReaderTextOrientation.VERTICAL -> ReaderPublicationLayout.VERTICAL_RTL
                ReaderTextOrientation.PUBLICATION -> detected
            }
        }
        reading.verticalText to reading.rightToLeft
    }
    val chapter = remember(book.locatorJson) {
        book.locatorJson?.let { runCatching { JSONObject(it).optString("title") }.getOrNull() }
    }
    return DeskContent(vertical, rtl, chapter, line?.sourceText, line?.translatedText,
        if (comic) line?.cropFileName else null, line?.pageIndex)
}
