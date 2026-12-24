package com.jerreader.android.library

import android.content.ContentResolver
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.jerreader.shared.library.LibraryImportChoice
import com.jerreader.shared.library.LibraryImportRequest
import com.jerreader.shared.library.LibraryNaturalOrder
import com.jerreader.shared.library.LibraryShelfPolicy
import com.jerreader.shared.ui.FormCardRadius
import com.jerreader.shared.ui.FormRowMinHeight
import com.jerreader.shared.ui.JerreaderGlyph
import com.jerreader.shared.ui.JerreaderIcon
import com.jerreader.shared.ui.JerreaderRowSeparator
import com.jerreader.shared.ui.JerreaderSheetDialog
import com.jerreader.shared.ui.LocalJerreaderColors
import com.jerreader.shared.ui.SettingsActionRow
import com.jerreader.shared.ui.SettingsGroup
import com.jerreader.shared.ui.SettingsInsetRow
import com.jerreader.shared.ui.SettingsMenuRow
import com.jerreader.shared.ui.SettingsToggleRow
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 从文件夹里找 (2.10.0 §2.5): the folder's files of the format chosen in the
 * import sheet, listed by the app itself, so the system picker's greying out
 * (which cannot tell a book from any other binary file) is not needed.
 */
class ImportFolderViewModel(private val resolver: ContentResolver) : ViewModel() {
    sealed interface Stage {
        data object Idle : Stage
        data object Scanning : Stage
        data class Listed(val files: List<FolderFile>, val reachedLimit: Boolean, val folders: List<FolderEntry>) : Stage
    }

    var stage by mutableStateOf<Stage>(Stage.Idle)
        private set

    /** The section and format "+" was pressed for. */
    var request by mutableStateOf<LibraryImportRequest?>(null)
        private set
    var treeUri by mutableStateOf<Uri?>(null)
        private set
    var folderName by mutableStateOf<String?>(null)
        private set

    /** Why the file just tapped cannot be imported; the list stays for another pick. */
    var problem by mutableStateOf<String?>(null)
    var checking by mutableStateOf(false)
        private set

    fun beginCheck(file: FolderFile): Uri? {
        val listed = stage as? Stage.Listed ?: return null
        if (checking || file !in listed.files) return null
        val uri = fileUri(file) ?: return null
        checking = true
        problem = null
        return uri
    }

    fun finishCheck(token: Long) {
        if (generation == token) checking = false
    }

    private var job: Job? = null
    var generation = 0L
        private set
    var recursive by mutableStateOf(false)
        private set
    var trail by mutableStateOf<List<FolderEntry>>(emptyList())
        private set
    fun enter(child: FolderEntry?) {
        val tree = treeUri ?: return
        val chosen = request ?: return
        if (child != null && trail.any { it.documentId == child.documentId }) return
        trail = if (child == null) trail.dropLast(1) else trail + child
        open(tree, chosen)
    }

    /** 格式 chosen on the page; without a folder only the choice is kept. */
    fun choose(format: LibraryImportChoice) {
        val next = request?.copy(choice = format) ?: return
        request = next
        treeUri?.let { open(it, next) }
    }

    /** 包含子文件夹. */
    fun includeSubfolders(on: Boolean) {
        recursive = on
        val chosen = request ?: return
        treeUri?.let { open(it, chosen) }
    }

    /** 忘记授权: the page stays, with no folder. */
    fun forget() {
        generation++
        checking = false
        job?.cancel()
        treeUri = null
        folderName = null
        trail = emptyList()
        problem = null
        stage = Stage.Listed(emptyList(), false, emptyList())
    }

    /** The page with no folder yet, as iOS's browser opens; [why] says what happened to the old one. */
    fun showWithoutFolder(forRequest: LibraryImportRequest, why: String?) {
        forget()
        request = forRequest
        problem = why
    }

