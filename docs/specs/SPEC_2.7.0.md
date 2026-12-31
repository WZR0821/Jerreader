# Jerreader 2.7.0 (Build 84) 规格：在小说和漫画里学

- 日期：2026-12-07（第 7 节为采纳设计稿后的改动，冲突时以第 7 节为准）
- 依据：用户 12-07 “按照之前的对于学习板块的改进计划对 Jerreader 进行优化，完善学习的闭环，重点是‘把小说和漫画的内容融入学习’，另外参考漫画的汉字识别，优化一下 PDF 的识别”。“之前的改进计划”是 12-05 给用户的学习页重构思路（今天／词句本／练习／翻译，词汇状态、多处出处、漫画裁图出处）。
- 版本：大版本，`2.6.1 (83)` → `2.7.0 (84)`，两端同号。
- 原则不变：`AGENTS.md` 全部规则；书文件不可变；两端共有规则先写 `shared/parity/*.json` 再写代码；真实在线服务有 Mock，测试不联网。

## 0. 现状里要改的缺口

1. 一个词只有一行记录（`WordLookupRecord` / `WordLookupEntity`，按 `lookupKey` 唯一），再查一次就覆盖 `sentenceContext`、`sourceBookID`；没有位置，生词本回不到原文。
2. 卡片里自动计数的查词（`recordCardLookup` iOS、`recordTranslatedWord` / `countCardLookup` 安卓）传的是 `sentenceContext: nil`，之后点「加入生词本」只是给这条记录加星，所以收进生词本的词多半没有原句，复习卡也就不显示原句。
3. 漫画收藏和生词只记页码，没有气泡的位置、没有那一格画面。
4. 收藏的译文不能复习、点了不能回到原文。
5. 学习页按工具分（翻译／生词本／练习与工具／历史），看不出“今天该做什么”“在哪本书里学的”。
6. PDF 识字：安卓所有 PDF 都走整页 ML Kit，没有去注音、没有竖排阅读顺序，句子只按 。！？ 在一个 TextBlock 里切；iOS 扫描页只用 Vision 整页识字，竖排日文识得差，注音只按文字特征从结果里删，没有用到漫画管线的整页几何（分栏、注音小字、重排竖排再识字、按形状纠标点）。

## 1. 用户看到的变化

### 1.1 学习页四个页签：今天｜词句本｜练习｜翻译

默认打开「今天」。旧的「历史」并进词句本，作为一个筛选。

**今天**（一屏，主要元素在 932 pt 高的手机上不滚动可见；更矮的屏幕允许滚动）

1. 今日复习：环形进度＝今天已复习 ÷（今天已复习＋现在到期），词语和句子合计；下面两个按钮「词语 N」「句子与台词 M」（N、M 是现在到期的数量，0 时按钮置灰并写“没有到期的”）。
2. 在读：最近打开的书和漫画，最多 3 本，每本一行：书名、类型标（书／漫画）、阅读进度、`待复习 N · 词句 M`（这本书里到期的词语＋句子数；属于这本书的词语＋收藏句数）；右侧两个按钮「继续读」（打开阅读器到上次位置）和「练这本」（打开只含这本书的词语复习；这本没有到期词语时改为只含这本书的句子复习；都没有时置灰）。
3. 今天新收：今天新加入词句本的词语和收藏句个数，最多列 6 个词语小标签，点开详情。
4. 词汇状态：新词／学习中／熟悉／已掌握 四个数字，点哪个就跳到「词句本 › 词语」并按那个状态筛选。
5. 一切为空时显示一句引导：“在书或漫画里点一句话，卡片『更多』里可以加入生词本、收藏译文。”

**词句本**

