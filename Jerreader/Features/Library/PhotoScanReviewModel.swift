import Combine
import ImageIO
import PhotosUI
import SwiftUI
import UIKit

// 校对页的状态：把 PhotoScanSession（I1，核心处理和临时文件）的页变成界面用的卡片，
// 缩略图在后台读，调框页要的“摆正的照片和三个框”也在这里备好。
// 框在调框页里一律是摆正照片的归一化坐标（0–1），这里和 session 的照片像素坐标互相换算。

/// What the 调整边框 page opens with.
struct PhotoScanFrameInput: Identifiable {
    let id = UUID()
    let pageID: UUID
    let image: UIImage
    /// 左上、右上、右下、左下，摆正照片里的 0–1。
    let initialQuad: [CGPoint]
    let autoQuad: [CGPoint]
    let aiQuad: [CGPoint]?
    let alternateQuad: [CGPoint]?
    let hint: String?
}

@MainActor
final class PhotoScanReviewModel: ObservableObject {
    struct Card: Identifiable {
        let id: UUID
        /// 1 first: what the identifiers and the badge say.
        let number: Int
        let thumbnail: UIImage?
        let hint: String
        let needsAttention: Bool
        let isProcessing: Bool
    }

    let session: PhotoScanSession
    @Published private(set) var cards: [Card] = []
    /// A line under the progress (the batch is full, …).
    @Published var notice: String?
    /// Pictures the photo picker could not hand over (counted with the session's own unreadable ones).
    @Published private(set) var unreadableFromPicker = 0
    /// How many picks are being copied out of the photo library right now (the page says “正在读取照片…”).
    @Published private(set) var readingCount = 0

    private var thumbnails: [URL: UIImage] = [:]
    private var visibleCards: Set<UUID> = []
    private var loadingThumbnails: Set<URL> = []
    private var observation: AnyCancellable?
    /// What the open 调整边框 page was made from (to turn its frame back).
    private var uprightForFrame: PhotoScanUprightPhoto?
    private var finished = false

    /// Batches an earlier run left behind (草稿不跨启动保存) are cleared once per launch.
    private static var didPurge = false

    init(session: PhotoScanSession? = nil) {
        if !Self.didPurge {
            Self.didPurge = true
            PhotoScanSession.purgeStaleBatches()
        }
        let made = session ?? PhotoScanSession.makeDefault(deepFlatten: PhotoScanSettings.localModelFlatten())
        self.session = made
        observation = made.objectWillChange.sink { [weak self] _ in
            // The progress and the busy flag are read from the session in the
            // view, so any change of it redraws; the cards are rebuilt once
            // the new state is there (willChange comes before it).
            self?.objectWillChange.send()
            Task { @MainActor [weak self] in self?.refresh() }
        }
    }

    // MARK: Read

    var isProcessing: Bool { session.isBusy }
    var progress: PhotoScanProgress? { session.progress }
    var analysisPreview: UIImage? { session.analysisPreview.flatMap { thumbnails[$0] } }
    var attentionCount: Int { session.attentionCount }
    /// Photos taken into the batch so far (those still being read count too).
    var photoCount: Int { session.photos.count + session.pendingPhotoCount }

    /// 云端看图辅助: only when the switch is on and its notice was confirmed,
    /// and a vision model is set up. The suggestions come back as 调整边框's
    /// “AI 建议” button; nothing is taken on its own.
    func useCloudAssistIfOn() {
#if DEBUG
        if PhotoScanDebugHook.folder != nil {
            session.quadSuggester = nil
            return
        }
#endif
        guard PhotoScanSettings.cloudAssistEnabled(),
              let configuration = TranslationSettingsStore().aiFeatureConfiguration,
              PhotoScanCloudAssist.canSendPictures(configuration)
        else {
            session.quadSuggester = nil
            return
        }
        session.quadSuggester = PhotoScanReviewSuggester(assist: PhotoScanCloudAssist(
            configuration: configuration,
            usageRecord: { usage in
                // 每 send 记一次，功能“拍照辅助”；记法同 ComicVisionAIService。
                let record: AIUsageRecord
                if usage.refused {
                    record = AIUsageRecord.refused(feature: .photoAssist, providerID: configuration.usageProviderID,
                                                   model: configuration.model)
                } else {
                    record = AIUsageRecord.make(
                        feature: .photoAssist,
                        providerID: configuration.usageProviderID,
                        model: configuration.model,
                        reported: usage.body.flatMap {
                            AIUsageAccumulator.usage(inBody: $0, format: AIStreamFormat(configuration.style))
                        },
                        inputText: usage.inputText,
                        outputText: usage.outputText,
                        succeeded: usage.succeeded, cancelled: usage.cancelled, transportSucceeded: usage.body != nil
                    )
                }
                AIUsageRecorder.shared.record(record)
            }
        ))
    }

