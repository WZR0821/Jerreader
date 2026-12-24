// Jerreader 2.10.0 拍照导入：一次导入的会话（校对页持有）。
//
// 流程（R5 共用设计第 1 节）：
// 1. 加入照片：拷进应用临时目录 → 读拍摄时间和焦距 → 缩到长边 ≤ 3200 → 找页面框、估页面长宽比；
// 2. 这一轮全部过完第 1 步后取批内长宽比（中位数）；
// 3. 逐张跑处理链（核心 scanPhoto），输出页存无损 PNG、缩略图存 JPEG；
// 4. 批内方向回填：“完全没证据”的照片按批内多数方向整张重跑，标“方向存疑”；
// 5. 云端建议框（`quadSuggester` 有值时）：只给拿不准的单页照片，结果存 aiQuad，不自动采用。
// 后来再加照片（继续拍、再选）只跑新照片，长宽比用全部估计重算，已处理的页不重跑。
// 一次只处理一张，处理完释放；所有活排成一条队，一个接一个。
//
// 接口（两端同名）：addPhotos / rescan / rotate / delete / uprightPhoto / orderedOutputFiles / discard。

import Combine
import CoreGraphics
import Foundation

@MainActor
final class PhotoScanSession: ObservableObject {
    @Published private(set) var photos: [PhotoScanPhoto] = []
    /// 校对页的卡片，已按拍摄时间（同时间按选取顺序）排好；切成两页的照片按核心给的顺序（日漫右页在前）。
    @Published private(set) var pages: [PhotoScanPage] = []
    /// 正在处理时有值（“已处理 3/31”加进度条）；空闲为 nil。
    @Published private(set) var pendingPhotoCount = 0
    @Published private(set) var progress: PhotoScanProgress?
    /// A staged original only. It is never a scanned page or a selectable result.
    @Published private(set) var analysisPreview: URL?
    /// 队里还有活（加入、重做、转向）。
    @Published private(set) var isBusy = false
    /// 读不了、拷不了、核心没出页的照片张数（界面可以提一句）。
    @Published private(set) var failedPhotoCount = 0

    /// 云端看图辅助。设置里“云端看图辅助”打开且用户确认过说明时由界面赋值；nil 就不发任何东西。
    var quadSuggester: PhotoScanQuadSuggesting?

    let batchId = UUID()
    /// 本批的临时目录：photo-scan/<批次 id>/，里面 src/ 放原照片副本，pages/ 放输出页和缩略图。
    let directory: URL
    /// 批内页面长宽比（宽/高）；不到 3 张有估计时为 nil。
    private(set) var batchAspect: Double?

    private let engine: PhotoScanEngine
    private var orientationRecords: [UUID: OrientationRecord] = [:]
    private var pickCounter = 0
    private var stemCounter = 0
    private var tail: Task<Void, Never>?
    private var pendingJobs = 0
    private var discarded = false

    private struct OrientationRecord {
        var quarters: Int
        var confident: Bool
        var scores: [Double?]
    }

    init(recognizer: PhotoScanTextRecognizing = PhotoScanVisionRecognizer(),
         model: PhotoScanFlattenModeling?, deepFlatten: Bool, baseDirectory: URL? = nil) {
        engine = PhotoScanEngine(recognizer: recognizer, model: model, deepFlatten: deepFlatten)
        let base = baseDirectory ?? Self.defaultBaseDirectory
        directory = base.appendingPathComponent(batchId.uuidString, isDirectory: true)
    }

    /// 应用里用的会话：识字用 Vision；“本机模型展平”开着才用内置模型，模型在第一次用到时才在后台加载
    /// （创建会话在主线程，不碰 Core ML；加载失败这一张就退回本地展平）。
    static func makeDefault(deepFlatten: Bool) -> PhotoScanSession {
        PhotoScanSession(model: deepFlatten ? PhotoScanFlattenModel.lazyBundled() : nil, deepFlatten: deepFlatten)
    }

    nonisolated static var defaultBaseDirectory: URL {
        FileManager.default.temporaryDirectory.appendingPathComponent("photo-scan", isDirectory: true)
    }

