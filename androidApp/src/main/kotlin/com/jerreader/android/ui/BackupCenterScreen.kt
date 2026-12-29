package com.jerreader.android.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.jerreader.shared.ui.JerreaderConfirmPopover
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jerreader.android.AppGraph
import com.jerreader.android.backup.BackupFailure
import com.jerreader.android.backup.RestoreResult
import com.jerreader.shared.library.LibraryBackupArchiveInfo
import com.jerreader.shared.library.LibraryBackupPolicy
import com.jerreader.shared.library.LibraryBackupScope
import com.jerreader.shared.ui.FormRowMinHeight
import com.jerreader.shared.ui.JerreaderGlyph
import com.jerreader.shared.ui.JerreaderIcon
import com.jerreader.shared.ui.JerreaderIconTile
import com.jerreader.shared.ui.JerreaderAlertDialog
import com.jerreader.shared.ui.JerreaderMenu
import com.jerreader.shared.ui.JerreaderMenuItem
import com.jerreader.shared.ui.JerreaderMenuLead
import com.jerreader.shared.ui.JerreaderPrimaryButton
import com.jerreader.shared.ui.JerreaderRowSeparator
import com.jerreader.shared.ui.JerreaderTintedButton
import com.jerreader.shared.ui.JerreaderToggle
import com.jerreader.shared.ui.LocalGroupedFormSpacing
import com.jerreader.shared.ui.LocalSettingsHeader
import com.jerreader.shared.ui.PlainFormGroupSpacing
import com.jerreader.shared.ui.PlainFormSpacing
import com.jerreader.shared.ui.SettingsActionRow
import com.jerreader.shared.ui.SettingsGroup
import com.jerreader.shared.ui.SettingsInsetRow
import com.jerreader.shared.ui.SettingsMenuRow
import com.jerreader.shared.ui.SettingsPage
import com.jerreader.shared.ui.SettingsToggleRow
import com.jerreader.shared.ui.SettingsValueRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Android counterpart of the iOS backup centre. The user picks a folder through
 * the Storage Access Framework — Google Drive, OneDrive, an SD card or on-device
 * storage all appear there — and archives are written into it. Without this a
 * reinstall loses the whole library, because the app deliberately opts out of
 * Android's own cloud backup for the sandbox.
 */