    /** Lists [tree] for [forRequest]. */
    fun open(tree: Uri, forRequest: LibraryImportRequest) {
        generation++
        checking = false
        job?.cancel()
        if (tree != treeUri) trail = emptyList()
        val cursor = trail
        val deep = recursive
        request = forRequest
        treeUri = tree
        problem = null
        folderName = null
        stage = Stage.Scanning
        job = viewModelScope.launch {
            val name = withContext(Dispatchers.IO) { ImportFolderScanner.folderName(resolver, tree) }
            folderName = (listOfNotNull(name) + cursor.map { it.name }).joinToString(" / ")
                .takeIf { it.isNotBlank() }
            val result = withContext(Dispatchers.IO) {
                val walk = this
                runCatching {
                    ImportFolderScanner.scan(resolver, tree, ImportFolderScanner.extensionsFor(forRequest), deep, cursor.lastOrNull()?.documentId) {
                        // Leaves the walk when the page was closed.
                        walk.ensureActive()
                    }
                }.getOrElse { error ->
                    if (error is kotlinx.coroutines.CancellationException) throw error
                    null
                }
            }
            if (result == null) problem = "没有读取权限或目录暂不可用，请重新选择文件夹。"
            stage = Stage.Listed(result?.files.orEmpty(), result?.reachedLimit ?: false, result?.directories.orEmpty())
        }
    }

    fun fileUri(file: FolderFile): Uri? = treeUri?.let { ImportFolderScanner.fileUri(it, file) }

    fun close() {
        generation++
        checking = false
        job?.cancel()
        request = null
        treeUri = null
        trail = emptyList()
        stage = Stage.Idle
        problem = null
        recursive = false
    }

    override fun onCleared() {
        job?.cancel()
        super.onCleared()
    }

    companion object {
        fun factory(resolver: ContentResolver): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = ImportFolderViewModel(resolver) as T
        }
    }
}

