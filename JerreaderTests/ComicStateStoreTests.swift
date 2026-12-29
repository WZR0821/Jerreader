import CoreGraphics
import Foundation
import ReadiumZIPFoundation
import SwiftData
import XCTest
@testable import Jerreader

/// 2.2.2: a comic's 原文修订 (改字 before 2.6.0), 这不是字 and direction count only once they are on
/// disk, survive failed saves and unreadable files, and travel in backups.
@MainActor
final class ComicStateStoreTests: XCTestCase {
    private let balloon = CGRect(x: 0.2, y: 0.3, width: 0.15, height: 0.2)
    private let caption = CGRect(x: 0.6, y: 0.1, width: 0.3, height: 0.08)

    // MARK: Saving before believing

    func testFailedTemporaryWriteLeavesDiskAndMemoryAsBeforeAndRetrySavesOnce() throws {
        let root = try makeRoot()
        defer { remove(root) }
        let files = FaultyComicStateFileSystem()
        let store = ComicBookStateStore(rootDirectoryURL: root, fileSystem: files)
        let bookID = UUID()
        let editor = ComicStateEditor(bookID: bookID, store: store)
        XCTAssertTrue(editor.markNotText(page: 1, bounds: caption).isSaved)
        let before = try Data(contentsOf: stateFile(root, bookID))

        files.failTemporaryWrites = 1
        let failed = editor.correct(page: 2, bounds: balloon, recognized: "こんにちわ", text: "こんにちは")
        XCTAssertEqual(failed.result, .retryableFailure(.temporaryFile))
        XCTAssertEqual(failed.notice, .correctionFailed)
        XCTAssertEqual(failed.notice?.action, .retry)
        XCTAssertTrue(failed.applied.isEmpty, "Nothing may act on the page before the save")
        XCTAssertNil(store.state(for: bookID).correction(page: 2, bounds: balloon))
        XCTAssertEqual(try Data(contentsOf: stateFile(root, bookID)), before)
        XCTAssertEqual(reopened(root, bookID), store.state(for: bookID))
        XCTAssertFalse(FileManager.default.fileExists(atPath: stateFile(root, bookID).path + ".part"))
        XCTAssertEqual(store.pendingEdits(for: bookID).count, 1)
        XCTAssertEqual(editor.pending.count, 1)

        let retried = editor.retry()
        XCTAssertTrue(retried.isSaved)
        XCTAssertEqual(retried.applied, [.correct(page: 2, bounds: ComicUnitRect(balloon), text: "こんにちは")])
        XCTAssertEqual(retried.notice, .correctionSaved(undoable: true))
        let again = editor.retry()
        XCTAssertTrue(again.isSaved)
        XCTAssertTrue(again.applied.isEmpty)
        XCTAssertNil(again.notice)

        let saved = store.state(for: bookID)
        XCTAssertEqual(saved.corrections["2"]?.count, 1)
        XCTAssertEqual(saved.correction(page: 2, bounds: balloon), "こんにちは")
        XCTAssertTrue(saved.isNotText(page: 1, bounds: caption))
        XCTAssertEqual(reopened(root, bookID), saved)
        XCTAssertTrue(store.pendingEdits(for: bookID).isEmpty)
    }

    func testFailedReplaceKeepsTheOriginalFileAndRetryIsIdempotent() throws {
        let root = try makeRoot()
        defer { remove(root) }
        let files = FaultyComicStateFileSystem()
        let store = ComicBookStateStore(rootDirectoryURL: root, fileSystem: files)
        let bookID = UUID()
        let editor = ComicStateEditor(bookID: bookID, store: store)
        XCTAssertTrue(editor.correct(page: 0, bounds: caption, recognized: "a", text: "b").isSaved)
        let before = try Data(contentsOf: stateFile(root, bookID))

        files.failReplacements = 1
        let failed = editor.markNotText(page: 3, bounds: balloon)
        XCTAssertEqual(failed.result, .retryableFailure(.replace))
        XCTAssertEqual(failed.notice, .notTextFailed)
        XCTAssertFalse(store.state(for: bookID).isNotText(page: 3, bounds: balloon))
        XCTAssertNil(editor.undoableMark, "A mark that is not saved cannot be taken back")
        XCTAssertEqual(try Data(contentsOf: stateFile(root, bookID)), before)
        XCTAssertFalse(FileManager.default.fileExists(atPath: stateFile(root, bookID).path + ".part"))
        XCTAssertEqual(reopened(root, bookID), store.state(for: bookID))

        let retried = editor.retry()
        XCTAssertEqual(retried.notice, .notTextSaved(undoable: true))
        XCTAssertEqual(retried.applied, [.markNotText(page: 3, bounds: ComicUnitRect(balloon))])
        XCTAssertTrue(editor.retry().applied.isEmpty)
        XCTAssertTrue(editor.retry().applied.isEmpty)
        XCTAssertEqual(store.state(for: bookID).notText["3"]?.count, 1)
        XCTAssertEqual(reopened(root, bookID), store.state(for: bookID))
    }