@Composable
fun BackupCenterScreen(
    graph: AppGraph,
    onBack: () -> Unit,
    bottomBar: @Composable () -> Unit = {},
    /**
     * Set by the empty-library entry point so a fresh installation lands on the
     * folder picker instead of having to find the restore section.
     */
    startsWithArchivePicker: Boolean = false,
    /** Inside the shelf's 备份中心 panel: the panel has the title, so the page brings none. */
    embedded: Boolean = false
) {
    val folder by graph.backupDirectory.folder.collectAsStateWithLifecycle()
    val policy by graph.backupPolicy.policy.collectAsStateWithLifecycle()
    val automaticError by graph.backupPolicy.lastAutomaticError.collectAsStateWithLifecycle()
    var manualScopes by remember { mutableStateOf(LibraryBackupScope.entries.toSet()) }
    var backups by remember { mutableStateOf(emptyList<LibraryBackupArchiveInfo>()) }
    // What just finished or failed, shown as iOS shows it: an alert with 好.
    var alert by remember { mutableStateOf<BackupAlert?>(null) }
    // iOS `backupLocationError`: an orange row under 当前文件夹 when the folder cannot be read.
    var locationError by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    var busy by remember { mutableStateOf(false) }
    // Which of the two 手动备份 rows is working, for its spinner.
    var exportingManual by remember { mutableStateOf(false) }
    var creatingManual by remember { mutableStateOf(false) }
    var pendingDeletion by remember { mutableStateOf<LibraryBackupArchiveInfo?>(null) }
    var pendingRestore by remember { mutableStateOf<LibraryBackupArchiveInfo?>(null) }
    var restoringFolder by remember { mutableStateOf<Uri?>(null) }
    var selectForRestore by remember { mutableStateOf(false) }
    var selectForBackup by remember { mutableStateOf(false) }
    var showsAdvanced by remember { mutableStateOf(false) }
    var suggestedFolder by remember { mutableStateOf<Pair<Uri, String>?>(null) }
    val scope = rememberCoroutineScope()

    // A backup or a restore belongs to the app, not to this page. Run in the
    // page's own scope it was cancelled the moment the reader pressed back or
    // changed tab, without a word: nothing restored and nothing said. Now the
    // work finishes either way and only its report is tied to the page.
    suspend fun <T> outlivingThisPage(work: suspend () -> T): T =
        graph.applicationScope.async { work() }.await()

    suspend fun reload() {
        runCatching { graph.backupService.listBackups() }
            .onSuccess { backups = it; locationError = null }
            .onFailure { backups = emptyList(); locationError = it.message ?: "无法读取备份文件夹。" }
    }

    LaunchedEffect(folder?.treeUri) { reload() }

    fun restoreResult(text: String, failed: Boolean) {
        alert = BackupAlert(if (failed) "恢复没有完成" else "恢复完成", text)
    }

    fun createBackup() {
        if (busy || manualScopes.isEmpty()) return
        scope.launch {
            busy = true; creatingManual = true; alert = null
            val scopes = manualScopes
            runCatching { outlivingThisPage { graph.backupService.backup(scopes) } }
                .onSuccess { result ->
                    alert = BackupAlert("手动备份完成", buildString {
                        append("已保存 ${result.archiveName}，文件大小 ${formatBytes(result.sizeBytes)}。")
                        if (result.removedCount > 0) append(" 同时按保留规则清理了 ${result.removedCount} 份旧备份。")
                        if (result.protectedCount > 0) append(" 部分内容没有其他可核实的备份，已保留相关旧备份。")
                    })
                }.onFailure { alert = BackupAlert("手动备份没有完成", backupErrorMessage(it)) }
            reload(); busy = false; creatingManual = false
        }
    }

    val folderPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        val backupAfterSelection = selectForBackup
        selectForBackup = false
        if (uri == null) { selectForRestore = false; return@rememberLauncherForActivityResult }
        scope.launch {
            alert = null
            if (selectForRestore) {
                selectForRestore = false
                busy = true
                runCatching { graph.backupService.listBackupsInFolder(uri).maxByOrNull { it.createdAtEpochMillis } }
                    .onSuccess { newest ->
                        if (newest == null) alert = BackupAlert("没有找到备份", "请选择实际保存 Jerreader 备份的文件夹。")
                        else { restoringFolder = uri; pendingRestore = newest }
                    }.onFailure { alert = BackupAlert("无法读取备份文件夹", backupErrorMessage(it)) }
                busy = false
                return@launch
            }
            busy = true
            val selected = runCatching { withContext(Dispatchers.IO) { graph.backupDirectory.select(uri) } }
            busy = false
            selected
                .onSuccess {
                    suggestedFolder = null
                    if (backupAfterSelection) createBackup()
                    else alert = BackupAlert("备份位置已更改", "以后自动备份和保存到当前文件夹都会写入 ${it.displayName}。")
                }
                .onFailure { alert = BackupAlert("无法使用这个文件夹", "请重新授权或选择其他位置。") }
            reload()
        }
    }

    // Restoring from a file outside the current folder — a backup copied from
    // another device, say — goes through a fresh picker each time, the way the
    // iOS restore flow opens a new document session.
    val archivePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            alert = null
            restoreArchive(
                onBusy = { busy = it },
                onResult = ::restoreResult,
                onRestored = { result ->
                    suggestedFolder = result.suggestedFolderUri?.let { folderUri ->
                        folderUri to (result.suggestedFolderName ?: "以前的备份文件夹")
                    }
                }
            ) { outlivingThisPage { graph.backupService.restore(uri) } }
            reload()
        }
    }

    // 导出到其他位置 (iOS exportManualBackup): the system "create document" picker names the copy and
    // the manual scopes decide what goes in; nothing is pruned and the backup folder is left alone.
    val exportPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val scopes = manualScopes
        scope.launch {
            busy = true; exportingManual = true; alert = null
            runCatching {
                outlivingThisPage {
                    context.contentResolver.openOutputStream(uri)?.use { output ->
                        graph.backupService.writeArchiveTo(output, scopes)
                    } ?: throw BackupFailure("导出文件没有生成成功，请重试。")
                }
            }.onFailure { alert = BackupAlert("导出没有完成", backupErrorMessage(it)) }
            busy = false; exportingManual = false
        }
    }

    // 导出副本 on a backup row (iOS shareBackup): that one file, copied to a place the user picks.
    var exporting by remember { mutableStateOf<LibraryBackupArchiveInfo?>(null) }
    val copyPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri: Uri? ->
        val target = exporting
        exporting = null
        if (uri == null || target == null) return@rememberLauncherForActivityResult
        scope.launch {
            busy = true; alert = null
            runCatching {
                outlivingThisPage {
                    context.contentResolver.openOutputStream(uri)?.use { output ->
                        graph.backupService.copyBackupTo(target.name, output)
                    } ?: throw BackupFailure("导出文件没有生成成功，请重试。")
                }
            }.onFailure { alert = BackupAlert("无法导出备份", backupErrorMessage(it)) }
            busy = false
        }
    }

    // iOS names a picker that failed to open (a cancelled one says nothing).
    fun pickFolder(start: Uri?) {
        runCatching { folderPicker.launch(start) }
            .onFailure {
                selectForRestore = false; selectForBackup = false
                alert = BackupAlert("没有选择文件夹", it.message ?: "请稍后重试。")
            }
    }

    fun pickArchive() {
        runCatching { archivePicker.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) }
            .onFailure { alert = BackupAlert("没有选择备份", it.message ?: "请稍后重试。") }
    }

    LaunchedEffect(startsWithArchivePicker) {
        if (!startsWithArchivePicker) return@LaunchedEffect
        selectForRestore = true
        pickFolder(folder?.treeUri)
    }

    @Composable
    fun RestoreConfirmation(info: LibraryBackupArchiveInfo) {
        // Capture before the popover dismisses and clears the picker state.
        val sourceFolder = restoringFolder
        val source = if (sourceFolder != null) {
            "将恢复所选文件夹中最新的一份备份，并尝试继续使用此文件夹。"
        } else {
            "将恢复所选备份文件。"
        }
        JerreaderConfirmPopover(
            title = "从这份备份恢复？",
            message = source + "恢复会校验文件并补齐缺少的数据；较新的本机阅读进度不会被较旧备份覆盖。备份不包含 API Key。",
            action = "开始恢复",
            onDismissRequest = { pendingRestore = null; restoringFolder = null },
            onConfirm = {
                val target = info
                scope.launch {
                    alert = null
                    restoreArchive(
                        onBusy = { busy = it },
                        onResult = ::restoreResult,
                        onRestored = { result ->
                            suggestedFolder = result.suggestedFolderUri?.let { uri ->
                                uri to (result.suggestedFolderName ?: "刚恢复的备份文件夹")
                            }
                        }
                    ) {
                        outlivingThisPage {
                            if (sourceFolder != null) graph.backupService.restoreFromFolder(sourceFolder, target.name)
                            else graph.backupService.restore(target.name)
                        }
                    }
                    reload()
                }
            }
        )
    }

    BackupPage(embedded, onBack, bottomBar) {
        SettingsGroup("备份位置", footer = "选择你自己的文件夹，备份直接保存在那里。重装或重签后点「从备份文件夹恢复」，选择同一文件夹即可恢复并继续使用。") {
            SettingsValueRow("当前文件夹", folder?.displayName ?: "尚未选择外部文件夹", compact = false)
            locationError?.let {
                BackupLabelRow(it, icon = JerreaderIcon.WARNING, iconSize = 16.dp, tint = aiWarning(), textColor = aiWarning())
            }
            suggestedFolder?.let { (uri, name) ->
                // iOS sets the note and its action in one row, so no rule between them.
                BackupLabelRow(
                    "刚恢复的备份来自「$name」",
                    icon = JerreaderIcon.RESTORE,
                    iconSize = 16.dp,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    textColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    showDivider = false
                )
                SettingsActionRow("继续备份到这个文件夹", { selectForRestore = false; pickFolder(uri) }, enabled = !busy, icon = JerreaderIcon.FOLDER)
            }
            SettingsActionRow("选择备份文件夹", { selectForRestore = false; pickFolder(folder?.treeUri) }, enabled = !busy, showDivider = folder != null, icon = JerreaderIcon.FOLDER)
            if (folder != null) SettingsActionRow("停止使用此文件夹", {
                graph.backupDirectory.clear(); backups = emptyList()
            }, enabled = !busy, showDivider = false, icon = JerreaderIcon.FOLDER)
        }
        SettingsGroup("自动备份", footer = "在 App 运行时检查是否到期并补做；系统不保证 App 未运行时准点执行。") {
            SettingsToggleRow("自动备份", policy.automaticEnabled,
                { enabled ->
                    graph.backupPolicy.update { it.copy(automaticEnabled = enabled) }
                    // As iOS: turned on, a backup that is due runs now.
                    if (enabled) scope.launch {
                        runCatching { outlivingThisPage { graph.backupService.backupIfDue() } }
                        reload()
                    }
                }, showDivider = policy.automaticEnabled)
            if (policy.automaticEnabled) {
                SettingsValueRow("上次完成",
                    policy.lastAutomaticBackupAtEpochMillis?.let(::formatTimestamp) ?: "尚未备份", compact = false)
                // iOS `policy.nextDate()`: the last run plus the interval, or now when there has been none.
                val nextDue = policy.lastAutomaticBackupAtEpochMillis
                    ?.let { it + maxOf(policy.intervalDays, 1) * 86_400_000L }
                    ?: System.currentTimeMillis()
                SettingsValueRow("下次到期", formatTimestamp(nextDue), compact = false)
                automaticError?.let {
                    BackupLabelRow(it, icon = JerreaderIcon.WARNING, iconSize = 16.dp, tint = aiWarning(), textColor = aiWarning(), showDivider = false)
                }
            }
        }
        // 2.0: the page's one primary action, a full-width capsule on the canvas
        // with iOS's 4-point row insets under an untitled section's 3-point top.
        JerreaderPrimaryButton(
            "立即备份",
            onClick = {
                if (folder == null) {
                    selectForRestore = false; selectForBackup = true; pickFolder(null)
                } else createBackup()
            },
            modifier = Modifier.padding(top = 7.dp, bottom = 4.dp),
            enabled = !busy && manualScopes.isNotEmpty()
        )
        SettingsGroup("") {
            SettingsActionRow("更多备份选项", { showsAdvanced = !showsAdvanced }, showDivider = showsAdvanced, disclosureExpanded = showsAdvanced)
            if (showsAdvanced) BackupLabelRow(
                "按需调整备份范围、保留策略或导出单独副本。",
                textColor = MaterialTheme.colorScheme.onSurfaceVariant,
                showDivider = false
            )
        }
        if (showsAdvanced) {
        SettingsGroup("自动策略") {
            SettingsMenuRow("备份间隔", LibraryBackupPolicy.INTERVAL_CHOICES.map { it to if (it == 1) "每天" else "每 $it 天" },
                policy.intervalDays, { days -> graph.backupPolicy.update { it.copy(intervalDays = days) } }, enabled = policy.automaticEnabled)
            SettingsMenuRow("保存时间", LibraryBackupPolicy.RETENTION_CHOICES.map { it to if (it == 0) "不按时间删除" else "保留 $it 天" },
                policy.retentionDays, { days -> graph.backupPolicy.update { it.copy(retentionDays = days) } }, enabled = policy.automaticEnabled)
            SettingsMenuRow("最多保留", LibraryBackupPolicy.COUNT_CHOICES.map { it to "$it 份" },
                policy.maximumBackupCount, { count -> graph.backupPolicy.update { it.copy(maximumBackupCount = count) } }, enabled = policy.automaticEnabled)
            SettingsMenuRow("总容量上限", LibraryBackupPolicy.SIZE_CHOICES.map { it to if (it == 0L) "不限容量" else capacityTitle(it) },
                policy.maximumTotalBytes, { bytes -> graph.backupPolicy.update { it.copy(maximumTotalBytes = bytes) } },
                enabled = policy.automaticEnabled, showDivider = false)
        }
        SettingsGroup("自动备份范围", footer = "包含书籍文件会让备份明显变大，但它也是重装后无需重新找书的完整方案。") {
            LibraryBackupScope.entries.forEach { option ->
                BackupScopeRow(option, option in policy.automaticScopes, enabled = policy.automaticEnabled) { checked ->
                    graph.backupPolicy.update { current ->
                        val next = if (checked) current.automaticScopes + option else current.automaticScopes - option
                        if (next.isEmpty()) current else current.copy(automaticScopes = next)
                    }
                }
            }
        }
        SettingsGroup(
            "手动备份",
            footer = "“保存到当前文件夹”会直接生成一份可在下方恢复的备份；“导出到其他位置”适合临时另存一份。"
        ) {
            LibraryBackupScope.entries.forEach { option ->
                BackupScopeRow(option, option in manualScopes, enabled = !busy) { checked ->
                    manualScopes = if (checked) manualScopes + option else manualScopes - option
                }
            }
            // With no folder yet this asks for one first, as 立即备份 does.
            SettingsActionRow("保存到当前文件夹", {
                if (folder == null) { selectForRestore = false; selectForBackup = true; pickFolder(null) } else createBackup()
            }, enabled = manualScopes.isNotEmpty() && !busy, icon = JerreaderIcon.DOWNLOAD, working = creatingManual)
            SettingsActionRow("导出到其他位置",
                {
                    runCatching { exportPicker.launch(com.jerreader.android.backup.LibraryBackupService.archiveName("Jerreader备份", System.currentTimeMillis())) }
                        .onFailure { alert = BackupAlert("导出没有完成", backupErrorMessage(it)) }
                },
                enabled = manualScopes.isNotEmpty() && !busy, showDivider = false, icon = JerreaderIcon.SHARE, working = exportingManual)
        }
        }
        SettingsGroup("恢复") {
            SettingsActionRow("从备份文件夹恢复", { selectForRestore = true; pickFolder(folder?.treeUri) }, enabled = !busy, showDivider = showsAdvanced,
                popover = {
                    if (restoringFolder != null) pendingRestore?.let { RestoreConfirmation(it) }
                }
            )
            if (showsAdvanced) SettingsActionRow("选择单个备份文件", ::pickArchive,
                enabled = !busy, showDivider = false)
        }
        SettingsGroup(
            "当前文件夹中的备份",
            footer = "从最旧的备份开始清理。若书籍、阅读或学习记录没有其他可恢复的备份，会保留旧备份，可能超过保留限制。",
            headerDetail = if (backups.isEmpty()) null
                else "${backups.size} 份 · ${formatBytes(backups.sumOf { it.sizeBytes })}"
        ) {
            if (backups.isEmpty()) BackupLabelRow(
                if (folder == null) "先选择一个备份文件夹。" else "当前文件夹还没有备份。",
                textColor = MaterialTheme.colorScheme.onSurfaceVariant,
                showDivider = false
            )
            backups.forEachIndexed { index, info ->
                BackupArchiveRow(
                    info,
                    enabled = !busy,
                    onRestore = { restoringFolder = null; pendingRestore = info },
                    onExport = { exporting = info; copyPicker.launch(info.name) },
                    onDelete = { pendingDeletion = info },
                    restorePopover = {
                        if (restoringFolder == null && pendingRestore == info) RestoreConfirmation(info)
                    },
                    deletePopover = {
                        if (pendingDeletion == info) JerreaderConfirmPopover(
                            title = "删除这份备份？",
                            message = "只删除这一个备份文件，不会删除书架或阅读数据。",
                            action = "删除",
                            destructive = true,
                            onDismissRequest = { pendingDeletion = null },
                            onConfirm = {
                                val target = info
                                scope.launch {
                                    busy = true
                                    runCatching { graph.backupService.deleteBackup(target.name) }
                                        .onFailure { alert = BackupAlert("删除没有完成", backupErrorMessage(it)) }
                                    backups = runCatching { graph.backupService.listBackups() }
                                        .getOrDefault(emptyList())
                                    busy = false
                                }
                            }
                        )
                    },
                    showDivider = index != backups.lastIndex
                )
            }
        }
        TranslationCacheStorageGroup(graph)
        // iOS's two `Label`s: what never enters a backup, and what a reinstall loses.
        SettingsGroup("重要说明") {
            BackupLabelRow("API Key 和代理访问凭据不进入任何备份；重装后需要重新填写。", icon = JerreaderIcon.LOCK)
            BackupLabelRow("外部文件夹中的备份不会随 App 卸载删除；文件夹授权只保存在当前安装中，重装后需要再次选择该文件夹。", icon = JerreaderIcon.WARNING, showDivider = false)
        }
    }


    alert?.let { current ->
        JerreaderAlertDialog(
            onDismissRequest = { alert = null },
            title = { Text(current.title) },
            text = { Text(current.body) },
            confirmButton = { TextButton(onClick = { alert = null }) { Text("好") } }
        )
    }
}

