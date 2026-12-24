package com.jerreader.android.ui

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jerreader.android.lexical.BundledEnglishDictionary
import com.jerreader.android.lexical.BundledJapaneseDictionary
import com.jerreader.android.lexical.JapaneseChineseLexicon
import com.jerreader.android.lexical.OfflineDictionaryManifest
import com.jerreader.android.lexical.OfflineDictionaryPackageStore
import com.jerreader.shared.ui.JerreaderGlyph
import com.jerreader.shared.ui.JerreaderIcon
import com.jerreader.shared.ui.JerreaderIconTile
import com.jerreader.shared.ui.JerreaderLearningChip
import com.jerreader.shared.ui.JerreaderLearningType
import com.jerreader.shared.ui.JerreaderRadius
import com.jerreader.shared.ui.jerreaderPalette
import com.jerreader.shared.ui.jerreaderPressScale
import com.jerreader.shared.ui.plainSecondary
import com.jerreader.shared.ui.plainTertiary
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * iOS `OfflineDictionaryView` (离线资源): the guidance, the bundled
 * dictionaries (2.2.3), the sentence models, then the optional full English
 * dictionary card (drive tile 40, headline, a jade 已下载 or grey 未下载 chip;
 * filled 下载 beside a destructive tinted 卸载) and the two licence links.
 */
@Composable
fun OfflineDictionaryScreen(store: OfflineDictionaryPackageStore, models: com.jerreader.android.translation.LocalTranslationModels, modifier: Modifier = Modifier) {
    val status by store.status.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var job by remember { mutableStateOf<Job?>(null) }
    val context = LocalContext.current
    val palette = jerreaderPalette
    val secondary = MaterialTheme.colorScheme.plainSecondary
    DisposableEffect(store) { onDispose { job?.cancel() } }
    LearningPage(modifier) {
        item { LearningHint("基础词典已内置，无需下载。句段翻译需先下载语言包。") }
        item { BundledDictionariesCard() }
        item { LocalTranslationModelsSection(models) }
        item { LearningCard {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                JerreaderIconTile(JerreaderIcon.EXTERNAL_DRIVE, size = 40.dp)
                Text("完整英汉词库（可选下载）", Modifier.weight(1f), style = JerreaderLearningType.headline)
                JerreaderLearningChip(
                    text = if (status.installed) "已下载" else "未下载",
                    tint = if (status.installed) palette.jade else palette.secondaryText
                )
            }
            LearningHint("下载 65.9 MB，安装需预留 300 MB，用于离线查词。")
            if (status.busy) {
                // iOS's ProgressView with a label: the spinner over the line.
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(Modifier.size(20.dp), color = palette.accent, strokeWidth = 2.dp)
                    Text(if (status.removing) "正在卸载…" else "正在下载并建立索引…", style = JerreaderLearningType.subheadline, color = secondary)
                }
            }
            status.message?.let { Text(it, style = JerreaderLearningType.caption, color = secondary) }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                val downloading = status.busy && !status.removing
                LearningButton(enabled = !status.removing && (status.busy || !status.installed), kind = LearningButtonKind.FILLED, onClick = {
                    if (status.busy) job?.cancel() else job = scope.launch { store.install() }
                }) { Text(if (downloading) "取消下载" else "下载") }
                LearningButton(enabled = !status.busy && status.installed, kind = LearningButtonKind.TINTED, destructive = true,
                    onClick = { job = scope.launch { store.remove() } }) { Text("卸载") }
            }
        } }
        // iOS asks for caption but its links still come out at body size.
        item { Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            LearningButton(onClick = { context.startActivity(Intent(Intent.ACTION_VIEW, JapaneseChineseLexicon.LICENSE.toUri())) }) {
                Text("中日词典 · CC BY-SA 4.0", style = JerreaderLearningType.body)
            }
            LearningButton(onClick = { context.startActivity(Intent(Intent.ACTION_VIEW, OfflineDictionaryManifest.LICENSE.toUri())) }) {
                Text("ECDICT · MIT", style = JerreaderLearningType.body)
            }
        } }
    }
}

/**
 * 内置词典 (2.2.3), as iOS `bundledDictionaries`: the two SQLite
 * dictionaries in the APK, word for word as on iOS, each on a muted 44-high
 * row with a tertiary chevron. The ECDICT row opens the project page; the
 * JMdict row, with its attribution, opens the CC BY-SA 4.0 licence.
 */
@Composable
private fun BundledDictionariesCard() {
    val context = LocalContext.current
    LearningCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            JerreaderIconTile(JerreaderIcon.DICTIONARY, size = 40.dp)
            Text("内置词典", Modifier.weight(1f), style = JerreaderLearningType.headline)
        }
        BundledDictionaryRow(BundledEnglishDictionary.TITLE, null) { context.openLink(BundledEnglishDictionary.SOURCE) }
        BundledDictionaryRow(BundledJapaneseDictionary.TITLE, BundledJapaneseDictionary.ATTRIBUTION) {
            context.openLink(BundledJapaneseDictionary.LICENSE)
        }
        // 2.10.0 (A2): as on iOS, the data licences' credits sit here and not on the settings home.
        BundledDictionaryRow(JLPT_CREDIT, null, caption = true) { context.openLink(BundledJapaneseDictionary.LICENSE) }
        BundledDictionaryRow(TAP_WORD_CREDIT, null, caption = true) {}
    }
}

private const val JLPT_CREDIT = "JLPT 词表：yomitan-jlpt-vocab（stephenmk），基于 Jonathan Waller 的 JLPT Resources，按 CC BY-SA 4.0 提供。"
private const val TAP_WORD_CREDIT = "点词切分数据：派生自 JMdict（© Electronic Dictionary Research and Development Group，CC BY-SA 4.0）和 ECDICT（MIT）。"

@Composable
private fun BundledDictionaryRow(
    title: String,
    detail: String?,
    caption: Boolean = false,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .jerreaderPressScale(interaction, pressedScale = 0.98f)
            .background(jerreaderPalette.mutedSurface, RoundedCornerShape(JerreaderRadius.control))
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .heightIn(min = 44.dp)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (caption) {
                Text(title, style = JerreaderLearningType.caption, color = MaterialTheme.colorScheme.plainSecondary)
            } else {
                Text(title, style = JerreaderLearningType.subheadline.copy(fontWeight = FontWeight.SemiBold))
            }
            detail?.let {
                Text(it, style = JerreaderLearningType.caption, color = MaterialTheme.colorScheme.plainSecondary)
            }
        }
        JerreaderGlyph(JerreaderIcon.CHEVRON_FORWARD, MaterialTheme.colorScheme.plainTertiary, Modifier.size(13.dp))
    }
}

private fun android.content.Context.openLink(url: String) {
    runCatching { startActivity(Intent(Intent.ACTION_VIEW, url.toUri())) }
}
