package com.jerreader.shared.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The shelf while its books are still being read (2.10.0, R2 A6): the grid's
 * cover tiles and title lines as grey shapes breathing softly, where a lone
 * spinner stood. Sizes follow the shelf grid (three columns on a phone, the
 * same side padding), so the books land where their shapes were. With reduced
 * motion the shapes stay still.
 */
@Composable
internal fun LibraryShelfSkeleton(modifier: Modifier = Modifier) {
    val reduceMotion = LocalJerreaderReduceMotion.current
    val shade = MaterialTheme.colorScheme.onSurface.copy(alpha = if (jerreaderPalette.isDark) 0.10f else 0.07f)
    val pulse = if (reduceMotion) 1f else {
        val transition = rememberInfiniteTransition(label = "shelfSkeleton")
        val value by transition.animateFloat(
            initialValue = 1f,
            targetValue = 0.55f,
            animationSpec = infiniteRepeatable(tween(durationMillis = 900, easing = LinearEasing), RepeatMode.Reverse),
            label = "shelfSkeletonPulse"
        )
        value
    }
    BoxWithConstraints(modifier.fillMaxSize().clearAndSetSemantics { contentDescription = "正在读取书架" }) {
        val sidePadding: Dp = ((maxWidth - 1_120.dp) / 2).coerceAtLeast(JerreaderSpacing.lg)
        val columns = if (maxWidth >= 600.dp) GridCells.Adaptive(132.dp) else GridCells.Fixed(3)
        LazyVerticalGrid(
            columns = columns,
            modifier = Modifier.fillMaxSize().alpha(pulse),
            userScrollEnabled = false,
            contentPadding = PaddingValues(start = sidePadding, end = sidePadding, top = JerreaderSpacing.xxs, bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(JerreaderSpacing.md),
            verticalArrangement = Arrangement.spacedBy(JerreaderSpacing.md)
        ) {
            items(12) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .aspectRatio(2f / 3f)
                            .clip(RoundedCornerShape(JerreaderRadius.cover))
                            .background(shade)
                    )
                    Box(Modifier.fillMaxWidth(0.8f).height(10.dp).clip(RoundedCornerShape(5.dp)).background(shade))
                    Box(Modifier.fillMaxWidth(0.5f).height(8.dp).clip(RoundedCornerShape(4.dp)).background(shade))
                }
            }
        }
    }
}
