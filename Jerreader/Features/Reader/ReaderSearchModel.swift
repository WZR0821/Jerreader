import Foundation
import Observation

/// Same steps as Android's `BookSearchPhase`.
enum ReaderSearchPhase {
    case idle, searching, more, results, empty, unsupported, failed
}

/// In-book search state, split out of `EPUBReaderViewModel`. Only the search
/// panel reads it, so with Observation a new result list redraws that panel
/// and nothing else on the reader screen.
@MainActor
@Observable
final class ReaderSearchModel {
    /// Hits are shown this many at a time, as on Android.
    static let batchSize = 80

    private(set) var results: [ReaderSearchResult] = []
    private(set) var phase = ReaderSearchPhase.idle
    private(set) var errorMessage: String?
    private(set) var lastQuery = ""
    /// The last search was stopped before it showed anything, so its empty
    /// result list says nothing about the book.
    private(set) var wasInterrupted = false

    var isSearching: Bool { phase == .searching }

    @ObservationIgnored private var task: Task<Void, Never>?
    /// The running search while it waits for “继续加载”.
    @ObservationIgnored private var waiting: CheckedContinuation<Void, Error>?
    /// Which search may still publish; a stopped one is ignored.
    @ObservationIgnored private var generation = 0

    /// Starts a search, replacing any search still running. A result that
    /// arrives after the query changed is dropped, so a slow earlier search
    /// cannot overwrite the results of the query the reader typed last.
    func search(_ query: String, in controller: (any PublicationReaderController)?) {
        stop()
        errorMessage = nil
        lastQuery = query.trimmingCharacters(in: .whitespacesAndNewlines)
        wasInterrupted = false
        results = []
        phase = .idle

        guard !lastQuery.isEmpty else { return }
        run(in: controller)
    }

    /// “继续加载” and “重试”: the hits already shown stay.
    func loadMore(in controller: (any PublicationReaderController)?) {
        guard phase == .more || phase == .failed else { return }
        if let waiting {
            self.waiting = nil
            phase = .searching
            waiting.resume()
        } else {
            stop()
            run(in: controller)
        }
    }

    func cancel() {
        if phase == .searching {
            wasInterrupted = results.isEmpty
            phase = results.isEmpty ? .idle : .more
        }
        stop()
    }

    private func stop() {
        generation += 1
        task?.cancel()
        task = nil
        waiting?.resume(throwing: CancellationError())
        waiting = nil
    }

    /// Reads the book from the start and skips the hits already listed, so a
    /// search stopped by closing the panel or by an error picks up after them.
    private func run(in controller: (any PublicationReaderController)?) {
        guard let controller else {
            errorMessage = ReaderSearchError.unavailable.localizedDescription
            phase = .failed
            return
        }
        errorMessage = nil
        phase = .searching
        let query = lastQuery
        let current = generation
        let shown = results
        task = Task { @MainActor [weak self] in
            let listing = ReaderSearchListing(shown, limit: shown.count + ReaderSearchModel.batchSize)
            do {
                try await controller.searchInBatches(query) { locators in
                    for locator in locators {
                        if listing.skip > 0 {
                            listing.skip -= 1
                            continue
                        }
                        if listing.rows.count >= listing.limit {
                            try await self?.waitForMore(after: listing.rows, generation: current)
                            listing.limit += ReaderSearchModel.batchSize
                        }
                        listing.rows.append(ReaderSearchResult(locator: locator))
                    }
                }
                self?.publish(listing.rows, listing.rows.isEmpty ? .empty : .results, generation: current)
            } catch is CancellationError {
                return
            } catch ReaderSearchError.unavailable {
                self?.publish(
                    listing.rows, .unsupported,
                    message: ReaderSearchError.unavailable.localizedDescription,
                    generation: current
                )
            } catch {
                self?.publish(
                    listing.rows, .failed,
                    message: ReaderSearchError.failed.localizedDescription,
                    generation: current
                )
            }
        }
    }

    private func publish(
        _ rows: [ReaderSearchResult],
        _ next: ReaderSearchPhase,
        message: String? = nil,
        generation current: Int
    ) {
        guard current == generation else { return }
        results = rows
        errorMessage = message
        phase = next
    }

    /// Shows the batch and holds the search until “继续加载”. Throws when the
    /// query changes or the panel closes.
    private func waitForMore(after rows: [ReaderSearchResult], generation current: Int) async throws {
        guard current == generation else { throw CancellationError() }
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
            waiting = continuation
            publish(rows, .more, generation: current)
        }
    }
}

/// What one run has listed so far.
@MainActor
private final class ReaderSearchListing {
    var rows: [ReaderSearchResult]
    /// Hits still to pass over: the ones listed before this run.
    var skip: Int
    var limit: Int

    init(_ shown: [ReaderSearchResult], limit: Int) {
        rows = shown
        skip = shown.count
        self.limit = limit
    }
}
