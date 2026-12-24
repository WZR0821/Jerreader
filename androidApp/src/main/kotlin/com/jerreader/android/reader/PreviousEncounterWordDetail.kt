package com.jerreader.android.reader

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jerreader.android.AppGraph
import com.jerreader.android.data.WordLookupEntity
import com.jerreader.android.ui.WordRecordDetailScreen

/**
 * The body of the sheet 上次见 opens over the book (iOS `LearningWordDetailLoader`):
 * the word's detail, without 回到原文 since the reader is already open.
 */
@Composable
internal fun PreviousEncounterWordDetail(graph: AppGraph, lookupKey: String) {
    val words by remember(graph) { graph.learningRecords.observeWords() }
        .collectAsStateWithLifecycle<List<WordLookupEntity>?>(initialValue = null)
    val loaded = words ?: return
    val record = loaded.firstOrNull { it.lookupKey == lookupKey }
    if (record == null) {
        Text("这个词已不在词句本里", Modifier.padding(20.dp))
        return
    }
    WordRecordDetailScreen(
        record = record,
        repository = graph.learningRecords,
        graph = graph,
        showOpenSource = false,
        onFavorite = { favorite -> graph.learningRecords.setWordFavorite(record.lookupKey, favorite) }
    )
}
