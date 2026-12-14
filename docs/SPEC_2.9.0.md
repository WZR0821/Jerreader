# Jerreader 2.9.0 (87) 规格：3.0.0 第一步

2026-12-08。上层规划见 [PLAN_3.0.0_2026-12-08.md](PLAN_3.0.0_2026-12-08.md)，基线 2.8.0（86，dfb0896）。版本号已改：iOS pbxproj App 目标两处、`androidApp/build.gradle.kts`。

## 0. 用户的决定（2026-12-08 傍晚，原话要点）

1. 版本：分三步，定稿叫 3.0.0。这一步是 2.9.0（87）。
2. 玻璃：“都做玻璃效果，跟随系统强度，安卓模拟效果”——译文卡整卡玻璃；Android 做近似效果。
3. 学习自动整理：“给一个开关吧，默认开启，可以手动关闭”（第二步用）。
4. 建议功能“都选”：规划第 9 节第一组、第二组全部（第二步用）。
5. 拍照导入：基础、展平、模型增强都做（第三步用）。LiveContainer 里相机可用；30–50 张真实样本等三步做完后再给。
6. 用量“不进备份，仅显示 deepseek 就行”：各家都记 token，只给 DeepSeek 查余额，不做金额估算。
7. 漫画漏识指的是“短的日文”。中文块按规划处理也“没问题”。
8. 新加：“在点按翻译展开的里面加入源语言/目标语言的选择吧，提高容错”。
9. 同意用本机 DeepSeek 密钥做真实模型验证。

模拟器回归还没问过，跑之前先问。

## 1. 标题并目录（两端）

- 阅读器顶栏左胶囊的标题区（书名＋章节）变成按钮：点了打开阅读导航，和原来的目录按钮行为完全一样（书籍、PDF 打开到「目录」页签，漫画打开到「书签」）。书名右边加一个小的向下箭头（`chevron.down`，约 caption2 大小，次要色），表示可展开。
- 右胶囊去掉目录按钮，剩书签、AI（漫画是整页翻译）、字体三个。
- 无障碍：标题按钮的名称仍是“目录与阅读导航”（漫画“书签列表”），值是书名和章节，便于读屏。
- iOS 26：阅读导航弹层从标题胶囊放大出来（`matchedTransitionSource` ＋ `navigationTransition(.zoom)`）。放大过渡和半高弹层冲突或在测试里不稳，就去掉过渡，功能不变。iOS 18 不变。
- 代码位置：iOS `EPUBReaderView.swift` 约 450–522（`topChromeBar`、`chromeTitle`、`chromeTrailingButtons`）；Android `shared/.../ui/ReaderChrome.kt` 的 `ReaderTopChrome`（约 138–221），调用方 `ReaderActivity.kt` 约 732、`ComicReaderActivity.kt` 约 476。
- 测试：`JerreaderSelectionUITests.swift` 里按 `app.buttons["目录与阅读导航"]` 点的三处（约 2347、3020、3431）改成点标题按钮；Android 的 androidTest 若有按目录按钮找的也改。

## 2. 译文卡「原文」按钮位置（两端）

- 现状：签条整排水平内边距 2，「原文」胶囊左缘离卡片边 2，右侧关闭圆离边 10（2＋(44−28)/2）。
- 改为：胶囊视觉左缘离卡片边 10，与右边对称。点击区仍从卡片边算起（左侧 8 是点击区内的留白），不变难点。胶囊高 28 与右侧圆同高；收起时的底色和右侧圆用同一种（文字色 6%）。
- 两端数值同一套：Android `shared/.../ui/TranslationCardHeaderMetrics.kt`（`horizontalPadding`、`sourceToggle*`、`grabberClearsSourceToggle` 里的 `toggleRight` 要加上这 8），iOS `EPUBReaderView.swift` 的 `sourceToggle`（约 2000–2033）和对应常量。窄卡阈值 256 用新算式重新核对，变了就两端一起改并写进 Metrics 注释。
- 窄卡分支（「更多｜条｜关闭」）不变。

## 3. 展开原文里加源语言、目标语言（两端，新）