- 顶部分段：词语｜句子与台词｜语法。
- 筛选行：「书」菜单（全部，或列出有词句的每本书和漫画）；词语段另有「状态」菜单：全部（不含已忽略）／新词／学习中／熟悉／已掌握／已忽略／最近查过（＝旧「历史」：所有 `isInHistory` 的词，按最近查的时间倒序、按天分组，带「清空历史」）；词语段还有「拟声词」开关（只看在漫画拟声词卡里查过的词，即有 `isSoundEffect` 出处的词）。句子段有「来源」菜单：全部／小说原句／漫画台词。
- 搜索框保留，搜词、读音、释义、原句和书名。
- 词语行：词、读音、首条释义、状态小标签、`在 X 本书里见过 Y 次`（Y＝所有出处 `seenCount` 之和，没有出处时不显示这句）；有漫画出处的行在右侧显示最近一张裁图缩略图（44×44 pt / dp，圆角）。
- 句子行：原句（漫画行左侧是裁图缩略图）、译文、书名；行尾「回到原文」（这本书还在书架上且有位置时才显示）。
- 导出菜单保留（CSV、Markdown、Anki TSV），Anki TSV 两端统一成 iOS 现有格式（`#separator:tab` 等四行头，列 `Front\tBack\tContext\tTags`，Context 用最佳出处的原句）。
- 语法段就是原「语法知识库」的列表和详情，原样搬来。

**词语详情**（`WordRecordDetailView` / `WordRecordDetailScreen` 扩展）

- 顶部状态：显示当前状态，菜单「标为已掌握」「忽略这个词」「恢复自动」（有标记时）。
- 出处：`在 X 本书里见过 Y 次`，下面按最近时间列出全部出处（最多 30 条）：漫画出处是裁图（宽度占满、最高 180 pt/dp）＋台词；书的出处是原句，词本身加粗或加底色；每条下面是书名、日期和「回到原文」。
- 原有的释义、例句、AI 分析、朗读等保持。

**练习**

- 词卡复习：可选范围「全部／某本书」。卡片正面：词（大字）、状态标签、最佳出处（漫画：裁图＋台词；书：原句，词加底色，下面书名）。背面：读音、释义、出处那句的译文（有就显示）、朗读按钮、三档评分。每组最多 10 个，次序照旧（按到期时间）。被标为已掌握或忽略的词不进队列。
- 句子与台词复习（新）：收藏的译文进入同一套 1/3/7/14/30/60 天阶梯。正面：漫画是裁图＋原台词，书是原句；背面：译文、书名、朗读、「回到原文」、三档评分。从未复习过的收藏句视为现在到期。每组最多 10 句。
- 原句练习卡（挖空）、阅读成长报告、困惑地图保留，排在下面。
- 「练这本」打开的复习在标题里写书名。

**翻译**：不变，挪到最后。

### 1.2 阅读器和漫画里的变化（内容进学习）

- 卡片里自动计数的查词、卡片「查词」、「加入生词本」都带上这句原文，并记一条出处（书、位置、原句、卡片译文；漫画再加页码、气泡区域和裁图）。
- 漫画拟声词卡查到的词记一条 `isSoundEffect` 出处（带裁图）。
- 「收藏译文」在漫画里记下页码、区域和裁图；在书里照旧记位置。
- 卡片里已有的“第 N 次查”提示后面，若这个词在词句本里，加上状态，如 `第 3 次查 · 上次 昨天 · 学习中`（`lookup_hint.json` 不改，状态由调用方拼接）。

### 1.3 回到原文

- 词的出处、收藏句、语法笔记：书打开到那个位置（`initialLocatorJSON` / `EXTRA_INITIAL_LOCATOR`，与语法知识库已有做法相同）；漫画打开到那一页。
- 书已不在书架上时不显示按钮。

## 2. 数据

### 2.1 出处 `WordEncounter`

一条出处＝在某本书某个位置遇到某个词一次（同一处再遇到只更新时间和次数）。

