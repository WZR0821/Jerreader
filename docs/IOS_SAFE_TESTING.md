# iOS 低负载验证

2026-12-14 新增[分档验证、报告与本地缓存](FAST_VALIDATION.md)。构建之间继续串行，模拟器授权和硬件保护保持不变。下文历史记录中的时间戳和目录以新版入口为准。

2026-11-13 更新：按用户要求，**系统负载和温控降频只记录，不再排队、不再中止任何任务**；新增后台运行入口 `scripts/background_build.py`，不用模拟器的构建和 IPA 打包不再随登录会话一起被结束。依据与边界见“2026-11-13 负载与温控不再拦截”。单任务串行、主机锁、外部构建检测、内存与磁盘保护、失败不重试都不变。

此前（2026-10-05）按用户要求取消固定 50 的负载中止规则，改为 150 的排队门槛 + 单任务串行；该门槛已于 2026-11-13 取消。下文带日期的小节是当时的记录，与本段冲突时以本段为准。

这台 Intel Mac 曾在“编译后立即启动 iOS 18.2 模拟器”时出现 134.94 的系统负载，并有 WindowServer watchdog 历史。降低并发、分开编译和运行能让机器保持可用；用户态监测拦不住显示驱动卡死，也不能用一次成功推算长期成功率。

## 2026-12-28 读屏 251 复验期间的单次配对

仅本轮读屏复验，用户允许读鼠的两台测试设备与指定读屏设备共存。每条获准命令同时传 `JERREADER_PAIRED_DEVICES=1` 和 `JERREADER_PAIRED_SCREENREADER_251=1`，默认关闭，复验结束即停用。旧的读屏单机开关仍不能与配对叠加。

- 只限 `test`、`ui-test`、`android-test`。保留两把锁，读鼠只用原两核 5580 和指定的 15 Pro Max 或 iPad Pro 11 M1 之一。每次监测核实设备名称与完整 ID。外部仅限 Screenreader QA 251 New（510EFF90…）。读鼠不会获取、清理其设备或进程。
- 只识别可确认来源的读屏工作，最多一个读屏 Xcode 编译和一个明确指定该设备的测试。已编译包的 `test-without-building` 只占测试名额，普通 `test` 同时占编译和测试名额。仍拦截其他工程、额外模拟器和外部 Gradle。两项编译上限、30 秒进程监测、内存与磁盘检查、时限、单独运行手势与性能项目、显示异常立即停机规则不变。
- 报告中 `paired_screenreader` 单独记录这次选择。不得写入全局环境或当成后续版本的常规安排。

## 2026-12-28 安卓连续批次

默认仍执行一批。获准连续跑时，首批用 `JERREADER_ANDROID_TEST_CLASSES`，后续批次在同一条命令传 `JERREADER_ANDROID_FOLLOWUP_BATCHES='[["reader.BookTest#second"],["reader.OtherTest"]]'`（示意名称）。开机前一次核对所有选择器和材料，每批 1–12 项，跨批不得重复或同时选择整类和该类的方法。

- 仅支持 `android-test` 的 Debug `classes`、`JERREADER_ANDROID_CONTINUE_ON_FAILURE=1` 和两核 JerreaderQA_API35_20261007（5580）。不接受已开机的设备，不接受 Release、升级或外部活动豁免。各批共用同一组显示参数、材料和已检验的 APK。
- 安全入口全程持锁并监测，只复用自己本次启动的只读虚拟机。换批前检查原进程、启动内存、离线状态与 ANR，只清除临时层内两个测试相关包的数据，再确认离线。需共享状态的步骤必须留在同一批。
- 各项报告和截图按原顺序连续编号，`device-times.jsonl` 另记每批边界和进程号。单项和整个阶段时限不随批次增加，安全中止及最后一批结束仍走原清理流程。

## 2026-12-23 用户指定的单台苹果设备与安卓配对例外

2026-12-24 起，无论是否配对，苹果设备 `test` 和 `ui-test` 都拒绝 `JERREADER_SESSION_ALLOW_EXTERNAL_ACTIVITY=1`。单独允许外部编译时仍需等其他苹果模拟器关闭。读屏的单次例外见下文。排队、开机和运行中都要核对完整设备清单。下文曾给设备测试使用此开关的记录只供追溯。

默认串行。只有当前任务已授权并预告目标、代码已提交，两条命令各自临时设 `JERREADER_PAIRED_DEVICES=1` 时，`scripts/safe_android_build.sh test` 可与同仓库一次 `test`、`ui-test`、`build`、`analyze` 或 `host-test` 同跑。不要写进工程或 shell 配置。两个构建始终互斥。现行例外优先于下文历史记录。

- 安卓先串行打包，测试只用核验通过的 APK。配对只拿安卓设备锁，固定 JerreaderQA_API35_20261007、emulator-5580、`JERREADER_ANDROID_GUEST_CORES=2`、无窗口 SwiftShader、关闭 Vulkan。苹果持主机锁。普通任务还要排除安卓设备锁，防止在开机前的空档误入。
- 只认可相同仓库、持锁的对方进程和指定设备。苹果只选 Jerreader iPhone 15 Pro Max 或 Jerreader iPad Pro 11 M1，开机前重新查清单，不能双开。安卓不接管苹果的保留设备。其他工程的构建或模拟器照旧排队，运行中出现冲突则中止自己的任务。不得叠加 `JERREADER_SESSION_ALLOW_EXTERNAL_ACTIVITY`。
- 两端单独指定授权和唯一目标，内存、磁盘、监测、稳定等待、阶段时限及失败不重试均不变。设备阶段结束还会核对源码和产物，测试期间只在仓库外写草稿。日志摘要记录 paired_devices 和 lock。
- 首轮用相同非计时短测比较单跑和配对的总用时与各自用时。并行更慢或超时退回串行，普通失败或超时的用例另做一次单跑诊断。手势、动画、性能一开始就单跑。显示卡顿、黑屏、显示延迟或重启时立即停，本版不再配对并通知用户。

