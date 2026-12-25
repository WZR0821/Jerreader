package com.jerreader.android.ui

import androidx.room.withTransaction
import android.app.TimePickerDialog
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jerreader.android.AppGraph
import com.jerreader.android.translation.AIProviderEntry
import com.jerreader.shared.ai.LearningAISettings
import com.jerreader.shared.ai.LearningProactivity
import com.jerreader.shared.ui.FormRowMinHeight
import com.jerreader.shared.ui.JerreaderGlyph
import com.jerreader.shared.ui.JerreaderIcon
import com.jerreader.shared.ui.JerreaderRowSeparator
import com.jerreader.shared.ui.JerreaderUpDownChevron
import com.jerreader.shared.ui.SettingsActionRow
import com.jerreader.shared.ui.SettingsGroup
import com.jerreader.shared.ui.SettingsMenuRow
import com.jerreader.shared.ui.SettingsPage
import com.jerreader.shared.ui.SettingsToggleRow
import com.jerreader.shared.ui.SettingsValueRow
import kotlinx.coroutines.launch

/** What the 每日上限 menu offers, as iOS `LearningSettingsOptions.dailyCaps` titles them; 0 is 不限. The default is 20 万. */
internal val LEARNING_DAILY_CAP_OPTIONS: List<Pair<Long, String>> = listOf(
    0L to "不限",
    50_000L to "5 万",
    100_000L to "10 万",
    200_000L to "20 万",
    500_000L to "50 万"
)

/** iOS `LearningSettingsOptions.proactivityNote`. */
internal fun learningProactivityDescription(value: LearningProactivity): String = when (value) {
    LearningProactivity.Quiet -> "安静：只在你点的时候做事。点词后不自动补充，不自动整理，不自动出题。"
    LearningProactivity.Normal -> "适中：每天第一次打开学习页，整理今天之前读过的句子。自动出题需另行开启。结果等你确认后才进词句本。点词后会补一行本句里的意思。"
    LearningProactivity.Active -> "积极：同适中，整理出的词和语法点直接加入词句本，你可以随时划掉。"
}

/**
 * 学习与 AI, in the groups of iOS `LearningAISettingsView`: 主动度, 每日用量, 学习用的模型, 后台任务
 * (同意发送读过的句子, 仅 Wi-Fi, 暂停), 复习提醒 and 读过的句子. [aiModels] draws the AI 大模型 page
 * this one opens, with the way back as its argument.
 */