private data class BackupAlert(val title: String, val body: String)

/** The settings page, or the same groups scrolling on their own inside a panel. */
@Composable
private fun BackupPage(embedded: Boolean, onBack: () -> Unit, bottomBar: @Composable () -> Unit, content: @Composable () -> Unit) {
    if (!embedded) SettingsPage(title = "备份中心", onBack = onBack, bottomBar = bottomBar, content = content)
    else Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(start = 20.dp, top = 16.dp, end = 20.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(PlainFormGroupSpacing)
    ) {
        CompositionLocalProvider(LocalSettingsHeader provides true, LocalGroupedFormSpacing provides PlainFormSpacing) { content() }
    }
}

private suspend fun restoreArchive(
    onBusy: (Boolean) -> Unit,
    onResult: (String, Boolean) -> Unit,
    onRestored: (RestoreResult) -> Unit = {},
    perform: suspend () -> RestoreResult
) {
    onBusy(true)
    runCatching { perform() }
        .onSuccess { result ->
            onRestored(result)
            onResult(
                if (result.isEmpty && result.skippedExisting > 0) {
                    "已合并备份，未新增书籍或学习条目。" + result.comicStates.summary.orEmpty() + result.attachmentWarning
                } else {
                    buildString {
                        val restored = listOfNotNull(
                            result.books.takeIf { it > 0 }?.let { "$it 本书" },
                            result.bookmarks.takeIf { it > 0 }?.let { "$it 个书签" },
                            result.annotations.takeIf { it > 0 }?.let { "$it 条批注" },
                            result.grammarNotes.takeIf { it > 0 }?.let { "$it 条语法收藏" },
                            result.words.takeIf { it > 0 }?.let { "$it 条生词/历史" },
                            result.translationFavorites.takeIf { it > 0 }
                                ?.let { "$it 条翻译收藏" },
                            result.encounters.takeIf { it > 0 }?.let { "$it 条查词出处" },
                            result.learningRows.takeIf { it > 0 }?.let { "$it 条学习记录" }
                        ).joinToString("、")
                        append(if (restored.isEmpty()) "已合并备份，未新增书籍或学习条目。" else "已恢复 $restored。")
                        if (result.skippedExisting > 0) {
                            append("已存在的 ${result.skippedExisting} 条记录保持不变。")
                        }
                        if (result.restoredSettings) {
                            append(" 阅读与翻译偏好也已恢复；API Key 未包含在备份中。")
                        }
                        if (result.inheritedProfile != null) {
                            append(" 备份计划（频率、保留、范围）已按这份备份继续。")
                        }
                        result.comicStates.summary?.let { append(it) }
                        append(result.attachmentWarning)
                        result.adoptedFolderName?.let {
                            append(" 备份文件夹已继续使用「$it」。")
                        }
                        result.suggestedFolderName?.let {
                            append(" 这份备份原本存放在「$it」，可在上方“备份位置”里一键继续用它。")
                        }
                    }
                },
                false
            )
        }
        .onFailure { onResult(backupErrorMessage(it), true) }
    onBusy(false)
}

