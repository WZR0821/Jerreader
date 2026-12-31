# Jerreader 2.8.0 规格草案：iOS 液态玻璃

状态：**草案，待拍板**（2026-12-07）。第 7 节列出要用户决定的事，定下来之前不动代码。

## 1. 目标与原则

把 iOS 26 的液态玻璃（Liquid Glass）做进 iOS 端，同时保住三件事：iOS 18 上的外观和行为不变；“纸与墨”的阅读体验不变；一屏页面仍然刚好一屏。

一条总规则：**纸归内容，玻璃归控件。**

- 正文、卡片、列表、译文卡这些承载内容的表面继续用纸面（`paper` / `raisedPaper`），不上玻璃。
- 浮在内容上方的导航和控制层换成玻璃：标签栏、导航栏按钮、半高弹层、菜单、阅读器的栏和按钮、提示条。
- 强调色着色的玻璃每屏最多一个，留给主操作（阅读器里是“轻点翻译”开关）。这和 DESIGN_2.0 的“每屏一个实心强调按钮”是同一条规矩。

这条规则和苹果的规范一致：玻璃只用于导航和控制层，内容层不用；不做玻璃叠玻璃；Regular 和 Clear 两种玻璃不混用（本版只用 Regular）；着色只给主要操作。

## 2. 现状（2026-12-07 核对）

### 2.1 工具链

- 开发机是 Intel Mac，macOS 15.8.3。写这份草案时只装了 Xcode 16.2（iOS 18.2 SDK、iOS 18.2 模拟器）。液态玻璃的接口全部要 iOS 26 SDK。
- **2026-12-07 已完成第 0 步**：Xcode 26.3（17C529，Swift 6.2.4，iOS 26.2 SDK）与 16.2 并存（靠 `DEVELOPER_DIR` 切换）。系统共用的 CoreSimulator 从 993.7 升到 1051.17.8，16.2 仍能列出 iOS 18.2 运行时和全部设备；两套工具链都能编译同一段带 `#if compiler(>=6.2)` 和 `#available(iOS 26, *)` 的玻璃示例代码。iOS 26 模拟器运行时还没装，模拟器还没实际启动过。
- 这台机器在 Sequoia 上能装的最高版本是 **Xcode 26.3**（2026-02-26 发布，带 iOS 26.2 SDK，要下载 Universal 版）。26.4 起要 macOS Tahoe，Xcode 27 只支持 Apple silicon。所以 iOS 26.2 SDK 是这台机器的上限，够用：本规格用到的接口都在 26.0–26.1。
- 构建脚本不写死 Xcode 路径，靠 `DEVELOPER_DIR` 切换，两个 Xcode 可以并存，别的项目继续用 16.2。
- Readium 钉在 2026-04-21 的一个提交上（3.8.0 之后 22 个提交，3.11.0 之前 28 个），已含 3.5.0 针对 iOS 26 安全区的调整。它在 Xcode 26.3 下能否直接编过，没验证。

### 2.2 真机

- 用户手机是 iPhone 15 Pro Max（430×932），iOS 27.3 测试版，应用装在 LiveContainer 里。
- LiveContainer 有“Spoof SDK Version”选项（新装应用默认开），让系统库按客体应用自己链接的 SDK 版本工作。推断：用 iOS 26 SDK 编出的 Jerreader 在 LiveContainer 里会显示液态玻璃。**没有任何来源直接证实，必须上手机看。** 这是整个方案的第一个关卡。

### 2.3 iOS 界面构成

