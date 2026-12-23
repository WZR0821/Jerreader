package com.jerreader.android.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.intl.LocaleList
import androidx.text.vertical.compose.VerticalText
import androidx.text.vertical.compose.VerticalTextStyle

@Composable
internal fun HomeColumn(label: String, size: Float, color: Color, modifier: Modifier) {
    VerticalText(text = label, modifier = modifier,
        style = VerticalTextStyle(color = color, fontSize = size.sp, fontFamily = FontFamily.Serif,
            localeList = LocaleList("ja")), maxColumns = 1)
}