/** iOS `capacityTitle`: the choices are multiples of 1024 and read as whole numbers. */
private fun capacityTitle(bytes: Long): String {
    val megabytes = bytes / 1_048_576
    return if (megabytes < 1_024) "$megabytes MB" else "${megabytes / 1_024} GB"
}

/** iOS `ByteCountFormatter` `.file`: units of 1000, whole KB, MB to one place, GB to two, no trailing zeros. */
private fun formatBytes(bytes: Long): String {
    val value = bytes.coerceAtLeast(0L)
    if (value < 1_000L) return "$value 字节"
    val kilo = (value + 500L) / 1_000L
    if (kilo < 1_000L) return "$kilo KB"
    fun trimmed(number: Double, places: Int) =
        String.format(java.util.Locale.US, "%.${places}f", number).trimEnd('0').trimEnd('.')
    return if (value < 999_950_000L) "${trimmed(value / 1_000_000.0, 1)} MB"
    else "${trimmed(value / 1_000_000_000.0, 2)} GB"
}

/** iOS `backupErrorMessage`: our own words when there are some, otherwise one plain line. */
private fun backupErrorMessage(error: Throwable): String =
    error.message?.takeIf { text -> text.any { it in '\u4e00'..'\u9fff' } }
        ?: "请稍后重试，并确认本机有足够的可用空间。"

