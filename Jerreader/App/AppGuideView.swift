import SwiftUI

struct AppGuideView: View {
    @Environment(\.phoneDockInset) private var dockInset
    var learning = false

    var body: some View {
        ScrollViewReader { proxy in
            StoreSettingsList {
                quickStartSection
                learningSection
                importSection
                readingSection
                featureSection
                japaneseSection
                translationSection
                planSection
                backupSection
                formatLimitsSection
            }
            .contentMargins(.bottom, dockInset > 0 ? 25 : nil, for: .scrollContent)
            .task {
                if learning {
                    await Task.yield()
                    proxy.scrollTo("guide-learning", anchor: .top)
                }
            }
        }
        .modifier(GuideHeaderFade(learning: learning))
        .scrollContentBackground(.hidden)
        .background(JerreaderCanvasBackground())
        .navigationTitle("操作指南")
        .navigationBarTitleDisplayMode(.inline)
        .tint(JerreaderTheme.accent)
    }

    private var learningSection: some View {
        Section {
            // BEGIN learning_guide.json
            GuideStepRow(number: 1, title: "读的时候收", detail: "在书或漫画里点一句看译文，长按一个词查意思。想记住的词点“加入生词本”，句子点“收藏”，它们会自动排进复习。")
            GuideStepRow(number: 2, title: "每天到“今天”", detail: "点“开始复习”做到期的，或者点“自己选”挑想复习的。先自己想，再看答案，按“不认识、模糊、认识”，下次什么时候出现由这一步决定。")
            GuideStepRow(number: 3, title: "有空做一组题", detail: "“练习”里的本机练习不花钱；AI 出题会用你填的密钥，从读过的句子里挑词和语法来考。")
            GuideStepRow(number: 4, title: "错的自己挑", detail: "做完会列出错题，勾上想再记的，加进今天的复习。做题本身不改变复习间隔。")
            GuideStepRow(number: 5, title: "回到书里", detail: "每张卡都能点“回到原文”。收下的词又查了一次，说明还没记牢，它会排回今天。")
            GuideItem(title: "四页各管什么", detail: "今天：到期的复习、没做完的题、在读的书。词句本：收下的词、句子、语法和笔记，可以按书看，也能导出。练习：做题、挖空和阅读报告。翻译：不开书也能查词、译句子。", systemImage: "book.closed", tint: JerreaderTheme.jade)
            GuideItem(title: "为什么题目比选的少", detail: "太短、认错字的句子不适合出题，会自动跳过。", systemImage: "book.closed", tint: JerreaderTheme.jade)
            GuideItem(title: "题目不对怎么办", detail: "点“题有问题”，这道题会移出成绩，这句以后也不再出题。", systemImage: "book.closed", tint: JerreaderTheme.jade)
            GuideItem(title: "今天的进度", detail: "打开学习先到今天。进度按今天已复习的张数占已复习、到期和今天还能新学的总数计算。这里还能看最近收下的词，在读的书和漫画可以点“继续读”或“练这本”。", systemImage: "book.closed", tint: JerreaderTheme.jade)
            GuideItem(title: "按书找词句", detail: "在词句本选一本书，只看这本书里的词语、句子与台词、语法和笔记。词语分新词、学习中、熟悉、已掌握。筛选里还有已忽略、最近查过和拟声词。", systemImage: "book.closed", tint: JerreaderTheme.jade)
            GuideItem(title: "词典和出处", detail: "在翻译页查日语或英语单词，可以看词典形、读音、词性、释义和例句。查过的词会留在历史里，点“加入生词本”就能收藏。词语详情会列出它出现过的书，可以标为已掌握、忽略，或左滑删除识错的出处。", systemImage: "book.closed", tint: JerreaderTheme.jade)
            GuideItem(title: "复习和原文", detail: "练习里可以按书复习词语、句子与台词，也有原句挖空、阅读成长报告和困惑地图。卡片会展示原句或漫画那一格。看过答案后，点“回到原文”可以回到书中，有位置记录的漫画会框出气泡。", systemImage: "book.closed", tint: JerreaderTheme.jade)
            GuideItem(title: "本机练习", detail: "从翻译缓存出题每组最多五句，看译文补全原句。没有可用模型时也能在本机练习。普通练习的自评不改变复习间隔。", systemImage: "book.closed", tint: JerreaderTheme.jade)
            GuideItem(title: "哪些内容会发送", detail: "AI 可以从缓存和收藏出题。手动换题、译后自动出题会发送原句和译文，可能计费。自动出题默认关闭，与自动整理分开设置。漫画整页翻译只发送识别出的文字，另选看图才会请求图片授权。", systemImage: "book.closed", tint: JerreaderTheme.jade)
            GuideItem(title: "导出词句和笔记", detail: "在词句本点搜索框旁的导出按钮，选 CSV、Markdown 或 Anki TSV，保存到文件或分享给其他应用。", systemImage: "book.closed", tint: JerreaderTheme.jade)
            // END learning_guide.json
        } header: {
            Text("学习怎么用").settingsHeader().id("guide-learning").accessibilityIdentifier("guide-learning")
        }
    }