    /// 清掉上次没收拾的批次（草稿不跨启动保存）。启动时调一次。
    nonisolated static func purgeStaleBatches(olderThan age: TimeInterval = 6 * 3600, baseDirectory: URL? = nil) {
        let base = baseDirectory ?? defaultBaseDirectory
        let fm = FileManager.default
        guard let items = try? fm.contentsOfDirectory(at: base, includingPropertiesForKeys: [.contentModificationDateKey]) else { return }
        for url in items {
            let date = (try? url.resourceValues(forKeys: [.contentModificationDateKey]))?.contentModificationDate ?? .distantPast
            if Date().timeIntervalSince(date) > age { try? fm.removeItem(at: url) }
        }
    }

    // MARK: - 查询

    func page(_ id: UUID) -> PhotoScanPage? { pages.first { $0.id == id } }
    func photo(_ id: UUID) -> PhotoScanPhoto? { photos.first { $0.id == id } }
    func photo(ofPage id: UUID) -> PhotoScanPhoto? { page(id).flatMap { photo($0.photoId) } }
    /// 要用户看一眼的页数（“有 N 页建议调整边框或重拍”）。
    var attentionCount: Int { pages.filter { $0.needsAttention && !$0.isProcessing }.count }
    /// “继续”能不能点：不在处理、至少一页。
    var canContinue: Bool { !isBusy && pages.contains { !$0.isProcessing } }

    /// 按顺序的输出页文件（无损 PNG），进成册流程用。
    func orderedOutputFiles() -> [URL] { pages.filter { !$0.isProcessing }.map(\.outputFile) }

    /// 等队里的活做完（测试和成册前用）。
    func waitUntilIdle() async {
        while let t = tail {
            await t.value
            if tail == nil || pendingJobs == 0 { break }
        }
    }

    // MARK: - 加入照片

    /// 加入照片（相册多选或相机拍的）。照片先拷进临时目录（所以相册给的临时文件可以马上被系统收回），
    /// 其余在后台排队处理。返回接收的张数（一次最多 `PhotoScanBatch.maxPhotos`）。
    @discardableResult
    func addPhotos(_ urls: [URL]) -> Int {
        guard !discarded else { return 0 }
        let fm = FileManager.default
        let srcDir = directory.appendingPathComponent("src", isDirectory: true)
        try? fm.createDirectory(at: srcDir, withIntermediateDirectories: true)
        var items: [(id: UUID, url: URL, pick: Int)] = []
        let remaining = max(0, PhotoScanBatch.maxPhotos - photos.count - pendingPhotoCount)
        for url in urls.prefix(remaining) {
            pickCounter += 1
            let ext = url.pathExtension.isEmpty ? "jpg" : url.pathExtension.lowercased()
            let copy = srcDir.appendingPathComponent(String(format: "%04d.%@", pickCounter, ext))
            do { try fm.copyItem(at: url, to: copy) } catch { failedPhotoCount += 1; continue }
            items.append((UUID(), copy, pickCounter))
        }
        if items.isEmpty { return 0 }
        pendingPhotoCount += items.count
        enqueue { await self.process(items) }
        return items.count
    }