    var isReadingPhotos: Bool { readingCount > 0 }

    /// 有 N 张图片打不开，已跳过。 (no failed card is made for them); nil when none.
    var skippedNotice: String? {
        let n = session.failedPhotoCount + unreadableFromPicker
        return n > 0 ? "有 \(n) 张图片打不开，已跳过。" : nil
    }

    // MARK: Actions

    /// Photos from the library: copied out of it first (can take seconds for HEIC or iCloud pictures), then added.
    func add(items: [PhotosPickerItem]) async {
        readingCount += 1
        let picked = await PhotoScanIntake.files(from: items)
        unreadableFromPicker += picked.failed
        readingCount -= 1
        await add(urls: picked.urls)
        PhotoScanIntake.remove(picked.urls)
    }

    func add(urls: [URL]) async {
        guard !urls.isEmpty, !finished else { return }
        let room = max(PhotoScanLimits.maximumPhotos - photoCount, 0)
        let kept = Array(urls.prefix(room))
        if kept.count < urls.count, notice == nil {
            notice = "一批最多 \(PhotoScanLimits.maximumPhotos) 张，多出的 \(urls.count - kept.count) 张没有加入。"
        }
        useCloudAssistIfOn()
        session.addPhotos(kept)
        refresh()
    }

    func rotate(pageID: UUID) {
        session.rotate(pageId: pageID)
        refresh()
    }

    func delete(pageID: UUID) {
        session.delete(pageId: pageID)
        refresh()
    }

    func orderedOutputFiles() -> [URL] { session.orderedOutputFiles() }

    func discard() {
        guard !finished else { return }
        finished = true
        session.discard()
        cards = []
        thumbnails.removeAll()
        visibleCards.removeAll()
        loadingThumbnails.removeAll()
        uprightForFrame = nil
        observation?.cancel()
    }

    // MARK: 调整边框

    func frameInput(pageID: UUID) async -> PhotoScanFrameInput? {
        guard let page = session.page(pageID), let photo = session.photo(page.photoId),
              let upright = await session.uprightPhoto(pageId: pageID)
        else { return nil }
        uprightForFrame = upright
        let size = upright.displaySize
        guard size.width > 0, size.height > 0 else { return nil }
        func normalised(_ quad: Quad?) -> [CGPoint]? {
            guard let quad else { return nil }
            return upright.displayCorners(of: quad).map {
                CGPoint(x: $0.x / size.width, y: $0.y / size.height)
            }
        }
        let full = PhotoScanFrameGeometry.fullFrame()
        let auto = normalised(page.autoQuad ?? photo.autoGuess.quad) ?? full
        let hint = PhotoScanBatch.frameCaption(
            userAdjusted: page.userQuad != nil, suggestAdjust: photo.autoGuess.suggestAdjust,
            reasons: photo.autoGuess.reasons, needsAttention: page.needsAttention, hints: page.hints)
        var ai = normalised(page.aiQuad)
#if DEBUG
        // UI tests (--jerreader-photo-scan-fake-ai-quad): the first page has a cloud suggestion, the
        // automatic frame drawn 3% in towards its middle, so 调整边框 can be shot with “AI 建议”.
        if ai == nil, session.pages.first?.id == pageID,
           ProcessInfo.processInfo.arguments.contains("--jerreader-photo-scan-fake-ai-quad") {
            let middle = CGPoint(x: auto.map(\.x).reduce(0, +) / 4, y: auto.map(\.y).reduce(0, +) / 4)
            ai = auto.map { CGPoint(x: middle.x + ($0.x - middle.x) * 0.97, y: middle.y + ($0.y - middle.y) * 0.97) }
        }
#endif
        return PhotoScanFrameInput(
            pageID: pageID,
            image: UIImage(cgImage: upright.image),
            initialQuad: normalised(page.initialQuad) ?? auto,
            autoQuad: auto,
            aiQuad: ai,
            alternateQuad: session.pages.filter { $0.photoId == page.photoId }.count == 1 ? normalised(photo.autoGuess.alternative) : nil,
            hint: hint
        )
    }

