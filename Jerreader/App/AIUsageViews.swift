import SwiftData
import SwiftUI

// 2.9.0 (docs/SPEC_2.9.0.md 5.4): what the AI models were used for, on the
// 设置 › AI 大模型 card, in a provider's own page and on the 用量 page. The
// numbers are the day totals the requests were counted into; nothing here
// sends anything but the DeepSeek balance, asked when a page that shows it opens.

/// The stored usage, loaded on a context of its own so that what the
/// background writes saved is what is read, and loaded again when it changes.
@MainActor
@Observable
final class AIUsageLoader {
    private(set) var rows: [AIUsageDayRow] = []
    private(set) var details: [AIUsageDetailRow] = []

    func reload(from context: ModelContext, detailLimit: Int = 100) {
        let fresh = ModelContext(context.container)
        rows = AIUsageReading.dayRows(in: fresh)
        details = AIUsageReading.details(in: fresh, limit: detailLimit)
    }
}

/// How the usage pages name a provider entry and word a total. The words
/// are Android's (docs/SPEC_2.9.0.md 5.4; Android's notes/android-2.md).
enum AIUsageNaming {
    static func providerName(_ id: String, in settings: AIProviderSettings) -> String {
        id == AIUsageRecord.proxyID ? "AI 代理" : settings.displayName(for: id)
    }

    /// "12 次请求 · 输入 1.2 万 · 输出 4000", then · 缓存命中 and · 思考 when
    /// there are any, · 失败 n, and · 含估算 when some numbers are an estimate.
    static func line(_ totals: AIUsageTotals) -> String {
        var parts = [
            "\(totals.requests) 次请求",
            "输入 " + AIUsageNumber.text(totals.inputTokens),
            "输出 " + AIUsageNumber.text(totals.outputTokens),
        ]
        if totals.cachedInputTokens > 0 { parts.append("缓存命中 " + AIUsageNumber.text(totals.cachedInputTokens)) }
        if totals.reasoningTokens > 0 { parts.append("思考 " + AIUsageNumber.text(totals.reasoningTokens)) }
        if totals.accounting.measured > 0 { parts.append("调用成功 \(totals.requests - totals.failures)") }
        if totals.failures > 0 { parts.append("失败 \(totals.failures)") }
        parts += accountingParts(totals.accounting)
        if totals.estimates > 0 { parts.append("含估算") }
        return parts.joined(separator: " · ")
    }

    private static func accountingParts(_ value: AIUsageAccounting) -> [String] {
        guard value.measured > 0 else { return [] }
        var parts = ["传输成功 \(value.responses)/\(value.measured)", "有正文 \(value.answers)/\(value.measured)"]
        if value.tools > 0 { parts.append("工具输入 " + AIUsageNumber.text(value.tools)) }
        if value.unknown > 0 { parts.append("未归类 " + AIUsageNumber.text(value.unknown)) }
        if value.conflicts > 0 { parts.append("总量冲突 \(value.conflicts)") }
        if value.cancelled > 0 { parts.append("其中取消 \(value.cancelled)") }
        return parts
    }

    /// A line as drawn: it breaks only between its parts, so "缓存命中 4000"
    /// never ends one line and starts the next. A word joiner (U+2060) goes
    /// between the characters of each part, its spaces and the one before
    /// each "·" become no-break spaces. VoiceOver and the tests read the plain
    /// line (`AIUsageLineText`).
    static func drawn(_ line: String) -> String {
        line.components(separatedBy: " · ").map { part in
            part.map { $0 == " " ? "\u{00A0}" : String($0) }.joined(separator: "\u{2060}")
        }.joined(separator: "\u{00A0}· ")
    }

