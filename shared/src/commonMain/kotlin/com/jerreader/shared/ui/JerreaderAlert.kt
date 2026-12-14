package com.jerreader.shared.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/**
 * The app's one alert (2.10.0, R2 A5; A2 redrawn as the iOS 26 alert): a
 * rounded 320dp-wide card in the paper colour, a left-aligned semibold title
 * and a smaller grey message, then the buttons as capsules on a grey fill:
 * two side by side (cancel on the left, the confirming one on the right) or
 * one full-width capsule; with [extraButtons] (three or more, as in iOS 26)
 * all of them stack as full-width capsules: confirm, the extras, dismiss. The signature follows Material's AlertDialog so
 * the call sites swap in by name: [confirmButton] and [dismissButton] are
 * usually a TextButton with a Text; each is stretched over its whole capsule
 * (so the whole capsule is the tap target) and keeps its own text colour
 * (a call site passes the error colour for a destructive one). The card is
 * tinted flat: a dialog window has no backdrop to blur.
 */
@Composable
fun JerreaderAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    properties: DialogProperties = DialogProperties(),
    extraButtons: (@Composable ColumnScope.() -> Unit)? = null
) {
    val colors = jerreaderPalette
    val cardShape = RoundedCornerShape(38.dp)
    JerreaderDialog(onDismissRequest = onDismissRequest, properties = properties) {
        DialogDimAmount(IOS_DIALOG_DIM)
        Column(
            modifier
                .widthIn(max = 320.dp)
                .fillMaxWidth()
                .background(colors.raisedPaper.copy(alpha = 0.96f), cardShape)
                .border(0.5.dp, colors.line, cardShape)
                .clip(cardShape)
        ) {
            Column(
                Modifier.fillMaxWidth().padding(start = 30.dp, end = 30.dp, top = 24.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (title != null) {
                    ProvideTextStyle(MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Start)) {
                        title()
                    }
                }
                if (text != null) {
                    ProvideTextStyle(MaterialTheme.typography.bodyMedium.copy(textAlign = TextAlign.Start)) {
                        CompositionLocalProvider(LocalContentColor provides colors.secondaryText) {
                            text()
                        }
                    }
                }
            }
            if (extraButtons == null) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (dismissButton != null) {
                        AlertCapsule(Modifier.weight(1f)) { dismissButton() }
                    }
                    AlertCapsule(Modifier.weight(1f)) { confirmButton() }
                }
            } else {
                // Three or more buttons (iOS 26): full-width capsules stacked, the
                // confirming one on top, the extras in order, the dismissing one last.
                Column(
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AlertCapsule(Modifier.fillMaxWidth()) { confirmButton() }
                    extraButtons()
                    if (dismissButton != null) {
                        AlertCapsule(Modifier.fillMaxWidth()) { dismissButton() }
                    }
                }
            }
        }
    }
}

/** One alert button's capsule: a grey fill, 47dp high; its child is stretched over all of it. */
@Composable
fun AlertCapsule(modifier: Modifier, content: @Composable () -> Unit) {
    Box(
        modifier
            .height(47.dp)
            .clip(CircleShape)
            .background(jerreaderPalette.mutedSurface, CircleShape),
        contentAlignment = Alignment.Center,
        propagateMinConstraints = true
    ) {
        ProvideTextStyle(TextStyle(fontWeight = FontWeight.SemiBold)) { content() }
    }
}
