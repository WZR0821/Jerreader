import Foundation
import SwiftData

// 2.10.0 (R3 batch 1): export and restore of the nine new tables' backup
// arrays (`BackupLearningFoundation`). Restore merges by each table's unique
// key and never deletes what the device has; an array missing from an older
// archive restores nothing.

@MainActor
enum LibraryBackupLearningFoundation {
    static func export(from context: ModelContext) throws -> BackupLearningFoundation {
        var out = BackupLearningFoundation()
        out.readSentences = try context.fetch(FetchDescriptor<ReadSentenceRecord>()).map {
            BackupReadSentence(
                id: $0.id, sentenceKey: $0.sentenceKey, bookID: $0.bookID, bookTitle: $0.bookTitle,
                sourceKind: $0.sourceKind, origin: $0.origin, sourceText: $0.sourceText,
                translatedText: $0.translatedText, sourceLanguage: $0.sourceLanguage,
                targetLanguage: $0.targetLanguage, providerIdentifier: $0.providerIdentifier,
                locatorJSON: $0.locatorJSON, pageIndex: $0.pageIndex, regionJSON: $0.regionJSON,
                cropFileName: $0.cropFileName, firstReadAt: $0.firstReadAt, lastReadAt: $0.lastReadAt,
                seenCount: $0.seenCount, unknownOrigin: $0.unknownOrigin, organizedAt: $0.organizedAt
            )
        }
        out.learningItems = try context.fetch(FetchDescriptor<LearningItemRecord>()).map {
            BackupLearningItem(
                id: $0.id, itemKey: $0.itemKey, kind: $0.kind, language: $0.language, canonical: $0.canonical,
                surface: $0.surface, reading: $0.reading, meaning: $0.meaning, level: $0.level,
                levelSource: $0.levelSource, dictConfirmed: $0.dictConfirmed, isHomograph: $0.isHomograph,
                status: $0.status, lookupKey: $0.lookupKey, grammarNoteIdsJson: $0.grammarNoteIdsJson,
                sourceCount: $0.sourceCount, createdAt: $0.createdAt, updatedAt: $0.updatedAt
            )
        }
        out.learningItemSources = try context.fetch(FetchDescriptor<LearningItemSourceRecord>()).map {
            BackupLearningItemSource(
                id: $0.id, itemKey: $0.itemKey, sentenceKey: $0.sentenceKey, fragment: $0.fragment,
                senseNote: $0.senseNote, createdAt: $0.createdAt
            )
        }
        out.grammarLevels = try context.fetch(FetchDescriptor<GrammarLevelCacheRecord>()).map {
            BackupGrammarLevel(grammarKey: $0.grammarKey, level: $0.level, source: $0.source, model: $0.model, estimatedAt: $0.estimatedAt)
        }
        out.quizSets = try context.fetch(FetchDescriptor<QuizSetRecord>()).map {
            BackupQuizSet(
                id: $0.id, createdAt: $0.createdAt, scopeJson: $0.scopeJson, status: $0.status,
                questionCount: $0.questionCount, prepared: $0.prepared, providerId: $0.providerId,
                model: $0.model, finishedAt: $0.finishedAt
            )
        }
        out.quizQuestions = try context.fetch(FetchDescriptor<QuizQuestionRecord>()).map {
            BackupQuizQuestion(
                id: $0.id, setId: $0.setId, position: $0.position, type: $0.type, itemKey: $0.itemKey,
                sentenceKey: $0.sentenceKey, payloadJson: $0.payloadJson, questionHash: $0.questionHash,
                status: $0.status, createdAt: $0.createdAt
            )
        }
        out.quizAnswers = try context.fetch(FetchDescriptor<QuizAnswerRecord>()).map {
            BackupQuizAnswer(
                id: $0.id, questionId: $0.questionId, setId: $0.setId, answeredAt: $0.answeredAt,
                correct: $0.correct, usedHint: $0.usedHint, grade: $0.grade, chosenJson: $0.chosenJson,
                elapsedMs: $0.elapsedMs, explanationText: $0.explanationText, explanationNote: $0.explanationNote
            )
        }
        out.fsrsStates = try context.fetch(FetchDescriptor<FSRSStateRecord>()).map {
            BackupFSRSState(
                stateKey: $0.stateKey, itemKind: $0.itemKind, itemKey: $0.itemKey, state: $0.state,
                step: $0.step, stability: $0.stability, difficulty: $0.difficulty, dueAt: $0.dueAt,
                lastReviewAt: $0.lastReviewAt, reps: $0.reps, lapses: $0.lapses,
                migratedFromLegacy: $0.migratedFromLegacy, updatedAt: $0.updatedAt
            )
        }
        return out
    }

