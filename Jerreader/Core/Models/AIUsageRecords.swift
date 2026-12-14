import Foundation
import SwiftData

/// One local day of AI use (2.9.0): the requests of one provider entry, model
/// and feature added up. Kept for good; the requests themselves are kept 30
/// days (`AIUsageDetailRecord`). Not in the backup (docs/SPEC_2.9.0.md 5.2).
@Model
final class AIUsageDayRecord {
    /// `day|providerID|model|feature`; one row for each.
    @Attribute(.unique) var key: String
    /// The local date, "yyyy-MM-dd".
    var day: String
    var providerID: String
    var model: String
    /// `AIUsageFeature.rawValue`.
    var feature: String
    var requests: Int = 0
    var failures: Int = 0
    /// How many of the requests had no usage from the service and were estimated.
    var estimates: Int = 0
    var inputTokens: Int = 0
    var cachedInputTokens: Int = 0
    var outputTokens: Int = 0
    var reasoningTokens: Int = 0

    init(day: String, providerID: String, model: String, feature: String) {
        key = Self.key(day: day, providerID: providerID, model: model, feature: feature)
        self.day = day
        self.providerID = providerID
        self.model = model
        self.feature = feature
    }

    static func key(day: String, providerID: String, model: String, feature: String) -> String {
        [day, providerID, model, feature].joined(separator: "|")
    }

    var row: AIUsageDayRow {
        AIUsageDayRow(
            day: day, providerID: providerID, model: model, feature: feature,
            requests: requests, failures: failures, estimates: estimates,
            inputTokens: inputTokens, cachedInputTokens: cachedInputTokens,
            outputTokens: outputTokens, reasoningTokens: reasoningTokens
        )
    }
}

/// One request that went out (2.9.0), kept 30 days.
@Model
final class AIUsageDetailRecord {
    @Attribute(.unique) var id: UUID
    var date: Date
    var providerID: String
    var model: String
    var feature: String
    var inputTokens: Int = 0
    var cachedInputTokens: Int = 0
    var outputTokens: Int = 0
    var reasoningTokens: Int = 0
    var estimated: Bool = false
    var succeeded: Bool = true

    init(_ record: AIUsageRecord) {
        id = UUID()
        date = record.date
        providerID = record.providerID
        model = record.model
        feature = record.feature.rawValue
        inputTokens = record.inputTokens
        cachedInputTokens = record.cachedInputTokens
        outputTokens = record.outputTokens
        reasoningTokens = record.reasoningTokens
        estimated = record.estimated
        succeeded = record.succeeded
    }

    var row: AIUsageDetailRow {
        AIUsageDetailRow(
            id: id, date: date, providerID: providerID, model: model, feature: feature,
            inputTokens: inputTokens, cachedInputTokens: cachedInputTokens,
            outputTokens: outputTokens, reasoningTokens: reasoningTokens,
            estimated: estimated, succeeded: succeeded
        )
    }
}