| 部分 | 现在怎么画 | 换 SDK 后 |
|---|---|---|
| 标签栏（书架、学习、设置） | 系统 `TabView`，另加 `.toolbarBackground(canvas, for: .tabBar)` | 自动变悬浮玻璃；自定义背景要去掉 |
| 各页导航栏、工具栏按钮 | 系统 `NavigationStack`，没有 `UIBarAppearance` 定制 | 自动 |
| 弹层（约 40 个 sheet，17 处设了半高） | 系统 sheet，没设 `presentationBackground` | 半高时自动变内缩的玻璃面板；内容里的整页底色可能把玻璃盖住 |
| 菜单、提示框、确认对话框、开关、系统搜索框 | 系统控件 | 自动 |
| 学习页顶部的四项分段条 | 自绘胶囊条加发丝线 | 不会变，要手工改 |
| 阅读器顶栏、底栏 | 自绘 `ReaderBarSurface`：`Material.bar` 上叠 78% 页面色，加发丝线 | 不会变，要手工改 |
| 阅读器按钮（栏图标、翻页键、轻点翻译开关） | 三个自定义 `ButtonStyle` | 不会变，要手工改 |
| 提示条（AI 提示、漫画状态、正在识字） | 纸色胶囊加描边和阴影 | 不会变，要手工改 |
| 译文卡、查词卡、漫画面板 | 纸色卡片，圆角 20，浅色带阴影 | 属于内容，本版不改 |

全仓库没有 `glassEffect`、没有 `#available(iOS 26)`、没有 `UIDesignRequiresCompatibility`。部署目标是 iOS 18.0，Swift 6.0，严格并发。

### 2.4 Android

阅读器栏是 92% 页面色的纯色，没有模糊库，minSdk 24。DESIGN_2.0 规定两端逐项一致。

## 3. 范围

### 3.1 做

1. 换用 Xcode 26.3 编译，部署目标仍是 iOS 18.0。
2. 系统部件的收尾：去掉会挡住玻璃的自定义背景，修好因栏变化移位的布局。
3. 阅读器控制层玻璃化：栏、按钮、提示条。EPUB、PDF、漫画共用同一套栏，一起生效。
4. 学习页顶部分段条改成玻璃条。
5. 所有玻璃代码走 `#available(iOS 26, *)`，iOS 18 上保持现在的画法。
6. Android 出同版本号的包，外观不改（见第 7 节第 3 项）。

### 3.2 不做（留给以后，见第 8 节）

译文卡和查词卡的玻璃化、玻璃形变动画、标签栏上方的“继续阅读”条、Android 的玻璃近似。

## 4. 分步实施

每一步结束都有一个能看的结果，前一步没过不进下一步。

### 第 0 步：装 Xcode 26.3（要用户动手）

- 用户用自己的 Apple 账号从苹果开发者网站下载 Xcode 26.3 Universal 版，解压后与 16.2 并排放，改名以区分。
- 首次启动任务要管理员密码，由用户运行。
- 装完核对：16.2 和 iOS 18.2 模拟器仍然能用（`simctl list runtimes`）；两个 Xcode 各自能编一个最小文件。
- 不改 `xcode-select`，不动别的项目。

### 第 1 步：探路（关卡）

代码一行不改，只换编译器。

- 用 26.3 走 `safe_xcodebuild.sh build`。只修编译不过的地方（Swift 6.2 编译器的新诊断、Readium）。
- 打一个未签名的样张包放到 LC 页，请用户装上看三件事并截图：标签栏是不是悬浮玻璃；半高弹层是不是玻璃；阅读、翻译、漫画这几条主路径能不能正常用。
- 关卡判断：
  - 手机上出现玻璃：继续第 2 步。
  - 没出现：先核对 LiveContainer 的 Spoof SDK Version 设置；仍然没有就停下来汇报，方案要重定。
- 同一步里（需用户同意装模拟器运行时，约 10 GB）：装 iOS 26.2 Universal 运行时，建一台 iPhone 16 Pro Max，用一个几十行的探针应用看 Intel 核显能不能把玻璃渲染出来。结果决定第 4 步靠模拟器截图还是靠真机截图。

### 第 2 步：系统部件收尾