    func testCorrectingTheSameBlockTwiceKeepsOnlyTheLatestAfterReopening() throws {
        let root = try makeRoot()
        defer { remove(root) }
        let bookID = UUID()
        let editor = ComicStateEditor(bookID: bookID, store: ComicBookStateStore(rootDirectoryURL: root))
        XCTAssertEqual(editor.correct(page: 0, bounds: balloon, recognized: "ねこ", text: "猫").notice, .correctionSaved(undoable: true))
        let jittered = CGRect(x: 0.205, y: 0.305, width: 0.148, height: 0.198)
        XCTAssertTrue(editor.correct(page: 0, bounds: jittered, recognized: "猫", text: "ネコ").isSaved)

        // A fresh store reads only the disk: as if the app had just restarted.
        let state = reopened(root, bookID)
        XCTAssertEqual(state.corrections["0"]?.count, 1)
        XCTAssertEqual(state.correction(page: 0, bounds: balloon), "ネコ")
        XCTAssertEqual(state.corrections["0"]?.first?.recognized, "ねこ", "The first reading stays the fingerprint")
        XCTAssertNotNil(state.corrections["0"]?.first?.updatedAtMillis)
    }

    func testTwoEditsMadeWhileOneSaveFailsAreBothSavedInOrder() throws {
        let root = try makeRoot()
        defer { remove(root) }
        let files = FaultyComicStateFileSystem()
        let store = ComicBookStateStore(rootDirectoryURL: root, fileSystem: files)
        let bookID = UUID()
        let editor = ComicStateEditor(bookID: bookID, store: store)

        files.failTemporaryWrites = 1
        XCTAssertFalse(editor.correct(page: 0, bounds: balloon, recognized: "x", text: "甲").isSaved)
        let second = editor.markNotText(page: 0, bounds: caption)
        XCTAssertTrue(second.isSaved, "The next save carries the waiting edit with it")
        XCTAssertEqual(second.applied, [
            .correct(page: 0, bounds: ComicUnitRect(balloon), text: "甲"),
            .markNotText(page: 0, bounds: ComicUnitRect(caption)),
        ])
        XCTAssertTrue(editor.pending.isEmpty)
        let state = reopened(root, bookID)
        XCTAssertEqual(state.correction(page: 0, bounds: balloon), "甲")
        XCTAssertTrue(state.isNotText(page: 0, bounds: caption))
        XCTAssertEqual(state, store.state(for: bookID))
    }

    func testUndoTakesBackOnlyTheLastMarkOnce() throws {
        let root = try makeRoot()
        defer { remove(root) }
        let files = FaultyComicStateFileSystem()
        let store = ComicBookStateStore(rootDirectoryURL: root, fileSystem: files)
        let bookID = UUID()
        let editor = ComicStateEditor(bookID: bookID, store: store)
        XCTAssertTrue(editor.markNotText(page: 6, bounds: caption).isSaved)
        let marked = editor.markNotText(page: 4, bounds: balloon)
        XCTAssertEqual(marked.notice, .notTextSaved(undoable: true))
        XCTAssertEqual(marked.notice?.action?.title, "撤销")

        files.failReplacements = 1
        let failedUndo = try XCTUnwrap(editor.undoLastNotText())
        XCTAssertEqual(failedUndo.notice, .undoFailed)
        XCTAssertTrue(store.state(for: bookID).isNotText(page: 4, bounds: balloon))
        let undone = editor.retry()
        XCTAssertEqual(undone.notice, .undoSaved)
        XCTAssertNil(editor.undoLastNotText(), "Only one step back")

        let state = reopened(root, bookID)
        XCTAssertFalse(state.isNotText(page: 4, bounds: balloon))
        XCTAssertTrue(state.isNotText(page: 6, bounds: caption), "The earlier mark stays")

        // Marking a box already marked (found again a little off) offers nothing to undo.
        let jitteredCaption = CGRect(x: 0.602, y: 0.101, width: 0.298, height: 0.079)
        let repeated = editor.markNotText(page: 6, bounds: jitteredCaption)
        XCTAssertTrue(repeated.isSaved)
        XCTAssertNil(repeated.notice?.action)
        XCTAssertEqual(store.state(for: bookID).notText["6"]?.count, 1)
    }

    // MARK: 撤销 of a 原文修订 (2.6.0)

    func testUndoTakesAFirstRevisionBackToTheReadingOffThePage() throws {
        let root = try makeRoot()
        defer { remove(root) }
        let bookID = UUID()
        let store = ComicBookStateStore(rootDirectoryURL: root)
        let editor = ComicStateEditor(bookID: bookID, store: store)
        let made = editor.correct(page: 2, bounds: balloon, recognized: "こんにちわ", text: "こんにちは")
        XCTAssertEqual(made.notice, .correctionSaved(undoable: true))
        XCTAssertEqual(made.notice?.message, "已记住原文修订")
        XCTAssertEqual(made.notice?.action?.title, "撤销")
        XCTAssertEqual(editor.undoableCorrection?.restoredText, "こんにちわ")

        let undone = try XCTUnwrap(editor.undoLastEdit())
        XCTAssertTrue(undone.isSaved)
        XCTAssertEqual(undone.notice, .correctionUndone)
        // The page reads and translates what was read off it again.
        XCTAssertEqual(undone.applied, [.correct(page: 2, bounds: ComicUnitRect(balloon), text: "こんにちわ")])
        XCTAssertNil(editor.undoableCorrection)
        XCTAssertNil(editor.undoLastEdit(), "Only one step back")

        let state = reopened(root, bookID)
        XCTAssertNil(state.correction(page: 2, bounds: balloon))
        XCTAssertNil(state.corrections["2"], "Nothing of the revision is left")
        XCTAssertFalse(state.hasLearnedChanges)
    }

