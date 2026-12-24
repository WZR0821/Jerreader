package com.jerreader.android.settings

import androidx.core.content.edit
import android.content.Context
import com.jerreader.shared.library.ReaderAppearance
import com.jerreader.shared.library.ReaderFontOption
import com.jerreader.shared.library.ReaderLayoutMode
import com.jerreader.shared.library.ReaderTextOrientation
import com.jerreader.shared.library.ReaderThemeOption
import com.jerreader.shared.ui.JerreaderAccent
import com.jerreader.shared.ui.JerreaderAppearanceMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// The visual identity is shared with iOS, so the accents come straight
// from `JerreaderTheme` instead of a second Android-only palette.
typealias AppThemeChoice = JerreaderAccent

data class AndroidAppPreferences(
    val theme: AppThemeChoice = AppThemeChoice.NATIVE,
    val defaultReaderAppearance: ReaderAppearance = ReaderAppearance(
        font = ReaderFontOption.SERIF
    ),
    val growthEnabled: Boolean = true,
    val showReadingProgress: Boolean = true,
    val topBarTransparency: Float = 0.15f,
    val bottomBarTransparency: Float = 0.15f,
    val japaneseFuriganaEnabled: Boolean = false,
    /** Hides the status bar in the standard layout; the immersive one always does. */
    val immersiveReading: Boolean = true,
    val layoutMode: ReaderLayoutMode = ReaderLayoutMode.STANDARD,
    val applyReaderDefaultsToExistingBooks: Boolean = false,
    /**
     * 上下边距 (2.0.1): a multiple of the 14dp gap above and below a reflowable
     * page, shared by every book like the layout mode. 1 is what 2.0.0 drew.
     */
    val verticalMargins: Float = 1f,
    /** 外观模式 (2.0.1): follow the system, or hold light or dark. */
    val appearanceMode: JerreaderAppearanceMode = JerreaderAppearanceMode.SYSTEM,
    /** 背景质感. Keep the stored key from 2.0.1. */
    val backdropGlow: Boolean = true,
    /**
     * 翻译卡片显示 AI 按钮 switched off (2.1.0 §7). Since 2.2.3 the AI actions
     * live in the card's 更多 and cannot be hidden: nothing reads this any
     * more, and only a restored backup still sets it. It is still stored and
     * backed up, so backups keep their shape for older versions.
     */
    val aiActionBarHidden: Boolean = false,
    /**
     * 本机模型展平 (2.10.0, 拍照导入): flatten curved pages with the bundled
     * model. Key `photoScan.localModelFlatten`, as on iOS.
     */
    val photoScanLocalModelFlatten: Boolean = true,
    /**
     * 云端看图辅助 (2.10.0): when the automatic frame is unsure, a shrunken
     * photo goes to the configured vision model for a suggested frame. Off by
     * default; key `photoScan.cloudAssist`.
     */
    val photoScanCloudAssist: Boolean = false,
    /** Whether the one-time explanation of what 云端看图辅助 sends was confirmed (`photoScan.cloudAssistDisclosed`). */
    val photoScanCloudAssistDisclosed: Boolean = false
)

/** The range of 上下边距, the same as iOS `ReaderInterfaceDefaults.verticalMarginsRange`. */
val VERTICAL_MARGINS_RANGE = 0f..4f

/** A stored or restored 上下边距, held to its range and to one decimal. */
fun clampedVerticalMargins(value: Float): Float {
    if (!value.isFinite()) return 1f
    val clamped = value.coerceIn(VERTICAL_MARGINS_RANGE.start, VERTICAL_MARGINS_RANGE.endInclusive)
    return kotlin.math.round(clamped * 10f) / 10f
}

/** 窄 / 标准 / 宽, as 左右边距 reads. */
fun verticalMarginsLabel(value: Float): String = when {
    clampedVerticalMargins(value) < 0.8f -> "窄"
    clampedVerticalMargins(value) < 1.6f -> "标准"
    else -> "宽"
}

class AndroidAppSettingsStore(context: Context) {
    private val storage = context.getSharedPreferences("jerreader_app_settings", Context.MODE_PRIVATE)
    private val mutablePreferences = MutableStateFlow(load())
    val preferences: StateFlow<AndroidAppPreferences> = mutablePreferences.asStateFlow()

    fun updateGrowthEnabled(value: Boolean) {
        storage.edit { putBoolean("growth.enabled", value) }
        mutablePreferences.value = mutablePreferences.value.copy(growthEnabled = value)
    }

    fun updateTheme(theme: AppThemeChoice) {
        storage.edit {
            putString(KEY_THEME, theme.storageValue)
        }
        mutablePreferences.value = mutablePreferences.value.copy(theme = theme)
    }