    private var quickStartSection: some View {
        Section {
            GuideStepRow(number: 1, title: "导入书籍", detail: JerreaderFormatCopy.importStep)
            GuideStepRow(number: 2, title: "打开阅读", detail: "轻点封面进入阅读器；应用会自动保存每本书的阅读位置和排版偏好。")
            GuideStepRow(number: 3, title: "选择翻译", detail: "在设置的“翻译与 AI”中选择“句子”或“段落”，再轻点正文即可一次翻译一个句子或段落；长按选词或选一段会直接出窗口，拖动手柄可调整范围，窗口跟着更新。")
            GuideStepRow(number: 4, title: "编辑页面", detail: "在书架切到「漫画」，点「＋」选「拍照扫描」，拍照或从相册选择书页。在「校对照片」里检查方向，必要时点「调整边框」拖动四角，再点「继续」。截图和照片都能在成册确认页点「编辑页面」，调整明暗、涂抹消除或恢复。要拼两页，先排在一起，再选「和下一页拼合」。可以交换左右、调整重叠和高度。点「应用」后仍能撤销。")
        } header: {
            Text("快速开始").settingsHeader()
        }
    }

    private var importSection: some View {
        Section {
            GuideItem(
                title: "从“文件”导入",
                detail: "点格式直接选择文件。系统没有显示目标文件时，可用「兼容模式」。授权文件夹后可以只看所选格式、进入子文件夹或忘记授权。导入始终检查内容并使用副本。支持“在我的 iPhone”、iCloud Drive、下载目录和外接存储。",
                systemImage: "folder.fill", tint: JerreaderTheme.accent
            )
            GuideItem(
                title: "从其他 App 导入",
                detail: "在“文件”、微信、Safari、邮件或 AirDrop 中打开分享菜单，选择“用Jerreader打开”；Jerreader会导入文档并直接进入阅读页。",
                systemImage: "square.and.arrow.down.fill", tint: JerreaderTheme.accent
            )
            GuideItem(
                title: "从电脑传输",
                detail: "可用 Finder 或 Windows Apple Devices 的文件共享把文件放入Jerreader，再从系统“文件”中选择。",
                systemImage: "laptopcomputer.and.iphone", tint: JerreaderTheme.accent
            )
            JerreaderLabel(title: "导入时只复制到 App 的本地沙盒，不会自动上传书籍。", icon: "lock")
                .font(.caption)
                .foregroundStyle(JerreaderTheme.secondaryText)
        } header: {
            Text("如何导入").settingsHeader()
        }
    }