@Composable
internal fun LearningAISettingsPage(
    graph: AppGraph,
    backTitle: String,
    onBack: () -> Unit,
    bottomBar: @Composable () -> Unit,
    aiModels: @Composable (onBack: () -> Unit) -> Unit = {}
) {
    var showModels by remember { mutableStateOf(false) }
    BackHandler(enabled = showModels) { showModels = false }
    if (showModels) {
        aiModels { showModels = false }
        return
    }

    val store = graph.learningAISettings
    val settings by store.settings.collectAsState()
    val providers by graph.translationSettings.aiProviders.collectAsState()
    val keyed by graph.translationSettings.keyedProviderIDs.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val reminder = graph.reviewReminder
    var sentenceCount by remember { mutableIntStateOf(0) }
    var books by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var confirmClear by remember { mutableStateOf(false) }
    var clearBook by remember { mutableStateOf<Pair<String, String>?>(null) }
    var cleared by remember { mutableStateOf<String?>(null) }
    var wantsAutoQuiz by remember { mutableStateOf(false) }
    var askConsent by remember { mutableStateOf<LearningProactivity?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var pendingAction by remember { mutableStateOf<String?>(null) }

    fun reload() {
        scope.launch {
            sentenceCount = runCatching { graph.database.learningAiDao().sentenceCount() }.getOrDefault(0)
        }
    }
    LaunchedEffect(Unit) {
        reload()
        books = runCatching { graph.database.bookDao().allBooks() }.getOrDefault(emptyList())
            .sortedBy { it.title }.map { it.id to it.title }
    }

    fun setSettings(change: (LearningAISettings) -> LearningAISettings) {
        store.update(change)
        runCatching { reminder.apply(store.current()) }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val action = pendingAction
        pendingAction = null
        if (!granted) {
            if (action == "reminder") setSettings { it.copy(reminderEnabled = false) }
            notice = "通知没有开启。请到 系统设置 › 通知 › Jerreader 允许后再打开。"
        } else when (action) {
            "reminder" -> { setSettings { it.copy(reminderEnabled = true) }; notice = null }
            "test" -> { notice = if (reminder.sendTestNotification()) null else "通知没有开启，请在系统设置里允许。" }
        }
    }

    val keyedEntries = providers.entries.filter { it.id in keyed }
    val configured = keyedEntries.isNotEmpty()

    SettingsPage(title = "学习与 AI", onBack = onBack, bottomBar = bottomBar, backTitle = backTitle) {
        SettingsGroup(
            title = "主动度",
            footer = learningProactivityDescription(settings.proactivity)
        ) {
            SettingsPillRow(
                title = "主动度",
                options = listOf(
                    LearningProactivity.Quiet to "安静",
                    LearningProactivity.Normal to "适中",
                    LearningProactivity.Active to "积极"
                ),
                selected = settings.proactivity,
                // iOS `needsConsent`: a level above 安静 first asks to send the read sentences.
                onSelect = { value ->
                    if (value != LearningProactivity.Quiet && !settings.sentencesConsent) askConsent = value
                    else setSettings { it.copy(proactivity = value) }
                },
                modifier = Modifier.testTag("learningAI-proactivity"),
                showDivider = false
            )
        }

        SettingsGroup(
            title = "每日用量",
            footer = "全部 AI 功能当天合计的 token 上限。自动整理、出题和点词对照到上限就停；你手动点的操作不拦，只提示。"
        ) {
            val options = if (LEARNING_DAILY_CAP_OPTIONS.any { it.first == settings.dailyTokenCap }) {
                LEARNING_DAILY_CAP_OPTIONS
            } else {
                listOf(settings.dailyTokenCap to "${settings.dailyTokenCap}") + LEARNING_DAILY_CAP_OPTIONS
            }
            SettingsMenuRow(
                title = "每日上限",
                options = options,
                selected = settings.dailyTokenCap,
                onSelect = { value -> setSettings { it.copy(dailyTokenCap = value) } },
                modifier = Modifier.testTag("learningAI-dailyCap"),
                showDivider = false
            )
        }

        SettingsGroup(
            title = "学习用的模型",
            footer = if (configured) "整理、出题、讲题和分级用这个模型；不选就用翻译所用的。"
            else "还没有可用的 AI。配置后才能整理、出题和讲题；词表分级、原句挖空和翻面自评照常可用。"
        ) {
            val ownEntry = providers.entry(settings.modelProviderId)
            val chosenModel = settings.model.ifBlank { ownEntry?.model.orEmpty() }
            LearningModelRow(
                value = if (ownEntry == null) "跟随翻译" else "${ownEntry.displayName} · $chosenModel",
                entries = keyedEntries,
                providerId = ownEntry?.id.orEmpty(),
                model = if (ownEntry == null) "" else chosenModel,
                onSelect = { providerId, model -> setSettings { it.copy(modelProviderId = providerId, model = model) } },
                modifier = Modifier.testTag("learningAI-model")
            )
            SettingsLinkRow("AI 大模型", "", { showModels = true }, showDivider = false, minHeight = FormRowMinHeight)
        }

        SettingsGroup(
            title = "后台任务",
            footer = "整理和出题只发送所需文字，不发图片或整章。自动出题可能计费。关闭历史后仍可在译文卡练习。翻译缓存单独保存在本机，仍可手动出题。"
        ) {
            SettingsToggleRow("保存已译句历史", settings.savesHistory, { value -> setSettings { it.copy(savesHistory = value, autoQuiz = value && it.autoQuiz) } })
            SettingsToggleRow("译后自动用 AI 出题", settings.autoQuiz, { value ->
                if (value) {
                    wantsAutoQuiz = true
                    askConsent = if (settings.proactivity == LearningProactivity.Quiet) LearningProactivity.Normal else settings.proactivity
                } else setSettings { it.copy(autoQuiz = false) }
            }, enabled = settings.savesHistory)
            // iOS: turning the consent off also drops 主动度 to 安静.
            SettingsToggleRow(
                "同意发送读过的句子",
                settings.sentencesConsent,
                { value ->
                    setSettings {
                        if (!value) {
                            it.copy(sentencesConsent = false, autoQuiz = false, proactivity = LearningProactivity.Quiet)
                        } else it.copy(sentencesConsent = value)
                    }
                },
                modifier = Modifier.testTag("learningAI-consent")
            )
            SettingsToggleRow(
                "仅 Wi-Fi 时自动做",
                settings.wifiOnly,
                { value -> setSettings { it.copy(wifiOnly = value) } },
                modifier = Modifier.testTag("learningAI-wifiOnly")
            )
            SettingsToggleRow(
                "暂停后台任务",
                settings.queuePaused,
                { value -> setSettings { it.copy(queuePaused = value) } },
                modifier = Modifier.testTag("learningAI-queuePaused"),
                showDivider = false
            )
        }

        SettingsGroup(
            title = "复习提醒",
            footer = notice ?: "只写“今天有 N 个词要复习”，当天没有要复习的词就不提醒。"
        ) {
            SettingsToggleRow(
                "复习提醒",
                settings.reminderEnabled,
                { value ->
                    if (!value) {
                        setSettings { it.copy(reminderEnabled = false) }
                        notice = null
                    } else if (reminder.needsPermissionRequest() && Build.VERSION.SDK_INT >= 33) {
                        pendingAction = "reminder"
                        permission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                    } else if (!reminder.notificationsAllowed()) {
                        // Switched off in the system settings: iOS leaves the toggle off and says where.
                        notice = "通知没有开启。请到 系统设置 › 通知 › Jerreader 允许后再打开。"
                    } else {
                        setSettings { it.copy(reminderEnabled = true) }
                        notice = null
                    }
                },
                modifier = Modifier.testTag("learningAI-reminder"),
                showDivider = settings.reminderEnabled
            )
            if (settings.reminderEnabled) {
                SettingsValueRow(
                    "提醒时间", "%02d:%02d".format(settings.reminderHour, settings.reminderMinute),
                    modifier = Modifier
                        .clickable {
                            TimePickerDialog(
                                context,
                                { _, hour, minute -> setSettings { it.copy(reminderHour = hour, reminderMinute = minute) } },
                                settings.reminderHour, settings.reminderMinute, true
                            ).show()
                        }
                        .testTag("learningAI-reminderTime"),
                    compact = false
                )
                SettingsActionRow(
                    title = "发一条测试通知",
                    onClick = {
                        if (reminder.needsPermissionRequest() && Build.VERSION.SDK_INT >= 33) {
                            pendingAction = "test"
                            permission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            notice = if (reminder.sendTestNotification()) "已发送，稍等一秒。" else "通知没有开启，请在系统设置里允许。"
                        }
                    },
                    modifier = Modifier.testTag("learningAI-testNotification"),
                    showDivider = false
                )
            }
        }

        SettingsGroup(
            title = "读过的句子",
            footer = cleared ?: "你点过翻译的句子保存在本机，用来整理和出题；每本书最多 5000 条。"
        ) {
            SettingsValueRow("已保存", "$sentenceCount 条", compact = false, modifier = Modifier.testTag("learningAI-sentenceCount"))
            SettingsActionRow(
                title = "清空全部",
                onClick = { confirmClear = true },
                enabled = sentenceCount > 0,
                destructive = true,
                modifier = Modifier.testTag("learningAI-clearSentences"),
                showDivider = books.isNotEmpty()
            )
            if (books.isNotEmpty()) {
                SettingsMenuRow(
                    title = "按书清空",
                    options = books,
                    selected = "",
                    onSelect = { id -> clearBook = books.firstOrNull { it.first == id } },
                    modifier = Modifier.testTag("learningAI-clearBook"),
                    showDivider = false,
                    // iOS `Menu("按书清空")`: an accent label, no value or chevron.
                    menuLabel = true
                )
            }
        }
    }

    askConsent?.let { level ->
        com.jerreader.shared.ui.JerreaderAlertDialog(
            onDismissRequest = { askConsent = null; wantsAutoQuiz = false },
            title = { Text(if (wantsAutoQuiz) "译后自动用 AI 出题？" else "发送读过的句子？") },
            text = { Text(if (wantsAutoQuiz) "自动出题会把点译的原句和译文发送给已配置的模型，可能计费。安静模式将切到适中，允许自动整理。可随时关闭。" else "整理会把你在书里点过翻译的句子（不是整章）发给你配置的 AI 模型，找出值得学的词和语法点。书籍文件、API Key 和备份不会发送。可以随时在这里关掉。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        askConsent = null
                        val enable = wantsAutoQuiz
                        wantsAutoQuiz = false
                        setSettings { it.copy(sentencesConsent = true, proactivity = level, autoQuiz = it.autoQuiz || enable) }
                    },
                    modifier = Modifier.testTag("learningAI-consentAgree")
                ) { Text("同意并继续") }
            },
            dismissButton = { TextButton(onClick = { askConsent = null; wantsAutoQuiz = false }) { Text("先不用") } }
        )
    }

    suspend fun eraseHistory(book: String?) {
        cleared = try {
            val removed = graph.database.withTransaction {
                if (book == null) graph.readSentenceMaintenance.clearAll()
                else graph.readSentenceMaintenance.clearBook(book)
            }
            context.getSharedPreferences("jerreader_learning", 0).edit()
                .putBoolean("learning.sentenceBackfill.v1", true).apply()
            "已清空 $removed 条"
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { "清空失败，请重试。" }
        reload()
    }
    if (confirmClear) {
        com.jerreader.shared.ui.JerreaderAlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("清空读过的句子？") },
            text = { Text("清除对应的已译句和已译句复习安排。保留词句本、收藏、答题记录和独立的翻译缓存。要删除缓存，请到「备份与恢复」中清理。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    scope.launch {
                        eraseHistory(null)
                    }
                }) { Text("清空全部", color = androidx.compose.material3.MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("取消") } }
        )
    }

    clearBook?.let { (id, title) ->
        com.jerreader.shared.ui.JerreaderAlertDialog(
            onDismissRequest = { clearBook = null },
            title = { Text("清空《$title》读过的句子？") },
            text = { Text("清除对应的已译句和已译句复习安排。保留词句本、收藏、答题记录和独立的翻译缓存。要删除缓存，请到「备份与恢复」中清理。") },
            confirmButton = {
                TextButton(onClick = {
                    clearBook = null
                    scope.launch {
                        eraseHistory(id)
                    }
                }) { Text("清空这本书", color = androidx.compose.material3.MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { clearBook = null }) { Text("取消") } }
        )
    }
}

