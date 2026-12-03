# 日汉基础词库 `ja-zh.jsonl` 的来源与许可

## 来源

- 词典数据：**JMdict**（Japanese-Multilingual Dictionary），版权属于 Electronic Dictionary Research and Development Group（EDRDG）。
  - 项目页：https://www.edrdg.org/jmdict/j_jmdict.html
  - EDRDG 许可说明：https://www.edrdg.org/edrdg/licence.html
- JSON 版本：**scriptin/jmdict-simplified** 发布的 `jmdict-eng-common-3.6.2+20261201004531.json.zip`（常用词条英文版）
  - https://github.com/scriptin/jmdict-simplified/releases
- JMdict 版本与日期：jmdict-simplified 3.6.2（发布标签 `3.6.2+20261201004531`），dictDate **2026-11-30**

## 许可

JMdict 以 **Creative Commons Attribution-ShareAlike 4.0 International（CC BY-SA 4.0）** 发布：
https://creativecommons.org/licenses/by-sa/4.0/

**中文释义由 Claude Sonnet 依据 JMdict 英文释义生成。** 它是 JMdict 的衍生内容，同样按 CC BY-SA 4.0 发布。

复查阶段另用 Claude Haiku 子代理查找问题；认可的修订由 Claude Sonnet 逐条决定，少部分直接沿用了子代理建议的措辞。

## 相对源数据的改动

- 转成每行一个词条的 JSONL，字段为 `id`、`k`、`r`、`uk`、`p`、`s`
- 去掉只供检索的汉字写法（`sK`）和读音（`sk`）
- 每个词条只保留前 3 个义项，每个义项的英文释义最多保留 3 条（原样照抄）
- 空的词性沿用上一个义项
- 每个义项新增简体中文释义 `zh`

## 使用时的署名要求

分发本词库（包括打包进 App）时需要：给出上述来源和许可链接，说明做过改动，衍生内容继续按 CC BY-SA 4.0 提供。可放在 App 的“关于”或“开源许可”页的文字：

> 日汉词典数据基于 JMdict（© Electronic Dictionary Research and Development Group），经 jmdict-simplified 转换（版本 3.6.2，2026-11-30）。中文释义由 Claude Sonnet 依据 JMdict 英文释义生成。本词典数据按 CC BY-SA 4.0 提供：https://creativecommons.org/licenses/by-sa/4.0/
