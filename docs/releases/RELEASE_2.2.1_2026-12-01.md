# Jerreader 2.2.1（77）维护与发布记录 · 2026-12-01

状态：**双端 2.2.1（77）已完成 2.2.0 深度审计修复、以 iOS 为基准的双端 1:1 界面与能力对齐、全量离线/模拟器验收及正式打包。** iOS：`host-test` 全量 10 套测试、模拟器 XCTest（364 通过、3 跳过、0 失败）通过，未签名 `arm64` IPA 已通过后台入口打出并收回；Android：Release 全量构建（共享对拍、应用单元测试、Debug/Release Lint）、QA 模拟器完整设备测试（46 项回归＋13 组界面）与 Release 离线覆盖安装冒烟通过，正式 `arm64-v8a` APK 已完成签名与完整性封装校验。未在物理真机与真实在线 AI 服务下实测，见第 4 节。

## 1. 版本与标识

- 双端版本 **2.2.1**，内部 build / versionCode **77**（2.2.0 为 76）。下一次双端发版从 78 起。
- iOS App 目标 Debug / Release：`MARKETING_VERSION = 2.2.1`、`CURRENT_PROJECT_VERSION = 77`（测试目标维持 `1.0` / `1`）；Android：`versionName = "2.2.1"`、`versionCode = 77`。
- iOS bundle ID（`com.raydon.Jerreader`）与 Android applicationId（`com.jerreader.android`）保持不变。Android 正式包与 2.2.0 使用相同签名证书，可直接覆盖安装；iOS 继续交付未签名 `arm64` IPA。

## 2. 修复与对齐摘要（以 iOS 为基准）

### 2.1 高危 P1 级 BUG 修复
- **Android 漫画切换气泡状态清理**：`ComicReaderSession.present()` 开头重置 `isCurrentCardFavorited = false`、取消 `visionJob` 并停止朗读，消除直接切气泡时误删收藏与任务串台。
- **Android PDF ↔ 漫画进度/书签互通与语法笔记回跳**：`ComicReaderSession` 读写同时兼容 Readium PDF Locator（`locations.position`、`fragments`、`jerreaderPdfPositions`）与漫画 `page` 字段；`GrammarNotebookScreen` 对漫画书路由至 `ComicReaderActivity` 并携带 `EXTRA_INITIAL_LOCATOR`。
- **双端单词判定统一**：共享 `String.isSingleWord()` 与 iOS `ReaderVocabularyCandidate.term` 对齐（拉丁词支持重音字符，上限 48；日/中文词上限 8 且不含标点空白），不再把 24 字以内日文短句误判为单词；Android 漫画拟声词卡及非成功态隐藏「加入生词本」。
- **iOS 自动检测漫画 EPUB 导入修复**：`EPUBImportService.importBook` 对 EPUB 先按漫画 600 MB 上限检测 `isImageComicEPUB`，移除 `try?` 静默吞错；非漫画 EPUB 再执行 300 MB 校验。
- **双端「让 AI 看图」解析与 404 细分**：HTTP `404` 拆分为 `notFound` 明确提示接口地址或模型名不存在；OpenAI Responses 解析仅提取 `message`/`output_text`，过滤 `reasoning` 内容。
- **iOS 拟声词本机词典直查**：`EPUBReaderViewModel.startComicSoundLookupOrTranslate` 改为直查本机离线 `JapaneseChineseLexicon.shared`，未命中立即回退整句翻译（不再挂起外网 Wiktionary）；命中同步写入 `WordLookupStore`，并补齐加载态及读屏「拟声词 · 词典」眉标。

### 2.2 翻译界面视觉优化与双端 1:1 对齐
- **朗读按钮按 iOS 产品开关统一**：Android 新增 `SpeechFeatureAvailability`（`IS_ENABLED = false`、`LEARNING_REVIEW_IS_ENABLED = true`），漫画卡片、EPUB/PDF 卡片、语境查词页与独立翻译页均受其门控，仅生词复习页开放朗读。
- **漫画浮动卡片宽度、居中与换行**：Android 漫画卡片宽度对齐 `376.dp` 并安全区居中（消除左右偏斜），三枚胶囊由 `horizontalScroll` 改为 `FlowRow` 自动换行，选区高亮柔和填充增强至 `0.26f`；iOS 漫画卡片固定稳定宽度（`376 pt` / 大屏 `420 pt`），消除阶段切换时的宽度与折行跳动。
- **iOS 翻译卡片菜单与失败态补齐收敛**：成功态补齐「复制译文」，失败态补齐「翻译设置」按钮与「切换源语言」菜单；拟声词与非成功态收敛隐藏无关的收藏、AI 结构分析、AI 阅读透镜与日语注音项。
- **查词去重与词典干净落库**：移除 iOS `LookupView` 阅读内重复的「更换词条 / 释义」按钮；双端 `JapaneseChineseLexicon.resolvedSingleEntry` 仅返回首选常用读音，不再拼接多读音字符串写入生词本/复习卡。

