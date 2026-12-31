# 文档目录

## 使用

- [使用说明](USER_GUIDE.md)：每个功能怎么用，数据怎么存
- [已知限制](KNOWN_LIMITATIONS.md)
- [更新日志](../CHANGELOG.md)

## 开发

- [架构说明](ARCHITECTURE.md)
- [维护说明](MAINTENANCE.md)：配置、协议和日常维护
- [产品需求文档](PRD.md)
- [Android 构建与交付](android/BUILD_AND_PACKAGE.md)
- [iOS 低负载验证](IOS_SAFE_TESTING.md)
- [日常验证与候选验收](FAST_VALIDATION.md)
- [第三方许可](licenses/)

两端版本号通常保持一致：iOS 在 `Jerreader.xcodeproj` 的 `MARKETING_VERSION` / `CURRENT_PROJECT_VERSION`，Android 在 `androidApp/build.gradle.kts`。1.7.1 是只打了 Android 包的修复版，没有单独发布；2.0.0 起两端重新同号。

## 各版维护记录

每版改了什么、怎么验证、没验证什么。

- [3.0.0 RC2](releases/RELEASE_3.0.0_2026-12-29.md) · 2026-12-29
- [2.11.1](releases/PATCH_2.11.1_2026-12-14.md) · 2026-12-14
- [2.11.0](releases/PATCH_2.11.0_2026-12-14.md) · 2026-12-14
- [2.10.3](releases/PATCH_2.10.3_2026-12-13.md) · 2026-12-13
- [2.10.2](releases/PATCH_2.10.2_2026-12-12.md) · 2026-12-12
- [2.10.1](releases/PATCH_2.10.1_2026-12-12.md) · 2026-12-12
- [2.10.0](releases/RELEASE_2.10.0_2026-12-11.md) · 2026-12-11
- [2.9.0](releases/RELEASE_2.9.0_2026-12-08.md) · 2026-12-08
- [2.8.0](releases/RELEASE_2.8.0_2026-12-08.md) · 2026-12-08
- [2.7.0](releases/RELEASE_2.7.0_2026-12-07.md) · 2026-12-07
- [2.6.1](releases/RELEASE_2.6.1_2026-12-05.md) · 2026-12-05
- [2.6.0](releases/RELEASE_2.6.0_2026-12-05.md) · 2026-12-05
- [2.5.0](releases/RELEASE_2.5.0_2026-12-05.md) · 2026-12-05
- [2.2.3](releases/RELEASE_2.2.3_2026-12-03.md) · 2026-12-03
- [2.2.2](releases/RELEASE_2.2.2_2026-12-02.md) · 2026-12-02
- [2.2.1](releases/RELEASE_2.2.1_2026-12-01.md) · 2026-12-01
- [2.2.0](releases/RELEASE_2.2.0_2026-11-30.md) · 2026-11-30
- [2.1.0](releases/RELEASE_2.1.0_2026-11-23.md) · 2026-11-23
- [2.0.2](releases/RELEASE_2.0.2_2026-11-22.md) · 2026-11-22
- [2.0.1](releases/RELEASE_2.0.1_2026-11-20.md) · 2026-11-20
- [2.0.0](releases/RELEASE_2.0.0_2026-11-19.md) · 2026-11-19
- [1.7.1](releases/RELEASE_1.7.1_2026-11-18.md) · 2026-11-18
- [1.7.0](releases/RELEASE_1.7.0_2026-11-17.md) · 2026-11-17
- [1.6.0](releases/RELEASE_1.6.0_2026-11-16.md) · 2026-11-16
- [1.5.0](releases/RELEASE_1.5.0_2026-11-12.md) · 2026-11-12
- [1.4.1](releases/HOTFIX_1.4.1_2026-10-17.md) · 2026-10-17
- [1.4.0](releases/HOTFIX_1.4.0_2026-10-16.md) · 2026-10-16

## 规格与设计

源码注释里写的 `docs/SPEC_*.md`、`docs/DESIGN_2.0.md` 现在都在 `docs/specs/`。

- [Jerreader 3.0.0 界面大改规格](specs/SPEC_3.0.0_UI.md)
- [Jerreader 2.10.0 (88) 规格：3.0.0 之前最后一个大版本](specs/SPEC_2.10.0.md)
- [Jerreader 2.9.0 (87) 规格：3.0.0 第一步](specs/SPEC_2.9.0.md)
- [Jerreader 2.8.0 规格草案：iOS 液态玻璃](specs/SPEC_2.8.0.md)
- [Jerreader 2.7.0 学习设计：在书里学，回书里用](specs/LEARNING_DESIGN_2.7.0.md)
- [Jerreader 2.7.0 (Build 84) 规格：在小说和漫画里学](specs/SPEC_2.7.0.md)
- [Jerreader 2.2.0「漫画翻译」实施规格](specs/SPEC_2.2.0.md)
- [Jerreader 2.1.0「摆上台面」实施规格](specs/SPEC_2.1.0.md)
- [Jerreader 2.0 设计规范「纸墨」](specs/DESIGN_2.0.md)

## 历史资料

[archive](archive/) 里是早期的规划、复查、交接和验收记录，只作留档，内容不代表当前版本。
