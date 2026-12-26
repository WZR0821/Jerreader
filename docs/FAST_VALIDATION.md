# Jerreader 日常验证与候选验收

在仓库根目录运行。先读 [构建保护规则](../AGENTS.md) 和 [iOS 安全验证说明](IOS_SAFE_TESTING.md)。默认一次只跑一个任务，阶段失败后先查原因。即使某项检查很快，也不并发启动第二个构建或设备。

## 小改先取第一条反馈

先运行 `scripts/safe_xcodebuild.sh doctor`。下表的每行是单独可选的入口。根据本轮改动选择需要的一行，避免把整张表串成每轮必跑清单。

| 场景 | 入口 | 范围 |
|---|---|---|
| 预览 Swift 影响 | `scripts/safe_xcodebuild.sh host-test --changed --plan` | 只打印选组、依据、变化、推迟项和后续提醒 |
| 只编 iOS 测试包 | `scripts/safe_xcodebuild.sh build-for-testing` | 以本机架构编译 iPhone 和 iPad 共用的应用、XCTest 和 UI 测试包，核验三份构建标记后结束。不传设备、模拟器授权或测试筛选，不开机、不执行设备测试 |
| 按影响跑 Swift | `scripts/safe_xcodebuild.sh host-test --changed` | 受影响的主机套件，无法确定时扩大到全部 |
| 指定 Swift 套件 | `scripts/safe_xcodebuild.sh host-test --suites reader-window,parity-fixtures` | 兼容原 JERREADER_HOST_SUITES，两种写法选一种 |
| 全套 Swift 主机测试 | `scripts/safe_xcodebuild.sh host-test` | 重新运行所有断言，成功后更新主机基线 |
| Android 快速编译 | `scripts/safe_android_build.sh compile` | 共享模块 Android 主代码和应用 Debug Kotlin，不生成设备证明 |
| Android 逻辑快检 | `scripts/safe_android_build.sh fast --changed` | 按模块选单测。也可显式选择 fast app、fast shared 或 fast both |
| 为设备准备产物 | `scripts/safe_android_build.sh device` | Debug 应用和 instrumentation APK，记录实际文件摘要，不启动设备 |
| Android 提测 | `scripts/safe_android_build.sh full` | 原默认 5 项，含两组单测、Debug Lint、Debug 和测试包 |
| Android 交付构建 | `scripts/safe_android_build.sh release` | 原 7 项，追加 Release Lint 和 Release APK，设备冒烟和交付检查另跑 |

Android 工具跟随项目 local.properties 的 sdk.dir。未配置时依次查找 ANDROID_HOME、ANDROID_SDK_ROOT 和用户默认 SDK。设备检查在排队前核对 adb 与 emulator 是否存在且可执行。

Android 不带参数继续执行原提测组合。原来的 JERREADER_ANDROID_PACKAGE_VARIANT=release 保留。档位和环境冲突会被拒绝。两端均可追加 `--plan` 预览，不启动编译、测试或设备。预览不代表预检通过。

### 按功能选最短复现

**EPUB 样式与翻页。** 首先运行下列定向单测，涵盖 XHTML 解析、书内样式和编码。通过后若涉及应用打开或阅读器行为，加做 Debug 包准备。获准进行设备验证后，检查章节切换、方向、重开、原始文件和导入副本的内容与修改时间，最后按交付要求执行 Release 流程。

```sh
scripts/safe_android_build.sh fast app --tests com.jerreader.android.reader.HtmlRootStyleNormalizerTest
```

以下命令仅预览获准后要运行的范围。实际设备使用仍需当前任务的明确授权、指定唯一目标、通过预检，并提供与当前输入匹配的包。

```sh
JERREADER_ANDROID_VALIDATION_SCOPE=classes \
JERREADER_ANDROID_TEST_CLASSES=reader.ReadiumPublicationIntegrityTest \
scripts/safe_android_build.sh test --plan
```