- 位置：译文卡「原文」展开区（书籍卡、漫画卡都有）里，原文下面、「注音」「修订」按钮那一行之上，加一行“语言”：`[源语言 ▾] → [目标语言 ▾]`，两个系统菜单。窄卡同样在展开区里，放不下就两行。
- 源语言选项：自动、日语、英语、简体中文、繁体中文，以及应用翻译设置里已经支持的其他源语言（以代码现有的语言列表为准，不新增翻译能力）。目标语言选项：应用翻译设置支持的目标语言。当前值显示这一张卡实际用的语言（自动时显示“自动（日语）”这样的识别结果）。
- 改了就对这一张卡重新翻译；漫画卡改源语言时，先用该语言把这一块重新识字，再翻译。结果照常进缓存（缓存键本来就含语言对）。
- 只影响这一张卡。漫画卡额外给一个“本书都用这个源语言”（写进这本漫画的语言设置）；书籍卡不给。
- 与第 4 节衔接：识字判成中文的块，目标语言也是中文时，卡片显示原文并注明“已是中文”，不发翻译请求；用户在这里把源语言改成别的，就照改后的语言重新识字和翻译。整页翻译跳过“已是中文”的块。
- 文案两端一致；对拍用例若涉及（如语言列表顺序），放进 `shared/parity/`。

## 4. 漫画短日文漏识（先 iOS 规则、Mac 评测，再移植 Kotlin）

现场：`/Users/Shared/JerreaderBuilds/3.0.0/manga-diag`（重编的评测程序、点按坐标、日志）；评测工具和 126 页真值在 `/Users/Shared/JerreaderBuilds/2.6.0/eval`。

- 主修（用户指的问题）：
  1. 整页扫描和点按用同一套可信规则。封闭气泡里“一个假名＋省略号或破折号”（「あ…」「え…」「あの——」这类）放行（现在 `MangaTextPolicy.swift` 约 983 行要求至少 2 个）。
  2. 估字号时不算线状墨迹（长破折号、省略号点、波浪线），「あの——」这类气泡能进整页结果（`MangaTextGeometry.swift` 约 1519、2493、2598）。
  3. 两格的无框短字、黑底无框字进整页：只在不增加误报时做。
- 顺带修（汉化页）：按块判语言——全是汉字且含简体专有字的块判为中文，用中文重读，不拿日文编码比例否决（约 710 行）；“自动”真的按块判（`MangaTextLanguage.resolved` 约 38 行）。日语书里兜底引擎读出的结果若像是简体被套成日文汉字（两个引擎对不上），不直接显示，标成“像是中文”。块结果里带出判出的语言，供第 3 节使用。
- 门槛：126 页真值整页召回不低于 90.2%，正文误判为非正文仍为 0，误报不明显增加；图一、图二的短日文全部认出；把两张图和同类短气泡补进评测集。
- 交付：Swift 补丁＋`shared/parity/manga_text.json` 新用例＋给 Kotlin 移植的改动清单；Kotlin 移植后 126 页两端逐块一致。

## 5. AI 用量计数和 DeepSeek 余额（两端）

对拍用例：`shared/parity/ai_usage.json`（主会话写好，DeepSeek 的形状 12-08 用真实接口核对过）。两端各加一组主机测试读它：iOS 加一个 host-test 套件（照 `page_translation_protocol` 那组的写法，改 `scripts/safe_ios_validation.py` 的套件清单），Android 加进 `ParityFixturesTest` 或同目录新测试。

### 5.1 读用量

- 统一结构：输入（含缓存）、缓存命中、输出（含思考）、思考，四项都可为空。规则写在用例的 `normalization`。
- iOS `AIStreaming.swift`：`AIUsage` 加 `cachedInputTokens`、`reasoningTokens`；`readUsage` 按用例补字段（Anthropic 三项相加、Gemini 输出加思考、DeepSeek 的 `prompt_cache_hit_tokens`、Responses 的 `response.incomplete`/`response.failed` 也读）。非流式整包（`decodedText` 约 986–1022）也读。Android `AIStreamParsing.kt` 同样。
- Chat Completions 流式请求按用例 `streamOptions` 加 `"stream_options": {"include_usage": true}`（iOS `makeRequest` 约 925，Android `DirectAIRequests.kt` 约 45）。
- 拿不到用量时按用例 `estimate` 估，记录标“估”。

### 5.2 记录

