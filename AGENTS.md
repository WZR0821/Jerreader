# Jerreader 开发规则

- 开始改动前先阅读 `Jerreader_PRD_v1.0.md` 和 `docs/ARCHITECTURE.md`。
- 一次只实施用户明确指定的里程碑，不提前增加登录、云同步、支付、DRM 绕过或整本翻译。
- 漫画整页翻译（2.5.0 起，用户要求）：只发识字得到的文字、不发图片；每次开启都要用户确认（本页全部命中本机缓存时可直接显示）；只翻用户翻到的页，不预翻、不翻整本；结果只存应用自己的数据目录。
- EPUB 渲染使用 Readium，不自行重写排版引擎。
- 翻译和解释只能使用 Sheet、覆盖层或临时高亮，不得修改 EPUB 正文。
- UI 依赖服务协议，不直接依赖第三方响应结构。
- 真实在线服务必须有 Mock；测试不得依赖外网。
- 禁止提交 API Key、证书、个人 Team ID 或本机私有路径。
- 完成改动后运行可用的构建与测试；未实际运行的项目不得声称通过。
- 短按查词若受 Readium 限制，必须记录降级方案与未完成的正式验收目标。
- 两端共有的复习、原句练习、备份清理和阅读伴读规则以 `shared/parity/*.json` 为准：改规则先改用例，Android `ParityFixturesTest` 与 iOS `host-test` 的 `parity-fixtures` 都要通过。
- 书架中已导入的书籍文件是不可变输入：仅打开、阅读、翻页、选区、翻译和退出都不得改写文件内容或文件修改时间；阅读进度与最近阅读时间只能写入应用自己的数据库（iOS 为 SwiftData，Android 为 Room），不得写回书籍文件。凡修改导入、Readium 打开或阅读器关闭生命周期，必须保留并运行“内容不变＋修改时间不变”的回归测试。
- 品牌内部名、工程名、包名和应用内文案统一使用 `Jerreader`；仅简体中文系统桌面显示名使用“读鼠”。
- **3.0.0 起 iPad 要做也要验收**。新功能与界面覆盖 iPhone、iPad 和 Android 手机，iPad 按规格检查横竖屏、侧栏与窄窗口。

## 版本规则

- 双端版本保持同步。小版本修复递增末位（如 1.4.0 → 1.4.1）；大版本更新递增中间位并将末位归零（如 1.4.1 → 1.5.0）。每次可分发构建的内部 build / versionCode 同步递增。
- 内部 build / versionCode 必须大于本机任何一条线发过的包。`JerreaderUnified` 与本仓库共用 Android `applicationId`（`com.jerreader.android`），统一版已发到 versionCode 66；装过统一版的手机拒绝安装更小的 versionCode。所以 1.4.1 (60) 之后的下一个可分发构建直接用 67（即 1.5.0），之后逐次 +1。
- iOS bundle ID 自 2026-11-11 起为 `com.raydon.Jerreader`（此前为占位的 `com.example.Jerreader`）。换 ID 后手机上是另一个 App：旧书库用“备份 → 恢复”迁移；API Key 只存在旧 App 的钥匙串里，不进备份，需要重新填写。

## 构建保护规则（适用于所有 AI 代理）

