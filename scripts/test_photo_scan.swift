import CoreGraphics
import Foundation
import ImageIO
import Combine

// Host test for the photo-scan session (2.10.0, R5): PhotoScanSession, PhotoScanEngine, PhotoScanImageIO and the
// Core ML flatten model on a Mac, with the fixture pictures in shared/parity/scan/ standing in for photos.
// The recognizer is a stub (no evidence at all), so every page is "orientation doubtful" and the batch has no
// majority; the batch rules themselves are covered by scan-core. What this checks is the plumbing the review page
// stands on: files written, order, progress, rescan with a user frame, rotate, delete, upright photo coordinates,
// the cloud-suggestion seam, discard, and (when the model compiles here) a run through the Core ML model.
// Run from the repository root (safe_ios_validation.py host-test does; compiled with -O).

struct StubRecognizer: PhotoScanTextRecognizing {
    func read(_ page: Plane) async -> [TextObservation] { [] }
}

struct StubSuggester: PhotoScanQuadSuggesting {
    func suggestQuad(jpeg: Data, imageWidth: Int, imageHeight: Int) async -> [CGPoint]? {
        // 5 percent in from every side of the picture it was sent
        let w = CGFloat(imageWidth), h = CGFloat(imageHeight)
        return [CGPoint(x: 0.05 * w, y: 0.05 * h), CGPoint(x: 0.95 * w, y: 0.05 * h), CGPoint(x: 0.95 * w, y: 0.95 * h), CGPoint(x: 0.05 * w, y: 0.95 * h)]
    }
}

@main
struct PhotoScanTests {
    static var checks = 0
    static var failures = 0
    static let root = "shared/parity/scan/"

    static func expect(_ condition: Bool, _ message: @autoclosure () -> String) {
        checks += 1
        if !condition {
            failures += 1
            print("FAIL " + message())
        }
    }

    static func fileExists(_ url: URL) -> Bool { FileManager.default.fileExists(atPath: url.path) }

    static func tempDir(_ name: String) -> URL {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("jerreader-photoscan-test-\(name)-\(ProcessInfo.processInfo.processIdentifier)")
        try? FileManager.default.removeItem(at: url)
        try? FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
        return url
    }

    static func rgbaOf(_ cg: CGImage) -> [UInt8] {
        let w = cg.width, h = cg.height
        var buf = [UInt8](repeating: 0, count: w * h * 4)
        buf.withUnsafeMutableBytes { raw in
            let ctx = CGContext(data: raw.baseAddress, width: w, height: h, bitsPerComponent: 8, bytesPerRow: w * 4,
                                space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)!
            ctx.interpolationQuality = .none
            ctx.draw(cg, in: CGRect(x: 0, y: 0, width: w, height: h))
        }
        return buf
    }

    // MARK: - image IO

    static func testPrintedEdges() {
        let cols = UVDoc.gridW, rows = UVDoc.gridH
        var mesh = [Float](repeating: 0, count: 2 * cols * rows)
        for i in 0..<(cols * rows) {
            mesh[i] = Float(i % cols) / Float(cols - 1) * 1.4 - 0.7
            mesh[i + cols * rows] = Float(i / cols) / Float(rows - 1) * 1.4 - 0.7
        }
        for q in 0...3 {
            let (w, h) = q % 2 == 0 ? (400, 600) : (600, 400)
            let rect = IntRect(x0: 0, y0: 0, w: w, h: h)
            let grid = GridMap(grid: mesh, rect: rect, quarters: q)
            func image(_ tone: Float) -> RGBImage {
                let p = Plane(width: w, height: h, fill: tone)
                return RGBImage(r: p, g: p, b: p)
            }
            let gutter = (5 - q) % 4
            let paper = image(220)
            let recovered = retainingPaper(grid, source: paper, gutter: gutter)
            expect(recovered.grid[0] < -0.90 && recovered.grid[cols - 1] == mesh[cols - 1], "extend only opposite binding")
            expect(recovered.grid[cols * rows] < -0.80 && recovered.grid.last! > 0.80, "restore head and foot")
            expect(retainingPaper(grid, source: paper, gutter: -1).grid[0] == mesh[0], "unknown binding")
            expect(retainingPaper(grid, source: image(50), gutter: gutter).grid == mesh, "dark background")
            var folded = mesh
            folded[cols + 1] = 0.2
            let bad = GridMap(grid: folded, rect: rect, quarters: q)
            expect(retainingPaper(bad, source: paper, gutter: gutter).grid == folded, "reject folded result")
            expect(grid.grid == mesh, "original mesh unchanged")
            if q == 0 {
                var strokes = paper
                for y in stride(from: 105, to: 180, by: 8) {
                    for dy in 0...3 { for x in 338...340 { strokes.g[x, y + dy] = 10 } }
                }
                let safe = retainingPaper(grid, source: strokes, gutter: gutter)
                expect(safe.grid[cols - 1] > 0.73 && safe.grid[cols - 1] < 0.75, "narrow recovery for clipped type")
            }
        }
    }