## 2026-12-24 单台苹果设备与外部纯编译

用户于 01:58 确认。只在 `test` 或 `ui-test` 的单条命令上设置 `JERREADER_ALLOW_EXTERNAL_COMPILE=1`。默认关闭，不能写进环境或项目配置。保留原来的设备授权、唯一目的地和主机锁。不要同时设 `JERREADER_PAIRED_DEVICES=1` 或 `JERREADER_SESSION_ALLOW_EXTERNAL_ACTIVITY=1`。

- 只允许其他工程的 Swift 编译进程及明确执行 `build`、`build-for-testing` 的 Xcode 进程。解释执行、交互模式、未指明动作、混有测试或归档动作、能识别出的同仓库编译均继续拦截。查询 Xcode 版本等只读命令沿用原规则。
- 仍排除外部设备测试、活动或无法确认空闲的 Gradle、其他安卓模拟器和任何第二台 iOS 模拟器。排队、开机前均查完整设备清单，开关开启时运行中每 5 秒复查。发现第二台只中止本次任务、清理自己拥有的进程组及设备。报告中 `allow_external_compile` 记录这次选择。
- 内存、磁盘、监测数据缺失、稳定等待、阶段时限和失败不重试规则不变。外部编译完成后再使用原来的双端配对方式。

## 2026-12-25 读屏设备单次例外

用户已确认单条已授权的 `test`、`ui-test` 或 `android-test` 命令可加 `JERREADER_ALLOW_SCREENREADER_SIMULATOR=1`。默认关闭，不能写入常驻环境。读鼠先提交改动，只运行一台指定设备。不可叠加双端配对或外部活动豁免。苹果设备测试可另外启用上节的纯编译许可。通用编译、打包与主机测试仍按原规则排队。

- 全量读取模拟器清单，排队、开机前、运行中每 5 秒检查。只允许额外一台名称以 `Screenreader` 开头的苹果设备。两个读屏设备、名称未知或其他模拟器都拦截。读鼠的目标不能是读屏设备。禁止接管读屏的租约、设备或进程。
- 只放过从工程名、测试包或编译目录能识别为读屏的编译和测试。未确认来源的测试、Gradle 与其他模拟器仍拦截。报告中的 `allow_screenreader` 记录此次选择。
- 设备验证每批保存结果，截图及时落盘，单个截图方法最多 4 分钟。内存、磁盘、显示、温控记录、超时、监测与清理规则不变。若出现黑屏、延迟、显示卡顿或整机崩溃，立即停止当前验证，停用开关并写入评审记录。恢复轮流规则，等待用户决定，不能自行重试。

## 2026-12-27 墨记设备单次例外

读屏让出后，获准的单条 `test`、`ui-test` 或 `android-test` 可使用 `JERREADER_ALLOW_MOJI_SIMULATOR=1`。默认关闭，不能叠加读屏、双端配对或外部活动豁免。苹果设备测试仍可使用纯编译开关。报告用 `allow_moji` 记录本次选择。

- 只允许墨记的 iPhone 17 Pro（完整 UDID 见 `MOJI_PHONE`）或 Moji_API36（5590），一次一台。苹果测试进程还要匹配墨记的工程或测试包和唯一目标。安卓核对进程的 AVD 和端口，读鼠自己的 adb 命令只发给 emulator-5580。
- 排队、启动和运行期间对照进程与完整设备清单，每 5 秒复查。两台同时出现、读屏未退出、其他设备或不能确定归属的外部测试均拦截。不停、不接管外部设备或进程。30 秒监测上限和其余保护不变，显示异常时立即停用并报告。

## 日常入口

所有命令从仓库根目录执行。需要完整 Xcode；如果 `xcode-select -p` 返回 Command Line Tools，给当前终端设置 `DEVELOPER_DIR`，指向已安装 Xcode 的 `Contents/Developer`，不修改全局设置。

2.8.0 起发布包用 Xcode 26.3（iOS 26.2 SDK）编译；它和 Xcode 16.2 并存，靠 `DEVELOPER_DIR` 指向要用的那一个，不改全局设置。回归在两台模拟器上各跑一遍：iOS 26.3（`Jerreader QA iOS 26`，看液态玻璃）和 iOS 18.2（证明旧系统外观不变）。真书界面测试要把书放进该模拟器上本应用的 `tmp/JerreaderUITestBook.epub`，新建的模拟器要先放一次。

2.9.0（87）的测试数：主机回归新增套件 `ai-usage`（`scripts/test_ai_usage.swift`，读 `shared/parity/ai_usage.json`），`manga-text`、`manga-reader` 套件随漫画规则补丁加了用例，`chatgpt-plan` 套件多编一个 `AIUsage.swift`；单元测试 iOS 26.3 548 项全过（`20261208-223214-erg5ijri`）、iOS 18.2 548 项全过（`20261209-013609-zef8eoyf`）；界面测试 iOS 26.3 和 18.2 各 86 项，85 过、1 跳过（iPad 窗口那项）、0 挂（18.2 上每项 30–150 秒，整类装不进 30 分钟阶段上限，按每组不超过 6 项拆开跑），其中新类 `JerreaderGlassScreenshotUITests`（7 个玻璃截图用例，主要是出图，靠看图判断；书架那个另断言“继续阅读”条出现；书架两项在 iOS 26.1 起断言“继续阅读”条出现、更早的系统断言没有，iOS 18.2 上 7 项都过）；Xcode 16.2 编译通过（`20261209-045729-vxd4ibi3`）；Release 构建和未签名 IPA 通过（后台任务 `20261209-113254-ipa`，`Jerreader-2.9.0-build87-20261209-114915-unsigned.ipa`，SHA-256 `29c3cb67…3550a`）。