- `ContentView.swift` 的 `jerreaderTabSurface`：iOS 26 上不再设标签栏背景。
- 一屏页面（翻译页、设置首页、学习的“今天”）：悬浮标签栏的高度和安全区变了，按 932、874、852 三种高度重新对到刚好一屏。`OneScreenLayout.swift` 靠 UIKit 导航控制器恢复大标题，要在 iOS 26 上重新验证。
- 17 处半高弹层逐个看：内容里有整页不透明底色的，在 iOS 26 上让出来，让玻璃透出；拉到全高时系统会自己变不透明。
- 书架的 `.searchable`：iOS 26 上搜索框的位置可能变，按实际结果决定是否指定位置。
- 9 处确认对话框：iOS 26 上从触发按钮处弹出，逐个看位置是否合理。
- 学习页顶部分段条：改用 `safeAreaBar(edge: .top)` 承载，底换成玻璃胶囊，去掉发丝线；选中项仍是强调色实心滑块（不做玻璃叠玻璃）。
- 书架页加 `tabBarMinimizeBehavior(.onScrollDown)`，往下滚时标签栏收起。一屏页面不滚动，不受影响。

### 第 3 步：阅读器控制层玻璃化

新建一个文件集中放玻璃相关的修饰符（暂名 `JerreaderGlass.swift`），可用性判断只写在这一处。其余代码调用 `jerreaderGlass(...)` 这类封装，iOS 18 上落回现在的画法。

- **栏的形态**：iOS 26 上不再画通栏底。控件按组浮在页面上，每组一块玻璃，同一条栏里的各组放进一个 `GlassEffectContainer`。
  - 顶部：左边一个关闭按钮（圆形玻璃），右边一组功能按钮（一个玻璃胶囊）。
  - 底部：翻页键和进度滑杆在一个玻璃胶囊里；“轻点翻译”开关单独一个圆，开启时用强调色着色的玻璃。
  - 进度滑杆的轨道和拇指保持实心填充，不叠玻璃。
- **两种布局**：标准布局照旧给正文留出栏的位置，留出的条带用页面色、不画发丝线；沉浸布局里栏盖在正文上，玻璃后面是文字。沉浸布局呼出和收起栏的动画沿用现在的 0.2 秒，不加回弹。
- **按钮**：三个阅读器 `ButtonStyle` 在 iOS 26 上改用 `.glassEffect(.regular.interactive(), in: .circle)`，点击区仍是 44 pt，无障碍标识和现有界面测试用的标识符不变。
- **提示条**：AI 提示、漫画状态、正在识字三种胶囊换成玻璃胶囊。
- **AI 小胶囊**：并进顶部那组按钮的容器。
- **栏透明度设置**：iOS 26 上玻璃自己适应背景，“顶部栏 / 底部栏透明度”两个滑杆在 iOS 26 上隐藏，存的值保留给 iOS 18。
- **不改的**：译文卡、查词卡、漫画修订面板、列表和卡片；两处很小的 `thinMaterial` 标签。

### 第 4 步：验证

- **iOS 18.2 模拟器**（用 26.3 编出的包）：现有单元测试和界面测试全部照跑，要求和 2.7.0 一样的结果。这是“iOS 18 上不变”的证据。
- **iOS 26.2 模拟器**（如果第 1 步证明能渲染）：
  - 修改受影响的断言：一屏测试里“末元素到标签栏顶 12–24 pt”“设置页大标题高度不变”这几项按系统版本分开写期望值；17 处按 `app.tabBars`、`app.navigationBars` 找元素的地方确认还能找到。
  - 新增一组只在 iOS 26 上跑的截图测试：三个标签页、一个半高弹层、阅读器标准和沉浸两种布局各配浅色、纸色、深色、提示条、PDF、漫画。截图逐张看。
- **真机**（用户手机，LiveContainer）：给一张核对清单，请用户截图。内容是四种阅读主题下玻璃控件后面的文字是否干扰阅读、三个一屏页面在 430×932 上是否刚好一屏、打开“降低透明度”和“增强对比度”后是否正常、系统的液态玻璃“着色”选项下是否正常。
- **真书**：10 项注音 EPUB 界面测试在 iOS 26 运行时上跑一遍，重点看长按选词、编辑菜单、竖排。
- **Android**：版本号改动后的常规构建和设备回归。