    private func process(_ items: [(id: UUID, url: URL, pick: Int)]) async {
        guard !discarded else { return }
        var progress = PhotoScanProgress(phase: .analyzing, processed: 0, total: items.count, unitsDone: 0, unitsTotal: 2 * items.count)
        self.progress = progress
        if pages.isEmpty { analysisPreview = items.first?.url }
        #if DEBUG && targetEnvironment(simulator)
        // Let the UI runner observe the real thumbnail before analysis adds the first page.
        if ProcessInfo.processInfo.arguments.contains("--jerreader-learning-ui-fixture"),
           ProcessInfo.processInfo.environment["JERREADER_U6_HOLD"] == "preview" {
            try? await Task.sleep(for: .seconds(9))
        }
        #endif
        // 第 1 步：读图、找框、估长宽比
        var added: [PhotoScanPhoto] = []
        for item in items {
            guard !discarded else { return }
#if DEBUG
            let analyzeStart = ProcessInfo.processInfo.systemUptime
            defer { traceStep("analyze", pick: item.pick, since: analyzeStart) }
#endif
            if let p = await engine.analyze(id: item.id, url: item.url, pickIndex: item.pick) {
                added.append(p)
            } else {
                if analysisPreview == item.url {
                    analysisPreview = items.first { $0.pick > item.pick }?.url
                }
                failedPhotoCount += 1
                try? FileManager.default.removeItem(at: item.url)
            }
            progress.unitsDone += 1
            self.progress = progress
        }
        guard !discarded else { return }
        progress.processed = items.count - added.count
        progress.unitsDone = items.count + progress.processed
        self.progress = progress
        // 第 2 步：把新照片和占位页放进去，按拍摄时间排好；批内长宽比取全部估计的中位数
        pendingPhotoCount = max(0, pendingPhotoCount - items.count)
        photos.append(contentsOf: added)
        photos = PhotoScanBatch.order(photos) { PhotoScanOrderKey(captureTime: $0.captureTime, pickIndex: $0.pickIndex) }
        batchAspect = PhotoScanBatch.batchAspect(photos.map(\.aspectEstimate))
        for p in added { pages.append(placeholder(for: p)) }
        resortPages()
        // 第 3 步：逐张处理（按排好的顺序）
        analysisPreview = nil
        progress.phase = .scanning
        self.progress = progress
        let pagesDir = directory.appendingPathComponent("pages", isDirectory: true)
        let ordered = photos.filter { p in added.contains { $0.id == p.id } }
        for photo in ordered {
            guard !discarded else { return }
#if DEBUG
            let scanStart = ProcessInfo.processInfo.systemUptime
            defer { traceStep("scan", pick: photo.pickIndex, since: scanStart) }
#endif
            // Use the votes already known only for a page with no OCR evidence.
            // The final batch vote below still corrects an early or changed majority.
            let votesSoFar = photos.compactMap { orientationRecords[$0.id] }
                .map { (quarters: $0.quarters, confident: $0.confident) }
            let fallback = PhotoScanBatch.majorityOrientation(votes: votesSoFar) ?? 0
            let out = await engine.scan(photo: photo, request: .auto(fallback: fallback, orientationOverride: nil),
                                        aspect: batchAspect, dir: pagesDir, stem: nextStem())
            guard !discarded else { return }
            if let out {
                orientationRecords[photo.id] = OrientationRecord(quarters: out.orientation, confident: out.orientationConfident, scores: out.orientationScores)
                install(out, for: photo, doubtful: out.orientationUnsure)
            } else {
                failedPhotoCount += 1
                removePhoto(photo.id)
            }
            progress.processed += 1
            progress.unitsDone += 1
            self.progress = progress
        }
        // 第 4 步：批内方向回填
        let votes = photos.compactMap { orientationRecords[$0.id] }.map { (quarters: $0.quarters, confident: $0.confident) }
        if let majority = PhotoScanBatch.majorityOrientation(votes: votes) {
            for photo in ordered {
                guard !discarded else { return }
                guard let rec = orientationRecords[photo.id],
                      PhotoScanBatch.needsOrientationFallback(confident: rec.confident, scores: rec.scores, predicted: rec.quarters, majority: majority)
                else { continue }
#if DEBUG
                let fallbackStart = ProcessInfo.processInfo.systemUptime
                defer { traceStep("fallback", pick: photo.pickIndex, since: fallbackStart) }
#endif
                progress.phase = .checkingOrientation
                self.progress = progress
                setProcessing(photoId: photo.id, true)
                let out = await engine.scan(photo: photo, request: .auto(fallback: majority, orientationOverride: majority),
                                            aspect: batchAspect, dir: pagesDir, stem: nextStem())
                guard !discarded else { return }
                if let out {
                    orientationRecords[photo.id] = OrientationRecord(quarters: majority, confident: false, scores: rec.scores)
                    install(out, for: photo, doubtful: true)
                } else {
                    setProcessing(photoId: photo.id, false)
                }
            }
        }
        // 第 5 步：云端建议框
        if quadSuggester != nil {
            progress.phase = .suggesting
            self.progress = progress
            await suggestQuads(for: ordered.map(\.id))
        }
    }

    // MARK: - 调框重做、转向、删除

