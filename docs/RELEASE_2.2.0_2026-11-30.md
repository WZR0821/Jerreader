# Jerreader 2.2.0（76）维护记录 · 2026-11-30

状态：**双端 2.2.0（76）已完成真实商业漫画样本审计、P0 选区/OCR 修复、双端 1:1 界面与浮动翻译卡对齐、全量验证及正式打包（2026-11-30）。** Android：Release 全量构建（共享对拍、应用单元测试、Debug/Release Lint）、完整设备测试（46 项回归＋13 组界面，含漫画 CBZ/PDF 原文件与内部副本不可变测试）与 Release 离线冒烟通过，正式 `arm64-v8a` APK 已打出；iOS：`host-test` 全量 10 套测试、模拟器 XCTest（360 通过、3 跳过、0 失败）通过，未签名正式 IPA 已通过后台入口打出。没有真机验证，没有连真实在线 AI 服务，见第 6 节。

2.2.0 新增「漫画翻译」功能，规格见 [SPEC_2.2.0.md](SPEC_2.2.0.md)。两端共有的定位、抠图、竖排重排、拟声词判定与 MOBI/AZW3 解析规则以 `shared/parity/manga_text.json` 和 `shared/parity/mobi_comic.json` 为准。

## 1. 版本与标识

- 双端版本 **2.2.0**，build / versionCode **76**（2.1.0 是 75）。下一次双端发版从 77 起。
- iOS App 目标 Debug / Release 的 `MARKETING_VERSION = 2.2.0`、`CURRENT_PROJECT_VERSION = 76`（测试目标保持 1.0 / 1）；Android 在 `androidApp/build.gradle.kts`（`versionName = "2.2.0"`，`versionCode = 76`）。
- bundle ID（`com.raydon.Jerreader`）和 applicationId（`com.jerreader.android`）不变。Android 正式包的签名证书与 2.1.0 相同，可直接覆盖安装；iOS 照旧交付未签名 `arm64` IPA。

## 2. 新功能概要

- **多格式漫画只读导入**：支持 `CBZ`、`AZW3`、`MOBI`，以及按漫画导入或自动检测为一页一图的 `EPUB` 和 `PDF`（漫画大小上限 600 MB；拒绝 DRM 与纯文字 MOBI/AZW3，绝不绕过 DRM；源文件与内部副本保持严格只读不可变）。`AZW3`、`MOBI` 与图片版 `EPUB` 按页流式转存为无二次压缩的本地只读 `CBZ`（附 `ComicInfo.xml` 记录书名、作者、语言与阅读方向）。
- **漫画阅读与选区识字**：一页一图翻页（日漫默认从右往左，美漫/国漫从左往右，可按本书随时切换）、双指/双击缩放、轻点气泡/旁白/拟声词本机找框抠图并抹除日文振假名后识别（iOS VisionKit Live Text + Vision 兜底；Android ML Kit 日文/拉丁识别），长按拖框支持手动精确框选。
- **动态避让浮动翻译卡片**：点击识别后高亮当前选区，弹出自动避开选中气泡、支持手势拖拽的纸墨浮动翻译卡片；顶部带「识别出的原文」及「改字 / 这不是字 / 让 AI 看图」三枚胶囊按钮，中部流式显示译文，底部提供收藏五角星、更多菜单及 2.1.0 整排卡片 AI 按钮（结构、读懂、指代、直译、查词、追问）。日语拟声词优先查本机离线词典并在卡片内联展示释义与「语境查词」跳转胶囊，未命中时自动回退整句翻译。

## 3. 真实漫画样本审计后修复的问题

### 3.1 五项 P0 级选区与文字识别修复（双端同步）

