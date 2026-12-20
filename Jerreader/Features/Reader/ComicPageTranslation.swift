import CoreGraphics
import CoreText
import CryptoKit
import Foundation
import NaturalLanguage

// 漫画整页翻译（2.5.0）的阅读页部分：页面指纹、取字（哪些块送去翻译、按什么顺序）、
// 识字一完成就从页面分析里截下的擦字掩码，以及一块译文贴片（擦字补丁＋排好的译文）的
// 绘制。翻译协议在 `MangaPageTranslationProtocol`，擦字和排字的规则在
// `MangaPageEraser`、`MangaPageTypesetter`（两端对拍），这里只是把它们接到真实页面上，
// 接法照 Mac 上的探针（在仓库外）。取字规则、确认框和
// 进度的文字与安卓 ComicPageTranslation.kt 相同。
//
// 只依赖 CoreGraphics、CoreText 和 NaturalLanguage：贴片画好后交给界面叠在页面图片上，
// 图片文件本身不改。

// MARK: - What the reader sets up

/// The service 整页翻译 sends a page to, as the reader had it set up when
/// 整页翻译 was turned on.
struct ComicPageTranslationProvider: Sendable {
    /// The AI service's name for the confirmation; nil for the system
    /// translator, which costs no token.
    let name: String?
    /// What the page's translations are kept under: changes with the model,
    /// the address and the prompts (`ComicPageTranslationKey`).
    let providerVersion: String
    let targetLanguage: LanguageCode
    /// The source language chosen in the settings; nil: each page's reading's own.
    let sourceLanguage: LanguageCode?
    /// Sent with the page, so the model knows the work.
    let bookTitle: String?
    /// How long the service may go without finishing a block.
    let idleTimeout: Duration
    let service: any PageTranslationService

    /// The cap on one page, every request included (Android's `PAGE_TIMEOUT_MILLIS`).
    static let pageTimeout: Duration = .seconds(240)

    /// What the page's translations are kept and shown under.
    var identity: ComicPageTranslationIdentity {
        ComicPageTranslationIdentity(providerVersion: providerVersion, targetLanguage: targetLanguage)
    }
}

/// The translation settings a page's translations belong to: the service's
/// `providerVersion` (its model, address and prompts) and the language they
/// went into. The card and the tiles show a page's translations only while
/// the reader's settings still name the same (2.5.0).
struct ComicPageTranslationIdentity: Equatable, Sendable {
    let providerVersion: String
    let targetLanguage: LanguageCode

    func matches(_ key: ComicPageTranslationKey) -> Bool {
        key.providerVersion == providerVersion && key.targetLanguage == targetLanguage
            && key.protocolVersion == MangaPageTranslationProtocol.version
    }
}

/// What tapping 整页翻译 finds once the page's kept translations have been
/// read from the disk (2.5.0): whether to ask, and what the confirmation says.
enum ComicPageTranslationAsk: Equatable, Sendable {
    /// The page is still being read: ask now; the plan follows.
    case reading
    /// The page could not be read: ask without a plan (confirming reads it again).
    case unreadable
    /// The page is being translated already (its progress shows 停止).
    case busy
    /// Nothing on the page to translate.
    case nothing
    /// Every block is translated already (kept on the device): shown at once, nothing asked.
    case kept
    /// What is left is in the target language already.
    case sameLanguage
    /// Ask, naming what is sent (nil for the system translator).
    case plan(MangaPageTranslationPlan?)
}

/// What 整页翻译 shows for the page on screen.
struct ComicPageTranslationStatus: Equatable, Sendable {
    /// 识字 i/n, then 翻译中…; nil once the page is done.
    var progress: String?
    /// The page has translated blocks: 原图／译文 shows.
    var hasTranslation = false
    /// They are shown (译文), not the picture as it is (原图).
    var showsTranslation = false
    /// 本次阅读一直开着.
    var isContinuous = false
    /// 这一页没翻成, with 重试.
    var failed = false
}

// MARK: - Page fingerprint

/// What a page's translations are kept under: the page picture (the
/// analysis image), not its number, so a book made again or with pages
/// moved finds them again. Android `ComicPageTranslationPolicy.fingerprint`.
enum ComicPageFingerprint {
    static let side = 32

    /// A 32 x 32 thumbnail of mean greys, each cut to 32 levels, and whether
    /// the page is landscape, hashed (SHA-256, the first 16 bytes in hex).
    static func make(_ image: MangaGrayImage) -> String {
        let width = image.width
        let height = image.height
        var sums = [Int](repeating: 0, count: side * side)
        var counts = [Int](repeating: 0, count: side * side)
        if width > 0, height > 0, image.pixels.count >= width * height {
            image.pixels.withUnsafeBufferPointer { pixels in
                for y in 0 ..< height {
                    let row = (y * side / height) * side
                    let offset = y * width
                    for x in 0 ..< width {
                        let cell = row + x * side / width
                        sums[cell] += Int(pixels[offset + x])
                        counts[cell] += 1
                    }
                }
            }
        }
        var levels = [UInt8](repeating: 0, count: side * side + 1)
        for cell in 0 ..< side * side {
            let mean = counts[cell] > 0 ? sums[cell] / counts[cell] : 255
            levels[cell] = UInt8(mean >> 3)
        }
        // Portrait or landscape, so a page and its spread never share one.
        levels[side * side] = width >= height ? 1 : 0
        return SHA256.hash(data: Data(levels)).prefix(16).map { String(format: "%02x", $0) }.joined()
    }
}

