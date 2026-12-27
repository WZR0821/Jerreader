import PhotosUI
import SwiftData
import SwiftUI
import UIKit
import UniformTypeIdentifiers

// 截图成册（2.6.0）的界面：书架“漫画”→“＋”→“截图／图片”，从相册（不申请相册
// 权限）或“文件”里选图片或整个文件夹；问新建一本还是加到已有的截图漫画；
// 确认页上排好顺序（可拖动、可删、可决定收不收）、选阅读方式、书名和语言；
// 生成在后台进行，有进度、可取消，失败不留半成品。

// MARK: - Where the pictures come from

enum ScreenshotImportSource {
    /// Picked in the photo picker, in the order picked.
    case photos([PhotosPickerItem])
    /// Copies the document picker made of the pictures picked.
    case files([URL])
    /// A folder picked in “文件”: its pictures, by name.
    case folder(URL)
    /// 拍照扫描 (2.10.0): the pages the scanner made (PNG), in reading order
    /// (`PhotoScanSession.orderedOutputFiles()`). They are read where they
    /// are, not copied, and not sorted again. `onWritten` runs once the comic
    /// is on the shelf (the caller then deletes the batch's files); if the
    /// flow is closed without writing it is not called, the pages stay for
    /// the review page.
    case photoPages([URL], onWritten: @MainActor () -> Void)
}

struct ScreenshotImportRequest: Identifiable {
    let id = UUID()
    let source: ScreenshotImportSource

    /// What the comic will be made from.
    var comicSource: ScreenshotComicSource {
        if case .photoPages = source { return .photo }
        return .screenshot
    }
}

/// What 截图成册 did, for the shelf.
enum ScreenshotImportOutcome {
    case created(BookRecord)
    case appended(BookRecord, addedPages: Int, totalPages: Int, stateSaved: Bool)
}

/// A picture from the photo picker, received as a file so its own name
/// (IMG_1234.PNG …) comes along and its bytes stay as they were.
struct ScreenshotPickedFile: Transferable, Sendable {
    let url: URL
    let fileName: String

    static var transferRepresentation: some TransferRepresentation {
        FileRepresentation(importedContentType: .image) { received in
            let name = received.file.lastPathComponent
            let folder = try ScreenshotImportFiles.makeFolder()
            let target = folder.appendingPathComponent(name.isEmpty ? "picture" : name, isDirectory: false)
            try FileManager.default.copyItem(at: received.file, to: target)
            return ScreenshotPickedFile(url: target, fileName: name)
        }
    }
}

/// The pictures' copies while 截图成册 works on them, under
/// `tmp/ScreenshotImport/`, one folder a picture; all removed when it ends.
enum ScreenshotImportFiles {
    static func root() -> URL {
        FileManager.default.temporaryDirectory.appendingPathComponent("ScreenshotImport", isDirectory: true)
    }

    static func makeFolder() throws -> URL {
        let folder = root().appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        return folder
    }

    static func removeAll() {
        try? FileManager.default.removeItem(at: root())
    }

    /// Moves a copy the document picker made into a folder of its own.
    static func adopt(_ url: URL) throws -> URL {
        let target = try makeFolder().appendingPathComponent(url.lastPathComponent, isDirectory: false)
        do {
            try FileManager.default.moveItem(at: url, to: target)
        } catch {
            try FileManager.default.copyItem(at: url, to: target)
        }
        return target
    }

    /// The pictures directly in a picked folder, copied (the folder is only
    /// read), sorted by name as the Files app sorts them.
    static func copyPictures(inFolder folder: URL, limit: Int) throws -> (copies: [(url: URL, name: String)], more: Int) {
        let scoped = folder.startAccessingSecurityScopedResource()
        defer {
            if scoped { folder.stopAccessingSecurityScopedResource() }
        }
        let keys: [URLResourceKey] = [.contentTypeKey, .isRegularFileKey]
        let items = try FileManager.default.contentsOfDirectory(
            at: folder,
            includingPropertiesForKeys: keys,
            options: [.skipsHiddenFiles]
        )
        let pictures = items.filter { item in
            let values = try? item.resourceValues(forKeys: Set(keys))
            guard values?.isRegularFile == true else { return false }
            return values?.contentType?.conforms(to: .image) == true
        }
        .sorted { $0.lastPathComponent.localizedStandardCompare($1.lastPathComponent) == .orderedAscending }
        var copies: [(url: URL, name: String)] = []
        for picture in pictures.prefix(limit) {
            let target = try makeFolder().appendingPathComponent(picture.lastPathComponent, isDirectory: false)
            if (try? FileManager.default.copyItem(at: picture, to: target)) != nil {
                copies.append((target, picture.lastPathComponent))
            }
        }
        return (copies, max(pictures.count - limit, 0))
    }
}

/// What the flow keeps of a screenshot comic pictures may be added to.
struct ScreenshotAppendBook: Equatable, Sendable {
    let id: UUID
    let title: String
    let language: String?
    let localFileName: String
    let lastReadLocatorJSON: String?
    /// The direction its file declared (for its ComicInfo).
    let detectedDirection: ComicReadingDirection
    /// How it reads now (the reader's choice, else the declared one).
    let readingDirection: ComicReadingDirection

    @MainActor
    init(_ book: BookRecord, states: ComicBookStateStore = .shared) {
        id = book.id
        title = book.title
        language = book.language
        localFileName = book.localFileName
        lastReadLocatorJSON = book.lastReadLocatorJSON
        let detected = ComicReadingDirection(rawValue: book.readerDetectedPublicationLayout)
            ?? .fallback(language: book.language)
        detectedDirection = detected
        readingDirection = states.state(for: book.id).directionOverride ?? detected
    }
}

// MARK: - The flow's state

@MainActor
@Observable
final class ScreenshotComicImportModel {
    /// At most this many pictures a batch (each keeps about 1 MB while the
    /// batch is worked on); more can be added to the comic afterwards. As on
    /// Android.
    static let maximumPictures = 100
    static let tooManyNotice = "一次最多选 100 张。可以分几次添加，之后用“加到已有的截图漫画”接上。"

    enum Phase: Equatable {
        case loading
        case analyzing
        case confirming
        /// 正在生成漫画: can be cancelled, back to the confirmation page.
        case writing
        /// 正在保存…: the book is being put on the shelf; no longer cancelled.
        case saving
        case failed(String)
    }

    enum Target: Equatable {
        case new
        case existing(ScreenshotAppendBook)
    }

    enum Flag: Equatable {
        case none
        case black
        case blank
        /// The same picture as an earlier one of this batch, or a page of the book.
        case identical(picture: UUID?, page: Int?)
        case similar(picture: UUID?, page: Int?)
    }

    struct Entry: Identifiable, Equatable {
        let picture: ScreenshotPreparedPicture
        var included: Bool
        var flag: Flag
        /// What is kept of the picture: its own crop (one a page) and the
        /// crop shared by its size (a strip). The rest is dimmed.
        let box: ScreenshotBox
        let stripBox: ScreenshotBox

        var id: UUID { picture.id }

        static func == (lhs: Entry, rhs: Entry) -> Bool {
            lhs.id == rhs.id && lhs.included == rhs.included && lhs.flag == rhs.flag
        }
    }

    struct AppendInfo: Equatable {
        let book: ScreenshotAppendBook
        /// New pages are cut from a strip, as the book's were.
        let webtoon: Bool
        let pageCount: Int
        /// The page the reader is on (0 first), when known.
        let lastReadPage: Int?
    }

    var phase: Phase = .loading
    /// 生成失败的原因, said over the confirmation page.
    var writeError: String?
    var loaded = 0
    var total = 0
    var unreadable = 0
    /// Pictures past `maximumPictures`, left out.
    var leftOut = 0
    var target: Target?
    var entries: [Entry] = []
    var halves: [UUID: [Entry]] = [:]
    var previous: [[Entry]] = []
    var following: [[Entry]] = []
    func commitEdit(_ replacement: [Entry]) {
        previous.append(entries); following = []
        if previous.count > 8 { previous.removeFirst() }
        entries = replacement
    }
    func split(_ index: Int) {
        guard let pair = halves[entries[index].id] else { return }
        var result = entries
        result.replaceSubrange(index...index, with: pair)
        commitEdit(result)
    }
    private(set) var direction: ComicReadingDirection = .rightToLeft
    /// Left empty for 截图漫画 yyyy-MM-dd.
    var title = ""
    private(set) var language = "ja"
    var insertAfterCurrent = false
    var writeProgress: Double = 0
    var appendInfo: AppendInfo?

    private let importer: EPUBImportService
    @ObservationIgnored private var pictures: [ScreenshotPreparedPicture] = []
    @ObservationIgnored private var picturesReady = false
    @ObservationIgnored private var appendTarget: ScreenshotComicAppendTarget?
    @ObservationIgnored private var task: Task<Void, Never>?
    @ObservationIgnored private var didStart = false
    /// What the pictures are: photos the scanner cut, or screenshots.
    private(set) var comicSource: ScreenshotComicSource = .screenshot
    @ObservationIgnored private var photoWritten: (@MainActor () -> Void)?
    /// The reader picked a reading direction; a new language no longer changes it.
    @ObservationIgnored private var directionChosen = false