    static func testImageIO() {
        let url = URL(fileURLWithPath: root + "manual-flat.png")
        guard let src = PhotoScanImageIO.loadRGB(url, maxLong: 3200) else { expect(false, "loadRGB failed"); return }
        expect(src.width == 720 && src.height == 960, "a photo under 3200 is not enlarged: \(src.width)x\(src.height)")
        if let small = PhotoScanImageIO.loadRGB(url, maxLong: 480) {
            expect(max(small.width, small.height) == 480 && small.width == 360, "loadRGB shrinks to the long side: \(small.width)x\(small.height)")
        } else { expect(false, "loadRGB 480 failed") }
        let meta = PhotoScanImageIO.metadata(of: url)
        expect(meta != nil && meta!.pixelWidth == 720 && meta!.pixelHeight == 960 && meta!.captureTime == nil && meta!.focal35 == nil, "metadata of a plain PNG")
        expect(PhotoScanImageIO.metadata(of: URL(fileURLWithPath: "/nonexistent.jpg")) == nil, "metadata of a missing file")
        // EXIF dates
        let d1 = PhotoScanImageIO.parseExifDate("2026:12:10 14:03:07", subsec: nil)
        let d2 = PhotoScanImageIO.parseExifDate("2026:12:10 14:03:07", subsec: "250")
        expect(d1 != nil && d2 != nil && abs(d2!.timeIntervalSince(d1!) - 0.25) < 1e-6, "EXIF date with sub-seconds")
        expect(PhotoScanImageIO.parseExifDate("not a date", subsec: nil) == nil, "bad EXIF date")
        // rotation matches the core's rotate90 (colour and grey)
        if let cg = PhotoScanImageIO.cgImage(page: src, gray: false) {
            for q in 1...3 {
                guard let r = PhotoScanImageIO.rotate(cg, quarters: q) else { expect(false, "rotate q=\(q) failed"); continue }
                let want = rotate90(src, quarters: q)
                expect(r.width == want.width && r.height == want.height && rgbaOf(r) == want.toRGBA(), "CG rotate equals core rotate90 q=\(q)")
            }
            expect(PhotoScanImageIO.rotate(cg, quarters: 4) === cg || PhotoScanImageIO.rotate(cg, quarters: 4)?.width == cg.width, "rotate by 4 is a no-op")
        }
        if let g = PhotoScanImageIO.cgImage(page: src, gray: true) {
            expect(g.colorSpace?.model == .monochrome && g.bitsPerPixel == 8, "grey page is single channel")
            if let r = PhotoScanImageIO.rotate(g, quarters: 1) {
                expect(r.width == g.height && r.height == g.width && r.colorSpace?.model == .monochrome, "grey rotate stays grey")
            } else { expect(false, "grey rotate failed") }
            let dir = tempDir("io")
            // Non-square gray output with row padding. Include the three corner
            // pixels that differed after rotating a real 1168 x 1674 page.
            let width = 1168, height = 1674, stride = width + 16
            var pixels = Data(repeating: 0, count: stride * height)
            for i in 0..<pixels.count { pixels[i] = UInt8(truncatingIfNeeded: i &* 37) }
            if let provider = CGDataProvider(data: pixels as CFData),
               let source = CGImage(width: width, height: height, bitsPerComponent: 8, bitsPerPixel: 8,
                                    bytesPerRow: stride, space: CGColorSpaceCreateDeviceGray(),
                                    bitmapInfo: CGBitmapInfo(rawValue: 0), provider: provider, decode: nil,
                                    shouldInterpolate: false, intent: .defaultIntent) {
                for q in [1, 2, -1] {
                    guard let rotated = PhotoScanImageIO.rotate(source, quarters: q),
                          let data = rotated.dataProvider?.data else { expect(false, "gray rotation failed"); continue }
                    let halfTurn = q == 2
                    guard rotated.width == (halfTurn ? width : height), rotated.height == (halfTurn ? height : width),
                          rotated.bitsPerPixel == 8, CFDataGetLength(data) >= rotated.height * rotated.bytesPerRow
                    else { expect(false, "gray rotation dimensions"); continue }
                    let result = data as Data
                    var matches = true
                    for y in 0..<height {
                        for x in 0..<width {
                            let dx = q == 1 ? height - 1 - y : q == 2 ? width - 1 - x : y
                            let dy = q == 1 ? x : q == 2 ? height - 1 - y : width - 1 - x
                            if result[dy * rotated.bytesPerRow + dx] != pixels[y * stride + x] { matches = false }
                        }
                    }
                    expect(matches, "every gray sample survives rotation q=\(q)")
                }
            } else { expect(false, "padded gray source") }
            let png = dir.appendingPathComponent("g.png")
            expect(PhotoScanImageIO.writePNG(g, to: png), "write grey PNG")
            if let back = PhotoScanImageIO.loadFullCGImage(png) {
                expect(back.width == g.width && back.height == g.height && back.colorSpace?.model == .monochrome, "grey PNG round trip")
            } else { expect(false, "read back grey PNG") }
            if let t = PhotoScanImageIO.thumbnail(g, maxLong: 300) { expect(t.height == 300 && t.width == 225, "thumbnail size \(t.width)x\(t.height)") } else { expect(false, "thumbnail") }
            try? FileManager.default.removeItem(at: dir)
        }
        let plane = Plane(width: 4, height: 2, data: [0, 50, 100, 255, 255, 100, 50, 0])
        if let cg = PhotoScanImageIO.cgImage(gray: plane) { expect(cg.width == 4 && cg.height == 2, "gray plane for recognition") } else { expect(false, "gray plane") }
        if let cg = PhotoScanImageIO.cgImage(page: src, gray: false), let jpeg = PhotoScanImageIO.jpegData(cg, quality: 0.5) {
            expect(jpeg.count > 1000 && jpeg[0] == 0xFF && jpeg[1] == 0xD8, "jpegData is a JPEG")
        } else { expect(false, "jpegData") }
    }