    fun updateReaderAppearance(appearance: ReaderAppearance) {
        storage.edit {
            putFloat(KEY_FONT_SCALE, appearance.fontScale.toFloat())
            putString(KEY_READER_THEME, appearance.theme.name)
            putBoolean(KEY_SCROLL, appearance.scroll)
            putString(KEY_FONT, appearance.font.name)
            putFloat(KEY_LINE_HEIGHT, appearance.lineHeight.toFloat())
            putFloat(KEY_PARAGRAPH_SPACING, appearance.paragraphSpacing.toFloat())
            putFloat(KEY_PAGE_MARGINS, appearance.pageMargins.toFloat())
            putString(KEY_ORIENTATION, appearance.orientation.name)
            putString(KEY_CUSTOM_BACKGROUND, appearance.customBackgroundHex)
            putString(KEY_CUSTOM_SELECTION, appearance.customSelectionColorHex)
            putBoolean(KEY_PDF_PAPER_MODE, appearance.pdfPaperModeEnabled)
        }
        mutablePreferences.value = mutablePreferences.value.copy(
            defaultReaderAppearance = appearance
        )
    }

    fun updateShowReadingProgress(value: Boolean) {
        storage.edit {
            putBoolean(KEY_SHOW_PROGRESS, value)
        }
        mutablePreferences.value = mutablePreferences.value.copy(showReadingProgress = value)
    }

    fun updateTopBarTransparency(value: Float) {
        val safe = if (value.isFinite()) value.coerceIn(0f, 1f) else 0.15f
        storage.edit { putFloat(KEY_TOP_TRANSPARENCY, safe) }
        mutablePreferences.value = mutablePreferences.value.copy(topBarTransparency = safe)
    }

    fun updateBottomBarTransparency(value: Float) {
        val safe = if (value.isFinite()) value.coerceIn(0f, 1f) else 0.15f
        storage.edit { putFloat(KEY_BOTTOM_TRANSPARENCY, safe) }
        mutablePreferences.value = mutablePreferences.value.copy(bottomBarTransparency = safe)
    }

    fun updateImmersiveReading(value: Boolean) {
        storage.edit { putBoolean(KEY_IMMERSIVE, value) }
        mutablePreferences.value = mutablePreferences.value.copy(immersiveReading = value)
    }

    fun updateLayoutMode(value: ReaderLayoutMode) {
        storage.edit { putString(KEY_LAYOUT_MODE, value.storageValue) }
        mutablePreferences.value = mutablePreferences.value.copy(layoutMode = value)
    }

    fun updateVerticalMargins(value: Float) {
        val safe = clampedVerticalMargins(value)
        storage.edit { putFloat(KEY_VERTICAL_MARGINS, safe) }
        mutablePreferences.value = mutablePreferences.value.copy(verticalMargins = safe)
    }

    fun updateAppearanceMode(value: JerreaderAppearanceMode) {
        storage.edit { putString(KEY_APPEARANCE_MODE, value.storageValue) }
        mutablePreferences.value = mutablePreferences.value.copy(appearanceMode = value)
    }

    fun updateBackdropGlow(value: Boolean) {
        storage.edit { putBoolean(KEY_BACKDROP_GLOW, value) }
        mutablePreferences.value = mutablePreferences.value.copy(backdropGlow = value)
    }

    fun updateJapaneseFurigana(value: Boolean) {
        storage.edit { putBoolean(KEY_FURIGANA, value) }
        mutablePreferences.value = mutablePreferences.value.copy(japaneseFuriganaEnabled = value)
    }

    fun updatePhotoScanLocalModelFlatten(value: Boolean) {
        storage.edit { putBoolean(KEY_PHOTO_LOCAL_MODEL, value) }
        mutablePreferences.value = mutablePreferences.value.copy(photoScanLocalModelFlatten = value)
    }

    fun updatePhotoScanCloudAssist(value: Boolean) {
        storage.edit { putBoolean(KEY_PHOTO_CLOUD_ASSIST, value) }
        mutablePreferences.value = mutablePreferences.value.copy(photoScanCloudAssist = value)
    }

    fun updatePhotoScanCloudAssistDisclosed(value: Boolean) {
        storage.edit { putBoolean(KEY_PHOTO_CLOUD_DISCLOSED, value) }
        mutablePreferences.value = mutablePreferences.value.copy(photoScanCloudAssistDisclosed = value)
    }

