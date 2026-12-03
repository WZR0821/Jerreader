# Jerreader 2.2.2 (Build 78) 双端真实漫画实测修复与发布记录

- 发布日期：2026-12-02
- 版本号：`2.2.2`（`build 78` / `versionCode 78`）
- 基线版本：`2.2.1 (77)`

## 1. 真实漫画样本与点按核验范围

在仓库外临时目录准备了 3 本年代、色彩、排布与语言截然不同的公开授权真实漫画（未提交至仓库）：

1. **现代全彩横排日漫**（Pepper&Carrot Episode 06 日文版，CC-BY 4.0，9 页）：无黑边手绘纯白气泡、连体气泡、爆裂锯齿拟声气泡、多行错位横排日文。
2. **1941 黄金时代复古泛黄彩漫**（Captain Marvel Adventures #5，Public Domain，10 页）：泛黄网点纸底（灰度 P90 ≈ 204）、橙底黑框旁白框、全大写手写英文、贴近人物插画的连体气泡。
3. **1974 复古灰纸扫描黑白竖排日漫**（Garo 1974 鈴木翁二，10 页）：低对比灰纸扫描（纸底灰度 P90 ≈ 213）、淡墨竖排气泡、紧凑多列无框竖排长旁白、手绘拟声词。

核验手段：
- **生产代码几何 + Vision OCR 探针**（3 本书 5 个代表页共 26 处高难度点位）；
- **Android QA 模拟器（`JerreaderQA_API35_20261007`，Release `x86_64` 包）真实导入、点按操作与修复前后 11 处点位截屏视觉核验**。

## 2. 实测暴露问题与双端根治方案（以 iOS 端为准，双端 1:1 对齐）

| 编号 | 问题现象（2.2.1 实测） | 根因定位 | 2.2.2 修复方案（iOS + Android 同步） |
| --- | --- | --- | --- |
| BUG-1 (P0) | 横排多行日文（如 Pepper&Carrot 4 行横排）被误判为竖排，经 `restackedVertical` 重排后变成彻底乱码或报“这里没认出字”；修复过程中亦防备紧凑多列竖排因汉字左右偏旁干扰误判为横排 | `analyzeGlyphs` 仅靠 `columns.count <= rows.count` 判断方向，多行横排错位字符 X 投影糊成 1 宽列；反之紧凑竖排汉字左右偏旁也会桥接相邻列 | 在 `MangaTextGeometry.swift` / `MangaTextGeometry.kt` 中升级 `analyzeGlyphs`：校验行列簇跨度纯净度 + 包围盒长宽比保护 + 中心距 `>= 0.75 * size` 的独立字近邻投票（过滤汉字左右/上下偏旁干扰）；并对粘连多列/多行自动以 `gap = 0.42 * size` 细化行/列中心 |
| BUG-2 (P0) | 复古灰纸扫描漫（Garo P90≈213）与泛黄彩漫（Captain Marvel P90≈204）大量气泡漏检、淡墨断字、OCR 识别空串；橙底旁白框完全无反应 | `MangaPageAnalysis` 硬编码 `whiteThreshold = 200` / `inkThreshold = 160`；无彩色底框局部归一化；OCR 裁图未对低对比扫描件拉伸 | ① `MangaPageAnalysis` 统计灰度 P90，当 `150 <= P90 < 238` 时自适应调整 `whiteThreshold` / `inkThreshold`（纯白数字页 `P90 >= 238` 保持 `200 / 160` 零回归）；② 全彩页无黑边纯白气泡在常规封闭失败后追加 `244` 高阈值局部封闭；③ 新增 `MangaTextLocator.coloredBoxAnalysis` 对非白彩底旁白框做局部拉伸与定位回退（`MangaTextReader.swift` / `MangaPageTextReader.kt`）；④ `MangaTextCrops` 对低对比扫描件自动做柔和白底/黑墨拉伸 |
| BUG-3 (P0) | 自由文字聚类在灰纸/复杂画作页失控：Garo P05 旁白选区扩张至整页 85%，Captain Marvel 底部气泡向下穿透吞掉整格人物插画，Pepper&Carrot 爆裂气泡左吞天空 | `freeTextCluster` 的 `hasBarrierBetween` 只认 `> 0.2 * pageWidth` 的巨型黑块且 `<= size` 跨距不查屏障；聚类扩张无宽高与面积上限 | 强化 `hasBarrierBetween`（将非字形且 `dimension > max(2.2 * size, 0.08 * pageWidth)` 的细轮廓/框线也视为屏障），对 `> 0.35 * size` 的全部连接启用屏障检查；候选按距点击点由近及远排序，增加单块包围盒宽/高 `<= 55%`、面积 `<= 22%` 硬上限 |
| BUG-4 (P1) | 极高选区（如占屏 85%）下，漫画浮动翻译卡片被压扁导致提示正文与「重新翻译 / 翻译设置」按钮完全消失 | 漫画卡片包含原文行与三枚操作胶囊（仅头部+原文区已占 ~200pt/dp），但最小高度仍沿用纯文本 `108pt` / `132dp` | 将漫画模式 `minimumCardHeight` 在 iOS (`EPUBReaderView.swift`) 与 Android (`ComicReaderActivity.kt`) 统一提升至 `min(240, safeSpan)`，确保任何选区高度下译文/错误区与按钮均完整可见 |
| BUG-5 (P1) | 点击页边 `12%–18%` 的无框旁白或靠边气泡（如 Garo P03 左上 `x=14.5%`、Pepper&Carrot P03 右侧 `x=81%`）误触发翻页或无响应 | 双端边缘快速翻页热区均为 `max(64, width * 0.18)`，过宽侵占高频靠边台词区 | 双端同步收窄边缘快速翻页热区至 `max(44, width * 0.12)`（`ComicReaderHost.swift` / `ComicReaderActivity.kt`），保留单手边缘翻页并把 `12%–18%` 区域还给点按识字 |