```sh
# 只检查项目、Xcode、资源、冲突进程和模拟器状态，不构建、不启动设备
scripts/safe_xcodebuild.sh doctor

# 五组生产 Swift 逻辑回归：不启动模拟器、不访问外网
scripts/safe_xcodebuild.sh host-test

# iOS SDK 编译检查：每个验证阶段只执行一次
scripts/safe_xcodebuild.sh build

# Android 与 iOS 共用排队锁：一次一个 Gradle 调用（默认 4 个 worker），测试、lint、Debug APK
scripts/safe_android_build.sh

# 在登录会话之外做 Release 构建并打未签名 IPA（见“后台运行”）
scripts/background_build.py submit
```

`host-test` 串行编译并运行翻译 watchdog、学习调度/原句练习/阅读统计、离线词典安装与损坏保护、中日词典以及动态 AI 模型目录五个测试入口。它覆盖实际生产源文件，但不是 iOS XCTest，不替代 SwiftData、Readium、书籍内容和修改时间不变、UI 或真实设备验收。

### 排队方式

- 提交命令后先等待同一用户的主机锁；锁覆盖整个验证任务，包含阶段间的等待和清理。多个等待进程逐个获得锁，不承诺严格的提交先后顺序。
- 每个实际命令启动前重新检查：其他构建运行、模拟器被占用或内存暂不足时继续等待，不启动编译。遇到等待条件后，须连续 30 秒资源合格才放行。负载和温控降频不是等待条件。
- 等待默认每处最多 1 小时，约每 5 秒检查、每 45 秒报告原因，可按 Ctrl-C 取消。`JERREADER_QUEUE_TIMEOUT_SECONDS` 支持 1–43200 秒；超时记为 `queue-timeout`，不是构建失败或通过，也不会自动重新提交。
- 运行中的单 job 不因负载或温控降频被终止；仍监测内存、磁盘和外部竞争构建。两项读数照常写入 `health.jsonl`。
- `doctor` / dry run 只报告“可开始”或“将等待及原因”，不加入长时间队列、不编译、不启动设备。
- 这些入口只管理本仓库发起的构建和共用入口的任务，不是 macOS 全局任务调度器。其他项目仍可能绕开锁；检测到竞争时停止本次构建，不杀其他项目。

### 后台运行（登录会话崩溃不影响）

`WindowServer` watchdog 触发时，macOS 结束的是整个图形登录会话：终端、IDE、代理和它们启动的构建全部被杀。launchd 的用户级后台域（`user/<uid>`，会话类型 Background）不属于这个会话。2026-11-13 09:08 那次崩溃后核对，崩溃前启动、崩溃后还在的用户进程全都属于后台域。`scripts/background_build.py` 把不需要模拟器的任务提交到这个域里运行：

```sh
scripts/background_build.py submit          # 默认 ipa：Release 构建 + 未签名 IPA
scripts/background_build.py submit build    # 也可以是 build | analyze | host-test | doctor
scripts/background_build.py wait            # 等到结束，通过才返回 0
scripts/background_build.py status          # 状态、阶段和最近几行输出
scripts/background_build.py collect         # 把通过的 IPA 复制进本仓库的 dist/iOS
scripts/background_build.py cancel          # 停止正在运行的后台任务
```

- 后台任务读不了“文稿”“桌面”“下载”文件夹（macOS 隐私保护，后台进程没有界面可以申请权限）。`submit` 先在当前会话里把源码同步到 `~/Library/Caches/Jerreader/BackgroundBuild/worktree`，后台任务编译这份副本。副本有自己的 `.build/SafeDerivedData` 和验证日志：第一次是全量编译，之后增量。`.build`、`dist`、`.git`、`.tools`、Gradle 目录、`local.properties` 和签名材料（`keystore.properties`、证书、描述文件）不进副本。
- 副本里运行的仍是 `scripts/safe_xcodebuild.sh`：同一把主机锁、单 job、每阶段一次、不重试。后台任务和前台任务不会同时编译。
- 编译的是提交那一刻的源码快照，之后在仓库里的修改不影响已提交的任务。同一时间只有一个后台任务。
- 任务定义只为这一次运行加载，不写入 `~/Library/LaunchAgents`，重启后不存在。会话崩溃后重新登录，用 `status` 或 `wait` 看结果，通过后 `collect`。任务消失又没有留下结果时状态为 `lost`，不会自动重跑。正常注销后任务是否保留没有验证过。
- 需要指定完整 Xcode 时，把 `DEVELOPER_DIR` 设在 `submit` 这条命令上，它只传给这次任务。
- 不支持模拟器、UI 测试和 Android：模拟器验收仍在登录会话里按下一节执行；Android 依赖不进副本的 JDK、SDK 配置和签名文件。

## 模拟器验收

需要用户在当前任务明确同意。先用完整 Xcode 的 `xcrun simctl list devices available` 找到一个已安装的 iOS 18+ iPhone。当前设备必须是 Shutdown；脚本不会擅自关闭用户已经打开的设备。构建及单元测试不得打开 Simulator GUI。

```sh
# 下方 UDID 是占位符，需要替换为实际设备 ID
JERREADER_ALLOW_SIMULATOR=1 \
JERREADER_SIMULATOR_DESTINATION='platform=iOS Simulator,id=<UDID>' \
scripts/safe_xcodebuild.sh test

# UI 单独进行，按改动选择一个测试类/方法，最多 8 个逗号分隔选择
JERREADER_ALLOW_SIMULATOR=1 \
JERREADER_SIMULATOR_DESTINATION='platform=iOS Simulator,id=<UDID>' \
JERREADER_TEST_FILTER='JerreaderUITests/TestClass/testMethod' \
scripts/safe_xcodebuild.sh ui-test
```

`test` 默认运行 JerreaderTests 全部单元/集成测试；`ui-test` 只运行 JerreaderUITests。选择用例只减少运行范围，不把未执行用例算作通过。单元测试筛选格式为 `JerreaderTests/TestClass[/testMethod]`。

`JerreaderSelectionUITests/testIPadShellUsesWholePortraitAndLandscapeWindow` 只在 iPad 上运行，在 iPhone 上会跳过；要单独以 iPad 模拟器为 destination，用上面的筛选跑这一项。2026-11-16 之前 UI 测试目标只设了 iPhone（`TARGETED_DEVICE_FAMILY = 1`），运行器在 iPad 上走 iPhone 兼容模式，读到的设备类型是 iPhone，这一项在 iPad 上也会跳过；现已改成与 App 相同的 `"1,2"`。

