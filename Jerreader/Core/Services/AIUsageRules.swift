import Foundation

// 2.9.0 (docs/SPEC_2.9.0.md section 5): the rules around counting what the AI
// models cost, apart from the parsing in AIUsage.swift and from the screens
// and the storage: the features a request is counted under, the record one
// request leaves, when a chat stream is asked for its usage, the DeepSeek
// balance, how a total reads, and how the stored days are added up. Plain
// values with no UI and no storage, so the host tests compile them; the cases
// are shared/parity/ai_usage.json, which Android reads too.

// MARK: - Features

/// What a request was made for. The ids are the stored ones and the ones of
/// the shared fixture; the words are the screens'.
enum AIUsageFeature: String, CaseIterable, Sendable {
    case translate
    case explain
    case action
    case pageTranslate
    case vision
    /// 2.10.0 (R3): the learning tasks, counted apart from translation.
    case organize
    case quiz
    case quizExplain
    case grading
    case photoAssist
    case test
    case other

    var title: String {
        switch self {
        case .translate: return "翻译"
        case .explain: return "讲解"
        case .action: return "直译与追问"
        case .pageTranslate: return "整页翻译"
        case .vision: return "看图识字"
        case .organize: return "整理"
        case .quiz: return "出题"
        case .quizExplain: return "讲题"
        case .grading: return "分级"
        case .photoAssist: return "拍照辅助"
        case .test: return "测试连接"
        case .other: return "其他"
        }
    }

    /// A stored id this build does not know reads as `other`.
    init(storedID: String) {
        self = AIUsageFeature(rawValue: storedID) ?? .other
    }
}

/// Who asked: the caller says what it is making the request for, the code
/// that sends it reads that. A request nobody declared is counted as `other`.
///
///     try await AIUsageContext.$feature.withValue(.pageTranslate) { try await ... }
enum AIUsageContext {
    @TaskLocal static var feature: AIUsageFeature = .other
}

// MARK: - One request

/// What one request that went out is counted as. The token fields are 0 where
/// the service said nothing and nothing was estimated.
struct AIUsageRecord: Equatable, Sendable {
    var date: Date
    var feature: AIUsageFeature
    /// The id of the provider entry in the settings, `AIUsageRecord.proxyID`
    /// for the AI 代理.
    var providerID: String
    var model: String
    var inputTokens: Int
    var cachedInputTokens: Int
    var outputTokens: Int
    var reasoningTokens: Int
    /// Some of the numbers are an estimate: the service reported no usage.
    var estimated: Bool
    var succeeded: Bool

    var providerTotalTokens: Int?
    var toolInputTokens = 0
    var cancelled = false
    var transportSucceeded = false
    var contentReceived = false

    var accounting: AIUsageAccounting {
        AIUsageAccounting.request(
            input: inputTokens, output: outputTokens, tools: toolInputTokens, total: providerTotalTokens,
            cancelled: cancelled, response: transportSucceeded, content: contentReceived
        )
    }

    static let proxyID = "ai-backend-proxy"

    /// A request's record. A side the service reported nothing for is
    /// estimated from its text, and the record says so.
    /// - Parameters:
    ///   - inputText: every text part sent (the instructions, the history and
    ///     the message) joined with no separator.
    ///   - outputText: the text that came back, even when the stream broke.
    static func make(
        feature: AIUsageFeature,
        providerID: String,
        model: String,
        reported: AIUsage?,
        inputText: String,
        outputText: String,
        succeeded: Bool,
        cancelled: Bool = false,
        transportSucceeded: Bool? = nil,
        at date: Date = Date()
    ) -> AIUsageRecord {
        var estimated = false
        let input: Int
        if let tokens = reported?.inputTokens {
            input = tokens
        } else if reported?.providerTotalTokens != nil {
            input = 0
        } else {
            input = AIUsageEstimate.tokens(for: inputText)
            estimated = true
        }
        let output: Int
        if let tokens = reported?.outputTokens {
            output = tokens
        } else if reported?.providerTotalTokens != nil {
            output = 0
        } else {
            output = AIUsageEstimate.tokens(for: outputText)
            estimated = true
        }
        return AIUsageRecord(
            date: date, feature: feature, providerID: providerID, model: model,
            inputTokens: input,
            cachedInputTokens: reported?.cachedInputTokens ?? 0,
            outputTokens: output,
            reasoningTokens: reported?.reasoningTokens ?? 0,
            estimated: estimated, succeeded: succeeded && !cancelled,
            providerTotalTokens: reported?.providerTotalTokens, toolInputTokens: reported?.toolInputTokens ?? 0,
            cancelled: cancelled || (!succeeded && Task.isCancelled),
            transportSucceeded: transportSucceeded ?? (succeeded || reported != nil),
            contentReceived: !outputText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        )
    }
}

