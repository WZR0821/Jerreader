package com.jerreader.android.parity

import com.jerreader.android.AppGraph
import com.jerreader.shared.translation.TranslationProviderMode
import java.io.File
import org.junit.Test

/** 3.0.0 U6, the settings area (checklist G). iOS's twin is U6SettingsShotsUITests: the same ids, names and states. */
class U6SettingsShotsTest : U6ShotsCase() {

    /** A fresh app, the settings tab, then the row that opens the page. */
    private fun open(row: String?, directory: File? = null, configure: suspend AppGraph.() -> Unit = {}) {
        launch(directory, configure)
        tap("设置")
        waitFor("界面主题")
        if (row != null) tap(row)
    }

    @Test
    fun dockEndAppearanceAndReading() {
        open("界面主题")
        if (waitFor("外观模式")) dockEnd("G02", "theme")
        open("默认阅读排版")
        if (waitFor("应用范围")) dockEnd("G03", "reader-defaults")
    }

    @Test
    fun dockEndModelsBackupAndPrivacy() {
        open("AI 大模型")
        if (waitFor("换模型")) dockEnd("M01", "models")
        open("备份与恢复")
        if (waitFor("立即备份")) dockEnd("G12", "backup")
        open("数据与隐私")
        if (waitFor("本机数据")) dockEnd("G17", "privacy")
    }

    @Test
    fun dockEndTranslationAndChildren() {
        open("翻译与 AI")
        if (waitFor("翻译服务")) dockEnd("G06", "translation")
        if (tap("离线资源") && waitFor("离线资源")) dockEnd("G10", "offline")
        openLearningAI()
        dockEnd("G07", "learning-ai")
        open("翻译与 AI") { translationSettings.updateProviderMode(TranslationProviderMode.DIRECT_API) }
        // The service picker above the navigation row also says “AI 大模型”.
        val provider = graph.translationSettings.aiProviders.value.active
        if (tap("${provider.displayName} · ${provider.model.trim()}") && waitFor("换模型")) {
            dockEnd("M01", "models-from-translation")
        }
    }

    @Test fun guideWarningLight() = guideWarning(false)
    @Test fun guideWarningDark() = guideWarning(true)

    private fun guideWarning(night: Boolean) = eachAppearance(night) {
        for (id in listOf("native", "ocean", "amber", "wisteria", "graphite")) {
            open("操作指南") { appSettings.updateTheme(com.jerreader.android.settings.AppThemeChoice.valueOf(id.uppercase())) }
            check(waitFor("快速开始"))
            val label = "AI 大模型适合个人自用"
            check(section("翻译 API 如何使用", swipes = 32))
            check(reveal(label) { findStarting(label) } != null)
            val height = instrumentation.targetContext.resources.displayMetrics.heightPixels
            val node = checkNotNull(findStarting(label))
            if (android.graphics.Rect().also(node::getBoundsInScreen).bottom > height * 0.75f) scroll(0.26f)
            val rect = android.graphics.Rect().also(checkNotNull(findStarting(label))::getBoundsInScreen)
            check(rect.height() > 0 && rect.bottom < height * 0.91f)
            instrumentation.sendStatus(2, android.os.Bundle().apply {
                putString("jerreaderGuide", "$id dark=$night bounds=$rect")
            })
            shot("G18", "guide-warning", id, darkToo = true)
        }
    }

    @Test
    fun dockEndGuide() {
        open("操作指南")
        if (waitFor("快速开始")) dockEnd("G18", "guide")
    }

    @Test
    fun homeThemeAndFonts() = eachAppearance {
        open(null)
        shot("G01", "settings-home")
        tap("界面主题")
        waitFor("外观模式")
        shot("G02", "theme")
        if (reveal("招牌字体开源许可") != null) {
            shot("G02", "theme", "bottom")
            tap("招牌字体开源许可")
            waitFor("霞鹜文楷")
            shot("G19", "font-licences")
        }
    }

    @Test
    fun readerDefaults() = eachAppearance {
        open("默认阅读排版")
        waitFor("应用范围")
        shot("G03", "reader-defaults")
        if (!dark) {
            listOf("字体与字号" to "font", "间距" to "spacing", "背景" to "background", "日文原版排版" to "orientation")
                .forEach { (title, state) -> if (section(title)) shot("G03", "reader-defaults", state) }
        }
        open("默认阅读排版")
        if (tap("立即应用到书架中的现有书籍") && waitFor("应用到 10 本书")) {
            shot("G04", "apply-existing")
            tap("应用到 10 本书")
            if (!dark && waitFor("排版已应用")) shot("G04", "apply-existing", "done")
        }
    }