    /// A request in the list of the latest: the time, then the input and output.
    static func detailLine(_ detail: AIUsageDetailRow) -> String {
        var parts = [
            Self.timeFormatter.string(from: detail.date),
            "输入 " + AIUsageNumber.text(detail.inputTokens),
            "输出 " + AIUsageNumber.text(detail.outputTokens),
        ]
        if detail.cachedInputTokens > 0 { parts.append("缓存命中 " + AIUsageNumber.text(detail.cachedInputTokens)) }
        if detail.reasoningTokens > 0 { parts.append("思考 " + AIUsageNumber.text(detail.reasoningTokens)) }
        if let total = detail.providerTotalTokens { parts.append("服务商总量 " + AIUsageNumber.text(total)) }
        parts += accountingParts(detail.accounting)
        return parts.joined(separator: " · ")
    }

    private static let timeFormatter: DateFormatter = {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "zh_CN")
        formatter.dateFormat = "M月d日 HH:mm"
        return formatter
    }()

    static let storedOnlyHere = "只记在本机，不进备份。"
    static let estimateNote = "只记在本机，不进备份。带“估”的是应用按文字长度估的，供应商没有返回用量。"
    static let noUsage = "这段时间还没有用量记录。"

    /// The balance as a line, or nil while there is nothing to say.
    static func balanceLine(_ state: AIBalanceStore.State, refreshing: Bool) -> String? {
        switch state {
        case .loaded(let balance):
            return "余额 " + balance.display + (balance.note.map { " · " + $0 } ?? "")
        case .failed(let reason):
            return "余额查询失败：" + reason
        case .idle:
            return refreshing ? "余额 查询中…" : nil
        }
    }
}

// MARK: - The line on the AI 大模型 card

/// 今天 X tokens · 本月 Y, and for DeepSeek the balance; one tap opens 用量.
struct AIUsageSummaryRow: View {
    @ObservedObject var store: TranslationSettingsStore
    @Environment(\.modelContext) private var modelContext
    @State private var loader = AIUsageLoader()
    private let balances = AIBalanceStore.shared

    init(store: TranslationSettingsStore) {
        self.store = store
    }

    var body: some View {
        let active = store.aiProviders.active
        let now = Date()
        let today = AIUsageSummary.totals(loader.rows, in: .today, now: now)
        let month = AIUsageSummary.totals(loader.rows, in: .thisMonth, now: now)
        NavigationLink {
            AIUsagePageView(store: store).settingsSubpage()
        } label: {
            VStack(alignment: .leading, spacing: 3) {
                Text("今天 \(AIUsageNumber.tokens(today.totalTokens)) · 本月 \(AIUsageNumber.text(month.totalTokens))")
                    .foregroundStyle(Color.primary)
                    .accessibilityIdentifier("usageSummaryLine")
                if AIBalanceStore.hasBalance(baseURL: active.baseURL),
                   let line = AIUsageNaming.balanceLine(
                       balances.state(for: active.id), refreshing: balances.refreshing.contains(active.id)
                   )
                {
                    Text(line).font(.subheadline).foregroundStyle(JerreaderTheme.secondaryText)
                        .accessibilityIdentifier("usageBalanceLine")
                }
            }
        }
        .accessibilityIdentifier("usageSummaryRow")
        // Again when 换模型 picks another provider, as on Android.
        .task(id: active.id) {
            loader.reload(from: modelContext)
            await balances.refresh(entryID: active.id, baseURL: active.baseURL, apiKey: store.apiKey(for: active.id))
        }
        .onReceive(NotificationCenter.default.publisher(for: .aiUsageDidChange).receive(on: DispatchQueue.main)) { _ in
            loader.reload(from: modelContext)
        }
    }
}

/// A usage line in footnote grey that wraps only between its parts.
struct AIUsageLineText: View {
    @Environment(\.dynamicTypeSize) private var typeSize
    let line: String

    init(_ line: String) { self.line = line }

    var body: some View {
        Text(typeSize.isAccessibilitySize ? line : AIUsageNaming.drawn(line))
            .lineLimit(nil)
            .fixedSize(horizontal: false, vertical: true)
            .font(.footnote).foregroundStyle(JerreaderTheme.secondaryText)
            .accessibilityLabel(line)
    }
}

// MARK: - 用量与余额 in a provider's page