    // MARK: - session

    @MainActor
    static func testSession() async {
        let names = ["fx01-stripe-perspective/input.png", "fx02-dark-curved/input.png", "manual-flat.png", "manual-bowed.png",
                     "manual-cut-off.png", "manual-low-contrast.png", "manual-finger.png"]
        let urls = names.map { URL(fileURLWithPath: root + $0) }
        let base = tempDir("session")
        let session = PhotoScanSession(recognizer: StubRecognizer(), model: nil, deepFlatten: false, baseDirectory: base)
        session.quadSuggester = StubSuggester()
        var previews: [URL] = []
        let previewToken = session.$analysisPreview.sink { if let url = $0 { previews.append(url) } }
        var seen: [PhotoScanProgress] = []
        let cancellable = session.$progress.sink { if let p = $0 { seen.append(p) } }
        expect(session.addPhotos(urls) == 7, "addPhotos takes 7")
        expect(session.isBusy && !session.canContinue, "busy right after adding")
        expect(session.pendingPhotoCount == 7, "queued photos reserve slots")
        expect(session.addPhotos([URL(fileURLWithPath: "/nonexistent/none.jpg")]) == 0 && session.failedPhotoCount == 1, "an unreadable file is counted, not added")
        await session.waitUntilIdle()
        cancellable.cancel()
        expect(!session.isBusy && session.progress == nil && session.canContinue, "idle afterwards")
        previewToken.cancel()
        expect(previews.count == 1 && previews.first == session.photos.first?.fileURL, "one staged original during analysis")
        expect(session.analysisPreview == nil, "no stale preview when scans finish")
        expect(session.photos.count == 7, "7 photos kept (\(session.photos.count)), failed \(session.failedPhotoCount)")
        expect(session.pages.count >= 7 && session.pages.allSatisfy { !$0.isProcessing }, "pages done: \(session.pages.count)")
        expect(seen.contains { $0.phase == .analyzing } && seen.contains { $0.phase == .scanning }, "progress went through both phases")
        expect(seen.last.map { $0.processed == $0.total && $0.total == 7 } ?? false, "progress ended at 7/7")
        expect(zip(seen, seen.dropFirst()).allSatisfy { $0.unitsDone <= $1.unitsDone || $0.total != $1.total }, "progress never goes back")
        expect(session.directory.path.hasPrefix(base.path), "batch directory under the base")
        // files and order (no capture times in the PNGs -> pick order)
        let order = session.pages.map { session.photo($0.photoId)?.pickIndex ?? -1 }
        expect(order == order.sorted(), "pages follow the pick order: \(order)")
        for p in session.pages {
            expect(fileExists(p.outputFile) && fileExists(p.thumbnailFile), "files of page exist: \(p.outputFile.lastPathComponent)")
            if let cg = PhotoScanImageIO.loadFullCGImage(p.outputFile) {
                expect(cg.width == p.outputWidth && cg.height == p.outputHeight, "recorded size equals the PNG's")
            } else { expect(false, "cannot read \(p.outputFile.lastPathComponent)") }
            expect(p.outputFile.pathExtension == "png" && p.thumbnailFile.pathExtension == "jpg", "formats")
            expect(p.orientationDoubtful && p.needsAttention && p.hints.contains(PhotoScanBatch.doubtfulOrientationHint), "no evidence -> doubtful and flagged")
            expect(p.autoQuad != nil && p.userQuad == nil && p.rotationSteps == 0, "auto quad only")
        }
        expect(session.orderedOutputFiles() == session.pages.map(\.outputFile), "orderedOutputFiles follows the pages")
        expect(session.attentionCount == session.pages.count, "all pages need a look")
        // the cut-off photo says so
        if let cut = session.photos.first(where: { $0.fileURL.pathExtension == "png" && $0.pickIndex == 5 }), let page = session.pages.first(where: { $0.photoId == cut.id }) {
            expect(page.hints.contains { $0.contains("没拍全") }, "cut-off photo hint: \(page.hints)")
        } else { expect(false, "cut-off photo not found") }
        // the cloud seam: single-page photos that need a look got a suggestion in photo coordinates
        let single = session.pages.filter { p in session.pages.filter { $0.photoId == p.photoId }.count == 1 }
        expect(!single.isEmpty && single.allSatisfy { $0.aiQuad != nil }, "AI quads for single pages needing attention")
        if let p = single.first, let ai = p.aiQuad, let photo = session.photo(p.photoId) {
            expect(PhotoScanBatch.isValidFrame(ai, photoWidth: Double(photo.width), photoHeight: Double(photo.height)), "AI quad is a valid frame in photo coordinates")
            // the stub sent 5..95 percent of the upright picture: in photo coordinates that is also 5..95 percent of the box
            let xs = ai.corners.map(\.x), ys = ai.corners.map(\.y)
            expect(abs(xs.min()! / Double(photo.width) - 0.05) < 0.02 || abs(ys.min()! / Double(photo.height) - 0.05) < 0.02, "AI quad converted back to photo coordinates")
        }

        // rotate: output turns clockwise, steps go up, size swaps, the file is replaced
        guard let target = session.pages.first(where: { p in session.pages.filter { $0.photoId == p.photoId }.count == 1 }) else { expect(false, "no single page"); return }
        let before = PhotoScanImageIO.loadFullCGImage(target.outputFile)
        session.rotate(pageId: target.id)
        expect(session.page(target.id)?.isProcessing == true, "rotate marks the page processing")
        await session.waitUntilIdle()
        if let after = session.page(target.id), let before {
            expect(!after.isProcessing && after.rotationSteps == 1, "rotated once")
            expect(after.outputWidth == target.outputHeight && after.outputHeight == target.outputWidth, "size swapped")
            expect(after.outputFile != target.outputFile && fileExists(after.outputFile) && !fileExists(target.outputFile), "file replaced")
            if let cg = PhotoScanImageIO.loadFullCGImage(after.outputFile), let want = PhotoScanImageIO.rotate(before, quarters: 1) {
                expect(rgbaOf(cg) == rgbaOf(want), "rotated pixels")
            }
            expect(after.effectiveOrientation == (target.orientation + 1) % 4, "effective orientation includes the turn")
        } else { expect(false, "rotated page missing") }

        // upright photo: the picture is turned, coordinates round-trip, a quad maps to display corners in order
        if let page = session.page(target.id), let up = await session.uprightPhoto(pageId: page.id, maxLong: 800), let photo = session.photo(page.photoId) {
            let q = page.effectiveOrientation
            expect(up.quarters == q && up.photoWidth == Double(photo.width), "upright photo carries the orientation")
            expect(max(up.image.width, up.image.height) <= 800, "upright picture is shrunk to the limit")
            let ds = up.displaySize
            expect(ds.width / ds.height > 0 && abs((Double(up.image.width) / Double(up.image.height)) - Double(ds.width / ds.height)) < 0.01, "picture and display size share an aspect")
            let p0 = CGPoint(x: 100, y: 50)
            let back = up.toPhoto(up.toDisplay(p0))
            expect(abs(back.x - p0.x) < 1e-6 && abs(back.y - p0.y) < 1e-6, "display <-> photo round trip")
            if let auto = page.autoQuad {
                let corners = up.displayCorners(of: auto)
                let again = up.photoQuad(fromDisplayCorners: corners)
                expect(zip(again.corners, auto.corners).allSatisfy { $0.dist($1) < 1e-6 }, "frame round trip through the display")
                expect(up.isValidFrame(displayCorners: corners) && !up.isValidFrame(displayCorners: [CGPoint(x: 0, y: 0), CGPoint(x: 5, y: 0), CGPoint(x: 5, y: 5), CGPoint(x: 0, y: 5)]), "frame validity in display coordinates")
            }
            expect(up.fullDisplayCorners.count == 4, "full frame corners")
        } else { expect(false, "uprightPhoto failed") }

        // rescan with a user frame: only this page changes, the frame and direction are kept, hints reset
        if let page = session.page(target.id), let photo = session.photo(page.photoId) {
            let w = Double(photo.width), h = Double(photo.height)
            let frame = Quad(Pt(0.1 * w, 0.1 * h), Pt(0.9 * w, 0.1 * h), Pt(0.9 * w, 0.9 * h), Pt(0.1 * w, 0.9 * h))
            let others = session.pages.filter { $0.id != page.id }.map(\.outputFile)
            session.rescan(pageId: page.id, quad: frame, orientation: page.effectiveOrientation)
            expect(session.page(page.id)?.isProcessing == true, "rescan marks the page processing")
            await session.waitUntilIdle()
            if let after = session.page(page.id) {
                expect(!after.isProcessing && after.userQuad != nil && after.rotationSteps == 0 && after.orientation == page.effectiveOrientation, "rescanned page state")
                expect(!after.orientationDoubtful && !after.hints.contains(PhotoScanBatch.doubtfulOrientationHint), "a user frame clears the doubtful orientation")
                expect(!after.hints.contains { $0.contains("没拍全") || $0.contains("背景和纸颜色") } && after.hints.allSatisfy { $0.contains("糊") || $0.contains("暗") || $0.contains("反光") || $0.contains("手指") }, "a user frame keeps only blur, dark, glare and finger hints: \(after.hints)")
                expect(after.outputFile != page.outputFile && fileExists(after.outputFile) && !fileExists(page.outputFile), "rescan replaced the files")
                expect(after.initialQuad?.tl == frame.tl, "initialQuad is the user frame")
                // the output covers about 80 percent of the photo's width at most: smaller than the photo-wide page
                let area = Double(after.outputWidth * after.outputHeight)
                expect(area > 0, "rescanned page has a size")
            } else { expect(false, "rescanned page missing") }
            expect(session.pages.filter { $0.id != page.id }.map(\.outputFile) == others, "other pages untouched by a rescan")
        }

        // delete: files go, the photo goes with its last page
        let count = session.pages.count, photoCount = session.photos.count
        if let victim = session.pages.last {
            let siblings = session.pages.filter { $0.photoId == victim.photoId }.count
            session.delete(pageId: victim.id)
            expect(session.pages.count == count - 1 && !fileExists(victim.outputFile) && !fileExists(victim.thumbnailFile), "delete removes the page and its files")
            expect(session.photos.count == (siblings == 1 ? photoCount - 1 : photoCount), "the photo goes with its last page")
        }

        // adding more later: only the new photo is processed; existing pages keep their files
        let kept = session.pages.map(\.outputFile)
        expect(session.addPhotos([URL(fileURLWithPath: root + "manual-neighbor-strip.png")]) == 1, "add one more")
        await session.waitUntilIdle()
        expect(Array(session.pages.prefix(kept.count)).map(\.outputFile) == kept && session.pages.count > kept.count, "earlier pages are not redone")
        expect(session.pages.allSatisfy { fileExists($0.outputFile) }, "all page files exist after adding more")

        expect(session.pendingPhotoCount == 0, "complete photos no longer counted as pending")
        for id in session.pages.map(\.id) { session.delete(pageId: id) }
        expect(session.photos.isEmpty && session.pages.isEmpty && !session.canContinue, "deleting the last page releases the source")
        expect(session.addPhotos([urls[0]]) == 1, "can add again after clearing")
        await session.waitUntilIdle()
        expect(session.photos.count == 1 && session.canContinue, "new photo usable after clearing")
        // discard removes the batch directory
        let dir = session.directory
        expect(fileExists(dir), "batch directory exists")
        session.discard()
        expect(session.pages.isEmpty && session.photos.isEmpty && session.orderedOutputFiles().isEmpty, "discard clears the session")
        for _ in 0..<50 where fileExists(dir) { try? await Task.sleep(nanoseconds: 100_000_000) }
        expect(!fileExists(dir), "discard deletes the directory")
        expect(session.addPhotos(urls) == 0, "no adding after discard")
        try? FileManager.default.removeItem(at: base)
    }