extension AIUsageRecord {
    /// A request the service answered with a non-2xx status: one failure with
    /// no tokens, and nothing estimated (a refused request is not billed;
    /// shared/parity/ai_usage.json `recording`).
    static func refused(
        feature: AIUsageFeature,
        providerID: String,
        model: String,
        at date: Date = Date()
    ) -> AIUsageRecord {
        AIUsageRecord(
            date: date, feature: feature, providerID: providerID, model: model,
            inputTokens: 0, cachedInputTokens: 0, outputTokens: 0, reasoningTokens: 0,
            estimated: false, succeeded: false
        )
    }
}

/// Takes the record of a request. It must not wait and must not fail: counting
/// never changes what the request does.
protocol AIUsageRecording: Sendable {
    func record(_ record: AIUsageRecord)
}

/// A recorder that keeps nothing.
struct AIUsageDiscard: AIUsageRecording {
    func record(_ record: AIUsageRecord) {}
}

// MARK: - Asking a stream for its usage

enum AIStreamOptions {
    /// Whether a chat-completions stream is sent
    /// `"stream_options": {"include_usage": true}`. Zhipu already puts usage on
    /// its last chunk and names the option differently; MiniMax and custom
    /// endpoints are not known to accept it, so they are left alone and
    /// estimated when silent. The other formats report usage without asking.
    static func sendsIncludeUsage(provider: DirectAIProviderChoice, style: AIAPIStyle) -> Bool {
        guard style == .chatCompletions else { return false }
        switch provider {
        case .openAI, .deepSeek, .qwen, .doubao, .kimi, .gemini:
            return true
        case .zhipu, .minimax, .openAICompatible, .anthropic, .chatGPTPlan:
            return false
        }
    }
}

// MARK: - DeepSeek balance

/// A DeepSeek balance (the user's choice, 2026-12-08: only DeepSeek shows
/// one, nothing is worked out in money for the others).
struct AIBalance: Equatable, Sendable {
    struct Entry: Equatable, Sendable {
        var currency: String
        var total: String
        var granted: String
        var toppedUp: String
    }

    var available: Bool
    var entries: [Entry]
    /// The line shown: the first entry whose total is above zero, else the first.
    var display: String
    /// 余额不足 when the account says it cannot be used.
    var note: String?

    static let host = "api.deepseek.com"

    /// Where the balance is asked, whatever path the provider's address has;
    /// nil unless the address is https, has no user name and its host is DeepSeek's.
    static func url(forBaseURL baseURL: String) -> URL? {
        let text = baseURL.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let components = URLComponents(string: text),
              components.scheme?.lowercased() == "https",
              components.user == nil, components.password == nil,
              let host = components.host?.lowercased(), host == Self.host
        else { return nil }
        var result = URLComponents()
        result.scheme = "https"
        result.host = host
        result.port = components.port
        result.path = "/user/balance"
        return result.url
    }

    /// GET with the key as a bearer token.
    static func request(baseURL: String, apiKey: String) -> URLRequest? {
        guard let url = url(forBaseURL: baseURL) else { return nil }
        var request = URLRequest(url: url)
        request.httpMethod = "GET"
        request.timeoutInterval = 15
        request.setValue("Bearer \(apiKey)", forHTTPHeaderField: "Authorization")
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        return request
    }

    /// Reads the answer of `/user/balance`; nil when it has no balance in it.
    /// The amounts stay the decimal strings the service wrote.
    static func parse(_ data: Data) -> AIBalance? {
        guard let object = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
              let infos = object["balance_infos"] as? [[String: Any]]
        else { return nil }
        let entries = infos.compactMap { info -> Entry? in
            guard let currency = info["currency"] as? String,
                  let total = amount(info["total_balance"])
            else { return nil }
            return Entry(
                currency: currency,
                total: total,
                granted: amount(info["granted_balance"]) ?? "0.00",
                toppedUp: amount(info["topped_up_balance"]) ?? "0.00"
            )
        }
        guard let first = entries.first else { return nil }
        let shown = entries.first { (Decimal(string: $0.total, locale: Locale(identifier: "en_US_POSIX")) ?? 0) > 0 } ?? first
        let available = (object["is_available"] as? Bool) ?? true
        return AIBalance(
            available: available,
            entries: entries,
            display: symbol(shown.currency) + shown.total,
            note: available ? nil : "余额不足"
        )
    }

