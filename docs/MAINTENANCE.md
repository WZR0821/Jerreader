# 维护说明

> 这里是开发过程中的维护记录和开发说明，2026-11-18 从 README 原样移到本文件，按日期记的条目保留原样。其中指向 `dist/` 的安装包和验收页链接只在维护者本机有效（`dist/` 不进仓库），公开的安装包请到 [Releases](https://github.com/WZR0821/Jerreader/releases) 下载。功能介绍、下载和使用说明见 [项目首页](../README.md)。

2026-12-11：**双端 2.10.0（88）代码完成（3.0.0 之前的最后一个大版本），验证和打包见 [2.10.0 维护记录](releases/RELEASE_2.10.0_2026-12-11.md)。** 用户 12-09 晚把 3.0.0 规划的第二步、第三步和“安卓 1:1 对齐 iOS”、两端修复合成一版（原定 2.11.0 取消），规格 [SPEC_2.10.0.md](specs/SPEC_2.10.0.md)。做了：安卓竖转横修复和选区连成一块、统一窗口（轻点词句、长按、PDF、漫画都出同一种窗口，位置和轻点判定是两端同一个纯函数）、安卓导入筛选、设计令牌和安卓对齐 iOS（比例归一、图标、浮动标签栏、阅读器栏和导航、弹层转场、启动）、学习接入 AI（结构化调用口、整理、出题、分级）、FSRS 和复习提醒、译文窗口里原文点词对照译文（两端同一份词典切分）、拍照导入漫画（UVDoc 展平、手动调框、可选云端看图）、用 DeepSeek 真实模型验证并据此改五处提示词和请求参数。iOS SwiftData 升到 V5、安卓 Room 升到 12；安卓 `AndroidManifest.xml` 开了 `largeHeap`。最终验证数字以维护记录为准，没有真机验证。

2026-12-08：**双端 2.9.0（87）代码完成（3.0.0 的第一步），验证和打包见 [2.9.0 维护记录](releases/RELEASE_2.9.0_2026-12-08.md)。** 用户 12-08 对 3.0.0 的要求分三步做（2.9.0、2.10.0、2.11.0，定稿叫 3.0.0），这一步做了：标题并目录入口、译文卡「原文」按钮位置、译文卡里选源语言和目标语言、漫画短日文漏识和汉化页按块判语言（含“已是中文”“像是中文”）、AI 用量计数和 DeepSeek 余额、液态玻璃加强（iOS 译文卡整卡玻璃、继续阅读条等；Android 接入 Kyant0 Backdrop 做近似效果）。iOS SwiftData 升到 V4、安卓 Room 升到 11（用量两张表，不进备份）。漫画识字规则先在仓库外的副本里做、在 Mac 上评测，补丁由主会话并入，再移植 Kotlin。未真机验证。

2026-12-08：**双端 2.8.0（86）构建、验收与打包完成。** 用户 12-07 要求把 iOS 26 的液态玻璃做进 Jerreader（Xcode 26.3 编译，规则“纸归内容，玻璃归控件”，Android 外观不动），当晚又要求改译文卡三处（右边对齐、日语注音贴到上一行、签条信息太多），两端同步、整轮回归后发布。用户中途强调译文卡长按选部分文字不能丢，iOS 译文改用可选不可编辑的 UITextView。回归中查出 iOS 26 网页引擎的两处差异（注音空白处长按选词、`<body>` 决定整页书写方向）和三项 iOS 26 界面测试的问题（标签栏收小、半高弹层叠放、表单行懒加载，外观测试的根因是调试版独有的空首选外观），均已处理。另一个工程的构建和模拟器挡了约 6 小时，用户同意后并存运行。验证：iOS 单元 504 项（iOS 26.3、18.2 各一轮）、界面 75 项（两轮，iPad 外壳 1 项跳过）、主机回归；Android shared 222 项、App 单元 479 项、lint、模拟器回归 80 项、界面 29 项、注音和真书各 1 项、Release 冒烟。交付 [未签名 IPA](../dist/iOS/Jerreader-2.8.0-build86-20261208-122909-unsigned.ipa) 和 [Release APK](../dist/Android/Jerreader-Android-2.8.0-build86-20261208-104424-release.apk)。详见 [2.8.0 维护记录](releases/RELEASE_2.8.0_2026-12-08.md)。未真机验证。

2026-12-07：**双端 2.7.0（84）构建、验收与打包完成。** 用户 12-07 要求按 12-05 的学习页重构思路优化学习板块、完善学习闭环（重点是把小说和漫画的内容融入学习），并参照漫画的汉字识别优化 PDF 识字。学习页改成今天｜词句本｜练习｜翻译四个页签；词有了新词、学习中、熟悉、已掌握（及已忽略）的状态，由复习间隔推出；每个词记出处（小说原句和位置，漫画页码、气泡区域和裁图，旧数据首次启动回填）；“新”和“到期”分开、每日额度（词 10、句 5）；阅读器里再查词句本里的词，当天第一次会降一级、排进今天的复习；复习卡用出处做正面、可「回到原文」「继续读」。iOS SwiftData 升到 V3、安卓 Room 升到 10。PDF 识字：两端点按选行规则合成同一套（`shared/parity/pdf_ocr_selection.json`）；iOS 竖排扫描页按漫画几何逐列识字，安卓竖排在 ML Kit 整页结果上按字符位置重建列（逐列重识的第一版实测更差，已弃用）。所有代码写完后被同一台 Mac 上另一个工程的模拟器挡了约 8 小时才构建，其间做了静态核对，用户同意后带例外并存运行。验证：iOS 主机回归 16 组、单元测试 499 项、界面测试 72 项（71 过、iPad 外壳 1 项跳过）；Android shared 212 项、App 单元 479 项、模拟器回归 80 项、界面 29 组、注音和真书各 1 项、Release 冒烟都通过（`full` 加冒烟超过设备阶段 30 分钟期限，拆成 `regression`／`ui`／`ruby` 三次跑，期限不变）。交付 [未签名 IPA](../dist/iOS/Jerreader-2.7.0-build84-20261207-182848-unsigned.ipa) 和 [Release APK](../dist/Android/Jerreader-Android-2.7.0-build84-20261207-191433-release.apk)。详见 [2.7.0 维护记录](releases/RELEASE_2.7.0_2026-12-07.md)。未真机验证。

2026-12-06：**双端 2.6.1（83）构建、验收与打包完成。** 用户 12-05 晚反馈“编辑原文的选项还是没有”：2.6.0 的原文修订只做在漫画卡上。2.6.1 给书籍卡（EPUB、PDF、扫描版 PDF、书里的图片）加了「原文 → 注音／修订」，修订只对这一次翻译有效、不记进书里；第一轮验证查出竖排旁的窄卡头部放不下「原文」，改成卡宽不到 256 时「原文」进「更多」、修订走系统对话框（两端共用 `TranslationCardHeaderMetrics.sourceToggleLeastCardWidth`）。增量构建，第三轮验证：iOS 主机回归全部阶段、单元测试 465 项、界面测试 56 项（a/b/c/s1/s2 五组）都通过；Android Release 构建（含单元测试）、模拟器回归 72 项、界面 16 组、真书 1 项和 Release 冒烟都通过。交付 [未签名 IPA](../dist/iOS/Jerreader-2.6.1-build83-20261206-025442-unsigned.ipa) 和 [Release APK](../dist/Android/Jerreader-Android-2.6.1-build83-20261206-185739-release.apk)。详见 [2.6.1 维护记录](releases/RELEASE_2.6.1_2026-12-05.md)。界面 s0 组（外壳、设置、备份）没跑；未真机验证。

2026-12-05：**双端 2.6.0（82）构建、验收与打包完成。** 用户要求的五件事：截图成册（多张截图排成一本漫画或接到已有一本，含竖向条漫）、气泡内原文漏识（最重要）、画面旁非正文误识、弹窗加回原文修订、弹窗视觉重做。识字按“先整页检测文字块、再识字”重写了块的来源（封闭气泡＋整页无框字簇、几何判断像不像字、多列旁白合并、页边小字和页码类排除），Swift 先改、Kotlin 照清单移植，`shared/parity/manga_text.json` 两端对拍，另用 126 页真实页的同一份分析输入验证 Kotlin 与 Swift 逐块一致（`MangaTextRealPageParityTest`，默认跳过）。用本机 5 本漫画、126 页人工标注真值评测：整页召回 62.0%→90.2%，点按块对字对 87.8%→90.3%，正文误判为非正文 0 处。截图成册规则进 `shared/parity/screenshot_comic.json`；阅读方式加第三项“竖向条漫”（存储值 `comic-webtoon`）。验证：iOS 主机回归 16 组、单元测试 465 项（0 跳过）、界面测试 61 项（60 过、iPad 外壳 1 项跳过；首轮 3 项失败查明是测试写法，改测试后重跑通过）；Android shared 185 项、App 单元 391 项、模拟器回归 72 项、界面 15 组、真书 1 项和 Release 冒烟都通过。交付 [未签名 IPA](../dist/iOS/Jerreader-2.6.0-build82-20261205-203602-unsigned.ipa) 和 [Release APK](../dist/Android/Jerreader-Android-2.6.0-build82-20261205-202530-release.apk)。详见 [2.6.0 维护记录](releases/RELEASE_2.6.0_2026-12-05.md)。未真机验证；识字数字来自 Mac 的系统识字。

2026-12-05：**双端 2.5.0（81）构建、验收与打包完成。** 大版本更新，按用户要求从 2.2.3 直接升到 2.5.0（版本规则本应是 2.3.0）；2.2.1–2.2.3 没有单独发布，随本版一起发布。五项改动：选区连成一片（一句话或一个气泡只有一块颜色、沿最外圈描一条边，注音处凸出，页面脚本、Swift、Kotlin 三份实现用 `shared/parity/selection_outline.json` 对拍；iOS 长按时系统那层逐字高亮改为隐藏）；漫画识字的标点纠错（竖排省略号读成「：」、破折号读成「1」等，规则进 `shared/parity/manga_text.json`）；书架分「书籍｜漫画」并按格式导入；翻译卡片“更多”精简到平时 8 项左右；漫画整页翻译（每次开启先确认，只发文字、只翻翻到的页，结果存应用数据目录）。另修了两轮审查查出的问题。测试方面，iOS 选区测试里 10 项“真书”界面测试此前一直跑在调试版 App 包里的一本生成的测试书上，真书注音单元测试的“竖排”一半其实是横排，这次都改成真的用模拟器里放好的真书、真的切成竖排。验证：iOS 主机回归 15 组、单元测试 450 项（0 跳过）、界面测试 54 项都通过；Android 单元测试 531 项（shared 172＋app 359）、模拟器回归 68 项、界面 15 组、真书注音 1 项和 Release 包冒烟都通过。交付 [未签名 IPA](../dist/iOS/Jerreader-2.5.0-build81-20261205-105853-unsigned.ipa) 和 [Release APK](../dist/Android/Jerreader-Android-2.5.0-build81-20261205-095025-release.apk)。改动、验证和没验证的部分见 [2.5.0 维护记录](releases/RELEASE_2.5.0_2026-12-05.md)。未真机验证；应用里没有连真实的 AI 服务（整页翻译只在 Mac 上用同一套提示词连过 DeepSeek）。

2026-11-30：**双端 2.2.0（76）「漫画翻译」构建、真实漫画样本验收、双端 1:1 对齐与打包完成。** 在 11-28 初版源码基础上，使用真实商业日/英漫画多格式样本（CBZ / EPUB / MOBI / AZW3 / PDF）完成双端同逻辑尺寸（`402×874`）模拟器审计，修复五项 P0 级选区与文字识别问题（英文竖椭圆气泡禁竖排重排、超大气泡放宽与微开口气泡两档局部闭缝、自由聚类跨全角空格且防跨分格线串格、竖排动态行高与促音下基线对齐及单墨迹长音棒收严、人物大脸/白大褂/窗帘误检清零、粗黑字防误触发全页反色与 Android 全链路后台异步），并将双端漫画阅读器外壳、纸墨背景、顶底栏、动态避让浮动翻译卡片（含 2.1.0 整排 AI 按钮）、拟声词卡片内联词典释义、CBZ 自然路径排序及书籍详情「按漫画阅读」开关做到了 1:1 完整对齐；另顺手修了文字阅读器单词卡片加入生词本在初始 `Locator` 回调瞬间的并发二次计数竞态。交付 [未签名 IPA](../dist/iOS/Jerreader-2.2.0-build76-20261130-235356-unsigned.ipa) 和 [Release APK](../dist/Android/Jerreader-Android-2.2.0-build76-20261130-234755-release.apk)；规格见 [2.2.0 规格](specs/SPEC_2.2.0.md)，改动、验证和没验证的部分见 [2.2.0 维护记录](releases/RELEASE_2.2.0_2026-11-30.md)。未真机验证，没有连真实的 AI 服务。同日晚间又经两轮修复（Gemini 核验后 Neon 的第二轮修复；复核后修的点边缘翻页、改字框、无语言标注的英文漫画、从右往左的进度条、Android 卡片避让、MOBI 随机读取与大小上限等，以及第二轮留下的 iOS Release 编译错误），之后重新验证、重新打包，build 号仍是 76；上面的链接已换成重新打的包，早先的包不含这两轮改动，见维护记录第 7 节。

2026-11-28：**双端 2.2.0（76）「漫画翻译」功能写完，未验证、未发布。** 按用户要求先只做新功能，等用户找到样本文件后再做全量验收。导入 AZW3、MOBI、CBZ 和一页一张图的 EPUB、PDF 漫画；一页一张图地翻页（日漫从右往左）；点气泡、旁白或拟声词就在本机找字、抠图、抹注音、识字，带上前后几句翻译；长按拖框手动框选；卡片上可以改字、标记「这不是字」（按本书记住）、让 AI 看这一块图。拟声词送词典，不送机器翻译；页码和水印不翻；不做整本翻译，不往书里写任何东西。规格、位置和已知问题见 [2.2.0 规格](specs/SPEC_2.2.0.md)。

2026-11-26：**双端 2.1.0（75）构建、验收与打包完成。** 功能更新，对应[路线图](archive/ROADMAP_2.1_TO_3.0_2026-11-22.md)第 4 节：译文卡片下面加了一排 AI 按钮（结构、读懂、指代、直译、查词、追问），四种直连接口和 ChatGPT 套餐的答案都改成边生成边显示；另按用户 11-22 的要求，日文注音和它的汉字画成一整块选区，英文点句的断句两端对齐。验收中又修了长按选词的几处问题：长按选中手指下那个字所在的词，按在注音词的空白处（汉字之间，或较长的读音在汉字旁边留出的地方）算作同一行上最近的汉字，两端同一规则；iOS 上每个汉字各带读音的注音词，按在某个字的后半边原来只选中这一个字，现在和按前半边一样选中整个词（Android 的 WebView 只选一个字，用脚本改会收起手柄和菜单，没有改，见维护记录第 6 节）。iOS 竖排偶尔整页的字画得比排版高 36.7 pt，试了 7 种办法都没修好，列为已知问题。交付 [未签名 IPA](../dist/iOS/Jerreader-2.1.0-build75-20261126-104516-unsigned.ipa) 和 [Release APK](../dist/Android/Jerreader-Android-2.1.0-build75-20261126-003941-release.apk)；规格见 [2.1.0 规格](specs/SPEC_2.1.0.md)，改动、验证和没验证的部分见 [2.1.0 维护记录](releases/RELEASE_2.1.0_2026-11-23.md)。未真机验证，没有连真实的 AI 服务。

2026-11-22：**双端 2.0.2（74）构建、验收与打包完成。** 2.0.1 的修复版，只修补验 2.0.1 时查出的两个问题：Android 的 PDF 拖动或缩放后，选区框和保存过的划线不跟着那句话走（2.0.1 写了已修，实际没有生效）；iOS 书架「批量整理」列表的一行，中间的空白点不动。补验时加的测试一起进来，Android 设备测试的回归组从 38 项变成 39 项。交付 [未签名 IPA](../dist/iOS/Jerreader-2.0.2-build74-20261122-032628-unsigned.ipa) 和 [Release APK](../dist/Android/Jerreader-Android-2.0.2-build74-20261122-021431-release.apk)；改动、验证和没验证的部分见 [2.0.2 维护记录](releases/RELEASE_2.0.2_2026-11-22.md)。未真机验证。

2026-11-20：**双端 2.0.1（73）构建、验收与打包完成。** 2.0.0 的修复版，按用户反馈改了五处：护眼、冷灰、深色纸张和自定义背景色下选区的填充色不显示；新增「上下边距」（原「页边距」改名「左右边距」）；离开「设置」标签再回来总在设置首页；「界面主题」页扩充为预览、外观模式、八种主题色、背景光晕和阅读纸张入口；书架右上角的“更多”图标重画。另按“其他问题也要复测”的要求把两端逐块审了一遍，修掉确认属实的问题（登录套餐后已填密钥的 DeepSeek 消失、PDF 末页进度到不了 100%、iOS 的 PDF 划线不显示和目录“当前章节”判错、Android 的 PDF 点句、系统栏颜色和阅读设置面板底部被导航键压住等）。交付 [未签名 IPA](../dist/iOS/Jerreader-2.0.1-build73-20261120-004001-unsigned.ipa) 和 [Release APK](../dist/Android/Jerreader-Android-2.0.1-build73-20261120-002156-release.apk)；改动、验证和没验证的部分见 [2.0.1 维护记录](releases/RELEASE_2.0.1_2026-11-20.md)。未真机验证。

2026-11-19：**双端 2.0.0 换成 build 72。** 用户真机试 ChatGPT 套餐：登录和模型列表正常，测试连接被 OpenAI 拒绝。原因是请求的 `input` 发成了字符串（套餐接口只收消息数组）；同时错误提示只有笼统的“配置无效”“登录已失效”（403 一律算登录失效），看不到 OpenAI 给的原因。两端一起修好：`input` 改成消息数组，错误按 OpenAI 文档分类并显示原话和请求 id，授权页没允许使用套餐时提示并在下次登录重新显示授权页；安卓被拒时不再换备用服务、译文卡片不显示“重新翻译”，与 iOS 一致。版本号仍是 2.0.0，替换 GitHub v2.0.0 的安装包；改动与验证见 [2.0.0 维护记录](releases/RELEASE_2.0.0_2026-11-19.md) 第 7 节。

2026-11-19：**双端 2.0.0（71）构建、验收与打包完成。** 大版本更新：「设置 → AI 大模型 → 添加供应商」新增「套餐」页（ChatGPT 套餐（实验），用 ChatGPT 账号登录走订阅额度；Claude Max / Ultra 附带 API 额度的用法说明；编程套餐因条款限制不提供）；书架、阅读器、学习和设置按新的「纸墨」[设计规范](specs/DESIGN_2.0.md)重做静态视觉和动效，两端逐页一致；1.7.1 只打了 Android 包、没有单独发布的 [议题 #2](https://github.com/WZR0821/Jerreader/issues/2) 两个修复随本版一起发布。另修了 1.7.0 起 Android 正式包打不开 PDF、本机翻译也用不了的问题（R8 删掉了 ML Kit 组件注册类的构造函数，当时的冒烟只看了阅读页有没有打开），冒烟和打包脚本都补了对应检查。交付 [未签名 IPA](../dist/iOS/Jerreader-2.0.0-build71-20261119-084847-unsigned.ipa) 和 [Release APK](../dist/Android/Jerreader-Android-2.0.0-build71-20261119-124529-release.apk)；改动与验证见 [2.0.0 维护记录](releases/RELEASE_2.0.0_2026-11-19.md)。测试都在模拟器上跑，ChatGPT 套餐没有用真实账号登录过，未真机验证。已推到 GitHub 并发布 [v2.0.0](https://github.com/WZR0821/Jerreader/releases/tag/v2.0.0)，[议题 #2](https://github.com/WZR0821/Jerreader/issues/2) 已回复并关闭。

2026-11-18：**Android 1.7.1（70）构建、验收与打包完成，只有 Android。** 修复 [议题 #2](https://github.com/WZR0821/Jerreader/issues/2) 的两个问题：滚动阅读时横滑不再切换章节（打开 Readium 自带的 `disablePageTurnsWhileScrolling`，竖排除外）；选区占满页面时译文浮窗保留 108dp 最小高度，位置和拖动都留在上下栏之间。iOS 没有这两个问题，按用户决定不改，仍是 1.7.0（69），所以这一版两端版本号不一致，下次一起发版时 build 从 71 起。交付 [Release APK](../dist/Android/Jerreader-Android-1.7.1-build70-20261118-235658-release.apk)；改动与验证见 [1.7.1 维护记录](releases/RELEASE_1.7.1_2026-11-18.md)。未真机验证；按用户决定暂不发布到 GitHub、暂不回复议题。

2026-11-17：**双端 1.7.0（69）构建、验收与打包完成。** 按用户反馈：书架导入可先选格式、选一句不再翻成整段、阅读界面分「标准」「沉浸」两种布局；安卓界面以 iOS 为准逐页对齐（阅读设置改为与 iOS 相同的「阅读与翻译」弹层），安卓发给 AI 代理的请求改成与 iOS 相同的格式；iOS 删掉了不起作用的「分别设置」边距；iPad 版暂停开发。交付 [未签名 IPA](../dist/iOS/Jerreader-1.7.0-build69-20261117-222644-unsigned.ipa) 和 [Release APK](../dist/Android/Jerreader-Android-1.7.0-build69-20261117-231952-release.apk)；改动与验证见 [1.7.0 维护记录](releases/RELEASE_1.7.0_2026-11-17.md)。未真机验证。

2026-11-16：**双端 1.6.0（68）构建、验收与打包完成。** AI 大模型设置参考饭耳重做（添加供应商不分国内外，Claude、ChatGPT、DeepSeek 置顶，每个供应商多个模型，可单独设接口格式和思考强度），设置首页改为 iOS 设置样式，设置首页与「学习 → 翻译」页刚好一屏；Android 照 iOS 移植。交付 [未签名 IPA](../dist/iOS/Jerreader-1.6.0-build68-20261116-123923-unsigned.ipa) 和 [Release APK](../dist/Android/Jerreader-Android-1.6.0-build68-20261116-123313-release.apk)；改动与验证见 [1.6.0 维护记录](releases/RELEASE_1.6.0_2026-11-16.md)。未真机验证。

2026-11-12：**双端源码升到 1.5.0（67），尚未构建与打包。** 移植统一版的 AI 阅读透镜、困惑地图、章节闭环、续读回顾和复习卡跟读；iOS 正文短按查整词；Android 改为只压缩不混淆的 R8 与 arm64 单 ABI，`minSdk` 24，Readium 3.4.0（含旧 PDF 页码换算）；iOS bundle ID 改为 `com.raydon.Jerreader`；新增 `shared/parity/` 双端对拍用例。改动、差异与待跑的验证阶段见 [1.5.0 维护记录](releases/RELEASE_1.5.0_2026-11-12.md)。下面"当前源码"一节的验证数字仍是 1.4.1 的。

2026-10-17：**双端 1.4.1（60）维护与打包完成**，统一字号上限、精简离线资源及许可，新增阅读栏透明度、沉浸阅读和日语注音，修正浮窗测量并完成横竖避让验收。交付 [未签名 IPA](../dist/iOS/Jerreader-1.4.1-build60-20261017-191110-unsigned.ipa)、[Release APK](../dist/Android/Jerreader-Android-1.4.1-build60-20261017-193013-release.apk)；[39 组双端原图](../dist/QA/1.4.1-build60/index.html)、[验证与维护记录](releases/HOTFIX_1.4.1_2026-10-17.md)。

2026-10-17：**1.4.0（59）修复与打包完成**，修复分页与书籍纳秒时间保护，精简学习并统一主/二级页与详情，完善外部文件夹备份。交付 [未签名 IPA](../dist/iOS/Jerreader-1.4.0-build59-20261017-032719-unsigned.ipa) 和 [Release APK](../dist/Android/Jerreader-Android-1.4.0-build59-20261017-034058-release.apk)；[37 组双端对照](../dist/QA/1.4.0-build59/index.html)、[实际验收与维护方案](releases/HOTFIX_1.4.0_2026-10-16.md)。

2026-10-12：双端源码统一为 **1.4.0（58）**。本轮统一主导航、书架、学习与设置二级页的布局和图标，完善练习入口与翻译草稿保留；实际验收和交付状态见 [1.4.0 界面验收](archive/UI_PARITY_1.4.0.md)。

2026-10-07 历史维护：Android 内置英语基础词典、离线语言包管理、与 iOS 的界面对照及文件处理优化；两端作者统一为 Jerry Wong。该阶段源码为 iOS 1.3.5（56）/ Android 1.3.6（57）。实际验收、交付文件及后续真机维护计划见 [本轮验收记录](archive/VALIDATION_2026-10-07.md)。

2026-10-05 双端维护：独立词典重试与进度反馈、iOS 只读词库连接复用、Android 本地释义复用和取消保护。阶段总结、当次验证边界及后续维护顺序见 [开发总结与维护方案](archive/DEVELOPMENT_REVIEW_2026-10-05.md)。源码改动不等于已发布新版。

2026-09-07 新增的五项学习功能入口为 **学习 → 练习与工具**：生词间隔复习、原句练习卡、语法知识库、阅读成长报告、内置中日词典（另有英语扩展包）。中日词典含 27,983 个日语词头，安装后即可离线检索；来源与许可随包提供。实现范围与数据升级见 [五项功能实施记录](archive/FEATURE_IMPLEMENTATION_2026-09-07.md)。该阶段源码沿用 1.3.5（56），词典与 UI 当次复验见 [9 月 8 日校验记录](archive/DICTIONARY_UI_2026-09-08.md)，当前状态以本轮验收记录为准。

9 月 9 日进一步优化了两端封面、复习和成长报告的后台处理，以及安卓千条学习列表的按需加载；搜索栏尺寸和列表字号继续对齐。当前测试结果及 iOS UI 验收限制见 [流畅度与 UI 复验记录](archive/SMOOTHNESS_UI_2026-09-09.md)。

Jerreader 是一款面向中、英、日阅读与学习的 iOS 和 Android 电子书阅读器。它支持 EPUB、PDF、DOCX 和 TXT，以原文阅读为主，查词和简体中文翻译按需显示，不把译文插入原文。

## 当前源码：双端 2.10.0（88）

2.10.0 的改动、验证和已知问题见 [RELEASE_2.10.0_2026-12-11.md](releases/RELEASE_2.10.0_2026-12-11.md)，规格 [SPEC_2.10.0.md](specs/SPEC_2.10.0.md)。下面的“2.9.0 速查”等说明仍然适用。

2.9.0 是 3.0.0 的第一步：标题并目录入口、译文卡「原文」按钮位置、译文卡里选源语言和目标语言、漫画短日文和汉化页识字、AI 用量计数和 DeepSeek 余额、液态玻璃加强，见 [RELEASE_2.9.0_2026-12-08.md](releases/RELEASE_2.9.0_2026-12-08.md)，规格 [SPEC_2.9.0.md](specs/SPEC_2.9.0.md)，总规划 [PLAN_3.0.0_2026-12-08.md](archive/PLAN_3.0.0_2026-12-08.md)，设计规则 [DESIGN_2.0.md](specs/DESIGN_2.0.md) 第 10、11 节。下面 2.8.0 及更早的说明仍然适用。

### 2.9.0 速查

- **新的共用夹具**（`shared/parity/`）：
  - `ai_usage.json`：键 `features`、`bodies`（6 种整包格式）、`streams`（8 种流）、`streamOptions`（哪些服务商的 Chat 流要加 `stream_options.include_usage`）、`estimate`（没有用量时的估算）、`balance`（DeepSeek 余额的 URL 规则和显示规则）、`recording`（每次请求怎么记的口径说明）、`numberFormat`（“1.2 万”这类数字）。`normalization` 里写了四项的含义。DeepSeek 的形状 12-08 用真实接口核对过，其余按官方文档写。iOS 由 `scripts/test_ai_usage.swift`（主机套件 `ai-usage`，登记在 `safe_ios_validation.py`）读，安卓由 `shared/src/androidHostTest/.../parity/AIUsageParityTest.kt` 读。**改口径要先改这份夹具，两端一起改。**
  - `manga_text.json` 新增 8 个顶层键：`shortPages`（短气泡页：`pageShortBalloon`、`pageGlyphSizes`）、`glyphSize`（字号估计，线状墨迹不算）、`shortUtterance`、`plausiblePageShort`、`scriptLanguage`、`mayBeChinese`、`clearlyChinese`、`simplifiedOnly`（GB 2312 里不在 JIS X 0208 的汉字表，按码位排序，逐字比较）。键的含义写在文件开头的 `note` 里；不认识新键的一端会跳过它们。iOS 由 `scripts/test_manga_text.swift`、`scripts/test_manga_reader.swift` 跑，安卓由 `MangaTextParityTest` 跑。简体专有字表 iOS 在 `MangaTextPolicy.swift` 的 `simplifiedOnlyHanziText`，安卓在 `shared/.../manga/MangaSimplifiedHanzi.kt`（3413 字，生成进源码），改字表要两端一起改，测试核对字数和 SHA-256。
- **用量记录规则**（改动前先读 `ai_usage.json` 的 `recording` 和 SPEC 第 5 节）：
  - 每次真正发出的 HTTP 请求记一笔，重试每次一笔，命中本机缓存不记；非 2xx 记失败、token 0、不标估；长度截断、内容过滤这类 2xx 正常收尾记成功；2xx 后断流、超时、取消记失败、保留已读到的用量、缺的一边按文字估并标估；ChatGPT 套餐 401 换令牌重发记两笔；查余额和换令牌本身不记。
  - 功能标签：调用方声明，底层读取。iOS 用 `@TaskLocal`：`AIUsageContext.$feature.withValue(.translate) { … }`（`Core/Services/AIUsageRules.swift`）；安卓用协程上下文元素 `declaringAIFeature(AIFeature.…)`（`usage/AIUsageRecording.kt`），外层已声明的沿用外层（整页翻译里逐块请求仍算整页翻译）。**新增任何会调模型的入口都要声明功能**，没声明记 `other`。
  - iOS：读法 `Core/Services/AIUsage.swift`（纯 Foundation，被 `chatgpt-plan`、`ai-usage` 两个主机套件编译）和 `AIUsageRules.swift`（记录合成、余额、数字格式、聚合）；记录点在 `BackendTranslationService.swift` 的 `completion()`、`planAttempt`、代理三处 `client.data` 和 `ComicVisionAIService.read`；存储 `Core/Models/AIUsageRecords.swift`（`AIUsageDayRecord`、`AIUsageDetailRecord`，Schema V4）、`Data/Services/AIUsageStore.swift`（`AIUsageRecorder` 串行后台写，启动时 `install` 并清 30 天前明细）、`AIBalanceService.swift`；界面 `App/AIUsageViews.swift`；`--jerreader-usage-ui-fixture`（`App/AIUsageUIFixture.swift`，仅 DEBUG）给界面测试用。
  - 安卓：`shared/.../translation/AIUsageRules.kt`（commonMain）、`shared/.../translation/AIUsageParsing.kt`（androidMain）；`translation/ModelRequestRunner.kt` 是所有 HTTP 尝试的入口，`usage/AIUsageMeter.track` 包住每次尝试；`usage/{AIUsageRepository,AIUsageSummary,DeepSeekBalanceService}.kt`；`data/AIUsageEntities.kt`、`AIUsageDao.kt`（Room 11：`ai_usage_daily`、`ai_usage_events`，`MIGRATION_10_11`，`schemas/.../11.json`）；界面 `ui/AIUsageScreen.kt`。
  - **用量不进备份**：两端的备份白名单都不加这两张表（iOS 单测 `testTheUsageTablesAreNotPartOfTheBackup` 读源文件核对）。改数据结构时照 2.7.0 速查的办法升 Schema／Room 版本，并补迁移测试（安卓 `AIUsageMigrationTest` 已加进 `DATA_CLASSES`）。
  - 余额只对 DeepSeek 官方地址（只认 https）；同一服务商同一密钥 30 秒内不重复请求。
- **译文卡语言行**：iOS `Features/Reader/ReaderCardLanguage.swift`（选项、标签、是否给“本书都用”）、`ComicCardViews.swift` 的 `ReaderCardLanguageRow`、`EPUBReaderViewModel` 的 `chooseCardSourceLanguage`／`chooseCardTargetLanguage`／`useCardSourceLanguageForWholeBook`；安卓 `shared/.../ui/TranslationCardLanguages.kt`、`androidApp/.../comic/ComicCardLanguages.kt`、`ReaderActivity.changeTranslationLanguages`、`ComicReaderSession.changeCardLanguages`。改语言只影响那一张卡，不写翻译设置；“本书都用这个源语言”写书的语言标签，改之前要先把翻页方向固定下来（`keepDirectionBeforeLanguageChange`／`directionToPin`）。「原文」胶囊的数值两端同一套，在 `ReaderCardHeaderMetrics`（iOS，`EPUBReaderView.swift`）和 `TranslationCardHeaderMetrics.kt`（安卓）。
- **漫画按块判语言**：iOS `MangaTextReader.swift`（`judgesEachBlock` 开关：卡片“语言”行手选了源语言的，按所选读，不被按块判改回中文）、`MangaTextPolicy.swift`（`scriptLanguage`、`mayBeChinese`、`isClearlyChinese`、`MangaLanguageJudgement` 的 `.book`／`.script`／`.likelyChinese`）；安卓 `MangaPageTextReader.kt`＋`MangaLanguageRereader.kt`（`enabled` 开关；规则抽成不依赖 ML Kit 的小类以便单测）。“已是中文”：iOS 在卡片状态里（`ReaderModels.swift`、`EPUBReaderView.swift`），安卓在 `ComicReaderSession.alreadyChineseState`；整页翻译两端都不发、不擦已在目标语言的块。安卓没有 Vision 兜底，也就没有 `.likelyChinese`。
- **漫画评测现场**：`JerreaderBuilds/2.9.0/manga-fix`（不进仓库）：`REPORT.md`（评测报告）、`CHANGES-2.9.0.md`（改动清单，安卓移植依据）、`patch/ios.patch`、`parity/manga_text.json`、`labels/user/`（两张用户图的 12 页标注）、`eval126/`、`evaluser/`、`py/`、`build.sh`。126 页真值和评测工具仍在 `JerreaderBuilds/2.6.0/eval`。改漫画识字规则前后都要在这里全量复测：门槛是 126 页整页召回不低于 90.2%、正文被判成非正文为 0、非正文显示不增加。目录别清（要保留的现场放 `.dev-gc-keep`）。
- **Android 玻璃**：库是 Kyant0 的 Backdrop（`io.github.kyant0:backdrop` 2.0.1，Apache-2.0），版本在 `gradle/libs.versions.toml` 的 `kyantBackdrop`，依赖写在 `shared/build.gradle.kts` 的 commonMain；2.0.2 要 Compose 1.13，工程升到 1.13 之前不要升。许可全文 `docs/licenses/Backdrop-Apache-2.0.txt`，README「许可与致谢」有一条，三处要一起留着。入口集中在 `shared/.../ui/JerreaderGlass.kt`（`JerreaderGlassScope`、`glassSource()`、`glassSurface()`、`scrollUnderBars()`、`GlassStyles`、`GlassLevel`），Android 实现 `JerreaderGlass.android.kt`；新界面用玻璃走这几个入口，不另写模糊。书籍阅读器（EPUB、PDF）的栏和卡不进玻璃背景层，只着色；设计规则见 DESIGN_2.0.md 第 11 节。
- **iOS 玻璃新入口**（都在 `JerreaderDesignSystem.swift` 末尾）：`JerreaderGlass.cardReadability`（卡内纸色衬底，默认 25%；DEBUG 可用 `--jerreader-glass-card-tint=<0…0.35>` 覆盖，对比截图用）、`JerreaderEdgeFade`、`jerreaderGlassCardSurface`、`jerreaderGlassListRow`、`jerreaderSheetListBackground`、`jerreaderBottomAccessory`（`tabViewBottomAccessory` 要 iOS 26.1）。标题放大过渡的总开关是 `ReaderNavigationTransition.isEnabled`（`ReaderChromeViews.swift` 末尾），和半高弹层冲突就改成 `false`。
- **玻璃截图测试**：iOS `JerreaderUITests/JerreaderGlassScreenshotUITests.swift`（类 `JerreaderGlassScreenshotUITests`，7 个用例：阅读器浅色／深色纸、卡不加衬底对比、书架浅／深含继续阅读条、学习今天加设置首页加 AI 大模型加用量页浅／深；附件名 `<light|dark>-…`，`keepAlways`），主要是出图（书架那个另断言“继续阅读”条出现），看图判断玻璃是否可读；导出目录用 `JerreaderBuilds/2.9.0/shots/ios-glass/`。安卓 `androidApp/src/androidTest/.../ui/GlassSurfacesScreenshotTest.kt`（`readerBarsAndCardsOverTheText`、`shelfLearningAndTabBar`），夹具 `androidApp/src/debug/.../ui/GlassFixtureActivity.kt`（只在 debug 清单里），截图存 `learning-ui/glass-<场景>-<light|dark>[-flat|-opaque].png`，另写 `glass-device.txt`（SDK 号）；两条都在 `scripts/android_device_validation.py` 的 `UI_CLASSES` 里。写玻璃相关的界面测试要注意：沉浸模式的栏 4 秒后自动收起，截图要先让栏出来再抓。
- **新增 2.9.0 测试类**：iOS `AIUsageTests`、`ReaderCardLanguageTests`；安卓 shared `AIUsageRulesTests`、`TranslationCardLanguagePolicyTests`、`JerreaderGlassTests`，App 单元 `AIUsageRecordingTest`（用脚本化传输走真实请求代码）、`AIUsageSummaryTest`、`DeepSeekBalanceServiceTest`、`DirectAIRequestsUsageTest`、`ComicCardLanguagesTest`、`MangaLanguageJudgementTest`，设备 `AIUsageMigrationTest`、`AIUsagePageTest`、`ReaderTitleNavigationTest`、`ReaderCardLanguagesTest`。
- **新 Swift 文件要登记进 `Jerreader.xcodeproj/project.pbxproj`**（App 目标、测试目标各自的 Sources），2.9.0 一共登记了 8 个源文件和 3 个测试文件；漏登记的话 host-test 能过、`build` 会失败。

## 双端 2.8.0（86）

2.8.0 用 Xcode 26.3 编译，iOS 26 上换成液态玻璃（Android 外观不变），并改了译文卡的签条、中日文两端对齐和日语注音的行高，见 [RELEASE_2.8.0_2026-12-08.md](releases/RELEASE_2.8.0_2026-12-08.md)，规格 [SPEC_2.8.0.md](specs/SPEC_2.8.0.md)，设计规则 [DESIGN_2.0.md](specs/DESIGN_2.0.md) 第 10 节。下面 2.7.0 及更早的说明仍然适用。

### 2.8.0 速查

- **玻璃入口**：都在 `App/JerreaderDesignSystem.swift` 末尾（`JerreaderGlass.isActive`、`.jerreaderGlass(in:)` 等），包在 `#if compiler(>=6.2)` 里，运行时再判 `#available(iOS 26, *)`。iOS 18 和 Xcode 16.2 编出的包走原来的纸面样式。整体退回旧外观：Info.plist 加 `UIDesignRequiresCompatibility = YES`。
- **学习页分段条不能用 `safeAreaBar`**：用了翻译页会多扣 52 pt、能滚，一屏测试挂。
- **译文卡正文**：iOS 是 `JerreaderParagraphText`（`Features/Learning/TranslateToolView.swift` 末尾，UITextView 包装，可选不可编辑，长按选任意一段）；中日文两端对齐、`lineBreakStrategy = []`，注音每行固定行高加注音带（`JerreaderParagraphLayout`）。界面测试里它是 `textViews`，不是 `staticTexts`。单测 `JerreaderTests/ParagraphTextLayoutTests.swift`。安卓是 `shared/.../ui/CardParagraphText.kt`（expect）和 `androidMain/.../CardParagraphText.android.kt`（TextView，`BREAK_STRATEGY_SIMPLE`，API 35+ 逐字对齐；Compose 1.12 的 `TextAlign.Justify` 只拉空格，中日文没用）；注音行高是 `JapaneseFuriganaText.kt` 的 `FuriganaLineHeightSpan`。中日文判定两端同一规则：CJK 字数不少于拉丁单词数。
- **签条**：iOS `EPUBReaderView.overlayHeader`（原文｜拖动条｜更多·关闭，窄卡：更多｜条｜关闭）、说明在 `captionParts`，进「更多」第一组；安卓 `TranslationCard.kt` 的 `cardCaptionParts`，测试 `TranslationCardCaptionTests`。拟声词卡不显示第几次查，两端一致。
- **APK 标记**：`scripts/package_release_apk.py` 多查 `InkDotSpan`、`FuriganaLineHeightSpan` 两个类名。
- **iOS 26 上写测试要注意**：标签栏往下滚后收成小圆钮、进下一页可能还收着（停在顶部往下拉不算，要真的往上滚才展开）；从一个半高弹层再开一个时，后开的同样高度盖住前一个，被盖住的那个不在无障碍树里；`Form` 的行要滚到屏幕上才有无障碍元素；`confirmationDialog` 变成从按钮弹出的玻璃小框。网页里：`caretRangeFromPoint` 在注音词的空白处可能返回整个文档，整页书写方向按 `<body>` 定。
- **调试版和发行版的外观**：`JerreaderApp` 里给学习页测试夹具用的 `preferredColorScheme` 只在带夹具参数时才挂；挂一个 `nil` 会让 iOS 26 上的「跟随系统」不跟系统变。

## 双端 2.7.0（84）

2.7.0 把学习页改成四个页签并把小说和漫画的内容带进学习（出处、词汇状态、再查反馈、复习卡用出处做正面、回到原文），同时优化 PDF 识字，见 [RELEASE_2.7.0_2026-12-07.md](releases/RELEASE_2.7.0_2026-12-07.md)，规格 [SPEC_2.7.0.md](specs/SPEC_2.7.0.md)（第 7 节优先）、设计稿 [LEARNING_DESIGN_2.7.0.md](specs/LEARNING_DESIGN_2.7.0.md)。下面 2.6.1 及更早的说明仍然适用。

### 2.7.0 速查

- **共用夹具**（`shared/parity/`）：`word_status.json`（词汇状态、到期、新词额度、复习组、再查反馈）、`word_encounter.json`（出处去重键、上限、最佳出处、归属、轮换）、`pdf_ocr_selection.json`（PDF 识字点按选行，23 例）。iOS 由 `scripts/test_parity_fixtures.swift`、`scripts/test_learning_features.swift` 和单元测试跑，安卓由 `ParityFixturesTest` 跑。
- **iOS 新文件**：数据 `Core/Models/WordEncounterRecord.swift`、`Data/Services/{WordEncounterStore,LearningStore,LearningMediaStore,ReaderEncounterWriter,WordEncounterBackfill}.swift`、规则 `Features/Learning/WordEncounterRules.swift`；界面 `Features/Learning/{LearningOverview,LearningTodayView,LearningReaderLink}.swift`（`LookupHistoryView.swift` 已删，历史并进词句本）；PDF 竖排 `Features/Reader/PDFVerticalColumnReader.swift`。`JerreaderSchemas.swift` 里 V2 冻结、V3 加 `WordEncounterRecord`。
- **iOS 新测试类**：`WordEncounterTests`、`LearningOverviewTests`、`PDFOCRSelectionParityTests`；界面测试 `JerreaderLearningUITests`（在 `JerreaderSelectionUITests.swift` 里）整组重写。启动参数 `--jerreader-learning-ui-open`、`--jerreader-fixture-shorter` 给界面测试用，学习页种子数据在 `LearningUIFixture.seed`。
- **安卓新文件**：共享 `shared/.../learning/{VocabularyStatus,WordEncounterRules,ReviewSessionRules}.kt`、`shared/.../pdf/{PdfOcrTextSelector,PdfVerticalColumnGeometry,PdfVerticalColumnReading,PdfVerticalOcrRepair}.kt`；App `learning/LearningMediaStore.kt`、`comic/ComicCrop.kt`、`ui/{LearningTodayScreen,LearningOverview,LearningNotebook,LearningNotebookModels,LearningReviewSession,LearningReaderLink}.kt`、`reader/{PdfOcrLines,PdfColumnLines,PdfVerticalOcrPage,PdfVerticalColumnReader,PreviousEncounterLine,PreviousEncounterRow}.kt`；Room `10.json`（`androidApp/schemas/`）。`WordReviewScreen.kt` 已删。`PdfVerticalColumnReader`（逐列重识）不再被调用，留作对照。
- **安卓新测试类**：主机测试 `ParityFixturesTest`（新增三份夹具）、`Sha256Test`、`PdfVerticalOcrRepairTest`、`PdfVerticalColumnTest`；单元测试 `EncounterRepositoryTest`、`ComicCropTest`、`LookupFeedbackTest`、`PreviousEncounterLineTest`、`PdfOcrLinesTest`、`PdfColumnLinesTest`、`LearningOverviewTest`、`LearningNotebookModelsTest`、`LearningReviewSessionLogicTest`；设备测试 `LearningMigrationTest`、`LearningBackupRoundTripTest`、`LearningUiParityTest`（界面，种子数据在 debug 源集的 `LearningUiFixtureSeed.kt`）、`PdfVerticalColumnEvalTest`。`EncounterRepositoryTest` 用的 `FakeLearningDao` 是 Proxy 实现，仓库以后加 DAO 调用要同步补它。
- **安卓设备测试范围**：`JERREADER_ANDROID_VALIDATION_SCOPE` 除 `full`、`ui`、`ruby` 外新增 `data`（只跑迁移和备份往返两个设备类）和 `pdf`（只跑竖排识字评测，4 项；另有一项录制 ML Kit 结果的 `@Ignore` 测试，手动跑）；`full` 已包含这两类。`safe_ios_validation.py` 的白名单同步加了 `data`、`pdf`。竖排评测的页面和精简真值在 `androidApp/src/androidTest/assets/pdf-eval/`（4 张灰度合成页，约 1.3 MB），打分门槛见 `PdfVerticalColumnEvalTest`。
- **PDF 评测资产**：iOS 的评测工具、合成页、真值和每轮结果，安卓的离线分析和录制数据，都在本机评测目录（不在仓库）；iOS 点按选行规则是从那里的评测副本移进 `PDFTextSelection.swift` 的。重做评测要重新合成页面（自写日文段落，不用受版权保护的书）。
- **改学习数据结构时**：iOS 要改 `JerreaderSchemas.swift`（新版本、冻结旧版）并加迁移测试；安卓要升 Room 版本、写 `MIGRATION_x_y`、导出 schema，再补 `LearningMigrationTest`；两端的备份（`LibraryBackupService`）和 `FakeLearningDao` 一起改。

### 2.6.1（83）

2.6.1 给书籍阅读器的翻译卡片补上「原文 → 注音／修订」（2.6.0 只做在漫画卡上），竖排窄卡的「原文」改放「更多」，见 [RELEASE_2.6.1_2026-12-05.md](releases/RELEASE_2.6.1_2026-12-05.md)。下面 2.6.0 的说明仍然适用。

### 2.6.0（82）

2.6.0 在 2.5.0 的基础上加了截图成册与竖向条漫、整页文字块检测（漏识和画外误识）、原文修订和翻译卡片新视觉，见 [RELEASE_2.6.0_2026-12-05.md](releases/RELEASE_2.6.0_2026-12-05.md)。下面 2.5.0 的说明仍然适用。

### 2.5.0（81）

2.5.0 在 2.2.3 的基础上加了选区轮廓、漫画标点纠错、书架分板块、卡片菜单精简和漫画整页翻译，见 [RELEASE_2.5.0_2026-12-05.md](releases/RELEASE_2.5.0_2026-12-05.md)；2.2.x 的漫画翻译见 [SPEC_2.2.0.md](specs/SPEC_2.2.0.md) 与 [RELEASE_2.2.0_2026-11-30.md](releases/RELEASE_2.2.0_2026-11-30.md)、[2.2.1](releases/RELEASE_2.2.1_2026-12-01.md)、[2.2.2](releases/RELEASE_2.2.2_2026-12-02.md)、[2.2.3](releases/RELEASE_2.2.3_2026-12-03.md)。下面 2.1.0 的说明仍然适用。

## 2.1.0（75）

当前版本已经完成导入、书架、实际 EPUB 阅读、阅读内翻译和学习记录主流程：

- iOS 18+ SwiftUI 工程，同时支持 iPhone、iPad 和横屏。
- 2.0.0 起书架、阅读器、学习和设置统一使用「纸墨」设计规范（[DESIGN_2.0.md](specs/DESIGN_2.0.md)）：暖白纸面、墨色文字，强调色只用在主要操作、选中状态和进度上；底色 → 纸卡 → 浮起元素三级层次（浅色用染色阴影，深色改用描边）；按压、状态切换、选择、首次出现、主卡共用一套弹簧参数，两端数值相同，系统“减弱动态效果”（Android 为“移除动画”）打开时一律换成 0.18 秒交叉淡化。
- 2.0.1 起「设置 → 界面主题」分预览、外观模式（跟随系统 / 浅色 / 深色，不影响阅读页）、八种主题色（新增松石、赤陶、石墨）、背景光晕开关和阅读纸张入口五块；离开「设置」标签时导航栈收回首页。
- 2.1.0 起翻译卡片下面有 AI 按钮条（结构、读懂、指代、直译、查词、追问），直连 API 的四种格式和 ChatGPT 套餐改为流式输出；日文注音和它的汉字并成一整块选区；长按选中手指下那个字所在的词（iOS 由页面脚本事后改选区，Android 在原生层挪长按的落点）；短按日文时两端用同一套规则拼出整词，词典能把整词还原到词条。规则和实现位置见 [SPEC_2.1.0.md](specs/SPEC_2.1.0.md)。
- Readium Swift Toolkit 固定到上游提交 `3d8bcdc`（基于 3.8.0，包含切换 CSS 阅读偏好时清理已缓存 HTML 的修复）。
- `TranslationService`、`LexicalLookupService` 协议，以及暂时保留但不向界面开放的 `SpeechService` 内部边界。
- Apple Translation 系统翻译、AI 大模型（用自己的 Key 直连 Claude、ChatGPT、DeepSeek、通义千问、豆包、Kimi、智谱、MiniMax、Gemini 或自定义服务）、AI 套餐（2.0.0 起：用 ChatGPT 账号登录后走订阅额度的“ChatGPT 套餐（实验）”，以及说明 Claude Max / Ultra 附带 API 额度用法的“Claude 套餐额度”；实现见 [架构说明](ARCHITECTURE.md) 的「2.0.0 AI 套餐与「纸墨」界面」一节）、AI 代理（经自建 HTTPS 后端转发）、翻译缓存、失败重试与备用服务、中文维基词典真实查词和 iOS 系统词典后备。
- “学习 → 翻译”采用独立的翻译工作台：原文可自动识别或手动选择中文、英语、日语，译文可选择中/英/日，支持词语与句子模式，并可在当前页面单独选择 Apple 系统翻译、AI 大模型或 AI 代理；这些选择不会暗中改动阅读器的全局翻译设置。
- 语音、听书、发音按钮和语速设置仍统一关闭；唯一例外是单词复习卡对日语词提供"朗读单词"和"朗读原句·跟读"（iOS 由 `SpeechFeatureAvailability.learningReviewIsEnabled` 单独打开）。底层实现由功能开关隔离，未删除或改动共用的选区、翻译和学习数据逻辑。
- 完整的离线回归测试和架构说明。
- 设置中的“备份中心”支持选择 iCloud Drive、“我的 iPhone”或其他文件提供商中的文件夹，并对该目录保存可跨启动解析的访问书签。书籍、阅读、学习和非敏感设置四类范围均可选择；自动和手动备份写入当前文件夹，并按保存天数、最多份数和总容量从最旧文件开始清理。重装后重新选择同一文件夹即可在列表中点“恢复”；每次手动恢复都会创建新的系统文件选择会话，并兼容 iCloud/File Provider 将未下载备份暂时报成动态通用文件类型的情况。文件选择阶段的兼容不会放宽恢复校验。目录授权、API Key、代理凭据和可再生翻译缓存不进入备份。
- 从“文件”、iCloud Drive、其他 App 的打开菜单或 AirDrop 导入 EPUB、PDF、DOCX 和 TXT；在书架里导入时可先选格式（全部、EPUB、PDF、Word、TXT），选定某种格式后系统文件选择器只能选这种格式；系统先交给Jerreader一个导入副本，Jerreader不原地打开或写回原文件；App 沙盒内的出版物副本也以只读权限交给 Readium，并在整个阅读会话及最终关闭后持续保持原修改时间。选中文档后会直接进入阅读页，已导入的重复文件会打开书架中的现有副本且不会再次读取源文件。
- 支持通过 Finder 或 Windows Apple Devices 将上述文件复制到 App 的文件共享目录。
- EPUB 和 PDF 由 Readium 校验并打开；DOCX 和 TXT 在本机转换为标准的可重排 EPUB 副本后再交给 Readium，原文件不会被修改。
- 将阅读副本和封面保存在 App 沙盒，并用 SwiftData 持久化书架。
- 重复文件、损坏文件、受保护文件和存储失败提示。
- 点击封面全屏进入 Readium Navigator。iPhone 保持逐屏阅读；iPad 与横屏由 Readium 按可用宽度自动选择单页或双页展开，超出当前版面的内容进入下一页。
- 书籍打开超过 25 秒会自动退出加载状态并显示“重新打开”，过期打开结果不会覆盖后续重试；书架的最近打开时间只按“刚刚 / 分钟 / 小时 / 天”显示，不再逐秒倒数。
- 逐屏模式禁止纵向漂移、回弹和缩放；左右边缘点按、横向轻扫和大尺寸底部按钮都只前进或后退一个屏幕页，不跳整章。
- 阅读设置包含字体、0.5 号步进的字号、行间距、段间距、左右边距、上下边距（2.0.1 起；和界面布局一样对所有书生效，默认 1 即 2.0.0 的留白）、预设/自定义背景、逐页/滚动模式、进度显示和日文版式；每本书可独立保存，App 设置也可统一指定新导入书籍的初始排版，并通过“一次应用”或持续同步开关应用到现有全部书籍。
- 阅读界面有「标准」「沉浸」两种布局，在 阅读设置 → 阅读界面 → 界面布局 切换，对所有书生效：标准时上下栏常驻，正文排在两栏之间；沉浸时正文全屏，上下栏默认收起，轻点正文上下的空白处呼出，4 秒后自动收起。
- 中文、英文、日文互译。日文书可在“原版 / 横排”之间切换：原版保留 EPUB 的横竖排与方向，横排则同时强制章节间与章节内都按从左向右逐页阅读。
- 按书保存并恢复完整 Readium Locator 与排版选项。
- 阅读器内的目录、全文搜索和书签集中在同一导航面板；EPUB 使用 Readium 全文搜索，PDF 搜索文字层，结果与书签均可直接跳转。
- 选中文本后可保存划线、批注和笔记，并可选择标记颜色。EPUB 使用独立 Readium Decoration，PDF 保存页码与归一化页内坐标；标记不会写回原书，可从阅读导航面板查看、跳转、编辑或删除。
- 按书统计进度与累计阅读时长；书架支持类似文件夹的分组、系列、标签、最近阅读、搜索、筛选和 SHA-256 重复文件检测。可编辑封面、书名、作者、语言、系列和标签，也可批量修改文件夹、系列、语言及标签。
- 阅读内翻译采用三层交互：短按正文可在“句子 / 段落”间选择，一次只识别并翻译所在句或所在段；长按初始选区智能补全单词或句子；继续拖动系统选区手柄后切换为精确模式，严格翻译用户最终框选的文字。设置默认开启“轻点翻译时禁用点按翻页”，同一次触摸不会同时翻译和翻页；滑动翻页始终保留，关闭轻点模式后左右点按翻页自动恢复，此时 EPUB 中轻点词语会直接打开语境查词并写入学习记录，轻点空白处仍切换阅读界面。
- 英文点句与长按扩句共用同一断句器；在系统语言分词上校正人名首字母、缩写、小数、引号和 EPUB 源文中的换行，避免把 `J. K. Rowling`、`U.S.` 或 `3.14` 误切。日文断句会修复 `「本当？」と彼は……`、`『危ない！』って彼女は……` 这类引号内终止符后的引用助词边界，同时不吞并真正独立的下一句。
- 智能选区稳定 170ms、精确选区稳定 280ms 后才发起请求；按“书籍章节＋规范化文本＋语言与服务配置”去重，同一内容正在翻译或已有结果时不重复请求。选区位置更新与翻译请求分离，拖动原生选区手柄不会因为 frame 抖动额外调用翻译服务。
- Apple 翻译引入分阶段 watchdog：未能启动的 `TranslationSession` 只自动重启一次；进入系统 session 后保留 180 秒语言准备预算，网络翻译为 30 秒。独立翻译页的附属词典查询另有 15 秒期限，失败可单独重试；超时后的迟到结果不会覆盖当前状态。阅读器成功与失败卡片都可手动“重新翻译”，同一段文本 5 秒内只允许一次手动重试，加载中不会并发重复请求。
- 翻译服务返回的空字符串、零宽字符或其他不可见 Unicode 不会再进入成功界面；旧缓存中的空白结果会被自动清除并重新请求，短暂故障仍可自动重试并切换已配置的备用服务。成功卡片使用确定性可见高度与内部滚动，不再由自适应分支偶发生成空白内容区。
- 段落译文框与完整原文选区保留安全距离，但框内只按实际译文高度展开，不再为段落模式强行填满上限而留下大片空白；较长译文达到舒适高度上限后才在卡内上下滚动。原版竖排时优先将卡片收窄到可读宽度并放到文字列左侧或右侧，不再固定挤在页底。
- 中/英/日文本优先自动识别，不只依赖 EPUB 语言元数据；Readium 页面保留可见 ruby 注音。选区链路不再监听触摸或改写 WebKit 的原生 Range：`rt/rp` 仅对命中和独立选择透明，长按由下方汉字基文接收，原生手柄始终归 Readium/WebKit 管理。语义层只读当前 DOM Range 并排除注音；对旧 WebKit 仍回传的纯 `rt` 选区，会映射回对应的汉字节点。可见高亮使用不接收触摸的 UIKit 透明层，不再依赖可能被 Readium 分栏位移的 DOM 矩形层。原生长按回调与点按翻译之间设有单调时间门，不会被松手后的尾随点按覆盖；如果某版 WebKit 没有回调原生选区，非阻断的 UIKit 长按观察器会只读按点处的 ruby 基文并降级高亮。跨多组 ruby、逆向拖选、换行、横排和竖排都使用同一套基文节点规则，注音不会进入翻译。竖排坐标会补偿 Readium 以负 `contentOffset` 表达的安全区位移，翻译覆盖层因此能使用真实汉字位置智能避让。
- 译文卡片可直接收藏；原文、译文、语言对和书籍位置保存到本机 SwiftData，可在“学习”页统一搜索或删除。
- 译文卡片的更多操作可请求“AI 句子结构分析”。App 重点分析句子主干、成分、从句/修饰关系、英语时态与语态、日语助词与活用等语法点；只发送当前句段和经过长度限制的邻近上下文，沿用用户已配置的 AI 大模型或 AI 代理。分析有独立缓存、输出校验和超时保护，不会修改正文。
- 对在屏幕或 PDF 页边界被截断的句段，可选择“扩展跨页句段”。原选区上下文不足时，EPUB 会按需读取当前 Readium 章节中的基文节点并排除 ruby 注音；PDF 使用前一页、当前页和后一页文字层。在本机恢复可确认的完整句段后才发起一次翻译请求，避免重复计费；没有可靠上下文时不会臆造内容。
- 长按选中一个完整的中、英、日文词语并完成翻译后，可从译文卡片“更多”直接加入生词本；App 会优先补充真实词典的基本形、假名、词性、活用和例句，联网词典不可用时才保留本次译文作为降级释义。
- 翻译与 AI 句子结构分析完成时的触感反馈可在设置中独立关闭，不影响书签、标签切换等其他系统反馈。
- 翻译请求保留书籍 ID、Readium Locator 和选区位置；关闭覆盖层后清理临时选区但不改变阅读位置。
- 重复请求和请求乱序有请求 ID 保护，较早结果不会覆盖新结果。
- 翻译结果只显示在临时覆盖层中，不写入 EPUB 正文或改变原书排版。
- 删除确认以及本地副本清理。
- “书架”、“学习”和“设置”三标签主界面；学习页按翻译、生词本、练习与工具、历史排列，词典查询合并在词语翻译中，资源下载集中在设置。
- 设置中的“操作指南”覆盖导入途径、只读打开、点句/点段、日文引号选区、主题与选区配色、全书排版同步、PDF/OCR、学习功能、备份恢复，以及 Apple 系统翻译、AI 大模型和 AI 代理的配置。
- 参考微信读书沉浸式交互原则的书架与阅读控制：正文优先、控件按需出现，支持最近查看、分类筛选以及按最近、书名、作者排序；不复制第三方品牌资源。
- 浅色、护眼、冷灰和深色阅读主题使用各自适配的临时选区填充；自定义背景可单独选择选区颜色，低对比组合会自动校正以保持可见。EPUB、PDF 文字层和 OCR 共用该视觉规则。
- 翻译的词语模式会为日语/英语自动补充词典形、读音、词性、释义和例句，并写入本机历史。
- 句子译成日文时，使用本机日语分词为汉字添加假名注音，不额外请求在线服务。
- 日语查词结果包含基本形、假名、词性、中文释义、常见活用说明和例句；配置 AI 后可继续请求带原句语境的深度语法解析，结果保存在本机词条中，避免重复消耗。
- 复制、收藏与取消收藏；语音相关操作在当前版本暂时隐藏。
- SwiftData 查词历史、重复词条合并、查询次数和最近查询时间。
- 生词本与历史搜索、单条删除，以及“清空历史但保留收藏”的数据规则。
- 覆盖重复查询、收藏保留和孤立记录清理的离线单元测试。
- 覆盖翻译缓存、Unicode 归一化、语言识别和文本长度限制的离线单元测试。
- 生词与译文收藏可导出 CSV、Markdown 或 Anki TSV；查词可选择仅查询，或查询后直接加入生词本。

词语翻译中的词典详情优先查询内置中日词典与已安装的英语扩展包，未命中时沿用中文维基词典 MediaWiki API 等既有后备服务。联网查询只发送用户输入的单词，可自动还原常见日语和英语词形；联网词典失败时可打开本机已安装的 iOS 系统词典。Mock 仅供无网络自动化测试使用。1.5.0 起，关闭轻点翻译后短按 EPUB 正文词语即可直接查词并写入学习记录（两端）；命中准确度、ruby 与竖排仍待设备正式验收，降级方案仍是阅读中长按翻译并加入生词本，或使用“学习 → 翻译 → 词语”。

默认的 Apple 阅读内翻译不需要 API Key。首次使用某个语言方向时，iOS 可能要求联网下载语言包；完成后可离线使用。个人使用时，也可在“设置 → AI 大模型”添加供应商并粘贴自己的 Key，由 App 直接调用该服务商；官方地址和常用模型自动填写，并提供只发送固定短句的连接测试。不同服务商的 Key 分开保存在本机（iOS 钥匙串、Android 加密存储），不写入书籍、日志或安装包。公开分发或共享密钥时仍建议用“AI 代理”接自建 HTTPS 后端，让服务商 Key 只留在服务器上。单次翻译上限为 2,000 个字符。

## 阅读与翻译

1. 在书架点击封面进入阅读器；再次打开会恢复上次位置。
2. 在设置中选择“句子”或“段落”后，点击正文直接翻译所在句或所在段。默认开启“轻点翻译时禁用点按翻页”，此时用滑动或底部按钮翻页；关闭轻点模式、使用长按框选时，左右边缘点按翻页会恢复。也可单独关闭该保护开关，让轻点翻译与边缘点按翻页并用。
3. 长按单词会智能补全，长按句中多个词会优先补全句子；随后拖动系统选区手柄即进入精确模式，严格翻译最终框选内容。
4. 如系统提示下载语言包，请确认下载；译文默认在选区附近自动避让，拖动卡片顶部的短横条可手动移动，也可点星标收藏。
5. 2.9.0 起点顶栏的书名（旁边有小箭头）打开阅读导航，集中处理目录、全文搜索和书签；字体、字号、背景、间距、日文排版和翻译接入均从齿轮“阅读与翻译”设置中调整。

PDF 在 iPhone 上使用单页阅读，在 iPad/横屏由 Readium 自动适配单页或双页。开启点句翻译后，轻点带文字层的句子会直接提取并翻译；点按容差固定为屏幕 16pt 并按当前缩放/旋转换算为 PDF 页坐标。双栏论文可在阅读设置中按书开启“论文双栏模式”：文字层与 OCR 的自动点句/点段只在点击的左栏或右栏组装，横跨整页的标题、摘要和图注会退回普通识别。该开关不改变 PDFKit 原生长按及手柄选区。原生长按选区设有手势门，松手后的尾随 tap 不会清除选区；即使 Readium 的选区回调短暂缺失，翻译菜单也会读取 PDFKit 当前选区。没有可用文字层的扫描页会在本机用 Vision 按需 OCR，OCR 长按时间为 0.30 秒，识别结果按页缓存，并只把命中的句子交给当前翻译服务。文字层高亮保留 `PDFSelection`，OCR 高亮保留页内归一化框，缩放、滚动和旋转时统一用 PDFKit 官方坐标转换重算，不会漂移。OCR 断句会结合行距、段首缩进、分栏和竖排几何关系；日文优先保留汉字本文，不把小号假名注音当作正文。低清、倾斜、手写体或复杂多栏扫描件可能影响 OCR 与阅读顺序。支持的 Word 格式为 `.docx`；旧版 `.doc` 不会在 App 内解析。

### AI 大模型配置

1. 打开“设置 → AI 大模型”，点“添加供应商”。Claude、ChatGPT、DeepSeek 排在最前，其后是通义千问、豆包、Kimi、智谱、MiniMax、Gemini；列表里没有的服务用“自定义”添加。
2. 粘贴在该平台创建的 API Key，勾选要用的模型。官方请求地址和常用模型已经填好，也可以点“获取可用模型”，从账户返回的列表里选。
3. 点“测试连接”，通过后点“添加”。测试只发送固定短句，不发送书籍内容。
4. 在“设置 → 翻译与 AI”把翻译服务选为“AI 大模型”，或在“设置 → AI 大模型”点“用它翻译”。之后阅读中轻点句子或长按框选即可调用；以后用“换模型”在已添加的供应商和模型之间切换。
5. 每个模型可单独设置接口格式（OpenAI 兼容、OpenAI Responses、Claude 兼容；Gemini 原生只保留给已经在用它的模型）和思考强度（自动、关闭、低、中、高）。
6. 2.9.0 起各家的 token 用量记在本机（不进备份），“设置 → AI 大模型”顶部卡显示今天和本月，点进「用量」页；DeepSeek 另显示余额。记录规则见上面“2.9.0 速查”。

AI 大模型会把本次选中的文字、必要上下文和语言方向直接发送给所选服务商，并可能产生费用。App 不把 API Key 写入工程或安装包，但个人设备上的客户端密钥仍应视为可撤销凭据；建议设置平台用量上限并定期轮换。

**AI 套餐（2.0.0 起）**：“添加供应商”顶部切到“套餐”。

- **ChatGPT 套餐（实验）**：点“Continue with ChatGPT”，在 OpenAI 的页面登录后，翻译和语法解释走该 ChatGPT 账号的订阅额度，“设置 → AI 大模型”里出现“ChatGPT 套餐”一行，可以换模型、刷新模型列表、查看用量或退出登录。额度用完时请求停下并提示去 chatgpt.com 查看用量，不自动重试、不改用别的服务。登录凭据只存本机，不进备份，换设备或从备份恢复后要重新登录。协议细节（授权地址、PKCE、回环回调、刷新与撤销）见 [架构说明](ARCHITECTURE.md) 的「2.0.0 AI 套餐与「纸墨」界面」。测试只用 Mock，没有用真实账号登录过；OpenAI 还没公开说明移动端的这种登录，所以标为实验。
- **Claude 套餐额度**：只是说明页。Claude Max、Ultra 每月附带的 API 额度要在 Claude 控制台建 API Key，按普通 Claude 供应商添加。
- 编程套餐（Coding Plan、Token Plan 等）的条款只允许在编程工具里用，不接入，页面底部有一行说明。

### AI 代理协议

“AI 代理”是你自己部署的 HTTPS 中转服务：App 只把请求发给它，由它在服务端保存供应商 Key 并转发给任意 AI 供应商。在“设置 → 翻译与 AI”选择“AI 代理”后填写完整的 `https://` 地址，模型名称和代理访问凭据都可以不填。仓库里没有现成的代理服务端。

翻译和 AI 解析（句子结构分析、阅读透镜、语境查词）都用 `POST` 把 JSON 发到这个地址，iOS 和 Android 发的是同样的请求。已打出的 1.6.0 (68) 及更早的 Android 安装包还是旧格式：两类请求只用 `operation` 字段区分，不带 `context`，也不带下面两个 `X-Jerreader-` 请求头。

翻译请求：

```json
{
  "text": "选中的原文，最多 2,000 字符",
  "context": "可选：邻近上下文",
  "sourceLanguage": "ja",
  "targetLanguage": "zh-Hans",
  "model": "可选：设置里填的模型名称",
  "prompt": "由翻译提示词生成的指令"
}
```

解析请求：

```json
{
  "task": "explain",
  "analysisMode": "grammar",
  "text": "要解析的句段",
  "context": "可选：上下文，语境查词时附词典候选资料",
  "sourceLanguage": "ja",
  "responseLanguage": "zh-Hans",
  "model": "可选",
  "prompt": "由解析提示词生成的指令"
}
```

`analysisMode` 取 `comprehension`、`context_meaning`、`reference`、`grammar` 之一，对应阅读透镜的四种问法；普通的句子结构分析和语境查词是 `grammar`。代理看有没有 `"task": "explain"` 就能区分两类请求。

语言代码是 `zh-Hans`、`en`、`ja`。可选字段没有值时直接省略：Android 的翻译请求目前不带 `context`，iOS 解析请求的 `sourceLanguage` 也可能省略。`prompt` 已含完整指令，转给上游模型时可直接作系统提示词，`text` 和 `context` 作用户内容。

两端都带这些请求头：

- `X-Jerreader-Translation-Protocol: 1`。
- 填了代理访问凭据时，带 `Authorization: Bearer <凭据>`。
- 翻译请求另带 `X-Jerreader-Idempotency-Key`。同样的文字、上下文、语言方向和代理设置（地址、模型、提示词）得到同一个值，自动重试时也不变。代理应在短时间窗口内复用同一键处理中或已完成的结果，避免重复调用上游 AI。

成功时返回 2xx 和 JSON。翻译结果读 `translatedText`，没有再读 `translation`；解析结果依次读 `explanation`、`answer`、`translatedText`、`translation`。两类请求都回 `{"translatedText":"..."}` 最省事。

App 自己的处理还有两处不一样，不影响代理怎么写：

| | iOS | Android |
|---|---|---|
| 等待时间 | 翻译 30 秒，解析 60 秒 | 连接 20 秒，读取 45 秒 |
| 出错时 | 401/403 显示鉴权失败，400、404、405、415、422 按配置错误处理，其他状态码按暂时不可用处理 | 显示响应里的 `error`（字符串，或对象里的 `message`），没有时显示 HTTP 状态码 |

## 打开与运行

1. 安装 Xcode 26.3（iOS 26.2 SDK）。2.8.0 起发布包用它编译，iOS 26 上才有液态玻璃；部署目标仍是 iOS 18.0。Xcode 26 编译真机包也要装 iOS 平台组件（`xcodebuild -downloadPlatform iOS`），否则直接报 “iOS 26.2 is not installed”。玻璃代码包在 `#if compiler(>=6.2)` 里，Xcode 16.2 仍能编译和测试，只是没有玻璃。
2. 用 Xcode 打开 `Jerreader.xcodeproj`。
3. 等待 Swift Package Manager 获取项目锁定的 Readium 提交 `3d8bcdc`。
4. 本机默认只做 generic iOS device 未签名构建，不启动模拟器。无论手动构建还是交给 AI 编程助手，都要从仓库根目录使用保护脚本：

```sh
scripts/safe_xcodebuild.sh build
```

若当前 Developer 目录只有 Command Line Tools，先把 `DEVELOPER_DIR` 指向完整 Xcode 的 `Contents/Developer`。构建失败后先定位错误，不连续重跑。模拟器测试需要用户在当前任务明确授权；授权后再按 [构建保护规则](../AGENTS.md) 设置单一设备 UDID，通过保护脚本的 `test` 或 `ui-test` 模式执行。

日常先运行 `scripts/safe_xcodebuild.sh doctor` 与 `host-test`，检查资源并完成五组无需模拟器的生产 Swift 回归。保护入口默认单 job、运行中监测内存与磁盘（负载和温控只记录），模拟器编译与运行分阶段执行，详见 [iOS 低负载验证](IOS_SAFE_TESTING.md)。主机回归及 generic 构建不等同于 iOS 单元/UI 测试通过。

2026-11-13 起系统负载和温控降频只记录，不再排队或中止任务（此前是 150 的负载排队门槛）；其他构建运行时仍然等待，再逐个执行。iOS 与 Android 打包共用排队锁，编译固定单 job / 单 worker；Android 入口为 `scripts/safe_android_build.sh`。内存、磁盘、显示异常及模拟器授权保护继续生效。打 IPA 可以用 `scripts/background_build.py submit` 放到登录会话之外运行，系统把会话踢回登录界面时任务不会中断。

Android 构建和打包见 [构建与交付](android/BUILD_AND_PACKAGE.md)。1.7.0 的改动、实测结果和没验证的部分见 [1.7.0 维护记录](releases/RELEASE_1.7.0_2026-11-17.md)，只有 Android 的 1.7.1 见 [1.7.1 维护记录](releases/RELEASE_1.7.1_2026-11-18.md)，1.4.0 的界面验收见 [1.4.0 界面验收](archive/UI_PARITY_1.4.0.md)；新能力方案见 [新功能开发方向](archive/FEATURE_DIRECTIONS.md)。

项目本身不包含 API Key。测试使用 Mock、注入式 HTTP Client 和本地夹具，不依赖外网。2026-11-17 的 1.7.0：iOS XCTest 275 项通过、3 项跳过（要外部真实书籍）、0 失败；UI 测试 16 项通过、11 项跳过（10 项要真实注音 EPUB，1 项是 iPad 专用）。Android 共享层测试 88 项、App 单元测试 95 项全过，模拟器设备测试 49 项（回归 37、界面 12）全过，Release 包在模拟器上能安装、启动并打开 EPUB 和 PDF。2026-11-18 的 Android 1.7.1：共享层测试 88 项（没有改动，沿用上一轮结果）、App 单元测试 95 项全过，模拟器设备测试 50 项（回归 38、界面 12）全过，Release 包冒烟通过；iOS 没有改动，没有重新验证。运行记录和边界见 [1.7.0 维护记录](releases/RELEASE_1.7.0_2026-11-17.md)、[1.7.1 维护记录](releases/RELEASE_1.7.1_2026-11-18.md)，1.4.1 的见 [1.4.1 维护记录](releases/HOTFIX_1.4.1_2026-10-17.md)。真实系统语言包下载、真机和个人证书重签等仍按维护计划单独验收。

## 目录

```text
Jerreader/
  App/              应用入口与基础界面
  Core/Models/      领域模型
  Core/Services/    可替换服务协议
  Data/Services/    Readium 打开、Apple 翻译、真实词典、缓存、Mock 与本地存储
  Features/Library/ 本地书架与导入界面
  Features/Learning/今天、词句本、练习、翻译、词典详情、复习与导出界面
  Features/Reader/  Readium 阅读器、进度、目录、搜索、书签、设置与翻译覆盖层
  Resources/        资源目录
JerreaderTests/    单元测试
docs/               架构和开发说明
```

完整范围与验收标准见 [`docs/PRD.md`](PRD.md)。