模拟器的使用照仓库规则：每次先征得同意，走 `safe_xcodebuild.sh`，一次一个阶段，失败不自动重跑。

### 第 5 步：文档与发布

- DESIGN_2.0 加一节“iOS 26 的材质”：写入“纸归内容，玻璃归控件”、哪些部件用玻璃、Android 的处理。
- `docs/IOS_SAFE_TESTING.md`、README 的构建要求、`docs/MAINTENANCE.md` 改成 Xcode 26.3。
- 版本 2.8.0，build 从 85 起（样张包占 85，之后每出一个可分发的包加一）。

## 5. 退路

- **保留用 Xcode 16.2 编译的能力**：玻璃代码外面再包一层 `#if compiler(>=6.2)`。Xcode 26 或它的模拟器在这台 Intel 机器上出问题时，工程仍能用 16.2 编译和测试，只是没有玻璃。
- **一键回到旧外观**：Info.plist 的 `UIDesignRequiresCompatibility` 设为 YES，用 iOS 26 SDK 编的包会按旧样式显示，在 iOS 27 的手机上同样有效（苹果只在用 iOS 27 SDK 编译时才忽略它，这台机器装不了那个 SDK）。真机上发现难以马上修好的问题时用它出包。

## 6. 风险

| 风险 | 可能性 | 应对 |
|---|---|---|
| LiveContainer 里不显示玻璃 | 不清楚，没有先例可查 | 第 1 步先用样张包验证，过不了就停 |
| Intel 核显的 iOS 26 模拟器渲染不了玻璃，或拖垮显示驱动（这台机器有过会话被踢回登录界面的老问题） | 中。有同系统、同版本 Xcode 的 Intel Mac mini 跑通过 iOS 26.3 模拟器，但也有 Metal 崩溃的报告 | 第 1 步用小探针先试；不行就改为 iOS 18.2 模拟器做回归、真机截图看玻璃 |
| 悬浮标签栏让一屏页面溢出或留白 | 高，几乎肯定要重调 | 第 2 步专项处理，三种高度都测 |
| Swift 6.2 编译器报出新的并发错误，或 Readium 钉住的提交编不过 | 中 | 第 1 步只做这件事；Readium 必要时升到 3.11.0（多 28 个提交，要重跑真书测试） |
| Readium 的选区、编辑菜单在 iOS 26 运行时上行为变化 | 低到中 | 真书界面测试覆盖 |
| 沉浸布局下玻璃后面的文字干扰阅读 | 低，栏 4 秒后自动收起 | 真机四种主题核对；不行就给玻璃后面加页面色的渐隐 |
| 装新版 Xcode 后旧模拟器不可用 | 低，有过个例 | 第 0 步装完立即核对 |

## 7. 要用户决定的事

1. **装 Xcode 26.3。** 要用户自己登录苹果开发者网站下载，并运行一次需要密码的首次启动任务。Xcode 加 iOS 26.2 模拟器运行时合计约 20 GB（本机剩约 120 GB）。
2. **范围。** 建议按第 3 节：系统部件加阅读器控制层，译文卡先保持纸面。另一种选择是译文卡这一版就做成玻璃，工作量和可读性风险都更大。
3. **Android。** 建议外观不动，只同步版本号，并在 DESIGN_2.0 里写明“iOS 26 的系统材质”是两端一致规则的例外。另一种选择是用 Haze 2 做近似，但完整效果只有 Android 13 以上才有，还要把 compileSdk 升到 37.1。
4. **模拟器。** 是否同意装 iOS 26.2 运行时并在上面跑测试。不同意的话，玻璃外观只能靠真机截图核对。

## 8. 以后可以接着做的

- 译文卡、查词卡玻璃化：先在真机上看过这一版阅读页的效果再定。
- 形变动画：用 `glassEffectID` 让“轻点翻译”开关展开成提示条、栏按钮展开成菜单。
- “继续阅读”条：用 `tabViewBottomAccessory` 在标签栏上方放一条正在读的书和进度，点一下回到阅读页。这是新功能，要单独立项。
- Android 近似：Haze 2 的玻璃模块。

