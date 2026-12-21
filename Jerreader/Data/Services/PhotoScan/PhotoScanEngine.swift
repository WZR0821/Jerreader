// Jerreader 2.10.0 拍照导入：在后台线程跑核心的一层（读图 → 找边 → 处理链 → 写 PNG 和缩略图）。
// 全是无状态的值进、值出，会话（PhotoScanSession）在主线程排队调用。照 scan-eval/tool/EvalRun.swift 的批处理写法。

import CoreGraphics
import Foundation

struct PhotoScanEngine: Sendable {
    var recognizer: PhotoScanTextRecognizing
    var model: PhotoScanFlattenModeling?
    /// “本机模型展平”开关；没有模型时无论开关都不走模型。
    var deepFlatten: Bool
    var workLongSide = PhotoScanBatch.workLongSide
    var thumbnailLongSide = 640

    init(recognizer: PhotoScanTextRecognizing, model: PhotoScanFlattenModeling?, deepFlatten: Bool) {
        self.recognizer = recognizer
        self.model = model
        self.deepFlatten = deepFlatten && model != nil
    }

    // MARK: - 第 1 步：加入照片

    /// 读图（缩到长边 ≤ 3200）、读拍摄时间和焦距、找页面框、估页面长宽比。读不了图得 nil。
    func analyze(id: UUID, url: URL, pickIndex: Int) async -> PhotoScanPhoto? {
        guard let meta = PhotoScanImageIO.metadata(of: url),
              let src = PhotoScanImageIO.loadRGB(url, maxLong: workLongSide) else { return nil }
        var opts = ScanOptions()
        opts.focal35 = meta.focal35
        let guess = reviewQuad(src, options: opts)
        let aspect = guess.aspectEstimate
        return PhotoScanPhoto(id: id, fileURL: url, captureTime: meta.captureTime, pickIndex: pickIndex, focal35: meta.focal35,
                              width: src.width, height: src.height, autoGuess: guess, aspectEstimate: aspect)
    }

    // MARK: - 第 3 步：处理一张

    enum Request: Sendable {
        /// 自动：方向由核心判（`orientationOverride` 给了就直接用，批内回填时用），没把握时用 `fallback`。
        case auto(fallback: Int, orientationOverride: Int?)
        /// 用户调框后重做：框是硬边界，方向用指定的，不切跨页。
        case manual(quad: Quad, orientation: Int)
    }

    struct PageOutput: Sendable {
        var outputURL: URL
        var thumbnailURL: URL
        var width: Int
        var height: Int
        var isGray: Bool
        /// 该输出页四角经页面映射回照片坐标的框。
        var mappedQuad: Quad
    }

    struct ScanOutput: Sendable {
        var pages: [PageOutput]
        var orientation: Int
        var orientationConfident: Bool
        var orientationScores: [Double?]
        /// 没有任何识字证据，方向是猜的（核心的 `orientationUnsure`）。
        var orientationUnsure: Bool
        var qualityHints: [String]
        var deep: Bool
        var spreadSplit: Bool
    }

    /// 处理一张照片（或用户框重做一页），页面写到 `dir`，文件名 `<stem>-<序号>.png` 和 `<stem>-<序号>-t.jpg`。
    /// 读不了图、核心没出页得 nil。
    func scan(photo: PhotoScanPhoto, request: Request, aspect: Double?, dir: URL, stem: String) async -> ScanOutput? {
        guard let src = PhotoScanImageIO.loadRGB(photo.fileURL, maxLong: workLongSide) else { return nil }
        var opts = ScanOptions()
        if let side = photo.autoGuess.chosenWorkLong { opts.workLong = side }
        opts.deepFlatten = deepFlatten
        opts.pageAspect = aspect
        opts.focal35 = photo.focal35
        var fallback = 0
        switch request {
        case .auto(let fb, let override):
            opts.preservePrintedEdges = true
            fallback = fb
            opts.orientationOverride = override
        case .manual(let quad, let orientation):
            opts.userQuad = quad
            opts.orientationOverride = ((orientation % 4) + 4) % 4
            opts.splitSpreads = false
        }
        let recognizer = self.recognizer
        let flatten: FlattenModel?
        if opts.deepFlatten, let model {
            flatten = { input in await model.run(input) }
        } else {
            flatten = nil
        }
        let result = await scanPhoto(src, options: opts, orientationFallback: fallback, model: flatten) { plane in
            await recognizer.read(plane)
        }
        guard !result.pages.isEmpty else { return nil }
        var outputs: [PageOutput] = []
        for (k, page) in result.pages.enumerated() {
            let png = dir.appendingPathComponent("\(stem)-\(k + 1).png")
            let thumb = dir.appendingPathComponent("\(stem)-\(k + 1)-t.jpg")
            let written = autoreleasepool {
                guard !Task.isCancelled,
                      let cg = PhotoScanImageIO.cgImage(page: page.image, gray: page.isGray),
                      PhotoScanImageIO.writePNG(cg, to: png) else { return false }
                if let t = PhotoScanImageIO.thumbnail(cg, maxLong: thumbnailLongSide) {
                    PhotoScanImageIO.writeJPEG(t, to: thumb, quality: 0.8)
                }
                return true
            }
            guard written else {
                for url in outputs.flatMap({ [$0.outputURL, $0.thumbnailURL] }) + [png, thumb] {
                    try? FileManager.default.removeItem(at: url)
                }
                return nil
            }
            let quad = k < result.pageMaps.count ? PhotoScanBatch.quad(fromPageMap: result.pageMaps[k]) : photo.autoGuess.quad
            outputs.append(PageOutput(outputURL: png, thumbnailURL: thumb, width: page.image.width, height: page.image.height,
                                      isGray: page.isGray, mappedQuad: quad))
        }
        return ScanOutput(pages: outputs, orientation: result.orientation.quarters, orientationConfident: result.orientation.confident,
                          orientationScores: result.orientation.scores, orientationUnsure: result.quality.orientationUnsure,
                          qualityHints: result.quality.hints, deep: result.deep, spreadSplit: result.spreadSplitX != nil)
    }

    // MARK: - 转向、摆正的照片

    /// 把输出页和缩略图顺时针转 90° 写成新文件（换名字，界面的图片缓存不会拿到旧的）。
    func rotate(output: URL, newStem: String, dir: URL) async -> (output: URL, thumbnail: URL, width: Int, height: Int)? {
        guard let cg = PhotoScanImageIO.loadFullCGImage(output),
              let r = PhotoScanImageIO.rotate(cg, quarters: 1) else { return nil }
        let png = dir.appendingPathComponent("\(newStem).png")
        let thumb = dir.appendingPathComponent("\(newStem)-t.jpg")
        guard PhotoScanImageIO.writePNG(r, to: png) else { return nil }
        if let t = PhotoScanImageIO.thumbnail(r, maxLong: thumbnailLongSide) { PhotoScanImageIO.writeJPEG(t, to: thumb, quality: 0.8) }
        return (png, thumb, r.width, r.height)
    }

    /// 摆正的照片（调框页用）：长边缩到 ≤ maxLong 再按 quarters 转。
    func uprightImage(photo: PhotoScanPhoto, quarters: Int, maxLong: Int) async -> CGImage? {
        guard let cg = PhotoScanImageIO.loadCGImage(photo.fileURL, maxLong: min(maxLong, workLongSide)) else { return nil }
        return PhotoScanImageIO.rotate(cg, quarters: quarters)
    }
}