// MARK: - A page as read for translation

/// One balloon or caption box of a page as 整页翻译 read it.
struct ComicPageScanBlock: Sendable {
    /// The box in unit coordinates of the page: what 改字 and 这不是字 are kept under.
    let bounds: CGRect
    /// The same on the analysis grid, for the reading order.
    let pixelBounds: MangaPixelRect
    /// What was read, before the reader's corrections; nil when nothing
    /// believable was (geometry takes faces and clothes for boxes too).
    let block: MangaReadBlock?
    /// A page number or a running head, never translated.
    var isFurniture = false
    /// A black caption box, read on the inverted page.
    var isInverted = false
    /// What wiping its text needs; nil when the page cannot be wiped under it.
    var erase: ComicPageEraseSource?
}

/// A page read for 整页翻译, its blocks in the order they were found.
struct ComicPageScanRecord: Sendable {
    let page: Int
    let fingerprint: String
    let blocks: [ComicPageScanBlock]

    /// The record of a page scan: the fingerprint and every box's masks cut
    /// out of the analysis. A few milliseconds a box; run it off the main thread.
    static func make(page: Int, scan: MangaPageScan) -> ComicPageScanRecord {
        let blocks = scan.items.map { item -> ComicPageScanBlock in
            let read = item.block.text.isEmpty ? nil : item.block
            return ComicPageScanBlock(
                bounds: item.block.bounds,
                pixelBounds: item.location.bounds,
                block: read,
                isFurniture: item.isPageFurniture,
                isInverted: item.isInverted,
                erase: read == nil ? nil : ComicPageEraseSource.make(location: item.location, analysis: item.analysis)
            )
        }
        return ComicPageScanRecord(page: page, fingerprint: ComicPageFingerprint.make(scan.analysis.image), blocks: blocks)
    }
}

/// One block to translate, in reading order.
struct ComicPageTranslationItem: Equatable, Sendable {
    /// From 1, in reading order: the number it is sent under.
    let number: Int
    /// `ComicPageBlockKey`: its place and its text after corrections.
    let key: String
    let bounds: CGRect
    /// After the reader's 改字.
    let text: String
    let isVertical: Bool
    /// A narration box rather than a speech balloon (sent as a hint).
    let isCaption: Bool
    /// Its place in `ComicPageScanRecord.blocks`.
    let scanIndex: Int
    /// The language its reading was judged in.
    let language: MangaTextLanguage
}

/// Which blocks of a page 整页翻译 sends and what it says about them; the
/// same rules and words as Android's `ComicPageTranslationPolicy`.
enum ComicPageTranslationPolicy {
    static let contextLines = MangaPageTranslationProtocol.contextBlockCount

    /// The blocks of `blocks` to translate, in reading order and numbered
    /// from 1, their text corrected. Left out: what nothing believable was
    /// read in, page numbers, sound effects, blocks the reader said are not
    /// text, blocks read only in part (they keep their original and are not
    /// wiped), and readings `MangaTextPolicy.isPlausiblePageText` does not
    /// believe (as if nothing had been read there; 2.9.0: in a short balloon
    /// one letter and marks are believed, `MangaReadBlock.isPlausiblePageText`);
    /// a block the reader corrected is always believed.
    static func items(
        _ blocks: [ComicPageScanBlock],
        rightToLeft: Bool,
        isNotText: (CGRect) -> Bool,
        correction: (_ bounds: CGRect, _ recognized: String) -> String?
    ) -> [ComicPageTranslationItem] {
        var kept: [(index: Int, block: ComicPageScanBlock, read: MangaReadBlock, text: String)] = []
        for (index, candidate) in blocks.enumerated() {
            guard let read = candidate.block, !candidate.isFurniture, !read.isSoundEffect, !read.isPartial,
                  !read.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
                  !isNotText(candidate.bounds)
            else { continue }
            let corrected = correction(candidate.bounds, read.text)?.trimmingCharacters(in: .whitespacesAndNewlines)
            if let corrected, !corrected.isEmpty {
                kept.append((index, candidate, read, corrected))
            } else if read.isPlausiblePageText {
                kept.append((index, candidate, read, read.text))
            }
        }
        guard !kept.isEmpty else { return [] }
        let order = MangaTextPolicy.readingOrder(kept.map(\.block.pixelBounds), rightToLeft: rightToLeft)
        return order.enumerated().map { rank, position in
            let (index, candidate, read, text) = kept[position]
            return ComicPageTranslationItem(
                number: rank + 1,
                key: ComicPageBlockKey.make(bounds: candidate.bounds, text: text),
                bounds: candidate.bounds,
                text: text,
                isVertical: read.isVertical,
                isCaption: candidate.isInverted,
                scanIndex: index,
                language: read.language
            )
        }
    }

    /// The block keys `before` had and `after` no longer has: a corrected
    /// block's old key, a block marked as not text. Only these translations
    /// are forgotten; every other block keeps its own.
    static func staleKeys(before: [ComicPageTranslationItem], after: [ComicPageTranslationItem]) -> Set<String> {
        Set(before.map(\.key)).subtracting(after.map(\.key))
    }

    /// The stale keys whose block is still there under other text: 改字
    /// (or its undoing by 重置). Only their kept translations are deleted;
    /// a block marked 这不是字 keeps its translation on the device, hidden
    /// and never sent, so 撤销 shows it again without a new request.
    static func correctedKeys(before: [ComicPageTranslationItem], after: [ComicPageTranslationItem]) -> Set<String> {
        let stale = staleKeys(before: before, after: after)
        return Set(before.filter { item in
            stale.contains(item.key) && after.contains { sameBlock($0.bounds, item.bounds) }
        }.map(\.key))
    }

