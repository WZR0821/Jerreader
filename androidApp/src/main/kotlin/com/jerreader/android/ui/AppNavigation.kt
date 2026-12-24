package com.jerreader.android.ui

import androidx.compose.runtime.Composable
import com.jerreader.shared.ui.JerreaderIcon
import com.jerreader.shared.ui.JerreaderTabBar

enum class AndroidAppTab(val title: String, internal val icon: JerreaderIcon) {
    LIBRARY("书架", JerreaderIcon.BOOKS),
    LEARNING("学习", JerreaderIcon.DICTIONARY),
    SETTINGS("设置", JerreaderIcon.GEAR)
}

@Composable
fun AppNavigationBar(selected: AndroidAppTab, search: () -> Unit = {}, clock: com.jerreader.shared.ui.DockIdle? = null, due: Int = 0, onSelected: (AndroidAppTab) -> Unit) {
    com.jerreader.shared.ui.HomeNavigation(AndroidAppTab.entries, selected, onSelected,
        title = { it.title }, icon = { it.icon }, search = search, session = clock, badge = { if (it == AndroidAppTab.LEARNING) due else 0 })
}
