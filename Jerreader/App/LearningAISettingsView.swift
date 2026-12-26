import SwiftData
import SwiftUI

/// 设置 › 翻译与 AI › 学习与 AI (2.10.0 R3): 主动度, 每日上限, 学习用的模型, what may be sent, the review
/// reminder and the read sentences. The settings are `LearningSettings` in UserDefaults (the keys Android uses).
struct LearningAISettingsView: View {
    @Environment(\.modelContext) private var modelContext
    @ObservedObject var translationSettings: TranslationSettingsStore
    @Query(sort: \BookRecord.title) private var books: [BookRecord]
    @State private var settings = LearningSettings(defaults: .standard)
    @State private var sentenceCount = 0
    @State private var askAutoQuiz = false
    @State private var askConsent: LearningProactivity?
    @State private var confirmClearAll = false
    @State private var clearBook: BookRecord?
    @State private var reminderNote: String?
    @State private var testNote: String?
    @State private var cleared: String?

    private var aiConfigured: Bool { LearningAIAvailability.isConfigured(translationSettings, settings: settings) }

    var body: some View {
        StoreSettingsList {
            proactivitySection
            capSection
            modelSection
            sendSection
            reminderSection
            sentencesSection
        }
        .scrollContentBackground(.hidden)
        .background(JerreaderCanvasBackground())
        .navigationTitle("学习与 AI")
        .navigationBarTitleDisplayMode(.inline)
        .accessibilityIdentifier("learning-ai-settings")
        .task { reload() }
        .alert("发送读过的句子？", isPresented: Binding(get: { askConsent != nil }, set: { if !$0 { askConsent = nil } })) {
            Button("同意并继续") {
                settings.sentencesConsent = true
                if let level = askConsent { settings.proactivity = level }
                askConsent = nil
                save()
            }
            Button("先不用", role: .cancel) { askConsent = nil }
        } message: {
            Text("整理会把你在书里点过翻译的句子（不是整章）发给你配置的 AI 模型，找出值得学的词和语法点。书籍文件、API Key 和备份不会发送。可以随时在这里关掉。")
        }
        .alert("译后自动用 AI 出题？", isPresented: $askAutoQuiz) {
            Button("同意并继续") {
                if settings.proactivity == .quiet { settings.proactivity = .normal }
                settings.sentencesConsent = true
                settings.autoQuiz = true
                save()
            }
            Button("先不用", role: .cancel) {}
        } message: { Text("自动出题会把点译的原句和译文发送给已配置的模型，可能计费。安静模式将切到适中，允许自动整理。可随时关闭。") }
    }

    private var maintenance: ReadSentenceMaintenance {
        LearningServices.shared.readSentences ?? ReadSentenceMaintenance(context: modelContext)
    }

    private func reload() {
        settings = LearningSettings(defaults: .standard)
        sentenceCount = (try? modelContext.fetchCount(FetchDescriptor<ReadSentenceRecord>())) ?? 0
    }

    private func save() {
        settings.write(to: .standard)
        Task { await LearningServices.shared.refreshReminder() }
    }

    // MARK: 主动度

    private var proactivitySection: some View {
        Section {
            JerreaderPillPicker(
                options: LearningProactivity.allCases.map {
                    JerreaderPillPicker<LearningProactivity>.Option(value: $0, title: LearningSettingsOptions.proactivityTitle($0))
                },
                selection: Binding(get: { settings.proactivity }, set: { choose($0) })
            )
            .accessibilityElement(children: .contain)
            .accessibilityLabel("主动度")
            .accessibilityIdentifier("learning-proactivity")
        } header: {
            Text("主动度").settingsHeader()
        } footer: {
            Text(LearningSettingsOptions.proactivityNote(settings.proactivity))
        }
    }

    private func choose(_ value: LearningProactivity) {
        if LearningSettingsOptions.needsConsent(value, consented: settings.sentencesConsent) {
            askConsent = value
            return
        }
        settings.proactivity = value
        save()
    }

    // MARK: 每日上限

    private var capSection: some View {
        Section {
            Picker("每日上限", selection: Binding(get: { settings.dailyTokenCap }, set: { settings.dailyTokenCap = $0; save() })) {
                ForEach(capOptions, id: \.self) { Text(LearningSettingsOptions.capTitle($0)) }
            }
            .accessibilityIdentifier("learning-daily-cap")
        } header: {
            Text("每日用量").settingsHeader()
        } footer: {
            Text("全部 AI 功能当天合计的 token 上限。自动整理、出题和点词对照到上限就停；你手动点的操作不拦，只提示。")
        }
    }

    private var capOptions: [Int] {
        LearningSettingsOptions.dailyCaps.contains(settings.dailyTokenCap)
            ? LearningSettingsOptions.dailyCaps : [settings.dailyTokenCap] + LearningSettingsOptions.dailyCaps
    }

    // MARK: 模型