    /// 完成: the page is made again from the frame (the card turns).
    func applyFrame(pageID: UUID, displayQuad: [CGPoint]) {
        defer { uprightForFrame = nil }
        guard let upright = uprightForFrame, displayQuad.count == 4 else { return }
        let size = upright.displaySize
        let corners = displayQuad.map { CGPoint(x: $0.x * size.width, y: $0.y * size.height) }
        let quad = upright.photoQuad(fromDisplayCorners: corners)
        session.rescan(pageId: pageID, quad: quad, orientation: upright.quarters)
        refresh()
    }

    // MARK: Cards

    // LazyVGrid owns visibility. Releasing both the lookup entry and Card's
    // image prevents an entire 100-photo batch of decoded previews accumulating.
    func setVisible(_ id: UUID, _ visible: Bool) {
        guard !finished else { return }
        if visible {
            guard visibleCards.insert(id).inserted else { return }
        } else {
            guard visibleCards.remove(id) != nil else { return }
        }
        Task { @MainActor [weak self] in self?.refresh() }
    }

    private func refresh() {
        guard !finished else { return }
        var made: [Card] = []
        var live = Set<URL>()
        if let preview = session.analysisPreview {
            live.insert(preview)
            loadThumbnail(preview)
        }
        for (index, page) in session.pages.enumerated() {
            // Bound the number of temporary original thumbnails. Never use
            // one in place of a finished scan, even while it is loading.
            let source = index < 2 && page.isProcessing && page.outputWidth == 0
                ? session.photo(page.photoId)?.fileURL : nil
            let url = source ?? page.thumbnailFile
            let visible = visibleCards.contains(page.id)
            if visible { live.insert(url) }
            made.append(Card(
                id: page.id,
                number: index + 1,
                thumbnail: visible ? thumbnails[url] : nil,
                hint: source != nil && thumbnails[url] != nil ? "原图预览 · 正在处理…" :
                    (page.isProcessing ? "正在处理…" : page.displayHint),
                needsAttention: page.needsAttention && !page.isProcessing,
                isProcessing: page.isProcessing
            ))
            if visible && (!page.isProcessing || source != nil) { loadThumbnail(url) }
        }
        cards = made
        for url in thumbnails.keys where !live.contains(url) { thumbnails[url] = nil }
    }

    private func loadThumbnail(_ url: URL) {
        guard thumbnails[url] == nil, !loadingThumbnails.contains(url) else { return }
        loadingThumbnails.insert(url)
        Task { [weak self] in
            let image = await Task.detached(priority: .userInitiated) { Self.readThumbnail(url) }.value
            guard let self else { return }
            self.loadingThumbnails.remove(url)
            if let image, !self.finished {
                self.thumbnails[url] = image
                self.refresh()
            }
        }
    }

    nonisolated private static func readThumbnail(_ url: URL) -> UIImage? {
        guard let source = CGImageSourceCreateWithURL(url as CFURL, nil) else { return nil }
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            // Only the review grid uses this cache. Frame editing and export
            // still load the original and the full corrected page respectively.
            kCGImageSourceThumbnailMaxPixelSize: 640,
            kCGImageSourceShouldCacheImmediately: true,
        ]
        guard let cg = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary) else { return nil }
        return UIImage(cgImage: cg)
    }
}

/// The session's cloud hook, answered by I2's `PhotoScanCloudAssist` (which
/// sends the shrunken, upright photo and checks nothing on its own account).
private struct PhotoScanReviewSuggester: PhotoScanQuadSuggesting {
    let assist: PhotoScanCloudAssist

    func suggestQuad(jpeg: Data, imageWidth: Int, imageHeight: Int) async -> [CGPoint]? {
        await assist.suggestFrame(imageJPEG: jpeg, width: imageWidth, height: imageHeight)
    }
}