## 9. 接口速查（已对照苹果文档核实，均为 iOS 26.0+，另注明的除外）

- `glassEffect(_ glass: Glass = .regular, in shape: some Shape = DefaultGlassEffectShape())`，默认形状是胶囊。
- `Glass`：`.regular`、`.clear`、`.identity`，`.tint(_:)`，`.interactive(_:)`。
- `GlassEffectContainer(spacing:content:)`、`glassEffectID(_:in:)`、`glassEffectUnion(id:namespace:)`、`glassEffectTransition(_:)`（`.matchedGeometry`、`.materialize`）。
- `.buttonStyle(.glass)`、`.buttonStyle(.glassProminent)`；`GlassButtonStyle.init(_:)` 要 26.1。
- `safeAreaBar(edge:alignment:spacing:content:)`：自绘的栏用它才能带上滚动边缘效果。
- `scrollEdgeEffectStyle(_:for:)`（`.soft`、`.hard`）、`scrollEdgeEffectHidden(_:for:)`。
- `tabBarMinimizeBehavior(_:)`、`tabViewBottomAccessory(content:)`。
- `ToolbarSpacer`、`sharedBackgroundVisibility(_:)`。
- `ConcentricRectangle`、`.rect(corners: .concentric, isUniform:)`。讲座里写的 `.rect(corner: .containerConcentric)` 和正式接口不一致，不要照抄。
- UIKit：`UIGlassEffect(style:)` 放进 `UIVisualEffectView`，`UIGlassContainerEffect`，`UIButton.Configuration.glass()`。
- Info.plist：`UIDesignRequiresCompatibility`（布尔）。

没查到官方说法、要靠实测的：`toolbarBackground(_:for:)` 在 iOS 26 上是被忽略还是盖住玻璃；自绘的 `glassEffect` 是否完整响应“降低透明度”“增强对比度”和系统的“着色”选项。

## 10. 进度记录

- **2026-12-07 第 0 步完成**：见 2.1 节。
- **2026-12-07 第 1 步（探路）构建完成，等真机结果**：
  - Xcode 26 给真机编译也要先装 iOS 平台组件，否则 xcodebuild 直接报 “iOS 26.2 is not installed” 退出。经用户同意，用 `xcodebuild -downloadPlatform iOS -architectureVariant universal` 装了平台组件；Xcode 自己挑的是 iOS 26.3.1 运行时（23D8133，10.47 GB）。
  - 两端版本号改为 2.8.0（85），Android 只改号、没构建。界面代码一行没改。
  - 后台入口 Release 构建一次通过（日志 `20261207-214815-894bh3cm`，约 13 分钟，全量编译）。Swift 6.2 新报出 5 条源码警告，第 1 步不处理，留到第 2 步：`JerreaderDesignSystem.swift:155`、`EPUBReaderView.swift:2601`（闭包捕获非 Sendable 的元类型）、`ComicImportService.swift:179`（`close()` 已弃用）、`ComicPageTranslation.swift:681`（`default` 不会执行）、`EPUBReaderHost.swift:2581`（`Any?` 隐式转 `Any`）。依赖包没有警告。
  - 包：`dist/iOS/Jerreader-2.8.0-build85-20261207-220137-unsigned.ipa`，24,003,191 字节，SHA-256 `b807c3df…85f4`。Info.plist 里 `DTSDKName = iphoneos26.2`、`DTXcode = 2630`、`MinimumOSVersion = 18.0`，主程序只有 arm64，`LC_BUILD_VERSION` 为 minos 18.0 / sdk 26.2。
  - 已放上 LC 页（换下 2.6.1 (83)，留 2.7.0 (84) 作退路），经本机、局域网、Tailscale 三个地址下载回来哈希一致。
  - 真机结果（2026-12-07 晚，用户自己装、自己看）：在 LiveContainer 里显示新样式，**关卡通过**。
  - 没验证的：主路径各功能在 iOS 27 真机上是否正常（用户只回了样式）；iOS 26 模拟器没开过；没跑任何测试。