    func testUndoOfARevisionOfARevisedBlockPutsTheEarlierRevisionBack() throws {
        let root = try makeRoot()
        defer { remove(root) }
        let bookID = UUID()
        let store = ComicBookStateStore(rootDirectoryURL: root)
        let editor = ComicStateEditor(bookID: bookID, store: store)
        XCTAssertTrue(editor.correct(page: 0, bounds: balloon, recognized: "ねこ", text: "猫").isSaved)
        let earlier = try XCTUnwrap(store.state(for: bookID).corrections["0"]?.first)
        let jittered = CGRect(x: 0.205, y: 0.305, width: 0.148, height: 0.198)
        XCTAssertTrue(editor.correct(page: 0, bounds: jittered, recognized: "猫", text: "ネコ").isSaved)
        XCTAssertEqual(editor.undoableCorrection?.restoredText, "猫")

        let undone = try XCTUnwrap(editor.undoLastNotText(), "撤销 on the notice goes through the 2.2.2 name too")
        XCTAssertEqual(undone.notice, .correctionUndone)
        XCTAssertEqual(undone.applied, [.correct(page: 0, bounds: ComicUnitRect(jittered), text: "猫")])
        let state = reopened(root, bookID)
        XCTAssertEqual(state.corrections["0"], [earlier], "The earlier revision is back as it was kept")
        XCTAssertEqual(state.correction(page: 0, bounds: balloon), "猫")
    }

    func testOnlyTheLastEditIsUndoableAndAFailedUndoWaitsForRetry() throws {
        let root = try makeRoot()
        defer { remove(root) }
        let files = FaultyComicStateFileSystem()
        let store = ComicBookStateStore(rootDirectoryURL: root, fileSystem: files)
        let bookID = UUID()
        let editor = ComicStateEditor(bookID: bookID, store: store)

        XCTAssertTrue(editor.correct(page: 1, bounds: balloon, recognized: "a", text: "甲").isSaved)
        let marked = editor.markNotText(page: 1, bounds: caption)
        XCTAssertEqual(marked.notice, .notTextSaved(undoable: true))
        XCTAssertNil(editor.undoableCorrection, "A later mark is what 撤销 takes back")
        XCTAssertTrue(editor.correct(page: 3, bounds: balloon, recognized: "b", text: "乙").isSaved)
        XCTAssertNil(editor.undoableMark, "A later revision is what 撤销 takes back")

        files.failReplacements = 1
        let failedUndo = try XCTUnwrap(editor.undoLastEdit())
        XCTAssertEqual(failedUndo.notice, .undoFailed)
        XCTAssertTrue(failedUndo.applied.isEmpty)
        XCTAssertEqual(store.state(for: bookID).correction(page: 3, bounds: balloon), "乙")

        let retried = editor.retry()
        XCTAssertEqual(retried.notice, .correctionUndone)
        XCTAssertEqual(retried.applied, [.correct(page: 3, bounds: ComicUnitRect(balloon), text: "b")])
        XCTAssertTrue(editor.retry().applied.isEmpty, "Retrying again changes nothing more")

        let state = reopened(root, bookID)
        XCTAssertNil(state.correction(page: 3, bounds: balloon))
        XCTAssertEqual(state.correction(page: 1, bounds: balloon), "甲", "Earlier revisions stay")
        XCTAssertTrue(state.isNotText(page: 1, bounds: caption))
    }

    func testRevertingTwiceIsTheSameAsOnce() {
        let made = ComicBookState.Correction(
            bounds: ComicUnitRect(balloon), text: "猫", recognized: "ねこ", updatedAtMillis: 2
        )
        let earlier = ComicBookState.Correction(
            bounds: ComicUnitRect(balloon), text: "ネコ", recognized: "ねこ", updatedAtMillis: 1
        )
        let state = ComicBookState(corrections: ["0": [made]])
        let edit = ComicStateEdit.revertCorrection(page: 0, made: made, restoring: [earlier])
        let once = state.applying(edit)
        XCTAssertEqual(once.corrections["0"], [earlier])
        XCTAssertEqual(once.applying(edit), once)
        XCTAssertFalse(once.keeps(made, page: 0))
        XCTAssertTrue(once.keeps(earlier, page: 0))
    }

    // MARK: Unreadable files

    func testCorruptFileIsKeptAsideAndOnlyTheReadersOwnChangeReplacesIt() throws {
        let root = try makeRoot()
        defer { remove(root) }
        let bookID = UUID()
        let url = stateFile(root, bookID)
        try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        let corrupt = Data("{\"notText\": {\"0\": [{\"x\": ".utf8)
        try corrupt.write(to: url)

        let store = ComicBookStateStore(rootDirectoryURL: root)
        XCTAssertFalse(store.state(for: bookID).hasLearnedChanges)
        guard case let .degraded(copy?) = store.health(for: bookID) else {
            return XCTFail("An unreadable file must leave the book degraded with a copy")
        }
        XCTAssertEqual(copy.lastPathComponent, url.lastPathComponent + ".corrupt")
        XCTAssertEqual(try Data(contentsOf: copy), corrupt)
        XCTAssertEqual(try Data(contentsOf: url), corrupt, "The file itself is left in place")
        XCTAssertNil(store.backupState(for: bookID))

        // What the app records by itself never replaces it.
        XCTAssertEqual(store.commit(.setDirectionOverride(.leftToRight), for: bookID, userInitiated: false), .corrupt)
        XCTAssertEqual(store.update(bookID) { $0.directionOverride = .leftToRight }, .corrupt)
        XCTAssertEqual(try Data(contentsOf: url), corrupt)

        let editor = ComicStateEditor(bookID: bookID, store: store)
        XCTAssertEqual(editor.openingNotice, .degradedOnOpen)
        XCTAssertTrue(editor.markNotText(page: 0, bounds: balloon).isSaved)
        XCTAssertEqual(store.health(for: bookID), .healthy)
        XCTAssertNil(editor.openingNotice)
        XCTAssertTrue(reopened(root, bookID).isNotText(page: 0, bounds: balloon))
        XCTAssertEqual(try Data(contentsOf: copy), corrupt, "The copy outlives the new save")
        XCTAssertEqual(store.recoveryCopies(for: bookID).map(\.lastPathComponent), [copy.lastPathComponent])
    }