    fun updateAIActionBarHidden(value: Boolean) {
        storage.edit { putBoolean(KEY_AI_ACTION_BAR_HIDDEN, value) }
        mutablePreferences.value = mutablePreferences.value.copy(aiActionBarHidden = value)
    }

    /**
     * Where the chapter the reader last read in this book ends, as a whole-book
     * progression, for the 继续阅读 card's 本章还剩约 N 分钟 (2.1.0 §9). Null
     * when the reader never worked it out.
     */
    fun chapterEnd(bookId: String): Double? {
        val key = chapterEndKey(bookId)
        if (!storage.contains(key)) return null
        return storage.getFloat(key, 0f).toDouble().takeIf { it.isFinite() && it > 0.0 }
    }

    fun publicationLayout(bookId: String): String? =
        storage.getString("reader.layout.$bookId", null)

    fun updatePublicationLayout(bookId: String, value: String?) {
        val key = "reader.layout.$bookId"
        if (storage.getString(key, null) != value) storage.edit { putString(key, value) }
    }

    fun updateChapterEnd(bookId: String, value: Double?) {
        val key = chapterEndKey(bookId)
        val stored = value?.takeIf { it.isFinite() && it > 0.0 }?.coerceAtMost(1.0)
        if (stored == null) {
            if (storage.contains(key)) storage.edit { remove(key) }
        } else if (!storage.contains(key) || storage.getFloat(key, 0f) != stored.toFloat()) {
            storage.edit { putFloat(key, stored.toFloat()) }
        }
    }

    /**
     * 书籍 or 漫画, the shelf section shown last (2.5.0). The key is the one
     * iOS keeps in UserDefaults.
     */
    fun libraryShelfKind(): com.jerreader.shared.library.LibraryShelfKind =
        com.jerreader.shared.library.LibraryShelfKind.fromStorage(
            storage.getString(com.jerreader.shared.library.LibraryShelfKind.STORAGE_KEY, null)
        )

    fun updateLibraryShelfKind(kind: com.jerreader.shared.library.LibraryShelfKind) {
        storage.edit { putString(com.jerreader.shared.library.LibraryShelfKind.STORAGE_KEY, kind.storageValue) }
    }

    /**
     * The folder 从文件夹里找 lists (2.10.0 §2.5): a tree URI the user granted
     * once and the app keeps the read permission for. Not part of backups.
     */
    fun importFolderUri(): String? = storage.getString(KEY_IMPORT_FOLDER_URI, null)?.takeIf { it.isNotBlank() }

    fun updateImportFolderUri(uri: String?) {
        storage.edit { if (uri.isNullOrBlank()) remove(KEY_IMPORT_FOLDER_URI) else putString(KEY_IMPORT_FOLDER_URI, uri) }
    }

    /** 只看指定格式 was how the last book came in; same key as iOS. Not part of backups. */
    fun importDirectoryMode(): Boolean = storage.getBoolean(KEY_IMPORT_DIRECTORY_MODE, false)

    fun updateImportDirectoryMode(on: Boolean) {
        storage.edit { putBoolean(KEY_IMPORT_DIRECTORY_MODE, on) }
    }

    fun updateApplyReaderDefaultsToExistingBooks(value: Boolean) {
        storage.edit {
            putBoolean(KEY_APPLY_TO_EXISTING, value)
        }
        mutablePreferences.value = mutablePreferences.value.copy(
            applyReaderDefaultsToExistingBooks = value
        )
    }