- **2026-12-07 第 2 步（系统部件收尾）**：
  - 摸底（没改代码，iOS 26.3 模拟器 `Jerreader QA iOS 26`，日志 `20261207-220910-_j6eylf5`）：10 项一屏和布局界面测试全过，翻译页、设置首页在四种高度下末行到标签栏仍是 16 pt、8 pt，和 iOS 18 一样，**一屏不用重调**。这台 Intel 机器的模拟器能画出新样式（悬浮标签栏、玻璃按钮组），之后的外观核对可以在模拟器上做。阅读器半高弹层自己铺了纸色底，盖住了玻璃。
  - 改动（只在 iOS 26 生效，入口都在 `JerreaderDesignSystem.swift` 末尾的 Liquid Glass 一节，`JerreaderGlass.isActive` 同时认 SDK、系统版本和 `UIDesignRequiresCompatibility`）：
    - 标签栏：iOS 26 上不再设背景；`TabView` 加 `tabBarMinimizeBehavior(.onScrollDown)`。
    - 学习页四项分段条：轨道换成玻璃，去掉下面的细线，选中项仍是强调色实心。**没有用 `safeAreaBar`**：第一版用了，翻译页的滚动区伸到条下面，`OneScreenPage` 的大标题补偿多扣 52 pt，页面能滚、末行离标签栏 68 pt（日志 `20261207-223838-ow7_rgnx`，6 项一屏测试挂）。改回放在页面上方。`JerreaderPillPicker` 新加 `glassTrack` 参数，只有这一处用。
    - 7 个半高弹层（阅读导航、划线与笔记、AI 解读、伴读、本章小结、AI 发送内容、AI 全文）的纸色底换成 `jerreaderSheetBackground()`，iOS 26 上让出系统玻璃。只设 `.large` 的 6 个和用系统列表的 AI 设置弹层没动。
    - 清掉 5 条新警告：弹跳动画的触发值加 `Sendable` 约束（调用处都是 Bool、Int）；`rawValue as Any`；去掉 Readium 已弃用的 `container.close()`（由释放时关闭）；去掉永远走不到的 `default`；语言名改用 `if let` 表达式。
    - 新界面测试 `testHalfHeightNavigationSheet`：打开半高的阅读导航并截图。
  - 截图核对：阅读导航半高时是内缩的玻璃面板，书页透过玻璃可见；学习页分段条是玻璃胶囊。
  - 复测（都用 Xcode 26.3 编译，同一组 11 项：一屏 6 项、学习 2 项、标签页外壳、阅读器两种布局、新加的半高弹层）：
    - iOS 26.3（`20261207-225153-6caer_51`）：11 过。翻译页、设置首页四种高度下末行到标签栏仍是 16 pt、8 pt。
    - iOS 18.2 iPhone 16 Pro Max（`20261207-230153-f2laidi9`）：11 过，末行间距同上；截图里仍是贴底通栏标签栏、纸色轨道分段条、纸色底的阅读导航，旧画法原样。
  - 还没做：9 个确认对话框大多挂在整页的列表或容器上，iOS 26 上从哪里弹出要截图核对，放到第 4 步的截图测试；单元测试和其余界面测试放到第 4 步整轮回归；第 2 步的改动没出包、没上真机。