    func testUnreadableFileThatCannotBeCopiedIsNeverOverwritten() throws {
        let root = try makeRoot()
        defer { remove(root) }
        let bookID = UUID()
        let url = stateFile(root, bookID)
        try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        let corrupt = Data("not json".utf8)
        try corrupt.write(to: url)
        let files = FaultyComicStateFileSystem()
        files.failRecoveryCopies = 2
        let store = ComicBookStateStore(rootDirectoryURL: root, fileSystem: files)
        let editor = ComicStateEditor(bookID: bookID, store: store)

        let refused = editor.markNotText(page: 0, bounds: balloon)
        XCTAssertEqual(refused.result, .corrupt)
        XCTAssertEqual(refused.notice, .unreadable)
        XCTAssertEqual(try Data(contentsOf: url), corrupt)
        XCTAssertEqual(store.pendingEdits(for: bookID).count, 1, "The edit waits instead of vanishing")

        let saved = editor.retry()
        XCTAssertTrue(saved.isSaved)
        XCTAssertEqual(saved.applied, [.markNotText(page: 0, bounds: ComicUnitRect(balloon))])
        XCTAssertEqual(try Data(contentsOf: url.appendingPathExtension("corrupt")), corrupt)
        XCTAssertTrue(reopened(root, bookID).isNotText(page: 0, bounds: balloon))
    }

    func testOlderAndAndroidStateFilesStillOpen() throws {
        let json = """
        {"detectedDirection":"comic-rtl","directionOverride":"comic-ttb",
         "notText":{"0":[{"x":0.1,"y":0.1,"width":0.2,"height":0.2}]},
         "corrections":{"1":[{"bounds":{"x":0.2,"y":0.3,"width":0.15,"height":0.2},"text":"猫"}]}}
        """
        let state = try JSONDecoder().decode(ComicBookState.self, from: Data(json.utf8))
        XCTAssertNil(state.directionOverride, "A direction this build does not know reads as none")
        XCTAssertTrue(state.isNotText(page: 0, bounds: CGRect(x: 0.1, y: 0.1, width: 0.2, height: 0.2)))
        XCTAssertEqual(state.correction(page: 1, bounds: balloon), "猫")
        XCTAssertNil(state.corrections["1"]?.first?.recognized)
        XCTAssertNil(state.updatedAtMillis)
        let bare = try JSONDecoder().decode(ComicBookState.self, from: Data("{}".utf8))
        XCTAssertTrue(bare.isEmpty)
    }

    // MARK: Clearing

    func testRemovingABookDeletesItsStateCopiesAndHalfWrittenFile() throws {
        let root = try makeRoot()
        defer { remove(root) }
        let bookID = UUID()
        let other = UUID()
        let store = ComicBookStateStore(rootDirectoryURL: root)
        XCTAssertTrue(ComicStateEditor(bookID: bookID, store: store).markNotText(page: 0, bounds: balloon).isSaved)
        XCTAssertTrue(ComicStateEditor(bookID: other, store: store).markNotText(page: 0, bounds: balloon).isSaved)
        let url = stateFile(root, bookID)
        try Data("old".utf8).write(to: url.appendingPathExtension("corrupt"))
        try Data("half".utf8).write(to: url.appendingPathExtension("part"))

        store.remove(bookID)

        let left = try FileManager.default.contentsOfDirectory(atPath: url.deletingLastPathComponent().path)
        XCTAssertEqual(left, [stateFile(root, other).lastPathComponent])
        XCTAssertFalse(store.state(for: bookID).hasLearnedChanges)
        XCTAssertTrue(store.state(for: other).hasLearnedChanges)
    }

    func testResetClearsTheRecordsAndTheCopiesOfUnreadableFiles() throws {
        let root = try makeRoot()
        defer { remove(root) }
        let bookID = UUID()
        let url = stateFile(root, bookID)
        try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        try Data("garbage".utf8).write(to: url)
        let store = ComicBookStateStore(rootDirectoryURL: root)
        let editor = ComicStateEditor(bookID: bookID, store: store)
        XCTAssertTrue(editor.correct(page: 1, bounds: balloon, recognized: "a", text: "b").isSaved)
        XCTAssertTrue(editor.setDirectionOverride(.leftToRight).isSaved)
        XCTAssertEqual(store.recoveryCopies(for: bookID).count, 1)

        let reset = editor.resetLearned()
        XCTAssertEqual(reset.notice, .resetSaved)
        XCTAssertTrue(store.recoveryCopies(for: bookID).isEmpty)
        let state = reopened(root, bookID)
        XCTAssertFalse(state.hasLearnedChanges)
        XCTAssertEqual(state.directionOverride, .leftToRight, "Reset clears 原文修订 and 误标, not the direction")
    }

    // MARK: Geometry that moved