    private var readingSection: some View {
        Section {
            GuideItem(
                title: "翻页",
                detail: "左右轻扫，或点底栏的翻页按钮翻页；轻点页面两侧是否翻页，由“边缘轻点翻页”决定。带双箭头的按钮按章节跳转，进度条可拖到整本书的任意位置。沉浸布局下，轻点空白处显示或收起上下栏。",
                systemImage: "rectangle.portrait.on.rectangle.portrait", tint: SettingsTint.reading
            )
            GuideItem(
                title: "点句或点段翻译",
                detail: "底栏中间的翻译开关打开时，轻点正文即可翻译，范围在阅读设置的“翻译范围”里选句子或段落；日文的「」与『』会连同“と／って”等引用表达一起判断句界。滑动照常翻页，轻点两侧是否翻页由“边缘轻点翻页”决定。",
                systemImage: "character.bubble.fill", tint: SettingsTint.translation
            )
            GuideItem(
                title: "精确框选",
                detail: "长按正文会先智能补全单词或句子，并直接打开译文窗；拖动手柄调整范围，窗口跟着更新，翻译的是你最后框选的文字。",
                systemImage: "selection.pin.in.out", tint: SettingsTint.reading
            )
            GuideItem(
                title: "只读打开",
                detail: "打开、阅读、选区和翻译不会改写导入后的书籍文件，也不会刷新它的文件修改时间；阅读位置、最近阅读时间、书签和批注会另存到应用数据库。",
                systemImage: "lock.doc.fill", tint: SettingsTint.reading
            )
            GuideItem(
                title: "跨页句段",
                detail: "句子在页边界被截断时，译文卡片的“更多”里会出现“扩展跨页句段”；Jerreader会先在本机补齐可确认的句子，再只请求一次翻译。",
                systemImage: "rectangle.split.2x1", tint: SettingsTint.reading
            )
            GuideItem(
                title: "PDF 翻译",
                detail: "开启轻点翻译后，直接轻点 PDF 句子即可翻译。双栏论文可在阅读设置开启“论文双栏模式”，自动点句、点段和文字识别会只读取点击的左栏或右栏；横跨整页的标题与图注仍按普通版式处理。长按框选按 PDFKit 原生规则，不受该开关影响，选好后从弹出菜单选“翻译”。",
                systemImage: "doc.richtext", tint: SettingsTint.reading
            )
        } header: {
            Text("如何阅读与翻译").settingsHeader()
        }
    }

    private var featureSection: some View {
        Section {
            GuideItem(title: "界面主题", detail: "设置 → 界面主题有五个主题（玻璃书店、老图书馆、紫藤花廊、清水展厅、原生），轻点即换。外观模式可以跟随系统，也可以固定为浅色或深色；背景质感可以关掉，换成纯色背景。阅读页的纸张仍在默认阅读排版里单独设置。", systemImage: "paintpalette.fill", tint: JerreaderTheme.accent)
            GuideItem(title: "阅读设置与选区色", detail: "每本书可独立保存字体、字号、背景、左右边距、行距、段距、翻页模式和选区颜色。浅色、护眼、冷灰、深色会自动采用适配的选区色；自定义背景可另选选区色。设置 → 默认阅读排版可决定新书样式，并用开关持续同步或立即应用到现有全部书籍。", systemImage: "textformat.size", tint: SettingsTint.reading)
            GuideItem(title: "目录、搜索、书签与批注", detail: "点阅读器顶栏的书名（书名右边有个小箭头）打开“目录与阅读导航”，集中提供章节目录、全文搜索、书签和划线批注；点正文上的高亮可直接编辑该条批注。", systemImage: "list.bullet.rectangle", tint: SettingsTint.reading)
            GuideItem(title: "悬浮译文", detail: "译文框会与完整选区留出安全距离，框内则按实际译文收紧，不会为了段落模式强行留出大块空白；长译文达到高度上限后可在框内上下滑动。原版竖排时优先放在原文左侧或右侧；也可拖动顶部手柄手动调整。", systemImage: "rectangle.inset.filled.and.person.filled", tint: SettingsTint.translation)
            GuideItem(title: "独立翻译", detail: "“学习 → 翻译”提供词语和句子两种模式。原文可自动识别或手动选择中文、英语、日语，译文也可在三种语言间选择；页面顶部可单独选择 Apple 系统翻译、AI 大模型或 AI 代理，不会改动阅读器的翻译设置。词语模式会补充词典详情；日语原文或译文可开启“日语注音”，读音在本机生成，不改写原书。", systemImage: "character.bubble.fill", tint: SettingsTint.translation)
            GuideItem(title: "日语学习增强", detail: "日语词条会显示词典形、假名、词性、常见活用和例句；配置 AI 后可结合书中原句继续分析词语的语法角色与语境义。", systemImage: "text.book.closed.fill", tint: JerreaderTheme.jade)
            GuideItem(title: "AI 解读", detail: "译文浮窗“更多 → AI 解读”打开解读面板，先回答“读懂这段”，也可切换“语境词义”“省略与指代”“日语语法”，分析句意、关键词在此处的含义、省略的主语与指代，以及句子主干、助词和活用等语法点；需要先设置 AI 大模型或 AI 代理。", systemImage: "text.line.magnify", tint: SettingsTint.models)
            GuideItem(title: "书籍管理与统计", detail: "首页桌上摊开的那本书，轻点就接着读；“学习 → 练习”的“阅读成长报告”里汇总累计阅读时长、已开始的书和平均进度。在书架上长按一本书可更换封面，修改书名、作者、语言、系列、文件夹和标签。书架的“更多”里可以批量整理多本书，全部页的文件夹标签可快速筛选。", systemImage: "chart.bar.doc.horizontal", tint: SettingsTint.backup)
            GuideItem(title: "离线能力", detail: "阅读、书架与已缓存的查询结果可离线使用；新翻译是否离线取决于所选服务和语言包。", systemImage: "wifi.slash", tint: SettingsTint.guide)
        } header: {
            Text("功能介绍").settingsHeader()
        }
    }