    /**
     * Applies the non-sensitive preferences held in a backup archive. Anything
     * absent from the payload keeps its current value, so an archive written by
     * an older version cannot reset settings it never knew about.
     */
    fun restoreFromBackup(payload: org.json.JSONObject) {
        val current = mutablePreferences.value
        val appearance = payload.optJSONObject("readerAppearance")
        val restored = AndroidAppPreferences(
            growthEnabled = payload.optBoolean("growthEnabled", current.growthEnabled),
            theme = if (payload.has("theme")) {
                JerreaderAccent.fromStorage(payload.optString("theme"))
            } else current.theme,
            topBarTransparency = payload.optDouble("topBarTransparency", current.topBarTransparency.toDouble()).toFloat(),
            bottomBarTransparency = payload.optDouble("bottomBarTransparency", current.bottomBarTransparency.toDouble()).toFloat(),
            japaneseFuriganaEnabled = payload.optBoolean("japaneseFuriganaEnabled", current.japaneseFuriganaEnabled),
            immersiveReading = payload.optBoolean("immersiveReading", current.immersiveReading),
            layoutMode = if (payload.has("layoutMode")) {
                ReaderLayoutMode.fromStorage(payload.optString("layoutMode"))
            } else {
                current.layoutMode
            },
            defaultReaderAppearance = appearance?.let {
                ReaderAppearance(
                    fontScale = it.optDouble("fontScale", current.defaultReaderAppearance.fontScale),
                    theme = enumValue(it.optString("theme"), current.defaultReaderAppearance.theme),
                    scroll = it.optBoolean("scroll", current.defaultReaderAppearance.scroll),
                    font = enumValue(it.optString("font"), current.defaultReaderAppearance.font),
                    lineHeight = it.optDouble(
                        "lineHeight",
                        current.defaultReaderAppearance.lineHeight
                    ),
                    paragraphSpacing = it.optDouble(
                        "paragraphSpacing",
                        current.defaultReaderAppearance.paragraphSpacing
                    ),
                    pageMargins = it.optDouble(
                        "pageMargins",
                        current.defaultReaderAppearance.pageMargins
                    ),
                    orientation = enumValue(
                        it.optString("orientation"),
                        current.defaultReaderAppearance.orientation
                    ),
                    customBackgroundHex = it.optString(
                        "customBackgroundHex",
                        current.defaultReaderAppearance.customBackgroundHex
                    ),
                    customSelectionColorHex = it.optString(
                        "customSelectionColorHex",
                        current.defaultReaderAppearance.customSelectionColorHex
                    ),
                    pdfPaperModeEnabled = it.optBoolean(
                        "pdfPaperModeEnabled",
                        current.defaultReaderAppearance.pdfPaperModeEnabled
                    )
                )
            } ?: current.defaultReaderAppearance,
            showReadingProgress = payload.optBoolean(
                "showReadingProgress",
                current.showReadingProgress
            ),
            applyReaderDefaultsToExistingBooks = payload.optBoolean(
                "applyReaderDefaultsToExistingBooks",
                current.applyReaderDefaultsToExistingBooks
            ),
            verticalMargins = payload.optDouble(
                "verticalMargins",
                current.verticalMargins.toDouble()
            ).toFloat(),
            appearanceMode = if (payload.has("appearanceMode")) {
                JerreaderAppearanceMode.fromStorage(payload.optString("appearanceMode"))
            } else {
                current.appearanceMode
            },
            backdropGlow = payload.optBoolean("backdropGlow", current.backdropGlow),
            aiActionBarHidden = payload.optBoolean("aiActionBarHidden", current.aiActionBarHidden)
        )
        updateGrowthEnabled(restored.growthEnabled)
        updateTheme(restored.theme)
        updateReaderAppearance(restored.defaultReaderAppearance)
        updateShowReadingProgress(restored.showReadingProgress)
        updateTopBarTransparency(restored.topBarTransparency)
        updateBottomBarTransparency(restored.bottomBarTransparency)
        updateJapaneseFurigana(restored.japaneseFuriganaEnabled)
        updateImmersiveReading(restored.immersiveReading)
        updateLayoutMode(restored.layoutMode)
        updateApplyReaderDefaultsToExistingBooks(restored.applyReaderDefaultsToExistingBooks)
        updateVerticalMargins(restored.verticalMargins)
        updateAppearanceMode(restored.appearanceMode)
        updateBackdropGlow(restored.backdropGlow)
        updateAIActionBarHidden(restored.aiActionBarHidden)
    }