- **2026-12-07 第 3 步（阅读器控制层）**：
  - 改动（只在 iOS 26 生效）：
    - 顶栏：不再画通栏底，拆成两个玻璃胶囊（左：关闭加书名和章节；右：目录、书签、AI 或整页翻译、Aa），放在一个 `GlassEffectContainer` 里。底栏：进度行、本章剩余时间、翻页键和轻点翻译开关合成一块圆角 26 的玻璃面板，左右各留 10 pt。iOS 18 仍是原来的通栏（`ReaderBarSurface`）。两种画法共用 `closeChromeButton`、`chromeTitle`、`chromeTrailingButtons`、`bottomChromeContent`。
    - 轻点翻译开关、书签开启时的强调色圆、进度滑杆的轨道和拇指仍是实心填充，不叠玻璃。
    - 书页上方的 5 种提示条（漫画状态、漫画识字、整页翻译进度、整页翻译失败、正在处理）和 AI 提示条换成玻璃胶囊；轻点翻译的悬浮指示换成可按的玻璃圆。
    - 阅读设置里「顶部栏透明度」「底部栏透明度」在 iOS 26 上隐藏，存的值保留给 iOS 18；那一组的说明文字随之去掉前半句。真书测试 `testRealBookExposesReaderCustomizationControls` 在 iOS 26 上改为断言两个滑杆不存在。
    - 公共写法：`jerreaderGlass(in:interactive:otherwise:)`（iOS 26 玻璃，否则照旧画）、`jerreaderGlassContainer(spacing:)`。
  - iOS 26.3（`20261207-233037-ljmr3ag7`）：阅读器两种布局、半高弹层、漫画整页翻译 4 项、截图成册 1 项、一屏 1 项，8 过。截图看过：标准布局两个胶囊和底部面板；沉浸布局里正文从玻璃后面虚化透出，按钮和书名清楚；漫画「翻译中… 停止」是玻璃胶囊。