    private var japaneseSection: some View {
        Section {
            GuideItem(
                title: "原版",
                detail: "保留出版物声明的横排、竖排和翻页方向；传统日文竖排书通常从右向左翻页。",
                systemImage: "character.book.closed", tint: SettingsTint.reading
            )
            GuideItem(
                title: "横排",
                detail: "把可重排日文 EPUB 统一改为横排，并让章节间和章节内都从左向右翻页。",
                systemImage: "text.alignleft", tint: SettingsTint.reading
            )
            Text("可在“设置 → 默认阅读排版”选择新书初始偏好，也可在某本书的阅读设置中单独覆盖。即使 EPUB 没写语言标签，Jerreader也会检查书内 CSS 来恢复原版竖排。")
                .font(.caption)
                .foregroundStyle(JerreaderTheme.secondaryText)
        } header: {
            Text("日文版式").settingsHeader()
        }
    }

    private var translationSection: some View {
        Section {
            DisclosureGroup("方案一：Apple 系统翻译") {
                VStack(alignment: .leading, spacing: 10) {
                    Text("无需填写 API Key。在“设置 → 翻译与 AI”选择“Apple 系统翻译”即可。")
                    Text("首次使用某个语言组合时，系统可能需要数分钟下载语言包。请允许系统提示，并保持 Jerreader 在前台和网络连接。")
                    Text("若下载长时间没有进展，可先打开 Apple“翻译”App，下载原文和目标语言，然后回到 Jerreader 重试。下载完成后通常可离线翻译。")
                }
                .guideBodyStyle()
            }

            DisclosureGroup("方案二：AI 大模型（填写 API Key）") {
                VStack(alignment: .leading, spacing: 12) {
                    GuideStepRow(number: 1, title: "添加供应商", detail: "打开“设置 → AI 大模型”，点“添加供应商”。Claude、ChatGPT、DeepSeek 排在最前，通义千问、豆包、Kimi、智谱、MiniMax、Gemini 依次在后；列表里没有的服务用“自定义”添加。想用 ChatGPT 或 Claude 的订阅额度，见下方“AI 套餐”。")
                    GuideStepRow(number: 2, title: "粘贴 API Key", detail: "粘贴在该平台创建的 Key，勾选要用的模型。官方请求地址和常用模型已经填好，也可以“获取可用模型”从账户返回的列表里选。")
                    GuideStepRow(number: 3, title: "测试并添加", detail: "点“测试连接”，通过后点“添加”。测试只发送固定的短句，不会发送书籍内容。")
                    GuideStepRow(number: 4, title: "开始翻译", detail: "在“设置 → 翻译与 AI”把翻译服务选为“AI 大模型”，之后轻点或框选正文即可。以后用“换模型”在已添加的供应商之间切换。只有你主动选择的文字和必要上下文会发送给该服务商。")

                    Text("原文语言可自动识别，也可固定为中文、英语或日语；目标语言可在三者间自由选择。展开“提示词与 AI 行为”可以分别修改翻译和句子结构分析提示词。")
                        .font(.caption)
                        .foregroundStyle(JerreaderTheme.secondaryText)

                    Text("每个平台的 Key 独立保存在本机钥匙串，不会写入书籍、日志或 IPA。同一句译文命中缓存时不会再次请求；短暂网络失败可自动重试一次，也可在设置中指定备用翻译服务。每个模型可单独设置接口格式和思考强度。AI 大模型会产生服务商费用，建议在平台设置用量上限并定期更换 Key。")
                        .font(.caption)
                        .foregroundStyle(JerreaderTheme.secondaryText)
                }
                .padding(.vertical, 8)
            }

            DisclosureGroup("方案三：自建 AI 翻译代理（进阶）") {
                VStack(alignment: .leading, spacing: 12) {
                    GuideStepRow(number: 1, title: "准备 HTTPS 代理", detail: "代理由你自己控制，并在服务器端安全保存 OpenAI、Claude、Gemini、DeepL 等供应商密钥。")
                    GuideStepRow(number: 2, title: "填写地址", detail: "在“设置 → 翻译与 AI”选择“AI 代理”，填写完整的 https:// 地址。")
                    GuideStepRow(number: 3, title: "填写模型", detail: "模型名称是可选项，例如由你的代理映射为实际供应商模型。")
                    GuideStepRow(number: 4, title: "填写访问凭据", detail: "如果代理需要鉴权，可填写代理访问令牌；令牌只保存在本机钥匙串。")
                    GuideStepRow(number: 5, title: "开始翻译", detail: "选择或点击正文后，Jerreader只发送本次选中的文字、必要上下文和语言方向。")

                    Text("代理请求 JSON")
                        .font(.subheadline.weight(.semibold))
                    GuideCodeBlock(text: """
                    {
                      "text": "需要翻译的文字",
                      "context": "可选的上下文",
                      "sourceLanguage": "ja",
                      "targetLanguage": "zh-Hans",
                      "model": "可选模型名",
                      "prompt": "可选的自定义提示词"
                    }
                    """)

                    Text("代理成功响应（二选一字段）")
                        .font(.subheadline.weight(.semibold))
                    GuideCodeBlock(text: """
                    { "translatedText": "译文" }
                    """)

                    Text("如填写了代理访问凭据，客户端会使用 Authorization: Bearer <token>。代理应在 30 秒内返回 2xx 与 JSON。401/403 按鉴权失败处理，其他异常可以在翻译卡片中重试。")
                        .font(.caption)
                        .foregroundStyle(JerreaderTheme.secondaryText)
                }
                .padding(.vertical, 8)
            }

            Label {
                Text("AI 大模型适合个人自用；准备公开分发 App 时，仍建议用自建代理，避免让共享密钥存在客户端。")
            } icon: {
                JerreaderSymbol(name: "exclamationmark.triangle", size: 16)
            }
            .font(.caption)
            .foregroundStyle(JerreaderTheme.gold)
        } header: {
            Text("翻译 API 如何使用").settingsHeader()
        }
    }