- 这台 Mac 已多次在密集构建和模拟器运行期间触发 Intel 显示驱动的 `WindowServer` watchdog，并导致整个用户会话回到登录界面。这是 P0 级开发环境风险。
- 工程的 Debug 配置自 2.5.0 起用 `SWIFT_OPTIMIZATION_LEVEL = -O`（仍带 `DEBUG` 条件和可测试性）：漫画整页识字、擦字这类逐像素计算在 `-Onone` 下慢约 270 倍（同一页 59 秒对 0.22 秒），模拟器界面测试会超时。不要改回 `-Onone`；要单步调试时临时在本机改，别提交。
- 任何代理都不得直接调用 `xcodebuild`。iOS 构建和测试必须从仓库根目录通过 `scripts/safe_xcodebuild.sh` 执行。
- 日常小改先按 [分档验证说明](docs/FAST_VALIDATION.md) 预览影响范围，用主机选组或 Android 定向单测尽早复现问题。功能完成后补对应集成与设备验收，交付候选再核对正式清单。明确要求全量时保持全量。报告说明推迟项、缓存复用和未取证项目，快检不得代替设备或发布结论。
- 设备回归先按 `docs/FAST_VALIDATION.md` 用 `python3 -B scripts/device_regression.py android --smoke scan` 或 `ios --smoke scan` 预览合成短测。日常按功能合批，独立方法按历史用时分组。真实材料、前次超时和需保序的流程分别核对。选择短测不能取消原定验收。启动设备仍须本次明确同意、预告和唯一目标。使用 `--run` 只会转交既有安全入口。
- 独立私库只接收经过本地检查的构建快照。推送和试跑分别按本次授权执行。先核实免费计算额度和超额拦截，不能付费。测试通过不自动同步到公开仓库，明确发布前不改公库。
- 默认使用 `scripts/safe_xcodebuild.sh doctor` 预检、`host-test` 运行纯 Swift 离线逻辑回归；iOS 构建使用 `build` 或 `analyze`，generic iOS device、禁用签名、默认 4 个编译 job，不启动 Simulator。主机回归不能替代 iOS XCTest/UI 或书籍不可变正式验收。
- 每个验证阶段只允许一次构建尝试。失败后先阅读并定位错误；不得对同一命令自动重试、循环构建或通过更换 DerivedData 连续重跑。
- 只有用户在当前任务中明确同意模拟器/UI 验收后，才允许运行模拟器。当前改动无法用 generic build 验收时，代理必须先说明原因并征得用户同意。执行前必须告知用户，并显式设置 `JERREADER_ALLOW_SIMULATOR=1` 和唯一的 `JERREADER_SIMULATOR_DESTINATION`。
- 模拟器单元测试使用 `scripts/safe_xcodebuild.sh test`，默认排除 UI 测试、禁用并行测试且最多一个 destination。UI 测试只能通过 `scripts/safe_xcodebuild.sh ui-test` 单独运行。不得为了构建或单元测试主动打开 Simulator GUI。
- 任何 iOS 构建开始前必须验证当前仓库和 `Jerreader.xcodeproj/project.pbxproj`；目标文件不存在、Xcode Developer 目录无效或监测数据缺失时停止。启动前已有构建或内存暂不足时进入等待队列，不抢占其他项目。
- 用户于 2026-11-13 决定：**系统负载和温控降频只记录，不排队、不中止**，取代 2026-10-05 的 150 排队门槛和此前的温控中止。依据：两次有记录的 watchdog 崩溃都不在 CPU 吃满时发生（一次机器空闲），负载 200 以上的测试反而正常跑完，见 `docs/IOS_SAFE_TESTING.md`。内存、磁盘、阶段时限、显示异常和实际构建失败保护仍生效。模拟器阶段间的稳定等待（连续 30 秒负载不超过每逻辑核心 2.5，本机 20）最多 5 分钟，等不到就继续；明确授权要求不变。代理不得在入口之外另加“负载超过某值就停”的守护。
- 用户于 2026-12-06 决定：**一次构建内部并行编译；测试跑完后模拟器保留 5 分钟**。依据：12-05 一天的构建和测试合计约 14.7 小时，串行编译时负载只有 4–8，而每次模拟器开机都到 100–450 且没有出过事；同一天模拟器开机前后的等待合计 156 分钟，而相邻两轮测试的间隔全部不到 4 分钟。细节见 `docs/IOS_SAFE_TESTING.md`。
  - iOS 默认 `-jobs 4` 并恢复 Swift 批量编译；Android 默认 `--max-workers=4`、JVM 按 4 核、堆 4g。`JERREADER_BUILD_JOBS` 可设 1–8，设 1 退回原来的串行编译。构建之间仍然一次一个，Gradle 仍不留常驻 daemon、不开项目级并行。
  - `test` / `ui-test` 通过，或因测试失败、编译错误结束时，本次设备保留开机 5 分钟（`JERREADER_SIMULATOR_KEEP_SECONDS`，0–1800，0 为每轮关机）。期间同一台设备的下一轮测试直接复用，跳过开机和两段稳定等待；其他任何模式的任务开始前先把它关掉；到时没人用，由入口自己留下的后台助手关机。安全中止、超时、中断或内存不足时照旧立即关机。保留的设备只在已获同意的测试任务里复用，模拟器授权要求不变；代理不要自己另外去关它或开它。
