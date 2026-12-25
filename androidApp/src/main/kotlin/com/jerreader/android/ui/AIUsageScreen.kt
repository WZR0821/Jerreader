package com.jerreader.android.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jerreader.android.data.AIUsageDayView
import com.jerreader.android.data.AIUsageEventView
import com.jerreader.android.usage.AIUsagePeriods
import com.jerreader.android.usage.AIUsageRange
import com.jerreader.android.usage.AIUsageRecording
import com.jerreader.android.usage.AIUsageRepository
import com.jerreader.android.usage.AIUsageSummary
import com.jerreader.android.usage.AIUsageTotals
import com.jerreader.android.usage.DeepSeekBalanceResult
import com.jerreader.shared.translation.AIFeature
import com.jerreader.shared.translation.AIUsageNumberFormat
import com.jerreader.shared.translation.DeepSeekBalanceRules
import com.jerreader.shared.ui.JerreaderConfirmPopover
import com.jerreader.shared.ui.JerreaderGlyph
import com.jerreader.shared.ui.JerreaderIcon
import com.jerreader.shared.ui.JerreaderSegmentedPicker
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/*
 * 用量 (2.9.0): what the AI requests of this device cost in tokens, from the
 * top card of 设置 › AI 大模型, from a provider's page, and on a page of its
 * own. The numbers are kept on the device only and never go into a backup;
 * DeepSeek's balance is asked of DeepSeek and kept for 30 seconds.
 */

/** The daily rows since [fromDay] (all of them for the empty string), live. */
@Composable
private fun usageRows(repository: AIUsageRepository?, fromDay: String): List<AIUsageDayView> {
    val flow = remember(repository, fromDay) {
        repository?.accountedDays(fromDay) ?: MutableStateFlow<List<AIUsageDayView>>(emptyList())
    }
    val rows by flow.collectAsState(initial = emptyList())
    return rows
}

/**
 * The balance line of a provider: null where no balance is asked for (not
 * DeepSeek, or no key); asks for it once the page shows, at most every 30 seconds.
 */
@Composable
internal fun rememberBalanceLine(entryID: String, baseURL: String, apiKey: String): String? {
    val service = AIUsageRecording.balance
    val available = service != null && service.isAvailable(baseURL, apiKey)
    val results by (service?.results ?: remember { MutableStateFlow<Map<String, DeepSeekBalanceResult>>(emptyMap()) }).collectAsState()
    LaunchedEffect(entryID, baseURL, apiKey, available) {
        if (available) service.refresh(entryID, baseURL, apiKey)
    }
    if (!available) return null
    return when (val result = results[entryID]) {
        null -> "余额 查询中…"
        is DeepSeekBalanceResult.Loaded ->
            "余额 " + result.balance.display + (result.balance.note?.let { " · $it" } ?: "")
        is DeepSeekBalanceResult.Failed -> "余额查询失败：" + result.reason
    }
}