| 字段 | iOS `WordEncounterRecord`（SwiftData） | 安卓 `WordEncounterEntity`（表 `word_encounters`） | 说明 |
|---|---|---|---|
| 主键 | `id: UUID` unique | `id: String` PK（UUID 字符串） | |
| 去重键 | `encounterKey: String` unique | `encounterKey` unique index | 见下 |
| 词 | `lookupKey: String` | `lookupKey`（index） | 对应词记录的 `lookupKey` |
| 书 | `bookID: UUID?`、`bookTitle: String?` | `bookId: String?`（index）、`bookTitle: String?` | |
| 类型 | `sourceKindRawValue: String`（`book`／`comic`） | `sourceKind: String` | |
| 拟声词 | `isSoundEffect: Bool` | `isSoundEffect: Boolean` | 来自漫画拟声词卡 |
| 原句 | `sentence: String?` | `sentence: String?` | 书：这句原文；漫画：这个气泡（已改字的用改过的） |
| 译文 | `translation: String?` | `translation: String?` | 卡片当时的译文，可空 |
| 位置 | `locatorJSON: String?` | `locatorJson: String?` | 书：句子位置；漫画：页面 locator |
| 漫画页 | `pageIndex: Int?` | `pageIndex: Int?` | 从 0 起 |
| 区域 | `regionJSON: String?` | `regionJson: String?` | `{"x":0.12,"y":0.30,"w":0.10,"h":0.25}`，相对整页 0–1，左上为原点 |
| 裁图 | `cropFileName: String?` | `cropFileName: String?` | 见 2.4 |
| 时间 | `firstSeenAt`、`lastSeenAt: Date` | `firstSeenAtEpochMillis`、`lastSeenAtEpochMillis` | |
| 次数 | `seenCount: Int` | `seenCount: Int` | |

- `encounterKey`：`shared/parity/word_encounter.json` 的 `key` 规则（`"lookupKey|bookId|pageIndex|sentence"`，空值写空串，原句先 NFC 再去掉所有空白，取 UTF-8 的 SHA-256 小写十六进制）。iOS 的 `bookId` 用 `bookID.uuidString`，安卓用书的 id 字符串（两端各自一致即可，夹具只核对算法）。
- 写入：同键已存在 → `lastSeenAt = now`、`seenCount += 1`，原来为空的 `translation`、`cropFileName`、`regionJSON`、`locatorJSON` 补上；不存在 → 新建 `seenCount = 1`。
- 每个词最多 30 条，超出按夹具 `prune` 规则删最旧的（连同裁图文件）。
- 删除词（取消收藏且不在历史、或清空历史连带删除的那些词记录）时，删掉它的全部出处和裁图。只取消收藏、词还在历史里时出处保留。
- “最佳出处”按夹具 `best` 规则；“词属于某本书”按夹具 `belongs` 规则（任一出处在这本书，或旧字段 `sourceBookID` 是这本书）。

### 2.2 词汇状态

- 状态是算出来的，不单独存：`VocabularyStatus.of(review)`，规则和用例在 `shared/parity/word_status.json`：`mark == "ignored"` → 已忽略；`mark == "known"` → 已掌握；没答过题 → 新词；`step ≥ 4`（下一个间隔 ≥ 30 天）→ 已掌握；`step ≥ 2` → 熟悉；否则学习中。
- 手动标记存在复习状态 JSON 里新加的可选字段 `mark`（`"known"`／`"ignored"`／缺省）：iOS `WordReviewState.mark: String?`；安卓 `WordReviewState.mark: String?` 和 `WordReviewCodec` 读写 `"mark"`。旧数据没有这个字段＝无标记。
- 到期：`isDue = !paused && mark ∉ {known, ignored} && dueAt <= now`（夹具 `due`）。所有复习队列和到期计数都用它。
- 显示名：新词、学习中、熟悉、已掌握、已忽略。颜色沿用 `docs/specs/DESIGN_2.0.md`：已掌握用玉色（jade），学习中用主题色，熟悉用琥珀／暖色，新词用中性墨色，已忽略用浅灰。
- 状态只对词句本里的词（`isFavorite`）有意义；「最近查过」里没收藏的词不显示状态标签。

### 2.3 收藏句（`TranslationFavoriteRecord` / `TranslationFavoriteEntity`）新增字段

| iOS | 安卓列 | 说明 |
|---|---|---|
| `reviewData: Data?` | `reviewJson TEXT` | 与词语同一个 `WordReviewState` JSON，空＝没复习过、现在到期 |
| `sourceKindRawValue: String = "book"` | `sourceKind TEXT NOT NULL DEFAULT 'book'` | `book`／`comic` |
| `pageIndex: Int?` | `pageIndex INTEGER` | |
| `regionJSON: String?` | `regionJson TEXT` | 同 2.1 |
| `cropFileName: String?` | `cropFileName TEXT` | 同 2.4 |

### 2.4 漫画裁图