1. **P0-1 英文竖椭圆气泡误走竖排拆列乱码**：`MangaTextLanguage` 新增 `supportsVerticalText`（仅日语、中文为 `true`，英语为 `false`），`MangaTextLocator` 在 `allowsVertical == false` 时将 `vertical = false`，彻底消除美漫瘦高气泡被按列拆开重排导致的乱码。
2. **P0-2 超大气泡漏检、微开口气泡漏水与自由聚类跨格串台**：封闭气泡面积上限从页面 `10%` 放宽至 `25%`；对与外部连通的微缺口气泡（如尾巴穿框或断线），新增按字号自适应的两档 `O(w·h)` 局部形态学闭缝重连通；自由墨迹聚类支持跨全角空格连接多列开放台词，同时对超距连接增加逐像素黑线屏障检测（`hasBarrierBetween`），防止跨漫画分格黑框线把上下两格台词串成一句。
3. **P0-3 竖排重排挤字、促音/拗音错认与多列语序**：`restackedVertical` 行高改为按实际最宽字墨迹动态扩充；小号促音 `っ / ッ` 与拗音 `ゃゅょァィゥェォ` 下沉至行高 `62%` 基线，防止被识别器当成大字 `つ / ツ`；单墨迹竖长音棒旋转条件收严（`aspect >= 4.2 && width <= size * 0.28 && fill >= 0.45`），不再把衬线数字 `1` 误旋成一横；iOS 复用 `ImageAnalyzer` 并在实况文本返回空时自动回落 `VNRecognizeTextRequest`；Android ML Kit 多框文本在竖排提示下按列中心从右往左、同列从上往下排序。
4. **P0-4 人物大脸、白大褂、窗帘空白误检为气泡**：封闭白区增加字墨迹数、典型字号下限（`>= 9 px`）、笔画充实度（`fill >= 0.14`）及细长网点线占比过滤，实测真实漫画页人物特写与服饰空白误检清零，单页预扫耗时从 10–16 秒降至 0.3–2.0 秒。
5. **P0-5 白底粗黑字误触发全页反色与 Android 主线程/Bitmap 生命周期安全**：`isDark` 改为点击点多尺度外围环形窗口亮度中位数判定，点在白底粗黑招牌字（如 `宿直室`）笔画中心不再误判为黑底而触发全页反色重算；Android 灰度化、连通域、抠图全部移入 `Dispatchers.Default`，临时 `Bitmap.recycle()` 移入 ML Kit `Task.addOnCompleteListener`，消除主线程卡顿与原生崩溃隐患。

### 3.2 双端 UI、交互与功能 1:1 完整对齐

- **纸墨阅读器外壳对齐**：Android `ComicReaderActivity` 移除初版硬编码黑底与肥大黑顶栏，统一接入 `JerreaderTheme`、`ReaderInterfaceDefaults` 系统栏明暗跟随、共享 `ReaderTopChrome`（`第 X / N 页`、书签抽屉、书签开关、阅读设置）与 `ReaderBottomChrome`（页码、进度滑块、RTL 左翻下一页/右翻上一页）；iOS 漫画模式同步隐藏不适用的伴读按钮与快速翻译开关，退出阅读立即落库保存进度。
- **浮动翻译卡片对齐**：`TranslationCard` 扩展 `eyebrowOverride` 与 `headerContent` 插槽；Android `ComicReaderActivity` 接入与 `ReaderActivity` 相同的选区像素锚点换算、上下避让求解器、手势拖拽 `ComicFloatingSurface`、`TranslationCardStreaming` 流式翻译、`ReaderAIActions` 整排卡片 AI 按钮、`ContextualLookupSheet` 与 `GrammarNoteEditor`。
- **拟声词卡片内联词典对齐**：`MangaTextPolicy.prefersDictionaryLookup` 统一覆盖框外拟声词与框内典型片假名拟声词（`…ーン`、促音 `ッ` 收尾、波浪号、叠词/连字，不误伤 `コーヒー！！` 等普通外来语）；iOS `EPUBReaderViewModel` 与 Android `ComicReaderSession` 均先查本地词典并在浮动卡片内联渲染词条与「语境查词」胶囊，未命中无缝回退翻译。
- **书架、导入、详情页与 CBZ 自然排序对齐**：空书架引导语、书架格式徽标与筛选统一显示中文「漫画」；导入面板「漫画」格统一使用 EvenOdd 实心圆角山景图标（`PHOTO_FILLED`）与无空格「选择漫画文件」；Android 管理书籍页新增 PDF「按漫画阅读」开关并排除漫画的 EPUB 章节剩余时间估算；两端 CBZ 页序统一按路径分段自然排序（修复 `page_2` 排在 `page_10` 后的跳页问题），支持子目录 `ComicInfo.xml` 及 `<Manga>No</Manga>` 方向解析；`ComicUnitRect.matches` 改为 `IoU >= 0.5`，并在设置面板新增「重置本书改字与误标记录」；Android 漫画归档写入改为逐页流式写入，避免大体积漫画 OOM。
- **顺手修复的既有竞态**：Android `ReaderActivity` 单词翻译卡片点「加入生词本」在 Readium 首次发射 `Locator` 触发 `resetTransientReaderState` 瞬间偶发计数两次（设备测试 `addingACardsWordToTheVocabularyCountsItOnce` 捕获），现改为 `CompletableDeferred` 点对点传递首次计数结果，彻底消除重复计数。

## 4. 新增与更新测试