/// The section of a provider's own page: the balance (DeepSeek only), today,
/// the last 7 days and the month, and the way to the 用量 page.
struct ProviderUsageSection: View {
    @ObservedObject var store: TranslationSettingsStore
    let entryID: String
    @Environment(\.modelContext) private var modelContext
    @State private var loader = AIUsageLoader()
    private let balances = AIBalanceStore.shared

    init(store: TranslationSettingsStore, entryID: String) {
        self.store = store
        self.entryID = entryID
    }

    private var entry: AIProviderEntry? { store.aiProviders.entry(entryID) }

    var body: some View {
        let now = Date()
        let mine = loader.rows.filter { $0.providerID == entryID }
        Section {
            if let entry, AIBalanceStore.hasBalance(baseURL: entry.baseURL) {
                balanceRow(entry)
            }
            ForEach([AIUsageRange.today, .week, .thisMonth]) { range in
                let totals = AIUsageSummary.totals(mine, in: range, now: now)
                VStack(alignment: .leading, spacing: 2) {
                    Text(range == .week ? "近 7 天" : range.title)
                    AIUsageLineText(totals.isEmpty ? "没有请求" : AIUsageNaming.line(totals))
                }
                .accessibilityElement(children: .combine)
                .accessibilityIdentifier("providerUsage-" + range.title)
            }
            // One row carries the loading, so it runs once and not for every row.
            NavigationLink("全部用量") { AIUsagePageView(store: store, providerID: entryID).settingsSubpage() }
                .accessibilityIdentifier("providerUsageDetailLink")
                .task {
                    loader.reload(from: modelContext)
                    if let entry {
                        await balances.refresh(
                            entryID: entry.id, baseURL: entry.baseURL, apiKey: store.apiKey(for: entry.id)
                        )
                    }
                }
                .onReceive(NotificationCenter.default.publisher(for: .aiUsageDidChange).receive(on: DispatchQueue.main)) { _ in
                    loader.reload(from: modelContext)
                }
        } header: { Text("用量与余额").sectionTitle() } footer: {
            Text(AIUsageNaming.storedOnlyHere)
        }
    }

    @ViewBuilder
    private func balanceRow(_ entry: AIProviderEntry) -> some View {
        let state = balances.state(for: entry.id)
        let refreshing = balances.refreshing.contains(entry.id)
        HStack {
            Text("余额")
            Spacer()
            if refreshing, case .idle = state {
                ProgressView()
            } else if let line = AIUsageNaming.balanceLine(state, refreshing: refreshing) {
                Text(line.replacingOccurrences(of: "余额 ", with: ""))
                    .foregroundStyle(isFailure(state) ? JerreaderTheme.gold : JerreaderTheme.secondaryText)
                    .multilineTextAlignment(.trailing)
            } else {
                Text("填写 API Key 后显示").foregroundStyle(JerreaderTheme.secondaryText)
            }
            Button {
                Task {
                    await balances.refresh(
                        entryID: entry.id, baseURL: entry.baseURL, apiKey: store.apiKey(for: entry.id)
                    )
                }
            } label: { Image(systemName: "arrow.clockwise") }
                .buttonStyle(.borderless)
                .disabled(refreshing)
                .accessibilityLabel("刷新余额")
                .accessibilityIdentifier("refreshBalanceButton")
        }
        .accessibilityIdentifier("providerBalanceRow")
    }

    private func isFailure(_ state: AIBalanceStore.State) -> Bool {
        if case .failed = state { return true }
        return false
    }
}

// MARK: - 用量

/// 用量: the totals of a time range, by provider and model and by feature,
/// the latest requests, and 清空用量记录.
struct AIUsagePageView: View {
    @ObservedObject var store: TranslationSettingsStore
    /// Only this provider entry's requests, from its own page.
    var providerID: String?
    @Environment(\.modelContext) private var modelContext
    @State private var loader = AIUsageLoader()
    @State private var range: AIUsageRange = .today
    @State private var confirmClear = false

    init(store: TranslationSettingsStore, providerID: String? = nil) {
        self.store = store
        self.providerID = providerID
    }

    private var settings: AIProviderSettings { store.aiProviders }