**扫描调框。** 先用 `host-test --suites scan-core,photo-scan-frame` 检查几何规则。在已获准的 Android 设备验收中，`library.PhotoScanFlowTest#verifyEdgeUndo` 用两张合成图核对撤销。新增 `library.PhotoScanFlowTest#verifySyntheticReturnPosition` 用 10 张合成图滚到第 9 页，各做一次取消、返回与完成，检查即时位置、重算后漂移不超过 2 dp 和旁页不变。正式扫描验收仍保留 `verifyReturnPosition` 的 31 张真照片、第 15 和 25 页、三种操作各重复三次，以及旋转、删除和原件核对。私人输入留在本机。

**跨端规则。** 同时检查 Swift 的 parity-fixtures 和 Android 的 ParityFixturesTest。字典与词表改动还要检查真实资源入包。快检结果不能证明系统字号、触摸、原件完整性或数据库迁移已通过。

## 怎样选测与复用

- 完整 Swift 主机检查、Android full 或 release 在成功且输入未变时分别保存基线。内容摘要直接覆盖工作区中的受监控文件，包括未跟踪、重命名和删除。没有依赖 Git 索引。工具链不同、基线缺失或损坏、没有可识别变化时，恢复该端全部主机或逻辑测试。用户显式筛选只证明所选范围。
- Swift 按编译源、驱动和已知运行时资源选组。共享规则和未知输入扩大范围。Android 单独修改应用模块时优先应用测试，单独改共享测试时优先共享测试，公共代码和配置保留两组。Android 单元测试不编译 instrumentation 测试源码。
- Swift 缓存键包括实际编译输入、驱动、命令参数、SDK、架构和编译器身份。命中时还要核对可执行文件摘要，随后照常启动测试。监控在进程退出时唤醒，运行中继续定期采样，异常时执行原有清理。
- Android compile 和 fast 启用严格配置缓存，保留无常驻 daemon、无项目级并行和 worker 上限。Gradle 的 UP-TO-DATE 与 FROM-CACHE 记录为复用。只有实际执行过的用例才计入本轮验收。快检使用固定的 local-check 属性，不写 APK 成功标记。需要重新跑单测时在一次独立验证阶段选择 `--no-cache`，不要用它循环重试失败。
- 每次运行单独编号。可安装产物构建标识来自稳定输入摘要，含平台、配置、工具链、依赖和共享资源。Android 产包前使旧证明失效，成功后写入 build-stamp.txt 和同名 JSON。设备与交付入口重新核对源码和实际 APK 摘要。缺新证明的历史包只能作历史记录。iOS 核对实际应用和测试包，复用旧修改时间的 xctestrun 时另核对文件和对应产物摘要。
- 默认不合并。显式设置 `JERREADER_COALESCE=1` 只合并同一工作区、相同范围与工具链、仍在等待的快检。被替代的请求留下 superseded 和退出码 3，不能视为成功。已经启动的进程、全套主机验收、设备、提测、交付及标记保留的任务不受影响。仍然按原有资源保护和主机锁串行。

## 跟着日志做判断

入口打印每次运行的绝对目录。在旧的 `.build/SafeValidationLogs/` 也能通过兼容链接查看。优先打开 `report.md`，详细数据见 `report.json`。执行状态和证据状态分开。通过的测试仍可能有截图缺口、跳过或未运行项。早期日志缺少的信息保留未知。

| 文件 | 作用 |
|---|---|
| plan.json | 主机与 Android 构建的依据、输入摘要、变更文件、执行和推迟范围 |
| summary.json、phases.jsonl | 运行号、构建标识、实际产物摘要、阶段耗时和退出状态 |
| health.jsonl、queue.jsonl | 资源采样、等主机锁、等其他构建或设备、资源稳定等待。无等待时可没有队列文件 |
| units.json、device-times.jsonl | Gradle 用例和任务来源，Android 设备的安装、样本拷贝、执行与取证耗时。按模式产生 |
| report.md、report.json | 首条错误和行号、逐方法结果、缺图、已知未执行项和范围。原日志与结果包保留供复查 |