private fun formatTimestamp(epochMillis: Long): String {
    // iOS `.abbreviated` date and `.shortened` time.
    val format = java.text.SimpleDateFormat("yyyy年M月d日 HH:mm", java.util.Locale.getDefault())
    return format.format(java.util.Date(epochMillis))
}


@Composable
private fun BackupScopeRow(option: LibraryBackupScope, selected: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    SettingsInsetRow(showDivider = option != LibraryBackupScope.entries.last()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f).alpha(if (enabled) 1f else 0.42f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(option.title, style = MaterialTheme.typography.bodyLarge)
                Text(option.detail, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            JerreaderToggle(selected, onChange, enabled = enabled, label = option.title)
        }
    }
}

/**
 * A `Label` row in `.footnote`, 13 on an 18-point line: the glyph centred in
 * a 28-point box 20 points in and the text, with the rule under it, from 64,
 * as iOS lays a Label out in a Form. Without an icon it is a plain footnote.
 */
@Composable
private fun BackupLabelRow(
    text: String,
    modifier: Modifier = Modifier,
    icon: JerreaderIcon? = null,
    iconSize: Dp = 18.dp,
    tint: Color = MaterialTheme.colorScheme.primary,
    textColor: Color = MaterialTheme.colorScheme.onSurface,
    showDivider: Boolean = true
) {
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = FormRowMinHeight).padding(horizontal = 20.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            if (icon != null) Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
                JerreaderGlyph(icon, tint, Modifier.size(iconSize))
            }
            Text(
                text,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall.copy(
                    lineHeight = 18.sp,
                    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None)
                ),
                color = textColor
            )
        }
        if (showDivider) JerreaderRowSeparator(start = if (icon != null) 64.dp else 20.dp)
    }
}