    private fun load(): AndroidAppPreferences = AndroidAppPreferences(
        growthEnabled = storage.getBoolean("growth.enabled", true),
        theme = JerreaderAccent.fromStorage(storage.getString(KEY_THEME, null)),
        defaultReaderAppearance = ReaderAppearance(
            fontScale = storage.getFloat(KEY_FONT_SCALE, 1f).toDouble(),
            theme = enumValue(storage.getString(KEY_READER_THEME, null), ReaderThemeOption.LIGHT),
            scroll = storage.getBoolean(KEY_SCROLL, false),
            font = enumValue(storage.getString(KEY_FONT, null), ReaderFontOption.SERIF),
            lineHeight = storage.getFloat(KEY_LINE_HEIGHT, 1.4f).toDouble(),
            paragraphSpacing = storage.getFloat(KEY_PARAGRAPH_SPACING, 0f).toDouble(),
            pageMargins = storage.getFloat(KEY_PAGE_MARGINS, 1f).toDouble(),
            orientation = enumValue(
                storage.getString(KEY_ORIENTATION, null),
                ReaderTextOrientation.PUBLICATION
            ),
            customBackgroundHex = storage.getString(KEY_CUSTOM_BACKGROUND, "").orEmpty(),
            customSelectionColorHex = storage.getString(KEY_CUSTOM_SELECTION, "").orEmpty(),
            pdfPaperModeEnabled = storage.getBoolean(KEY_PDF_PAPER_MODE, false)
        ),
        showReadingProgress = storage.getBoolean(KEY_SHOW_PROGRESS, true),
        topBarTransparency = storage.getFloat(KEY_TOP_TRANSPARENCY, 0.15f).let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0.15f },
        bottomBarTransparency = storage.getFloat(KEY_BOTTOM_TRANSPARENCY, 0.15f).let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0.15f },
        japaneseFuriganaEnabled = storage.getBoolean(KEY_FURIGANA, false),
        immersiveReading = storage.getBoolean(KEY_IMMERSIVE, true),
        layoutMode = ReaderLayoutMode.fromStorage(storage.getString(KEY_LAYOUT_MODE, null)),
        applyReaderDefaultsToExistingBooks = storage.getBoolean(KEY_APPLY_TO_EXISTING, false),
        verticalMargins = clampedVerticalMargins(storage.getFloat(KEY_VERTICAL_MARGINS, 1f)),
        appearanceMode = JerreaderAppearanceMode.fromStorage(storage.getString(KEY_APPEARANCE_MODE, null)),
        backdropGlow = storage.getBoolean(KEY_BACKDROP_GLOW, true),
        aiActionBarHidden = storage.getBoolean(KEY_AI_ACTION_BAR_HIDDEN, false),
        photoScanLocalModelFlatten = storage.getBoolean(KEY_PHOTO_LOCAL_MODEL, true),
        photoScanCloudAssist = storage.getBoolean(KEY_PHOTO_CLOUD_ASSIST, false),
        photoScanCloudAssistDisclosed = storage.getBoolean(KEY_PHOTO_CLOUD_DISCLOSED, false)
    )

    private inline fun <reified T : Enum<T>> enumValue(raw: String?, default: T): T =
        raw?.let { value -> enumValues<T>().firstOrNull { it.name == value } } ?: default

    private companion object {
        const val KEY_THEME = "app.theme"
        const val KEY_FONT_SCALE = "reader.fontScale"
        const val KEY_READER_THEME = "reader.theme"
        const val KEY_SCROLL = "reader.scroll"
        const val KEY_FONT = "reader.font"
        const val KEY_LINE_HEIGHT = "reader.lineHeight"
        const val KEY_PARAGRAPH_SPACING = "reader.paragraphSpacing"
        const val KEY_PAGE_MARGINS = "reader.pageMargins"
        const val KEY_ORIENTATION = "reader.orientation"
        const val KEY_CUSTOM_BACKGROUND = "reader.customBackground"
        const val KEY_CUSTOM_SELECTION = "reader.customSelection"
        const val KEY_PDF_PAPER_MODE = "reader.pdfPaperMode"
        const val KEY_SHOW_PROGRESS = "reader.showProgress"
        const val KEY_TOP_TRANSPARENCY = "reader.topBarTransparency"
        const val KEY_BOTTOM_TRANSPARENCY = "reader.bottomBarTransparency"
        const val KEY_FURIGANA = "translation.japaneseFuriganaEnabled"
        const val KEY_IMMERSIVE = "reader.immersiveReading"
        const val KEY_IMPORT_FOLDER_URI = "library.importFolderUri"
        const val KEY_IMPORT_DIRECTORY_MODE = "library.directoryMode"
        // Same key and raw values as iOS `ReaderInterfaceDefaults.layoutModeKey`.
        const val KEY_LAYOUT_MODE = "reader.layoutMode"
        const val KEY_APPLY_TO_EXISTING = "reader.applyDefaultsToExisting"
        // Same key as iOS `ReaderInterfaceDefaults.verticalMarginsKey`.
        const val KEY_VERTICAL_MARGINS = "reader.verticalMargins"
        const val KEY_APPEARANCE_MODE = "app.appearanceMode"
        const val KEY_BACKDROP_GLOW = "app.backdropGlow"
        const val KEY_AI_ACTION_BAR_HIDDEN = "reader.aiActionBar.hidden"
        // Same keys as iOS (2.10.0 拍照导入); not part of backups (the cloud switch stays a per-device choice).
        const val KEY_PHOTO_LOCAL_MODEL = "photoScan.localModelFlatten"
        const val KEY_PHOTO_CLOUD_ASSIST = "photoScan.cloudAssist"
        const val KEY_PHOTO_CLOUD_DISCLOSED = "photoScan.cloudAssistDisclosed"

        // reader.chapterEnd.<book id>, as SPEC 2.1.0 §9 names it.
        fun chapterEndKey(bookId: String): String = "reader.chapterEnd.$bookId"
    }
}