    var body: some View {
        let now = Date()
        let all = providerID.map { id in loader.rows.filter { $0.providerID == id } } ?? loader.rows
        let rows = AIUsageSummary.rows(all, in: range, now: now)
        let totals = AIUsageSummary.totals(all, in: range, now: now)
        let start = range.start(now: now)
        let details = loader.details.filter { detail in
            (providerID == nil || detail.providerID == providerID) && (start.map { detail.date >= $0 } ?? true)
        }
        StoreSettingsList {
            Section {
                Picker("时间范围", selection: $range) {
                    ForEach(AIUsageRange.pageRanges) { Text($0.title).tag($0) }
                }
                .jerreaderAdaptivePicker()
                .listRowBackground(Color.clear)
                .listRowInsets(EdgeInsets())
                .accessibilityIdentifier("usageRangePicker")
            }
            Section {
                VStack(alignment: .leading, spacing: 3) {
                    Text(AIUsageNumber.tokens(totals.totalTokens))
                        .font(.title3.weight(.semibold))
                        .monospacedDigit()
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityIdentifier("usageTotalTokens")
                    if !totals.isEmpty {
                        AIUsageLineText(AIUsageNaming.line(totals))
                            .accessibilityIdentifier("usageTotalLine")
                    }
                }
            } header: { Text("合计").sectionTitle() } footer: {
                Text(totals.isEmpty ? AIUsageNaming.noUsage : AIUsageNaming.estimateNote)
                    .accessibilityIdentifier("usageTotalNote")
            }
            if !rows.isEmpty {
                Section {
                    ForEach(AIUsageSummary.byModel(rows)) { group in
                        groupRow(
                            title: group.model,
                            subtitle: AIUsageNaming.providerName(group.providerID, in: settings)
                                + " · " + AIUsageNaming.line(group.totals)
                        )
                    }
                } header: { Text("按供应商和模型").sectionTitle() }
                Section {
                    ForEach(AIUsageSummary.byFeature(rows)) { group in
                        groupRow(title: group.feature?.title ?? "其他", subtitle: AIUsageNaming.line(group.totals))
                    }
                } header: { Text("按功能").sectionTitle() }
            }
            if !details.isEmpty {
                Section {
                    ForEach(details) { detail in detailRow(detail) }
                } header: { Text("最近明细").sectionTitle() } footer: {
                    Text("明细只留 30 天。")
                }
            }
            Section {
                Button("清空用量记录", role: .destructive) { confirmClear = true }
                    .accessibilityIdentifier("clearUsageButton")
                    .confirmationDialog("清空用量记录？", isPresented: $confirmClear, titleVisibility: .visible) {
                        Button("清空", role: .destructive) {
                            Task {
                                await AIUsageRecorder.shared.clear()
                                loader.reload(from: modelContext)
                            }
                        }
                        Button("取消", role: .cancel) {}
                    } message: {
                        Text("本机记下的所有用量和明细都会删除，无法恢复。")
                    }
            }
        }
        .settingsList()
        .navigationTitle("用量").navigationBarTitleDisplayMode(.inline)
        .task { loader.reload(from: modelContext) }
        .onReceive(NotificationCenter.default.publisher(for: .aiUsageDidChange).receive(on: DispatchQueue.main)) { _ in
            loader.reload(from: modelContext)
        }
    }

    private func groupRow(title: String, subtitle: String) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(title).fixedSize(horizontal: false, vertical: true)
            AIUsageLineText(subtitle)
        }
        .accessibilityElement(children: .combine)
    }

    private func detailRow(_ detail: AIUsageDetailRow) -> some View {
        HStack(alignment: .top) {
            VStack(alignment: .leading, spacing: 2) {
                Text(AIUsageFeature(storedID: detail.feature).title + " · " + detail.model)
                AIUsageLineText(AIUsageNaming.detailLine(detail))
            }
            Spacer()
            if detail.estimated { Text("估").font(.caption).foregroundStyle(JerreaderTheme.secondaryText) }
            if !detail.succeeded { Text("失败").font(.caption).foregroundStyle(JerreaderTheme.gold) }
        }
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("usageDetailRow")
    }
}