    /// 2.0: paying with a subscription instead of an API key, in the app's own words.
    private var planSection: some View {
        Section {
            GuideItem(
                title: "ChatGPT 套餐（实验）",
                detail: "在“设置 → AI 大模型 → 添加供应商 → 套餐”点“Continue with ChatGPT”，在 OpenAI 的页面登录 ChatGPT 账号，不用 API Key。翻译和语法解释用你的 Plus、Pro 等套餐额度，不另外收费；Plus 的 5 小时额度和 ChatGPT、Codex 等应用共用。额度用完时翻译会停下并提示你，不会改成按量付费。手机上的登录方式 OpenAI 还没有写进文档，所以标为实验；登录不上时请改用 API Key。",
                systemImage: "sparkles", tint: SettingsTint.models
            )
            GuideItem(
                title: "账号与模型",
                detail: "登录后，套餐页的“账号与模型”显示账号和套餐，可重新登录、退出登录或“刷新模型”；模型列表来自 OpenAI，只列这个账号能用的模型。“管理用量”打开 ChatGPT 网站的用量设置。登录信息只存在本机钥匙串，不进备份。",
                systemImage: "lock", tint: SettingsTint.guide
            )
            GuideItem(
                title: "Claude 套餐额度",
                detail: "Claude 的 Max、Ultra 订阅每月附带 API 额度：Max 每月 $100、Ultra 每月 $200，每个账单周期刷新，不累积。先在 claude.ai 的“设置 › 账单 › API 额度”领取并关联一个 Console 组织，再到 Claude 控制台新建 API Key，回到“套餐”页点“添加 Claude 并填入 API Key”。额度挂在 Console 组织上，用法和普通 API Key 一样；费用先从额度里扣，扣完后是否继续按量付费，看 Console 里的设置。这份额度只用于 API，不能给 Claude Code 用。",
                systemImage: "star", tint: JerreaderTheme.vermilion
            )
            GuideItem(
                title: "编程套餐",
                detail: "Coding Plan、Token Plan 这类编程套餐的条款只允许在编程工具里使用，阅读翻译不在其列，所以这里不提供。",
                systemImage: "hand.raised", tint: SettingsTint.guide
            )
        } header: {
            Text("AI 套餐").settingsHeader()
        }
    }