- 每次真正发出的 HTTP 请求记一笔，成功、失败、中断都记（失败没有用量时输入按估算、输出按已收到的文字估算）。命中本机缓存不发请求，不记。重试每次都算一次请求。
- 四条通路都接：直连 `completion()`（iOS `BackendTranslationService.swift` 约 678；Android `performStreamingRequest`/`performTextRequest`）、ChatGPT 套餐（iOS `planCompletion` 约 747 现在丢了 usage，要接上；Android `planStreaming`/`planText`）、自建代理（没有用量，按估算）、漫画看图（iOS `ComicVisionAIService.swift`，Android `comic/ComicVisionAIService.kt`，非流式整包读）。整页翻译的 `MangaPageBatchAnswer` 一路也要带出用量。
- 功能标签（用例 `features`）：调用方声明，底层读取。iOS 用 `@TaskLocal`（如 `AIUsageContext.$feature.withValue(.pageTranslate) { … }`），Android 用协程上下文元素；没声明的记 `other`。
- 存储：
  - 日汇总：键＝本地日期 × 服务商条目 id × 模型 × 功能；值＝请求数、失败数、估算次数、四项 token 合计。长期保留。
  - 明细：每次请求一条（时间、服务商、模型、功能、四项、是否估算、是否成功），只留 30 天，启动时清理。
  - iOS：SwiftData 新增两张表，Schema 升 V4（`JerreaderSchemas.swift` 约 432、446，轻量迁移）。Android：Room 升 11，手写 `MIGRATION_10_11` 并导出 `11.json`。
  - **不进备份**（用户定的），两端备份白名单都不加。设置里给“清空用量记录”。
- 写入在后台，失败不影响翻译本身。

### 5.3 余额（只 DeepSeek）

- 规则见用例 `balance`。进入 DeepSeek 服务商详情页或 AI 大模型页时拉一次，可下拉或点按钮刷新，30 秒内不重复请求；没填密钥不请求；请求失败显示“余额查询失败”和原因，不影响别的。
- 记一笔用量？不记（不耗 token）。

### 5.4 界面（两端一致）

- 设置 › AI 大模型 顶部卡：当前模型下面加一行“今天 1.2 万 tokens · 本月 34 万”，当前服务商是 DeepSeek 时再加“余额 ¥110.00”。点这行进「用量」页。
- 服务商详情页：「密钥与地址」后加一节「用量与余额」：余额（仅 DeepSeek）、今天、近 7 天、本月的请求数和 token（输入、输出，缓存命中和思考有数时显示），有估算时注明“含估算”。
- 「用量」页（新）：时间范围（今天、7 天、30 天、全部）；按服务商和模型分组的合计；按功能的合计；最近明细列表（时间、功能、模型、输入/输出、估、失败）；底部“清空用量记录”。
- 数字格式：一万以下原样，一万以上“1.2 万”，一亿以上“1.3 亿”；token 都写“tokens”。
- 一屏页面（设置首页、翻译页）不能因此变成能滚动。

## 6. 液态玻璃

### 6.1 iOS（只 iOS 26 及以上；iOS 18 外观不变；都走 `JerreaderDesignSystem.swift` 末尾的玻璃入口，`#if compiler(>=6.2)` 包着）

- 跟随系统：只用 `.regular`，不用 `.clear`，系统滑杆和“降低透明度”“增强对比度”自动作用。自己画的部分（卡片描边和阴影、渐隐条、纸色底）读 `accessibilityReduceTransparency` 和 `colorSchemeContrast`：开了就换不透明底和清楚的边线。
- 阅读器：
  - 顶栏、底栏下方加边缘渐隐（页面色到透明，约栏高＋16），书名不再和正文叠字。
  - 栏内按钮（`ReaderBarIconButtonStyle`）在 iOS 26 改成玻璃按钮或放进同一个 `GlassEffectContainer`；底栏翻页键、轻点翻译圆并入同一组。
  - 标题展开目录见第 1 节。
- 译文卡和查词卡（用户选“整卡玻璃”）：卡片底从纸色换成 `.regular` 玻璃（同圆角 20），去掉纸色描边和阴影；签条不再单独铺主题色底；卡内按钮保持着色实心，不叠玻璃（不做玻璃套玻璃）。**长按选中部分文字必须保留**（`JerreaderParagraphText`）。降低透明度时退回纸色卡。
- 漫画阅读器：页码、提示、整页翻译按钮用玻璃。
- 书架：顶部工具区、筛选条；标签栏上方加“继续阅读”条（`tabViewBottomAccessory`，点了打开最近读的书；没有在读的书时不显示）。
- 学习页：今天页“开始复习”主按钮用 `.glassProminent`（或同等）；其余随系统。
- 设置：AI 大模型页顶部卡用玻璃。
- 弹层：其余半高弹层统一用 `jerreaderSheetBackground()` 让出系统玻璃；两处 `thinMaterial` 小标签（`AIPlanViews.swift` 约 571、`ScreenshotComicImportView.swift` 约 984）换成玻璃胶囊。
- 不做：进度滑杆、强调色实心按钮叠玻璃；`safeAreaBar` 放学习页分段条（2.8.0 挂过一屏测试）。