/** The line under the model on the top card: 今天 and 本月, and the balance when there is one. */
@Composable
internal fun AIUsageSummaryRow(entryID: String, baseURL: String, apiKey: String, onOpen: () -> Unit) {
    val repository = AIUsageRecording.repository ?: return
    val today = remember { repository.today() }
    val ledger = usageRows(repository, AIUsagePeriods.thisMonth(today))
    val rows = ledger.map { it.row }
    val extras = ledger.associate { it.row to it.counts }
    val todayTokens = AIUsageSummary.total(rows.filter { it.day == today.toString() }, extras).totalTokens
    val monthTokens = AIUsageSummary.total(rows, extras).totalTokens
    val balance = rememberBalanceLine(entryID, baseURL, apiKey)
    AIRow(modifier = Modifier.testTag("usage-summary-row"), onClick = onOpen) {
        // iOS: the first line is body-size primary text, the balance under it subheadline grey, 3 apart.
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                "今天 ${AIUsageNumberFormat.tokens(todayTokens)} tokens · 本月 ${AIUsageNumberFormat.tokens(monthTokens)}",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (balance != null) {
                Text(
                    balance,
                    modifier = Modifier.testTag("usage-balance-line"),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (balance.startsWith("余额查询失败")) aiWarning() else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        AIChevron()
    }
}

/** 用量与余额, a provider's page: the balance (DeepSeek only), 今天, 近 7 天, 本月, and the way to the 用量 page. */
@Composable
internal fun AIProviderUsageSection(entryID: String, baseURL: String, apiKey: String, openUsage: () -> Unit) {
    val repository = AIUsageRecording.repository ?: return
    val today = remember { repository.today() }
    val monthStart = AIUsagePeriods.thisMonth(today)
    val weekStart = AIUsagePeriods.lastSevenDays(today)
    val ledger = usageRows(repository, minOf(monthStart, weekStart))
    val rows = AIUsageSummary.forProvider(ledger.map { it.row }, entryID)
    val extras = ledger.associate { it.row to it.counts }
    val balance = rememberBalanceLine(entryID, baseURL, apiKey)
    // iOS keeps the row for a provider that has a balance, even before its key is in.
    val hasBalance = AIUsageRecording.balance != null && DeepSeekBalanceRules.url(baseURL) != null
    val scope = rememberCoroutineScope()
    AISection(title = "用量与余额", footer = "只记在本机，不进备份。") {
        if (hasBalance) {
            row {
                // One row, as iOS: 余额, what it is, and a button that asks again.
                AIRow(modifier = Modifier.testTag("provider-balance-row")) {
                    Text("余额", style = MaterialTheme.typography.bodyLarge)
                    // iOS: a spinner in place of the line until the first answer is in.
                    val querying = balance == "余额 查询中…"
                    if (querying) Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                        androidx.compose.material3.CircularProgressIndicator(
                            Modifier.size(20.dp).semantics { contentDescription = "查询中" }, strokeWidth = 2.dp
                        )
                    } else Text(
                        balance?.removePrefix("余额 ") ?: "填写 API Key 后显示",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyLarge,
                        color = if (balance?.startsWith("余额查询失败") == true) aiWarning()
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.End
                    )
                    JerreaderGlyph(
                        JerreaderIcon.ARROW_CLOCKWISE,
                        MaterialTheme.colorScheme.primary,
                        Modifier
                            .clickable(enabled = balance != null && !querying, role = Role.Button) {
                                val service = AIUsageRecording.balance
                                scope.launch { service?.refresh(entryID, baseURL, apiKey) }
                            }
                            .size(18.dp)
                            .semantics { contentDescription = "刷新余额" }
                            .testTag("refreshBalanceButton")
                    )
                }
            }
        }
        row {
            UsagePeriodRow("今天", AIUsageSummary.total(rows.filter { it.day == today.toString() }, extras))
        }
        row {
            UsagePeriodRow("近 7 天", AIUsageSummary.total(rows.filter { it.day >= weekStart }, extras))
        }
        row {
            UsagePeriodRow("本月", AIUsageSummary.total(rows.filter { it.day >= monthStart }, extras))
        }
        row {
            AIRow(modifier = Modifier.testTag("open-usage-page"), onClick = openUsage) {
                Text("全部用量", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                AIChevron()
            }
        }
    }
}

@Composable
private fun UsagePeriodRow(title: String, totals: AIUsageTotals) {
    // iOS: the two-line usage row is 67.8 from separator to separator.
    AIRow(modifier = Modifier.testTag("usage-period-$title"), minHeight = AIListMetrics.twoLineRowHeight) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            UsageLineText(totals.line)
        }
    }
}