    /// What of `pending` is sent, and from which language (2.5.0, the same
    /// on Android). A block whose own reading is in the target language
    /// already is left as it is. The source is the language chosen in the
    /// settings or, with 自动识别, the one most of the remaining blocks were
    /// read in (a tie goes to the one met first in reading order). Nil when
    /// nothing is left to send, or the chosen source is the target.
    static func sendable(
        _ pending: [ComicPageTranslationItem],
        fixedSource: LanguageCode?,
        target: LanguageCode
    ) -> (source: LanguageCode, items: [ComicPageTranslationItem])? {
        if let fixedSource, fixedSource == target { return nil }
        let items = pending.filter { $0.language.translationLanguage != target }
        guard !items.isEmpty else { return nil }
        if let fixedSource { return (fixedSource, items) }
        var counts: [LanguageCode: Int] = [:]
        var firstSeen: [LanguageCode] = []
        for item in items {
            let language = item.language.translationLanguage
            if counts[language] == nil { firstSeen.append(language) }
            counts[language, default: 0] += 1
        }
        var best = firstSeen[0]
        for language in firstSeen.dropFirst() where counts[language, default: 0] > counts[best, default: 0] {
            best = language
        }
        return (best, items)
    }

    /// The blocks with no translation yet: all that is sent.
    static func pending(_ items: [ComicPageTranslationItem], translated: Set<String>) -> [ComicPageTranslationItem] {
        items.filter { !translated.contains($0.key) }
    }

    /// The last three blocks of a page, with their translations, as the next page's context.
    static func tail(_ items: [ComicPageTranslationItem], translations: [String: String]) -> [MangaPageContextLine] {
        items.suffix(contextLines).map { MangaPageContextLine(text: $0.text, translation: translations[$0.key]) }
    }

    /// The card's block among `items`: the same box (overlapping by half)
    /// reading the same text.
    static func item(
        in items: [ComicPageTranslationItem],
        matching bounds: CGRect,
        text: String
    ) -> ComicPageTranslationItem? {
        let wanted = MangaPageTranslationProtocol.requestText(text)
        return items.first {
            sameBlock($0.bounds, bounds) && MangaPageTranslationProtocol.requestText($0.text) == wanted
        }
    }

    /// Whether two unit rectangles are the same box: an overlap of at least
    /// half their union, as the comic state matches boxes.
    static func sameBlock(_ a: CGRect, _ b: CGRect) -> Bool {
        let intersection = a.intersection(b)
        guard !intersection.isNull else { return false }
        let shared = intersection.width * intersection.height
        let union = a.width * a.height + b.width * b.height - shared
        return union > 0 && shared / union >= 0.5
    }

    // MARK: Words (the same on Android)

    static let title = "整页翻译这一页？"
    static let onceTitle = "只翻这一页"
    static let sessionTitle = "本次阅读一直开着"
    static let failureMessage = "这一页没翻成，可以再试一次"
    static let nothingToTranslate = "这一页没有找到要翻译的对白框。"
    static let sameLanguage = "原文已经是目标语言，不需要翻译。"
    /// 整页翻译 tapped while 本次阅读一直开着: it turns that off at once.
    static let continuousOffMessage = "已关闭整页翻译“一直开着”"
    /// Under the confirmation while the page is still being read.
    static let readingHint = "正在识字，识完后显示要发送的字数和请求次数。"
    /// Under the confirmation when the page could not be read.
    static let unreadableHint = "这一页暂时没认出字；确认后会再读一次。"
    /// 停止 on the progress pill.
    static let stopTitle = "停止"

    static func stoppedMessage(_ reason: String) -> String {
        "已停止整页翻译：\(reason)"
    }

    /// The confirmation's text. `providerName` is the AI service's name, nil
    /// for the system translator; `plan` is left out while the page has not
    /// been read yet.
    static func confirmationMessage(providerName: String?, plan: MangaPageTranslationPlan?) -> String {
        guard let providerName else { return "用本机翻译这一页识别出的文字，不消耗 token。" }
        let base = "会把这一页识别出的文字发给 \(providerName)，会消耗 AI 的 token；只发文字，不发图片。"
        guard let plan, plan.blockCount > 0 else { return base }
        return base + planLine(plan) + "。"
    }

    /// 约 M 字，1 次请求 for a page sent at once; 共 N 段，会发 N 次请求 for one request a block.
    static func planLine(_ plan: MangaPageTranslationPlan) -> String {
        switch plan.mode {
        case .wholePage: return "约 \(plan.characterCount) 字，\(plan.requestCount) 次请求"
        case .perBlock: return "共 \(plan.blockCount) 段，会发 \(plan.requestCount) 次请求"
        }
    }

    /// What the progress pill says: 识字 i/n while the page is read, then 翻译中….
    static func readingLabel(done: Int, total: Int) -> String {
        total > 0 ? "识字 \(done)/\(total)" : "识字…"
    }

    static let translatingLabel = "翻译中…"
}

/// The page took longer than its limit.
struct ComicPageTranslationTimedOut: Error {}