    func testCorrectionFollowsTheSameReadingOnARedrawnBoxAndAmbiguityKeepsAll() {
        let kept = ComicBookState.Correction(bounds: ComicUnitRect(balloon), text: "猫", recognized: "ねこ")
        let state = ComicBookState(corrections: ["0": [kept]])
        // A newer block finder draws a tighter box: IoU 0.2, not the same box.
        let tighter = CGRect(x: 0.28, y: 0.37, width: 0.06, height: 0.1)
        XCTAssertNil(state.correction(page: 0, bounds: tighter))
        XCTAssertEqual(state.correction(page: 0, bounds: tighter, recognized: "ね こ"), "猫")
        XCTAssertNil(state.correction(page: 0, bounds: tighter, recognized: "いぬ"))
        XCTAssertNil(state.correction(page: 1, bounds: tighter, recognized: "ねこ"))

        let neighbour = ComicBookState.Correction(
            bounds: ComicUnitRect(x: 0.27, y: 0.36, width: 0.15, height: 0.2),
            text: "ネコ",
            recognized: "ねこ"
        )
        let ambiguous = ComicBookState(corrections: ["0": [kept, neighbour]])
        XCTAssertEqual(
            ambiguous.correctionMatch(page: 0, bounds: ComicUnitRect(tighter), recognized: "ねこ"),
            .ambiguous
        )
        XCTAssertNil(ambiguous.correction(page: 0, bounds: tighter, recognized: "ねこ"))
        let merged = ambiguous.mergingBackup(
            ComicBookState(corrections: ["0": [
                ComicBookState.Correction(bounds: ComicUnitRect(tighter), text: "ねこ!", recognized: "ねこ"),
            ]])
        )
        XCTAssertEqual(merged.report.keptBoth, 1)
        XCTAssertEqual(merged.state.corrections["0"]?.count, 3, "Nothing ambiguous is dropped")
    }

    func testRemappingPagesKeepsPagesTheMapCannotPlace() throws {
        let root = try makeRoot()
        defer { remove(root) }
        let bookID = UUID()
        let store = ComicBookStateStore(rootDirectoryURL: root)
        let editor = ComicStateEditor(bookID: bookID, store: store)
        XCTAssertTrue(editor.markNotText(page: 1, bounds: caption).isSaved)
        XCTAssertTrue(editor.correct(page: 2, bounds: balloon, recognized: "a", text: "甲").isSaved)
        XCTAssertTrue(editor.correct(page: 9, bounds: balloon, recognized: "b", text: "乙").isSaved)

        let result = store.remapPages(for: bookID) { page in page == 9 ? nil : page + 2 }
        XCTAssertTrue(result.isSaved)
        let state = reopened(root, bookID)
        XCTAssertTrue(state.isNotText(page: 3, bounds: caption))
        XCTAssertFalse(state.isNotText(page: 1, bounds: caption))
        XCTAssertEqual(state.correction(page: 4, bounds: balloon), "甲")
        XCTAssertEqual(state.correction(page: 9, bounds: balloon), "乙")
    }

    // MARK: Backup records

    func testBackupRecordsDecodeLeavesOutWhatCannotBeUsed() throws {
        let good = try JSONSerialization.jsonObject(with: JSONEncoder().encode(
            ComicBookState(notText: ["0": [ComicUnitRect(balloon)]])
        ))
        let badRect: [String: Any] = [
            "notText": ["0": [["x": 0.1, "y": 0.1, "width": -1.0, "height": 0.2]]],
        ]
        let badPage: [String: Any] = [
            "corrections": ["第一页": [[
                "bounds": ["x": 0.1, "y": 0.1, "width": 0.1, "height": 0.1],
                "text": "字",
            ] as [String: Any]]],
        ]
        let books: [Any] = [
            ["bookId": "A-B", "fingerprint": "fp", "title": "好", "state": good] as [String: Any],
            ["bookId": "c", "fingerprint": "fp2", "title": "坏位置", "state": badRect] as [String: Any],
            ["bookId": "d", "title": "缺指纹", "state": good] as [String: Any],
            ["bookId": "e", "fingerprint": "fp3", "title": "坏页码", "state": badPage] as [String: Any],
            "not an object",
        ]
        let payload: [String: Any] = ["formatVersion": 1, "books": books]
        let decoded = ComicStateBackup.decode(try JSONSerialization.data(withJSONObject: payload))
        XCTAssertEqual(decoded.records.map(\.bookID), ["a-b"])
        XCTAssertEqual(decoded.skipped.count, 4)

        let newer = ComicStateBackup.decode(Data("{\"formatVersion\":2,\"books\":[]}".utf8))
        XCTAssertTrue(newer.records.isEmpty)
        XCTAssertEqual(newer.skipped, ["漫画记录来自更新版本的 Jerreader"])
        XCTAssertEqual(ComicStateBackup.decode(Data("[".utf8)).skipped, ["漫画记录无法读取"])
    }