/** A usage line in small grey type that wraps only between its parts ([AIUsageSummary.drawn]). */
@Composable
private fun UsageLineText(line: String) {
    Text(
        AIUsageSummary.drawn(line),
        modifier = Modifier.semantics { contentDescription = line },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

private val EVENT_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("M月d日 HH:mm")

/** The 用量 page: a time range, totals by provider and model and by feature, the latest requests, and 清空用量记录. */
@Composable
internal fun AIUsagePage(
    backTitle: String,
    onBack: () -> Unit,
    bottomBar: @Composable () -> Unit,
    /** Only this provider's requests, when opened from its own page (iOS `providerID`). */
    providerID: String? = null
) {
    val repository = AIUsageRecording.repository
    var rangeName by rememberSaveable { mutableStateOf(AIUsageRange.TODAY.name) }
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    val range = AIUsageRange.entries.firstOrNull { it.name == rangeName } ?: AIUsageRange.TODAY
    val today = remember(repository) { repository?.today() ?: java.time.LocalDate.now() }
    val fromDay = range.fromDay(today)
    val ledger = usageRows(repository, fromDay).filter { providerID == null || it.row.providerId == providerID }
    val rows = ledger.map { it.row }
    val extras = ledger.associate { it.row to it.counts }
    val fromMillis = repository?.startOfDayMillis(fromDay) ?: 0L
    val eventFlow = remember(repository, fromMillis) {
        repository?.accountedEvents(fromMillis) ?: MutableStateFlow<List<AIUsageEventView>>(emptyList())
    }
    val allEvents by eventFlow.collectAsState(initial = emptyList())
    val events = allEvents.filter { providerID == null || it.row.providerId == providerID }
    val total = AIUsageSummary.total(rows, extras)
    val scope = rememberCoroutineScope()
    AIPageFrame(title = "用量", backTitle = backTitle, onBack = onBack, bottomBar = bottomBar) { padding ->
        AIListContent(Modifier.padding(padding).consumeWindowInsets(padding)) {
            // iOS: the system segmented control.
            JerreaderSegmentedPicker(
                options = AIUsageRange.entries.map { it.name to it.title },
                selected = range.name,
                onSelect = { rangeName = it },
                modifier = Modifier.semantics { contentDescription = "时间范围" }.testTag("usageRange")
            )
            AISection(
                title = "合计",
                footer = if (total.requests == 0L) "这段时间还没有用量记录。" else "只记在本机，不进备份。带“估”的是应用按文字长度估的，供应商没有返回用量。"
            ) {
                row {
                    AIRow(modifier = Modifier.testTag("usage-total")) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                "${AIUsageNumberFormat.tokens(total.totalTokens)} tokens",
                                // iOS `.title3.weight(.semibold)`.
                                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 20.sp, lineHeight = 25.sp),
                                fontWeight = FontWeight.SemiBold
                            )
                            if (total.requests > 0) UsageLineText(total.line)
                        }
                    }
                }
            }
            val models = AIUsageSummary.byModel(rows, extras)
            if (models.isNotEmpty()) {
                AISection(title = "按供应商和模型") {
                    models.forEach { group ->
                        row(key = group.key) {
                            AIRow(modifier = Modifier.testTag("usage-model-" + group.title)) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        group.title,
                                        style = MaterialTheme.typography.bodyLarge,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    UsageLineText(listOfNotNull(group.detail, group.totals.line).joinToString(" · "))
                                }
                            }
                        }
                    }
                }
            }
            val features = AIUsageSummary.byFeature(rows, extras)
            if (features.isNotEmpty()) {
                AISection(title = "按功能") {
                    features.forEach { group ->
                        row(key = group.key) {
                            AIRow(modifier = Modifier.testTag("usage-feature-" + group.key)) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(group.title, style = MaterialTheme.typography.bodyLarge)
                                    UsageLineText(group.totals.line)
                                }
                            }
                        }
                    }
                }
            }
            if (events.isNotEmpty()) {
                AISection(title = "最近明细", footer = "明细只留 30 天。") {
                    events.forEach { (event, extra) ->
                        row(key = event.id) {
                            AIRow(modifier = Modifier.testTag("usage-event")) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        AIFeature.fromId(event.feature).title + " · " + event.model,
                                        style = MaterialTheme.typography.bodyLarge,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    UsageLineText(
                                        EVENT_TIME.format(Instant.ofEpochMilli(event.timeMillis).atZone(ZoneId.systemDefault())) +
                                            " · " + AIUsageSummary.eventTokens(event, extra)
                                    )
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    if (event.estimated) Text("估", style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    if (!event.success) Text("失败", style = MaterialTheme.typography.labelMedium, color = aiWarning())
                                }
                            }
                        }
                    }
                }
            }
            AISection {
                row {
                    AIActionRow(
                        "清空用量记录",
                        enabled = repository != null && (total.requests > 0 || events.isNotEmpty()),
                        destructive = true,
                        modifier = Modifier.testTag("clearUsageButton"),
                        popover = {
                            if (confirmClear) JerreaderConfirmPopover(
                                "清空用量记录？",
                                "本机记下的所有用量和明细都会删除，无法恢复。",
                                action = "清空",
                                destructive = true,
                                onConfirm = { scope.launch { runCatching { repository?.clear() } } },
                                onDismissRequest = { confirmClear = false }
                            )
                        }
                    ) { confirmClear = true }
                }
            }
        }
    }
}