/// When 整页翻译 gives up (2.5.0; Android `ComicPageTranslationStopTracker`,
/// the same rule). A failure `MangaPageTranslationPolicy
/// .stopsContinuousTranslation` calls lasting (quota, sign-in, key, an
/// unusable language) stops it at once; otherwise the same kind of failure
/// (`MangaPageTranslationPolicy.failureCategory`) on two different pages in
/// a row stops 本次阅读一直开着 too. A page that translates clears the record;
/// so does turning 整页翻译 on again.
struct ComicPageTranslationStopTracker {
    private var last: (page: Int, category: String)?

    /// `page` failed with `error`: whether 整页翻译 should stop.
    mutating func failed(page: Int, error: any Error) -> Bool {
        let category = MangaPageTranslationPolicy.failureCategory(error)
        let previous = last
        last = (page, category)
        if MangaPageTranslationPolicy.stopsContinuousTranslation(error) { return true }
        guard let previous else { return false }
        return previous.category == category && previous.page != page
    }

    /// A page was translated.
    mutating func succeeded() {
        last = nil
    }

    /// 整页翻译 was turned on again.
    mutating func reset() {
        last = nil
    }
}

/// Sends a page with the outer limit the card's translations have
/// (`AIStreamActivity`, as `scheduleTranslationWatchdog`): each block that
/// comes in gives the service `idleTimeout` again, up to the page's cap.
enum ComicPageTranslationRunner {
    static func translate(
        _ input: MangaPageTranslationInput,
        with provider: ComicPageTranslationProvider,
        total: Duration = ComicPageTranslationProvider.pageTimeout,
        onPartial: @escaping MangaPagePartialHandler
    ) async throws -> MangaPageTranslationResult {
        let activity = AIStreamActivity()
        let service = provider.service
        let idle = provider.idleTimeout
        return try await withThrowingTaskGroup(of: MangaPageTranslationResult?.self) { group in
            group.addTask {
                // Counted under 整页翻译 (2.9.0); the task group's tasks carry it.
                try await AIUsageContext.$feature.withValue(.pageTranslate) {
                    try await service.translatePage(input) { blocks in
                        activity.touch()
                        await onPartial(blocks)
                    }
                }
            }
            group.addTask {
                try await activity.waitUntilTimedOut(idle: idle, total: total)
                return nil
            }
            defer { group.cancelAll() }
            guard let first = try await group.next() else { throw CancellationError() }
            guard let result = first else { throw ComicPageTranslationTimedOut() }
            return result
        }
    }
}

extension MangaTextLanguage {
    /// The language a comic block is translated from.
    var translationLanguage: LanguageCode {
        switch self {
        case .japanese: return .japanese
        case .english: return .english
        case .chinese: return .simplifiedChinese
        }
    }
}

// MARK: - What wiping a block needs

/// The masks wiping one block's text needs, cut out of the page analysis as
/// soon as the page has been read: the reader keeps the analysis of three
/// pages only. Analysis pixels.
struct ComicPageEraseSource: Equatable, Sendable {
    /// The part of the analysis the masks cover, half-open: the box and a
    /// few pixels round it.
    let span: MangaEraseSpan
    let analysisWidth: Int
    let analysisHeight: Int
    /// 1 on every stroke inside the box, furigana included.
    let ink: [UInt8]
    /// 1 inside the box's outline.
    let interior: [UInt8]
    /// One em of the source lettering: the large glyphs' size, but no more
    /// than the lines' own thickness (a dash or an ellipsis inflates the
    /// glyph size of a short block).
    let em: Double
    let isVertical: Bool
    /// The glyphs, furigana left out, half-open.
    let textBounds: MangaEraseSpan

    static func make(location: MangaTextLocation, analysis: MangaPageAnalysis) -> ComicPageEraseSource? {
        guard let region = location.region else { return nil }
        let margin = 3
        let span = MangaEraseSpan(
            x0: max(0, region.bounds.minX - margin),
            y0: max(0, region.bounds.minY - margin),
            x1: min(analysis.width, region.bounds.maxX + 1 + margin),
            y1: min(analysis.height, region.bounds.maxY + 1 + margin)
        )
        guard !span.isEmpty else { return nil }
        let ink = MangaPageEraser.labelMask(
            analysis.inkLabels, labelsWidth: analysis.width, span: span, ids: Set(location.inkIDs)
        )
        let regionSpan = MangaEraseSpan(
            x0: region.bounds.minX, y0: region.bounds.minY,
            x1: region.bounds.maxX + 1, y1: region.bounds.maxY + 1
        )
        let interior = MangaPageEraser.interiorMask(
            whiteLabels: analysis.whiteLabels, labelsWidth: analysis.width, span: span,
            whiteLabel: region.label, enclosed: region.enclosed, enclosedSpan: regionSpan
        )
        let lines = MangaTextLocator.textLines(analysis, location: location)
        let thickness = lines.map { Double(location.layout.isVertical ? $0.rect.width : $0.rect.height) }.sorted()
        var em = location.layout.glyphSize
        if !thickness.isEmpty { em = min(em, thickness[thickness.count / 2] * 1.1) }
        let text = location.textBounds
        return ComicPageEraseSource(
            span: span,
            analysisWidth: analysis.width,
            analysisHeight: analysis.height,
            ink: ink,
            interior: interior,
            em: max(em, 1),
            isVertical: location.layout.isVertical,
            textBounds: MangaEraseSpan(x0: text.minX, y0: text.minY, x1: text.maxX + 1, y1: text.maxY + 1)
        )
    }
}

// MARK: - A tile