/**
 * 2.0 `ManagedBackupRow`: a 36-point drive tile in the backup tint, the date,
 * the file name and its size, then 恢复 as a 30-point tinted capsule and the
 * row's ellipsis menu: 导出副本 (that one file, to a place the user picks) and
 * 删除, which still asks before deleting.
 */
@Composable
private fun BackupArchiveRow(
    info: LibraryBackupArchiveInfo,
    enabled: Boolean,
    onRestore: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
    restorePopover: @Composable () -> Unit,
    deletePopover: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    showDivider: Boolean = true
) {
    var menuOpen by remember { mutableStateOf(false) }
    val accent = MaterialTheme.colorScheme.primary
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    Column(modifier.fillMaxWidth()) {
        Row(
            // The menu's glyph sits 7 points inside its 36-point target, so the
            // row ends 13 points in to put the glyph's edge 20 in, as on iOS.
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 13.dp, top = 13.dp, bottom = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            JerreaderIconTile(JerreaderIcon.EXTERNAL_DRIVE_FILLED, tint = SettingsTint.backup, size = 36.dp)
            // iOS keeps at least 24 points before 恢复: an empty spacer with
            // the row's 12-point spacing on either side.
            Column(Modifier.weight(1f).padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    formatTimestamp(info.createdAtEpochMillis),
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                    maxLines = 2
                )
                Text(
                    info.name,
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                    color = secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(formatBytes(info.sizeBytes), style = MaterialTheme.typography.labelMedium, color = secondary)
                if (info.scopes.isNotEmpty()) Text(
                    info.scopes.sortedBy { it.name }.joinToString("、") { it.title },
                    style = MaterialTheme.typography.labelSmall,
                    color = secondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            // 12 points from the capsule to the glyph: 5 here and the 7 inside the target.
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Box {
                    JerreaderTintedButton("恢复", onClick = onRestore, enabled = enabled, height = 30.dp)
                    restorePopover()
                }
                Box {
                    Box(
                        Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .clickable(enabled = enabled, role = Role.Button) { menuOpen = true }
                            .semantics { contentDescription = "更多" },
                        contentAlignment = Alignment.Center
                    ) {
                        JerreaderGlyph(JerreaderIcon.MORE_CIRCLE, accent.copy(alpha = if (enabled) 1f else 0.45f), Modifier.size(22.dp))
                    }
                    deletePopover()
                    JerreaderMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        JerreaderMenuItem(
                            "导出副本",
                            onClick = { menuOpen = false; onExport() },
                            modifier = Modifier.testTag("backupRowExport"),
                            lead = JerreaderMenuLead.ICON,
                            icon = JerreaderIcon.SHARE
                        )
                        JerreaderMenuItem(
                            "删除",
                            onClick = { menuOpen = false; onDelete() },
                            lead = JerreaderMenuLead.ICON,
                            icon = JerreaderIcon.TRASH,
                            destructive = true
                        )
                    }
                }
            }
        }
        // iOS starts the rule under the text, after the tile.
        if (showDivider) JerreaderRowSeparator(start = 68.dp)
    }
}