    init(importer: EPUBImportService = .shared) {
        self.importer = importer
    }

    var includedCount: Int { entries.filter(\.included).count }

    /// 阅读方式 picked on the confirmation page.
    func chooseDirection(_ direction: ComicReadingDirection) {
        self.direction = direction
        directionChosen = true
    }

    /// 语言: unless 阅读方式 was picked or the pictures look like a strip,
    /// Japanese reads right to left and other languages left to right.
    func chooseLanguage(_ language: String) {
        self.language = language
        if !directionChosen, direction != .webtoon {
            direction = .fallback(language: language)
        }
    }

    /// Where `id` now is, 1 first.
    func number(of id: UUID) -> Int? {
        entries.firstIndex { $0.id == id }.map { $0 + 1 }
    }

    // MARK: Loading

    func start(_ source: ScreenshotImportSource, asksForTarget: Bool) {
        guard !didStart else { return }
        didStart = true
        if case let .photoPages(_, onWritten) = source {
            comicSource = .photo
            photoWritten = onWritten
        }
        if !asksForTarget { target = .new }
        ScreenshotImportFiles.removeAll()
        task = Task { [weak self] in
            await self?.load(source)
        }
    }

    private func load(_ source: ScreenshotImportSource) async {
        var prepared: [ScreenshotPreparedPicture] = []
        func take(_ picture: ScreenshotSourcePicture?) async {
            if let picture {
                let made = await Task.detached(priority: .userInitiated) {
                    try? ScreenshotComicPipeline.prepare(picture)
                }.value
                if let made {
                    prepared.append(made)
                } else {
                    unreadable += 1
                }
            } else {
                unreadable += 1
            }
            loaded += 1
        }
        switch source {
        case let .photos(items):
            let kept = Array(items.prefix(Self.maximumPictures))
            leftOut = items.count - kept.count
            total = kept.count
            for (index, item) in kept.enumerated() {
                if Task.isCancelled { return }
                let file = try? await item.loadTransferable(type: ScreenshotPickedFile.self)
                await take(file.map {
                    ScreenshotSourcePicture(fileURL: $0.url, fileName: $0.fileName, selectionIndex: index)
                })
            }
        case let .files(urls):
            let kept = Array(urls.prefix(Self.maximumPictures))
            leftOut = urls.count - kept.count
            total = kept.count
            for (index, url) in kept.enumerated() {
                if Task.isCancelled { return }
                let name = url.lastPathComponent
                let copy = try? ScreenshotImportFiles.adopt(url)
                await take(copy.map { ScreenshotSourcePicture(fileURL: $0, fileName: name, selectionIndex: index) })
            }
        case let .photoPages(urls, _):
            total = urls.count
            for (index, url) in urls.enumerated() {
                if Task.isCancelled { return }
                await take(ScreenshotSourcePicture(fileURL: url, fileName: url.lastPathComponent, selectionIndex: index))
            }
        case let .folder(folder):
            let limit = Self.maximumPictures
            let copied = await Task.detached(priority: .userInitiated) {
                try? ScreenshotImportFiles.copyPictures(inFolder: folder, limit: limit)
            }.value
            guard let copied else {
                phase = .failed("无法读取这个文件夹。请确认它仍在“文件”App 中，再重新选择。")
                return
            }
            leftOut = copied.more
            total = copied.copies.count
            for (index, copy) in copied.copies.enumerated() {
                if Task.isCancelled { return }
                await take(ScreenshotSourcePicture(fileURL: copy.url, fileName: copy.name, selectionIndex: index))
            }
        }
        if Task.isCancelled { return }
        guard !prepared.isEmpty else {
            phase = .failed(total == 0 ? "这里没有图片。" : "选中的图片都读不出来。")
            return
        }
        // Photo pages come in reading order already (the scanner put them so).
        let order = comicSource == .photo
            ? Array(prepared.indices)
            : ScreenshotComicRules.sortOrder(prepared.map(\.sortItem))
        pictures = order.map { prepared[$0] }
        picturesReady = true
        advanceIfReady()
    }

    /// 新建一本 or 加到某本已有的截图漫画.
    func choose(_ target: Target) {
        guard self.target == nil else { return }
        self.target = target
        advanceIfReady()
    }

    private func advanceIfReady() {
        guard picturesReady, let target, phase == .loading else { return }
        analyze(target)
    }

    /// The batch rules: crops, blanks, repeats (against the book's pages too)
    /// and whether the pictures look like a vertical strip.
    private func analyze(_ target: Target) {
        phase = .analyzing
        let pictures = self.pictures
        let importer = self.importer
        let mode: ScreenshotBatchMode = comicSource == .photo ? .photo : .screenshot
        task = Task { [weak self] in
            do {
                var appendTarget: ScreenshotComicAppendTarget?
                var record: ScreenshotComicRecord?
                if case let .existing(book) = target {
                    record = ScreenshotComicStore.shared.record(for: book.id)
                    appendTarget = try await importer.screenshotComicAppendTarget(
                        localFileName: book.localFileName,
                        record: record
                    )
                }
                let signatures = pictures.map(\.signature)
                let existing = appendTarget?.pageFingerprints ?? []
                let bands = appendTarget?.bands ?? []
                let batch = await Task.detached(priority: .userInitiated) {
                    ScreenshotComicRules.analyzeBatch(signatures, existing: existing, knownBands: bands, mode: mode)
                }.value
                guard let self, !Task.isCancelled else { return }
                self.show(batch, target: target, appendTarget: appendTarget, record: record)
            } catch is CancellationError {
                return
            } catch {
                self?.phase = .failed(
                    (error as? LocalizedError)?.errorDescription ?? "没能读出这本漫画的页面，请稍后重试。"
                )
            }
        }
    }

    private func show(
        _ batch: ScreenshotBatch,
        target: Target,
        appendTarget: ScreenshotComicAppendTarget?,
        record: ScreenshotComicRecord?
    ) {
        let ids = pictures.map(\.id)
        entries = pictures.indices.map { index in
            let item = batch.items[index]
            return Entry(
                picture: pictures[index],
                included: item.kept,
                flag: Self.flag(item, ids: ids),
                box: .full(width: pictures[index].pixelWidth, height: pictures[index].pixelHeight),
                stripBox: item.unifiedBox
            )
        }
        self.appendTarget = appendTarget
        switch target {
        case .new:
            direction = .fallback(language: language)
        case let .existing(book):
            let lastRead = book.lastReadLocatorJSON.flatMap {
                ComicPageRemap.oldPageIndex(locatorJSON: $0, oldHrefs: appendTarget?.pageHrefs ?? [])
            }
            appendInfo = AppendInfo(
                book: book,
                // New pages are made the way the book reads now (Android
                // does the same).
                webtoon: book.readingDirection == .webtoon,
                pageCount: appendTarget?.pageCount ?? 0,
                lastReadPage: lastRead
            )
        }
        phase = .confirming
    }

    private static func flag(_ item: ScreenshotBatchItem, ids: [UUID]) -> Flag {
        switch item.blank {
        case .black: return .black
        case .solid: return .blank
        case .none: break
        }
        let picture = ids.indices.contains(item.duplicateOf) ? ids[item.duplicateOf] : nil
        let page = item.duplicateOfExisting >= 0 ? item.duplicateOfExisting : nil
        switch item.duplicate {
        case .identical: return .identical(picture: picture, page: page)
        case .similar: return .similar(picture: picture, page: page)
        case .none: return .none
        }
    }

    // MARK: Editing

    func toggle(_ id: UUID) {
        guard let index = entries.firstIndex(where: { $0.id == id }) else { return }
        entries[index].included.toggle()
    }

    func remove(_ id: UUID) {
        entries.removeAll { $0.id == id }
    }

    /// Puts `id` where `target` is (the drag in the grid).
    func move(_ id: UUID, to target: UUID) {
        guard id != target,
              let from = entries.firstIndex(where: { $0.id == id }),
              let to = entries.firstIndex(where: { $0.id == target })
        else { return }
        let entry = entries.remove(at: from)
        entries.insert(entry, at: to)
    }

    /// One place earlier (-1) or later (1), for VoiceOver.
    func shift(_ id: UUID, by step: Int) {
        guard let from = entries.firstIndex(where: { $0.id == id }) else { return }
        let to = min(max(from + step, 0), entries.count - 1)
        guard to != from else { return }
        let entry = entries.remove(at: from)
        entries.insert(entry, at: to)
    }

    // MARK: Writing