Android 设备验收同样通过共享入口 `scripts/safe_android_build.sh test`。默认执行已审核的 51 项离线设备与 UI 用例（39 项功能回归、12 项界面用例，含 9 项备份、千条列表详情/筛选回归与翻译卡片几何场景；2026-11-16 补入了此前写好却没列进运行清单的 5 个回归类和 6 项界面用例）；只复验界面时可设置 `JERREADER_ANDROID_VALIDATION_SCOPE=ui`，执行固定的 12 个界面用例，不接受任意命令或测试类。只复验注音选区时可设置 `JERREADER_ANDROID_VALIDATION_SCOPE=ruby`，只跑 `ReaderRubySelectionTest`。另把 `JERREADER_ANDROID_REAL_RUBY_EPUB` 设为仓库外的真书路径时（只在 `full` / `ruby` 范围有效），入口把书推进本次临时设备，单独运行 `ReaderRealRubyBookTest`，跑完删除，见 `docs/archive/DEVELOPMENT_MAINTENANCE_GUIDE.md` §8.3。先完成 APK 与测试 APK 编译，再显式指定单一 AVD。入口在持锁、资源稳定后启动只读临时设备，使用 2 个虚拟核心、请求 2 GiB 内存、当前 SDK 支持的 `swiftshader` 软件渲染，无窗口、无快照，关闭本轮不需要的 guest Vulkan。SDK 可能提高镜像最低内存，设备记录同时保存请求值与 guest 实际 MemTotal，不能将请求值当作硬限制。

