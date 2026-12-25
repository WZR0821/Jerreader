package com.jerreader.shared.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** What stands before the words of a [JerreaderMenuItem], measured on the iOS 26 menu 430 points across. */
enum class JerreaderMenuLead {
    /** iOS `Button("…")`: the words start 24 in. */
    NONE,

    /**
     * iOS `Picker`: a check in the text colour, and its room in every row; the words start 40 in.
     * A row of it with an icon keeps the check's room and puts the icon after it; the words start 70 in.
     */
    CHECK,

    /** iOS `Label`: an icon, or an accent check for the chosen one; the words start 60 in. */
    ICON
}

/**
 * The app's one drop-down menu, drawn as the iOS 26 one: 250 wide, 30 corners,
 * 10 clear above and below the rows, raised paper with a hairline and a soft shadow.
 * A menu is a window of its own and would take the system's density back
 * (see [JerreaderDialog]), so the page's density is handed on to its rows.
 */
@Composable
fun JerreaderMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    val palette = jerreaderPalette
    val density = LocalDensity.current
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        shape = RoundedCornerShape(MenuCorner),
        containerColor = palette.raisedPaper,
        tonalElevation = 0.dp,
        shadowElevation = 6.dp,
        border = BorderStroke(0.5.dp, palette.line)
    ) {
        CompositionLocalProvider(LocalDensity provides density) {
            // Material's own menu column already keeps 8 above and below.
            Column(Modifier.width(MenuWidth).padding(vertical = 2.dp), content = content)
        }
    }
}

/** One row: 42 high, body text on at most two lines; a destructive one has red words. */
@Composable
fun JerreaderMenuItem(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    lead: JerreaderMenuLead = JerreaderMenuLead.NONE,
    checked: Boolean = false,
    icon: JerreaderIcon? = null,
    destructive: Boolean = false,
    enabled: Boolean = true
) {
    val palette = jerreaderPalette
    val ink = (if (destructive) palette.destructive else MaterialTheme.colorScheme.onSurface)
        .let { if (enabled) it else it.copy(alpha = 0.38f) }
    Row(
        modifier
            .fillMaxWidth()
            .then(if (lead == JerreaderMenuLead.NONE) Modifier else Modifier.semantics { if (checked) selected = true })
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 42.dp)
            .padding(end = 20.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        when (lead) {
            JerreaderMenuLead.NONE -> Box(Modifier.width(24.dp))
            JerreaderMenuLead.CHECK -> if (icon != null) {
                Box(Modifier.width(70.dp).padding(start = 24.dp), contentAlignment = Alignment.Center) {
                    JerreaderGlyph(icon, ink, Modifier.size(19.dp))
                }
            } else {
                Box(Modifier.width(40.dp).padding(end = 2.dp), contentAlignment = Alignment.Center) {
                    if (checked) JerreaderGlyph(JerreaderIcon.CHECK, ink, Modifier.size(15.dp))
                }
            }
            JerreaderMenuLead.ICON -> Box(Modifier.width(60.dp).padding(start = 12.dp), contentAlignment = Alignment.Center) {
                // iOS tints a menu's icons, 删除's too: only its words are red.
                val tint = if (enabled) palette.accent else palette.accent.copy(alpha = 0.38f)
                when {
                    icon != null -> JerreaderGlyph(icon, tint, Modifier.size(20.dp))
                    checked -> JerreaderGlyph(JerreaderIcon.CHECK, tint, Modifier.size(17.dp))
                }
            }
        }
        Text(
            text,
            Modifier.weight(1f).padding(vertical = 6.dp),
            color = ink,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** A group's small grey title: a heading, not a greyed-out item. [lead] is that of the rows below it. */
@Composable
fun JerreaderMenuHeading(title: String, lead: JerreaderMenuLead = JerreaderMenuLead.CHECK) {
    Text(
        title,
        Modifier
            .fillMaxWidth()
            .padding(
                start = when (lead) {
                    JerreaderMenuLead.NONE -> 24.dp
                    JerreaderMenuLead.CHECK -> 40.dp
                    JerreaderMenuLead.ICON -> 60.dp
                },
                end = 20.dp, top = 6.dp, bottom = 4.dp
            )
            .semantics { heading() },
        color = jerreaderPalette.secondaryText,
        style = MaterialTheme.typography.labelMedium,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis
    )
}

/** The hairline between two groups, 23 in from both sides. */
@Composable
fun JerreaderMenuDivider() {
    JerreaderDivider(Modifier.padding(horizontal = 23.dp, vertical = 10.dp), color = jerreaderPalette.line)
}

private val MenuWidth = 250.dp
private val MenuCorner = 30.dp