    /// Writes the comic (or the new copy of the book) in the background;
    /// the shelf is told once it is on the shelf.
    func write(in context: ModelContext, onFinish: @escaping (ScreenshotImportOutcome) -> Void) {
        guard phase == .confirming, let target else { return }
        let chosen = entries.filter(\.included).map(\.picture)
        guard !chosen.isEmpty else { return }
        if case .existing = target, appendTarget == nil || appendInfo == nil { return }
        phase = .writing
        writeProgress = 0
        let importer = self.importer
        let progress: @Sendable (Double) -> Void = { [weak self] value in
            guard let self else { return }
            Task { @MainActor in
                self.writeProgress = max(self.writeProgress, value)
            }
        }
        switch target {
        case .new:
            let source = self.comicSource
            let title = self.title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                ? (source == .photo ? ScreenshotComicMarker.defaultPhotoTitle() : ScreenshotComicMarker.defaultTitle())
                : self.title.trimmingCharacters(in: .whitespacesAndNewlines)
            let language = self.language
            let direction = self.direction
            task = Task { [weak self] in
                do {
#if DEBUG
                    #if targetEnvironment(simulator)
                    if U6ShotsSeed.current != nil && ProcessInfo.processInfo.arguments.contains("--jerreader-u6-hold-writing") {
                        try await Task.sleep(for: .seconds(6))
                    }
                    #endif
                    let inputs = ScreenshotComicUITest.testsFailedWrite
                        ? chosen.map(ScreenshotComicUITest.missingFile) : chosen
#else
                    let inputs = chosen
#endif
                    let result = try await importer.writeScreenshotComic(
                        inputs,
                        webtoon: direction == .webtoon,
                        title: title,
                        language: language,
                        direction: direction,
                        source: source,
                        progress: progress
                    )
                    guard let self, !Task.isCancelled else {
                        try? await importer.removeFiles(
                            localFileName: result.archive.localFileName,
                            coverFileName: result.archive.coverFileName
                        )
                        return
                    }
                    self.phase = .saving
                    let book: BookRecord
                    do {
                        book = try ScreenshotComicLibrary.insertNewBook(
                            result,
                            title: title,
                            language: language,
                            direction: direction,
                            source: source,
                            in: context
                        )
                    } catch {
                        try? await importer.removeFiles(
                            localFileName: result.archive.localFileName,
                            coverFileName: result.archive.coverFileName
                        )
                        throw error
                    }
                    ScreenshotImportFiles.removeAll()
                    self.photoWritten?()
                    onFinish(.created(book))
                } catch {
                    self?.writeFailed(error)
                }
            }
        case let .existing(book):
            guard let appendTarget, let appendInfo else { return }
            let insertAt = insertAfterCurrent ? appendInfo.lastReadPage.map { $0 + 1 } : nil
            let source = self.comicSource
            task = Task { [weak self] in
                do {
                    let result = try await importer.writeScreenshotComic(
                        chosen,
                        webtoon: appendInfo.webtoon,
                        title: book.title,
                        language: book.language,
                        direction: book.detectedDirection,
                        source: source,
                        appendingTo: appendTarget,
                        insertAt: insertAt,
                        progress: progress
                    )
                    guard let plan = result.plan else { throw ScreenshotComicError.nothingToAdd }
                    guard let self, !Task.isCancelled else {
                        await importer.discardComicRegeneration(plan)
                        return
                    }
                    self.phase = .saving
                    let outcome = try await ScreenshotComicLibrary.switchToNewCopy(
                        result,
                        plan: plan,
                        bookID: book.id,
                        in: context,
                        importer: importer
                    )
                    ScreenshotImportFiles.removeAll()
                    self.phase = .confirming
                    self.photoWritten?()
                    onFinish(outcome)
                } catch {
                    self?.writeFailed(error)
                }
            }
        }
    }

    private func writeFailed(_ error: Error) {
        // Back to the page as it was, in the order it was set out; only a
        // failure (not 取消) has something to say.
        phase = .confirming
        if !(error is CancellationError) {
            writeError = ScreenshotComicLibrary.message(for: error)
        }
    }

    /// 取消 while writing: the archive being written is removed.
    func cancelWriting() {
        guard phase == .writing else { return }
        task?.cancel()
    }

    /// The flow closes: whatever runs stops, the copies go.
    func close() {
        task?.cancel()
        task = nil
        let writing = phase == .writing || phase == .saving
        if !writing {
            ScreenshotImportFiles.removeAll()
        }
    }
}

// MARK: - Putting it on the shelf

/// The book could not be switched to its copy with the new pages.
struct ScreenshotComicSwitchError: LocalizedError, Sendable {
    var errorDescription: String? {
        "书架记录没有更新，这本书仍使用原来的副本。请稍后重试。"
    }
}

@MainActor
enum ScreenshotComicLibrary {
    /// Adds a written comic to the shelf: a comic record marked as made from
    /// screenshots, reading as chosen; what was found for it is kept beside it.
    static func insertNewBook(
        _ result: ScreenshotComicWriteResult,
        title: String,
        language: String,
        direction: ComicReadingDirection,
        source: ScreenshotComicSource = .screenshot,
        in context: ModelContext,
        store: ScreenshotComicStore = .shared
    ) throws -> BookRecord {
        let appearance = ReaderAppearanceDefaults.current()
        let record = BookRecord(
            title: title,
            author: "未知作者",
            language: language,
            sourceFormat: BookFormat.comic.rawValue,
            localFileName: result.archive.localFileName,
            coverFileName: result.archive.coverFileName,
            fileFingerprint: ScreenshotComicMarker.newFingerprint(source: source),
            readerFontSize: appearance.fontSize,
            readerTheme: appearance.theme.rawValue,
            readerScrollEnabled: appearance.readingMode.scrollEnabled,
            readerFontFamily: appearance.fontChoice.rawValue,
            readerLineHeight: appearance.lineHeight,
            readerParagraphSpacing: appearance.paragraphSpacing,
            readerPageMargins: appearance.pageMargins,
            readerCustomBackgroundHex: appearance.customBackgroundHex,
            readerCustomSelectionColorHex: appearance.customSelectionColorHex,
            readerDetectedPublicationLayout: direction.rawValue
        )
        guard store.save(result.record, for: record.id) else { throw BookImportError.persistenceFailed }
        context.insert(record)
        do {
            try context.save()
        } catch {
            store.remove(record.id)
            context.rollback()
            throw BookImportError.persistenceFailed
        }
        return record
    }