/// A block wiped at display resolution, kept so a new translation of it is
/// only typeset and drawn again.
struct ComicPageErasedBlock: Sendable {
    /// Display pixels, half-open.
    let span: MangaEraseSpan
    let displayWidth: Int
    let displayHeight: Int
    let result: MangaEraseResult
    /// The box's inside over `span`.
    let interior: [UInt8]
    /// One em of the source, display pixels.
    let glyphSize: Double
    let isVertical: Bool
    /// The source glyphs, display pixels.
    let sourceBounds: MangaTypesetRect
}

/// What is laid over the page for one block: the wiped text and the
/// translation drawn on it, for `unitFrame` of the page.
struct ComicPageTile: Sendable {
    let number: Int
    /// The translation drawn.
    let text: String
    /// Where it goes, in unit coordinates of the page.
    let unitFrame: CGRect
    /// The translation's glyphs as drawn, in unit coordinates of the page:
    /// what a block on the card is outlined by while the page shows 译文
    /// (2.5.0 review). `unitFrame` when there are none. Android's tile keeps
    /// the same frame.
    let textFrame: CGRect
    let image: CGImage
}

enum ComicPageTileRenderer {
    /// The translation's face: PingFang SC, Simplified Chinese forms.
    static let fontName = "PingFangSC-Medium"

    /// Wipes the block's text off its part of `page` (the picture on screen,
    /// at most 2,400 pixels a side; the analysis is at most 2,200).
    static func erase(_ source: ComicPageEraseSource, page: CGImage) -> ComicPageErasedBlock? {
        let displayWidth = page.width
        let displayHeight = page.height
        let aw = source.analysisWidth
        let ah = source.analysisHeight
        guard displayWidth > 0, displayHeight > 0, aw > 0, ah > 0 else { return nil }
        let roi = source.span
        let span = MangaEraseSpan(
            x0: roi.x0 * displayWidth / aw,
            y0: roi.y0 * displayHeight / ah,
            x1: min(displayWidth, (roi.x1 * displayWidth + aw - 1) / aw),
            y1: min(displayHeight, (roi.y1 * displayHeight + ah - 1) / ah)
        )
        guard !span.isEmpty,
              let crop = rgba(page, span: span)
        else { return nil }
        let ratio = Double(displayWidth) / Double(aw)
        let ink = MangaPageEraser.resample(
            source.ink, source: roi, sourceWidth: aw, sourceHeight: ah,
            target: span, targetWidth: displayWidth, targetHeight: displayHeight
        )
        let interior = MangaPageEraser.resample(
            source.interior, source: roi, sourceWidth: aw, sourceHeight: ah,
            target: span, targetWidth: displayWidth, targetHeight: displayHeight
        )
        let glyph = source.em * ratio
        let result = MangaPageEraser.erase(
            MangaRGBAImage(width: span.width, height: span.height, pixels: crop),
            ink: ink, interior: interior, glyphSize: glyph, resolutionRatio: ratio
        )
        let text = source.textBounds
        return ComicPageErasedBlock(
            span: span,
            displayWidth: displayWidth,
            displayHeight: displayHeight,
            result: result,
            interior: interior,
            glyphSize: glyph,
            isVertical: source.isVertical,
            sourceBounds: MangaTypesetRect(
                x: Double(text.x0) * ratio, y: Double(text.y0) * ratio,
                width: Double(text.width) * ratio, height: Double(text.height) * ratio
            )
        )
    }

    /// The wiped block with `text` set in it: columns for a vertical box,
    /// rows for a horizontal one, in the source's ink colour.
    static func tile(
        _ erased: ComicPageErasedBlock,
        text: String,
        number: Int,
        language: LanguageCode
    ) -> ComicPageTile? {
        let span = erased.span
        let width = span.width
        let height = span.height
        let vertical = erased.isVertical
        let samples = max(8, min(96, (vertical ? width : height) / 3))
        let profile = MangaPageTypesetter.profile(
            mask: erased.interior, width: width, height: height, vertical: vertical,
            count: samples, originX: Double(span.x0), originY: Double(span.y0)
        )
        var request = MangaTypesetRequest(
            text: text,
            vertical: vertical,
            frame: MangaTypesetRect(x: Double(span.x0), y: Double(span.y0), width: Double(width), height: Double(height)),
            profile: profile,
            sourceGlyphSize: erased.glyphSize
        )
        request.preferredBreaks = wordBreaks(text, language: language)
        request.sourceBounds = erased.sourceBounds
        let painter = GlyphPainter(fontName: fontName, language: language)
        let layout = MangaPageTypesetter.layout(request, measure: painter.measure)

        guard let context = CGContext(
            data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: 0,
            space: CGColorSpace(name: CGColorSpace.sRGB) ?? CGColorSpaceCreateDeviceRGB(),
            bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
        ) else { return nil }
        context.clear(CGRect(x: 0, y: 0, width: width, height: height))
        if let patch = patchImage(erased.result) {
            context.draw(patch, in: CGRect(x: 0, y: 0, width: width, height: height))
        }
        // A block the eraser could not wipe clean (text against the outline,
        // ink left past the strokes, strokes outside the inside): the whole
        // inside of the box is filled with the colour the text sat on, so no
        // stroke of the original shows through the translation.
        if !erased.result.issues.isEmpty,
           let fill = solidInterior(erased.interior, width: width, height: height, color: erased.result.background)
        {
            context.draw(fill, in: CGRect(x: 0, y: 0, width: width, height: height))
        }
        let ink = erased.result.ink.forTranslation(on: erased.result.background)
        let color = CGColor(
            srgbRed: CGFloat(ink.red) / 255, green: CGFloat(ink.green) / 255, blue: CGFloat(ink.blue) / 255, alpha: 1
        )
        painter.paint(layout, in: context, origin: (Double(span.x0), Double(span.y0)), height: Double(height), color: color)
        guard let image = context.makeImage() else { return nil }
        let pageWidth = CGFloat(erased.displayWidth)
        let pageHeight = CGFloat(erased.displayHeight)
        let tileFrame = CGRect(x: CGFloat(span.x0), y: CGFloat(span.y0), width: CGFloat(width), height: CGFloat(height))
        func unit(_ rect: CGRect) -> CGRect {
            CGRect(
                x: rect.minX / pageWidth,
                y: rect.minY / pageHeight,
                width: rect.width / pageWidth,
                height: rect.height / pageHeight
            )
        }
        let textFrame: CGRect
        if let glyphs = painter.textBounds(layout)?.intersection(tileFrame), !glyphs.isNull, !glyphs.isEmpty {
            textFrame = unit(glyphs)
        } else {
            textFrame = unit(tileFrame)
        }
        return ComicPageTile(
            number: number,
            text: text,
            unitFrame: unit(tileFrame),
            textFrame: textFrame,
            image: image
        )
    }