    @Test
    fun readerDefaultsVariantsAndFailure() = eachAppearance {
        if (!dark) {
            // The write itself fails, so the app takes its own rollback path.
            open("默认阅读排版") {
                database.openHelper.writableDatabase
                    .execSQL("CREATE TRIGGER u6_fail BEFORE UPDATE ON books BEGIN SELECT RAISE(ABORT, 'u6'); END")
            }
            if (tap("立即应用到书架中的现有书籍") && tap("应用到 10 本书") && waitFor("排版保存失败")) {
                shot("G04", "apply-existing", "failed")
            }
            open("默认阅读排版") { appSettings.updateApplyReaderDefaultsToExistingBooks(true) }
            shot("G03", "reader-defaults", "sync-on")
        }
        open("默认阅读排版") {
            appSettings.updateReaderAppearance(
                appSettings.preferences.value.defaultReaderAppearance
                    .copy(customBackgroundHex = "#EEF3F8", customSelectionColorHex = "#317DC2")
            )
        }
        if (section("背景")) {
            shot("G03", "reader-defaults", "custom-colors", darkToo = true)
            if (tap("选择背景颜色") && waitFor("十六进制颜色 #RRGGBB", 5)) shot("G05", "color-picker")
        }
    }

    @Test
    fun translation() = eachAppearance {
        open("翻译与 AI")
        waitFor("翻译服务")
        shot("G06", "translation")
        if (!dark) {
            if (tapStarting("翻译服务")) {
                shot("G06", "translation", "service-menu")
                back()
            }
            for (page in 2..4) {
                if (!scroll(0.25f)) break
                shot("G06", "translation", "scroll-$page")
            }
            open("翻译与 AI") { translationSettings.updateProviderMode(TranslationProviderMode.DIRECT_API) }
            if (reveal("AI 大模型") != null) {
                shot("G06", "translation", "ai")
                if (tap("提示词与 AI 行为")) {
                    scroll()
                    shot("G06", "translation", "ai-prompts")
                }
            }
            open("翻译与 AI") { translationSettings.updateProviderMode(TranslationProviderMode.BACKEND_PROXY) }
            if (tap("AI 代理接入说明")) {
                scroll()
                shot("G06", "translation", "proxy-guide")
            }
        }
    }

    private fun openLearningAI(configure: suspend AppGraph.() -> Unit = {}) {
        open("翻译与 AI", configure = configure)
        tap("学习与 AI")
        waitFor("主动度")
    }

    /** The provider list uses a custom row, separate from the daily limit picker. */
    @Test
    fun modelMenuPosition() = eachAppearance(false) {
        openLearningAI()
        if (tap("学习用的模型") && waitFor("跟随翻译所用的")) {
            shot("G07", "learning-ai", "model-menu")
        }
    }

    @Test
    fun learningAI() = eachAppearance {
        openLearningAI()
        shot("G07", "learning-ai")
        if (tap("积极")) {
            if (waitFor("同意并继续")) shot("G08", "consent")
            cancel()
        }
        if (!dark) {
            if (tapStarting("每日上限")) {
                shot("G07", "learning-ai", "cap-menu")
                back()
            }
            if (tap("学习用的模型")) {
                shot("G07", "learning-ai", "model-menu")
                back()
            }
            listOf("后台任务" to "send", "读过的句子" to "sentences")
                .forEach { (title, state) -> if (section(title)) shot("G07", "learning-ai", state) }
        }
    }

    @Test
    fun learningAIDialogs() = eachAppearance {
        openLearningAI()
        if (tap("译后自动用 AI 出题")) {
            if (waitFor("同意并继续")) shot("G08", "consent", "auto-quiz")
            cancel()
        }
        if (tap("清空全部")) {
            if (waitFor("清空读过的句子？")) shot("G09", "clear-sentences")
            back()
        }
        if (!dark) {
            if (tap("按书清空") && waitFor("中日阅读练习", 5)) {
                shot("G09", "clear-sentences", "book-menu")
                if (tap("中日阅读练习")) {
                    if (waitFor("清空这本书")) shot("G09", "clear-sentences", "book")
                    back()
                }
            }
            openLearningAI { learningAISettings.update { it.copy(reminderEnabled = true) } }
            if (section("复习提醒")) shot("G07", "learning-ai", "reminder")
        }
    }

    @Test
    fun backupPage() = eachAppearance {
        open("备份与恢复")
        waitFor("立即备份")
        shot("G12", "backup")
        if (!dark) {
            listOf("恢复" to "restore", "当前文件夹中的备份" to "list")
                .forEach { (title, state) -> if (section(title)) shot("G12", "backup", state) }
        }
        if (section("翻译缓存")) {
            shot("G10", "translation-cache")
            if (!dark && tapStarting("翻译缓存上限")) {
                shot("G10", "translation-cache", "limit-menu")
                back()
            }
            if (tap("清理翻译缓存") && waitFor("清理")) {
                shot("G10", "translation-cache", "confirm", darkToo = true)
                if (!dark) {
                    tap("清理")
                    shot("G10", "translation-cache", "cleared")
                } else back()
            }
        }
        if (!dark && section("重要说明")) shot("G12", "backup", "notes")
    }