    /// Switches a screenshot comic to the copy with the new pages: its
    /// position, bookmarks, 原文修订 and 这不是字 move with their pictures
    /// (the old pages keep their bytes), then the old copy is removed. The
    /// book stays on its old copy if the switch cannot be saved.
    static func switchToNewCopy(
        _ result: ScreenshotComicWriteResult,
        plan: ComicRegenerationPlan,
        bookID: UUID,
        in context: ModelContext,
        importer: EPUBImportService,
        states: ComicBookStateStore = .shared,
        store: ScreenshotComicStore = .shared
    ) async throws -> ScreenshotImportOutcome {
        let book = try? context.fetch(FetchDescriptor<BookRecord>(predicate: #Predicate { $0.id == bookID })).first
        guard let book, book.localFileName == plan.oldLocalFileName else {
            await importer.discardComicRegeneration(plan)
            throw ScreenshotComicError.notScreenshotComic
        }
        let previous = store.record(for: book.id)
        guard store.save(result.record, for: book.id) else {
            await importer.discardComicRegeneration(plan)
            throw ScreenshotComicSwitchError()
        }
        let stateResult: ComicStateCommitResult
        do {
            stateResult = try ComicRegenerationApplier.apply(plan, to: book, in: context, states: states)
        } catch {
            context.rollback()
            if let previous { store.save(previous, for: book.id) } else { store.remove(book.id) }
            await importer.discardComicRegeneration(plan)
            throw ScreenshotComicSwitchError()
        }
        // 整页翻译 is kept by page picture: the old pages keep theirs.
        await LibraryPendingFileCleanupStore.shared.enqueue(localFileName: plan.oldLocalFileName, coverFileName: nil)
        do {
            try await importer.removeFiles(localFileName: plan.oldLocalFileName, coverFileName: nil)
            await LibraryPendingFileCleanupStore.shared.markCompleted(localFileName: plan.oldLocalFileName, coverFileName: nil)
        } catch {
            // Kept in the pending cleanup list for the next shelf appearance.
        }
        return .appended(
            book,
            addedPages: result.addedPages,
            totalPages: plan.newPageCount,
            stateSaved: stateResult.isSaved
        )
    }

    static func message(for error: Error) -> String {
        if case BookImportError.invalidComic = error {
            return "有图片或页面没能读出来，没有生成新漫画。请去掉读不出的图片后再试。"
        }
        return (error as? LocalizedError)?.errorDescription ?? "没有生成成功，请稍后重试。"
    }
}

// MARK: - The sheet

struct ScreenshotComicImportView: View {
    let request: ScreenshotImportRequest
    /// The shelf's screenshot comics, the ones pictures may be added to.
    let screenshotBooks: [BookRecord]
    let onFinish: (ScreenshotImportOutcome) -> Void

    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var modelContext
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dynamicTypeSize) private var typeSize
    @State private var gridWidth: CGFloat = 360
    @State private var model = ScreenshotComicImportModel()
    @State private var editingPages = false
    @State private var dragging: UUID?
    /// 「N 页 · 从右往左」 under each screenshot comic pictures may go to.
    @State private var bookDetails: [UUID: String] = [:]

    private var isBusy: Bool { model.phase == .writing || model.phase == .saving }
    /// 拍照扫描 hands over pages; the words say 照片/页 instead of 截图/张.
    private var isPhoto: Bool { request.comicSource == .photo }

    var body: some View {
        NavigationStack {
            content
                .background(JerreaderTheme.canvas)
                .navigationTitle(navigationTitle)
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("取消") {
                            switch model.phase {
                            case .writing: model.cancelWriting()
                            case .saving: break
                            default: close()
                            }
                        }
                        .disabled(model.phase == .saving)
                        .accessibilityIdentifier("screenshot-import-cancel")
                    }
                    if model.phase == .confirming || isBusy {
                        ToolbarItem(placement: .confirmationAction) {
                            Button(model.appendInfo == nil ? "生成" : "加入") {
                                model.write(in: modelContext) { outcome in
                                    finish(outcome)
                                }
                            }
                            .fontWeight(.semibold)
                            .disabled(model.includedCount == 0 || model.phase != .confirming)
                            .accessibilityIdentifier("screenshot-import-confirm")
                        }
                    }
                }
        }
        .tint(JerreaderTheme.accent)
        .interactiveDismissDisabled(isBusy)
        .sheet(isPresented: $editingPages) { PageEditorSheet(model: model) }
        .alert(
            isPhoto ? "拍照导入" : "截图成册",
            isPresented: Binding(get: { model.writeError != nil }, set: { if !$0 { model.writeError = nil } })
        ) {
            Button("好") {}
        } message: {
            Text(model.writeError ?? "")
        }
        .onAppear {
            bookDetails = Self.details(of: screenshotBooks)
            model.start(request.source, asksForTarget: !screenshotBooks.isEmpty)
        }
        .onDisappear {
            model.close()
        }
    }

    private var navigationTitle: String {
        switch model.phase {
        case .confirming, .writing, .saving: return isPhoto ? "确认照片" : "确认截图"
        default: return model.target == nil ? "放到哪里" : (isPhoto ? "拍照成册" : "截图成册")
        }
    }

    /// 「12 页 · 从右往左」: the pages kept for it (when known) and how it reads.
    @MainActor
    private static func details(of books: [BookRecord]) -> [UUID: String] {
        var details: [UUID: String] = [:]
        for book in books {
            let direction = ScreenshotAppendBook(book).readingDirection.shortTitle
            if let pages = ScreenshotComicStore.shared.record(for: book.id)?.pages.count {
                details[book.id] = "\(pages) 页 · \(direction)"
            } else {
                details[book.id] = direction
            }
        }
        return details
    }

    private func close() {
        model.close()
        dismiss()
    }

    private func finish(_ outcome: ScreenshotImportOutcome) {
        onFinish(outcome)
        dismiss()
    }

    @ViewBuilder
    private var content: some View {
        switch model.phase {
        case .loading:
            if model.target == nil {
                targetChoice
            } else {
                waiting(model.total > 0 ? "正在读取图片 \(model.loaded) / \(model.total)" : "正在读取图片")
            }
        case .analyzing:
            waiting("正在读取图片")
        case .confirming, .writing, .saving:
            confirmation
                .overlay {
                    if isBusy {
                        writingOverlay
                            .transition(reduceMotion ? .opacity : .opacity.combined(with: .scale(scale: 0.98)))
                    }
                }
                .animation(JerreaderMotion.choose(JerreaderMotion.stateChange, reduceMotion: reduceMotion), value: model.phase)
        case let .failed(message):
            failure(message)
        }
    }

    // MARK: Steps

    private func waiting(_ text: String) -> some View {
        VStack(spacing: JerreaderSpacing.md) {
            ProgressView()
            Text(text)
                .font(.subheadline)
                .foregroundStyle(JerreaderTheme.secondaryText)
                .multilineTextAlignment(.center)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .padding(JerreaderTheme.pagePadding)
        .accessibilityElement(children: .combine)
    }

    /// 新建一本 / 加到已有的截图漫画 (only screenshot comics are listed).
    private var targetChoice: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: JerreaderSpacing.md) {
                VStack(alignment: .leading, spacing: 6) {
                    Text("放到哪里")
                        .font(.title2.weight(.bold))
                    Text(model.total > 0 ? (isPhoto ? "共 \(model.total) 页。" : "选了 \(model.total) 张图片。") : "正在读取图片")
                        .font(.subheadline)
                        .foregroundStyle(JerreaderTheme.secondaryText)
                }

                Button {
                    model.choose(.new)
                } label: {
                    targetRow(title: "新建一本", detail: isPhoto ? "排成一本新的拍照漫画" : "排成一本新的截图漫画", icon: "PLUS")
                }
                .buttonStyle(JerreaderPressButtonStyle(pressedScale: 0.985))
                .accessibilityIdentifier("screenshot-target-new")

                Text(isPhoto ? "加到已有的截图／拍照漫画" : "加到已有的截图漫画")
                    .font(.headline)
                    .padding(.top, JerreaderSpacing.xs)
                ForEach(screenshotBooks, id: \.id) { book in
                    Button {
                        model.choose(.existing(ScreenshotAppendBook(book)))
                    } label: {
                        targetRow(title: book.title, detail: bookDetails[book.id] ?? "", icon: "PHOTO_FILLED")
                    }
                    .buttonStyle(JerreaderPressButtonStyle(pressedScale: 0.985))
                }
            }
            .padding(.horizontal, JerreaderTheme.pagePadding)
            .padding(.vertical, JerreaderSpacing.md)
        }
    }

    private func targetRow(title: String, detail: String, icon: String) -> some View {
        HStack(spacing: 14) {
            JerreaderSymbol(name: icon, size: 20)
                .foregroundStyle(JerreaderTheme.accent)
                .frame(width: 44, height: 44)
                .background(JerreaderTheme.accentFill, in: RoundedRectangle(cornerRadius: 13, style: .continuous))
            VStack(alignment: .leading, spacing: 3) {
                Text(title)
                    .font(.headline)
                    .foregroundStyle(.primary)
                    .lineLimit(2)
                Text(detail)
                    .font(.subheadline)
                    .foregroundStyle(JerreaderTheme.secondaryText)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            JerreaderSymbol(name: "chevron.right", size: 13)
                .foregroundStyle(.tertiary)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .jerreaderPaperCard(padding: 16)
        .contentShape(Rectangle())
    }

    private func failure(_ message: String) -> some View {
        VStack(spacing: JerreaderSpacing.md) {
            JerreaderSymbol(name: "WARNING", size: 34)
                .foregroundStyle(JerreaderTheme.secondaryText)
            Text(message)
                .font(.body)
                .multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
            Button("好") { close() }
                .buttonStyle(.borderedProminent)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .padding(JerreaderTheme.pagePadding)
    }

    // MARK: Confirmation

    private var confirmation: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: JerreaderSpacing.lg) {
                summary
                if !model.entries.isEmpty || !model.previous.isEmpty {
                    LearningActions {
                        Button("编辑页面") { editingPages = true }.disabled(model.entries.isEmpty)
                            .accessibilityIdentifier("picture-editor")
                        Button("撤销编辑") {
                            model.following.append(model.entries); model.entries = model.previous.removeLast()
                        }.disabled(model.previous.isEmpty)
                        Button("重做") {
                            model.previous.append(model.entries); model.entries = model.following.removeLast()
                        }.disabled(model.following.isEmpty)
                    }.buttonStyle(.borderless)
                }
                notices
                LazyVGrid(
                    columns: Array(repeating: GridItem(.flexible(), spacing: 10, alignment: .top),
                                   count: typeSize.isAccessibilitySize ? 1 : (gridWidth < 310 ? 2 : 3)),
                    alignment: .leading,
                    spacing: 12
                ) {
                    ForEach(model.entries) { entry in
                        cell(entry)
                    }
                }
                if let info = model.appendInfo {
                    appendSettings(info)
                } else {
                    newBookSettings
                }
            }
            .frame(maxWidth: 720)
            .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { gridWidth = $0 }
            .frame(maxWidth: .infinity)
            .padding(.horizontal, JerreaderTheme.pagePadding)
            .padding(.top, JerreaderSpacing.sm)
            .padding(.bottom, JerreaderSpacing.xl)
        }
        .scrollDismissesKeyboard(.interactively)
    }

    private var summary: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(isPhoto
                ? "共 \(model.entries.count) 页，收入 \(model.includedCount) 页。"
                : "共 \(model.entries.count) 张，收入 \(model.includedCount) 张。")
                .font(.headline)
                .accessibilityIdentifier("screenshot-import-summary")
#if DEBUG
                .accessibilityValue(ScreenshotComicUITest.testsFailedWrite ? model.entries.map {
                    String($0.picture.source.selectionIndex) + ($0.included ? "+" : "-")
                }.joined(separator: ",") + (dragging == nil ? "" : ",dragging") : "")
