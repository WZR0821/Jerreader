# Jerreader 2.11.1（93）· Calibre EPUB 根样式兼容

2.11.0（92）已完成本地交付。双端修复、专项验收与本地打包已完成。详见[试用验证报告](../releases/PATCH_2.11.1_2026-12-14.md)。对外仍计划随 3.0.0 提供，原有 2.11.0 安装包保留。

感谢 [yumirong11-web 的 PR #4](https://github.com/WZR0821/Jerreader/pull/4) 对重复属性的定位、内存处理方案和回归用例。[原提交](https://github.com/WZR0821/Jerreader/pull/4/commits/4ff1edb05ea1a80610ac3efb96d24db51824ff62) 基于 2.8.0，阅读器和测试书生成器已在后续版本变动。本地适配保留了现有的横竖排切换，并扩展到 iPhone。

## 问题与修复

某些 Calibre EPUB 在 XHTML 的 `<html>` 上声明了字号、书写方向等样式。Android Readium 3.4 的 `ReadiumCss` 与 iOS Readium 的 `ReadiumCSS` 都会在根标签上再插入一个 `style`。严格的 XML 解析器遇到重复属性时，会在显示正文之前报错。

- 在 Readium 向阅读页提供可重排 EPUB 的 HTML 资源时，把根标签里的声明移到内存中样式表的 `:root` 规则。正文、其他属性和没有根样式的页面保持原样。固定版式、PDF、导入和漫画提取沿用原逻辑。
- Android 复用书写方向的资源转换，每次打开只安装一次。避免 Readium 重复回调时给同一页插入两套方向规则。iPhone 按书内清单的媒体类型选择资源。
- 书中字号声明会保留。阅读器指定的字号仍可优先生效。内联样式移入样式表后优先级会变化，书中若另有更高优先级的规则，显示结果可能不同。

## 验收记录

离线生成根属性版与样式表版两本日文 EPUB，各含两章。原始 ZIP 和 XML 均有效。按 Readium 的行为模拟插入属性后，根属性版两章均出现重复属性错误，对照版两章均解析成功。该步骤验证了触发条件，未使用反馈者的原始书籍。

Android 通过 5 项设备测试和 Release 安装检查，iPhone 通过 6 项 XCTest。双端使用同一份 `androidApp/src/androidTest/assets/calibre-visual.epub` 截取原书竖排和强制横排页面。Android 同时修复了从目录跳到第二章后立即切换方向会跳回第一章的问题。已验证书籍内容和修改时间不变。全量回归保持暂停。