    /// Word starts of a translation in Unicode scalars, as `NLTokenizer`
    /// finds them: where the typesetter prefers to break its lines.
    static func wordBreaks(_ text: String, language: LanguageCode) -> Set<Int> {
        let tokenizer = NLTokenizer(unit: .word)
        switch language {
        case .simplifiedChinese: tokenizer.setLanguage(.simplifiedChinese)
        case .japanese: tokenizer.setLanguage(.japanese)
        case .english: tokenizer.setLanguage(.english)
        }
        tokenizer.string = text
        var breaks = Set<Int>()
        let scalars = text.unicodeScalars
        tokenizer.enumerateTokens(in: text.startIndex ..< text.endIndex) { range, _ in
            breaks.insert(scalars.distance(from: scalars.startIndex, to: range.lowerBound))
            breaks.insert(scalars.distance(from: scalars.startIndex, to: range.upperBound))
            return true
        }
        return breaks
    }

    /// `span` of `page` as RGBA8, top row first.
    private static func rgba(_ page: CGImage, span: MangaEraseSpan) -> [UInt8]? {
        guard let cropped = page.cropping(to: CGRect(x: span.x0, y: span.y0, width: span.width, height: span.height))
        else { return nil }
        let width = span.width
        let height = span.height
        var pixels = [UInt8](repeating: 255, count: width * height * 4)
        let drawn = pixels.withUnsafeMutableBytes { buffer -> Bool in
            guard let context = CGContext(
                data: buffer.baseAddress, width: width, height: height, bitsPerComponent: 8, bytesPerRow: width * 4,
                space: CGColorSpace(name: CGColorSpace.sRGB) ?? CGColorSpaceCreateDeviceRGB(),
                bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
            ) else { return false }
            context.setFillColor(CGColor(gray: 1, alpha: 1))
            context.fill(CGRect(x: 0, y: 0, width: width, height: height))
            context.draw(cropped, in: CGRect(x: 0, y: 0, width: width, height: height))
            return true
        }
        return drawn ? pixels : nil
    }

    /// `mask` (1 inside the box, top row first) filled with `color`, opaque,
    /// transparent elsewhere.
    static func solidInterior(_ mask: [UInt8], width: Int, height: Int, color: MangaEraseColor) -> CGImage? {
        guard width > 0, height > 0, mask.count == width * height, mask.contains(where: { $0 != 0 }) else { return nil }
        let red = UInt8(clamping: color.red)
        let green = UInt8(clamping: color.green)
        let blue = UInt8(clamping: color.blue)
        var pixels = [UInt8](repeating: 0, count: width * height * 4)
        for index in 0 ..< width * height where mask[index] != 0 {
            let offset = index * 4
            pixels[offset] = red
            pixels[offset + 1] = green
            pixels[offset + 2] = blue
            pixels[offset + 3] = 255
        }
        guard let provider = CGDataProvider(data: Data(pixels) as CFData) else { return nil }
        return CGImage(
            width: width, height: height, bitsPerComponent: 8, bitsPerPixel: 32,
            bytesPerRow: width * 4,
            space: CGColorSpace(name: CGColorSpace.sRGB) ?? CGColorSpaceCreateDeviceRGB(),
            bitmapInfo: CGBitmapInfo(rawValue: CGImageAlphaInfo.premultipliedLast.rawValue),
            provider: provider, decode: nil, shouldInterpolate: false, intent: .defaultIntent
        )
    }

    /// The eraser's premultiplied patch as a picture.
    private static func patchImage(_ result: MangaEraseResult) -> CGImage? {
        guard result.width > 0, result.height > 0, result.patch.count == result.width * result.height * 4,
              let provider = CGDataProvider(data: Data(result.patch) as CFData)
        else { return nil }
        return CGImage(
            width: result.width, height: result.height, bitsPerComponent: 8, bitsPerPixel: 32,
            bytesPerRow: result.width * 4,
            space: CGColorSpace(name: CGColorSpace.sRGB) ?? CGColorSpaceCreateDeviceRGB(),
            bitmapInfo: CGBitmapInfo(rawValue: CGImageAlphaInfo.premultipliedLast.rawValue),
            provider: provider, decode: nil, shouldInterpolate: false, intent: .defaultIntent
        )
    }
}