#endif
            Text("长按拖动调整顺序，点一下切换收与不收。")
                .font(.subheadline)
                .foregroundStyle(JerreaderTheme.secondaryText)
                .fixedSize(horizontal: false, vertical: true)
        }
    }

    @ViewBuilder
    private var notices: some View {
        let lines: [String] = [
            model.unreadable > 0 ? "有 \(model.unreadable) 张读不出来，没有列出。" : nil,
            model.leftOut > 0 ? ScreenshotComicImportModel.tooManyNotice : nil,
        ].compactMap { $0 }
        if !lines.isEmpty {
            VStack(alignment: .leading, spacing: 6) {
                ForEach(lines, id: \.self) { line in
                    JerreaderLabel(title: line, icon: "INFO", size: 14)
                        .font(.footnote)
                        .foregroundStyle(JerreaderTheme.secondaryText)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .jerreaderPaperCard(padding: 12)
        }
    }

    private func cell(_ entry: ScreenshotComicImportModel.Entry) -> some View {
        let number = model.number(of: entry.id) ?? 0
        let badge = badgeText(entry.flag)
        return VStack(alignment: .leading, spacing: 4) {
            ZStack {
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .fill(Color.secondary.opacity(0.12))
                if let thumbnail = entry.picture.thumbnail {
                    Image(uiImage: thumbnail)
                        .resizable()
                        .scaledToFit()
                        .overlay {
                            ScreenshotCropShade(
                                pictureSize: CGSize(width: entry.picture.pixelWidth, height: entry.picture.pixelHeight),
                                box: isStrip ? entry.stripBox : entry.box
                            )
                        }
                        .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
                        .padding(3)
                }
                if !entry.included {
                    RoundedRectangle(cornerRadius: 10, style: .continuous)
                        .fill(Color(uiColor: .systemBackground).opacity(0.62))
                    Text("不收")
                        .font(.caption.weight(.bold))
                        .padding(.horizontal, 8)
                        .padding(.vertical, 3)
                        // 2.9.0: a glass capsule from iOS 26, the thin material before.
                        .jerreaderGlass(in: Capsule()) { $0.background(.thinMaterial, in: Capsule()) }
                }
            }
            .frame(height: 150)
            .overlay(alignment: .topLeading) {
                Text("\(number)")
                    .font(.caption2.weight(.bold).monospacedDigit())
                    .foregroundStyle(JerreaderTheme.onPrimaryAction)
                    .padding(.horizontal, 6)
                    .padding(.vertical, 2)
                    .background(entry.included ? JerreaderTheme.accent : Color.secondary, in: Capsule())
                    .padding(5)
            }
            // Keep the remove button above the drag surface.
            .overlay { ScreenshotGridDrag(entry: entry.id, dragging: $dragging) }
            .overlay(alignment: .topTrailing) {
                Button {
                    withAnimation(JerreaderMotion.choose(JerreaderMotion.stateChange, reduceMotion: reduceMotion)) {
                        model.remove(entry.id)
                    }
                } label: {
                    Image(systemName: "xmark.circle.fill")
                        .font(.system(size: 18))
                        .symbolRenderingMode(.palette)
                        .foregroundStyle(.white, Color.black.opacity(0.55))
                        .frame(width: 32, height: 32)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityHidden(true)
            }
            .contentShape(Rectangle())
            .onTapGesture {
                model.toggle(entry.id)
            }

            Text(badge ?? " ")
                .font(.caption2.weight(.semibold))
                .foregroundStyle(badgeColor(entry.flag))
                .lineLimit(2)
                .fixedSize(horizontal: false, vertical: true)
        }
        .opacity(dragging == entry.id ? 0.4 : 1)
        .onDrop(
            of: [UTType.text],
            delegate: ScreenshotReorderDropDelegate(target: entry.id, model: model, dragging: $dragging)
        )
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("第 \(number) \(isPhoto ? "页" : "张")\(badge.map { "，\($0)" } ?? "")")
        .accessibilityValue(entry.included ? "收进书里" : "不收")
        .accessibilityHint("轻点切换收不收")
        .accessibilityAddTraits(.isButton)
        .accessibilityAction { model.toggle(entry.id) }
        .accessibilityAction(named: "往前移") { model.shift(entry.id, by: -1) }
        .accessibilityAction(named: "往后移") { model.shift(entry.id, by: 1) }
        .accessibilityAction(named: "删除这张") { model.remove(entry.id) }
        .accessibilityIdentifier("screenshot-cell-\(number)")
    }

    private func badgeText(_ flag: ScreenshotComicImportModel.Flag) -> String? {
        switch flag {
        case .none:
            return nil
        case .black:
            return isPhoto ? "这一页几乎全黑" : "这张是黑屏，可能是禁止截图的 App"
        case .blank:
            return isPhoto ? "这一页是空白，没有内容" : "这张是空白图，没有内容"
        case let .identical(_, page):
            if let page { return "书里已有这一页（第 \(page + 1) 页）" }
            return "和前面一张完全相同"
        case let .similar(_, page):
            if let page { return "\(isPhoto ? "可能重复" : "疑似重复")：和书里第 \(page + 1) 页很像" }
            return isPhoto ? "可能重复：和前面一页很像" : "疑似重复：和前面一张很像"
        }
    }

    private func badgeColor(_ flag: ScreenshotComicImportModel.Flag) -> Color {
        switch flag {
        case .similar: return JerreaderTheme.gold
        case .black, .blank, .identical: return JerreaderTheme.secondaryText
        case .none: return .clear
        }
    }

    private var newBookSettings: some View {
        VStack(alignment: .leading, spacing: JerreaderSpacing.md) {
            VStack(alignment: .leading, spacing: 8) {
                Text("阅读方式")
                    .font(.subheadline.weight(.semibold))
                JerreaderPillPicker(
                    // Photo pages are never cut into a strip, so no 条漫 for them.
                    options: ComicReadingDirection.allCases.filter { !isPhoto || $0 != .webtoon }.map { direction in
                        JerreaderPillPicker<ComicReadingDirection>.Option(
                            value: direction,
                            title: direction.shortTitle,
                            identifier: "screenshotDirection-\(direction.rawValue)"
                        )
                    },
                    selection: Binding(
                        get: { model.direction },
                        set: { model.chooseDirection($0) }
                    )
                )
                Text(isPhoto
                    ? "每张照片按页面边框裁正，一页一张，不再裁边。"
                    : model.direction == .webtoon
                    ? "竖向条漫：把截图上下拼成一条，去掉相邻截图重复的部分，再按空白处切页。"
                    : "每张截图一页，裁掉状态栏和黑边、白边。")
                    .font(.caption)
                    .foregroundStyle(JerreaderTheme.secondaryText)
                    .fixedSize(horizontal: false, vertical: true)
            }

            VStack(alignment: .leading, spacing: 8) {
                Text("书名")
                    .font(.subheadline.weight(.semibold))
                TextField(isPhoto ? ScreenshotComicMarker.defaultPhotoTitle() : ScreenshotComicMarker.defaultTitle(), text: $model.title)
                    .padding(.horizontal, 14).padding(.vertical, 10).frame(minHeight: 44)
                    .background(JerreaderTheme.mutedSurface, in: RoundedRectangle(cornerRadius: JerreaderRadius.control, style: .continuous))
                    .submitLabel(.done)
                    .accessibilityIdentifier("screenshot-title")
            }

            VStack(alignment: .leading, spacing: 8) {
                Text("语言")
                    .font(.subheadline.weight(.semibold))
                Picker("语言", selection: Binding(
                    get: { model.language },
                    set: { model.chooseLanguage($0) }
                )) {
                    Text("日语").tag("ja")
                    Text("中文").tag("zh")
                    Text("英语").tag("en")
                }
                .jerreaderAdaptivePicker()
            }
        }
        .jerreaderPaperCard(padding: 16)
    }

    private func appendSettings(_ info: ScreenshotComicImportModel.AppendInfo) -> some View {
        VStack(alignment: .leading, spacing: JerreaderSpacing.md) {
            VStack(alignment: .leading, spacing: 4) {
                Text("加到《\(info.book.title)》")
                    .font(.headline)
                Text(isPhoto
                    ? "每张照片一页，原有的页不变。"
                    : info.webtoon
                    ? "这本是竖向条漫：新截图接在条漫后面，和前一页重复的部分会去掉，再按空白处切页。原有的页不变。"
                    : "每张截图一页，原有的页不变。")
                    .font(.caption)
                    .foregroundStyle(JerreaderTheme.secondaryText)
                    .fixedSize(horizontal: false, vertical: true)
            }
            if let page = info.lastReadPage, page + 1 < info.pageCount {
                Picker("加到哪里", selection: $model.insertAfterCurrent) {
                    Text("加到末尾").tag(false)
                    Text("插到当前页之后").tag(true)
                }
                .jerreaderAdaptivePicker()
                .accessibilityIdentifier("screenshot-insert-position")
            }
        }
        .jerreaderPaperCard(padding: 16)
    }

    /// The pictures are cut as one strip: the new comic reads as 竖向条漫,
    /// or the book they go to does.
    private var isStrip: Bool {
        if isPhoto { return false }
        return model.appendInfo?.webtoon ?? (model.direction == .webtoon)
    }

    /// 正在生成漫画 (取消 goes back to this page and leaves no file), then
    /// 正在保存…, which is no longer cancelled.
    private var writingOverlay: some View {
        let saving = model.phase == .saving
        return ZStack {
            Color.black.opacity(0.16)
                .ignoresSafeArea()
            VStack(spacing: 14) {
                if saving {
                    ProgressView()
                } else {
                    ProgressView(value: model.writeProgress)
                        .progressViewStyle(.linear)
                        .frame(width: 200)
                }
                Text(saving ? "正在保存…" : "正在生成漫画")
                    .font(.headline)
                if !saving {
                    Button("取消", role: .cancel) {
                        model.cancelWriting()
                    }
                    .buttonStyle(.bordered)
                    .accessibilityIdentifier("screenshot-import-stop")
                }
            }
            .frame(maxWidth: 280)
            .jerreaderPaperCard(padding: 24, hasShadow: true)
            .background(StorePaperBacking())
            .padding(32)
            .accessibilityElement(children: .contain)
        }
    }
}

/// Dims what the crop leaves out of a thumbnail: everything outside `box`
/// (in the picture's pixels), drawn over the thumbnail as it is fitted.
private struct ScreenshotCropShade: View {
    let pictureSize: CGSize
    let box: ScreenshotBox

    var body: some View {
        GeometryReader { proxy in
            let size = proxy.size
            if pictureSize.width > 0, pictureSize.height > 0, !box.isEmpty {
                let scaleX = size.width / pictureSize.width
                let scaleY = size.height / pictureSize.height
                let kept = CGRect(
                    x: CGFloat(box.x0) * scaleX,
                    y: CGFloat(box.y0) * scaleY,
                    width: CGFloat(box.width) * scaleX,
                    height: CGFloat(box.height) * scaleY
                )
                Path { path in
                    path.addRect(CGRect(origin: .zero, size: size))
                    path.addRect(kept)
                }
                .fill(Color.black.opacity(0.45), style: FillStyle(eoFill: true))
            }
        }
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }
}

/// Reordering can move the drop target out from under the finger. The
/// source still receives the end of the session, even for an outside drop
/// or cancellation. Provider release may be several seconds later.
private struct ScreenshotGridDrag: UIViewRepresentable {
    let entry: UUID
    @Binding var dragging: UUID?

    func makeCoordinator() -> Coordinator { Coordinator(source: self) }

    func makeUIView(context: Context) -> UIView {
        let view = UIView()
        let interaction = UIDragInteraction(delegate: context.coordinator)
        interaction.isEnabled = true
        view.addInteraction(interaction)
        return view
    }

    func updateUIView(_ view: UIView, context: Context) {
        context.coordinator.source = self
    }

    @MainActor
    final class Coordinator: NSObject, UIDragInteractionDelegate {
        var source: ScreenshotGridDrag
        init(source: ScreenshotGridDrag) { self.source = source }

        func dragInteraction(_ interaction: UIDragInteraction, itemsForBeginning session: UIDragSession) -> [UIDragItem] {
            [UIDragItem(itemProvider: NSItemProvider(object: source.entry.uuidString as NSString))]
        }

        func dragInteraction(_ interaction: UIDragInteraction,
                             sessionIsRestrictedToDraggingApplication session: UIDragSession) -> Bool { true }

        func dragInteraction(_ interaction: UIDragInteraction, sessionWillBegin session: UIDragSession) {
            source.dragging = source.entry
        }

        func dragInteraction(_ interaction: UIDragInteraction, session: UIDragSession,
                             didEndWith operation: UIDropOperation) {
            if source.dragging == source.entry { source.dragging = nil }
        }
    }
}

/// The grid's drag to reorder: a picture dragged over another takes its place.
private struct ScreenshotReorderDropDelegate: DropDelegate {
    let target: UUID
    let model: ScreenshotComicImportModel
    @Binding var dragging: UUID?

    func dropEntered(info: DropInfo) {
        guard let dragging, dragging != target else { return }
        withAnimation(.snappy(duration: 0.22)) {
            model.move(dragging, to: target)
        }
    }

    func dropUpdated(info: DropInfo) -> DropProposal? {
        DropProposal(operation: .move)
    }

    func performDrop(info: DropInfo) -> Bool {
        dragging = nil
        return true
    }

    func dropExited(info: DropInfo) {}
}

// MARK: - Picking from “文件”

/// The document picker for 截图／图片: several pictures (copied by the
/// system), or one folder (read in place, its pictures copied).
struct ScreenshotDocumentPicker: UIViewControllerRepresentable {
    enum Mode {
        case pictures
        case folder
    }

    let mode: Mode
    let onResult: ([URL]) -> Void

    func makeUIViewController(context: Context) -> UIDocumentPickerViewController {
        let picker: UIDocumentPickerViewController
        switch mode {
        case .pictures:
            picker = UIDocumentPickerViewController(forOpeningContentTypes: [.image], asCopy: true)
            picker.allowsMultipleSelection = true
        case .folder:
            picker = UIDocumentPickerViewController(forOpeningContentTypes: [.folder])
            picker.allowsMultipleSelection = false
        }
        picker.shouldShowFileExtensions = true
        picker.delegate = context.coordinator
        return picker
    }

    func updateUIViewController(_ uiViewController: UIDocumentPickerViewController, context: Context) {
        context.coordinator.onResult = onResult
    }

    func makeCoordinator() -> Coordinator {
        Coordinator(onResult: onResult)
    }

    final class Coordinator: NSObject, UIDocumentPickerDelegate {
        var onResult: ([URL]) -> Void
        private var didFinish = false

        init(onResult: @escaping ([URL]) -> Void) {
            self.onResult = onResult
        }

        func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) {
            guard !didFinish else { return }
            didFinish = true
            onResult(urls)
        }

        func documentPickerWasCancelled(_ controller: UIDocumentPickerViewController) {
            guard !didFinish else { return }
            didFinish = true
            onResult([])
        }
    }
}

// MARK: - UI test (debug builds only)

#if DEBUG
/// The 截图成册 UI test (2.6.0): four phone screenshots drawn here (a status
/// bar whose clock changes, a bottom bar, and a page of balloons between) are
/// made into a vertical comic through the same writer the sheet uses, and
/// opened. With `--jerreader-comic-ui-test` every balloon reads as
/// `ComicPageTranslationUITest.reading`. Compiled out of Release builds.
@MainActor
enum ScreenshotComicUITest {
    static let argument = "--jerreader-screenshot-comic-ui-test"
    static let title = "截图漫画 UI 测试"
    static let pictureSize = CGSize(width: 750, height: 1_334)

    static var isActive: Bool {
        ProcessInfo.processInfo.arguments.contains(argument)
    }

    static var testsFailedWrite: Bool {
        let args = ProcessInfo.processInfo.arguments
        return args.contains("--jerreader-learning-ui-empty") && args.contains("--jerreader-missing-screenshot")
    }

    static func unsavedBatch() throws -> ScreenshotImportRequest {
        let urls = try (0 ..< 4).map { index in
            let url = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString + ".png")
            try drawPicture(index).write(to: url)
            return url
        }
        return ScreenshotImportRequest(source: .files(urls))
    }

    // Hand the writer a missing file without touching the sheet's source files.
    static func missingFile(_ picture: ScreenshotPreparedPicture) -> ScreenshotPreparedPicture {
        let original = picture.source
        let missing = ScreenshotSourcePicture(id: original.id, fileURL: original.fileURL.appendingPathExtension("missing"),
            fileName: original.fileName, selectionIndex: original.selectionIndex)
        return ScreenshotPreparedPicture(source: missing, signature: picture.signature,
            thumbnail: picture.thumbnail, captureTimeMillis: picture.captureTimeMillis)
    }

    static func importFixture(importer: EPUBImportService, context: ModelContext) async throws -> BookRecord {
        ScreenshotImportFiles.removeAll()
        var pictures: [ScreenshotPreparedPicture] = []
        for index in 0 ..< 4 {
            let folder = try ScreenshotImportFiles.makeFolder()
            let url = folder.appendingPathComponent(String(format: "IMG_%04ld.PNG", 100 + index))
            try drawPicture(index).write(to: url)
            let source = ScreenshotSourcePicture(fileURL: url, fileName: url.lastPathComponent, selectionIndex: index)
            let prepared = try await Task.detached(priority: .userInitiated) {
                try ScreenshotComicPipeline.prepare(source)
            }.value
            pictures.append(prepared)
        }
        let result = try await importer.writeScreenshotComic(
            pictures,
            webtoon: true,
            title: title,
            language: "ja",
            direction: .webtoon
        )
        ScreenshotImportFiles.removeAll()
        return try ScreenshotComicLibrary.insertNewBook(
            result,
            title: title,
            language: "ja",
            direction: .webtoon,
            in: context
        )
    }

    /// One screenshot: gray bars top and bottom (the clock block moves), and
    /// on white paper one large balloon of hollow glyph squares in the middle.
    private static func drawPicture(_ index: Int) -> Data {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        let size = pictureSize
        return UIGraphicsImageRenderer(size: size, format: format).pngData { context in
            let cg = context.cgContext
            cg.setFillColor(UIColor.white.cgColor)
            cg.fill(CGRect(origin: .zero, size: size))
            // The status bar: its clock changes from one screenshot to the next.
            cg.setFillColor(UIColor(white: 0.92, alpha: 1).cgColor)
            cg.fill(CGRect(x: 0, y: 0, width: size.width, height: 44))
            cg.setFillColor(UIColor.black.cgColor)
            cg.fill(CGRect(x: 30 + CGFloat(index) * 6, y: 14, width: 40, height: 16))
            // The reader's bottom bar.
            cg.setFillColor(UIColor(white: 0.85, alpha: 1).cgColor)
            cg.fill(CGRect(x: 0, y: size.height - 80, width: size.width, height: 80))
            // The page: a balloon of glyphs, placed a little differently each time.
            let shift = CGFloat(index) * 24
            cg.setStrokeColor(UIColor.black.cgColor)
            cg.setLineWidth(5)
            let balloon = CGRect(x: 150 + shift, y: 300, width: 420, height: 640)
            cg.strokeEllipse(in: balloon)
            for column in 0 ..< 2 {
                for row in 0 ..< 5 {
                    cg.stroke(CGRect(
                        x: balloon.midX + 8 - CGFloat(column) * 68,
                        y: balloon.minY + 180 + CGFloat(row) * 56,
                        width: 39,
                        height: 39
                    ))
                }
            }
            // A panel border along the sides, different on every screenshot.
            cg.setLineWidth(3)
            cg.stroke(CGRect(x: 20, y: 80 + CGFloat(index) * 10, width: size.width - 40, height: 1_100))
        }
    }
}
#endif