    // MARK: - Core ML model

    // Optional local photo regression. Each TSV line is a filename and its
    // previously checked clockwise turn. Normal host tests need no private data.
    @MainActor
    static func checkLocalSamples(model: PhotoScanFlattenModel) async throws {
        guard let path = ProcessInfo.processInfo.environment["JERREADER_SCAN_SAMPLE_DIR"] else { return }
        let folder = URL(fileURLWithPath: path, isDirectory: true)
        let input = folder.appendingPathComponent("samples.tsv")
        let output = folder.appendingPathComponent("results", isDirectory: true)
        try FileManager.default.createDirectory(at: output, withIntermediateDirectories: false)
        let rows = try String(contentsOf: input, encoding: .utf8).split(separator: "\n")
        expect((1...31).contains(rows.count), "local input count")
        guard (1...31).contains(rows.count) else { return }
        for (index, row) in rows.enumerated() {
            let columns = row.split(separator: "\t").map(String.init)
            guard columns.count == 2, let turns = Int(columns[1]), (0...3).contains(turns),
                  !columns[0].contains("/"), columns[0].lowercased().hasSuffix(".jpg")
            else { expect(false, "invalid sample row"); return }
            let url = folder.appendingPathComponent(columns[0])
            let label = "sample-\(index + 1)"
            guard let src = PhotoScanImageIO.loadRGB(url, maxLong: PhotoScanBatch.workLongSide) else {
                expect(false, "unreadable \(label)"); continue
            }
            var options = ScanOptions()
            options.focal35 = PhotoScanImageIO.metadata(of: url)?.focal35
            options.orientationOverride = turns
            options.preservePrintedEdges = true
            let guess = reviewQuad(src, options: options)
            if let side = guess.chosenWorkLong { options.workLong = side }
            let run = await scanPhoto(src, options: options, model: { input in await model.run(input) }) { _ in [] }
            expect(run.pages.count == 1 && run.pageMaps.count == 1, "one output for \(label)")
            guard let page = run.pages.first, let map = run.pageMaps.first,
                  let image = PhotoScanImageIO.cgImage(page: page.image, gray: page.isGray) else { continue }
            let dest = output.appendingPathComponent(label + ".png")
            expect(PhotoScanImageIO.writePNG(image, to: dest), "write \(label)")
            func upright(_ pt: Pt) -> [Double] {
                let p = rotatePoint90(pt, w: Double(src.width), h: Double(src.height), quarters: turns)
                return [p.x, p.y]
            }
            var points: [[[Double]]] = []
            for y in 0...20 {
                points.append((0...20).map { x in upright(map.point(Double(x) / 20, Double(y) / 20)) })
            }
            let record: [String: Any] = ["deep": run.deep, "origin": [src.width, src.height],
                "turns": turns, "quad": guess.quad.corners.map(upright), "grid": points,
                "confidence": guess.confidence, "gutter": run.detection?.gutterSide ?? -1,
                "workLong": options.workLong, "width": image.width, "height": image.height]
            try JSONSerialization.data(withJSONObject: record).write(to: output.appendingPathComponent(label + ".json"))
            print("edge fill", run.junkLines, run.fillLog?.mask.filter { $0 }.count ?? 0)
            print("local \(label) deep=\(run.deep), size=\(image.width)x\(image.height)")
        }
    }