    func testMergeKeepsThisDevicesCorrectionUnlessTheBackupsIsProvablyNewer() {
        let local = ComicBookState(corrections: ["0": [
            ComicBookState.Correction(bounds: ComicUnitRect(balloon), text: "猫", recognized: "ねこ", updatedAtMillis: 200),
        ]])
        func backup(_ text: String, at time: Int64?) -> ComicBookState {
            ComicBookState(corrections: ["0": [
                ComicBookState.Correction(bounds: ComicUnitRect(balloon), text: text, recognized: "ねこ", updatedAtMillis: time),
            ]])
        }
        let older = local.mergingBackup(backup("ネコ", at: 100))
        XCTAssertEqual(older.report.keptLocal, 1)
        XCTAssertEqual(older.state.correction(page: 0, bounds: balloon), "猫")
        XCTAssertFalse(older.report.changed)

        let newer = local.mergingBackup(backup("ネコ", at: 300))
        XCTAssertEqual(newer.report.tookBackup, 1)
        XCTAssertEqual(newer.state.correction(page: 0, bounds: balloon), "ネコ")

        let undated = local.mergingBackup(backup("ネコ", at: nil))
        XCTAssertEqual(undated.report.keptLocal, 1)
        XCTAssertEqual(undated.state.correction(page: 0, bounds: balloon), "猫")

        var extra = backup("猫", at: 100)
        extra.notText = ["2": [ComicUnitRect(caption)]]
        extra.directionOverride = .leftToRight
        let added = local.mergingBackup(extra)
        XCTAssertEqual(added.report.added, 2)
        XCTAssertTrue(added.state.isNotText(page: 2, bounds: caption))
        XCTAssertEqual(added.state.directionOverride, .leftToRight)
        XCTAssertEqual(added.state.mergingBackup(extra).report.changed, false, "Merging twice adds nothing")
    }

    func testBackupRestoresComicStatesOntoTheSameBookUnderAnotherIDAndRepeatsWithoutDuplicates() async throws {
        let workspace = try makeRoot()
        defer { remove(workspace) }
        let sourceRoot = workspace.appendingPathComponent("source", isDirectory: true)
        let targetRoot = workspace.appendingPathComponent("target", isDirectory: true)
        let archiveURL = workspace.appendingPathComponent("comic.\(LibraryBackupService.fileExtension)")
        let sourceDefaults = isolatedDefaults()
        let targetDefaults = isolatedDefaults()

        let source = try makeContainer()
        let book = try await addBook(title: "漫画", fingerprint: "comic-fp", fileName: "comic.cbz", to: source, root: sourceRoot)
        let sourceStates = ComicBookStateStore(rootDirectoryURL: sourceRoot)
        let editor = ComicStateEditor(bookID: book.id, store: sourceStates)
        XCTAssertTrue(editor.correct(page: 2, bounds: balloon, recognized: "ねこ", text: "猫").isSaved)
        XCTAssertTrue(editor.markNotText(page: 3, bounds: caption).isSaved)
        XCTAssertTrue(editor.setDirectionOverride(.leftToRight).isSaved)
        _ = try await LibraryBackupService(
            rootDirectoryURL: sourceRoot,
            defaults: sourceDefaults,
            comicStates: sourceStates
        ).exportArchive(
            context: source.mainContext,
            to: archiveURL,
            options: LibraryBackupOptions(scopes: [.library, .reading])
        )

        // The clean library already holds the same book under another ID.
        let target = try makeContainer()
        let localID = UUID()
        target.mainContext.insert(
            BookRecord(id: localID, title: "漫画", author: "作者", sourceFormat: "comic", localFileName: "local.cbz", fileFingerprint: "comic-fp")
        )
        try target.mainContext.save()
        let targetStates = ComicBookStateStore(rootDirectoryURL: targetRoot)
        let service = LibraryBackupService(rootDirectoryURL: targetRoot, defaults: targetDefaults, comicStates: targetStates)

        let first = try await service.importArchive(from: archiveURL, context: target.mainContext)
        XCTAssertTrue(first.comicStates.present)
        XCTAssertEqual(first.comicStates.restoredBooks, 1)
        XCTAssertTrue(first.comicStates.skipped.isEmpty)
        XCTAssertNotNil(first.comicStates.summary)
        let restored = reopened(targetRoot, localID)
        XCTAssertEqual(restored.correction(page: 2, bounds: balloon), "猫")
        XCTAssertTrue(restored.isNotText(page: 3, bounds: caption))
        XCTAssertEqual(restored.directionOverride, .leftToRight)
        XCTAssertFalse(reopened(targetRoot, book.id).hasLearnedChanges, "Nothing lands under the old ID")

        // The reader corrects the block again here, later than the backup.
        let later = ComicStateEditor(bookID: localID, store: targetStates, now: { Date().addingTimeInterval(3_600) })
        XCTAssertTrue(later.correct(page: 2, bounds: balloon, recognized: "猫", text: "ねこ").isSaved)

        let second = try await service.importArchive(from: archiveURL, context: target.mainContext)
        XCTAssertEqual(second.comicStates.restoredBooks, 0)
        XCTAssertEqual(second.comicStates.unchangedBooks, 1)
        XCTAssertEqual(second.comicStates.keptLocal, 1)
        XCTAssertTrue(second.comicStates.summary?.contains("保留了本机的") == true)
        let again = reopened(targetRoot, localID)
        XCTAssertEqual(again.corrections["2"]?.count, 1)
        XCTAssertEqual(again.correction(page: 2, bounds: balloon), "ねこ")
        XCTAssertEqual(again.notText["3"]?.count, 1)
    }