## 3. 新增跨端共享对拍用例

已向 `shared/parity/manga_text.json` 补充 4 组覆盖上述真实场景的合成对拍页（`manga-text` 检查项从 215 项扩至 **241 项**），并在 `scripts/test_manga_text.swift` 与 `MangaTextParityTest.kt` 同步接入 `coloredBoxAnalysis` 回退路径，双端 241/241 全过：
1. `staggered multi-line horizontal japanese balloon stays horizontal`
2. `low-contrast vintage gray scan finds balloon and dark ink`
3. `coloured narration box stretches locally on tap`
4. `free text stops at thin balloon outline instead of leaking across`

## 4. 验收结果汇总

| 验收项目 | 结果 | 日志/证据路径 |
| --- | --- | --- |
| iOS `host-test`（10 套，含 241 项 `manga-text` 对拍） | 通过（10/10） | `.build/SafeValidationLogs/20261202-004307-08067hh9/summary.json` |
| iOS 模拟器 XCTest（`YomiReader QA iOS 18.2`） | 通过（364 passed, 3 skipped, 0 failed） | `.build/SafeValidationLogs/20261202-004612-1iu30rxy/summary.json` |
| iOS Release `arm64` 构建与未签名 IPA 封装 | 通过 | 后台任务 `20261202-005546-ipa` / `.build/SafeValidationLogs/20261202-005547-0mgkjhlb` |
| Android Release 全量构建与主机单元测试（含 241 项 `MangaTextParityTest`） | 通过 | `.build/SafeValidationLogs/20261202-010023-gybyyva9/summary.json` |
| Android QA 模拟器 3 本真实漫画 11 点位复测与截屏核验 | 通过（11/11 命中，选区/识字/卡片视觉均已核验） | `/Users/Shared/JerreaderBuilds/2.2.2-manga-qa/screenshots/after_android/` |
| Android QA 完整设备测试 + Release 离线冒烟（`JerreaderQA_API35_20261007`） | 通过（46 项核心回归 + 13 组 UI 集成 + Release 离线冒烟全过） | `.build/SafeValidationLogs/20261202-020307-gxo1cu_b/summary.json` |
| Android 正式 `arm64-v8a` Release APK 校验封装 | 通过（签名与 2.2.1 一致、0 重复类、`debug_fixture=false`） | `dist/Android/Jerreader-Android-2.2.2-build78-20261202-022439-release.apk` |
| LiveContainer 本地安装页发布与三端 HTTP 下载 SHA-256 校验 | 通过（`127.0.0.1` / `RaydondeMacBook-Pro.local` / `192.168.3.6` 哈希完全一致） | `http://RaydondeMacBook-Pro.local:8787/lc/` |

## 5. 正式交付产物

- **iOS 未签名 `arm64` IPA**：
  - 路径：`dist/iOS/Jerreader-2.2.2-build78-20261202-005946-unsigned.ipa`
  - SHA-256：`1cf4ac55d49a2b3a05f4b013b9bb66aff44b55a4b6f664106c7e6fc20cd73aea`
  - LiveContainer 安装页：`http://RaydondeMacBook-Pro.local:8787/lc/`（局域网直连 `http://192.168.3.6:8787/lc/`）
- **Android 正式 `arm64-v8a` Release APK**：
  - 路径：`dist/Android/Jerreader-Android-2.2.2-build78-20261202-022439-release.apk`
  - 大小：`42,624,946` 字节
  - SHA-256：`3c590725fedd54b491324d152289644d438b00c05e10f958a1b091ae5ec54390`

## 6. 未实测边界说明

- 未在物理 iPhone / 物理 Android 真机上进行人工触控与系统级离线语言包下载联调（iOS 与 Android 均在无窗口 QA 模拟器完成全量自动化与实操截屏核验）。
- 未连接付费在线 AI / 云端视觉模型 API 执行线上端到端出图翻译验证。
