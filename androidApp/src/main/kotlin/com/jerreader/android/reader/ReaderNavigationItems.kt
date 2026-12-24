package com.jerreader.android.reader

import com.jerreader.android.data.ReadingBookmarkEntity
import com.jerreader.shared.ui.ReaderBookmarkItem
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** A stored bookmark as 阅读导航 lists it, in the novel, PDF and comic readers. */
internal fun ReadingBookmarkEntity.toNavigationItem() = ReaderBookmarkItem(
    id = id,
    title = chapterTitle,
    detail = excerpt?.takeIf(String::isNotBlank)?.take(80),
    progress = progress,
    time = SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(Date(createdAtEpochMillis))
)