    private var formatLimitsSection: some View {
        Section {
            LabeledContent("EPUB") { Text("完整阅读与翻译").foregroundStyle(JerreaderTheme.secondaryText) }
            LabeledContent("PDF") { Text("点句翻译＋本机 OCR").foregroundStyle(JerreaderTheme.secondaryText) }
            LabeledContent("DOCX") { Text("转换正文后阅读").foregroundStyle(JerreaderTheme.secondaryText) }
            LabeledContent("TXT") { Text("自动识别常用编码").foregroundStyle(JerreaderTheme.secondaryText) }
            LabeledContent("漫画") { Text("本机识字＋翻译").foregroundStyle(JerreaderTheme.secondaryText) }

            Text("DOCX 会提取正文、段落和基础元数据后转换为本地可重排电子书；复杂分页、批注、修订、宏和嵌入对象不会原样保留。旧式 .doc 请先在 Word 中另存为 .docx。扫描 PDF 的 OCR 在本机按需执行；倾斜、低清、手写体或复杂多栏版面可能需要重新点击或长按框选。")
                .font(.caption)
                .foregroundStyle(JerreaderTheme.secondaryText)
            Text(JerreaderFormatCopy.comicGuide)
                .font(.caption)
                .foregroundStyle(JerreaderTheme.secondaryText)
                .accessibilityIdentifier("guide-comic-formats")
            Text(JerreaderFormatCopy.comicPageTranslationGuide)
                .font(.caption)
                .foregroundStyle(JerreaderTheme.secondaryText)
                .accessibilityIdentifier("guide-comic-page-translation")
        } header: {
            Text("格式说明").settingsHeader()
        }
    }