按日期回看已结束的任务，或直接传入一组运行目录。默认输出到当前验证目录下的 Reports。可以用 `--out` 指定独立的本地报告目录。索引按日志路径、大小、更新时间及解析器版本失效，历史原件不改写。

```sh
python3 -B scripts/validation_report.py --since 20261213 --until 20261214-155319
python3 -B scripts/validation_report.py "$RUN" --compare "$PREVIOUS"
python3 -B scripts/validation_report.py "$RUN_A" "$RUN_B" --expected "$CHECKLIST"
```

后一组命令用的变量分别代表本轮、上轮、两个同候选运行目录和当版验收清单。清单为 UTF-8 文本，一行一个准确的套件或方法 ID，直接用 report.json 的 cases[].id。空行与以 # 开头的注释会忽略。例子为 `parity-fixtures`、`JerreaderUITests/SomeTests/testExample` 或 `reader.SomeTest#example`，各端单独核对。清单不可从本轮恰好通过的列表反推。不同构建、设备或产物不能拼接。未跑、仅复用、冲突结果或取证不全会给出缺口并返回非零。多次失败不自动归因于偶发问题。

比较截图时只读取显式指定两轮的 screenshots 目录。两轮设备环境和字号记录要一致。文件名明确标注 dark 或 light 的同名 PNG 可按导出标签和文件头尺寸自动配对。其他图片在两轮各放一份 screenshots.json，按相对文件名列出 page、state、size 和 theme。元数据不全列为待配对。示例如下。

```json
{"reader-night.png": {"page":"reader","state":"chapter-2","size":"1080x2340","theme":"dark"}}
```

输出新增、缺失、文件摘要变化和待配对列表。文件变化只供安排复查，不能据此判定像素回归。未导出附件时仍可根据 PARITY-SHOTS 记录检查缺图，不能声称看过原图。

## 目录与回退

文稿中的主工作区默认将新日志、Swift 主机缓存、DerivedData、SPM 检出与经过内容校验的 Xcode 输入副本放在用户 Library/Caches 下的 Jerreader/Validation 子目录，按工作区隔离。源码编辑仍在原仓库。仅同步受监控的 iOS 输入，不同步 .git、签名文件和其他个人文件。建副本前后核对内容，源文件变化时拒绝把结果算给新版本。后台构建镜像继续独立。原有 Android 两个模块的输出链接保持不变。

- 单次设 `JERREADER_BUILD_ROOT=legacy` 可回到原目录，或指定仓库外的绝对缓存父目录。构建、设备和打包使用相同设置。路径切换用于明确回退，禁止用切目录重跑失败。
- 单次设 `JERREADER_GRADLE_CONFIG_CACHE=0` 关闭 Gradle 配置缓存。Xcode 编译缓存试验按需设 `JERREADER_XCODE_CACHE=1`。Swift 主机测试加 `--no-cache` 会重新编译，Android 加它会关闭配置与构建缓存并请求重跑，Xcode 加它只关闭编译缓存。所有模式都保留固定输出目录。
- 日志保留和正式验收分开。本机 dev-gc 对主工作区的新运行日志同样保留最新 30 轮，超过 14 天才进入按轮清理候选。xcresult 另有较短的保留期限。重要验收在启动时设置 `JERREADER_KEEP_EVIDENCE=1`，会在对应日志内创建 .dev-gc-keep。系统缓存仍有被系统清理的可能，正式交付证据另行归档。
- 入口保持 12 GiB 磁盘保护，并显示同类上次成功运行的可用空间降幅。该数含其他进程影响，只作容量参考。
- 保护脚本回归使用 `python3 -B -m unittest discover -s scripts -p 'test_*validation*.py'`。测试使用临时样本和模拟命令，不启动设备。

## 设备回归先拿到短测结果

