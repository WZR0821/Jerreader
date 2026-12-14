package com.jerreader.shared.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * 2.10.0 (A2): a page bar's text button as a glass capsule, as iOS 26 draws 取消 / 返回 / 继续 / 生成
 * in a navigation bar (the same glass the shelf's round buttons use). [emphasized] is the semibold one
 * (继续, 生成, 完成). [tint] replaces the accent for a page that has its own (the dark 调整边框 page);
 * [glassTint] is the glass's own colour there.
 */
@Composable
fun GlassBarTextButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    emphasized: Boolean = false,
    tint: Color? = null,
    glassTint: Color? = null
) {
    val label = if (enabled) (tint ?: MaterialTheme.colorScheme.primary) else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
    Box(
        modifier = modifier
            .height(44.dp)
            .defaultMinSize(minWidth = 44.dp)
            // iOS 26 lifts the nav-bar capsules off the page with a soft shadow; outside the shape
            // only, so the glass shows none inside. Light paper, and not on a page with its own tint.
            .then(if (glassTint != null || jerreaderPalette.isDark) Modifier else Modifier.jerreaderOutsideShadow(JerreaderGlassShadow.PILL, CircleShape))
            .glassSurface(CircleShape, GlassRole.Pill, glassTint ?: jerreaderPalette.paper)
            .clip(CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text,
            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = if (emphasized) FontWeight.SemiBold else FontWeight.Normal),
            color = label,
            maxLines = 1
        )
    }
}