    private var modelSection: some View {
        Section {
            Menu {
                Button { setModel(providerID: "", model: "") } label: { check("跟随翻译所用的", settings.modelProviderId.isEmpty) }
                ForEach(translationSettings.aiProviders.entries.filter { translationSettings.keyedProviderIDs.contains($0.id) }) { entry in
                    Section(entry.displayName) {
                        ForEach(entry.models) { model in
                            Button { setModel(providerID: entry.id, model: model.id) } label: {
                                check(model.id, settings.modelProviderId == entry.id && (settings.model == model.id || settings.model.isEmpty && entry.model == model.id))
                            }
                        }
                    }
                }
            } label: {
                // Drawn as the 每日上限 row above it, a menu picker: only the value and its arrows are tinted.
                LabeledContent {
                    HStack(spacing: 5) {
                        Text(modelSummary).lineLimit(1)
                        Image(systemName: "chevron.up.chevron.down").font(.footnote.weight(.medium)).accessibilityHidden(true)
                    }
                    .foregroundStyle(JerreaderTheme.accent)
                } label: {
                    Text("学习用的模型").foregroundStyle(JerreaderTheme.text)
                }
            }
            .accessibilityIdentifier("learning-model")
            NavigationLink("AI 大模型") { AIModelsView(store: translationSettings).settingsSubpage() }
                .accessibilityIdentifier("learning-ai-models-link")
        } header: {
            Text("学习用的模型").settingsHeader()
        } footer: {
            Text(aiConfigured ? "整理、出题、讲题和分级用这个模型；不选就用翻译所用的。" : "还没有可用的 AI。配置后才能整理、出题和讲题；词表分级、原句挖空和翻面自评照常可用。")
        }
    }

    @ViewBuilder
    private func check(_ title: String, _ on: Bool) -> some View {
        if on { Label(title, systemImage: "checkmark") } else { Text(title) }
    }

    private func setModel(providerID: String, model: String) {
        settings.modelProviderId = providerID
        settings.model = model
        save()
    }

    private var modelSummary: String {
        guard !settings.modelProviderId.isEmpty, let entry = translationSettings.aiProviders.entry(settings.modelProviderId) else { return "跟随翻译" }
        return "\(entry.displayName) · \(settings.model.isEmpty ? entry.model : settings.model)"
    }

    // MARK: 发送与队列

    private var sendSection: some View {
        Section {
            Toggle("保存已译句历史", isOn: Binding(get: { settings.savesHistory }, set: { value in
                settings.savesHistory = value
                if !value { settings.autoQuiz = false }
                save()
            })).accessibilityIdentifier("learning-history")
            Toggle("译后自动用 AI 出题", isOn: Binding(get: { settings.autoQuiz }, set: { value in
                if value { askAutoQuiz = true }
                else { settings.autoQuiz = false; save() }
            })).disabled(!settings.savesHistory).accessibilityIdentifier("learning-auto-quiz")
            Toggle("同意发送读过的句子", isOn: Binding(get: { settings.sentencesConsent }, set: {
                settings.sentencesConsent = $0
                if !$0 { settings.autoQuiz = false }
                if !$0, settings.proactivity != .quiet { settings.proactivity = .quiet }
                save()
            }))
            .accessibilityIdentifier("learning-consent")
            Toggle("仅 Wi-Fi 时自动做", isOn: Binding(get: { settings.wifiOnly }, set: { settings.wifiOnly = $0; save() }))
                .accessibilityIdentifier("learning-wifi-only")
            Toggle("暂停后台任务", isOn: Binding(get: { settings.queuePaused }, set: { settings.queuePaused = $0; save() }))
                .accessibilityIdentifier("learning-queue-paused")
        } header: {
            Text("后台任务").settingsHeader()
        } footer: {
            Text("整理和出题只发送所需文字，不发图片或整章。自动出题可能计费。关闭历史后仍可在译文卡练习。翻译缓存单独保存在本机，仍可手动出题。")
        }
    }

    // MARK: 提醒

    private var reminderSection: some View {
        Section {
            Toggle("复习提醒", isOn: Binding(get: { settings.reminderEnabled }, set: { setReminder($0) }))
                .accessibilityIdentifier("learning-reminder")
            if settings.reminderEnabled {
                DatePicker("提醒时间", selection: Binding(get: { reminderDate }, set: { setReminderTime($0) }), displayedComponents: .hourAndMinute)
                    .accessibilityIdentifier("learning-reminder-time")
                Button("发一条测试通知") {
                    Task {
                        let scheduler = LearningServices.shared.reminder ?? ReviewReminderScheduler()
                        testNote = await scheduler.sendTestNotification() ? "已发送，稍等一秒。" : "通知没有开启，请在系统设置里允许。"
                    }
                }
                .accessibilityIdentifier("learning-reminder-test")
            }
        } header: {
            Text("复习提醒").settingsHeader()
        } footer: {
            if let note = reminderNote ?? testNote { Text(note) } else { Text("只写“今天有 N 个词要复习”，当天没有要复习的词就不提醒。") }
        }
    }