    /// 用户在调框页点“完成”：按新框和方向重做这一页（卡片转圈），只换这一页。
    /// `quad` 是照片坐标、照片方位的框；`orientation` 是页面要顺时针转几个 90°（调框页摆正用的那个）。
    /// 切成两页的照片里调过的那页独立成一张单页（不再切）。
    func rescan(pageId: UUID, quad: Quad, orientation: Int) {
        guard let i = pages.firstIndex(where: { $0.id == pageId }), !pages[i].isProcessing,
              let photo = photo(pages[i].photoId) else { return }
        pages[i].isProcessing = true
        let orient = ((orientation % 4) + 4) % 4
        enqueue {
            let dir = self.directory.appendingPathComponent("pages", isDirectory: true)
            let out = await self.engine.scan(photo: photo, request: .manual(quad: quad, orientation: orient),
                                             aspect: self.batchAspect, dir: dir, stem: self.nextStem())
            guard !self.discarded else { return }
            guard let idx = self.pages.firstIndex(where: { $0.id == pageId }) else {
                if let out { self.removeFiles(out.pages) }
                return
            }
            guard let out, let first = out.pages.first else {
                self.pages[idx].isProcessing = false
                return
            }
            self.removeFiles(of: self.pages[idx])
            out.pages.dropFirst().forEach { self.removeFiles([$0]) }
            var p = self.pages[idx]
            p.userQuad = quad
            p.orientation = orient
            p.rotationSteps = 0
            p.orientationDoubtful = false
            // 框是用户定的：找边的原因、没拍全、背景接近、方向存疑都不再算，只剩糊、暗、反光、手指提示。
            p.hints = PhotoScanBatch.hints(quality: out.qualityHints, reasons: [], suggestAdjust: false, orientationDoubtful: false, userAdjusted: true)
            p.needsAttention = PhotoScanBatch.needsAttention(suggestAdjust: false, hints: p.hints, orientationDoubtful: false)
            p.outputFile = first.outputURL
            p.thumbnailFile = first.thumbnailURL
            p.outputWidth = first.width
            p.outputHeight = first.height
            p.isGray = first.isGray
            p.deep = out.deep
            p.isProcessing = false
            self.pages[idx] = p
        }
    }

    /// 转 90°（顺时针）：直接旋转输出页和缩略图，rotationSteps + 1。
    func rotate(pageId: UUID) {
        guard let i = pages.firstIndex(where: { $0.id == pageId }), !pages[i].isProcessing else { return }
        pages[i].isProcessing = true
        let source = pages[i].outputFile
        enqueue {
            let dir = self.directory.appendingPathComponent("pages", isDirectory: true)
            let r = await self.engine.rotate(output: source, newStem: self.nextStem() + "-r", dir: dir)
            guard !self.discarded, let idx = self.pages.firstIndex(where: { $0.id == pageId }) else {
                if let r { try? FileManager.default.removeItem(at: r.output); try? FileManager.default.removeItem(at: r.thumbnail) }
                return
            }
            if let r {
                self.removeFiles(of: self.pages[idx])
                self.pages[idx].outputFile = r.output
                self.pages[idx].thumbnailFile = r.thumbnail
                self.pages[idx].outputWidth = r.width
                self.pages[idx].outputHeight = r.height
                self.pages[idx].rotationSteps = PhotoScanBatch.nextRotation(self.pages[idx].rotationSteps)
            }
            self.pages[idx].isProcessing = false
        }
    }

    /// 删除一页（删文件；这张照片没有页了就连原照片副本一起删）。
    func delete(pageId: UUID) {
        guard let i = pages.firstIndex(where: { $0.id == pageId }), !pages[i].isProcessing else { return }
        let gone = pages.remove(at: i)
        removeFiles(of: gone)
        if !pages.contains(where: { $0.photoId == gone.photoId }) { removePhoto(gone.photoId) }
    }

    /// 摆正的照片（调框页用）：按 `quarters`（默认这页的当前方向）转正，长边缩到 ≤ maxLong，附带坐标换算。
    func uprightPhoto(pageId: UUID, maxLong: Int = 2400) async -> PhotoScanUprightPhoto? {
        guard let p = page(pageId), let photo = photo(p.photoId) else { return nil }
        return await uprightPhoto(photoId: photo.id, quarters: p.effectiveOrientation, maxLong: maxLong)
    }