    @MainActor
    static func testModel() async {
        let package = URL(fileURLWithPath: "Jerreader/Resources/Models/UVDocFlatten.mlpackage")
        guard let model = PhotoScanFlattenModel.compileAndLoad(packageURL: package) else {
            expect(false, "the Core ML model did not compile or load on this Mac"); return
        }
        do { try await checkLocalSamples(model: model) }
        catch { expect(false, "local sample check failed: \(error)") }
        let w = UVDoc.inputW, h = UVDoc.inputH
        // a flat white page picture: the grid must be sane (finite, the right size)
        let input = [Float](repeating: 0.9, count: 3 * w * h)
        if let grid = await model.run(input) {
            expect(grid.count == 2 * UVDoc.gridW * UVDoc.gridH, "grid size \(grid.count)")
            expect(grid.allSatisfy { $0.isFinite && abs($0) < 3 }, "grid values finite and in a plausible range")
        } else { expect(false, "model run returned nil") }
        expect(await model.run([1, 2, 3]) == nil, "wrong input size is refused")
        // lazy loading: nothing is loaded when it is made; the first run loads once (in the background), later runs reuse it
        let lazy = PhotoScanLazyFlattenModel(load: { model })
        expect(!lazy.hasStartedLoading && lazy.loadCount == 0, "lazy model not loaded when made")
        let a = await lazy.run(input), b = await lazy.run(input)
        expect(lazy.loadCount == 1, "lazy model loads on first use, once (\(lazy.loadCount))")
        // Compare coordinates on the model's input image. FP16 kernels need not
        // generate bit-identical floats, but even the largest drift must be subpixel.
        let plane = UVDoc.gridW * UVDoc.gridH
        if let a, let b, a.count == 2 * plane, a.count == b.count {
            var maxDrift: Float = 0
            for i in a.indices {
                let pixels = Float(i < plane ? w - 1 : h - 1)
                maxDrift = max(maxDrift, abs(a[i] - b[i]) * pixels / 2)
            }
            print("lazy model peak drift in input pixels: \(maxDrift)")
            expect(maxDrift.isFinite && maxDrift < 1, "repeated prediction drift \(maxDrift) pixels")
        } else { expect(false, "lazy model must return two complete, finite grids") }
        let broken = PhotoScanLazyFlattenModel(load: { nil })
        expect(await broken.run(input) == nil && broken.loadCount == 1, "a failed load answers nil (the core falls back to its own flatten)")
        // through the session: one bowed photo with the model on
        let base = tempDir("model")
        let session = PhotoScanSession(recognizer: StubRecognizer(), model: model, deepFlatten: true, baseDirectory: base)
        session.addPhotos([URL(fileURLWithPath: root + "manual-bowed.png"), URL(fileURLWithPath: root + "manual-flat.png")])
        await session.waitUntilIdle()
        expect(session.pages.count >= 2 && session.pages.allSatisfy { fileExists($0.outputFile) }, "model run produced pages: \(session.pages.count)")
        print("model run: deep flags \(session.pages.map(\.deep))")
        // and the switch: model off -> never deep
        let off = PhotoScanSession(recognizer: StubRecognizer(), model: model, deepFlatten: false, baseDirectory: base)
        off.addPhotos([URL(fileURLWithPath: root + "manual-bowed.png")])
        await off.waitUntilIdle()
        expect(!off.pages.isEmpty && off.pages.allSatisfy { !$0.deep }, "deepFlatten off -> no model use")
        session.discard(); off.discard()
        try? await Task.sleep(nanoseconds: 500_000_000)
        try? FileManager.default.removeItem(at: base)
    }

    // MARK: -

    static func main() async {
        testImageIO()
        testPrintedEdges()
        await testSession()
        await testModel()
        print("photo-scan: \(checks - failures)/\(checks) checks passed")
        if failures > 0 { exit(1) }
    }
}