    private var reminderDate: Date {
        Calendar.current.date(bySettingHour: settings.reminderHour, minute: settings.reminderMinute, second: 0, of: Date()) ?? Date()
    }

    private func setReminderTime(_ date: Date) {
        let parts = Calendar.current.dateComponents([.hour, .minute], from: date)
        settings.reminderHour = parts.hour ?? 20
        settings.reminderMinute = parts.minute ?? 0
        save()
    }

    private func setReminder(_ on: Bool) {
        reminderNote = nil
        guard on else { settings.reminderEnabled = false; save(); return }
        Task {
            let scheduler = LearningServices.shared.reminder ?? ReviewReminderScheduler()
            if await scheduler.needsPermissionRequest() { _ = await scheduler.requestPermission() }
            if await scheduler.notificationsAllowed() {
                settings.reminderEnabled = true
            } else {
                settings.reminderEnabled = false
                reminderNote = "通知没有开启。请到 系统设置 › 通知 › Jerreader 允许后再打开。"
            }
            save()
        }
    }

    // MARK: 读过的句子

    private var sentencesSection: some View {
        Section {
            LabeledContent("已保存") { Text("\(sentenceCount) 条").foregroundStyle(JerreaderTheme.secondaryText) }.accessibilityIdentifier("learning-sentence-count")
            Button("清空全部", role: .destructive) { confirmClearAll = true }
                .disabled(sentenceCount == 0)
                .accessibilityIdentifier("learning-clear-sentences")
                .confirmationDialog("清空读过的句子？", isPresented: $confirmClearAll, titleVisibility: .visible) {
                    Button("清空全部", role: .destructive) {
                        let removed = maintenance.clearAll()
                        cleared = removed < 0 ? "清空失败，请重试。" : "已清空 \(removed) 条"
                        reload()
                    }
                } message: { Text("清除对应的已译句和已译句复习安排。保留词句本、收藏、答题记录和独立的翻译缓存。要删除缓存，请到「备份与恢复」中清理。") }
            if !books.isEmpty {
                Menu("按书清空") {
                    ForEach(books) { book in Button(book.title) { clearBook = book } }
                }
                .accessibilityIdentifier("learning-clear-book")
                .confirmationDialog(
                    "清空《\(clearBook?.title ?? "")》读过的句子？", isPresented: Binding(get: { clearBook != nil }, set: { if !$0 { clearBook = nil } }),
                    titleVisibility: .visible
                ) {
                    Button("清空这本书", role: .destructive) {
                        if let book = clearBook {
                            let removed = maintenance.clearBook(book.id)
                            cleared = removed < 0 ? "清空失败，请重试。" : "已清空 \(removed) 条"
                        }
                        clearBook = nil
                        reload()
                    }
                } message: { Text("清除对应的已译句和已译句复习安排。保留词句本、收藏、答题记录和独立的翻译缓存。要删除缓存，请到「备份与恢复」中清理。") }
            }
        } header: {
            Text("读过的句子").settingsHeader()
        } footer: {
            Text(cleared ?? "你点过翻译的句子保存在本机，用来整理和出题；每本书最多 5000 条。")
        }
    }
}

/// 备份与恢复 › 翻译缓存: the limit and a clean-up (the 讲解 rows share the table).
struct TranslationCacheSettingsSection: View {
    @Environment(\.modelContext) private var modelContext
    @State private var limit = TranslationCacheLimitStore.maxEntries
    @State private var count = 0
    @State private var confirmClear = false
    @State private var note: String?

    var body: some View {
        Section {
            Picker("翻译缓存上限", selection: Binding(get: { limit }, set: {
                limit = $0
                TranslationCacheLimitStore.maxEntries = $0
                TranslationCacheStore(modelContext: modelContext).trimToLimit($0)
                refresh()
            })) {
                ForEach(TranslationCacheLimitStore.options, id: \.self) { Text(LearningSettingsOptions.cacheTitle($0)) }
            }
            .accessibilityIdentifier("cache-limit")
            LabeledContent("已缓存") { Text("\(count) 条").foregroundStyle(JerreaderTheme.secondaryText) }.accessibilityIdentifier("cache-count")
            Button("清理翻译缓存", role: .destructive) { confirmClear = true }
                .disabled(count == 0)
                .accessibilityIdentifier("cache-clear")
                .confirmationDialog("清理翻译缓存？", isPresented: $confirmClear, titleVisibility: .visible) {
                    Button("清理", role: .destructive) {
                        let removed = TranslationCacheStore(modelContext: modelContext).clear()
                        note = "已清理 \(removed) 条"
                        refresh()
                    }
                } message: { Text("包括缓存下来的讲解。书架、词句本和收藏不受影响。") }
        } header: {
            Text("翻译缓存").settingsHeader()
        } footer: {
            Text(note ?? "缓存让同一句不必再翻一次；超过上限时先删最久没用的。清理后需要时会重新翻译。缓存不进备份。")
        }
        .task { refresh() }
    }

    private func refresh() { count = TranslationCacheStore(modelContext: modelContext).entryCount() }
}
