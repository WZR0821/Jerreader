# 读鼠 Jerreader

> [!WARNING]
> **由于一些 BUG，3.0.0 版本已撤回，目前的安装包是 [3.0.0 RC2（97）](https://github.com/WZR0821/Jerreader/releases/latest)。**
>
> RC2 就是原来的 3.0.0（97），安装包没有换，已经装了的不用重装。正式版修好后发布。

> [!IMPORTANT]
> **本 APP 由 Jerry Wong 和 Claude 合作开发完成。**
>
> （最新版本的界面改版和复验由 GPT-6.3 Astra 完成）

Jerreader 是一款面向中、英、日文阅读与学习的 iOS / Android 电子书阅读器。它以原文阅读为主，查词、翻译和解释按需显示，不会把译文写进原书。

| 平台 | 当前版本 | 开发者 | 许可 |
|---|---|---|---|
| iOS 18+ · Android 7.0+（arm64） | 3.0.0 RC2（build 97） | Jerry Wong | [MIT](LICENSE) |

[下载](https://github.com/WZR0821/Jerreader/releases/latest) · [使用说明](docs/USER_GUIDE.md) · [更新日志](CHANGELOG.md) · [已知限制](docs/KNOWN_LIMITATIONS.md) · [全部文档](docs/README.md)

## 特色功能

- **点哪里，译哪里。** 轻点一句或一段，译文就出现在旁边的浮动窗口里。日文竖排和带注音的书也一样。关掉窗口，原文和阅读位置都不变。
- **原文和译文对得上。** 在译文窗口里展开原文，点一个词，译文里对应的部分会一起亮起。
- **漫画直接读。** 轻点气泡就能识字翻译，也可以整页翻译，把原文擦掉、排上译文。
- **纸质漫画和截图也能变成书。** 拍下来自动展平、去阴影；一批截图自动排序、裁掉状态栏，拼成一本或一条竖向条漫。
- **在书里学，回书里用。** 查过的词会记下出处。复习时看到的是当时那句话或那格漫画，点一下就回到书里。
- **书架和书桌。** 左右拖动书架挑书，正在读的那本摊在书桌上。五个主题都有浅色和深色。
- **不配 AI 也能用，配了更好用。** 自带的翻译和中日词典不需要 API Key，第一次用时下载语言包就行。接入自己的 AI 后，可以讲解句子、整理语法和出题。

## 主要功能

### 阅读

- 支持 EPUB、PDF、DOCX、TXT，以及 AZW3、MOBI、CBZ 漫画。导入的原文件不会被改动。
- 日文书可以保留原版竖排，也可以改成横排，注音照常显示。
- 字体、字号、行距、页边距和纸色都能调，可以逐页或滚动阅读，每本书分别记住。
- 有目录、全文搜索、书签、划线和批注。
- 书架支持分组、系列、标签、搜索和批量整理，封面和书名可以自己改。
- iPhone、iPad 和 Android 手机都能用，iPad 横竖屏单独适配。

### 翻译与查词

- 中、英、日互译，自动判断语言，认错了可以在译文窗口里改。
- 可以按句、按段点译，也可以长按选任意范围。跨页的句子能补全后再翻译。
- 译文窗口可以调大小和透明度，译文可以长按选取、复制和收藏。
- 内置中日词典离线可查，英语扩展词典可以另外下载。
- 扫描版 PDF 会在本机识字，再点句翻译。

### 漫画

- 日漫默认从右往左翻，每本书可以单独改方向。
- 识字默认在本机完成。认错的字可以改，没认出来的地方可以手动框选。
- 整页翻译会先告诉你要发送多少字、发给谁，确认后才翻。
- 台词可以连同那一格画面一起收藏。

### 学习

- **今天**：安排当天要复习的内容，也可以自己挑。
- **词句本**：词语、句子、语法和笔记放在一起，能按书、按熟悉程度筛选，也能看到一个词在哪些地方出现过。
- **练习**：原句挖空和 AI 出题，做错的可以加入今天的复习。
- 生词和译文可以导出为 CSV、Markdown 或 Anki TSV。

### AI（可选）

- 译文下面可以直接看句子结构、大意、指代和直译，也可以继续追问。
- 可以用 Claude、ChatGPT、DeepSeek、通义千问、豆包、Kimi、智谱 GLM、MiniMax、Gemini 的 API Key，也可以添加其他服务。
- 可以登录 ChatGPT 账号，使用 Plus、Pro 等套餐的额度（实验功能）。

### 备份

- 书籍、阅读进度、学习记录和设置可以自动备份到你选的文件夹，换手机或重装后能恢复。

每一项怎么用见 [使用说明](docs/USER_GUIDE.md)。

## 下载与安装

安装包在 [GitHub Releases](https://github.com/WZR0821/Jerreader/releases/latest)。

- **Android**：下载 APK 安装。需要 Android 7.0 及以上、64 位 ARM 处理器，可以覆盖安装旧版。
- **iOS / iPadOS**：下载 IPA，用自己的证书签名后安装，最低 iOS 18。1.5.1 及更早的版本是另一个 App，数据不会自动带过来。

升级前请先在设置里导出一份备份。

## 数据与隐私

- 书籍、阅读位置、批注和生词默认只存在设备上。
- 用到在线翻译、联网词典或 AI 时，选中的文字和必要的上下文会发给你选的服务商，可能产生费用。
- API Key 存在设备的安全存储里，不进备份。

详细说明见 [使用说明 · 数据与隐私](docs/USER_GUIDE.md#数据与隐私)。

## 更新记录

| 版本 | 日期 | 主要内容 |
|---|---|---|
| **3.0.0 RC2（97）** | 2026-12-30 | 首页换成书架和书桌，五个主题，译文窗可调大小，适配 iPad |
| 3.0.0 RC（94） | 2026-12-22 | 3.0.0 的第一个预览版 |
| 2.8.0（86） | 2026-12-08 | iOS 26 液态玻璃，译文卡精简，中日文两端对齐 |
| 2.7.0（84） | 2026-12-07 | 学习页改成四个页签，复习从书里来、回书里去 |
| 2.6.0–2.6.1（82–83） | 2026-12-05 至 12-06 | 漫画气泡漏识大幅减少，截图成册，竖向条漫 |
| 2.5.0（81） | 2026-12-05 | 漫画整页翻译，书架分书籍和漫画 |

更早的版本和每版的完整改动见 [更新日志](CHANGELOG.md)。

## 已知限制

- iOS 安装包未签名，要自己签名。Android 用的是测试证书，只有 arm64-v8a。
- 3.0.0 RC2 发布前只在模拟器上验收，没有在真机或 iOS 18 上跑过。
- 漫画识字会漏掉一些短字、手写字和淡色小字，画面里的招牌可能被当成台词。
- 合并多份备份时，请先恢复最完整的一份，再查词，否则部分出处可能跳不回原文。
- 在线词典和 AI 服务能不能用、怎么收费，由服务商决定。

完整清单见 [已知限制](docs/KNOWN_LIMITATIONS.md)。

## 开发与构建

iOS 是 SwiftUI + SwiftData 的原生工程；Android 用 Compose 和 Room，书库、翻译、查词和学习的 Kotlin 代码以及部分界面放在 `shared/` 模块。iOS 不链接 `shared/`，复习、备份清理、原句练习等规则由 `shared/parity/` 里的同一份对拍用例在两端分别测试。

需要 Xcode 26.3（iOS 26.2 SDK，部署目标 iOS 18.0）和 JDK 17。Xcode 16.2 也能编译，但 iOS 26 上没有液态玻璃。测试使用 Mock 或本地 Stub，不需要真实的 API Key。

```sh
scripts/safe_xcodebuild.sh doctor
scripts/safe_xcodebuild.sh host-test
scripts/safe_xcodebuild.sh build
scripts/safe_android_build.sh
```

iOS 只通过 `scripts/safe_xcodebuild.sh` 构建，默认是 generic iOS device、不签名、不启动模拟器；Android 走 `scripts/safe_android_build.sh`。两者共用排队锁、串行执行，失败后先查原因，不自动重跑。规则见 [AGENTS.md](AGENTS.md) 和 [iOS 低负载验证](docs/IOS_SAFE_TESTING.md)，打开工程的步骤见维护说明的 [打开与运行](docs/MAINTENANCE.md#打开与运行)。

更多说明：[架构](docs/ARCHITECTURE.md) · [Android 构建与交付](docs/android/BUILD_AND_PACKAGE.md) · [维护说明](docs/MAINTENANCE.md) · [产品需求文档](docs/PRD.md)

## 项目结构

| 目录 | 用途 |
|---|---|
| `Jerreader/` | iOS App：SwiftUI、SwiftData 与 Readium Swift Toolkit |
| `JerreaderTests/`、`JerreaderUITests/` | iOS 单元测试和界面测试 |
| `androidApp/` | Android App：Compose、Room 与 Readium Kotlin Toolkit |
| `shared/` | Android 用的 Kotlin 共用模块；`shared/parity/` 是两端共用的对拍用例，`shared/dictionaries/` 是内置中日词典 |
| `scripts/` | 构建、测试和打包脚本 |
| `docs/` | 使用说明、架构、各版记录和规格，见 [文档目录](docs/README.md) |

## 许可与致谢

Jerreader 自身的代码以 [MIT 许可证](LICENSE) 开源。下面的内容不在 MIT 范围内，仍按各自的许可使用：

- 内置中日词典：词条来自中文维基词典，经 Kaikki.org 提取，按 CC BY-SA 4.0 授权，见 [来源与许可](shared/dictionaries/ja-zh-NOTICE.txt)。
- 英语词典：取自 ECDICT，按 MIT 许可使用，见 [ECDICT 许可](docs/licenses/ECDICT-MIT.txt)。
- Readium Swift Toolkit 与 Readium Kotlin Toolkit：构建时作为依赖获取，不随仓库分发，按其自身的开源许可使用。
- Android 的液态玻璃近似效果（2.9.0）：用 Kyant0 的 [Backdrop](https://github.com/Kyant0/AndroidLiquidGlass)（`io.github.kyant0:backdrop`，Apache-2.0）做背景模糊、折射和边缘高光，构建时作为依赖获取，不随仓库分发，见 [Backdrop 许可](docs/licenses/Backdrop-Apache-2.0.txt)。