/** 存储 in 备份与恢复: the translation cache's limit, how many entries it holds, and 清理 (2.10.0 R3). */
@Composable
internal fun TranslationCacheStorageGroup(graph: AppGraph) {
    val scope = rememberCoroutineScope()
    var limit by remember { mutableIntStateOf(graph.translationCacheLimit.maxEntries) }
    var count by remember { mutableIntStateOf(0) }
    var confirm by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { count = runCatching { graph.translationCache.entryCount() }.getOrDefault(0) }
    SettingsGroup(
        title = "翻译缓存",
        footer = note ?: "缓存让同一句不必再翻一次；超过上限时先删最久没用的。清理后需要时会重新翻译。缓存不进备份。"
    ) {
        SettingsMenuRow(
            title = "翻译缓存上限",
            options = com.jerreader.android.translation.TranslationCacheLimitStore.OPTIONS.map { value ->
                value to when (value) {
                    // iOS `LearningSettingsOptions.cacheTitle`: no thousands separator, no （默认）.
                    0 -> "不限"
                    5_000 -> "5000 条"
                    20_000 -> "2 万条"
                    50_000 -> "5 万条"
                    else -> "$value 条"
                }
            },
            selected = limit,
            onSelect = { value ->
                limit = value
                graph.translationCacheLimit.maxEntries = value
                scope.launch {
                    if (value > 0) runCatching { graph.translationCache.trimToLimit(value) }
                    count = runCatching { graph.translationCache.entryCount() }.getOrDefault(0)
                }
            },
            modifier = Modifier.testTag("storage-cacheLimit")
        )
        SettingsValueRow("已缓存", "$count 条", compact = false, modifier = Modifier.testTag("storage-cacheCount"))
        SettingsActionRow(
            title = "清理翻译缓存",
            onClick = { confirm = true },
            enabled = count > 0,
            modifier = Modifier.testTag("storage-cacheClear"),
            showDivider = false,
            destructive = true
        )
    }
    if (confirm) {
        com.jerreader.shared.ui.JerreaderAlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("清理翻译缓存？") },
            text = { Text("包括缓存下来的讲解。书架、词句本和收藏不受影响。") },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    scope.launch {
                        runCatching { graph.translationCache.clear() }.onSuccess { note = "已清理 $it 条" }
                        count = runCatching { graph.translationCache.entryCount() }.getOrDefault(0)
                    }
                }) { Text("清理", color = androidx.compose.material3.MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("取消") } }
        )
    }
}