// Documents selected in Files and Photos are immutable. Only lossless working copies
// enter the confirmation list. Undo restores the entire list, including exclusions.
struct PaperBend: PageMap {
    let width, height, edge, gutter, spine: Double
    func point(_ u: Double, _ v: Double) -> Pt {
        let x = min(1, max(0, u)), y = min(1, max(0, v))
        let d = (x - spine) / 0.18
        let fold = exp(-d * d)
        let wave = edge * 4 * x * (1 - x) + gutter * fold
        let mappedX = x + gutter * 0.35 * d * fold * 4 * x * (1 - x)
        return Pt(width * mappedX, height * (y + wave * 4 * y * (1 - y)))
    }
}

struct PageDraft: Equatable, Sendable {
    struct Stroke: Equatable, Sendable {
        var path: [CGPoint]
        var width: Double
        var mode: Int
        var onSource: Bool
    }
    var light = 0.0, contrast = 1.0, edge = 0.0, gutter = 0.0, spine = 0.5
    var joint = 0.0, rise = 0.0, scale = 1.0, angle = 0.0
    var merge = false, swap = false, scan = false
    var strokes: [Stroke] = []

    func render(_ first: URL, next: URL?, preview: Bool, reviewed: Bool = false) async throws -> CGImage {
        func load(_ url: URL) throws -> CGImage {
            let raw = PhotoScanImageIO.loadCGImage(url, maxLong: preview ? 960 : 3600)
            guard let raw else { throw ScreenshotComicError.unreadablePicture("") }
            return raw
        }
        var raw = try load(first)
        let originalInk = strokes.filter { $0.onSource }
        if !originalInk.isEmpty {
            raw = try paint(raw, strokes: originalInk, light: 0, contrast: 1)
        }
        if scan || edge != 0 || gutter != 0 {
            var rgb = PhotoScanImageIO.rgbImage(from: raw)
            if scan && reviewed {
                // Keep the reviewed frame. Re-detecting a sheet with no desk
                // around it can crop the first or last line of text.
                var params = EnhanceParams()
                params.trimFraction = 0
                rgb = enhancePage(rgb, params: params).0
            } else if scan {
                var options = ScanOptions()
                options.splitSpreads = false
                options.orientationOverride = 0
                let result = await scanPhoto(rgb, options: options) { _ in [] }
                guard let page = result.pages.first else { throw ScreenshotComicError.unreadablePicture("") }
                rgb = page.image
            }
            if edge != 0 || gutter != 0 {
                let mesh = PaperBend(width: Double(rgb.width), height: Double(rgb.height), edge: edge, gutter: gutter, spine: spine)
                rgb = warpPage(rgb, map: mesh, outW: rgb.width, outH: rgb.height, sourceScale: 1)
            }
            guard let processed = PhotoScanImageIO.cgImage(page: rgb, gray: false) else { throw ScreenshotComicError.unreadablePicture("") }
            raw = processed
        }
        if merge, let next {
            var other = try load(next)
            if swap { Swift.swap(&raw, &other) }
            let h = raw.height, h2 = max(1, Int((Double(h) * scale).rounded()))
            let w2 = max(1, Int((Double(other.width) * Double(h2) / Double(other.height)).rounded()))
            let y = Int((rise * Double(h)).rounded())
            let overlap = Int((joint * Double(min(raw.width, w2))).rounded())
            let w = ReaderPracticeRules.joinedWidth(raw.width, w2, overlap: overlap)
            let height = max(h, h2 + y) - min(0, y)
            guard w > 0, w <= 16384, w * height <= 16_000_000 else { throw ScreenshotComicError.unreadablePicture("拼页尺寸过大") }
            let format = UIGraphicsImageRendererFormat()
            format.scale = 1; format.opaque = true
            let renderer = UIGraphicsImageRenderer(size: CGSize(width: w, height: height), format: format)
            let combined = renderer.image { renderer in
                let c = renderer.cgContext
                c.setFillColor(UIColor.white.cgColor); c.fill(CGRect(x: 0, y: 0, width: w, height: height))
                UIImage(cgImage: raw).draw(in: CGRect(x: 0, y: -min(0, y), width: raw.width, height: h))
                c.translateBy(x: CGFloat(w) - CGFloat(w2) / 2, y: CGFloat(max(0, y)) + CGFloat(h2) / 2)
                c.rotate(by: angle * .pi / 180)
                UIImage(cgImage: other).draw(in: CGRect(x: -CGFloat(w2)/2, y: -CGFloat(h2)/2, width: CGFloat(w2), height: CGFloat(h2)))
            }
            guard let joined = combined.cgImage else { throw ScreenshotComicError.unreadablePicture("") }
            raw = joined
        }
        try Task.checkCancellation()
        return try paint(raw, strokes: strokes.filter { !$0.onSource }, light: light, contrast: contrast)
    }