- 取卡片对应文字块的范围（iOS `MangaReadBlock.bounds`，安卓 `ComicCardState.block` 的范围），四边各外扩块宽／高的 15%，夹在整页内；从当前页的原图（不是擦字后的图）裁出，长边缩到不超过 640 px，JPEG 质量 0.8。
- 存到应用自己的数据目录：iOS `Application Support/LearningMedia/<UUID>.jpg`，安卓 `filesDir/learning_media/<UUID>.jpg`；只存文件名。
- 裁图在后台做，失败只记日志、不挡保存。
- 删除出处或收藏句时，若没有别的记录用这个文件就删除它。

### 2.5 迁移

- iOS：新增 `JerreaderSchemaV3`（版本 3.0.0，`models` 是当前活的类型加 `WordEncounterRecord`）；把现在的 V2 改为冻结：`JerreaderSchemaV2` 内嵌当前 7 个模型的完整副本（照 V1 的写法，属性逐字照抄现有定义，不加新字段）；迁移计划 V1→V2→V3 都是 lightweight。新增迁移测试：用冻结的 V2 建库写入词、收藏句、语法笔记，用正式迁移计划打开，数据都在，新字段为默认值。
- 安卓：Room `version = 10`，`MIGRATION_9_10`：建 `word_encounters`（列见 2.1，`encounterKey` 唯一索引，`lookupKey`、`bookId` 普通索引）；`translation_favorites` 加 2.3 的五列。导出 `androidApp/schemas/.../10.json`。若已有 MigrationTestHelper 用法就加 9→10 测试，没有就加一个直接在 9 版 SQL 上跑迁移再用 DAO 读的测试。

### 2.6 备份

- iOS：`BackupRecords` 加可选 `encounters: [BackupEncounter]?`；`BackupFavorite` 加 2.3 的可选字段；裁图作为 `LearningMedia/<文件名>` 条目放进备份（只放被引用的）。恢复时照现有做法把 `bookID` 换成恢复后的书 id，复制裁图。备份格式版本号不变（新字段都是可选的，旧备份照样能恢复）。
- 安卓：`learning/records.json` 加 `encounters` 数组，收藏句加同样字段；裁图放 `learning/media/<文件名>`；恢复同上。`ARCHIVE_VERSION` 不变。
- 两端都加往返测试：一个书出处、一个带裁图的漫画出处、一个带复习状态和裁图的漫画收藏句，备份再恢复后字段和裁图字节都一致。

## 3. PDF 识字（参照漫画识字）

### 3.1 两端同一套行选择规则（P-A）

- 把 iOS `PDFOCRTextSelector`（`Jerreader/Features/Reader/PDFTextSelection.swift`）的规则移到共享 Kotlin（`shared/src/commonMain/kotlin/com/jerreader/shared/pdf/PdfOcrTextSelector.kt`）：最近行、注音行判定和剔除（`isLikelyRubyAnnotation` 的文字和几何条件）、竖排判定（`isVerticalFlow`）、同一流（`belongsToSameFlow`）、阅读顺序（竖排从右到左、从上到下）、段落窗口、按字比例裁行框、句子＝在拼好的段落里用句子切分器找点到的那句（共享里没有切分器就照 iOS `ReaderSentenceSegmenter` 的规则写一个并纳入夹具）、纸质模式分栏。
- 新夹具 `shared/parity/pdf_ocr_selection.json`：输入是识字行（文字＋相对整页的框）、点按位置、模式（句子／段落）、语言、纸质模式；输出是选中的文字和用到的行号。iOS 由单元测试（或 host-test，看哪种能编译 `PDFTextSelection.swift`）逐条跑，安卓由 `ParityFixturesTest` 跑。用例至少覆盖：横排换行接句、跨句不吞下一句、竖排多列从右到左、注音行被剔除（横排上方、竖排右侧）、纸质双栏、点在两列之间取最近、段落模式只取同一组。
- 安卓 `PdfTapTranslationController` 改为：ML Kit 的 `Text.Line`（不再按 TextBlock）转成识字行，交给共享选择器；保留现有的缓存、上下文、跨页和关卡片时取消。

### 3.2 竖排扫描页按漫画的办法识字（P-B）