    private var backupSection: some View {
        Section {
            GuideItem(
                title: "选择备份文件夹",
                detail: "设置 → 备份与恢复 → 选择备份文件夹，可指定 iCloud Drive、“我的 iPhone”或其他文件提供商中的文件夹。自动备份与“立即备份”都会写入这里，下方列表会直接显示其中可恢复的备份。",
                systemImage: "folder.badge.plus", tint: SettingsTint.backup
            )
            GuideItem(
                title: "自动备份",
                detail: "可分别选择间隔、保存天数、最多份数、总容量以及书籍、阅读、学习、设置四类范围。App 会在启动、回到前台或进入后台时检查是否到期，并写入当前选定的文件夹。",
                systemImage: "externaldrive.badge.timemachine", tint: SettingsTint.backup
            )
            GuideItem(
                title: "手动备份",
                detail: "点“立即备份”直接保存到所选文件夹；首次使用会先让你选择目录。“更多备份选项”可调整范围、间隔和保留策略，也可导出单独副本。",
                systemImage: "square.and.arrow.up", tint: SettingsTint.backup
            )
            GuideItem(
                title: "恢复与合并",
                detail: "重装或重签后点“从备份文件夹恢复”，选择原来的目录，确认恢复最新有效备份。恢复成功后会继续使用这个目录；也可展开“更多备份选项”选择单个备份文件。恢复只做合并，较新的本机进度会保留。",
                systemImage: "arrow.counterclockwise", tint: SettingsTint.backup
            )
            Text("文件夹授权只保存在当前安装中，不进入备份；重装后需要再次选择同一文件夹。API Key 和代理访问凭据也不进入备份。App 完全未运行时，自动备份不能保证准点执行。")
                .font(.caption)
                .foregroundStyle(JerreaderTheme.secondaryText)
        } header: {
            Text("备份与恢复").settingsHeader()
        }
    }
}

private struct GuideStepRow: View {
    let number: Int
    let title: String
    let detail: String

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            // The digit takes the colour drawn on the accent, which is dark on
            // the light dark-mode accents.
            Text("\(number)")
                .font(.system(.caption, design: .rounded).weight(.bold).monospacedDigit())
                .foregroundStyle(JerreaderTheme.onPrimaryAction)
                .frame(width: 24, height: 24)
                .background(JerreaderTheme.accent, in: Circle())

            VStack(alignment: .leading, spacing: 3) {
                Text(title)
                    .font(.subheadline.weight(.semibold))
                Text(detail)
                    .font(.caption)
                    .foregroundStyle(JerreaderTheme.secondaryText)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .padding(.vertical, 2)
    }
}

/// A guide entry: a 30 pt tile in the colour of the part of the app it
/// describes, the title, and the detail under it.
private struct GuideItem: View {
    let title: String
    let detail: String
    let systemImage: String
    var tint: Color = JerreaderTheme.accent

    private var sharedIcon: String {
        switch systemImage {
        case "folder.fill", "folder.badge.plus": "FOLDER"
        case "square.and.arrow.down.fill": "DOWNLOAD"
        case "laptopcomputer.and.iphone", "wifi.slash": "EXTERNAL_DRIVE"
        case "rectangle.portrait.on.rectangle.portrait", "rectangle.split.2x1": "GRID"
        case "character.bubble.fill", "rectangle.inset.filled.and.person.filled": "SPEECH_BUBBLE_FILLED"
        case "selection.pin.in.out": "HAND"
        case "lock.doc.fill", "lock.shield.fill": "LOCK"
        case "doc.richtext", "doc.text", "doc.text.fill": "NOTE"
        case "paintpalette.fill": "PALETTE"
        case "textformat.size", "text.alignleft": "TEXT_FORMAT"
        case "list.bullet.rectangle": "TABLE_OF_CONTENTS"
        case "character.book.closed", "character.book.closed.fill": "DICTIONARY"
        case "text.book.closed.fill": "BOOKS"
        case "text.line.magnify": "SEARCH"
        case "square.and.arrow.up": "SHARE"
        case "chart.bar.doc.horizontal": "CHART"
        case "clock.arrow.circlepath", "externaldrive.badge.timemachine": "CLOCK"
        case "arrow.counterclockwise": "RESTORE"
        case "sparkles": "SPARKLES"
        case "lock": "LOCK"
        case "star": "STAR_OUTLINE"
        case "hand.raised": "HAND"
        default: "INFO"
        }
    }

