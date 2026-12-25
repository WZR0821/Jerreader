import Foundation
import Observation

/// Why a balance could not be read; shown after 余额查询失败.
enum AIBalanceError: LocalizedError, Equatable, Sendable {
    case keyRejected(Int)
    case status(Int)
    case network
    case unreadable

    var errorDescription: String? {
        switch self {
        case .keyRejected(let status): return "API Key 被拒绝（HTTP \(status)）"
        case .status(let status): return "服务返回 HTTP \(status)"
        case .network: return "网络连接失败"
        case .unreadable: return "返回里没有余额信息"
        }
    }
}

/// Asks DeepSeek for the account balance (2.9.0, docs/SPEC_2.9.0.md 5.3). It
/// costs no tokens and is not counted as a request.
struct AIBalanceService: Sendable {
    private let client: any BackendTranslationHTTPClient

    init(client: any BackendTranslationHTTPClient = URLSessionBackendTranslationHTTPClient()) {
        self.client = client
    }

    func balance(baseURL: String, apiKey: String) async throws -> AIBalance {
        guard let request = AIBalance.request(baseURL: baseURL, apiKey: apiKey) else {
            throw AIBalanceError.unreadable
        }
        let data: Data
        let response: HTTPURLResponse
        do {
            (data, response) = try await client.data(for: request)
        } catch is CancellationError {
            throw CancellationError()
        } catch let error as URLError where error.code == .cancelled {
            // URLSession has its own word for it; the network did not fail.
            throw CancellationError()
        } catch {
            throw AIBalanceError.network
        }
        guard (200 ..< 300).contains(response.statusCode) else {
            throw response.statusCode == 401 || response.statusCode == 403
                ? AIBalanceError.keyRejected(response.statusCode)
                : AIBalanceError.status(response.statusCode)
        }
        guard let balance = AIBalance.parse(data) else { throw AIBalanceError.unreadable }
        return balance
    }
}

/// The balances shown, one for each provider entry: asked when a page that
/// shows one opens or is refreshed, never twice within 30 seconds, and never
/// without a key. Only DeepSeek has one.
@MainActor
@Observable
final class AIBalanceStore {
    enum State: Equatable {
        case idle
        case loaded(AIBalance)
        /// The reason, for 余额查询失败.
        case failed(String)
    }

    static let shared = AIBalanceStore()
    static let minimumInterval: TimeInterval = 30

    private(set) var states: [String: State] = [:]
    private(set) var refreshing: Set<String> = []
    @ObservationIgnored private var lastAsked: [String: Date] = [:]
    @ObservationIgnored private let service: AIBalanceService
    @ObservationIgnored private let now: @Sendable () -> Date

    init(
        service: AIBalanceService = AIBalanceService(),
        now: @escaping @Sendable () -> Date = { Date() }
    ) {
        self.service = service
        self.now = now
    }

    func state(for entryID: String) -> State {
        states[entryID] ?? .idle
    }

    func isFailure(_ entryID: String) -> Bool {
        if case .failed = state(for: entryID) { return true }
        return false
    }

    /// Whether a provider at this address has a balance to show.
    static func hasBalance(baseURL: String) -> Bool {
        AIBalance.url(forBaseURL: baseURL) != nil
    }

    /// Asks again unless it was asked less than 30 seconds ago with the same
    /// key, there is no key, or the provider has no balance. The request is the
    /// store's: a row that is redrawn or left stops waiting, and the answer is
    /// still kept.
    /// - Returns: whether a request went out.
    @discardableResult
    func refresh(entryID: String, baseURL: String, apiKey: String) async -> Bool {
        let key = apiKey.trimmingCharacters(in: .whitespacesAndNewlines)
        guard Self.hasBalance(baseURL: baseURL), !key.isEmpty else {
            states[entryID] = .idle
            return false
        }
        let asked = now()
        // Another key is another ask, even at once.
        let token = "\(entryID)\u{1F}\(baseURL)\u{1F}\(key.hashValue)"
        if let last = lastAsked[token], asked.timeIntervalSince(last) < Self.minimumInterval {
            return false
        }
        lastAsked[token] = asked
        refreshing.insert(entryID)
        defer { refreshing.remove(entryID) }
        let service = service
        let request = Task { try await service.balance(baseURL: baseURL, apiKey: key) }
        do {
            states[entryID] = .loaded(try await request.value)
        } catch is CancellationError {
            lastAsked[token] = nil
        } catch {
            states[entryID] = .failed((error as? LocalizedError)?.errorDescription ?? "未知原因")
        }
        return true
    }
}