`scripts/device_regression.py` 默认只预览，不需要设备权限。它用最近最多 8 次同名记录中的成功耗时第 90 百分位安排独立测试，缺少历史时暂按 180 秒。分批预算默认 480 秒，只计用例本身，不保证整批能在 8 分钟内结束。启动、稳定等待、安装、排队、取证都另计。字号、外部材料、iOS 测试目标分开。最后一次超时或单项已超过分批预算时单列。原 scope、显式命令的顺序和正式清单保持原样。

```sh
python3 -B scripts/device_regression.py android --smoke scan
python3 -B scripts/device_regression.py android --smoke scan --only verifyEdgeUndo
python3 -B scripts/device_regression.py android --smoke learning
python3 -B scripts/device_regression.py ios --smoke learning,comic
python3 -B scripts/device_regression.py ios --smoke scan
```

- 只查一个交互时可以给单个合成组加 `--only` 和确切方法名。例如 Android 撤销调框用 `verifyEdgeUndo`，返回定位用 `verifySyntheticReturnPosition`，iPhone 放大镜用 `testTheMagnifierIsDrawnOverTheFrame`。漏拼、通配符、真实材料或跨组方法会被拒绝。其他方法在候选清单里继续待测。两项都需要时合并执行，共用一次启动。
- Android 扫描仅跑两种生成图片的流程。iPhone 扫描把项目中 fx01、fx02 两个输入的摘要和已审查记录逐一核对，复制到空临时目录，运行调框返回与放大镜，结束后清理。iPhone 合成图耗时和真实材料分开。学习页与漫画使用应用自己的测试数据和 Mock。
- 先确认已获本次模拟器授权并预告。需要运行时，仅对选定的一行临时设置 `JERREADER_ALLOW_SIMULATOR=1` 和唯一的 `JERREADER_SIMULATOR_DESTINATION`，再追加 `--run`。iPhone 目标形如 `platform=iOS Simulator,id=<UDID>`，Android 形如 `platform=Android,serial=emulator-5580,avd=<AVD>`。Android 应先已有对应版本的 device 或 full 证明。快捷入口只执行一个审核过的合成组，清除继承的真实材料路径和例外开关，仍由原安全入口独占运行。合成短测不证明真照片、真书、全清单和发布验收。
- 任意清单可用 `--names` 传以逗号分隔的选择器，也可用 Android 的 `--from-tsv` 读一轮已完成的 class-results.tsv。若原任务中途终止，TSV 只有已落盘的前缀，请以原始要求的完整清单为准。通过 `--export <新目录>` 固化各批选择器和 plan.json，避免实测后估时变化导致重新分组。只拆可独立、可换序的任务，保序或依赖前置状态的流程继续走原入口。不要把多批机械串成一次全量重跑，Android 每批冷启动都要花时间。
- 下面的示例只预览。对 Android 原生命令，将一个文件的完整单行放入 `JERREADER_ANDROID_TEST_CLASSES` 并保留 `classes`。iOS 将一行给 `JERREADER_TEST_FILTER`，按目标使用 test 或 ui-test。真书和照片留在本机，按原始验收标准单独安排。标记 diagnose 的批次先核对历史耗时、失败原因和现有超时上限。脚本不提高阈值、不重试。明确要求全量时核对原清单中每一项，不能用排批结果替代通过证据。

```sh
python3 -B scripts/device_regression.py android --names 'comic.ComicManualReadingTest,comic.ComicPublicationIntegrityTest,reader.ReaderPdfTapTranslationTest' --export .build/device-plan-example
JERREADER_ANDROID_VALIDATION_SCOPE=classes \
JERREADER_ANDROID_TEST_CLASSES="$(cat .build/device-plan-example/01-standard.txt)" \
scripts/safe_android_build.sh test --plan
```

旧记录可用 `python3 -B scripts/validation_report.py --since YYYYMMDD --index-device-times` 从指定日期起刷新本机时间索引。它只保存运行编号、测试标识、材料类别、结果和用时，不能给新候选记通过。每轮报告会列出超时和最慢方法、缺失的选择器、是否沿用 iPhone、Android 稳定等待和字号处理。Android 按组及时写入 class-results.tsv，启动后仍逐个进程核对测试包和应用戳。每次读取设备实际字号，匹配时省去写入和 2 秒等待，发生改变时仍按原流程等待并回读。