- 不需要模拟器的 iOS 构建和 IPA 打包优先用 `scripts/background_build.py submit` 提交到登录会话之外运行（默认 Release 构建 + 未签名 IPA）：watchdog 结束登录会话时任务不会被杀，重新登录后用 `status` / `wait` / `collect` 取结果。它在源码副本里调用同一个 `scripts/safe_xcodebuild.sh`，共用主机锁，仍是一次尝试、不重试，不算绕开入口。模拟器/UI 测试和 Android 不走后台入口。
- iOS、主机回归和 Android 打包共用主机排队锁。Android 构建从仓库根目录使用 `scripts/safe_android_build.sh`，默认 4 个 worker、不开项目级并行、不留常驻 daemon；已有打包脚本也走此入口。排队默认每个等待点最多 1 小时，超时不启动该阶段，可用 `JERREADER_QUEUE_TIMEOUT_SECONDS` 在 1–43200 秒内调整；等待不是失败重试。
- 外部 Gradle daemon 只有在日志可确认最后状态为空闲时不阻挡；活跃或无法确认的进程继续等待。不得为抢占队列擅自停止其他项目。共享入口只能约束接入它的任务；运行中若外部又启动竞争构建，仍中止本次任务，不自动重试。
- 默认串行。不得并行执行两个构建，包括 iOS 与 Gradle、多个 DerivedData 或多代理构建。
- 2026-12-24 起，苹果设备 `test` 和 `ui-test` 一律禁止 `JERREADER_SESSION_ALLOW_EXTERNAL_ACTIVITY=1`。其他工程的苹果模拟器开着时，默认等它自行关闭。即使单跑也要核对全部苹果设备。
- 2026-12-27 用户确认读屏让出后，单条获准的设备测试可用 `JERREADER_ALLOW_MOJI_SIMULATOR=1`。只认墨记指定的 iPhone 17 Pro 或 Moji_API36（5590），同时只允许其中一台。默认关，不与读屏、配对或外部活动豁免叠加。读鼠只开一台，adb 指定 emulator-5580，不接管其他设备，监测和显示异常停用规则同读屏例外。
- 2026-12-25 用户确认读屏单次例外。仅为当前授权的 `test`、`ui-test` 或 `android-test` 命令临时设置 `JERREADER_ALLOW_SCREENREADER_SIMULATOR=1`，最多允许一台名称以 Screenreader 开头的外部苹果模拟器和可确认属于读屏的编译、测试。开关默认关，禁止与双端配对或外部活动豁免叠加。苹果测试可同时用下条纯编译开关。读鼠只开一台，先提交改动，每 5 秒复核全部设备，不得停止读屏的进程或设备。出现显示异常或整机崩溃立即停用例外并告知用户，恢复轮流规则，等用户决定后再验。
- 2026-12-24 01:58 用户确认另一项独立例外。单跑已获授权的苹果设备 `test` 或 `ui-test` 时可对单条命令设置 `JERREADER_ALLOW_EXTERNAL_COMPILE=1`，允许其他工程的 Swift 编译和明确的 Xcode `build`、`build-for-testing`。默认关闭，不与安卓配对或外部活动豁免叠加。外部设备测试、Gradle、模拟器仍拦截，开机前查全部苹果设备，运行时每 5 秒复查。只停自己的任务，其他安全保护不变。
- 2026-12-23 用户指定双端配对例外。提交代码后，两条命令各自临时设置 `JERREADER_PAIRED_DEVICES=1`，已打包的 Android 设备测试可与本仓库一次 iOS 编译、主机测试或单台 iPhone / iPad 测试并行。安卓只用 JerreaderQA_API35_20261007（emulator-5580、`JERREADER_ANDROID_GUEST_CORES=2`、无窗口 SwiftShader、关闭 Vulkan），苹果只用 Jerreader iPhone 15 Pro Max 或 Jerreader iPad Pro 11 M1，始终一次一台。其他工程的构建或模拟器要等，不能替它关。不得叠加外部活动豁免。手势、动画、性能用例单独跑。若并行更慢或超时就恢复串行，失败用例单独诊断一次，禁止自动重试。显示异常或重启立即停，本版不再配对并告知用户。详见 [安全验证说明](docs/IOS_SAFE_TESTING.md)。
- 不得执行 `simctl erase all`、`simctl delete all`、针对所有设备的 shutdown，也不得终止 `WindowServer`。如再次出现屏幕卡顿、黑屏或显示延迟，立即停止当前验证，不得继续重试。
- 保护脚本通过 `scripts/safe_ios_validation.py` 统一持锁、监测和清理；不得绕开入口直接运行内部编译命令。模拟器测试必须先编译一次，等待资源稳定后只启动指定设备，再执行 `test-without-building`；上一轮测试留下的同一台设备直接复用，不再开机和等待。安全中止不能作为抬高阈值或自动重试的理由。细节见 `docs/IOS_SAFE_TESTING.md`。