临时设备开机完成后先等待资源稳定、核验开机窗口及 events，再切换飞行模式、关闭 Wi-Fi 和安装 APK。测试前再次等待稳定并确认系统设置；诊断缺失、超时、开机 events 中有 ANR 或存在无响应窗口时不启动测试。这一流程兼容缺少 telephony 服务的 AOSP 镜像。命令依据 [AOSP ConnectivityService](https://android.googlesource.com/platform/packages/modules/Connectivity/+/refs/heads/main/service/src/com/android/server/ConnectivityService.java)。仅在本次拥有的只读覆盖层中卸载预装的 Jerreader 与 androidTest 两个包，再装预编译 APK，避免原 AVD 预装更高版本或不同调试证书导致安装失败；其他包及原 AVD 数据保留。

39 项功能回归先在同一进程运行一次（入口按至少 17 项核对）；随后 12 项 UI 用例在 instrumentation 连接前设置系统字体（两项大字号用例为 1.5 倍，其余 1.0 倍），每项用新进程执行一次，严格串行，不自动重试。每份和汇总结果均核对完成状态、最低用例数及每个用例的成功状态，跳过、漏跑或失败不能算通过。每个 UI 用例完成后导出截图，成功后才合并至证据目录，后续中断不会覆盖既有证据。关闭设备前保存实际系统版本、屏幕配置、ANR、全部 logcat 缓冲区、窗口及内存信息；失败也保存已产生的截图。

每次测试按以下顺序执行：

1. 验证项目文件、完整 Xcode、内存、磁盘、其他构建和模拟器状态；获取主机独占锁。
2. 执行一次 `build-for-testing`，复用固定 `SafeDerivedData`。此时没有模拟器在运行，或只有上一轮测试留下的那一台空闲设备（见“2026-12-06 并行编译与模拟器保留”）。
3. 等待负载连续 30 秒不超过每逻辑核心 2.5（本机 8 线程即 20；2026-11-12 用户要求由每核 1 上调）；最多等待 5 分钟，等不到也继续下一步（2026-11-13 起不再因此退出）。等待期间内存或磁盘不合格仍然中止。
4. 仅启动指定设备并等待 bootstatus；再次等待资源稳定。复用上一轮留下的设备时，第 3、4 步换成一次 `simctl bootstatus`（已开机的设备立即返回），不开机也不等待。
5. `test-without-building` 执行一次，单设备、单 worker、禁用并行测试、关闭覆盖率和额外失败诊断采集。每项测试默认 120 秒、最大 180 秒，整个测试阶段最多 30 分钟。

   2.10.0 R2 的补充：
   - **构建戳**由源码、工程、依赖锁、共享资源、工具链、目标平台与配置共同决定。每轮另有独立运行号。入口读取应用和本次测试包的 JerreaderBuildStamp，并核对运行进程输出。未匹配会以 STALE_TEST_BINARY 失败。
   - **复用开着的模拟器**时只卸载 UI 测试 runner，保留 App 数据。优先使用本次生成的 xctestrun。若修改时间未更新，需核对历史构建戳、应用、测试包及配置文件摘要。无法确认时沿用 scheme，由测试进程再次验真。
   - `JERREADER_TEST_MAX_SECONDS`（60–900，默认 180）改单项测试的上限；整个测试阶段仍最多 30 分钟。
   - `JERREADER_HOST_SUITES=reader-window,parity-fixtures`（逗号分隔套件名）只跑指定的主机套件，用来补跑被别的套件超时挡住的那几个。
   - 筛选名用**类名**，不是文件名：文件 `AIStreamingTests.swift` 里的类是 `AIStreamingDecoderTests`、`AIStreamingServiceTests`、`AIStreamingReaderTests`、`AIReaderCardTests`，写 `JerreaderTests/AIStreamingTests` 会匹配不到。
6. 通过，或因测试失败、编译错误结束时，本次设备保留开机 5 分钟留给下一轮测试；安全中止、超时、中断或内存不足时立即关机。两种情况都只动本次的这一台设备，保存日志与结果后再释放锁。不清空、不删除设备、不重启显示服务。

构建阶段最多 30 分钟，启动设备命令最多 120 秒，bootstatus 最多 180 秒。监测命令（`ps`、`sysctl`、`pmset` 等）每条最多等 30 秒，超时仍按“监测不可用”停止（2026-11-13 用户要求由 8 秒放宽：模拟器开机时负载约 250，`ps` 超过 8 秒，XCTest 一项未跑即中止）。以上是工具超时和采样保护，不能充当内核级资源上限。Apple 官方说明支持拆开构建与执行：[TN2339](https://developer.apple.com/library/archive/technotes/tn2339/_index.html)。

## 保护边界与诊断

| 项目 | 行为 |
| --- | --- |
| 编译并发 | 一次只跑一个构建；构建内部默认 `-jobs 4`、Swift 批量编译（2026-12-06 起，此前固定 `-jobs 1`、`-j1`、禁用 batch）；Scheme 构建与测试并行关闭；Android `--no-daemon --no-parallel --max-workers=4`、JVM `-Xmx4g -XX:ActiveProcessorCount=4`、Kotlin 进程内编译；nice 10 优先级。`JERREADER_BUILD_JOBS=1` 退回原来的串行参数 |
| 负载与温控 | 2026-11-13 起只记录：1 分钟 load average 和温控降频都不排队、不中止。只有模拟器阶段之间的稳定等待参考负载，最多等 5 分钟 |
| 运行中保护 | 每轮约 5 秒采样（系统查询耗时另计）；内存压力非正常、可用百分比低于 15%、磁盘不足 12 GiB 时中止 |
| 启动内存余量 | `memory_pressure -Q` 的 system-wide free percentage 至少 20%；该值是系统报告值，不等同于单一 App 可分配内存 |
| 查询失败 | 尚未启动时关闭队列并等待监测恢复，仍受排队超时约束；运行中停止并清理，不能因为缺少数据而放行 |
| 互斥 | 默认共用主机 flock，显式配对的 android-test 单用安卓设备锁。启动前发现竞争任务就排队，运行中出现新的竞争构建则中止本次任务；不自动重试 |
| Gradle | 仅日志最后明确记录为空闲的 daemon 可放行；活跃、日志缺失或未知状态继续等待，不用低 CPU 利用率猜测。外部 daemon 不会被自动关闭 |
| 中断 | 向本次命令独立进程组及可由父进程链确认归属的独立 Gradle 子进程组依次发 INT/TERM/KILL；不 killall，不操作 WindowServer；系统托管 XPC 服务仍可能在进程组之外 |
| 缓存 | 固定 DerivedData；不自动清缓存，不用更换目录重试 |
| 重试 | 编译和测试都无自动重试，故障必须先查日志 |

监测能拦截后来启动的竞争任务，但不能阻止外部工具启动它们；除 2026-12-23 的设备配对例外，构建和测试须串行。nice 是优先级，不是 CPU/GPU 硬配额。CPU、内存和温控正常也不能证明 Intel 显示驱动安全：2026-11-13 的崩溃发生在机器空闲时。

可选环境变量保留 `JERREADER_CONFIGURATION=Debug|Release`、`JERREADER_DRY_RUN=1` 和筛选器；`JERREADER_BUILD_JOBS` 接受 1–8，默认 4；`JERREADER_SIMULATOR_KEEP_SECONDS` 接受 0–1800，默认 300，0 表示每轮测试后都关机。dry run 仅做预检和展示基础参数，不执行完整测试链路。Android 入口用于本机 macOS，复用同一套资源监测；它不要求安装 Xcode，但仍检测已启动的模拟器进程。

`build` 默认配置为 Debug。制作交付 IPA 时必须显式使用 `JERREADER_CONFIGURATION=Release scripts/safe_xcodebuild.sh build`，成功后再把该次日志目录交给 `package_unsigned_ipa.py --validation-log`。Debug generic 的成功不能代替 Release；打包脚本会核对实际命令配置。配置选择错误的阶段应保留原始结果，修正参数后另开明确的验证阶段，不改名冒充正式包。

### 单次进程温控例外（2026-10-07，已于 2026-11-13 作废）

2026-11-13 起温控降频不再拦截任何任务，`JERREADER_SESSION_ALLOW_THERMAL_THROTTLING` 设置与否没有区别，`summary.json` 也不再记录它。以下两段是当时的记录。

用户在本轮验收中明确授权“本次不用管温控”，并要求继续完成剩余任务。只有取得这类直接授权后，才可在对应安全入口命令中设置 `JERREADER_SESSION_ALLOW_THERMAL_THROTTLING=1`；默认是 `0`，其他值拒绝。不得将它写入项目配置、全局环境或 shell 启动文件。

该开关只让已读取到的温控降频不再成为本次进程的排队/中止原因；仍保留原始温控读数，启动日志明确显示例外，`summary.json` 记录 `allow_thermal_throttling`。监测缺失、内存、磁盘、150 排队门槛、模拟器阶段连续 30 秒负载稳定等待、共享锁、外部任务占用和测试失败检查仍有效。Android 子进程继承同一选项。下一次未显式设置时恢复默认温控保护。

排队预检已经发现负载超门槛、资源不足或外部构建时，先保留该等待原因，再查询设备清单。主机繁忙使监测暂不可用时，只在尚未启动任务的有界队列内等待；缺失数据不能启动任务。资源回落后必须完成进程、设备及资源检查。运行中的监测错误仍传播至监督器并清理当前任务。2026-10-07 完整离线维护回归 53 项通过。

新日志位于安全入口打印的 SafeValidationLogs，每轮生成 summary.json、report.json、report.md、阶段日志和健康采样。旧目录保留兼容链接。出现 superseded 说明该快检被新的同目标排队请求替代，未启动。实际 iOS 测试另有 xcresult 和 test-summary.json。入口核对总数、失败、通过与跳过，空集合或全部跳过都会失败。正式清单逐项另核。

保护逻辑离线回归入口：

```sh
python3 -B -m unittest discover -s scripts -p 'test_*validation*.py'
```

## 2026-10-17 交付产物检查

本轮曾出现带 ` 2.class` / ` 2.dex` 的生成副本，以及构建成功但 DEX 类型重复的 Release APK。旧生成目录已可逆隔离；当前本机的 `androidApp/build`、`shared/build` 为忽略的符号链接，指向用户 Library/Caches 下的全新输出。该路径不写入 Gradle 或工程配置，普通检出仍可使用默认目录。完整重建阶段以命令局部 GRADLE_OPTS 禁用构建缓存和 Kotlin 增量，防止复用已污染产物；不修改共享保护默认值。

设备 UI 和 Release 断网启动通过后，使用 `scripts/package_release_apk.py` 核对签名与上一交付身份相同、包名与版本正确、非 debuggable、ZIP CRC 正常、DEX 类型零重复、无 Debug 夹具及本轮功能标记。发现重复类型即拒绝交付，即使安装和启动成功也不能放行。iOS 通过 generic unsigned Release 后使用 `scripts/package_unsigned_ipa.py` 检查 arm64、无签名/加密/测试夹具、可执行权限和每个打包文件的摘要。

若单个无 GUI 模拟器仍触发高负载或显示卡顿，立即停止本机模拟器验收。后续 iOS 集成/UI 测试应在真实 iPhone 或另一台稳定 Mac/CI 上执行，需要另行配置设备与签名；本次未接入远程服务或修改签名。

历史上 2026-09-12 曾使用固定 50 的负载中止阈值；2026-10-05 用户将其替换为上述 150 排队策略。模拟器阶段之间要求连续 30 秒负载不超过每逻辑核心 2.5（2026-11-12 用户要求由每核 1 上调：iCloud/Spotlight 常驻时本机空闲负载就有 10–15，每核 1 的 8 基本等不到），内存、温控、磁盘和并发限制仍生效。调整门槛不代表允许自动重试或启动模拟器。2026-11-13 起 150 排队门槛和温控中止取消，阶段间等待改为最多 5 分钟后继续，见下一节。

2026-11-12 查到的崩溃记录：会话被踢回登录界面只有 2026-11-11 17:16 一次（`WindowServer` watchdog，原因是 `Display ... not ready`，当时冷编译 Gradle 且另有 4 个 Claude 会话，17:29 重新登录时负载 128）；另有 2026-10-18 11:29 一次内核 panic（Intel CrashLog，附近无构建记录）和三次关机卡住（非崩溃）。同期负载 43–58 的测试与 iCloud 同步、194–205 的模拟器开机都未崩溃，所以负载本身不是可靠的崩溃预兆，显示异常和 `WindowServer` 占用仍须照常盯住。

## 2026-11-13 负载与温控不再拦截

用户反馈：负载门槛经常被触发，任务做不完，IPA 打不出来。核对两次有系统记录的会话崩溃：

- 2026-11-11 17:16：`WindowServer` watchdog。崩溃报告里整机 CPU 占用约 35%，只有一个 Gradle JVM 在用约 2.4 个核心。
- 2026-11-13 09:08：同样的 watchdog。当时没有任何构建，CPU 占用约 7%，电池供电，开盖唤醒后约 8 分钟。统一日志里 Intel 显示驱动（`AppleIntelICLLPGraphicsFramebuffer`）在一次屏幕电源状态切换中卡住：`VRR_ERR`、`SRD Exit` 之后不再出帧，约 40 秒后 watchdog 结束会话。

同样的驱动报错平时也会出现并自行恢复：2026-11-13 凌晨的模拟器测试约 100 分钟，负载多次超过 200，`VRR_ERR` 出现 179 次，没有崩溃。负载高和温控降频既不是崩溃的必要条件，也不是充分条件；按它们排队或中止只会让任务失败。是驱动缺陷还是屏幕链路的硬件问题没有查明。统一日志只保留约一天半，2026-11-11 那次的驱动日志已经查不到。

用户据此决定：

- 取消 150 的排队门槛。负载照常写入 `health.jsonl`，不参与任何判断。
- 温控降频不再是排队或中止原因，同样只记录。
- 模拟器阶段之间的稳定等待保留，最多 5 分钟，等不到就继续。`JERREADER_SESSION_ALLOW_HIGH_LOAD=1` 只用于跳过这段等待。
- 入口之外不再另加“负载超过某值就停”的守护脚本。
- 增加后台运行入口（见“后台运行”）：目标从“避免崩溃”改成“崩溃了任务也不丢”。

不变的部分：主机锁与单任务串行、外部构建和模拟器占用检测、内存（启动 20%、运行 15%、压力等级正常）、磁盘 12 GiB、各阶段时限、监测缺失即停、失败不自动重试、模拟器须当次明确同意。这些改动不降低崩溃概率；出现屏幕卡顿、黑屏或显示延迟时的处理也不变。

实测记录（2026-11-13 09:40，电池供电）：

- `python3 scripts/test_safe_ios_validation.py`：74 项离线回归通过，含后台入口的 5 项（任务定义、同步排除项、拒绝模拟器模式和重复提交、任务消失记为 `lost`、只收取通过的 IPA）。
- `scripts/background_build.py submit doctor`：后台域内预检通过，监测数据齐全。
- `scripts/background_build.py submit`：任务在后台域运行（`launchctl managername` 为 `Background`），副本内 Release 全量编译加打包共 8 分 36 秒，`BUILD SUCCEEDED`。采样 100 次，负载最高 8.25，可用内存最低 65%，没有出现温控降频。产物 `Jerreader-1.5.0-build67-20261113-094835-unsigned.ipa`，13,973,715 字节，SHA-256 `56d92d7e3c68fa282660eb687a499d5e5fc9a055f884853cc68d3c069f74da40`；`collect` 后摘要一致。包内 53 个文件，文件清单与仓库里上一次 Release 构建的 App 相同。
- 没有验证的：登录会话真的崩溃时这个任务能否继续。崩溃无法人为制造，目前只有 2026-11-13 09:08 幸存进程都属于后台域这一条旁证。IPA 没有签名，也没有装到设备上运行。高负载或温控降频下的实际构建这次没有遇到，新规则在这两种情况下的行为只有离线回归覆盖。

## 2026-11-26 外部占用检测改读进程名

- 问题：外部任务检测读的是 `ps -axo pid=,ppid=,pgid=,comm=,args=`。comm 是可执行文件的完整路径，而 macOS 的 ps 会把不在最后一列的 comm 截到 16 个字符。Xcode 不在 `/usr/bin`、Android 模拟器装在共享文件夹这类长路径下时，只剩路径开头，所以按名字认 `xcodebuild`、`swiftc`、`swift-frontend`、`qemu-system*`、`emulator` 的几条从没命中过。11-26 另一个项目先开了 Android 模拟器，两分钟后本项目的界面测试照常开始构建；排队检查和运行中的检查都没发现，只好手动中止。按设备清单认 iOS 模拟器、按参数认 Gradle 的两类检查没受影响。
- 修改：改读 `ucomm`，也就是可执行文件自己的名字（同样最多 16 个字符，如 `qemu-system-x86_`），要认的名字都放得下，或者按前缀比。认出 `xcodebuild` 后，`-find`、`-version`、`-showsdks`、`-checkFirstLaunchStatus`、`-license` 这几种查询不算构建：xcrun 和 Xcode 工具会顺手调用它们，一下就结束。
- 影响：这几条检查从这次起才真正生效。别的项目在编译或开着 Android 模拟器时，本项目的任务排队等它结束；运行中途出现的，照原设计中止本次任务，原因里写明是哪个进程。
- 验证：离线回归 78 项通过，新增 2 项：一项读真实进程表，确认这一列是名字而不是路径；另一项确认查询类的 `xcodebuild` 不算构建。11-26 run-ios-paint-2b（增量构建加 8 项界面测试，05:52–06:06）期间，另起一个只读进程每隔几秒按新读法查一次（排除这次任务自己的进程组），256 次采样都没把本次任务自己的编译器、`xcodebuild` 或模拟器进程当成外部任务。那次是增量构建，编译进程不多。11-26 09:05–09:15 打 2.1.0 的 IPA（后台入口，在源码副本里做 Release 构建和打包，约 10 分钟）时又这样查了 185 次，也没有一次把这次任务自己的编译器、`xcodebuild` 当成外部任务。

## 2026-12-06 并行编译与模拟器保留

用户问测试和打包为什么慢。按 `.build/SafeValidationLogs` 统计，12-05 零点起约 25 小时共 70 轮，合计约 14.7 小时：

| 类型 | 轮数 | 合计 | 其中 |
| --- | --- | --- | --- |
| `ui-test` | 35 | 538 分钟 | 测试本身 363，开机前后的稳定等待 128，开机 11，编译 32；19 轮失败或超时 |
| `test` | 8 | 120 分钟 | 编译 72，等待 28，测试 17 |
| `build`（Release） | 8 | 94 分钟 | 每轮 6.6–14.3 |
| `android` | 13 | 89 分钟 | 全量 7.5–15.6 |
| `host-test`、`android-test` | 5 | 40 分钟 | |

查到的原因和用户同日拍板的两项改动：

- **编译只用一个核。** 入口固定 `-jobs 1`、`-j1`、禁用 batch；Gradle 被限成 1 个处理器（JVM 因此退到串行垃圾回收）、1 个 worker。这是当初按“高负载导致 watchdog 崩溃”定的，2026-11-13 已查明崩溃与负载无关。串行编译时负载只有 4–8，而 12-05 一天里模拟器开机 41 次、负载多次到 100–450，没有出事。改为默认 4 个 job（本机 4 个物理核心）：iOS `-jobs 4` 并恢复批量编译，Android `--max-workers=4`、`-XX:ActiveProcessorCount=4`、堆 2g 改 4g。一次只跑一个构建、不留常驻 Gradle daemon、不开项目级并行，这三条不变。`JERREADER_BUILD_JOBS=1` 退回原来的全部串行参数。
- **每轮测试都重新开机并等待。** 开机前等 30 秒，开机后等负载回落（中位 2.7 分钟），跑完关机。而 12-03 以来相邻两轮模拟器测试的 37 个间隔全部不到 4 分钟（34 个不到 2 分钟）。改为：`test` / `ui-test` 通过，或因测试失败、编译错误结束时，设备保留开机 5 分钟。
  - 保留靠主机锁旁边的一个租约文件（临时目录下 `jerreader-simulator-lease-<uid>.json`，记设备、到期时间和所用 Xcode）和一个脱离会话的后台助手。
  - 每个任务拿到主机锁后先处理租约：同一台设备的测试任务直接复用（只跑一次 `simctl bootstatus`）；其他任何任务先把它关机，所以构建、主机回归和 Android 仍然不会和模拟器同时跑。
  - 到期没人用，后台助手拿锁后关机。过期超过 2 分钟的租约不再算数，那台设备按普通的“已有模拟器在运行”处理。
  - 别的工具（进程名为 `xcodebuild` 或 `simctl`，参数里带这台设备的 UDID）正在用它时，不关机，只放弃租约。
  - 安全中止、超时、中断、内存不足、设备没完整开机、测试进程一项测试都没开始就失败时，照旧立即关机。
  - `JERREADER_SIMULATOR_KEEP_SECONDS=0` 恢复每轮关机。

没有做的：Gradle 常驻 daemon（会被本入口和其他项目的排队脚本当成“别的构建”，每轮只能再省几十秒启动时间）；把 `.build/SafeDerivedData` 移出 iCloud 同步的 Documents；合并耗时长的真书界面测试。

验证：

- `python3 scripts/test_safe_ios_validation.py`：102 项通过（原 78 项，改 4 项、新增 24 项，含真实进程验证后台助手不占主机锁、租约被取走后自行退出）。
- `scripts/safe_android_build.sh`（01:45）：新参数下通过，27 秒，114 个任务里 112 个是最新的，所以没有测到编译提速。
- `ui-test` 第一轮（01:49）：改参数后的全量重编（15 个模块、773 个编译单元，含全部依赖）7.2 分钟，负载 3–16，空闲内存最低 68%，没有降频。12-05 两次完整的串行重编只编 App 和测试（277、286 个编译单元），分别用了 17.2 和 15.3 分钟。随后正常开机；在开机后的等待里被另一个项目的编译打断，按原规则安全中止并立即关机。
- 用户同意带 `JERREADER_SESSION_ALLOW_EXTERNAL_ACTIVITY=1` 重跑，同一项界面测试（`testSelectionFillOn1Sepia`，iPhone 16 Pro Max）依次五步，全部按设计工作：
  1. 正常开机的一轮通过，设备保留开机，租约和后台助手都在。
  2. 紧接着跑 `scripts/safe_android_build.sh`（不设 `DEVELOPER_DIR`）：先用租约里记的 Xcode 把设备关机，再构建；之后设备 Shutdown、租约和助手都没了。
  3. 再正常开机一轮：4.8 分钟（编译 0.3、开机前等待 0.5、开机 0.2、开机后等待 2.4、测试 1.3）。
  4. 下一轮复用：1.6 分钟（编译 0.6、测试 0.9），没有开机和等待，负载最高 8。同一项测试每轮少 3.2 分钟。
  5. 把保留时间设成 40 秒，65 秒后查看：设备已由后台助手关机，租约已删。
- 这几轮里设备开着时空闲内存最低 61%。
- Android 没有专门对比。日志里可比的一组：都带 Release、都重新跑 4 个 Kotlin 编译任务和 8 个 lint 任务的构建，改动前三次是 14.4、15.5、15.6 分钟，改动后一次（02:18，另一个会话跑的）是 9.6 分钟；只有这一个样本。
- 没有验证的：Release 构建的前后对比（主模块是整模块编译，本来就多线程，预计基本不变）；别的工具正在用保留设备时“只放弃租约、不关机”这条只有离线回归。

## 2026-09-09 实际验证记录

- 安全脚本 24 项离线回归通过，覆盖阈值、缺失监测值、资源稳定等待、参数限制、flock 互斥、构建失败不启动设备、不重试、模拟器清理幂等、结果不能为空，以及真实轻量 Python 父子进程中止和无关进程保留。测试中的模拟器/Xcode 调用使用 Mock，没有启动模拟器。
- `host-test` 四组生产 Swift 回归全部通过，采样峰值负载 3.89，最低 system-wide memory free percentage 为 62%。日志：`.build/SafeValidationLogs/20260909-001424-96g5j1c9/`。
- 唯一一次 generic iOS device / Debug / arm64 / 未签名完整构建成功（`BUILD SUCCEEDED`），使用默认 1 job、新 Swift 参数与固定 DerivedData；采样峰值负载 6.56，最低 system-wide memory free percentage 为 62%，未触发资源保护。日志：`.build/SafeValidationLogs/20260909-001706-_k7_3mmb/`。没有为验证性能而再次构建。
- Shell 语法、Scheme XML/并行配置与 `git diff --check` 通过。未进行 iOS XCTest/UI 或真机测试；未修改出版物导入、Readium 生命周期或用户书籍。

## 2026-10-05 排队策略验证

- `python3 scripts/test_safe_ios_validation.py`：37 项离线回归通过（3.857 秒）。包括真实轻量 Python 进程之间等待锁释放、取消/超时不夺取锁、150 门槛、连续稳定等待、运行中高负载不中止、保留温控/内存保护、Gradle 空闲状态判定及本任务独立子进程识别。
- 所有 Xcode、Gradle 和模拟器调用均为 Mock；用例只启动轻量 Python 进程，不以真实高负载构建做压力测试。
- 两个安全入口与四个 Android 打包入口的 Shell 语法、`git diff --check` 通过。新 Android 入口尚未实际执行构建，不宣称 APK 已通过。

### Android 预编译设备验收（2026-10-06）

`safe_android_build.sh` 同时生成 Debug 应用和 androidTest APK。显式获得 Android 模拟器授权后，`safe_android_build.sh test` 使用上述预编译 APK，不调用第二次 Gradle。设置 `JERREADER_ALLOW_SIMULATOR=1` 以及唯一目标 `JERREADER_SIMULATOR_DESTINATION=platform=Android,serial=emulator-5580,avd=<AVD名称>`，并配置 `ANDROID_HOME`。

内部 `android_device_validation.py` 只能由共享监督器调用。模拟器以只读、无窗口、单台方式运行，继承受监督进程组；测试禁用网络，结果必须达到审核范围的用例数且无失败、跳过或漏跑。结束时只清理本次拥有的设备。开始前仍等待更严格的模拟器资源稳定条件；实际设备执行与中止记录见 [本轮验收记录](archive/VALIDATION_2026-10-07.md)。

### 2026-10-12 本轮授权例外

用户明确要求本次忽略温控与负载。命令可显式设置 `JERREADER_SESSION_ALLOW_THERMAL_THROTTLING=1` 和 `JERREADER_SESSION_ALLOW_HIGH_LOAD=1`；两个开关均默认关闭，不写入 shell 配置或项目环境。负载仍记录在日志，但不阻止本命令的入队或阶段冷却。共享串行锁、外部构建占用、内存、磁盘、显示故障保护及 30 秒资源稳定检查继续生效。这不改变后续任务默认的 150 入队门槛。

同日，其他项目两次启动设备中断打包后，用户答复“直接进行验收和打包，无需理会”。该次任务可额外设置 `JERREADER_SESSION_ALLOW_EXTERNAL_ACTIVITY=1`，允许外部构建及非本任务设备同时存在；不暂停或终止其他项目。此开关默认关闭，仅写在本次命令中并记录至摘要。本任务仍通过共享锁串行执行，单 job/worker，保留内存、磁盘、监测完整性与实际测试失败检查。选定的 iOS 设备若已被启动仍不得占用；Android 同样拒绝已占用的目标 serial。清理使用数字父进程链确认归属，避免读取外部进程完整参数造成监测超时，只关闭本任务进程及自己启动的指定设备。