/// Measures and draws a typeset translation with CoreText. One per tile.
private final class GlyphPainter {
    private let fontName: String
    private let language: String
    private var fonts: [Int: CTFont] = [:]
    private var widths: [String: Double] = [:]

    init(fontName: String, language: LanguageCode) {
        self.fontName = fontName
        self.language = language == .simplifiedChinese ? "zh-Hans" : language.rawValue
    }

    func font(_ size: Double) -> CTFont {
        let key = Int((size * 100).rounded())
        if let font = fonts[key] { return font }
        var font = CTFontCreateWithName(fontName as CFString, size, nil)
        // A system without the face falls back to the system font for the
        // translation's language, never to a Latin-only one.
        if (CTFontCopyPostScriptName(font) as String) != fontName,
           let system = CTFontCreateUIFontForLanguage(.system, size, language as CFString)
        {
            font = system
        }
        fonts[key] = font
        return font
    }

    /// The width of `text` in em, as the typesetter wants it.
    func measure(_ text: String) -> Double {
        if let width = widths[text] { return width }
        let (_, width) = line(text, font(100), CGColor(gray: 0, alpha: 1))
        let em = width / 100
        widths[text] = em
        return em
    }

    private func hasGlyphs(_ font: CTFont, _ text: String) -> Bool {
        let utf16 = Array(text.utf16)
        var glyphs = [CGGlyph](repeating: 0, count: utf16.count)
        return CTFontGetGlyphsForCharacters(font, utf16, &glyphs, utf16.count) && !glyphs.contains(0)
    }

    private func line(_ text: String, _ font: CTFont, _ color: CGColor) -> (CTLine, Double) {
        let attributed = NSAttributedString(string: text, attributes: [
            NSAttributedString.Key(kCTFontAttributeName as String): font,
            NSAttributedString.Key(kCTForegroundColorAttributeName as String): color,
            NSAttributedString.Key(kCTLanguageAttributeName as String): language,
        ])
        let line = CTLineCreateWithAttributedString(attributed)
        return (line, CTLineGetTypographicBounds(line, nil, nil, nil))
    }

    /// Draws `text` with its em box centred on (x, y), page pixels with the
    /// origin top-left, turned 90° clockwise when `rotated`, squeezed along
    /// the line to `room` when wider.
    private func draw(
        _ text: String, font: CTFont, size: Double, at point: (x: Double, y: Double), rotated: Bool, room: Double?,
        color: CGColor, shift: (Double, Double) = (0, 0), in context: CGContext, height: Double
    ) {
        let (line, width) = line(text, font, color)
        let squeeze = room.map { width > $0 && width > 0 ? $0 / width : 1 } ?? 1
        context.saveGState()
        context.translateBy(x: point.x + shift.0 * size, y: height - point.y - shift.1 * size)
        if rotated { context.rotate(by: -.pi / 2) }
        context.scaleBy(x: squeeze, y: 1)
        context.textMatrix = .identity
        // The ideographic em box spans 0.88 em above the baseline to 0.12 below.
        context.textPosition = CGPoint(x: -width / 2, y: -0.38 * size)
        CTLineDraw(line, context)
        context.restoreGState()
    }

    /// The box the glyphs of `layout` are drawn in, page pixels: a cell
    /// (`fontSize` square) for an upright glyph or 縦中横; a turned word or a
    /// row by its measured length, squeezed to its room as `draw` does. nil
    /// without glyphs.
    func textBounds(_ layout: MangaTypesetResult) -> CGRect? {
        let size = layout.fontSize
        guard size > 0 else { return nil }
        var bounds: CGRect?
        for glyph in layout.glyphs {
            let rect: CGRect
            switch glyph.kind {
            case .upright, .tateChuYoko:
                rect = CGRect(x: glyph.x - size / 2, y: glyph.y - size / 2, width: size, height: size)
            case .rotated:
                let length = min(measure(glyph.text) * size, glyph.room)
                rect = CGRect(x: glyph.x - size / 2, y: glyph.y - length / 2, width: size, height: length)
            case .line:
                let length = min(measure(glyph.text) * size, glyph.room)
                rect = CGRect(x: glyph.x - length / 2, y: glyph.y - size / 2, width: length, height: size)
            }
            bounds = bounds.map { $0.union(rect) } ?? rect
        }
        return bounds
    }

    /// Draws every glyph of `layout`, whose coordinates are page pixels, in a
    /// context `height` high whose top-left corner is `origin` of the page.
    func paint(
        _ layout: MangaTypesetResult, in context: CGContext, origin: (x: Double, y: Double), height: Double, color: CGColor
    ) {
        let size = layout.fontSize
        let font = font(size)
        for glyph in layout.glyphs {
            let point = (x: glyph.x - origin.x, y: glyph.y - origin.y)
            switch glyph.kind {
            case .upright:
                if glyph.text == glyph.original || hasGlyphs(font, glyph.text) {
                    draw(glyph.text, font: font, size: size, at: point, rotated: false, room: nil, color: color, in: context, height: height)
                } else {
                    // No vertical form in the face: what the typesetter says to do instead.
                    switch glyph.fallback {
                    case .rotate:
                        draw(glyph.original, font: font, size: size, at: point, rotated: true, room: nil, color: color, in: context, height: height)
                    case .shiftUpRight:
                        draw(glyph.original, font: font, size: size, at: point, rotated: false, room: nil, color: color,
                             shift: (0.5, -0.5), in: context, height: height)
                    case .upright, .none:
                        draw(glyph.original, font: font, size: size, at: point, rotated: false, room: nil, color: color, in: context, height: height)
                    }
                }
            case .tateChuYoko:
                draw(glyph.text, font: font, size: size, at: point, rotated: false, room: size * 0.98, color: color, in: context, height: height)
            case .rotated:
                draw(glyph.text, font: font, size: size, at: point, rotated: true, room: glyph.room, color: color, in: context, height: height)
            case .line:
                draw(glyph.text, font: font, size: size, at: point, rotated: false, room: glyph.room, color: color, in: context, height: height)
            }
        }
    }
}