- 判定：页面经 Vision（iOS）／ML Kit（安卓）识字后，若竖排行占多数（`isVerticalFlow` 判定），或识字结果里日文字符很少而页面几何（漫画管线的 `MangaPageAnalysis` 字形分析）显示是竖排字列，就走竖排列识字。
- 竖排列识字：用漫画管线的整页几何把字形墨块排成列（注音小字按 `analyzeGlyphs` 的规则标出、不进列），每列用 `MangaTextCrops.glyphsOnly` 的去注音裁图，`restackedVertical` 重排成横行，再识字（iOS 先 Live Text、再 Vision；安卓 ML Kit 日文），识出的字用 `MangaTextPolicy.repaired`（有字格形状就按形状纠省略号、破折号）。每列得到一条识字行（文字＋列框），交给 3.1 的选择器。结果按页缓存。
- 横排页不变。
- 评测：在仓库外建评测（本机评测目录，不进仓库），用自己写的日文段落（不放受版权保护的书）合成竖排带注音的扫描式页面（多种字号、轻微模糊和噪点、轻微倾斜），量字错误率和点按取句正确率，新旧对比；横排真扫描页抽样确认不退步。数字写进发版记录。

## 4. 两端分工和次序

1. 数据层：iOS（2.1–2.6）和安卓（2.1–2.6）并行，各自跑单元测试、夹具和迁移测试。
2. 学习页和阅读器接入：iOS 和安卓并行（1.1–1.3）。
3. PDF：安卓＋共享（3.1）和 iOS（3.2）并行；然后安卓 3.2。
4. 两端完整回归（iOS 主机回归、单元、全部界面测试组；安卓构建、单元、模拟器全量含真书和 Release 冒烟），修问题，打包。

## 5. 测试要求

- 夹具：`word_status.json`、`word_encounter.json`、`pdf_ocr_selection.json` 两端都跑。
- 单元：出处写入、去重、30 条上限、删除连带、状态标记、到期过滤、收藏句复习、裁图写入和删除、迁移、备份往返。
- 界面（iOS `JerreaderLearningUITests`、安卓 `LearningUiParityTest`，学习页种子数据扩成：一本书一本漫画；新词、学习中、熟悉、已掌握、已忽略各一个词；书出处和带裁图的漫画出处；书收藏句和漫画收藏句；一条语法笔记）：四个页签、今天页数字、状态筛选、拟声词筛选、句子来源筛选、词语详情出处和回到原文、标为已掌握后状态变化、词卡复习显示裁图、句子复习、「练这本」只出这本书的词；深色和大字号各截一次图。一屏测试（`JerreaderOneScreenUITests`）若覆盖学习页，今天页照样要过。
- 阅读器：书卡片加入生词本后词句本里有原句和出处、回到原文落在那句；漫画卡加入生词本和收藏后有裁图；拟声词卡出处带 `isSoundEffect`。
- 使用说明（`AppGuideView` / `AppGuideScreen`）里学习页的介绍改成四个新页签。

## 6. 不做的

- 正文里给查过的词画淡点线、已知词比例、Anki 直连、Yomitan 词典导入、漫画读音（保留被抹掉的振假名当读音）、长难句卡和语法自动归档、读前预习。
- 不改翻译页。

## 7. 采纳设计稿（`LEARNING_DESIGN_2.7.0.md`，12-07）后的改动——与上文冲突时以本节为准

### 7.1 数据层（第一阶段就要做）