    func testArchiveWithoutComicRecordsRestoresAsBefore() async throws {
        let workspace = try makeRoot()
        defer { remove(workspace) }
        let sourceRoot = workspace.appendingPathComponent("source", isDirectory: true)
        let targetRoot = workspace.appendingPathComponent("target", isDirectory: true)
        let archiveURL = workspace.appendingPathComponent("old.\(LibraryBackupService.fileExtension)")
        let source = try makeContainer()
        _ = try await addBook(title: "旧书", fingerprint: "old-fp", fileName: "old.epub", to: source, root: sourceRoot)
        _ = try await LibraryBackupService(rootDirectoryURL: sourceRoot, defaults: isolatedDefaults())
            .exportArchive(context: source.mainContext, to: archiveURL, options: LibraryBackupOptions(scopes: [.library]))
        let archive = try await Archive(url: archiveURL, accessMode: .read)
        let entry = try await archive.get(ComicStateBackup.entryPath)
        XCTAssertNil(entry, "A library with no comic records writes no entry, as older builds did")

        let target = try makeContainer()
        let result = try await LibraryBackupService(rootDirectoryURL: targetRoot, defaults: isolatedDefaults())
            .importArchive(from: archiveURL, context: target.mainContext)
        XCTAssertEqual(result.restored.books, 1)
        XCTAssertFalse(result.comicStates.present)
        XCTAssertNil(result.comicStates.summary)
    }

    func testBadComicRecordsAreSkippedWithoutFailingTheRestore() async throws {
        let workspace = try makeRoot()
        defer { remove(workspace) }
        let sourceRoot = workspace.appendingPathComponent("source", isDirectory: true)
        let archiveURL = workspace.appendingPathComponent("bad.\(LibraryBackupService.fileExtension)")
        let garbageURL = workspace.appendingPathComponent("garbage.\(LibraryBackupService.fileExtension)")
        let source = try makeContainer()
        let book = try await addBook(title: "漫画", fingerprint: "comic-fp", fileName: "comic.cbz", to: source, root: sourceRoot)
        for url in [archiveURL, garbageURL] {
            _ = try await LibraryBackupService(rootDirectoryURL: sourceRoot, defaults: isolatedDefaults())
                .exportArchive(context: source.mainContext, to: url, options: LibraryBackupOptions(scopes: [.library]))
        }
        let goodState = try JSONSerialization.jsonObject(with: JSONEncoder().encode(
            ComicBookState(notText: ["1": [ComicUnitRect(caption)]])
        ))
        let bookID = book.id.uuidString.lowercased()
        let entries: [Any] = [
            ["bookId": bookID, "fingerprint": "comic-fp", "title": "漫画", "state": goodState] as [String: Any],
            ["bookId": bookID, "fingerprint": "another-fp", "title": "身份不符", "state": goodState] as [String: Any],
            ["bookId": UUID().uuidString, "fingerprint": "missing-fp", "title": "不在书架", "state": goodState] as [String: Any],
            ["bookId": "x", "fingerprint": "comic-fp", "title": "坏记录", "state": "{"] as [String: Any],
        ]
        let records: [String: Any] = ["formatVersion": 1, "books": entries]
        try await addEntry(try JSONSerialization.data(withJSONObject: records), to: archiveURL)
        try await addEntry(Data("not json at all".utf8), to: garbageURL)

        let targetRoot = workspace.appendingPathComponent("target", isDirectory: true)
        let target = try makeContainer()
        let result = try await LibraryBackupService(rootDirectoryURL: targetRoot, defaults: isolatedDefaults())
            .importArchive(from: archiveURL, context: target.mainContext)
        XCTAssertEqual(result.restored.books, 1)
        XCTAssertEqual(result.comicStates.restoredBooks, 1)
        XCTAssertEqual(result.comicStates.skipped.count, 3)
        let restoredID = try XCTUnwrap(try target.mainContext.fetch(FetchDescriptor<BookRecord>()).first?.id)
        XCTAssertTrue(reopened(targetRoot, restoredID).isNotText(page: 1, bounds: caption))

        let otherTarget = try makeContainer()
        let garbage = try await LibraryBackupService(
            rootDirectoryURL: workspace.appendingPathComponent("target2", isDirectory: true),
            defaults: isolatedDefaults()
        ).importArchive(from: garbageURL, context: otherTarget.mainContext)
        XCTAssertEqual(garbage.restored.books, 1)
        XCTAssertEqual(garbage.comicStates.skipped, ["漫画记录无法读取"])
    }

    func testNamesakeBooksEachGetTheirOwnRecords() async throws {
        let workspace = try makeRoot()
        defer { remove(workspace) }
        let sourceRoot = workspace.appendingPathComponent("source", isDirectory: true)
        let targetRoot = workspace.appendingPathComponent("target", isDirectory: true)
        let archiveURL = workspace.appendingPathComponent("namesakes.\(LibraryBackupService.fileExtension)")
        let source = try makeContainer()
        let first = try await addBook(title: "同名", fingerprint: "fp-a", fileName: "a.cbz", to: source, root: sourceRoot)
        let second = try await addBook(title: "同名", fingerprint: "fp-b", fileName: "b.cbz", to: source, root: sourceRoot)
        let sourceStates = ComicBookStateStore(rootDirectoryURL: sourceRoot)
        XCTAssertTrue(ComicStateEditor(bookID: first.id, store: sourceStates)
            .correct(page: 0, bounds: balloon, recognized: "x", text: "甲").isSaved)
        XCTAssertTrue(ComicStateEditor(bookID: second.id, store: sourceStates)
            .correct(page: 0, bounds: balloon, recognized: "x", text: "乙").isSaved)
        _ = try await LibraryBackupService(rootDirectoryURL: sourceRoot, defaults: isolatedDefaults(), comicStates: sourceStates)
            .exportArchive(context: source.mainContext, to: archiveURL, options: LibraryBackupOptions(scopes: [.library]))

        let target = try makeContainer()
        let localB = UUID()
        let localA = UUID()
        target.mainContext.insert(BookRecord(id: localB, title: "同名", author: "作者", sourceFormat: "comic", localFileName: "b-local.cbz", fileFingerprint: "fp-b"))
        target.mainContext.insert(BookRecord(id: localA, title: "同名", author: "作者", sourceFormat: "comic", localFileName: "a-local.cbz", fileFingerprint: "fp-a"))
        try target.mainContext.save()
        let result = try await LibraryBackupService(rootDirectoryURL: targetRoot, defaults: isolatedDefaults())
            .importArchive(from: archiveURL, context: target.mainContext)
        XCTAssertEqual(result.comicStates.restoredBooks, 2)
        XCTAssertEqual(reopened(targetRoot, localA).correction(page: 0, bounds: balloon), "甲")
        XCTAssertEqual(reopened(targetRoot, localB).correction(page: 0, bounds: balloon), "乙")
    }