// MARK: - UI test (debug builds only)

#if DEBUG
/// The 整页翻译 UI test (2.5.0): a comic page drawn here, read by a scripted
/// recognizer and translated by the Mock, so the run needs neither Live
/// Text nor a network. Compiled out of Release builds.
enum ComicPageTranslationUITest {
    static let argument = "--jerreader-comic-ui-test"
    /// The Mock answers a piece every two seconds, so 停止 can be tapped.
    static let slowArgument = "--jerreader-comic-ui-test-slow"
    /// Keeps what an earlier launch translated; without it every launch
    /// starts with nothing kept on the device.
    static let keepsTranslationsArgument = "--jerreader-comic-ui-test-keeps-translations"
    /// What every box of the drawn page reads as.
    static let reading = "テストです"
    /// 2.9.0 已是中文: every box reads as a simplified Chinese line instead,
    /// in whichever language it is read.
    static let chineseArgument = "--jerreader-comic-ui-test-chinese"
    static let chineseReading = "说什么呢"

    static var isActive: Bool {
        ProcessInfo.processInfo.arguments.contains(argument)
    }

    /// Forgets every kept page translation, unless `keepsTranslationsArgument`
    /// was given, so a run does not depend on what the run before it left.
    static func forgetKeptTranslationsUnlessKept() {
        guard !ProcessInfo.processInfo.arguments.contains(keepsTranslationsArgument),
              let support = try? FileManager.default.url(
                  for: .applicationSupportDirectory, in: .userDomainMask, appropriateFor: nil, create: false
              )
        else { return }
        let directory = support
            .appendingPathComponent("Jerreader", isDirectory: true)
            .appendingPathComponent(ComicPageTranslationStore.directoryName, isDirectory: true)
        try? FileManager.default.removeItem(at: directory)
    }

    /// Reads every crop as `reading`.
    struct Recognizer: MangaTextRecognizer {
        let readsVerticalText = true

        func transcript(of image: CGImage, language: MangaTextLanguage) async -> String? {
            ProcessInfo.processInfo.arguments.contains(ComicPageTranslationUITest.chineseArgument)
                ? ComicPageTranslationUITest.chineseReading
                : ComicPageTranslationUITest.reading
        }
    }

    /// A one-page PDF comic: a large balloon in the middle of the page (two
    /// columns of five hollow squares for glyphs, so a tap at the centre of
    /// the screen lands in it) and a smaller one at the top right (one
    /// column of four). Written once; a later launch reuses the file, so the
    /// shelf finds the same book.
    static func fixtureURL(in directory: URL) throws -> URL {
        let turns = ProcessInfo.processInfo.arguments.contains("--jerreader-comic-turn-test")
        let url = directory.appendingPathComponent(turns ? "Jerreader 翻页测试.pdf" : "Jerreader 整页翻译测试.pdf", isDirectory: false)
        if FileManager.default.fileExists(atPath: url.path) { return url }
        var box = CGRect(x: 0, y: 0, width: 1_000, height: 1_400)
        guard let consumer = CGDataConsumer(url: url as CFURL),
              let context = CGContext(consumer: consumer, mediaBox: &box, nil)
        else { throw CocoaError(.fileWriteUnknown) }
        context.beginPDFPage(nil)
        // Top-left origin, as the page is described above.
        context.translateBy(x: 0, y: box.height)
        context.scaleBy(x: 1, y: -1)
        context.setFillColor(CGColor(gray: 1, alpha: 1))
        context.fill(box)
        context.setStrokeColor(CGColor(gray: 0, alpha: 1))
        context.setLineWidth(5)
        context.strokeEllipse(in: CGRect(x: 280, y: 370, width: 440, height: 660))
        context.strokeEllipse(in: CGRect(x: 610, y: 60, width: 300, height: 380))
        func glyph(_ x: CGFloat, _ y: CGFloat) {
            context.stroke(CGRect(x: x + 2.5, y: y + 2.5, width: 39, height: 39))
        }
        for row in 0 ..< 5 {
            glyph(520, 560 + CGFloat(row) * 56)
            glyph(452, 560 + CGFloat(row) * 56)
        }
        for row in 0 ..< 4 {
            glyph(738, 140 + CGFloat(row) * 56)
        }
        context.endPDFPage()
        if turns {
            for shade: CGFloat in [0.83, 0.68] {
                context.beginPDFPage(nil)
                context.setFillColor(CGColor(gray: shade, alpha: 1))
                context.fill(box)
                context.setStrokeColor(CGColor(gray: 0, alpha: 1))
                context.setLineWidth(8)
                context.stroke(box.insetBy(dx: 80, dy: 90))
                context.endPDFPage()
            }
        }
        context.closePDF()
        return url
    }
}
#endif