1. **出处加 `surface`**：`WordEncounterRecord.surface: String?` ／ 列 `surface TEXT`，词在这句里的原样写法（如「躊躇わず」里的「躊躇わ」；拿不到就存卡片上选中的文字）。不进 `encounterKey`。备份同步。
2. **旧数据回填**：升级后第一次启动做一次（标记键 `learning.encounterBackfill.v1`，iOS `UserDefaults`，安卓 `SharedPreferences`）：每个 `sentenceContext` 非空的词记录生成一条出处：`bookID`/`bookTitle` 取 `sourceBookID`/`sourceBookTitle`，`sentence` 取 `sentenceContext`，`sourceKind` 看那本书是不是漫画（书不在了就记 `book`），`firstSeenAt = createdAt`、`lastSeenAt = lastLookedUpAt`、`seenCount = 1`，没有位置和区域。已经有同键出处的跳过。回填在后台做，不挡启动。
3. **“新”和“到期”分开**（`word_status.json` 的 `due`、`newAllowance`、`session`）：从没答过的词和句是“新”，不算到期；每天按额度进复习（词 10、句 5）。`introducedToday`＝第一次作答落在今天（本地日期）的条数，从复习记录算，不另存。2.3 里“空＝现在到期”作废：空＝新。
4. **再查反馈**（`word_status.json` 的 `relookup`）：词句本里的词（`isFavorite`）在阅读器或漫画里被计数查词或「查词」查到时，用这次更新前的 `lastLookedUpAt` 判断“今天第一次”，按夹具改复习状态（降一级、立即到期、清掉 known 标记；ignored 不动；新词不动）。返回是否生效，界面据此在提示行末尾加「已排进今天的复习」。
5. **恢复备份后重算 `encounterKey`**（书 id 换了），重算后撞键的合并（`seenCount` 相加、时间取最早和最晚、空字段互补）。
6. **裁图只给收下的存**：只有收藏的词（加入生词本那一刻）和收藏句存裁图；普通计数查词的漫画出处只存页码和区域。在卡片上「加入生词本」时，给这次的出处补裁图。
7. **30 条上限保留最早一条**（`word_encounter.json` 的 `prune`）。
8. **复习卡出处轮换**（`word_encounter.json` 的 `rotate`）：按已作答次数在这个词的出处里轮换；有书筛选时只在那本书的出处里轮换。
9. **单条出处可删**（词语详情左滑），删时连带裁图。
10. **复习组**按夹具 `session` 组：先到期后新、每组词 ≤10 句 ≤5、按书分组（最近读的书先出；一个词归它最近一条出处的书，没有出处用 `sourceBookID`），组内先词后句。

### 7.2 界面（第二阶段）

- **今天**只有一个实心按钮「开始复习 · N」（N＝本组张数），上面环形＝今天已复习 ÷（已复习＋到期＋今天还能新学的），小字「到期 X · 新 Y」；为 0 时置灰写「今天的做完了」。下面：在读（最多 3 行，封面小图、书名、进度、`待复习 N · 词句 M`，描边按钮「继续读」「练这本」）；最近收下（「新收 N」：上次复习之后收的词，最多 6 个小标签；「查过多次、还没收 N」：近 7 天在两处以上不同出处查过、没收藏的词，标签带「＋」一点即收）；一行 `词句本 213 · 已掌握 41 ›`。四个状态数字和「词语 N／句子与台词 M」两个按钮不放在今天页。空状态一张纸卡加「去书架」。
- **词句本**：分段 词语｜句子与台词｜语法；书架条（横向滚动：「全部」＋每本有词句的书的封面小图和数量，按最近活动排序；选中一本时列表上方一行 `《书名》 48 词 · 7 句 · 待复习 6`，右侧「练这本」「继续读」）；词语段状态条 新词｜学习中｜熟悉｜已掌握（带数字，可点选），「已忽略」「最近查过」「拟声词」在右侧筛选菜单；缩略图按“有没有裁图”显示，不按是不是漫画。
- **词语详情**：状态和菜单 → 释义 → 出处（倒序，最早一条标「初见」，左滑删除）→ AI 分析等。
- **复习卡**：词（无裁图）正面＝词、状态、原句（`surface` 加底色，没有就加粗词本身出现的地方）、书名；词（有裁图）正面＝词、状态、裁图；台词（有裁图的收藏句）正面只有裁图；句子正面＝原句和书名。背面：读音、释义（词）、识字原文（有裁图时）、译文、朗读、「回到原文」、三档评分。没有出处的旧词正面只有词。结束页：一行结果、实心「继续读《本组词句最多的那本》」、文字按钮「再来一组」（还有可复习的才显示）。
- **练习**：词语复习、句子与台词复习（各带范围：全部／某本书）→ 原句挖空 → 阅读成长报告 → 困惑地图。
- **阅读器卡片**：提示行 `第 3 次查 · 上次 昨天 · 学习中`，再查反馈生效时末尾加 ` · 已排进今天的复习`；新增一行「上次见：」＋这个词另一处出处的原句前 20 字＋书名（漫画带缩略图），点了进词语详情；没有别处出处不显示。单词查词结果里「加入生词本」放第一层（窄卡放不下时才进「更多」）。
- **漫画回到原文**：翻到那一页，气泡区域描框闪一下（约 1 秒）。