- **双端共享对拍（`shared/parity/manga_text.json`）**：新增 7 组真实问题特征合成页与 `prefersDictionaryLookup` 断言，检查项从 134 项增至 **199 项**（iOS `scripts/test_manga_text.swift` 与 Android `MangaTextParityTest` 同步运行）。
- **iOS XCTest**：`LibraryTests` 新增 `testComicCbzNaturalOrderAndImmutableImportAndOpen`（验证子目录 `ComicInfo.xml` `<Manga>No</Manga>` 方向解析、`ch1/page_1 → page_2 → page_10` 自然页序，以及源文件与内部副本的内容和修改时间严格不变）。
- **Android 单元与设备测试**：新增 `ComicArchiveAndStateTest`（CBZ 分段自然排序、隐藏文件过滤、子目录 `ComicInfo.xml`、`ComicUnitRect` IoU 匹配与学习记录状态）；`DocumentImportTest` 新增 `comicCbzAndPdfImportAndReadingKeepSourcesAndStoredCopiesImmutable`（设备级验证 CBZ 与漫画 PDF 导入、逐页解码及源文件与内部副本 SHA-256 / 修改时间不变）；`package_release_apk.py` 新增 `comic_reader`、`comic_source` 交付特征检查。

## 5. 验证与打包记录

- **iOS**
  - `20261130-083713-yskvbykr`（`host-test`）：**通过**，全部 10 套主机测试通过（含 `parity-fixtures`、`manga-text` 199 项、`selection-tiles`、`japanese-chinese-lexicon`）。
  - `20261130-132200-mzdjac5l`（模拟器 `XCTest`，`iPhone 16 Pro`）：**通过**，**360 通过、3 跳过、0 失败**（跳过的 3 项照旧需外部真实注音 EPUB）。
  - `20261130-135132-ipa` / `20261130-135135-utcpdqor`（后台 `generic/platform=iOS` Release 构建＋未签名 IPA 封装）：**通过**。产物：`dist/iOS/Jerreader-2.2.0-build76-20261130-135735-unsigned.ipa`，**15,767,245 字节**，SHA-256 `7aabc63ec1d257f0651e9f522ee4576118a7b7c12fea48b711e2c409b62dbabe`（版本 2.2.0、build 76、最低 iOS 18.0、仅 `arm64`、未签名、无测试夹具、ZIP 权限与 CRC 校验通过）。
- **Android**
  - `20261130-092448-kpasbytv`（Release 全量构建）：**通过**，共享主机测试、应用单元测试、`lintDebug`、`lintRelease` 及 Debug / androidTest / Release 双 ABI 分包全部通过。
  - `20261130-094139-tmqdlzx6`（完整设备测试＋Release 离线冒烟，`JerreaderQA_API35_20261007`）：**通过**，**46 项回归＋13 组界面测试全部通过（0 失败、0 跳过）**，Release `x86_64` 分包离线安装启动、打开 EPUB/PDF 及 ML Kit 组件注册器校验通过。
  - 正式 APK 打包：`dist/Android/Jerreader-Android-2.2.0-build76-20261130-100455-release.apk`，**42,599,764 字节**，SHA-256 `aef22a37bb2553e3de58ff478c66cf080dfb4c3873bfdc36f6539aabe7b589b5`（版本 2.2.0、versionCode 76、`minSdk` 24、仅 `arm64-v8a`、与模拟器验证的 `x86_64` 分包除原生库外完全一致、签名证书与 2.1.0 一致、0 重复类、无测试夹具、含 2.2.0 漫画特征标记）。
- **双端真实漫画实机截图核验（`402×874` 同逻辑尺寸）**
  - 使用佐藤秀峰官方授权免费配布《ブラックジャックによろしく》日/英版样本在 Android 与 iOS 模拟器完成导入面板、书架中文「漫画」徽标、漫画纸墨顶底栏、上下半屏气泡动态避让浮动翻译卡片、拟声词内联词典卡片与阅读设置抽屉视觉对拍，所有测试样本均置于仓库外临时目录并在验证后关闭模拟器。

## 6. 未验证项与已知边界

- **真机与真实在线服务**：两端均在模拟器上完成构建与验收，未在物理 iPhone / Android 手机上安装实测；「让 AI 看图」的四种多模态直连接口请求格式与解析仅做离线校验，未连接真实付费 API 测试；ChatGPT 套餐和 AI 代理暂不支持发送图片看图（界面已明确提示）。
- **艺术字与极端排版**：高度变形的手绘拟声词、与复杂网点背景完全融为一体的无描边花体字仍可能无法由本机 OCR 直接认出，需配合长按手动框选、卡片「改字」或配置多模态模型后点「让 AI 看图」。
- **沿用的既有边界**：2.1.0 记录的 iOS 模拟器竖排真书偶发整页画高 36.7 pt、Android 竖排长按系统水滴手柄遮字及少量全假名分词差异本版未改动。