    private static func symbol(_ currency: String) -> String {
        switch currency.uppercased() {
        case "CNY": return "¥"
        case "USD": return "$"
        default: return currency + " "
        }
    }

    private static func amount(_ value: Any?) -> String? {
        if let text = value as? String { return text }
        if let number = value as? NSNumber { return number.stringValue }
        return nil
    }
}

// MARK: - Reading a total

enum AIUsageNumber {
    /// A token count as the screens write it: as it is below ten thousand,
    /// "1.2 万" from there, "1.3 亿" from a hundred million. One decimal,
    /// dropped when it is 0 ("34 万").
    static func text(_ count: Int) -> String {
        let count = max(0, count)
        guard count >= 10_000 else { return String(count) }
        // Whole numbers throughout: tenths of 万, half up. A float would turn
        // 11 500 (1.15 万) into 1.1 or 1.2 depending on how it rounds.
        let tenthsOfWan = (count + 500) / 1_000
        if tenthsOfWan < 100_000 { return trimmed(tenths: tenthsOfWan) + " 万" }
        return trimmed(tenths: (count + 5_000_000) / 10_000_000) + " 亿"
    }

    private static func trimmed(tenths: Int) -> String {
        tenths % 10 == 0 ? String(tenths / 10) : "\(tenths / 10).\(tenths % 10)"
    }

    /// "1.2 万 tokens"; always followed by the unit.
    static func tokens(_ count: Int) -> String {
        text(count) + " tokens"
    }
}

// MARK: - Adding the days up

/// One stored day of one provider entry, model and feature.
struct AIUsageAccounting: Equatable, Sendable {
    // Signed correction to the legacy input + output sum. Unknowns and conflicts
    // are computed per request before aggregation, so they never cancel out.
    var adjustment = 0
    var tools = 0
    var unknown = 0
    var conflicts = 0
    var cancelled = 0
    var responses = 0
    var answers = 0
    var measured = 0

    static func request(
        input: Int, output: Int, tools: Int, total: Int?,
        cancelled: Bool, response: Bool, content: Bool
    ) -> Self {
        let known = input + output + tools
        let difference = (total ?? known) - known
        return Self(
            adjustment: tools + difference, tools: tools, unknown: max(0, difference),
            conflicts: difference < 0 ? 1 : 0, cancelled: cancelled ? 1 : 0,
            responses: response ? 1 : 0, answers: content ? 1 : 0, measured: 1
        )
    }

    mutating func add(_ other: Self) {
        adjustment += other.adjustment
        tools += other.tools
        unknown += other.unknown
        conflicts += other.conflicts
        cancelled += other.cancelled
        responses += other.responses
        answers += other.answers
        measured += other.measured
    }
}

struct AIUsageDayRow: Equatable, Sendable {
    var day: String
    var providerID: String
    var model: String
    var feature: String
    var requests: Int
    var failures: Int
    var estimates: Int
    var accounting = AIUsageAccounting()
    var inputTokens: Int
    var cachedInputTokens: Int
    var outputTokens: Int
    var reasoningTokens: Int
}

/// One stored request, kept 30 days.
struct AIUsageDetailRow: Equatable, Sendable, Identifiable {
    var id: UUID
    var date: Date
    var providerID: String
    var model: String
    var feature: String
    var inputTokens: Int
    var cachedInputTokens: Int
    var outputTokens: Int
    var reasoningTokens: Int
    var estimated: Bool
    var succeeded: Bool
    var providerTotalTokens: Int?
    var accounting = AIUsageAccounting()
}

/// What a set of requests came to.
struct AIUsageTotals: Equatable, Sendable {
    var requests = 0
    var failures = 0
    var estimates = 0
    var inputTokens = 0
    var cachedInputTokens = 0
    var outputTokens = 0
    var reasoningTokens = 0
    var accounting = AIUsageAccounting()

    /// Input and output: the number a line shows. The cached and the
    /// reasoning tokens are parts of those two and are not added again.
    var totalTokens: Int { inputTokens + outputTokens + accounting.adjustment }

    var isEmpty: Bool { requests == 0 }

    mutating func add(_ row: AIUsageDayRow) {
        requests += row.requests
        accounting.add(row.accounting)
        failures += row.failures
        estimates += row.estimates
        inputTokens += row.inputTokens
        cachedInputTokens += row.cachedInputTokens
        outputTokens += row.outputTokens
        reasoningTokens += row.reasoningTokens
    }
}