    var body: some View {
        HStack(alignment: .top, spacing: 14) {
            JerreaderIconTile(systemImage: sharedIcon, tint: tint, size: 30)
            VStack(alignment: .leading, spacing: 3) {
                Text(title)
                    .font(.subheadline.weight(.semibold))
                Text(detail)
                    .font(.caption)
                    .foregroundStyle(JerreaderTheme.secondaryText)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(.vertical, 4)
        .accessibilityElement(children: .combine)
    }
}

private struct GuideCodeBlock: View {
    let text: String

    var body: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            Text(verbatim: text)
                .font(.caption.monospaced())
                .textSelection(.enabled)
                .padding(12)
        }
        .background(
            JerreaderTheme.mutedSurface,
            in: RoundedRectangle(cornerRadius: JerreaderRadius.small, style: .continuous)
        )
    }
}

private extension View {
    func guideBodyStyle() -> some View {
        font(.caption)
            .foregroundStyle(JerreaderTheme.secondaryText)
            .padding(.vertical, 8)
    }
}

/// How the shelf, the guide and VoiceOver describe the formats (2.2.3 §6.6):
/// one text, so they do not drift apart. Android's guide uses the same words.
enum JerreaderFormatCopy {
    static let comicFormats = "AZW3、MOBI、CBZ，以及一页一张图的 EPUB 和扫描版 PDF"
    static let comicGuide = "漫画：支持 \(comicFormats)（在书架上切到“漫画”，再点 ＋ 导入）。点对白、旁白或拟声词，就在本机识字并翻译；长按文字选一个词或一行，拖动两端调整范围；长按空白处可以拖出一个框。点译卡上的“原文”可查看识别结果、加注音或修订。窗口较窄时，从“更多”里选“展开原文”。没有识别到文字时可手动输入。对识别出的文字块，点“更多”里的“其他操作”可选“这不是字”或“让 AI 看图”。"

    /// Quick start step 1 (2.5.0): imports go by the shelf's section.
    static let importStep = "先在书架上方选“小说”或“漫画”，再点右上角“＋”、选格式和文件；小说支持 EPUB、PDF、DOCX、TXT，漫画支持 \(comicFormats)。单选成功后会打开书籍。多选时逐本校验和去重，完成后在书架汇总成功、重复和失败的数量，不自动打开书籍。"

    /// 整页翻译 and 原图／译文 (2.5.0). Android's guide uses the same words.
    static let comicPageTranslationGuide = "整页翻译：点漫画顶栏的“整页翻译”，这一页对白框和旁白框里识别出的文字会一起翻译，译文直接排在原文的位置。本页全部命中本机缓存时可直接显示。需要联网时，每次开启前会提示预计字数和请求次数，确认后只发文字，不发图片。可以选“只翻这一页”，或“本次阅读一直开着”（翻到哪页翻哪页，再点一次按钮就关闭）；翻译中可以点进度条上的“停止”。翻过的页存在本机，回看不再消耗 token。底栏的“原图／译文”随时切换，长按选字时会自动切回原图。"

    /// VoiceOver hint of the shelf's "+" (2.5.0): it imports into the
    /// section on show.
    static func importHint(for kind: LibraryShelfKind) -> String {
        switch kind {
        case .books: return "选择 EPUB、PDF、DOCX 或 TXT"
        case .comics: return "选择 \(comicFormats) 漫画"
        }
    }

    /// The import sheet's footnote for each section (2.5.0).
    static func importFootnote(for kind: LibraryShelfKind) -> String {
        switch kind {
        case .books:
            return "支持 EPUB、PDF、DOCX 和 TXT；扫描 PDF 可按需使用本机 OCR。漫画请先切到“漫画”再导入。不支持受 DRM 保护的书籍、旧式 .doc 或整本上传翻译。"
        case .comics:
            return "支持 \(comicFormats)。在这里导入的 EPUB、PDF 都按漫画阅读；文字书请先切到“小说”再导入。不支持受 DRM 保护的漫画。"
        }
    }
}

/// A guide opened from settings already has the destination mask.
private struct GuideHeaderFade: ViewModifier {
    let learning: Bool
    func body(content: Content) -> some View {
        if learning { content.settingsTopFade() } else { content }
    }
}