/**
 * 学习用的模型 as iOS's `Menu`: 跟随翻译所用的, then one section per provider with its models. The row reads like
 * [SettingsMenuRow] with `menuLabel`: the title in the accent colour, the choice grey.
 */
@Composable
private fun LearningModelRow(
    value: String,
    entries: List<AIProviderEntry>,
    providerId: String,
    model: String,
    onSelect: (providerId: String, model: String) -> Unit,
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }
    @Composable
    fun choice(label: String, checked: Boolean, pick: () -> Unit) {
        DropdownMenuItem(
            text = { Text(label, style = MaterialTheme.typography.bodyLarge) },
            onClick = { expanded = false; pick() },
            leadingIcon = {
                Box(Modifier.size(16.dp), contentAlignment = Alignment.Center) {
                    if (checked) JerreaderGlyph(JerreaderIcon.CHECK, MaterialTheme.colorScheme.onSurface, Modifier.size(14.dp))
                }
            },
            modifier = Modifier.semantics { selected = checked }
        )
    }
    Column(modifier.fillMaxWidth()) {
        Box {
            Row(
                Modifier.fillMaxWidth().clickable { expanded = true }.heightIn(min = FormRowMinHeight)
                    .padding(horizontal = 20.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "学习用的模型", Modifier.padding(end = 12.dp),
                    style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    value, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.primary, textAlign = TextAlign.End,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                JerreaderUpDownChevron(MaterialTheme.colorScheme.primary, Modifier.padding(start = 4.2.dp).size(13.dp))
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                choice("跟随翻译所用的", providerId.isEmpty()) { onSelect("", "") }
                entries.forEach { entry ->
                    HorizontalDivider()
                    Text(
                        entry.displayName,
                        Modifier.padding(horizontal = 12.dp, vertical = 8.dp).semantics { heading() },
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    entry.models.forEach { option ->
                        choice(option.id, providerId == entry.id && model == option.id) { onSelect(entry.id, option.id) }
                    }
                }
            }
        }
        JerreaderRowSeparator(start = 20.dp)
    }
}