### 2.3 P2 逻辑、缓存与稳定性收口
- **漫画 OCR 兜底与缓存**：iOS 拆分 Live Text 与 Vision 兜底（全套失败后再以 `restackedVertical` 重排图走 Vision）；iOS `correct()` 同步置 `isSoundEffect = false` 并重算语言、`forget()` 改用 IoU 匹配；双端预扫与上下文过滤已标 `notText`；iOS 长按开始清残影 `overlay.selection`；iOS 关「预扫」立即清虚线框；iOS `ComicBookStateStore` 损坏 JSON 自动备份 `.corrupt`。
- **页图解码失败与格式兼容**：双端页图解码失败均提供明确提示与「重新加载」按钮；Android CBZ 扩展名白名单补充 `tif/tiff/heic/heif/avif`；Android 沉浸模式开漫画默认隐藏上下栏（对齐 iOS）。
- **EPUB / PDF / 警告收口**：修复 iOS 跨页扩展 `defer` 竞态（`crossPageExpansionRequestID`）与打开查词后再重翻/切源语言重复计次；修复 Android PDF 超大页 `coerceIn` 空范围异常并扩展日文短按汉字正则；消除 `ReaderSentenceSegmentation.swift:1448` 的 `var lower` 编译警告。

## 3. 验证与交付产物

### 3.1 iOS
- **主机离线回归（`host-test`）**：`20261201-222741-54hewwu7` — **通过**（10 套全过，含 `parity-fixtures`、`manga-text` 215 项、`japanese-chinese-lexicon`、`selection-tiles`）。
- **模拟器 XCTest（`YomiReader QA iOS 18.2`）**：`20261201-225143-x6ll81tm` — **通过**，**364 通过、3 跳过、0 失败**（跳过的 3 项为外部真实注音 EPUB 用例；新增 Responses 推理过滤、状态文件损坏备份、无标点短句拒词回归均通过）。
- **Release 构建与未签名 IPA**：后台任务 `20261201-230316-ipa`（`20261201-230316-w36n9h4_`）— **通过**。
  - 产物：`dist/iOS/Jerreader-2.2.1-build77-20261201-230710-unsigned.ipa`
  - 大小：**15,824,420 字节**
  - SHA-256：`7b99cbf83f0dd7e2132eb10b6a489209080c1e05411ea65fc0eaf619fae8d226`
  - 校验：版本 `2.2.1`、build `77`、最低 iOS `18.0`、仅 `arm64`、未签名、无测试夹具、ZIP CRC 与可执行权限校验通过。
  - **本机 LiveContainer 安装页**：已通过 `~/SideStoreSource/publish_lc.py` 上架至 `:8787/lc/`（当前页面保留 `2.2.1 (77)` 与 `2.2.0 (76)`，`2.1.0 (75)` 自动撤下）；经 `127.0.0.1`、`RaydondeMacBook-Pro.local` 与 `192.168.3.6` 下载回来的 SHA-256 均与源包完全一致。

### 3.2 Android
- **Release 全量构建**：`20261201-230749-9mvmlpjc` — **通过**（共享对拍、应用单元测试含 4 项新增回归、`lintDebug`、`lintRelease` 及 Debug / androidTest / Release 双 ABI 分包全部通过）。
- **完整设备测试＋Release 离线冒烟（`JerreaderQA_API35_20261007`）**：`20261201-232422-42zhbq_n` — **通过**，**46 项回归＋13 组界面测试全部通过（0 失败、0 跳过）**；Release `x86_64` 包离线覆盖安装启动、打开 EPUB/PDF、ML Kit 组件注册器及书架/学习/设置三标签冒烟全部通过。
- **正式 Release APK**：
  - 产物：`dist/Android/Jerreader-Android-2.2.1-build77-20261201-234746-release.apk`
  - 大小：**42,624,970 字节**
  - SHA-256：`f0345e54e94bfc9168d6ef16fd132bfdb09d9bc46aa8d517264a80d5741f5f3d`
  - 校验：版本 `2.2.1`、versionCode `77`、`minSdk = 24`、仅 `arm64-v8a`、与模拟器验证的 `x86_64` 分包除原生库外完全一致（`identical_outside_native_code = true`）、签名证书与 2.2.0 一致、0 重复类、无调试夹具。

## 4. 未验证边界

- 双端均在模拟器与离线环境下完成自动化验收，未在物理 iPhone / Android 手机上安装实测，未连接真实付费在线 AI 服务（含「让 AI 看图」的实网多模态调用）。
- iOS 端漫画卡片在真机实时触控下的换行、改字弹窗、失败态「翻译设置」按钮与边缘手势需在物理机装包后抽检确认。