    // MARK: Helpers

    private func makeRoot() throws -> URL {
        let root = FileManager.default.temporaryDirectory
            .appendingPathComponent("ComicStateStoreTests-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        return root
    }

    private func remove(_ root: URL) {
        try? FileManager.default.removeItem(at: root)
    }

    private func stateFile(_ root: URL, _ bookID: UUID) -> URL {
        root.appendingPathComponent("ComicState", isDirectory: true)
            .appendingPathComponent("\(bookID.uuidString.lowercased()).json", isDirectory: false)
    }

    /// The state as a newly opened app would read it from disk.
    private func reopened(_ root: URL, _ bookID: UUID) -> ComicBookState {
        ComicBookStateStore(rootDirectoryURL: root).state(for: bookID)
    }

    private func makeContainer() throws -> ModelContainer {
        try ModelContainer(
            for: BookRecord.self,
            ReadingBookmarkRecord.self,
            ReadingAnnotationRecord.self,
            TranslationFavoriteRecord.self,
            WordLookupRecord.self,
            WordEncounterRecord.self,
            GrammarNoteRecord.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true)
        )
    }

    private func isolatedDefaults() -> UserDefaults {
        UserDefaults(suiteName: "ComicStateStoreTests.\(UUID().uuidString)")!
    }

    private func addBook(
        title: String,
        fingerprint: String,
        fileName: String,
        to container: ModelContainer,
        root: URL
    ) async throws -> BookRecord {
        // These tests need real publications now that even an empty shelf
        // validates the book bytes before merging the separate comic state.
        let comic = fileName.hasSuffix(".cbz")
        let source = root.appendingPathComponent(fileName + ".epub")
        _ = try LibraryPaths.prepareDirectories(rootDirectoryURL: root)
        if comic { try await writeBackupComicEPUB(to: source, pages: 4) }
        else { _ = try await writeVerticalJapaneseEPUB(to: source) }
        let imported = try await EPUBImportService(rootDirectoryURL: root)
            .importBook(from: source, existingFingerprints: [], asComic: comic)
        let book = BookRecord(title: title, author: "作者", language: "ja", sourceFormat: imported.sourceFormat.rawValue,
                              localFileName: imported.localFileName, fileFingerprint: comic ? fingerprint : imported.fileFingerprint)
        container.mainContext.insert(book)
        try container.mainContext.save()
        return book
    }

    private func addEntry(_ data: Data, to archiveURL: URL) async throws {
        let archive = try await Archive(url: archiveURL, accessMode: .update)
        try await archive.addEntry(
            with: ComicStateBackup.entryPath,
            type: .file,
            uncompressedSize: Int64(data.count),
            compressionMethod: .deflate
        ) { position, size in
            let start = min(max(Int(position), 0), data.count)
            let end = min(start + size, data.count)
            return data.subdata(in: start ..< end)
        }
    }
}

/// The disk, with each step of a save able to fail on demand.
private final class FaultyComicStateFileSystem: ComicStateFileSystem {
    private let disk = ComicStateDiskFileSystem()
    var failTemporaryWrites = 0
    var failReplacements = 0
    var failRecoveryCopies = 0

    struct InjectedFailure: Error {}

    func fileExists(at url: URL) -> Bool { disk.fileExists(at: url) }
    func contents(of url: URL) throws -> Data { try disk.contents(of: url) }
    func createDirectory(at url: URL) throws { try disk.createDirectory(at: url) }

    func writeTemporaryFile(_ data: Data, to url: URL) throws {
        if failTemporaryWrites > 0 {
            failTemporaryWrites -= 1
            // A write that dies halfway leaves a partial file behind.
            try? Data(data.prefix(3)).write(to: url)
            throw InjectedFailure()
        }
        try disk.writeTemporaryFile(data, to: url)
    }

    func replaceItem(at target: URL, withTemporaryItemAt temporary: URL) throws {
        if failReplacements > 0 {
            failReplacements -= 1
            throw InjectedFailure()
        }
        try disk.replaceItem(at: target, withTemporaryItemAt: temporary)
    }

    func writeRecoveryCopy(_ data: Data, to url: URL) throws {
        if failRecoveryCopies > 0 {
            failRecoveryCopies -= 1
            throw InjectedFailure()
        }
        try disk.writeRecoveryCopy(data, to: url)
    }

    func removeItem(at url: URL) throws { try disk.removeItem(at: url) }
    func contentsOfDirectory(at url: URL) -> [URL] { disk.contentsOfDirectory(at: url) }
}
