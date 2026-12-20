package com.jerreader.android.library

import android.content.ContentResolver
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.jerreader.shared.library.LibraryImportRequest
import com.jerreader.shared.library.LibraryShelfPolicy
import com.jerreader.shared.ui.JerreaderGlyph
import com.jerreader.shared.ui.JerreaderIcon
import com.jerreader.shared.ui.LocalJerreaderColors
import java.text.SimpleDateFormat
import java.util.Date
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
    var recursive by mutableStateOf(true)
    var trail by mutableStateOf<List<FolderEntry>>(emptyList())
        private set
    fun enter(child: FolderEntry?) {
        val tree = treeUri ?: return
        val chosen = request ?: return
        if (child != null && trail.any { it.documentId == child.documentId }) return
        trail = if (child == null) trail.dropLast(1) else trail + child
        open(tree, chosen)
    }
    fun back() { if (trail.isEmpty()) close() else enter(null) }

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
            if (result == null) problem = "没有读取权限或目录不可用，请重新选择文件夹。"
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

/** The list of 从文件夹里找 over the shelf. Nothing shows while idle. */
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
    val colors = com.jerreader.shared.ui.LocalJerreaderColors.current
    BackHandler(onBack = model::back)
    Box(
        Modifier
            .fillMaxSize()
            .background(colors.canvas)
            // Touches stop here; the shelf underneath takes none.
            .pointerInput(Unit) { detectTapGestures { } }
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .testTag("import-folder")
    ) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                TextButton(onClick = model::close, modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp)) {
                    Text("取消", style = MaterialTheme.typography.bodyLarge)
                }
                Text(
                    "从文件夹里找",
                    modifier = Modifier.align(Alignment.Center),
                    style = MaterialTheme.typography.titleMedium
                )
                TextButton(
                    onClick = onChangeFolder,
                    modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp).testTag("import-folder-change")
                ) {
                    Text("换文件夹", style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold))
                }
            }
            Column(
                Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                // Start at the current folder and let the reader pan back to the root.
                androidx.compose.runtime.key(model.folderName) {
                    Text(
                        model.folderName?.let { "文件夹：$it" } ?: "已选的文件夹",
                        modifier = Modifier.horizontalScroll(rememberScrollState(), reverseScrolling = true)
                            .testTag("import-folder-path"),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.secondaryText,
                        maxLines = 1,
                        softWrap = false
                    )
                }
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    if (model.trail.isNotEmpty()) TextButton({ model.enter(null) }) { Text("上一级") }
                    TextButton(onClick = {
                        model.recursive = !model.recursive
                        model.treeUri?.let { model.open(it, request) }
                    }) { Text(if (model.recursive) "✓ 包含子文件夹" else "包含子文件夹") }
                    TextButton(onClick = onForget) { Text("忘记授权") }
                }
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    LibraryShelfPolicy.importChoices(request.shelf).filter { it != com.jerreader.shared.library.LibraryImportChoice.SCREENSHOTS }.forEach { format ->
                        Text(format.title, modifier = Modifier.clickable {
                            model.treeUri?.let { model.open(it, request.copy(choice = format)) }
                        }.padding(12.dp), color = if (format == request.choice) colors.accent else colors.secondaryText)
                    }
                }
                if ((model.stage as? ImportFolderViewModel.Stage.Listed)?.reachedLimit == true) {
                    Text("已达到扫描上限。可从以下结果选择，或打开子文件夹继续查找。", style = MaterialTheme.typography.bodySmall)
                }
                if (model.checking) Text("正在核对文件…")
                model.problem?.let { message ->
                    Text(
                        message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("import-folder-problem")
                    )
                }
            }
            when (stage) {
                ImportFolderViewModel.Stage.Scanning -> Column(
                    Modifier.fillMaxWidth().padding(32.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text("正在查找文件…", style = MaterialTheme.typography.titleMedium)
                    LinearProgressIndicator(Modifier.fillMaxWidth(), color = colors.accent, trackColor = colors.accentFill)
                }
                is ImportFolderViewModel.Stage.Listed -> {
                    if (stage.files.isEmpty() && stage.folders.isEmpty()) {
                        if (model.problem == null) Text(
                            "这里没有所选格式的文件。支持：" +
                                LibraryShelfPolicy.acceptedExtensions(request.choice, request.shelf)
                                    .joinToString("、") { it.uppercase() } + "。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.secondaryText,
                            modifier = Modifier.padding(20.dp).testTag("import-folder-empty")
                        )
                    } else {
                        LazyColumn(
                            Modifier.fillMaxSize().testTag("import-folder-list"),
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                start = 20.dp, end = 20.dp, top = 8.dp, bottom = 28.dp
                            ),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            items(stage.folders, key = { "folder:" + it.documentId }) { child ->
                                TextButton(
                                    onClick = { model.enter(child) },
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth().testTag("import-folder-child")
                                ) {
                                    Text(child.name, Modifier.weight(1f).padding(end = 10.dp))
                                    Text("打开文件夹")
                                }
                            }
                            items(stage.files, key = { it.documentId }) { file -> FolderFileRow(file) { onPick(file) } }

                        }
                    }
                }
                ImportFolderViewModel.Stage.Idle -> Unit
            }
        }
    }
}

@Composable
private fun FolderFileRow(file: FolderFile, onClick: () -> Unit) {
    val colors = LocalJerreaderColors.current
    val shape = RoundedCornerShape(16.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.paper)
            .border(0.75.dp, colors.line, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(16.dp)
            .testTag("import-folder-row"),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(40.dp).background(colors.accentFill, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
            JerreaderGlyph(file.icon, colors.accent, Modifier.size(20.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(file.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (file.directory.isNotEmpty()) Text(file.directory, style = MaterialTheme.typography.labelSmall, color = colors.secondaryText)
            Text(file.detail, style = MaterialTheme.typography.bodySmall, color = colors.secondaryText)
        }
        JerreaderGlyph(JerreaderIcon.CHEVRON_RIGHT, colors.secondaryText, Modifier.size(13.dp))
    }
}

private val FolderFile.icon: JerreaderIcon
    get() = when (extension) {
        "pdf" -> JerreaderIcon.DOC_PDF
        "docx" -> JerreaderIcon.DOC_WORD
        "txt", "text" -> JerreaderIcon.DOC_PLAIN
        "epub" -> JerreaderIcon.BOOKS
        "cbz" -> JerreaderIcon.PHOTO_FILLED
        else -> JerreaderIcon.BOOK_CLOSED
    }

/** "EPUB · 3.2 MB · 2026年12月3日": format, size and time, each only when the provider says it. */
private val FolderFile.detail: String
    get() = listOfNotNull(
        extension.uppercase(),
        folderFileSizeText(size),
        modified.takeIf { it > 0 }?.let { SimpleDateFormat("yyyy年M月d日", Locale.SIMPLIFIED_CHINESE).format(Date(it)) }
    ).joinToString(" · ")

internal fun folderFileSizeText(bytes: Long): String? = when {
    bytes < 0 -> null
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
    bytes < 1024L * 1024 * 1024 -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    else -> String.format(Locale.US, "%.1f GB", bytes / (1024.0 * 1024.0 * 1024.0))
}