/** 只看指定格式's folder page, a sheet over the import page. Nothing shows while idle. */
@Composable
fun ImportFolderScreen(
    model: ImportFolderViewModel,
    onChangeFolder: () -> Unit,
    onForget: () -> Unit = {},
    onPick: (FolderFile) -> Unit
) {
    val stage = model.stage
    if (stage == ImportFolderViewModel.Stage.Idle) return
    val request = model.request ?: return
    val colors = LocalJerreaderColors.current
    val listed = stage as? ImportFolderViewModel.Stage.Listed
    val folders = listed?.folders.orEmpty()
    // By path, as iOS lists them.
    val files = remember(listed) {
        listed?.files.orEmpty().sortedWith(compareBy(LibraryNaturalOrder) { it.relativePath })
    }
    JerreaderSheetDialog(
        title = "只看指定格式",
        onDismiss = model::close,
        allowMedium = false,
        actionLabel = null,
        leadingLabel = "取消"
    ) {
        // Back goes up a folder before it closes the page.
        BackHandler(enabled = model.trail.isNotEmpty()) { model.enter(null) }
        Box(Modifier.weight(1f).fillMaxWidth().testTag("import-folder")) {
            LazyColumn(
                Modifier.fillMaxSize().testTag("import-folder-list"),
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 28.dp)
            ) {
                item {
                    val hasFolder = model.treeUri != null
                    SettingsGroup("") {
                        SettingsMenuRow(
                            "格式",
                            LibraryShelfPolicy.importChoices(request.shelf)
                                .filter { it != LibraryImportChoice.SCREENSHOTS }
                                .map { it to it.title },
                            request.choice,
                            model::choose
                        )
                        SettingsToggleRow("包含子文件夹", model.recursive, model::includeSubfolders)
                        if (hasFolder) SettingsInsetRow {
                            // Start at the current folder and let the reader pan back to the root.
                            androidx.compose.runtime.key(model.folderName) {
                                Text(
                                    model.folderName ?: "已选的文件夹",
                                    modifier = Modifier.padding(vertical = 4.dp)
                                        .horizontalScroll(rememberScrollState(), reverseScrolling = true)
                                        .testTag("import-folder-path"),
                                    style = MaterialTheme.typography.bodyLarge,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                        if (model.trail.isNotEmpty()) SettingsActionRow("上一级", { model.enter(null) })
                        SettingsActionRow(
                            if (hasFolder) "换文件夹" else "选择文件夹",
                            onChangeFolder,
                            Modifier.testTag("import-folder-change"),
                            showDivider = hasFolder
                        )
                        if (hasFolder) SettingsActionRow("忘记授权", onForget, destructive = true, showDivider = false)
                    }
                }
                if (stage == ImportFolderViewModel.Stage.Scanning || model.checking) item {
                    Box(Modifier.fillMaxWidth().padding(top = 20.dp), contentAlignment = Alignment.Center) {
                        val doing = if (model.checking) "正在核对文件" else "正在查找文件"
                        CircularProgressIndicator(
                            Modifier.size(20.dp).semantics { contentDescription = doing },
                            color = colors.accent,
                            strokeWidth = 2.dp
                        )
                    }
                }
                model.problem?.let { message ->
                    item {
                        SettingsGroup("", modifier = Modifier.padding(top = 20.dp)) {
                            SettingsInsetRow(showDivider = model.treeUri != null) {
                                Text(
                                    message,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.padding(vertical = 8.dp).testTag("import-folder-problem")
                                )
                            }
                            model.treeUri?.let { tree ->
                                SettingsActionRow("重试", { model.open(tree, request) }, showDivider = false)
                            }
                        }
                    }
                }
                // iOS: both are ordinary rows of the list, body text on a card.
                if (listed?.reachedLimit == true) item {
                    SettingsGroup("", modifier = Modifier.padding(top = 20.dp)) {
                        SettingsInsetRow(showDivider = false) {
                            Text(
                                "已达到扫描上限。可从以下结果选择，或打开子文件夹继续查找。",
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.padding(vertical = 8.dp)
                            )
                        }
                    }
                }
                if (listed != null && model.treeUri != null && model.problem == null && files.isEmpty() && folders.isEmpty()) item {
                    SettingsGroup("", modifier = Modifier.padding(top = 20.dp)) {
                        SettingsInsetRow(showDivider = false) {
                            Text(
                                "这里没有所选格式的文件",
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.padding(vertical = 8.dp).testTag("import-folder-empty")
                            )
                        }
                    }
                }
                val count = folders.size + files.size
                if (count > 0) item { Spacer(Modifier.height(20.dp)) }
                items(folders, key = { "folder:" + it.documentId }) { child ->
                    val index = folders.indexOf(child)
                    FolderListRow(JerreaderIcon.FOLDER, child.name, index, count, !model.checking, "import-folder-child") {
                        model.enter(child)
                    }
                }
                itemsIndexed(files, key = { _, file -> file.documentId }) { index, file ->
                    FolderListRow(JerreaderIcon.DOC_PLAIN, file.relativePath, folders.size + index, count, !model.checking,
                        "import-folder-row") { onPick(file) }
                }
            }
        }
    }
}

/** One row of the list, [index] of [count] in one card: an icon and the path from the folder on show. */
@Composable
private fun FolderListRow(
    icon: JerreaderIcon,
    path: String,
    index: Int,
    count: Int,
    enabled: Boolean,
    tag: String,
    onClick: () -> Unit
) {
    val colors = LocalJerreaderColors.current
    val top = if (index == 0) FormCardRadius else 0.dp
    val bottom = if (index == count - 1) FormCardRadius else 0.dp
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom))
            .background(colors.paper)
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .heightIn(min = FormRowMinHeight)
                .padding(horizontal = 20.dp, vertical = 12.dp)
                .testTag(tag),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            JerreaderGlyph(icon, colors.accent, Modifier.size(20.dp))
            Text(path, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        }
        if (index < count - 1) JerreaderRowSeparator(start = 54.dp)
    }
}

/** The path from the folder on show, "子文件夹/书.epub". */
private val FolderFile.relativePath: String
    get() = if (directory.isEmpty()) name else directory.replace(" / ", "/") + "/" + name

internal fun folderFileSizeText(bytes: Long): String? = when {
    bytes < 0 -> null
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
    bytes < 1024L * 1024 * 1024 -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    else -> String.format(Locale.US, "%.1f GB", bytes / (1024.0 * 1024.0 * 1024.0))
}