/// The stored days are keyed by the local date, "yyyy-MM-dd".
enum AIUsageDay {
    static func key(for date: Date, calendar: Calendar = .current) -> String {
        let parts = calendar.dateComponents([.year, .month, .day], from: date)
        return String(format: "%04d-%02d-%02d", parts.year ?? 0, parts.month ?? 0, parts.day ?? 0)
    }
}

/// The time ranges of the 用量 page, and the month of the top card.
enum AIUsageRange: CaseIterable, Identifiable, Sendable {
    case today
    case week
    case thirtyDays
    case all
    /// The calendar month so far; the top card and 用量与余额.
    case thisMonth

    /// The ranges the page offers.
    static let pageRanges: [AIUsageRange] = [.today, .week, .thirtyDays, .all]

    var id: Self { self }

    var title: String {
        switch self {
        case .today: return "今天"
        case .week: return "7 天"
        case .thirtyDays: return "30 天"
        case .all: return "全部"
        case .thisMonth: return "本月"
        }
    }

    /// The first day of the range, as a day key; nil for all of it.
    func firstDay(now: Date, calendar: Calendar = .current) -> String? {
        let start: Date?
        switch self {
        case .today: start = calendar.startOfDay(for: now)
        case .week: start = calendar.date(byAdding: .day, value: -6, to: calendar.startOfDay(for: now))
        case .thirtyDays: start = calendar.date(byAdding: .day, value: -29, to: calendar.startOfDay(for: now))
        case .thisMonth: start = calendar.dateInterval(of: .month, for: now)?.start
        case .all: return nil
        }
        return start.map { AIUsageDay.key(for: $0, calendar: calendar) }
    }

    func includes(day: String, now: Date, calendar: Calendar = .current) -> Bool {
        guard let first = firstDay(now: now, calendar: calendar) else { return true }
        return day >= first
    }

    /// The first moment of the range, for the requests listed.
    func start(now: Date, calendar: Calendar = .current) -> Date? {
        guard let first = firstDay(now: now, calendar: calendar) else { return nil }
        let parts = first.split(separator: "-").compactMap { Int($0) }
        guard parts.count == 3 else { return nil }
        return calendar.date(from: DateComponents(year: parts[0], month: parts[1], day: parts[2]))
    }
}

/// A total with what it is of: a provider's model, or a feature.
struct AIUsageGroup: Equatable, Sendable, Identifiable {
    var id: String
    var providerID: String
    var model: String
    var feature: AIUsageFeature?
    var totals: AIUsageTotals
}

enum AIUsageSummary {
    static func rows(_ rows: [AIUsageDayRow], in range: AIUsageRange, now: Date, calendar: Calendar = .current) -> [AIUsageDayRow] {
        rows.filter { range.includes(day: $0.day, now: now, calendar: calendar) }
    }

    static func totals(_ rows: [AIUsageDayRow], in range: AIUsageRange, now: Date, calendar: Calendar = .current) -> AIUsageTotals {
        var totals = AIUsageTotals()
        for row in Self.rows(rows, in: range, now: now, calendar: calendar) { totals.add(row) }
        return totals
    }

    /// By provider and model, the biggest first.
    static func byModel(_ rows: [AIUsageDayRow]) -> [AIUsageGroup] {
        var groups: [String: AIUsageGroup] = [:]
        for row in rows {
            let id = row.providerID + "\u{1F}" + row.model
            var group = groups[id] ?? AIUsageGroup(
                id: id, providerID: row.providerID, model: row.model, feature: nil, totals: AIUsageTotals()
            )
            group.totals.add(row)
            groups[id] = group
        }
        return sorted(groups)
    }

    /// By feature, the biggest first.
    static func byFeature(_ rows: [AIUsageDayRow]) -> [AIUsageGroup] {
        var groups: [String: AIUsageGroup] = [:]
        for row in rows {
            let feature = AIUsageFeature(storedID: row.feature)
            var group = groups[feature.rawValue] ?? AIUsageGroup(
                id: feature.rawValue, providerID: "", model: "", feature: feature, totals: AIUsageTotals()
            )
            group.totals.add(row)
            groups[feature.rawValue] = group
        }
        return sorted(groups)
    }

    private static func sorted(_ groups: [String: AIUsageGroup]) -> [AIUsageGroup] {
        groups.values.sorted {
            $0.totals.totalTokens != $1.totals.totalTokens
                ? $0.totals.totalTokens > $1.totals.totalTokens
                : $0.id < $1.id
        }
    }

    /// How long a request is kept on its own; the day totals stay.
    static let detailRetentionDays = 30
}