    private func paint(_ raw: CGImage, strokes: [Stroke], light: Double, contrast: Double) throws -> CGImage {
        if light == 0, contrast == 1, strokes.isEmpty { return raw }
        let w = raw.width, h = raw.height
        guard let original = ScreenshotComicPipeline.rgbaPixels(of: raw) else { throw ScreenshotComicError.unreadablePicture("") }
        var pixels = original
        if light != 0 || contrast != 1 {
            let offset = 128.0 + light * 255.0
            let lut: [UInt8] = (0...255).map { level in
                let adjusted = (Double(level) - 128.0) * contrast + offset
                return UInt8(clamping: Int(adjusted.rounded()))
            }
            for i in stride(from: 0, to: pixels.count, by: 4) {
                for c in 0...2 { pixels[i+c] = lut[Int(pixels[i+c])] }
            }
        }
        let base = pixels
        for stroke in strokes {
            let radius = max(1, Int(stroke.width * Double(min(w, h))))
            var prev: CGPoint?
            for point in stroke.path {
                let last = prev ?? point
                let steps = max(1, Int(ceil(hypot((last.x-point.x)*Double(w), (last.y-point.y)*Double(h)) / Double(radius))))
                for step in 1...steps {
                    let f = Double(step) / Double(steps)
                    let x = min(w-1, max(0, Int((last.x + (point.x-last.x)*f)*Double(w))))
                    let y = min(h-1, max(0, Int((last.y + (point.y-last.y)*f)*Double(h))))
                    let sample = (y*w + max(0, x-radius-2))*4
                    for j in max(0,y-radius)...min(h-1,y+radius) {
                        for i in max(0,x-radius)...min(w-1,x+radius) where (i-x)*(i-x)+(j-y)*(j-y) <= radius*radius {
                            let off = (j*w+i)*4
                            for k in 0...2 {
                                pixels[off+k] = stroke.mode == 2 ? base[off+k] : (stroke.mode == 1 ? base[sample+k] : 255)
                            }
                        }
                    }
                }
                prev = point
            }
        }
        guard let data = CGDataProvider(data: Data(pixels) as CFData),
              let result = CGImage(width: w, height: h, bitsPerComponent: 8, bitsPerPixel: 32, bytesPerRow: 4*w,
                                    space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGBitmapInfo(rawValue: CGImageAlphaInfo.noneSkipLast.rawValue),
                                    provider: data, decode: nil, shouldInterpolate: true, intent: .defaultIntent)
        else { throw ScreenshotComicError.unreadablePicture("") }
        return result
    }
}