    func uprightPhoto(photoId: UUID, quarters: Int, maxLong: Int = 2400) async -> PhotoScanUprightPhoto? {
        guard let photo = photo(photoId), let image = await engine.uprightImage(photo: photo, quarters: quarters, maxLong: maxLong) else { return nil }
        return PhotoScanUprightPhoto(image: image, photoWidth: Double(photo.width), photoHeight: Double(photo.height),
                                     quarters: ((quarters % 4) + 4) % 4)
    }

    /// 云端建议框（I2 的建议器返回后由会话核对、换算）存到这页；不合格的丢弃。
    func setAIQuad(pageId: UUID, quad: Quad?) {
        if let i = pages.firstIndex(where: { $0.id == pageId }) { pages[i].aiQuad = quad }
    }

    /// 放弃这批：清空、整个临时目录删除（队里的活跑完后）。成册写完后也调它。
    func discard() {
        discarded = true
        analysisPreview = nil
        pendingPhotoCount = 0
        pages = []
        photos = []
        progress = nil
        let dir = directory
        let t = tail
        Task.detached {
            await t?.value
            try? FileManager.default.removeItem(at: dir)
        }
    }

    // MARK: - 内部

    private func enqueue(_ work: @escaping @MainActor () async -> Void) {
        let previous = tail
        pendingJobs += 1
        isBusy = true
        tail = Task { @MainActor in
            await previous?.value
            if !self.discarded { await work() }
            self.pendingJobs -= 1
            if self.pendingJobs == 0 {
                self.isBusy = false
                self.progress = nil
                self.tail = nil
            }
        }
    }

#if DEBUG
    // Keep photo names, contents and paths out of test logs.
    private func traceStep(_ step: String, pick: Int, since: TimeInterval) {
        guard ProcessInfo.processInfo.environment["JERREADER_PHOTO_IMPORT_DIR"] != nil else { return }
        let seconds = ProcessInfo.processInfo.systemUptime - since
        let id = photos.first(where: { $0.pickIndex == pick })?.id
        let output = pages.enumerated().filter { $0.element.photoId == id }
            .map { "\($0.offset + 1)/\($0.element.effectiveOrientation)/\($0.element.needsAttention ? 1 : 0)" }
        NSLog("ScanTiming pick=%d step=%@ seconds=%.5f pages=%@", pick, step, seconds, output.joined(separator: ","))
    }
#endif

    private func nextStem() -> String {
        stemCounter += 1
        return String(format: "pg%04d", stemCounter)
    }

    private func placeholder(for photo: PhotoScanPhoto) -> PhotoScanPage {
        let none = directory.appendingPathComponent("pages/pending-\(photo.id.uuidString).png")
        return PhotoScanPage(id: UUID(), photoId: photo.id, indexInPhoto: 0, autoQuad: photo.autoGuess.quad, userQuad: nil, aiQuad: nil,
                             orientation: 0, rotationSteps: 0, orientationDoubtful: false, hints: [], needsAttention: false,
                             outputFile: none, thumbnailFile: none, outputWidth: 0, outputHeight: 0, isGray: false, deep: false,
                             isProcessing: true)
    }

    /// 页按（照片在 `photos` 里的位置，页在照片里的序号）排。
    private func resortPages() {
        let position = Dictionary(uniqueKeysWithValues: photos.enumerated().map { ($1.id, $0) })
        pages.sort { a, b in
            let pa = position[a.photoId] ?? Int.max, pb = position[b.photoId] ?? Int.max
            return pa != pb ? pa < pb : a.indexInPhoto < b.indexInPhoto
        }
    }

    private func setProcessing(photoId: UUID, _ on: Bool) {
        for i in pages.indices where pages[i].photoId == photoId { pages[i].isProcessing = on }
    }