主机锁仍是互斥锁。等待者按到达时间排队，选组 Swift、Android fast 或 compile 最多提前 120 秒。已经运行的任务不会被抢占。排队进程退出时文件锁自动失效。正式候选的核对仍按同一输入、产物、设备与测试材料分别进行，未观察到某个指定方法时，即使程序返回正常，也不算通过。

## 按候选核对设备证据

先把这轮需要的设备方法写成清单，再固定候选。[device-smoke.json](device-smoke.json) 只包括上面的 iPhone 学习与漫画、iPhone 扫描、Android 扫描六个合成方法。正式验收按对应版本要求另建完整清单。分组字段为 mode、fixture、private、expected。普通安全入口的 fixture 为 null，私有材料组的 private 为 true。不能用短测的标签申报私有组。

```sh
python3 -B scripts/device_candidate.py freeze docs/device-smoke.json .build/checklist.json
python3 -B scripts/device_candidate.py check .build/checklist.json .build/SafeValidationLogs/RUN_ID_1 --out .build/results-1.json
python3 -B scripts/device_candidate.py check .build/checklist.json .build/SafeValidationLogs/RUN_ID_1 .build/SafeValidationLogs/RUN_ID_2 --out .build/results-2.json --previous .build/results-1.json
```

示例中的 RUN_ID_1 和 RUN_ID_2 要替换为实际运行目录名。已存在的目标文件不会被覆盖。每次传入本轮要对账的所有运行目录，已有日志按文件信息缓存。退出码 0 表示所列方法证据齐全，1 表示有缺口或失败，2 表示版本、产物、设备、材料、格式或输入不匹配。加 `--previous` 后，终端优先显示新增缺口、新增确认和新增失败运行，完整状态留在 JSON 中。清单以双端版本、本机 Debug APK 和 iOS 模拟器构建戳为准。设备型号、目标和实际二进制摘要在同一测试模式下必须一致。同一方法在合成图上通过，不能消除真照片上的失败。通过这份清单不代表全量、人工读图或 Release 合格。

## 独立私库试跑

本机 `python3 -B scripts/ci_validate.py plan` 只检查工程版本、依赖锁和任务定义。私库 [Jerreader-CI](https://github.com/WZR0821/Jerreader-CI) 的工作流限定在私有 main、仓库所有者、精确提交号和一次手动触发。没有推送、PR、定时、签名、发布或设备触发。两端独立选择，先核对 [免费额度](https://github.com/settings/billing) 和 [Actions 超额拦截](https://github.com/settings/billing/budgets)。总消耗上界按当前标准运行器的每分钟费率乘超时计算，Linux 35 分钟，标准 Intel macOS 49 分钟。禁止付费。没有核实额度时不要触发。工作流的确认选项不能替代账单页的实际限制。

独立快照只通过 `python3 -B scripts/ci_snapshot.py <仓库外的新目录>` 准备。它本身不会提交、推送或触发云端。二进制按 `scripts/ci_assets.json` 的审核摘要校验，拒绝符号链接、意外格式和部分敏感内容。导出后检查全部新增文件和文本变更，另做密钥扫描。禁止把本地仓库、个人配置、真实材料、日志或签名文件整体复制过去。输出目录只用于构建验证，不能代替完整工作区。镜像只缓存 Gradle 下载的依赖和发行包，单测必须实际执行。iOS 走同一个安全脚本，锁定 SwiftPM 依赖，仅跑主机测试和无签名 Debug 编译。

私库长期保持私有。决定发布时从公库当前提交创建候选分支，只移入审查过的变更，单独确认删除或重命名，排除私有工作流及历史。对准备公开的精确提交重新验收。不要直接更改私库可见性、整库镜像推送或把备份、截图、内部测试记录带到公库。