private struct PageEditorSheet: View {
    let model: ScreenshotComicImportModel
    @Environment(\.dismiss) private var dismiss
    @State private var index = 0
    @State private var draft = PageDraft()
    @State private var sliderStart: PageDraft?
    @State private var past: [PageDraft] = []
    @State private var future: [PageDraft] = []
    @State private var picture: CGImage?
    @State private var comparing = false
    @State private var brush = 0
    @State private var width = 0.018
    @State private var path: [CGPoint] = []
    @State private var busy = false
    @State private var problem: String?
    @State private var version = UUID()
    private var hasNext: Bool { index+1 < model.entries.count }
    private func edit(_ f: (inout PageDraft) -> Void) {
        let old = draft
        f(&draft)
        guard old != draft else { return }
        past.append(old)
        future = []
        if past.count > 50 { past.removeFirst() }
    }
    private func slider(_ label: String, _ key: WritableKeyPath<PageDraft, Double>, _ bounds: ClosedRange<Double>) -> some View {
        HStack {
            Text(label)
            Slider(value: Binding(get: { draft[keyPath: key] }, set: { draft[keyPath: key] = $0 }), in: bounds,
                   onEditingChanged: { active in
                       if active { sliderStart = draft }
                       else {
                           defer { sliderStart = nil }
                           guard let old = sliderStart, old != draft else { return }
                           past.append(old)
                           future = []
                           if past.count > 50 { past.removeFirst() }
                       }
                   }).accessibilityLabel(label)
            Text(String(format: "%.2f", draft[keyPath: key])).monospacedDigit()
        }
    }
    private func select(_ i: Int) {
        index = i; draft = PageDraft(); past = []; future = []; problem = nil; picture = nil; comparing = false; version = UUID()
    }
    var body: some View {
        NavigationStack {
            VStack {
                HStack {
                    Button("上一页") { select(index-1) }.disabled(index == 0)
                    Spacer()
                    Text("\(index+1) / \(model.entries.count)")
                    Spacer()
                    Button("下一页") { select(index+1) }.disabled(!hasNext)
                }
                canvas.frame(maxHeight: 340)
                HStack {
                    Button("撤销") { future.append(draft); draft = past.removeLast() }.disabled(past.isEmpty)
                    Button("重做") { past.append(draft); draft = future.removeLast() }.disabled(future.isEmpty)
                    Spacer()
                    Button(comparing ? "看效果" : "看原图") { comparing.toggle() }
                }
                if let problem { Text(problem).foregroundStyle(JerreaderTheme.vermilion).font(.caption) }
                ScrollView {
                    controls
                        .padding(.trailing, 14)
                        .padding(.vertical, 4)
                }.accessibilityIdentifier("page-controls")
            }.padding().disabled(busy).overlay { if busy { ProgressView("正在处理副本…") } }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(JerreaderTheme.canvas)
            .navigationTitle("编辑页面").navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() }.disabled(busy) }
                ToolbarItem(placement: .confirmationAction) { Button("应用") { apply(all: false) }.disabled(busy) }
            }
        }.interactiveDismissDisabled(busy)
        .onChange(of: draft) { _, _ in version = UUID() }
        .onChange(of: comparing) { _, _ in version = UUID() }
        .task(id: version) {
            let request = version
            let first = model.entries[index].picture.source.fileURL
            let second = hasNext ? model.entries[index+1].picture.source.fileURL : nil
            let recipe = comparing ? PageDraft() : draft
            do {
                try await Task.sleep(for: .milliseconds(110))
                let image = try await recipe.render(first, next: second, preview: true, reviewed: model.comicSource == .photo)
                if request == version, !Task.isCancelled { picture = image; problem = nil }
            } catch { if !Task.isCancelled { problem = error.localizedDescription } }
        }
    }
    @ViewBuilder private var canvas: some View {
        if let picture {
            Image(decorative: picture, scale: 1).resizable().scaledToFit()
                .overlay {
                    GeometryReader { g in
                        Color.clear.contentShape(Rectangle()).gesture(DragGesture(minimumDistance: 0)
                            .onChanged { v in
                                guard !comparing, g.size.width > 0, g.size.height > 0 else { return }
                                path.append(CGPoint(x: min(1,max(0,v.location.x/g.size.width)), y: min(1,max(0,v.location.y/g.size.height))))
                            }.onEnded { _ in
                                if !path.isEmpty {
                                    let onSource = !draft.merge && !draft.scan && draft.edge == 0 && draft.gutter == 0
                                    edit { $0.strokes.append(.init(path: path, width: width, mode: brush, onSource: onSource)) }
                                    path = []
                                }
                            })
                        if let p = path.last {
                            Circle().stroke(.orange, lineWidth: 2).frame(width: width*2*min(g.size.width,g.size.height))
                                .position(x: p.x*g.size.width, y: p.y*g.size.height).allowsHitTesting(false)
                        }
                    }
                }
        } else { ProgressView() }
    }
    @ViewBuilder private var controls: some View {
        VStack(alignment: .leading, spacing: 12) {
            Picker("画笔", selection: $brush) {
                Text("消除").tag(0); Text("邻色").tag(1); Text("恢复").tag(2)
            }.pickerStyle(.segmented)
            HStack { Text("笔宽"); Slider(value: $width, in: 0.003...0.08).accessibilityLabel("笔宽") }
            slider("亮度", \.light, -0.4...0.4)
            slider("对比度", \.contrast, 0.5...1.8)
            Toggle("扫描处理", isOn: Binding(get: { draft.scan }, set: { v in edit { $0.scan = v } }))
            Button("对全部收入页应用扫描和明暗") { apply(all: true) }
            DisclosureGroup("曲面展平") {
                slider("纸边", \.edge, -0.09...0.09)
                slider("书沟", \.gutter, -0.09...0.09)
                slider("书脊位置", \.spine, 0...1)
            }
            if hasNext {
                Toggle("和下一页拼合", isOn: Binding(get: { draft.merge }, set: { v in edit { $0.merge = v } }))
                if draft.merge {
                    Button("交换左右") { edit { $0.swap.toggle() } }
                    slider("重叠 / 留缝", \.joint, -0.2...0.4)
                    slider("上下对齐", \.rise, -0.25...0.25)
                    slider("右页缩放", \.scale, 0.75...1.25)
                    slider("右页角度", \.angle, -6...6)
                }
            }
            if model.halves[model.entries[index].id] != nil {
                Button("拆回两页") { model.split(index); dismiss() }
            }
            Button("重置调整") { edit { $0 = PageDraft() } }
        }
    }
    private func apply(all: Bool) {
        busy = true
        let rows = model.entries
        let location = index
        var recipe = draft
        if all {
            recipe = PageDraft(light: draft.light, contrast: draft.contrast, scan: draft.scan)
        }
        Task {
            defer { busy = false }
            do {
                var updated = rows
                var pairs = model.halves
                var staged: [URL] = []
                defer { for folder in staged { try? FileManager.default.removeItem(at: folder) } }
                for i in rows.indices where (all ? rows[i].included : i == location) {
                    let source = rows[i].picture.source
                    let next = recipe.merge && i+1 < rows.count ? rows[i+1].picture.source.fileURL : nil
                    let image = try await recipe.render(source.fileURL, next: next, preview: false, reviewed: model.comicSource == .photo)
                    let folder = try ScreenshotImportFiles.makeFolder()
                    staged.append(folder)
                    let temp = folder.appendingPathComponent("edit.png")
                    let prepared = try await Task.detached(priority: .userInitiated) {
                        guard PhotoScanImageIO.writePNG(image, to: temp) else { throw ScreenshotComicError.unreadablePicture("") }
                        return try ScreenshotComicPipeline.prepare(ScreenshotSourcePicture(fileURL: temp, fileName: source.fileName,
                            selectionIndex: source.selectionIndex, captureTimeMillis: source.captureTimeMillis))
                    }.value
                    let full = ScreenshotBox.full(width: prepared.pixelWidth, height: prepared.pixelHeight)
                    updated[i] = .init(picture: prepared, included: rows[i].included, flag: .none, box: full, stripBox: full)
                    if let halves = model.halves[rows[i].id] {
                        pairs[updated[i].id] = halves
                    }
                }
                if recipe.merge && location+1 < rows.count {
                    pairs[updated[location].id] = [rows[location], rows[location+1]]
                    updated.remove(at: location+1)
                }
                try Task.checkCancellation()
                model.halves = pairs
                model.commitEdit(updated)
                staged.removeAll()
                dismiss()
            } catch { problem = "编辑未保存。" + error.localizedDescription }
        }
    }
}