    /// Merges the arrays in; returns how many rows were added. `bookIDMap`
    /// maps the archive's book ids to the ids they have here; a sentence
    /// whose book is not here keeps its text but loses the book (出处不明).
    @discardableResult
    static func merge(
        _ backup: BackupLearningFoundation, bookIDMap: [UUID: UUID], into context: ModelContext
    ) throws -> Int {
        var added = 0

        // Sentences. The key hashes the book id, so a remapped book changes it.
        var keyMap: [String: String] = [:]
        var sentences: [String: ReadSentenceRecord] = [:]
        for record in try context.fetch(FetchDescriptor<ReadSentenceRecord>()) { sentences[record.sentenceKey] = record }
        for item in backup.readSentences ?? [] {
            let mappedBook = item.bookID.flatMap { bookIDMap[$0] }
            let precise = ReadSentenceInput(bookID: mappedBook, sourceText: item.sourceText, translatedText: item.translatedText,
                sourceLanguage: item.sourceLanguage, targetLanguage: item.targetLanguage, providerIdentifier: item.providerIdentifier,
                locatorJSON: item.locatorJSON, pageIndex: item.pageIndex, regionJSON: item.regionJSON).practiceKey
            let legacy = ReadSentenceRules.key(bookID: mappedBook?.uuidString, pageIndex: item.pageIndex, text: item.sourceText)
            let oldArchive = item.sentenceKey == ReadSentenceRules.key(bookID: item.bookID?.uuidString, pageIndex: item.pageIndex, text: item.sourceText)
            let matchesLegacy = sentences[legacy].map { row in
                row.sourceLanguage == item.sourceLanguage && row.targetLanguage == item.targetLanguage &&
                row.locatorJSON == item.locatorJSON && row.regionJSON == item.regionJSON
            } ?? oldArchive
            let key = sentences[precise] == nil && matchesLegacy ? legacy : precise
            keyMap[item.sentenceKey] = key
            if let existing = sentences[key] {
                existing.seenCount = max(existing.seenCount, item.seenCount)
                existing.firstReadAt = min(existing.firstReadAt, item.firstReadAt)
                existing.lastReadAt = max(existing.lastReadAt, item.lastReadAt)
                if existing.organizedAt == nil { existing.organizedAt = item.organizedAt }
                continue
            }
            let record = ReadSentenceRecord(
                sentenceKey: key, bookID: mappedBook, bookTitle: item.bookTitle, sourceKind: item.sourceKind,
                origin: item.origin, sourceText: item.sourceText, translatedText: item.translatedText,
                sourceLanguage: item.sourceLanguage, targetLanguage: item.targetLanguage,
                providerIdentifier: item.providerIdentifier, locatorJSON: item.locatorJSON,
                pageIndex: item.pageIndex, regionJSON: item.regionJSON, at: item.firstReadAt
            )
            record.cropFileName = nil
            record.lastReadAt = item.lastReadAt
            record.seenCount = max(item.seenCount, 1)
            record.unknownOrigin = item.unknownOrigin || (item.bookID != nil && mappedBook == nil)
            record.organizedAt = item.organizedAt
            context.insert(record)
            sentences[key] = record
            added += 1
        }

        var items: [String: LearningItemRecord] = [:]
        for record in try context.fetch(FetchDescriptor<LearningItemRecord>()) { items[record.itemKey] = record }
        for item in backup.learningItems ?? [] where items[item.itemKey] == nil {
            let record = LearningItemRecord(
                itemKey: item.itemKey, kind: item.kind, language: item.language, canonical: item.canonical, at: item.createdAt
            )
            record.surface = item.surface
            record.reading = item.reading
            record.meaning = item.meaning
            record.level = item.level
            record.levelSource = item.levelSource
            record.dictConfirmed = item.dictConfirmed
            record.isHomograph = item.isHomograph
            record.status = item.status
            record.lookupKey = item.lookupKey
            record.grammarNoteIdsJson = item.grammarNoteIdsJson
            record.sourceCount = item.sourceCount
            record.updatedAt = item.updatedAt
            context.insert(record)
            items[item.itemKey] = record
            added += 1
        }

        var pairs = Set(try context.fetch(FetchDescriptor<LearningItemSourceRecord>()).map(\.pairKey))
        for item in backup.learningItemSources ?? [] {
            let sentenceKey = keyMap[item.sentenceKey] ?? item.sentenceKey
            guard pairs.insert(item.itemKey + "|" + sentenceKey).inserted else { continue }
            context.insert(LearningItemSourceRecord(
                itemKey: item.itemKey, sentenceKey: sentenceKey, fragment: item.fragment,
                senseNote: item.senseNote, at: item.createdAt
            ))
            added += 1
        }

        var levels: [String: GrammarLevelCacheRecord] = [:]
        for record in try context.fetch(FetchDescriptor<GrammarLevelCacheRecord>()) { levels[record.grammarKey] = record }
        for item in backup.grammarLevels ?? [] {
            if let existing = levels[item.grammarKey] {
                // What the user set is not replaced by an estimate.
                if existing.source != "user", item.source == "user" {
                    existing.level = item.level
                    existing.source = item.source
                    existing.estimatedAt = item.estimatedAt
                }
                continue
            }
            let record = GrammarLevelCacheRecord(
                grammarKey: item.grammarKey, level: item.level, source: item.source, model: item.model, at: item.estimatedAt
            )
            context.insert(record)
            levels[item.grammarKey] = record
            added += 1
        }

        var setIDs = Set(try context.fetch(FetchDescriptor<QuizSetRecord>()).map(\.id))
        for item in backup.quizSets ?? [] where setIDs.insert(item.id).inserted {
            let record = QuizSetRecord(id: item.id, at: item.createdAt)
            record.scopeJson = item.scopeJson
            record.status = item.status
            record.questionCount = item.questionCount
            record.prepared = item.prepared
            record.providerId = item.providerId
            record.model = item.model
            record.finishedAt = item.finishedAt
            context.insert(record)
            added += 1
        }
        var questionIDs = Set(try context.fetch(FetchDescriptor<QuizQuestionRecord>()).map(\.id))
        for item in backup.quizQuestions ?? [] where questionIDs.insert(item.id).inserted {
            let record = QuizQuestionRecord(id: item.id, setId: item.setId, at: item.createdAt)
            record.position = item.position
            record.type = item.type
            record.itemKey = item.itemKey
            record.sentenceKey = item.sentenceKey.map { keyMap[$0] ?? $0 }
            record.payloadJson = item.payloadJson
            record.questionHash = item.questionHash
            record.status = item.status
            context.insert(record)
            added += 1
        }
        var answerIDs = Set(try context.fetch(FetchDescriptor<QuizAnswerRecord>()).map(\.id))
        for item in backup.quizAnswers ?? [] where answerIDs.insert(item.id).inserted {
            let record = QuizAnswerRecord(id: item.id, questionId: item.questionId, setId: item.setId, at: item.answeredAt)
            record.correct = item.correct
            record.usedHint = item.usedHint
            record.grade = item.grade
            record.chosenJson = item.chosenJson
            record.elapsedMs = item.elapsedMs
            record.explanationText = item.explanationText
            record.explanationNote = item.explanationNote
            context.insert(record)
            added += 1
        }

        var states: [String: FSRSStateRecord] = [:]
        for record in try context.fetch(FetchDescriptor<FSRSStateRecord>()) { states[record.stateKey] = record }
        for item in backup.fsrsStates ?? [] {
            let key = item.itemKind == "direct" ? keyMap[item.itemKey] ?? item.itemKey : item.itemKey
            let existing = states[item.itemKind + "|" + key]
            if let existing, existing.updatedAt >= item.updatedAt { continue }
            let record = existing ?? FSRSStateRecord(itemKind: item.itemKind, itemKey: key, dueAt: item.dueAt, at: item.updatedAt)
            record.state = item.state
            record.step = item.step
            record.stability = item.stability
            record.difficulty = item.difficulty
            record.dueAt = item.dueAt
            record.lastReviewAt = item.lastReviewAt
            record.reps = item.reps
            record.lapses = item.lapses
            record.migratedFromLegacy = item.migratedFromLegacy
            record.updatedAt = item.updatedAt
            if existing == nil {
                context.insert(record)
                states[record.stateKey] = record
                added += 1
            }
        }
        return added
    }
}