- **2026-12-08 整夜（用户 12-07 23:5x 授权跑完全部、改三处、两端同步、回归、上 LC、发 GitHub）**：
  - 译文卡三处（两端）：
    - 签条改成「原文 ｜ 拖动条 ｜ 更多 关闭」；语言方向、来源、第几次查挪进「更多」最上面一组（不能点的信息行，方向写全称），读屏仍在拖动条处读整句（`translation-card-caption`）。窄于 256 的侧边卡：「更多 ｜ 条 ｜ 关闭」，原文在「更多」第一项。
    - 正文两端对齐：iOS 新 `JerreaderParagraphText`（UITextView，不可编辑、可选），中日文（汉字假名不少于英文单词数）`.justified`＋`lineBreakStrategy = []`；英文左对齐。用户中途强调“长按选中部分文字绝对不能删”：UITextView 长按选词、带拷贝／查询／翻译菜单，新界面测试 `testCardTextSelectsPartOfItself` 守着。流式圆点改成叠在文末透明占位上的小视图，用 Core Animation 闪。原文区正文也换成它。
    - 日语注音：每行固定高度＝字行高＋注音带（注音字高＋2），多出的高度在字上方，第一行也有；`JapaneseFuriganaText` 改为包一层 `JerreaderParagraphText`，翻译工具里的注音一起改。
    - 单测 `ParagraphTextLayoutTests`（5 项：中文每行到右边、两行段落首行满、英文不对齐和判定、注音行距一致且不小于字行加注音带、流式圆点在文末），带排版截图；iOS 26.3 上 5 过（`20261208-001933…`）。
    - 界面测试：`assertCaptionFitsTheHeader` 改按新签条检查；新加「更多」顶部说明检查、`testCardTextSelectsPartOfItself`、`testBarsOverEachReadingTheme`（三种主题×两种布局截图）、书籍删除确认框截图（iOS 26 上确认框的位置）。查译文的 5 处改成在 textViews 里找。
    - 书架的提示条也换成玻璃（和阅读器的提示条同一个胶囊）。
    - Android 外观不动；三处由 Sonnet worker 同步（Compose 1.12 的 `TextAlign.Justify` 只拉宽空格，排不了中日文，改用 TextView，Android 15 起逐字两端对齐）。
  - 两端版本号改为 2.8.0（86）。
  - 先在 iOS 26.3 上跑译文卡相关 8 项：6 过，2 项是新测试自己的问题（等栏自动收起、取了只在诊断模式才有的元素），改后重跑 2 过（`20261208-004019-w0mrvg9i`）。截图看过：签条、「更多」顶部两行说明、侧边卡、原文区两端对齐、长按选中「翻译」两字并弹出编辑菜单、三种主题下的玻璃栏。
  - iOS 26.3 整轮单元测试 504 项挂 2 项，都是 iOS 26 网页引擎的行为变了（`20261208-010344-id8bfkp8`）。在 iOS 26 模拟器上跑一个临时诊断测试查明（`20261208-075224-70nfle82`，诊断测试已删）：
    - 长按选词保护 `testLongPressWordGuardSelectsTheWordUnderTheFinger` 的 room／roomReading（按在注音比汉字长留出的空白里）：iOS 26 的 `caretRangeFromPoint` 在那里返回整个文档（`#document@0`），`elementFromPoint` 返回段落，都指不到那个 ruby，保护于是不动（`kept:は`）。Mac 上 Safari 27.2 的引擎返回 ruby 里的文字，没这个问题。改法：两条线索都找不到 ruby 时，在命中的块里按位置找盒子盖住这一点的 ruby（跨行方向放宽一行，按在注音上也算），后面照旧取最近的汉字。在 Mac 上把 `caretRangeFromPoint`／`elementFromPoint` 换成 iOS 26 的返回值模拟：改前 `kept:は`，改后 `moved:玄人`，横竖排都对。
    - 外部注音书 `testExternalRubyEPUBRecoversBaseSelectionInHorizontalAndVerticalModes` 的竖排一半读回 `horizontal-tb`：测试只把 `<html>` 的内联 `!important` 改成竖排，而横排策略把 `<html>`、`<body>` 都钉成横排；iOS 26 的引擎按 `<body>` 的书写方向定根元素（诊断页里 `<body>` 没设方向，`<html>` 的内联值照样生效）。改测试，两个一起改。App 自己切换时两处同时钉、同时放，不受影响。
  - 12-08 01:1x 起另一个项目（CyberWalnut）反复编译，安全入口停了两组；之后它的模拟器一直开着，安卓构建排满 3 小时没启动。07:5x 用户同意本轮带 `JERREADER_SESSION_ALLOW_EXTERNAL_ACTIVITY=1` 和它并存。
  - 安卓 Release 构建 08:13 过（`20261208-080015-adtptcnl`）：shared 222 项、App 单元 479 项、lint（调试版和发行版）全过。
  - 安卓设备：回归 80、界面 29＋Release 冒烟、注音选区和真书注音各 1，全过（08:13–08:54）。截图核对了签条、窄卡、「更多」说明、中文两端对齐、原文注音带。
  - iOS 整轮（09:04–12:00，iOS 26.3 和 18.2 各一轮）：单元 504 两边全过；界面 75 项，18.2 上 74 过 1 跳过，26.3 上挂 3 项，都是 iOS 26 的新行为：标签栏往下滚后收小且下一页仍收着（测试先往下滚再滚回来展开）、半高弹层叠放时下面那层不在无障碍树里且表单行懒加载（测试改到编辑器关掉后查面板、先拖再找删除按钮）、外观「跟随系统」不跟（调试版独有的 `preferredColorScheme(nil)`，改为只在夹具里挂，iOS 26 上重跑通过，发行版不受影响）。三项改后在 iOS 26 上重跑都过，改过的两项在 18.2 上也重跑过。
  - 收尾：主机回归重跑过；Release 构建和未签名 IPA（`Jerreader-2.8.0-build86-20261208-122909-unsigned.ipa`，SHA `5ece6688…`，iOS 26.2 SDK）；Release APK（`…20261208-104424-release.apk`，SHA `0fa9cb28…`，签名同 2.7.0）。IPA 上 LC 页（2.8.0 (86)，下载回来哈希一致），两个包放进桌面安装包文件夹。

## 11. 主要来源

- 苹果：Adopting Liquid Glass、Applying Liquid Glass to custom views、Human Interface Guidelines 的 Materials、`UIDesignRequiresCompatibility` 文档、WWDC25 第 219、284、323、356 场。
- 苹果 Xcode 兼容表（developer.apple.com/support/xcode）、Xcode 26 发布说明。
- LiveContainer 3.4.0、3.5.0 发布说明。
- Readium swift-toolkit 的 README 和 CHANGELOG。
- Haze（chrisbanes/haze）文档。