### 6.2 Android（近似效果，新）

> 12-08 用户补充：“安卓液态玻璃你直接参考已有的github项目就行”。下面的 Haze 方案改为：选一个现成的 Android 液态玻璃开源实现接入（候选 Kyant0/AndroidLiquidGlass（backdrop）、fletchmckee/liquid），许可证须与 MIT 相容；它不支持的系统版本退回半透明底。其余条目照旧。
>
> 实际采用（12-08 17:3x，安卓第三批）：Kyant0 Backdrop 2.0.1（`io.github.kyant0:backdrop`，Apache-2.0）。API 33 及以上折射，31–32 模糊，更低只着色；书籍阅读器（WebView）只着色。细节见 `docs/DESIGN_2.0.md` 第 11 节。下面写 Haze 的三条是当初的方案，留作记录。

- 用 Haze（`dev.chrisbanes.haze`，Apache-2.0）做背景模糊：Android 12（API 31）及以上真模糊＋半透明着色，更低版本退回半透明纯色（比现在的 92% 稍透）。先核对 Haze 与本工程 Compose Multiplatform 1.12.2、Kotlin 版本的兼容性，选能用的版本；不兼容就用平台 `RenderEffect` 自己做，并说明。
- 覆盖：阅读器顶栏底栏（含书名胶囊）、译文卡和查词卡（整卡）、漫画阅读器的栏和按钮、底部导航栏、学习页分段条、提示条、书架顶部工具区。
- 阅读器正文是 Readium 的 WebView：先确认模糊能取到 WebView 的内容；取不到就在阅读器里只用半透明着色（不模糊），其余页面照常模糊，并在发版说明写明。
- 系统“高对比度文字”开着时（能读到就读）退回不透明底。
- 外观以 iOS 26 截图为参照，不追求一模一样；两端一致规则的这条例外写进 `docs/DESIGN_2.0.md`。
- 许可：Haze 写进 `docs/licenses/` 和 README 致谢。

## 7. 不在这一步的

学习 AI 化（第二步）、拍照导入（第三步）、真实模型验证的完整样本集（第二步；这一步只用 DeepSeek 核对用量字段，已做）。

## 8. 验收

- 每段改完：iOS `doctor`、`host-test`（含新套件）、`build`（Xcode 26.3，`DEVELOPER_DIR=~/Downloads/Xcode-26.3.app/Contents/Developer`）；Android 默认构建（单测、lint）。不开模拟器。
- 全部做完：两端模拟器回归（先问用户）。iOS 单元和界面在 iOS 26.3（`26D8C544-7106-4CFD-A506-89979F64CCF9`）和 iOS 18.2（`88EF8AC8-A4CA-4605-B92E-0A8427AF9060`）各一遍；安卓 regression、ui＋Release 冒烟、ruby 三段。截图核对：玻璃（浅色、深色、降低透明度、增强对比度）、原文按钮前后对比（量像素）、标题按钮、语言行、用量页、一屏页面。
- 新加的界面测试：标题打开导航；语言行切换后重新翻译（Mock）；用量页显示 Mock 请求记下的数字；DeepSeek 余额用 Mock 响应。
- 打包：IPA、APK 放桌面 06 和 LC 页；GitHub 另问。

## 9. 分工和规矩

- 每个平台同一时间只有一个改代码的代理；顺序：iOS「1＋2＋3」→「5」→「6.1」→「4 并入＋3 的已是中文」；Android「1＋2＋3」→「5」→「4 移植＋已是中文」→「6.2」。漫画规则（第 4 节）由单独的代理在仓库外的副本里做，只交补丁，由主会话并入。
- 只走安全入口（`scripts/safe_xcodebuild.sh`、`scripts/safe_android_build.sh`）；一次一个构建；失败先读错误，不自动重跑；**构建进行中不改源码**；不开模拟器；不改阈值和期限。
- 新 Swift 文件要登记进 pbxproj（照以前的 `add_to_pbxproj.py` 做法，或交给主会话）。
- 每段的交接笔记写在 `/Users/Shared/JerreaderBuilds/2.9.0/notes/<平台>-<段>.md`：改了哪些文件、怎么验证的、没做的、风险。