    /// 把一张照片的处理结果装成它的页（替换占位页或旧页，位置不变；序号相同的页保留 id，界面不闪）。
    private func install(_ out: PhotoScanEngine.ScanOutput, for photo: PhotoScanPhoto, doubtful: Bool) {
        let old = pages.filter { $0.photoId == photo.id }
        let at = pages.firstIndex { $0.photoId == photo.id } ?? pages.count
        pages.removeAll { $0.photoId == photo.id }
        let single = out.pages.count == 1
        let hints = PhotoScanBatch.hints(quality: out.qualityHints, reasons: photo.autoGuess.reasons,
                                         suggestAdjust: photo.autoGuess.suggestAdjust, orientationDoubtful: doubtful)
        let attention = PhotoScanBatch.needsAttention(suggestAdjust: photo.autoGuess.suggestAdjust, hints: hints, orientationDoubtful: doubtful)
        var made: [PhotoScanPage] = []
        for (k, po) in out.pages.enumerated() {
            let previous = old.first { $0.indexInPhoto == k }
            made.append(PhotoScanPage(
                id: previous?.id ?? UUID(), photoId: photo.id, indexInPhoto: k,
                autoQuad: single ? photo.autoGuess.quad : po.mappedQuad, userQuad: nil, aiQuad: previous?.aiQuad,
                orientation: out.orientation, rotationSteps: 0, orientationDoubtful: doubtful, hints: hints, needsAttention: attention,
                outputFile: po.outputURL, thumbnailFile: po.thumbnailURL, outputWidth: po.width, outputHeight: po.height,
                isGray: po.isGray, deep: out.deep, isProcessing: false))
        }
        pages.insert(contentsOf: made, at: min(at, pages.count))
        for p in old { removeFiles(of: p) }
    }

    private func removePhoto(_ id: UUID) {
        if let photo = photo(id) { try? FileManager.default.removeItem(at: photo.fileURL) }
        photos.removeAll { $0.id == id }
        for p in pages where p.photoId == id { removeFiles(of: p) }
        pages.removeAll { $0.photoId == id }
        orientationRecords[id] = nil
    }

    private func removeFiles(of page: PhotoScanPage) {
        try? FileManager.default.removeItem(at: page.outputFile)
        try? FileManager.default.removeItem(at: page.thumbnailFile)
    }

    private func removeFiles(_ outputs: [PhotoScanEngine.PageOutput]) {
        for o in outputs {
            try? FileManager.default.removeItem(at: o.outputURL)
            try? FileManager.default.removeItem(at: o.thumbnailURL)
        }
    }

    /// 云端建议框：只给拿不准的单页照片（一张照片一次，同时只一个请求）。
    private func suggestQuads(for photoIds: [UUID]) async {
        guard let suggester = quadSuggester else { return }
        for pid in photoIds {
            guard !discarded else { return }
            let mine = pages.filter { $0.photoId == pid }
            guard mine.count == 1, let page = mine.first, page.needsAttention, !page.isProcessing,
                  page.userQuad == nil, page.aiQuad == nil,
                  let upright = await uprightPhoto(photoId: pid, quarters: page.effectiveOrientation, maxLong: 1024),
                  let jpeg = PhotoScanImageIO.jpegData(upright.image, quality: 0.8) else { continue }
            let w = upright.image.width, h = upright.image.height
            guard let raw = await suggester.suggestQuad(jpeg: jpeg, imageWidth: w, imageHeight: h),
                  let ok = PhotoScanBatch.validatedAIQuad(raw.map { Pt(Double($0.x), Double($0.y)) }, imageWidth: Double(w), imageHeight: Double(h))
            else {
                if !discarded, let i = pages.firstIndex(where: { $0.id == page.id }),
                   !pages[i].isProcessing, pages[i].userQuad == nil, pages[i].aiQuad == nil,
                   pages[i].effectiveOrientation == page.effectiveOrientation {
                    pages[i].hints.insert(page.initialQuad == nil ? "未找到可靠边框，请手动调整。" : "未取得有效建议，已保留原框。", at: 0)
                }
                continue
            }
            guard !discarded, let live = self.page(page.id), live.userQuad == nil, live.aiQuad == nil, !live.isProcessing,
                  live.effectiveOrientation == page.effectiveOrientation else { continue }
            let sx = upright.displaySize.width / Double(w), sy = upright.displaySize.height / Double(h)
            let photoQuad = upright.photoQuad(fromDisplayCorners: ok.corners.map { CGPoint(x: $0.x * sx, y: $0.y * sy) })
            setAIQuad(pageId: page.id, quad: photoQuad)
        }
    }
}