    @Test
    fun backupMoreOptions() {
        for ((auto, prefix) in listOf(false to "more", true to "auto-on")) {
            open("备份与恢复")
            waitFor("立即备份")
            // Switched on after the launch, so that no due backup runs on start.
            if (auto) {
                graph.backupPolicy.update { it.copy(automaticEnabled = true) }
                shot("G12", "backup", "auto-on")
            }
            if (tap("更多备份选项")) {
                shot("G12", "backup", if (auto) "auto-on-more" else "more")
                listOf("自动策略" to "policy", "自动备份范围" to "scope", "手动备份" to "manual")
                    .forEach { (title, state) -> if (section(title)) shot("G12", "backup", "$prefix-$state") }
            }
        }
    }

    @Test
    fun backupRowsAndResults() = eachAppearance {
        open("备份与恢复")
        if (tap("更多")) {
            shot("G13", "backup-menu")
            if (tap("删除")) {
                if (waitFor("删除这份备份？")) shot("G14", "delete-backup")
                back()
            }
        }
        if (tap("恢复")) {
            if (waitFor("开始恢复")) shot("G15", "restore-backup")
            back()
        }
        open("备份与恢复") {
            // Other states deliberately use a missing publication (D02).
            // Supply a real local payload only for this private archive.
            for (row in seed.rows("books")) {
                val book = checkNotNull(database.bookDao().findById(row.getString("id")))
                val target = publicationStore.resolvePublication(book.publicationFileName)
                target.parentFile?.mkdirs()
                check(target.createNewFile())
                target.writeText(book.title)
            }
        }
        if (tap("立即备份") && waitFor("手动备份完成")) shot("G16", "backup-result")
        if (!dark) {
            // A folder that is not there: the file cannot be created.
            open("备份与恢复", directory = File(instrumentation.targetContext.cacheDir, "u6-missing/nowhere"))
            if (tap("立即备份") && waitFor("好")) shot("G16", "backup-result", "failed")
        }
    }

    @Test
    fun privacyAndPhotoScan() = eachAppearance {
        open("数据与隐私")
        waitFor("本机数据")
        shot("G17", "privacy")
        if (!dark && section("哪些功能会发送什么")) shot("G17", "privacy", "sends")
        if (reveal("云端看图辅助") != null) {
            scroll()
            shot("G11", "photo-scan")
            if (tap("云端看图辅助")) {
                if (waitFor("打开")) shot("G11", "photo-scan", "confirm")
                cancel()
            }
        }
    }

    /** The guide from top to bottom: one frame per section header, more where a section is longer than a screen. */
    @Test
    fun guide() {
        val sections = listOf(
            "快速开始" to "quick-start", "学习怎么用" to "learning", "如何导入" to "import", "如何阅读与翻译" to "reading",
            "功能介绍" to "features", "日文版式" to "japanese", "翻译 API 如何使用" to "api", "AI 套餐" to "plan",
            "备份与恢复" to "backup", "格式说明" to "formats"
        )
        val height = instrumentation.targetContext.resources.displayMetrics.heightPixels
        eachAppearance {
            open("操作指南")
            waitFor("快速开始")
            shot("G18", "guide")
            if (!dark) {
                sections.forEachIndexed { index, (title, slug) ->
                    if (!section(title, swipes = 8)) return@forEachIndexed
                    shot("G18", "guide", slug)
                    val next = sections.getOrNull(index + 1)?.first
                    for (page in 2..8) {
                        val node = next?.let(::find)
                        if (node != null && android.graphics.Rect().also(node::getBoundsInScreen).top < height * 0.85f) break
                        if (!scroll()) break
                        shot("G18", "guide", "$slug-$page")
                    }
                }
                // The three ways to translate, folded until tapped.
                open("操作指南")
                if (section("翻译 API 如何使用", swipes = 30)) {
                    listOf("方案一", "方案二", "方案三").forEachIndexed { number, label ->
                        if (tapStarting(label)) {
                            val y = findStarting(label)?.let { android.graphics.Rect().also(it::getBoundsInScreen).top }
                            if (y != null && y > height * 0.32f) scroll((y.toFloat() / height - 0.2f).coerceAtMost(0.45f))
                            shot("G18", "guide", "api-open-${number + 1}")
                            tapStarting(label)
                        }
                    }
                }
            }
        }
    }
}
