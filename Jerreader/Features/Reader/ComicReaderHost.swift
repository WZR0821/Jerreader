import CoreGraphics
import ImageIO
import OSLog
import SwiftUI
import UIKit
@preconcurrency import ReadiumShared

// 漫画阅读页（2.2.0）：一页一张图，可左右翻页（日漫从右往左）、双指或双击放大。
// 点一下气泡就在本机找出这块字、识别、交给现有的译文卡片；长按拖出一个框可以
// 手动框选。原图不动，译文只在卡片里。

// MARK: - Page images

/// Decodes page images at most `maxPixelSide` on their long side; a long
/// strip (2.6.0: one side more than twice the other, such as an 800 × 12000
/// page of a vertical comic) by its short side instead, at most
/// `stripShortSide` across and `stripLongSide` long, so it stays as wide as
/// the screen shows it.
enum ComicImageDecoding {
    static let displayPixelSide = 2_400
    static let stripShortSide = 1_600
    static let stripLongSide = 16_384

    static func decode(_ data: Data, maxPixelSide: Int = displayPixelSide) -> CGImage? {
        guard let source = CGImageSourceCreateWithData(data as CFData, [kCGImageSourceShouldCache: false] as CFDictionary) else {
            return nil
        }
        var side = maxPixelSide
        if let size = pixelSize(of: source) {
            side = decodedLongSide(width: Int(size.width), height: Int(size.height), maxPixelSide: maxPixelSide)
        }
        return CGImageSourceCreateThumbnailAtIndex(source, 0, [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: side,
            kCGImageSourceShouldCacheImmediately: true,
        ] as CFDictionary)
    }

    /// The long side to decode a `width` × `height` picture at: `maxPixelSide`,
    /// unless the picture is a strip, which keeps its short side (up to
    /// `stripShortSide`). Never more than the picture itself.
    static func decodedLongSide(width: Int, height: Int, maxPixelSide: Int = displayPixelSide) -> Int {
        let long = max(width, height)
        let short = min(width, height)
        guard short > 0, long > short * 2 else { return maxPixelSide }
        let across = min(short, stripShortSide)
        let scaledLong = Int((Double(long) * Double(across) / Double(short)).rounded(.up))
        return min(max(maxPixelSide, scaledLong), stripLongSide)
    }

    /// A picture's size as it is shown (its orientation applied), from its
    /// header; `data` may be only the first part of the file.
    static func pixelSize(of data: Data, isComplete: Bool) -> CGSize? {
        let source = CGImageSourceCreateIncremental([kCGImageSourceShouldCache: false] as CFDictionary)
        CGImageSourceUpdateData(source, data as CFData, isComplete)
        return pixelSize(of: source)
    }

    private static func pixelSize(of source: CGImageSource) -> CGSize? {
        guard let properties = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
              let width = (properties[kCGImagePropertyPixelWidth] as? NSNumber)?.doubleValue,
              let height = (properties[kCGImagePropertyPixelHeight] as? NSNumber)?.doubleValue,
              width > 0, height > 0
        else { return nil }
        // EXIF orientations 5–8 turn the picture a quarter.
        let orientation = (properties[kCGImagePropertyOrientation] as? NSNumber)?.intValue ?? 1
        return orientation >= 5 ? CGSize(width: height, height: width) : CGSize(width: width, height: height)
    }
}

/// Where a comic's pages come from. Pages are read and decoded off the
/// main actor.
protocol ComicPageSource: AnyObject, Sendable {
    var pageCount: Int { get }
    func image(at index: Int) async -> CGImage?
    /// A page's size in pixels as shown, without decoding it (2.6.0: the
    /// vertical strip lays pages out before their pictures arrive).
    func pixelSize(at index: Int) async -> CGSize?
}

/// A CBZ (or any image publication): one reading-order resource a page.
/// The publication is only read, as the importer reads it off the main actor.
final class ComicPublicationImageSource: ComicPageSource, @unchecked Sendable {
    private let publication: Publication
    private let links: [ReadiumShared.Link]

    init(publication: Publication) {
        self.publication = publication
        links = publication.readingOrder
    }

    var pageCount: Int { links.count }

    func image(at index: Int) async -> CGImage? {
        guard links.indices.contains(index),
              let resource = publication.get(links[index]),
              let data = try? await resource.read().get()
        else { return nil }
        return ComicImageDecoding.decode(data)
    }

    /// The header first (the first 128 KB hold it in nearly every picture),
    /// the whole picture only when they do not.
    func pixelSize(at index: Int) async -> CGSize? {
        guard links.indices.contains(index), let resource = publication.get(links[index]) else { return nil }
        if let head = try? await resource.read(range: 0 ..< 131_072).get(),
           let size = ComicImageDecoding.pixelSize(of: head, isComplete: false)
        {
            return size
        }
        guard let data = try? await resource.read().get() else { return nil }
        return ComicImageDecoding.pixelSize(of: data, isComplete: true)
    }
}

/// A PDF read as a comic: each page drawn as a picture, off the main thread.
actor ComicPDFRenderer {
    private let url: URL
    private var document: CGPDFDocument?

    init(url: URL) {
        self.url = url
    }

    func pageCount() -> Int {
        open()?.numberOfPages ?? 0
    }

    /// A page's size in points, its rotation applied.
    func pageSize(index: Int) -> CGSize? {
        guard let page = open()?.page(at: index + 1) else { return nil }
        let box = page.getBoxRect(.cropBox)
        let rotation = ((page.rotationAngle % 360) + 360) % 360
        let natural = rotation % 180 == 0 ? box.size : CGSize(width: box.height, height: box.width)
        guard natural.width > 0, natural.height > 0 else { return nil }
        return natural
    }

    func render(index: Int, maxPixelSide: Int) -> CGImage? {
        guard let page = open()?.page(at: index + 1) else { return nil }
        let box = page.getBoxRect(.cropBox)
        let rotation = ((page.rotationAngle % 360) + 360) % 360
        let natural = rotation % 180 == 0 ? box.size : CGSize(width: box.height, height: box.width)
        guard natural.width > 0, natural.height > 0 else { return nil }
        let scale = CGFloat(maxPixelSide) / max(natural.width, natural.height)
        let width = max(Int((natural.width * scale).rounded()), 1)
        let height = max(Int((natural.height * scale).rounded()), 1)
        guard let context = CGContext(
            data: nil,
            width: width,
            height: height,
            bitsPerComponent: 8,
            bytesPerRow: 0,
            space: CGColorSpaceCreateDeviceRGB(),
            bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue
        ) else { return nil }
        context.setFillColor(CGColor(red: 1, green: 1, blue: 1, alpha: 1))
        context.fill(CGRect(x: 0, y: 0, width: width, height: height))
        context.interpolationQuality = .high
        context.scaleBy(x: scale, y: scale)
        // The drawing transform applies the page's own rotation; it never
        // scales up, which the context's scale above already did.
        context.concatenate(page.getDrawingTransform(
            .cropBox,
            rect: CGRect(origin: .zero, size: natural),
            rotate: 0,
            preserveAspectRatio: true
        ))
        context.drawPDFPage(page)
        return context.makeImage()
    }

    private func open() -> CGPDFDocument? {
        if document == nil {
            document = CGPDFDocument(url as CFURL)
        }
        return document
    }
}

final class ComicPDFPageSource: ComicPageSource {
    private let renderer: ComicPDFRenderer
    let pageCount: Int

    init(url: URL, pageCount: Int) {
        renderer = ComicPDFRenderer(url: url)
        self.pageCount = pageCount
    }

    func image(at index: Int) async -> CGImage? {
        // A strip-shaped page is drawn `stripShortSide` across (2.6.0).
        var side = ComicImageDecoding.displayPixelSide
        if let size = await renderer.pageSize(index: index) {
            let long = max(size.width, size.height)
            let short = min(size.width, size.height)
            if short > 0, long > short * 2 {
                let scaled = Int((long * CGFloat(ComicImageDecoding.stripShortSide) / short).rounded(.up))
                side = min(max(side, scaled), ComicImageDecoding.stripLongSide)
            }
        }
        return await renderer.render(index: index, maxPixelSide: side)
    }

    func pixelSize(at index: Int) async -> CGSize? {
        await renderer.pageSize(index: index)
    }
}

// MARK: - One page

/// What the page outlines for a block of text (2.5.0), in unit coordinates
/// of the page: its lines (columns) and the furigana beside them, drawn as
/// one filled shape with a single stroke round the outside; or, for
/// lettering with no lines to follow (a sound effect, a window read round
/// the finger), a rounded box round its glyphs.
struct ComicSelectionShape: Equatable {
    var lines: [CGRect]
    var furigana: [CGRect]
    var isVertical: Bool
    /// When set, drawn as a rounded box round this instead of the lines.
    var box: CGRect?

    init(lines: [CGRect], furigana: [CGRect] = [], isVertical: Bool, box: CGRect? = nil) {
        self.lines = lines
        self.furigana = furigana
        self.isVertical = isVertical
        self.box = box
    }

    init(block: MangaReadBlock) {
        if block.isSoundEffect || block.lines.isEmpty {
            self.init(lines: [], isVertical: block.isVertical, box: block.textBounds)
        } else {
            self.init(lines: block.lines.map(\.bounds), furigana: block.furigana, isVertical: block.isVertical)
        }
    }

    /// The pieces `range` of a long-press selection, with their furigana.
    init(target: MangaSelectionTarget, range: ClosedRange<Int>) {
        self.init(
            lines: Array(target.segments[range]),
            furigana: target.furigana(of: range),
            isVertical: target.block.isVertical
        )
    }

    /// The outline in a view `size` big that shows the whole page: computed
    /// there, never in unit coordinates, whose two axes have different
    /// scales and would bend the rounded corners (2.5.0).
    func path(in size: CGSize) -> CGPath? {
        guard size.width > 0, size.height > 0 else { return nil }
        func scaled(_ unit: CGRect) -> CGRect {
            CGRect(
                x: unit.minX * size.width,
                y: unit.minY * size.height,
                width: unit.width * size.width,
                height: unit.height * size.height
            )
        }
        if let box {
            let rect = scaled(box)
            guard rect.width > 0, rect.height > 0 else { return nil }
            // A sound effect: about a fifth of its lettering's short side as
            // padding and corner, as the comic outline pads its glyphs.
            let side = min(rect.width, rect.height)
            let padding = min(max(side * 0.08, 2), 6)
            let padded = rect.insetBy(dx: -padding, dy: -padding)
            let radius = min(max(side * 0.12, 3), 10, min(padded.width, padded.height) / 2)
            return UIBezierPath(roundedRect: padded, cornerRadius: radius).cgPath
        }
        let base = lines.map(scaled).filter { $0.width > 0 && $0.height > 0 }
        guard !base.isEmpty else { return nil }
        // Each reading goes with the line (column) nearest it across the lines.
        let annotations = furigana.map(scaled).compactMap { rect -> ReaderSelectionOutline.Annotation? in
            guard rect.width > 0, rect.height > 0 else { return nil }
            var best = 0
            var bestDistance = CGFloat.infinity
            for (index, line) in base.enumerated() {
                let distance = isVertical ? abs(line.midX - rect.midX) : abs(line.midY - rect.midY)
                if distance < bestDistance {
                    bestDistance = distance
                    best = index
                }
            }
            return ReaderSelectionOutline.Annotation(baseIndices: [best], rects: [rect])
        }
        let result = ReaderSelectionOutline.outline(
            base: base,
            annotations: annotations,
            vertical: isVertical,
            options: .init(mode: .comic)
        )
        guard !result.rings.isEmpty else { return nil }
        return ReaderSelectionOutline.cgPath(result.rings)
    }
}

/// The colours and strokes of what a comic page outlines (2.5.0). Android's
/// comic overlay uses the same numbers.
enum ComicSelectionColors {
    /// The located block while it is read (定位预览): fill and stroke alpha
    /// over the palette's colours, and its dash (on, off), in points on screen.
    static let previewFillAlpha: CGFloat = 0.12
    static let previewStrokeAlpha: CGFloat = 0.8
    static let previewDash: [CGFloat] = [4, 3]
    /// The box being dragged (框选框): fill alpha, its stroke at full alpha.
    static let boxFillAlpha: CGFloat = 0.18
    static let boxDash: [CGFloat] = [6, 4]
    /// The balloons the page scan found (预扫标记): the light palette's
    /// stroke, whatever selection colour the reader chose.
    static let markerStrokeAlpha: CGFloat = 0.55
    static let markerDash: [CGFloat] = [5, 4]
    /// Stroke widths in points on screen, whatever the zoom.
    static let highlightLineWidth: CGFloat = 1
    static let previewLineWidth: CGFloat = 1
    static let markerLineWidth: CGFloat = 1.5
    static let boxLineWidth: CGFloat = 2
    /// Markers and the dragged box are padded by this many points; their corners.
    static let rectPadding: CGFloat = 3
    static let markerCornerRadius: CGFloat = 8
    static let boxCornerRadius: CGFloat = 2

    /// The selection colours of a comic: worked out on the light theme (the
    /// page is white paper), in the reader's own selection colour when one
    /// is set; a custom page background never counts.
    static func palette(customSelectionColorHex: String) -> ReaderSelectionVisualPalette {
        ReaderSelectionVisualStyle.palette(
            theme: .light,
            customBackgroundHex: "",
            customSelectionColorHex: customSelectionColorHex
        )
    }
}

/// Draws the block being translated, the balloons the scan found and the
/// box being dragged, in unit coordinates of the page. Never takes touches.
final class ComicOverlayView: UIView {
    /// The text on the card, or the words or lines a long press selected:
    /// one outline round its lines and furigana (2.5.0; 2.2.3 drew each
    /// line alone, and never the whole balloon, so the drawing beside stays
    /// clear).
    var highlight: ComicSelectionShape? {
        didSet {
            guard highlight != oldValue else { return }
            stopTapEffect()
            setNeedsLayout()
        }
    }
    /// Where a tap is being read, before there is any text (2.2.3 §4).
    var preview: ComicSelectionShape? { didSet { if preview != oldValue { setNeedsLayout() } } }
    var markers: [CGRect] = [] { didSet { setNeedsLayout() } }
    var selection: CGRect? { didSet { setNeedsLayout() } }
    var zoomScale: CGFloat = 1 { didSet { setNeedsLayout() } }
    /// 2.5.0: worked out on the light theme whatever the app's theme (the
    /// page under it is white paper), in the reader's own selection colour
    /// when one is set (`ComicSelectionColors.palette`).
    var palette: ReaderSelectionVisualPalette = .light { didSet { applyColors() } }

    private let highlightLayer = CAShapeLayer()
    private let previewLayer = CAShapeLayer()
    private let markerLayer = CAShapeLayer()
    private let selectionLayer = CAShapeLayer()
    /// The outlines last made, for the size they were made at: zooming only
    /// changes the stroke width, not the outline.
    private var highlightPath: (shape: ComicSelectionShape, size: CGSize, path: CGPath?)?
    private var previewPath: (shape: ComicSelectionShape, size: CGSize, path: CGPath?)?
    private var tapSpread: CALayer?
    private var tapSize: CGSize = .zero

    override init(frame: CGRect) {
        super.init(frame: frame)
        isUserInteractionEnabled = false
        backgroundColor = .clear
        for shape in [markerLayer, previewLayer, highlightLayer, selectionLayer] {
            layer.addSublayer(shape)
        }
        markerLayer.fillColor = UIColor.clear.cgColor
        markerLayer.lineDashPattern = ComicSelectionColors.markerDash.map { NSNumber(value: Double($0)) }
        previewLayer.lineDashPattern = ComicSelectionColors.previewDash.map { NSNumber(value: Double($0)) }
        selectionLayer.lineDashPattern = ComicSelectionColors.boxDash.map { NSNumber(value: Double($0)) }
        applyColors()
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    private func applyColors() {
        highlightLayer.fillColor = palette.fill.cgColor
        highlightLayer.strokeColor = palette.stroke.cgColor
        previewLayer.fillColor = palette.fill.withAlphaComponent(ComicSelectionColors.previewFillAlpha).cgColor
        previewLayer.strokeColor = palette.stroke.withAlphaComponent(ComicSelectionColors.previewStrokeAlpha).cgColor
        markerLayer.strokeColor = ReaderSelectionVisualPalette.light.stroke
            .withAlphaComponent(ComicSelectionColors.markerStrokeAlpha).cgColor
        selectionLayer.fillColor = palette.fill.withAlphaComponent(ComicSelectionColors.boxFillAlpha).cgColor
        selectionLayer.strokeColor = palette.stroke.cgColor
    }

    /// 3.0.0 SPEC 9.4: the highlight takes its colour from `unit` (0 to 1 of
    /// the page) outwards. The picture is never washed.
    func playTapEffect(at unit: CGPoint, characters: Int) {
        stopTapEffect()
        layoutIfNeeded()
        guard let highlight else { return }
        let size = bounds.size
        let lines = (highlight.box.map { [$0] } ?? highlight.lines).map { line in
            CGRect(
                x: line.minX * size.width, y: line.minY * size.height,
                width: line.width * size.width, height: line.height * size.height
            )
        }
        tapSize = size
        tapSpread = ReaderTapEffect.spread(
            over: highlightLayer,
            lines: lines,
            tap: CGPoint(x: unit.x * size.width, y: unit.y * size.height),
            vertical: highlight.box == nil && highlight.isVertical,
            characters: characters,
            rippleRadius: 28 / max(zoomScale, 1)
        )
    }

    private func stopTapEffect() {
        ReaderTapEffect.stop(tapSpread, over: highlightLayer)
        tapSpread = nil
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        let size = bounds.size
        if tapSpread != nil, size != tapSize { stopTapEffect() }
        let scale = max(zoomScale, 1)
        func path(_ unit: CGRect, radius: CGFloat) -> CGPath {
            let rect = CGRect(
                x: unit.minX * size.width,
                y: unit.minY * size.height,
                width: unit.width * size.width,
                height: unit.height * size.height
            ).insetBy(dx: -ComicSelectionColors.rectPadding / scale, dy: -ComicSelectionColors.rectPadding / scale)
            return UIBezierPath(roundedRect: rect, cornerRadius: radius / scale).cgPath
        }
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        for shape in [markerLayer, previewLayer, highlightLayer, selectionLayer] {
            shape.frame = bounds
        }
        // About one point on screen however far the page is zoomed (2.5.0).
        highlightLayer.lineWidth = ComicSelectionColors.highlightLineWidth / scale
        previewLayer.lineWidth = ComicSelectionColors.previewLineWidth / scale
        markerLayer.lineWidth = ComicSelectionColors.markerLineWidth / scale
        selectionLayer.lineWidth = ComicSelectionColors.boxLineWidth / scale
        if let highlight {
            if highlightPath?.shape != highlight || highlightPath?.size != size {
                highlightPath = (highlight, size, highlight.path(in: size))
            }
            highlightLayer.path = highlightPath?.path
        } else {
            highlightPath = nil
            highlightLayer.path = nil
        }
        if let preview {
            if previewPath?.shape != preview || previewPath?.size != size {
                previewPath = (preview, size, preview.path(in: size))
            }
            previewLayer.path = previewPath?.path
        } else {
            previewPath = nil
            previewLayer.path = nil
        }
        let markerPath = CGMutablePath()
        for marker in markers {
            markerPath.addPath(path(marker, radius: ComicSelectionColors.markerCornerRadius))
        }
        markerLayer.path = markers.isEmpty ? nil : markerPath
        selectionLayer.path = selection.map { path($0, radius: ComicSelectionColors.boxCornerRadius) }
        CATransaction.commit()
    }
}

/// What 整页翻译 lays over a page (2.5.0): one picture a block, the text
/// wiped and the translation set in its place, laid out by unit coordinates
/// under the overlay, so it zooms and pans with the page. The page picture
/// itself is never changed.
final class ComicPageTranslationLayerView: UIView {
    private var tileViews: [UIImageView] = []

    var tiles: [ComicPageTile] = [] {
        didSet {
            let old = oldValue.map { ObjectIdentifier($0.image) }
            let new = tiles.map { ObjectIdentifier($0.image) }
            guard old != new else { return }
            rebuild()
        }
    }

    override init(frame: CGRect) {
        super.init(frame: frame)
        isUserInteractionEnabled = false
        backgroundColor = .clear
        isAccessibilityElement = false
        accessibilityIgnoresInvertColors = true
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    private func rebuild() {
        tileViews.forEach { $0.removeFromSuperview() }
        tileViews = tiles.map { tile in
            let view = UIImageView(image: UIImage(cgImage: tile.image))
            view.contentMode = .scaleToFill
            view.accessibilityIgnoresInvertColors = true
            addSubview(view)
            return view
        }
        setNeedsLayout()
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        for (view, tile) in zip(tileViews, tiles) {
            let unit = tile.unitFrame
            view.frame = CGRect(
                x: unit.minX * bounds.width,
                y: unit.minY * bounds.height,
                width: unit.width * bounds.width,
                height: unit.height * bounds.height
            )
        }
    }
}

/// Keeps double-tap zoom out of the page-turn edges while the page is not
/// zoomed in, so a tap there is a single tap at once instead of waiting for
/// a second one, and two quick taps there turn two pages. Not the scroll
/// view itself: that is already the delegate of its own pan and pinch.
@MainActor
private final class ComicTapArbiter: NSObject, UIGestureRecognizerDelegate {
    weak var pageView: ComicPageView?

    func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer, shouldReceive touch: UITouch) -> Bool {
        guard let pageView else { return true }
        // A selection handle takes its own touches (2.2.3 §7).
        if pageView.isOnSelectionHandle(touch.location(in: pageView)) { return false }
        guard gestureRecognizer.tapsRequired == 2, !pageView.isZoomedIn else { return true }
        return !pageView.isInPageTurnZone(touch.location(in: pageView))
    }
}

private extension UIGestureRecognizer {
    /// 2 for the page's double tap, 1 for everything else.
    var tapsRequired: Int {
        (self as? UITapGestureRecognizer)?.numberOfTapsRequired ?? 1
    }
}

/// One end of a text selection on a comic page (2.2.3 §7): a knob on a
/// stem, with a touch area of 44 points. Adjustable with VoiceOver.
@MainActor
final class ComicSelectionHandle: UIView {
    enum End { case start, end }

    let end: End
    /// VoiceOver's swipe up or down: one piece further or back.
    var onAdjust: ((Int) -> Void)?
    private let knob = UIView()
    private let stem = UIView()

    init(end: End) {
        self.end = end
        super.init(frame: CGRect(x: 0, y: 0, width: 44, height: 44))
        backgroundColor = .clear
        for part in [stem, knob] {
            part.isUserInteractionEnabled = false
            addSubview(part)
        }
        knob.layer.cornerRadius = 6
        isAccessibilityElement = true
        accessibilityLabel = end == .start ? "选区起点" : "选区终点"
        accessibilityTraits = .adjustable
        accessibilityHint = "上下轻扫，按词或按行调整选区"
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    var color: UIColor = .systemBlue {
        didSet {
            knob.backgroundColor = color
            stem.backgroundColor = color
        }
    }

    /// Placed at the corner of the selection it marks: the knob above the
    /// start, below the end.
    func place(at corner: CGPoint, lineHeight: CGFloat) {
        let stemHeight = max(min(lineHeight, 40), 14)
        center = CGPoint(x: corner.x, y: end == .start ? corner.y - 6 : corner.y + 6)
        let mid = CGPoint(x: bounds.midX, y: bounds.midY)
        knob.frame = CGRect(x: mid.x - 6, y: mid.y - 6, width: 12, height: 12)
        stem.frame = end == .start
            ? CGRect(x: mid.x - 1, y: mid.y, width: 2, height: stemHeight)
            : CGRect(x: mid.x - 1, y: mid.y - stemHeight, width: 2, height: stemHeight)
    }

    override func point(inside point: CGPoint, with event: UIEvent?) -> Bool {
        bounds.insetBy(dx: -4, dy: -4).contains(point)
    }

    override func accessibilityIncrement() {
        onAdjust?(1)
    }

    override func accessibilityDecrement() {
        onAdjust?(-1)
    }
}

/// One page: the picture in a zooming scroll view.
@MainActor
final class ComicPageView: UIScrollView, UIScrollViewDelegate {
    let imageView = UIImageView()
    /// 整页翻译's tiles (2.5.0), between the picture and the overlay.
    let translationLayer = ComicPageTranslationLayerView()
    let overlay = ComicOverlayView()

    /// A single tap: the unit point on the page (nil off the picture) and
    /// the point in this view.
    var onTap: ((CGPoint?, CGPoint) -> Void)?
    /// A box dragged after a long press, in unit coordinates.
    var onBoxSelected: ((CGRect) -> Void)?
    /// The page moved under the finger (zoom or pan).
    var onGeometryChange: (() -> Void)?
    /// A box drag began (true) or ended (false), so page turning can pause.
    var onBoxDragActive: ((Bool) -> Void)?
    /// Whether a point in the superview (as `onTap` reports it) is in an
    /// edge that turns the page.
    var isPageTurnZone: ((CGPoint) -> Bool)?
    /// A long press began at a unit point (2.2.3 §7); the reader answers
    /// with `beginTextSelection` when there is text to select there.
    var onLongPressBegan: ((CGPoint) -> Void)?
    /// A text selection was made or changed and the finger lifted: read it.
    var onTextSelectionEnded: ((MangaSelectionTarget, CGPoint, ClosedRange<Int>) -> Void)?
    /// The text selection's range changed while a finger moves (highlight only).
    var onTextSelectionChanged: (() -> Void)?

    /// A page of the vertical strip (2.6.0 竖向条漫): it fills its frame and
    /// neither scrolls nor zooms by itself; the strip does both.
    var isInStrip = false {
        didSet {
            guard isInStrip != oldValue else { return }
            maximumZoomScale = isInStrip ? 1 : 4
            setZoomScale(1, animated: false)
            isScrollEnabled = !isInStrip
            pinchGestureRecognizer?.isEnabled = !isInStrip
            // The strip does not zoom: a tap need not wait for a second one.
            doubleTapRecognizer?.isEnabled = !isInStrip
            restorePan()
            fittedForSize = .zero
            setNeedsLayout()
        }
    }
    /// A double tap on a page of the strip, which zooms the whole strip.
    var onStripDoubleTap: ((UITapGestureRecognizer) -> Void)?

    private var fittedForSize: CGSize = .zero
    private var doubleTapRecognizer: UITapGestureRecognizer?
    private var dragStart: CGPoint?
    private let tapArbiter = ComicTapArbiter()
    /// 框选 (2.2.3 §4): the next drag on the page draws a box, without a long press.
    private let boxPan = UIPanGestureRecognizer()
    var isBoxModeArmed = false {
        didSet {
            boxPan.isEnabled = isBoxModeArmed
            restorePan()
        }
    }

    /// The page's own panning: off while 框选 is armed, and always in a strip.
    private func restorePan() {
        panGestureRecognizer.isEnabled = !isBoxModeArmed && !isInStrip
    }

    /// The words or lines a long press selected, the press's unit point,
    /// and the pieces chosen (2.2.3 §7).
    private(set) var textSelection: (target: MangaSelectionTarget, anchor: CGPoint, range: ClosedRange<Int>)?
    /// The end a finger is extending: the long press itself, or a handle.
    private var extending: ComicSelectionHandle.End?
    private let startHandle = ComicSelectionHandle(end: .start)
    private let endHandle = ComicSelectionHandle(end: .end)
    private var loupe: UITextLoupeSession?

    var image: UIImage? {
        get { imageView.image }
        set {
            imageView.image = newValue
            fittedForSize = .zero
            setNeedsLayout()
        }
    }

    override init(frame: CGRect) {
        super.init(frame: frame)
        delegate = self
        minimumZoomScale = 1
        maximumZoomScale = 4
        bouncesZoom = true
        showsHorizontalScrollIndicator = false
        showsVerticalScrollIndicator = false
        contentInsetAdjustmentBehavior = .never
        decelerationRate = .fast
        backgroundColor = .clear
        imageView.contentMode = .scaleToFill
        imageView.isUserInteractionEnabled = false
        imageView.accessibilityIgnoresInvertColors = true
        addSubview(imageView)
        translationLayer.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        translationLayer.isHidden = true
        imageView.addSubview(translationLayer)
        overlay.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        imageView.addSubview(overlay)

        let doubleTap = UITapGestureRecognizer(target: self, action: #selector(handleDoubleTap(_:)))
        doubleTap.numberOfTapsRequired = 2
        tapArbiter.pageView = self
        doubleTap.delegate = tapArbiter
        doubleTap.isEnabled = !isInStrip
        doubleTapRecognizer = doubleTap
        addGestureRecognizer(doubleTap)
        let tap = UITapGestureRecognizer(target: self, action: #selector(handleTap(_:)))
        tap.require(toFail: doubleTap)
        addGestureRecognizer(tap)
        let press = UILongPressGestureRecognizer(target: self, action: #selector(handleLongPress(_:)))
        press.minimumPressDuration = 0.35
        press.allowableMovement = 12
        press.delegate = tapArbiter
        addGestureRecognizer(press)
        boxPan.addTarget(self, action: #selector(handleBoxPan(_:)))
        boxPan.maximumNumberOfTouches = 1
        boxPan.isEnabled = false
        addGestureRecognizer(boxPan)

        for handle in [startHandle, endHandle] {
            handle.isHidden = true
            let drag = UIPanGestureRecognizer(target: self, action: #selector(handleHandleDrag(_:)))
            drag.maximumNumberOfTouches = 1
            handle.addGestureRecognizer(drag)
            handle.onAdjust = { [weak self, weak handle] step in
                guard let self, let handle else { return }
                self.adjustSelection(end: handle.end, by: step)
            }
            addSubview(handle)
        }

        isAccessibilityElement = true
        accessibilityTraits = .image
        accessibilityIdentifier = "comic-page"
        accessibilityHint = "轻点对白翻译；长按文字选一个词或一行，拖动两端调整；长按空白处后拖动可以框选文字"
    }

    /// Lays 整页翻译's tiles over the page (2.5.0); `visible` false shows the
    /// picture as it is (原图), the tiles kept for 译文.
    func showTranslation(_ tiles: [ComicPageTile], visible: Bool) {
        translationLayer.tiles = tiles
        let shown = visible && !tiles.isEmpty
        translationLayer.isHidden = !shown
        accessibilityValue = tiles.isEmpty ? nil : shown ? "正在显示译文" : "正在显示原图"
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        if fittedForSize != bounds.size {
            fitImage()
        }
        centerContent()
        placeHandles()
    }

    /// The scroll view does not pan or zoom from a selection handle.
    override func gestureRecognizerShouldBegin(_ gestureRecognizer: UIGestureRecognizer) -> Bool {
        if gestureRecognizer === panGestureRecognizer || gestureRecognizer === pinchGestureRecognizer,
           isOnSelectionHandle(gestureRecognizer.location(in: self))
        {
            return false
        }
        return super.gestureRecognizerShouldBegin(gestureRecognizer)
    }

    private func fitImage() {
        fittedForSize = bounds.size
        setZoomScale(1, animated: false)
        if isInStrip {
            // The strip sizes the page to its picture: filled edge to edge,
            // so pages meet without a hairline between them.
            imageView.frame = CGRect(origin: .zero, size: bounds.size)
            translationLayer.frame = imageView.bounds
            overlay.frame = imageView.bounds
            contentSize = bounds.size
            centerContent()
            return
        }
        guard let size = imageView.image?.size, size.width > 0, size.height > 0,
              bounds.width > 0, bounds.height > 0
        else {
            imageView.frame = .zero
            contentSize = .zero
            return
        }
        let scale = min(bounds.width / size.width, bounds.height / size.height)
        let fitted = CGSize(width: floor(size.width * scale), height: floor(size.height * scale))
        imageView.frame = CGRect(origin: .zero, size: fitted)
        translationLayer.frame = imageView.bounds
        overlay.frame = imageView.bounds
        contentSize = fitted
        centerContent()
    }

    private func centerContent() {
        let horizontal = max((bounds.width - contentSize.width) / 2, 0)
        let vertical = max((bounds.height - contentSize.height) / 2, 0)
        let inset = UIEdgeInsets(top: vertical, left: horizontal, bottom: vertical, right: horizontal)
        if contentInset != inset {
            contentInset = inset
        }
    }

    func viewForZooming(in scrollView: UIScrollView) -> UIView? {
        imageView
    }

    func scrollViewDidZoom(_ scrollView: UIScrollView) {
        centerContent()
        overlay.zoomScale = zoomScale
        placeHandles()
        onGeometryChange?()
    }

    func scrollViewDidScroll(_ scrollView: UIScrollView) {
        placeHandles()
        onGeometryChange?()
    }

    var isZoomedIn: Bool { zoomScale > 1.01 }

    /// Whether a point in this view is in an edge that turns the page.
    func isInPageTurnZone(_ point: CGPoint) -> Bool {
        isPageTurnZone?(convert(point, to: superview)) ?? false
    }

    func resetZoom() {
        setZoomScale(1, animated: false)
    }

    /// The unit point of the page under `point` (in this view), nil off it.
    func unitPoint(at point: CGPoint) -> CGPoint? {
        let local = imageView.convert(point, from: self)
        let size = imageView.bounds.size
        guard size.width > 0, size.height > 0,
              local.x >= 0, local.y >= 0, local.x <= size.width, local.y <= size.height
        else { return nil }
        return CGPoint(x: local.x / size.width, y: local.y / size.height)
    }

    /// A unit rect of the page in window coordinates, as it is drawn now.
    func frameInWindow(unitRect: CGRect) -> CGRect {
        let size = imageView.bounds.size
        let rect = CGRect(
            x: unitRect.minX * size.width,
            y: unitRect.minY * size.height,
            width: unitRect.width * size.width,
            height: unitRect.height * size.height
        )
        return imageView.convert(rect, to: nil)
    }

    @objc private func handleTap(_ gesture: UITapGestureRecognizer) {
        let point = gesture.location(in: self)
        if isOnSelectionHandle(point) { return }
        if isBoxModeArmed {
            // A tap instead of a drag: 框选 is put away.
            isBoxModeArmed = false
            onBoxDragActive?(false)
            return
        }
        onTap?(unitPoint(at: point), convert(point, to: superview))
    }

    // MARK: Text selection (2.2.3 §7)

    func isOnSelectionHandle(_ point: CGPoint) -> Bool {
        guard textSelection != nil else { return false }
        return [startHandle, endHandle].contains { !$0.isHidden && $0.frame.insetBy(dx: -4, dy: -4).contains(point) }
    }

    /// Shows a selection of the piece under a long press, if the press is
    /// still down and has not started dragging a box.
    func beginTextSelection(_ target: MangaSelectionTarget, anchor: CGPoint) {
        guard dragStart != nil, (overlay.selection.map { $0.width < 0.02 && $0.height < 0.02 } ?? true) else { return }
        overlay.selection = nil
        textSelection = (target, anchor, target.index ... target.index)
        extending = .end
        UISelectionFeedbackGenerator().selectionChanged()
        showSelection()
    }

    /// Takes the selection and its handles away.
    func clearTextSelection() {
        textSelection = nil
        extending = nil
        loupe?.invalidate()
        loupe = nil
        overlay.highlight = nil
        startHandle.isHidden = true
        endHandle.isHidden = true
    }

    private func showSelection() {
        guard let selection = textSelection else { return }
        overlay.highlight = ComicSelectionShape(target: selection.target, range: selection.range)
        overlay.preview = nil
        let color = overlay.palette.stroke
        startHandle.color = color
        endHandle.color = color
        startHandle.isHidden = false
        endHandle.isHidden = false
        placeHandles()
        onTextSelectionChanged?()
    }

    private func placeHandles() {
        guard let selection = textSelection else { return }
        let size = imageView.bounds.size
        guard size.width > 0, size.height > 0 else { return }
        let vertical = selection.target.block.isVertical
        let first = selection.target.segments[selection.range.lowerBound]
        let last = selection.target.segments[selection.range.upperBound]
        func point(_ x: CGFloat, _ y: CGFloat) -> CGPoint {
            imageView.convert(CGPoint(x: x * size.width, y: y * size.height), to: self)
        }
        // Horizontal text runs from the top left of the first piece to the
        // bottom right of the last; a column, from its top right down, the
        // next column to its left.
        let start = vertical ? point(first.maxX, first.minY) : point(first.minX, first.minY)
        let end = vertical ? point(last.minX, last.maxY) : point(last.maxX, last.maxY)
        let lineHeight = (vertical ? first.width * size.width : first.height * size.height) * zoomScale
        startHandle.place(at: start, lineHeight: lineHeight)
        endHandle.place(at: end, lineHeight: lineHeight)
    }

    /// Moves one end to the piece nearest a unit point; the other stays.
    private func extend(_ end: ComicSelectionHandle.End, to unit: CGPoint) {
        guard let selection = textSelection else { return }
        let piece = selection.target.nearestSegment(to: unit)
        let fixed = end == .start ? selection.range.upperBound : selection.range.lowerBound
        let range = min(piece, fixed) ... max(piece, fixed)
        guard range != selection.range else { return }
        textSelection = (selection.target, selection.anchor, range)
        UISelectionFeedbackGenerator().selectionChanged()
        showSelection()
    }

    private func adjustSelection(end: ComicSelectionHandle.End, by step: Int) {
        guard let selection = textSelection else { return }
        let count = selection.target.segments.count
        var lower = selection.range.lowerBound
        var upper = selection.range.upperBound
        if end == .start {
            lower = min(max(lower + step, 0), upper)
        } else {
            upper = max(min(upper + step, count - 1), lower)
        }
        guard lower ... upper != selection.range else { return }
        textSelection = (selection.target, selection.anchor, lower ... upper)
        showSelection()
        onTextSelectionEnded?(selection.target, selection.anchor, lower ... upper)
    }

    private func unitPointClamped(_ point: CGPoint) -> CGPoint {
        let local = imageView.convert(point, from: self)
        let size = imageView.bounds.size
        return CGPoint(
            x: min(max(local.x / max(size.width, 1), 0), 1),
            y: min(max(local.y / max(size.height, 1), 0), 1)
        )
    }

    @objc private func handleHandleDrag(_ gesture: UIPanGestureRecognizer) {
        guard let handle = gesture.view as? ComicSelectionHandle, textSelection != nil else { return }
        let point = gesture.location(in: self)
        switch gesture.state {
        case .began:
            extending = handle.end
            onBoxDragActive?(true)
            loupe = UITextLoupeSession.begin(at: point, fromSelectionWidgetView: handle, in: self)
        case .changed:
            extend(handle.end, to: unitPointClamped(point))
            loupe?.move(to: point, withCaretRect: handle.frame, trackingCaret: false)
        case .ended:
            finishExtending()
        default:
            finishExtending()
        }
    }

    private func finishExtending() {
        loupe?.invalidate()
        loupe = nil
        extending = nil
        onBoxDragActive?(false)
        if let selection = textSelection {
            onTextSelectionEnded?(selection.target, selection.anchor, selection.range)
        }
    }

    @objc private func handleBoxPan(_ gesture: UIPanGestureRecognizer) {
        // UIPan starts after its movement threshold. Recover the touch-down
        // position in the same image coordinates as the end of the drag.
        var point = gesture.location(in: imageView)
        if gesture.state == .began {
            let shift = gesture.translation(in: imageView)
            point.x -= shift.x
            point.y -= shift.y
        }
        dragBox(gesture.state, at: point)
        if gesture.state == .ended || gesture.state == .cancelled || gesture.state == .failed {
            isBoxModeArmed = false
        }
    }

    @objc private func handleDoubleTap(_ gesture: UITapGestureRecognizer) {
        if isInStrip {
            onStripDoubleTap?(gesture)
            return
        }
        if isZoomedIn {
            setZoomScale(1, animated: true)
            return
        }
        let point = gesture.location(in: imageView)
        let scale: CGFloat = 2.5
        let size = CGSize(width: bounds.width / scale, height: bounds.height / scale)
        zoom(to: CGRect(x: point.x - size.width / 2, y: point.y - size.height / 2, width: size.width, height: size.height), animated: true)
    }

    @objc private func handleLongPress(_ gesture: UILongPressGestureRecognizer) {
        // A long press on text selects its word or line; the press then
        // extends that end, and lifting reads it (2.2.3 §7).
        if textSelection != nil, extending == .end, dragStart != nil {
            switch gesture.state {
            case .changed:
                extend(.end, to: unitPointClamped(gesture.location(in: self)))
                return
            case .ended, .cancelled, .failed:
                dragStart = nil
                restorePan()
                finishExtending()
                return
            default:
                break
            }
        }
        if gesture.state == .began {
            clearTextSelection()
            let point = gesture.location(in: imageView)
            let size = imageView.bounds.size
            if size.width > 0, size.height > 0 {
                onLongPressBegan?(CGPoint(x: point.x / size.width, y: point.y / size.height))
            }
        }
        dragBox(gesture.state, at: gesture.location(in: imageView))
    }

    /// A box dragged on the page, in unit coordinates: after a long press,
    /// or any drag while 框选 is armed.
    private func dragBox(_ state: UIGestureRecognizer.State, at point: CGPoint) {
        let size = imageView.bounds.size
        guard size.width > 0, size.height > 0 else { return }
        func unit(_ p: CGPoint) -> CGPoint {
            CGPoint(x: min(max(p.x / size.width, 0), 1), y: min(max(p.y / size.height, 0), 1))
        }
        switch state {
        case .began:
            overlay.selection = nil
            dragStart = unit(point)
            panGestureRecognizer.isEnabled = false
            onBoxDragActive?(true)
            UISelectionFeedbackGenerator().selectionChanged()
        case .changed:
            guard let start = dragStart else { return }
            let end = unit(point)
            overlay.selection = CGRect(
                x: min(start.x, end.x), y: min(start.y, end.y),
                width: abs(end.x - start.x), height: abs(end.y - start.y)
            )
        case .ended:
            restorePan()
            onBoxDragActive?(false)
            defer { dragStart = nil }
            guard let start = dragStart else { return }
            let end = unit(point)
            let box = CGRect(x: min(start.x, end.x), y: min(start.y, end.y),
                             width: abs(end.x - start.x), height: abs(end.y - start.y))
            guard box.width * size.width * zoomScale >= 12, box.height * size.height * zoomScale >= 12 else {
                overlay.selection = nil
                return
            }
            onBoxSelected?(box)
        default:
            restorePan()
            onBoxDragActive?(false)
            dragStart = nil
            overlay.selection = nil
        }
    }
}

@MainActor
final class ComicPageViewController: UIViewController {
    let index: Int
    let pageView = ComicPageView()
    private let loader: @MainActor (Int) async -> UIImage?
    private var loadTask: Task<Void, Never>?
    private let spinner = UIActivityIndicatorView(style: .medium)
    private let failureStack = UIStackView()

    init(index: Int, loader: @escaping @MainActor (Int) async -> UIImage?) {
        self.index = index
        self.loader = loader
        super.init(nibName: nil, bundle: nil)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .clear
        pageView.frame = view.bounds
        pageView.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        view.addSubview(pageView)
        spinner.translatesAutoresizingMaskIntoConstraints = false
        spinner.hidesWhenStopped = true
        view.addSubview(spinner)

        let label = UILabel()
        label.text = "第 \(index + 1) 页图片无法读取"
        label.font = .preferredFont(forTextStyle: .subheadline)
        label.textColor = UIColor(JerreaderTheme.secondaryText)
        label.textAlignment = .center
        var buttonConfig = UIButton.Configuration.tinted()
        buttonConfig.title = "重新加载"
        buttonConfig.cornerStyle = .capsule
        let retryButton = UIButton(configuration: buttonConfig)
        retryButton.addTarget(self, action: #selector(retryLoad), for: .touchUpInside)
        failureStack.axis = .vertical
        failureStack.alignment = .center
        failureStack.spacing = 10
        failureStack.translatesAutoresizingMaskIntoConstraints = false
        failureStack.isHidden = true
        failureStack.addArrangedSubview(label)
        failureStack.addArrangedSubview(retryButton)
        view.addSubview(failureStack)

        NSLayoutConstraint.activate([
            spinner.centerXAnchor.constraint(equalTo: view.centerXAnchor),
            spinner.centerYAnchor.constraint(equalTo: view.centerYAnchor),
            failureStack.centerXAnchor.constraint(equalTo: view.centerXAnchor),
            failureStack.centerYAnchor.constraint(equalTo: view.centerYAnchor),
        ])
        pageView.accessibilityLabel = "第 \(index + 1) 页"
        load()
    }

    @objc private func retryLoad() {
        load()
    }

    private func load() {
        guard pageView.image == nil, loadTask == nil else { return }
        failureStack.isHidden = true
        spinner.startAnimating()
        loadTask = Task { [weak self] in
            guard let self else { return }
            let image = await loader(index)
            spinner.stopAnimating()
            pageView.image = image
            failureStack.isHidden = image != nil
            loadTask = nil
        }
    }

    deinit {
        loadTask?.cancel()
    }
}

// MARK: - The reader

@MainActor
final class ComicReaderViewController: UIViewController, PublicationReaderController,
    UIPageViewControllerDataSource, UIPageViewControllerDelegate, ReaderWindowTapGated
{
    var onLocationChange: ((Locator) -> Void)?
    var onSelectedText: ((ReaderSelectionPayload) -> Void)?
    var onSelectionFrameChange: ((CGRect?) -> Void)?
    var onContentTap: (() -> Void)?
    /// 2.10.0 SPEC 2.4: whether a window (the translation card) is on screen.
    /// A tap that reaches a page is outside it, since the window is a SwiftUI
    /// layer over the pages.
    var isWindowOpen: (() -> Bool)?
    /// 窗口打开时点别处; nil reads as 只关闭.
    var windowOutsideTapSetting: (() -> ReaderTapArbitration.OutsideTapSetting)?
    /// Milliseconds since the window closed, nil when it never has.
    var millisecondsSinceWindowClosed: (() -> Double?)?
    var onOutsideTapClose: (() -> Void)?
    var onReaderError: ((String) -> Void)?
    var onReaderActivityChange: ((String?) -> Void)?
    var onPaginationModeChange: ((Bool) -> Void)?
    var onAnnotationActivated: ((UUID) -> Void)?

    let isPaginated = true
    let supportsQuickSentenceTranslation = false

    var currentLocator: Locator? { locator(for: currentIndex) }

    let bookID: UUID
    /// The book's language, which the page is read with before there is any
    /// text (furigana, vertical columns); Japanese when it has no tag.
    private(set) var language: MangaTextLanguage
    /// The book's language tag; nil when it has none, and then each reading
    /// goes by the language it points to (`MangaTextLanguage.resolved`).
    private var bookLanguageTag: String?
    private let publication: Publication
    private let source: any ComicPageSource
    private let isPDF: Bool
    /// What the file says about the page direction (a stored layout, a
    /// declared right-to-left progression, a detected strip); nil when only
    /// the book's language decides.
    private let explicitDirection: ComicReadingDirection?
    private var detectedDirection: ComicReadingDirection
    private var textReader: MangaPageTextReader
    /// The page reader of another language a card was read again with
    /// (2.9.0), kept so choosing back and forth does not analyse the page
    /// again; cleared when the book's own language changes.
    private var rereaders: [MangaTextLanguage: MangaPageTextReader] = [:]
    private let stateStore: ComicBookStateStore
    /// The reader's 改字, 这不是字 and direction, each saved before the page
    /// acts on it (2.2.2).
    let stateEditor: ComicStateEditor
    /// The block each 改字 still waiting to be saved was made on, so the
    /// page's reading is corrected once it is.
    private var correctionBlocks: [ComicStateEditor.Action: MangaReadBlock] = [:]
    private let pageController: UIPageViewController
    private let instantTurn: Bool
    private var pageSwipes: [UISwipeGestureRecognizer] = []
    private var pageTurningEnabled = true
    private var warmPages: Task<Void, Never>?
    private var discardFolds = false
    /// 竖向条漫 (2.6.0): the pages as one strip scrolled up and down, in
    /// place of the page controller.
    private var strip: ComicWebtoonStripView?
    /// Reads the strip's page sizes, the pages round the one on screen first.
    private var stripSizeTask: Task<Void, Never>?
    /// The card should close (2.6.0): the strip was dragged, or scrolled a
    /// screen on, so its block would leave the place the card avoids.
    var onCardDismissRequest: (() -> Void)?
    private(set) var direction: ComicReadingDirection
    private(set) var currentIndex: Int
    private var palette: ReaderSelectionVisualPalette
    private var images: [Int: UIImage] = [:]
    private var imageOrder: [Int] = []
    private var imageLoads: [Int: Task<UIImage?, Never>] = [:]
    private var readTask: Task<Void, Never>?
    private var scanTask: Task<Void, Never>?
    private var noticeTask: Task<Void, Never>?
    private var flashTask: Task<Void, Never>?
    private static let boxHint = "拖出一个框，只框住要翻的字。"
    private var activeNotice: String?
    /// The block whose translation is on the card.
    private(set) var presented: (page: Int, block: MangaReadBlock)?
    /// The blocks read so far on the pages near the one on screen (the
    /// page scan's and the taps'), so an edge tap can tell at once whether
    /// it is on text or turns the page.
    private var knownBlockBounds: [Int: [CGRect]] = [:]
    // Only geometric outlines, never earlier crops from unrelated selections.
    private var manualEnclosures: (page: Int, bounds: [CGRect])?
    /// Where taps during a running animated turn have taken the reader; it
    /// is shown when that turn lands.
    private var queuedTurn: Int?
    private var curlDestination: Int?
    /// Until when an animated turn counts as running. The page controller
    /// reports its end; this bounds the wait should it never do so.
    private var turnAnimationDeadline: Date?
    /// The read a tap, box or selection asked for (2.2.3 §4). A result
    /// arriving for an older one is dropped, and only a read's own end
    /// takes its 正在识字… away.
    private struct ReadRequest: Equatable {
        let serial: Int
        let page: Int
    }
    private var readSerial = 0
    private var currentRead: ReadRequest?
    /// The tap whose reading is being handled (page, 0 to 1 of it), for the card's effect.
    private var tappedBalloon: (page: Int, point: CGPoint)?
    private var activityRead: ReadRequest?
    /// The block the read under way located, for 手输.
    private var locatedForRead: (page: Int, block: MangaReadBlock)?
    /// 正在识字… with 取消, 框选 and 手输 is shown (true) or gone (2.2.3 §4).
    var onComicReadActivityChange: ((Bool) -> Void)?

    // 整页翻译 (2.5.0); see the extension below.
    /// What 整页翻译 shows for the page on screen changed.
    var onPageTranslationStatusChange: ((ComicPageTranslationStatus) -> Void)?
    /// A page was read for 整页翻译: its confirmation can name the plan now.
    var onPageTranslationScanned: ((Int) -> Void)?
    /// What a service's error says, for 已停止整页翻译：….
    var describePageTranslationError: ((any Error) -> String)?
    /// A page asked about could not be read: the confirmation stops waiting for its plan.
    var onPageTranslationScanFailed: ((Int) -> Void)?
    /// The service the reader's settings name now: 本次阅读一直开着 makes it
    /// again before each page, so a change of settings counts from the next page.
    var makePageTranslationProvider: (() -> ComicPageTranslationProvider?)?
    /// The service and language the reader's settings name now: a page's
    /// translations are shown (tiles, card) only while they still match.
    var pageTranslationIdentity: (() -> ComicPageTranslationIdentity?)?
    /// A block of a page came back translated (2.10.0): the page, the block's
    /// text and region (0 to 1 of the page), its translation, and the service.
    /// The reader keeps it as a read sentence.
    var onPageSentenceTranslated: ((_ page: Int, _ sourceText: String, _ regionJSON: String?, _ translated: String, _ providerIdentifier: String, _ sourceLanguage: LanguageCode) -> Void)?
    /// A page as read for 整页翻译 and what it has been translated into.
    fileprivate final class PageTranslationRecord {
        var scan: ComicPageScanRecord
        var items: [ComicPageTranslationItem]
        /// Block key → final translation (the service's last answer, or what
        /// is kept on the device). Also holds blocks marked 这不是字, hidden.
        var texts: [String: String] = [:]
        /// Block key → translation still arriving: only drawn, never kept,
        /// never used by the card, dropped when the page's run stops.
        var provisional: [String: String] = [:]
        /// The service and language `texts` came from, and who answered.
        var source: ComicPageTranslationKey?
        var answeredBy: String?
        /// Block key → the text its tile was drawn with, and the tile.
        var drawn: [String: (text: String, tile: ComicPageTile)] = [:]
        /// Blocks already wiped at display resolution, by scan index.
        var erased: [Int: ComicPageErasedBlock] = [:]

        init(scan: ComicPageScanRecord, items: [ComicPageTranslationItem]) {
            self.scan = scan
            self.items = items
        }
    }
    fileprivate var pageRecords: [Int: PageTranslationRecord] = [:]
    fileprivate var pageRecordOrder: [Int] = []
    /// The tiles of the pages round the one on screen.
    fileprivate var pageTiles: [Int: [ComicPageTile]] = [:]
    /// Pages showing the picture as it is (原图), translated or not.
    fileprivate var originalPages: Set<Int> = []
    /// Pages the reader had translated, shown again when turned back to.
    fileprivate var translatedPages: Set<Int> = []
    /// Pages to read in full, even with 预扫 off.
    fileprivate var pageTextWanted: Set<Int> = []
    /// Translated pages whose record went: read again and drawn from the
    /// kept translations, sending nothing.
    fileprivate var restoringPages: Set<Int> = []
    /// The page being read or translated, once confirmed.
    fileprivate var pageTranslationTarget: Int?
    fileprivate var pageTranslationProgress: String?
    fileprivate var pageTranslationFailedPage: Int?
    /// 本次阅读一直开着: every page turned to is translated while this comic is open.
    fileprivate(set) var pageTranslationContinuous = false
    fileprivate var pageTranslationProvider: ComicPageTranslationProvider?
    fileprivate var pageTranslationJob: Task<Void, Never>?
    fileprivate var pageTranslationRun = 0
    /// Pages whose last run finished without a failure: only these are
    /// translated again by themselves after 改字, 这不是字 or 撤销.
    fileprivate var completedPages: Set<Int> = []
    /// A failure stopped 整页翻译 (`ComicPageTranslationStopTracker`):
    /// nothing is sent by itself until the reader confirms again.
    fileprivate var pageTranslationStopped = false
    fileprivate var pageTranslationStopTracker = ComicPageTranslationStopTracker()
    fileprivate var pageDrawTask: Task<Void, Never>?
    fileprivate static let keptPageRecords = 6

    private static let tapLog = Logger(subsystem: "com.jerreader.app", category: "ComicTap")
    private static let cachedImageCount = 5

    /// - Parameter bookFileURL: the library copy; a PDF comic's pages are
    ///   drawn from it.
    init(
        publication: Publication,
        bookFileURL: URL,
        initialLocation: Locator?,
        initialPageIndex: Int? = nil,
        bookID: UUID,
        bookLanguage: String?,
        detectedDirection: ComicReadingDirection?,
        theme: ReaderThemeChoice,
        customBackgroundHex: String,
        customSelectionColorHex: String,
        stateStore: ComicBookStateStore = .shared
    ) throws {
        self.publication = publication
        self.bookID = bookID
        self.stateStore = stateStore
        stateEditor = ComicStateEditor(bookID: bookID, store: stateStore)
        let languageTag = (bookLanguage ?? publication.metadata.languages.first)
            .flatMap { $0.isEmpty ? nil : $0 }
        bookLanguageTag = languageTag
        language = MangaTextLanguage(bookLanguage: languageTag)
        let isPDF = publication.readingOrder.count == 1
            && publication.readingOrder[0].mediaType?.matches(.pdf) == true
        self.isPDF = isPDF
        if isPDF {
            guard let document = CGPDFDocument(bookFileURL as CFURL), document.numberOfPages > 0 else {
                throw ReaderError.invalidPDF
            }
            source = ComicPDFPageSource(url: bookFileURL, pageCount: document.numberOfPages)
        } else {
            guard !publication.readingOrder.isEmpty else { throw ReaderError.navigatorUnavailable }
            source = ComicPublicationImageSource(publication: publication)
        }
        let declared: ComicReadingDirection? = publication.metadata.readingProgression == .rtl ? .rightToLeft : nil
        explicitDirection = detectedDirection ?? declared
        self.detectedDirection = ComicReadingDirection.opening(
            explicit: explicitDirection,
            language: bookLanguage ?? publication.metadata.languages.first
        )
        direction = stateStore.state(for: bookID).directionOverride ?? self.detectedDirection
#if DEBUG
        if ProcessInfo.processInfo.arguments.contains("--jerreader-test-rtl-ruler") {
            direction = .rightToLeft
        }
#endif
        textReader = Self.makePageTextReader(bookLanguage: languageTag)
        // 2.5.0: the page is white paper whatever the app's theme, so a
        // comic's selection is worked out on the light theme, in the reader's
        // own selection colour when one is set (Android uses the same rule).
        palette = ComicSelectionColors.palette(customSelectionColorHex: customSelectionColorHex)
        let effect = UserDefaults.standard.object(forKey: "reader.turnEffect") as? Int ?? 1
        instantTurn = effect == 0 || UIAccessibility.isReduceMotionEnabled
        let curls = effect == 2
            && !UIAccessibility.isReduceMotionEnabled && !ProcessInfo.processInfo.isLowPowerModeEnabled
            && ProcessInfo.processInfo.physicalMemory >= 3_000_000_000 && source.pageCount > 1
        pageController = UIPageViewController(
            transitionStyle: curls ? .pageCurl : .scroll,
            navigationOrientation: .horizontal,
            options: curls ? [.spineLocation: UIPageViewController.SpineLocation.min.rawValue] : [.interPageSpacing: 12]
        )
        currentIndex = 0
        super.init(nibName: nil, bundle: nil)
        if let initialPageIndex {
            guard (0 ..< pageCount).contains(initialPageIndex) else { throw CocoaError(.fileReadCorruptFile) }
            currentIndex = initialPageIndex
        } else {
            currentIndex = initialLocation.flatMap(index(for:)) ?? 0
        }
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    deinit {
        readTask?.cancel()
        scanTask?.cancel()
        noticeTask?.cancel()
        flashTask?.cancel()
        pageTranslationJob?.cancel()
        pageDrawTask?.cancel()
        stripSizeTask?.cancel()
    }

    var pageCount: Int { source.pageCount }

    /// Whether the comic reads as one vertical strip (2.6.0).
    var isWebtoon: Bool { direction == .webtoon }

    /// The order blocks are read in on a page (整页翻译, a card's context).
    private var readsBlocksRightToLeft: Bool {
        direction.readsBlocksRightToLeft(language: bookLanguageTag)
    }

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .clear
        view.clipsToBounds = true
        if isWebtoon {
            installStrip()
        } else {
            installPageController()
        }
        view.accessibilityLabel = "漫画页面"
    }

    private func installPageController() {
        pageController.dataSource = self
        pageController.delegate = self
        pageController.view.semanticContentAttribute = .forceLeftToRight
        pageController.view.backgroundColor = .clear
        addChild(pageController)
        pageController.view.frame = view.bounds
        pageController.view.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        view.addSubview(pageController.view)
        pageController.didMove(toParent: self)
        installInstantSwipesIfNeeded()
        pageController.setViewControllers([makePage(currentIndex)], direction: .forward, animated: false)
        setPageTurning(enabled: true)
    }

    private func installInstantSwipesIfNeeded() {
        if (instantTurn || (discardFolds && pageController.transitionStyle == .pageCurl)) && pageSwipes.isEmpty {
            for edge in [UISwipeGestureRecognizer.Direction.left, .right] {
                let gesture = UISwipeGestureRecognizer(target: self, action: #selector(instantSwipe(_:)))
                gesture.direction = edge
                pageController.view.addGestureRecognizer(gesture)
                pageSwipes.append(gesture)
            }
        }
    }

    @objc private func instantSwipe(_ gesture: UISwipeGestureRecognizer) {
        guard gesture.state == .ended, strip == nil else { return }
        turn(by: (gesture.direction == .right) == (direction == .rightToLeft) ? 1 : -1)
    }

    override func didReceiveMemoryWarning() {
        super.didReceiveMemoryWarning()
        warmPages?.cancel()
        discardFolds = true
        if isViewLoaded, strip == nil, pageController.transitionStyle == .pageCurl {
            installInstantSwipesIfNeeded()
            setPageTurning(enabled: pageTurningEnabled)
        }
        images = images.filter { $0.key == currentIndex }
        imageOrder.removeAll { $0 != currentIndex }
    }

    private func removePageController() {
        warmPages?.cancel()
        guard pageController.parent != nil else { return }
        queuedTurn = nil
        curlDestination = nil
        turnAnimationDeadline = nil
        pageController.willMove(toParent: nil)
        pageController.view.removeFromSuperview()
        pageController.removeFromParent()
    }

    // MARK: 竖向条漫 (2.6.0)

    private func installStrip() {
        let strip = ComicWebtoonStripView(pageCount: pageCount, initialPage: currentIndex)
        strip.frame = view.bounds
        strip.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        strip.configurePage = { [weak self] pageView, index in
            self?.configure(pageView, index: index)
        }
        strip.loadImage = { [weak self] index in
            await self?.pageImage(index)
        }
        strip.onCurrentPageChange = { [weak self] index in
            self?.stripPageChanged(to: index)
        }
        strip.onUserScrollBegan = { [weak self] in
            self?.closeCardForStripScroll()
        }
        strip.onGeometryChange = { [weak self] in
            self?.reportPresentedFrame()
        }
        view.addSubview(strip)
        self.strip = strip
        loadStripPageSizes(strip)
    }

    private func removeStrip() {
        stripSizeTask?.cancel()
        stripSizeTask = nil
        strip?.removeFromSuperview()
        strip = nil
    }

    /// The pages' sizes, read from their headers: the strip lays out every
    /// page at its real height, keeping the place on screen as they arrive.
    private func loadStripPageSizes(_ strip: ComicWebtoonStripView) {
        stripSizeTask?.cancel()
        let source = self.source
        let order = ComicWebtoonLayout.loadingOrder(pageCount: pageCount, from: currentIndex)
        stripSizeTask = Task { [weak self, weak strip] in
            var batch: [Int: CGSize] = [:]
            for index in order {
                if Task.isCancelled { return }
                if let size = await source.pixelSize(at: index) {
                    batch[index] = size
                }
                if batch.count >= 12 {
                    guard let strip, self?.strip === strip else { return }
                    strip.setPageSizes(batch)
                    batch = [:]
                }
            }
            guard !Task.isCancelled, !batch.isEmpty, let strip, self?.strip === strip else { return }
            strip.setPageSizes(batch)
        }
    }

    /// The page at the middle of the screen changed: it is the page read,
    /// bookmarked and translated now.
    private func stripPageChanged(to index: Int) {
        guard (0 ..< pageCount).contains(index), index != currentIndex else { return }
        currentIndex = index
        pageDidChange()
    }

    /// A drag on the strip: the block on the card is about to move, so the
    /// card closes rather than float over the wrong place.
    private func closeCardForStripScroll() {
        guard presented != nil || currentRead != nil || locatedForRead != nil else { return }
        clearSelection()
        onCardDismissRequest?()
    }

    /// Every page view now on screen (or kept just off it, in the strip).
    private var livePageViews: [ComicPageView] {
        if let strip { return strip.livePageViews }
        return currentPage.map { [$0.pageView] } ?? []
    }

    /// Whether `page` is the page read now, or one of the strip's pages on screen.
    private func isOnScreen(_ page: Int) -> Bool {
        page == currentIndex || strip?.isPageVisible(page) == true
    }

    /// 框选 ended on one page of the strip: the others are put away too.
    private func disarmStripBoxMode() {
        guard let strip else { return }
        for pageView in strip.livePageViews where pageView.isBoxModeArmed {
            pageView.isBoxModeArmed = false
        }
    }

    /// Whether a comic not made from screenshots opens as a vertical strip
    /// (2.6.0): most of its pages are more than 2.5 times as tall as they are
    /// wide (`ScreenshotComicRules.defaultToWebtoon`), judged from up to
    /// `ComicWebtoonDetection.sampleLimit` pages spread over the book. The
    /// answer is kept per library copy, so it is worked out once.
    static func opensAsWebtoon(
        publication: Publication,
        bookFileURL: URL,
        bookID: UUID,
        localFileName: String,
        defaults: UserDefaults = .standard
    ) async -> Bool {
        if let kept = ComicWebtoonDetection.cached(bookID: bookID, localFileName: localFileName, defaults: defaults) {
            return kept
        }
        let isPDF = publication.readingOrder.count == 1
            && publication.readingOrder[0].mediaType?.matches(.pdf) == true
        let source: any ComicPageSource
        if isPDF {
            guard let document = CGPDFDocument(bookFileURL as CFURL), document.numberOfPages > 0 else { return false }
            source = ComicPDFPageSource(url: bookFileURL, pageCount: document.numberOfPages)
        } else {
            guard !publication.readingOrder.isEmpty else { return false }
            source = ComicPublicationImageSource(publication: publication)
        }
        var sizes: [CGSize] = []
        for index in ComicWebtoonDetection.sampleIndices(pageCount: source.pageCount) {
            if let size = await source.pixelSize(at: index) {
                sizes.append(size)
            }
        }
        let webtoon = ComicWebtoonDetection.isWebtoon(sizes)
        ComicWebtoonDetection.remember(webtoon, bookID: bookID, localFileName: localFileName, defaults: defaults)
        return webtoon
    }

    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        onPaginationModeChange?(true)
        if let locator = locator(for: currentIndex) {
            onLocationChange?(locator)
        }
        // Back from another screen: 本次阅读一直开着 takes the page on screen
        // up again (its work stopped as the reader went), and a translated
        // page gets its tiles back.
        pageTranslationPageSettled(currentIndex)
        pageDidSettle()
    }

    override func viewWillDisappear(_ animated: Bool) {
        super.viewWillDisappear(animated)
        warmPages?.cancel()
        cancelRead()
        scanTask?.cancel()
        closePageTranslation()
    }

    // MARK: Pages

    private func makePage(_ index: Int) -> ComicPageViewController {
        let page = ComicPageViewController(index: index) { [weak self] index in
            await self?.pageImage(index)
        }
        configure(page.pageView, index: index)
        return page
    }

    /// Hooks a page view (of the page controller or of the strip) up to the reader.
    private func configure(_ pageView: ComicPageView, index: Int) {
        pageView.overlay.palette = palette
        pageView.showTranslation(pageTiles[index] ?? [], visible: !originalPages.contains(index))
        pageView.onTap = { [weak self] unit, point in
            self?.handleTap(page: index, unitPoint: unit, pointInPage: point)
        }
        pageView.onBoxSelected = { [weak self] box in
            self?.handleBox(page: index, unitRect: box)
        }
        pageView.onGeometryChange = { [weak self] in
            guard let self, self.presented?.page == index else { return }
            self.reportPresentedFrame()
        }
        pageView.onBoxDragActive = { [weak self, weak pageView] active in
            guard let self else { return }
            // Dismiss only the drag instruction, including a tap to cancel it.
            self.hideActivity(Self.boxHint)
            if active {
                self.flashTask?.cancel()
            } else {
                self.disarmStripBoxMode()
            }
            // A text selection keeps the pages still until it is put away.
            self.setPageTurning(enabled: !active && pageView?.textSelection == nil)
        }
        pageView.onLongPressBegan = { [weak self] unit in
            self?.offerTextSelection(page: index, at: unit)
        }
        pageView.onTextSelectionEnded = { [weak self] target, anchor, range in
            self?.readSelection(page: index, target: target, anchor: anchor, range: range)
        }
        pageView.isPageTurnZone = { [weak self] point in
            guard let self else { return false }
            return self.tapZone(at: point) != .middle
        }
    }

    private func pageImage(_ index: Int) async -> UIImage? {
        if let cached = images[index] {
            return cached
        }
        if let loading = imageLoads[index] {
            return await loading.value
        }
        let task = Task { [weak self] () -> UIImage? in
            guard let self, let cgImage = await self.source.image(at: index) else { return nil }
            return UIImage(cgImage: cgImage)
        }
        imageLoads[index] = task
        let image = await task.value
        imageLoads[index] = nil
        if let image {
            images[index] = image
            imageOrder.removeAll { $0 == index }
            imageOrder.append(index)
            while imageOrder.count > Self.cachedImageCount, let oldest = imageOrder.first {
                imageOrder.removeFirst()
                images[oldest] = nil
            }
        }
        return image
    }

    private var currentPage: ComicPageViewController? {
        pageController.viewControllers?.first as? ComicPageViewController
    }

    /// The view drawing page `index`: the page on screen, or in the strip any
    /// page it holds (on screen or just off it); nil otherwise.
    private func pageView(for index: Int) -> ComicPageView? {
        if let strip { return strip.pageView(at: index) }
        guard let page = currentPage, page.index == index else { return nil }
        return page.pageView
    }

    private func setPageTurning(enabled: Bool) {
        pageTurningEnabled = enabled
        if let strip {
            strip.isScrollEnabled = enabled
            return
        }
        if pageController.transitionStyle == .pageCurl {
            for gesture in pageController.gestureRecognizers {
                gesture.isEnabled = enabled && !discardFolds && !(gesture is UITapGestureRecognizer)
            }
        }
        for case let scrollView as UIScrollView in pageController.view.subviews {
            scrollView.isScrollEnabled = enabled && !instantTurn
        }
        for swipe in pageSwipes { swipe.isEnabled = enabled }
    }

    func pageViewController(
        _ pageViewController: UIPageViewController,
        viewControllerBefore viewController: UIViewController
    ) -> UIViewController? {
        guard !(discardFolds && pageViewController.transitionStyle == .pageCurl),
              let page = viewController as? ComicPageViewController else { return nil }
        // The page that comes from the left: the next one in a right-to-left book.
        let target = direction == .rightToLeft ? page.index + 1 : page.index - 1
        return (0 ..< pageCount).contains(target) ? makePage(target) : nil
    }

    func pageViewController(
        _ pageViewController: UIPageViewController,
        viewControllerAfter viewController: UIViewController
    ) -> UIViewController? {
        guard !(discardFolds && pageViewController.transitionStyle == .pageCurl),
              let page = viewController as? ComicPageViewController else { return nil }
        let target = direction == .rightToLeft ? page.index - 1 : page.index + 1
        return (0 ..< pageCount).contains(target) ? makePage(target) : nil
    }

    func pageViewController(
        _ pageViewController: UIPageViewController,
        didFinishAnimating finished: Bool,
        previousViewControllers: [UIViewController],
        transitionCompleted completed: Bool
    ) {
        guard finished, completed, let page = currentPage, page.index != currentIndex else { return }
        for case let previous as ComicPageViewController in previousViewControllers {
            previous.pageView.resetZoom()
        }
        currentIndex = page.index
        pageDidChange()
    }

    private func show(_ index: Int, animated: Bool) {
        if let strip {
            // The strip reports the page it lands on (`stripPageChanged`).
            // A neighbouring page scrolls into view; a far one is jumped to.
            guard (0 ..< pageCount).contains(index) else { return }
            strip.scroll(toPage: index, animated: animated && abs(index - currentIndex) <= 1)
            return
        }
        guard (0 ..< pageCount).contains(index), index != currentIndex || currentPage == nil else { return }
        let forward = index > currentIndex
        let navigation: UIPageViewController.NavigationDirection
        switch (forward, direction) {
        case (true, .leftToRight), (false, .rightToLeft): navigation = .forward
        default: navigation = .reverse
        }
        let wantsCurl = pageController.transitionStyle == .pageCurl
        let animate = animated && !instantTurn && !UIAccessibility.isReduceMotionEnabled &&
            (!wantsCurl || (!discardFolds && images[index] != nil && view.window != nil &&
                UIApplication.shared.applicationState == .active && !ProcessInfo.processInfo.isLowPowerModeEnabled))
        if animate, wantsCurl {
            curlDestination = index
            turnAnimationDeadline = Date().addingTimeInterval(1)
            pageController.setViewControllers([makePage(index)], direction: navigation, animated: true) { [weak self] finished in
                MainActor.assumeIsolated {
                    guard let self, self.curlDestination == index else { return }
                    self.curlDestination = nil
                    if finished, self.currentPage?.index == index, self.currentIndex != index {
                        self.currentIndex = index
                        self.pageDidChange()
                    }
                    self.turnDidLand()
                }
            }
            return
        }
        currentIndex = index
        if animate {
            turnAnimationDeadline = Date().addingTimeInterval(1)
            pageController.setViewControllers([makePage(index)], direction: navigation, animated: true) { [weak self] _ in
                MainActor.assumeIsolated {
                    self?.turnDidLand()
                }
            }
        } else {
            queuedTurn = nil
            curlDestination = nil
            turnAnimationDeadline = nil
            pageController.setViewControllers([makePage(index)], direction: navigation, animated: false)
        }
        pageDidChange()
    }

    private var isTurnAnimating: Bool {
        guard let turnAnimationDeadline else { return false }
        return turnAnimationDeadline > Date()
    }

    /// Turns `delta` pages on from the page the reader is headed for, so taps
    /// made while a turn is still animating add up instead of being lost.
    private func turn(by delta: Int) {
        guard pageCount > 0 else { return }
        if let strip {
            // 上一页／下一页 on a strip: the neighbouring page scrolls into
            // view (as on Android); the card closes first.
            if presented != nil {
                clearSelection()
                onCardDismissRequest?()
            }
            let target = min(max(currentIndex + delta, 0), pageCount - 1)
            guard target != currentIndex else { return }
            strip.scroll(toPage: target, animated: true)
            return
        }
        let destination = curlDestination ?? currentIndex
        let target = min(max((queuedTurn ?? destination) + delta, 0), pageCount - 1)
        if isTurnAnimating {
            queuedTurn = target == destination ? nil : target
            return
        }
        queuedTurn = nil
        show(target, animated: true)
    }

    private func turnDidLand() {
        turnAnimationDeadline = nil
        guard let target = queuedTurn else { return }
        queuedTurn = nil
        show(target, animated: true)
    }

    private func pageDidChange() {
        cancelRead()
        locatedForRead = nil
        knownBlockBounds = knownBlockBounds.filter { abs($0.key - currentIndex) <= 2 }
        clearPresented()
        if let locator = locator(for: currentIndex) {
            onLocationChange?(locator)
        }
        pageTranslationPageSettled(currentIndex)
        pageDidSettle()
    }

    /// Labels the page and, if allowed, reads its balloons in the background.
    /// A tap pauses this (2.2.3 §4) and starts it again at once when its
    /// own read is done; what was read before is kept, so nothing is read twice.
    private func pageDidSettle(after delay: Int = 450) {
        warmPages?.cancel()
        if strip == nil, pageController.transitionStyle == .pageCurl, !discardFolds {
            let origin = currentIndex
            let neighbors = [origin + 1, origin - 1].filter { (0..<pageCount).contains($0) }
            images = images.filter { abs($0.key - origin) <= 1 }
            imageOrder.removeAll { abs($0 - origin) > 1 }
            warmPages = Task(priority: .utility) { [weak self] in
                for index in neighbors {
                    guard !Task.isCancelled, let self, self.currentIndex == origin, self.view.window != nil else { return }
                    _ = await self.pageImage(index)
                }
            }
        }
        scanTask?.cancel()
        let index = currentIndex
        scanTask = Task { [weak self] in
            if delay > 0 {
                try? await Task.sleep(for: .milliseconds(delay))
            }
            guard let self, !Task.isCancelled, index == self.currentIndex else { return }
            await self.prepare(index)
            // The balloons by geometry first: from here an edge tap knows at
            // once whether it is on one, before anything has been read.
            let bookState = self.stateStore.state(for: self.bookID)
            if !Task.isCancelled, let balloons = await self.textReader.enclosedBounds(page: index) {
                let activeBalloons = balloons.filter { !bookState.isNotText(page: index, bounds: $0) }
                self.rememberBlockBounds(activeBalloons, page: index)
            }
            // 整页翻译 (2.5.0) reads every box, the black ones too, even with
            // 预扫 off; like the page scan it waits while a tap is read.
            if !Task.isCancelled, self.pageTextWanted.contains(index) {
                let scan = await self.textReader.scanForPageTranslation(
                    page: index,
                    excluding: { bounds in bookState.isNotText(page: index, bounds: bounds) },
                    onProgress: { [weak self] done, total in
                        await self?.pageTranslationScanProgress(page: index, done: done, total: total)
                    }
                )
                if let scan {
                    await self.pageTranslationScanned(page: index, scan: scan)
                } else if !Task.isCancelled, index == self.currentIndex {
                    // Not stopped by a tap or a turn: the page could not be
                    // read (no picture, its analysis dropped). Its progress
                    // must not hang: 这一页没翻成 with 重试.
                    self.pageTranslationScanFailed(page: index)
                }
            }
            guard !Task.isCancelled, ComicReaderDefaults.prescansBalloons else { return }
            let blocks = await self.textReader.scanEnclosedText(page: index) { bounds in
                bookState.isNotText(page: index, bounds: bounds)
            }
            self.rememberBlockBounds(blocks.map(\.bounds), page: index)
            guard !Task.isCancelled, index == self.currentIndex else { return }
            await self.refreshMarkers(page: index)
        }
    }

    private func prepare(_ index: Int) async {
        guard !(await textReader.isPrepared(page: index)),
              let cgImage = await pageImage(index)?.cgImage
        else { return }
        await textReader.prepare(page: index, image: cgImage)
    }

    private func refreshMarkers(page index: Int) async {
        let blocks = await textReader.knownBlocks(page: index)
        rememberBlockBounds(blocks.map(\.bounds), page: index)
        guard let pageView = pageView(for: index) else { return }
        guard ComicReaderDefaults.prescansBalloons, ComicReaderDefaults.showsBalloonMarkers else {
            pageView.overlay.markers = []
            return
        }
        let state = stateStore.state(for: bookID)
        pageView.overlay.markers = blocks
            .filter { $0.source == .enclosed && !state.isNotText(page: index, bounds: $0.bounds) }
            .map(\.bounds)
    }

    // MARK: Taps

    private enum TapZone { case left, middle, right }

    /// The edges turn the page; `pointInPage` is in the page's own view.
    /// A strip has no edges that turn (2.6.0): it scrolls.
    private func tapZone(at pointInPage: CGPoint) -> TapZone {
        if strip != nil { return .middle }
        let width = max(view.bounds.width, 1)
        guard ReaderEdgeMode.read().includes(x: pointInPage.x, width: width, comic: true) else { return .middle }
        return pointInPage.x < width / 2 ? .left : .right
    }

    /// Adds blocks (read ones, or balloons found by geometry) to what an edge
    /// tap checks; a balloon that could not be read still counts.
    private func rememberBlockBounds(_ bounds: [CGRect], page: Int) {
        var known = knownBlockBounds[page] ?? []
        for rect in bounds where !known.contains(rect) {
            known.append(rect)
        }
        knownBlockBounds[page] = known
    }

    /// Whether a unit point of a page lies in a block read on it so far
    /// (or a balloon found on it) that the reader has not said is not text.
    private func isOnKnownBlock(page: Int, unitPoint: CGPoint) -> Bool {
        guard let bounds = knownBlockBounds[page], !bounds.isEmpty else { return false }
        let state = stateStore.state(for: bookID)
        return bounds.contains { $0.contains(unitPoint) && !state.isNotText(page: page, bounds: $0) }
    }

    /// What `ReaderTapArbitration` says of a tap while a window is open or
    /// just closed. Only `closeWindow` and `none` are acted on here; the
    /// ordinary taps (balloon read, page turn, bars) keep to `handleTap`.
    private func windowTapAction(at pointInPage: CGPoint) -> ReaderTapArbitration.Action {
        var input = ReaderTapArbitration.Input()
        input.windowOpen = isWindowOpen?() == true
        input.inWindow = false
        input.outsideTapSetting = windowOutsideTapSetting?() ?? .closeOnly
        input.readingMode = .paged
        input.pageDirection = direction == .rightToLeft ? .rightToLeft : .leftToRight
        input.surface = .comic
        input.x = Double(pointInPage.x)
        input.startX = Double(pointInPage.x)
        input.viewWidth = Double(max(view.bounds.width, 1))
        input.hit = .word
        input.msSinceWindowClosed = millisecondsSinceWindowClosed?()
        // A comic tap always reads the balloon under it; no quick translation.
        input.tapTranslate = false
        return ReaderTapArbitration.decide(input)
    }

    private func handleTap(page: Int, unitPoint: CGPoint?, pointInPage: CGPoint) {
        guard !ReaderTapArbitration.isSystemEdge(x: pointInPage.x, width: view.bounds.width) else { return }
        // 2.10.0: a window is open (or just closed): the tap goes through the
        // shared arbitration. Away from the window it only closes it, and the
        // same touch neither reads a balloon, turns the page nor toggles the
        // bars.
        if isWindowOpen?() == true || millisecondsSinceWindowClosed?() != nil {
            switch windowTapAction(at: pointInPage) {
            case .closeWindow:
                onOutsideTapClose?()
                return
            case .none:
                return
            default:
                break
            }
        }
        // A tap puts a text selection away first (2.2.3 §7).
        if let pageView = pageView(for: page), pageView.textSelection != nil {
            pageView.clearTextSelection()
            setPageTurning(enabled: true)
        }
        let zone = tapZone(at: pointInPage)
        guard let unitPoint else {
            turnOrToggle(zone, page: page)
            return
        }
        // An edge tap turns the page at once, without locating or reading,
        // unless it is on a block this page already knows. Zoomed in, the
        // edges do not turn pages, so every tap is read as in the middle.
        if ReaderEdgeMode.read() == .full, zone != .middle, pageView(for: page)?.isZoomedIn != true,
           !isOnKnownBlock(page: page, unitPoint: unitPoint)
        {
            turnOrToggle(zone, page: page)
            return
        }
        ReaderWindowMotion.tapInWindow = (pageView(for: page)?.superview).map { $0.convert(pointInPage, to: nil) }
        let request = beginRead(page: page)
        let touched = Date()
        readTask = Task { [weak self] in
            guard let self else { return }
            let outcome = await self.readTap(request, at: unitPoint, touched: touched)
            guard !Task.isCancelled, self.isCurrent(request) else { return }
            self.finishRead(request)
            self.tappedBalloon = (page, unitPoint)
            self.handle(outcome, page: page, zone: zone, manual: false)
            self.tappedBalloon = nil
            self.logStage(request, "shown", since: touched)
        }
    }

    /// A tap's read: the window around the finger first on a page not yet
    /// analysed; otherwise the page, the block's place shown as soon as
    /// geometry finds it, then its reading (2.2.3 §4).
    private func readTap(_ request: ReadRequest, at point: CGPoint, touched: Date) async -> MangaReadOutcome {
        let page = request.page
        scheduleActivity(request)
        let wasPrepared = await textReader.isPrepared(page: page)
        guard let image = await pageImage(page)?.cgImage else { return .nothing }
        logStage(request, "image ready (page analysed before: \(wasPrepared), prescan: \(ComicReaderDefaults.prescansBalloons))", since: touched)
        // The balloon the window found is outlined while it is read, as a
        // located block is on an analysed page.
        var quick: MangaReadOutcome?
        if !wasPrepared {
            quick = await textReader.quickRead(page: page, image: image, at: point) { [weak self] located in
                await self?.showLocated(located, for: request, stage: "located in the window around the finger", since: touched)
            }
        }
        if let quick {
            logStage(request, "read from the window around the finger", since: touched)
            return quick
        }
        await textReader.prepare(page: page, image: image)
        logStage(request, "page analysed", since: touched)
        guard isCurrent(request) else { return .nothing }
        if let located = await textReader.locatedBlock(page: page, at: point) {
            showLocated(located, for: request, stage: "located", since: touched)
        }
        let outcome = await textReader.read(page: page, at: point)
        logStage(request, "read", since: touched)
        return outcome
    }

    /// The dashed outline of the block a tap's read located, while it is
    /// read; kept for 手输.
    private func showLocated(_ located: MangaReadBlock, for request: ReadRequest, stage: String, since touched: Date) {
        guard isCurrent(request) else { return }
        locatedForRead = (request.page, located)
        pageView(for: request.page)?.overlay.preview = ComicSelectionShape(block: located)
        logStage(request, stage, since: touched)
    }

    private func handleBox(page: Int, unitRect: CGRect) {
        let request = beginRead(page: page)
        let touched = Date()
        readTask = Task { [weak self] in
            guard let self else { return }
            self.scheduleActivity(request)
            await self.prepare(page)
            if let located = await self.textReader.locatedBlock(page: page, in: unitRect), self.isCurrent(request) {
                self.locatedForRead = (page, located)
                self.pageView(for: page)?.overlay.preview = ComicSelectionShape(block: located)
            }
            guard !Task.isCancelled, self.isCurrent(request) else { return }
            let image = await self.pageImage(page)?.cgImage
            let outcome = await self.textReader.read(page: page, in: unitRect, original: image)
            guard !Task.isCancelled, self.isCurrent(request) else { return }
            let outlines = await self.textReader.enclosedBounds(page: page) ?? []
            guard !Task.isCancelled, self.isCurrent(request) else { return }
            let state = self.stateStore.state(for: self.bookID)
            self.manualEnclosures = (page, outlines.filter { !state.isNotText(page: page, bounds: $0) })
            self.pageView(for: page)?.overlay.selection = nil
            self.finishRead(request)
            self.handle(outcome, page: page, zone: .middle, manual: true)
            self.logStage(request, "box shown", since: touched)
        }
    }

    // MARK: Text selection (2.2.3 §7)

    /// A long press: on located text its word or line is selected; anywhere
    /// else the press goes on dragging a free box.
    private func offerTextSelection(page: Int, at point: CGPoint) {
        // A long press selects on the picture as it is (2.5.0).
        pageTranslationShowOriginal(page)
        Task { [weak self] in
            guard let self else { return }
            await self.prepare(page)
            guard let target = await self.textReader.selectionTarget(page: page, at: point),
                  let pageView = self.pageView(for: page)
            else { return }
            pageView.beginTextSelection(target, anchor: point)
            if pageView.textSelection != nil {
                self.setPageTurning(enabled: false)
            }
        }
    }

    /// Reads the words or lines selected; the card shows them, with the
    /// whole block's reading as context when the page has it.
    private func readSelection(page: Int, target: MangaSelectionTarget, anchor: CGPoint, range: ClosedRange<Int>) {
        let request = beginRead(page: page)
        let touched = Date()
        readTask = Task { [weak self] in
            guard let self else { return }
            self.scheduleActivity(request)
            let outcome = await self.textReader.readSelection(page: page, anchor: anchor, range: range)
            var context: String?
            if case .found = outcome {
                context = await self.textReader.knownText(page: page, blockBounds: target.block.bounds)
            }
            guard !Task.isCancelled, self.isCurrent(request) else { return }
            self.finishRead(request)
            switch outcome {
            case let .found(block):
                self.present(block, page: page, context: context)
                // The selection, not a block of the page, stays highlighted with its handles.
                self.pageView(for: page)?.overlay.highlight = ComicSelectionShape(block: block)
            case .unreadable, .pageFurniture, .nothing:
                self.showNotice("选中的字没认出来。可以拖动两端调整范围，或改用框选、手输。")
            }
            self.logStage(request, "selection shown", since: touched)
        }
    }

    // MARK: Requests

    private func beginRead(page: Int) -> ReadRequest {
        readTask?.cancel()
        if let previous = currentRead {
            endActivity(previous)
        }
        readSerial += 1
        let request = ReadRequest(serial: readSerial, page: page)
        currentRead = request
        locatedForRead = nil
        pageView(for: page)?.overlay.preview = nil
        // The page scan waits while the reader waits (2.2.3 §4).
        scanTask?.cancel()
        return request
    }

    private func isCurrent(_ request: ReadRequest) -> Bool {
        currentRead == request && isOnScreen(request.page)
    }

    private func finishRead(_ request: ReadRequest) {
        guard currentRead == request else { return }
        currentRead = nil
        endActivity(request)
        pageView(for: request.page)?.overlay.preview = nil
        if request.page == currentIndex {
            pageDidSettle(after: 0)
        }
    }

    /// 取消 on 正在识字…, a page turn, or the card going: the read under way
    /// stops, and nothing it still returns is shown.
    func cancelRead() {
        readTask?.cancel()
        guard let request = currentRead else { return }
        currentRead = nil
        endActivity(request)
        pageView(for: request.page)?.overlay.preview = nil
        if request.page == currentIndex {
            pageDidSettle(after: 0)
        }
    }

    /// 正在识字… with its buttons, shown only if the read takes a moment.
    private func scheduleActivity(_ request: ReadRequest) {
        Task { [weak self] in
            try? await Task.sleep(for: .milliseconds(350))
            guard let self, self.currentRead == request, self.activityRead == nil else { return }
            self.activityRead = request
            self.onComicReadActivityChange?(true)
        }
    }

    private func endActivity(_ request: ReadRequest) {
        guard activityRead == request else { return }
        activityRead = nil
        onComicReadActivityChange?(false)
    }

    private func logStage(_ request: ReadRequest, _ stage: String, since touched: Date) {
        let elapsed = Int(Date().timeIntervalSince(touched) * 1_000)
        Self.tapLog.info("read #\(request.serial) page \(request.page): \(stage, privacy: .public) at \(elapsed) ms")
    }

    /// 框选 (2.2.3 §4): the read under way stops and the next drag on the
    /// page draws a box.
    func armBoxSelection() {
        cancelRead()
        clearPresented()
        onSelectionFrameChange?(nil)
        // On a strip every page on screen takes the box (2.6.0).
        let pageViews = strip?.visiblePageViews ?? pageView(for: currentIndex).map { [$0] } ?? []
        guard !pageViews.isEmpty else { return }
        for pageView in pageViews {
            pageView.clearTextSelection()
            pageView.isBoxModeArmed = true
        }
        setPageTurning(enabled: false)
        showNotice(Self.boxHint, forMilliseconds: 6_000)
    }

    /// 手输 (2.2.3 §4): the read under way stops; the block it had located,
    /// if any, is the one the typed text will belong to.
    func beginTypedEntry() {
        cancelRead()
    }

    /// Whether what 手输 takes will be remembered for a located block.
    var typedEntryRemembers: Bool {
        guard let located = locatedForRead else { return false }
        return isOnScreen(located.page)
    }

    /// The text the reader typed for 手输: translated, and saved as the
    /// block's 改字 when the read had located one (so the next tap there
    /// uses it); otherwise only translated.
    func translateTypedText(_ text: String) -> StateEditResult {
        let typed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !typed.isEmpty else { return .none }
        if let located = locatedForRead, isOnScreen(located.page) {
            presented = (located.page, located.block)
            pageView(for: located.page)?.overlay.highlight = highlightShape(for: located.block, page: located.page)
            onSelectionFrameChange?(frameInWindow(for: located.block, page: located.page))
            return correctPresentedBlock(typed, context: nil)
        }
        let payload = ReaderSelectionPayload(
            text: typed,
            contextText: nil,
            locatorJSON: locator(for: currentIndex)?.readerJSONString,
            allowsAnnotation: false,
            frame: nil,
            trigger: .quickSentence
        )
        return StateEditResult(notice: nil, payload: payload, closesCard: false)
    }

    /// 这里没认出字 (2.6.0): the reader's model shows it with 手输, which
    /// types the text for the block (see `handle`). Unset, it is a plain notice.
    var onUnreadableTap: ((String) -> Void)?

    private func handle(_ outcome: MangaReadOutcome, page: Int, zone: TapZone, manual: Bool) {
        let state = stateStore.state(for: bookID)
        switch outcome {
        case let .found(found):
            if !manual, state.isNotText(page: page, bounds: found.bounds) {
                turnOrToggle(zone, page: page)
                return
            }
            if !(knownBlockBounds[page]?.contains(found.bounds) ?? false) {
                knownBlockBounds[page, default: []].append(found.bounds)
            }
            var block = found
            if let corrected = state.correction(page: page, bounds: found.bounds, recognized: found.text) {
                block = MangaReadBlock(
                    text: corrected,
                    source: found.source,
                    isSoundEffect: false,
                    bounds: found.bounds,
                    textBounds: found.textBounds,
                    isVertical: found.isVertical,
                    language: readingLanguage(for: corrected),
                    lines: found.lines,
                    furigana: found.furigana
                )
            }
            present(block, page: page)
        case let .unreadable(bounds, source):
            if !manual, state.isNotText(page: page, bounds: bounds) {
                turnOrToggle(zone, page: page)
                return
            }
            // 2.6.0: the block 手输 is typed for. The one the read located
            // keeps its lines; otherwise the box found stands for it.
            let located = locatedForRead.flatMap { located in
                located.page == page && ComicUnitRect(bounds).matches(located.block.bounds) ? located.block : nil
            }
            let block = located ?? MangaReadBlock(
                text: "",
                source: source,
                isSoundEffect: false,
                bounds: bounds,
                textBounds: bounds,
                isVertical: false,
                language: language
            )
            // Text typed here before (手输, remembered for the block) is
            // used again, as a 原文修订 is for a block that was read.
            if let typed = state.correction(page: page, bounds: bounds),
               !typed.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            {
                present(
                    MangaReadBlock(
                        text: typed,
                        source: block.source,
                        isSoundEffect: false,
                        bounds: block.bounds,
                        textBounds: block.textBounds,
                        isVertical: block.isVertical,
                        language: readingLanguage(for: typed),
                        lines: block.lines,
                        furigana: block.furigana
                    ),
                    page: page
                )
                return
            }
            locatedForRead = (page, block)
            flash(bounds, page: page)
            let message = manual
                ? "框里没认出字。框得紧一点、只框住字再试一次。"
                : "这里没认出字。可以长按后拖出一个框，只框住字再试。"
            if let onUnreadableTap {
                // An earlier notice (拖出一个框…) gives way, as showNotice's would.
                noticeTask?.cancel()
                if let activeNotice { hideActivity(activeNotice) }
                onUnreadableTap(message)
            } else {
                showNotice(message)
            }
        case .pageFurniture, .nothing:
            if manual {
                showNotice("框里没认出字。框得紧一点、只框住字再试一次。")
            } else {
                turnOrToggle(zone, page: page)
            }
        }
    }

    private func turnOrToggle(_ zone: TapZone, page: Int) {
        // When zoomed in, edge taps must not accidentally flip pages while panning.
        if pageView(for: page)?.isZoomedIn == true {
            onContentTap?()
            return
        }
        switch zone {
        case .left:
            direction == .rightToLeft ? navigateForward() : navigateBackward()
        case .right:
            direction == .rightToLeft ? navigateBackward() : navigateForward()
        case .middle:
            onContentTap?()
        }
    }

    private func flash(_ bounds: CGRect, page: Int) {
        flashTask?.cancel()
        guard let pageView = pageView(for: page) else { return }
        pageView.overlay.selection = bounds
        flashTask = Task { [weak pageView] in
            try? await Task.sleep(for: .milliseconds(900))
            guard !Task.isCancelled else { return }
            pageView?.overlay.selection = nil
        }
    }

    /// 回到原文 (2.7.0): outlines a balloon of the page now on screen for
    /// about a second, once the page has been drawn (it may still be loading
    /// when the reader has only just opened).
    func flashLearningRegion(_ unitRegion: CGRect) {
        flashTask?.cancel()
        let page = currentIndex
        flashTask = Task { [weak self] in
            for _ in 0 ..< 30 {
                try? await Task.sleep(for: .milliseconds(100))
                guard !Task.isCancelled, let self else { return }
                if let pageView = self.pageView(for: page), pageView.image != nil {
                    pageView.overlay.selection = unitRegion
                    try? await Task.sleep(for: .milliseconds(1_000))
                    guard !Task.isCancelled else { return }
                    pageView.overlay.selection = nil
                    return
                }
            }
        }
    }

    private func showActivity(_ message: String) {
        noticeTask?.cancel()
        activeNotice = message
        onReaderActivityChange?(message)
    }

    private func hideActivity(_ message: String) {
        guard activeNotice == message else { return }
        activeNotice = nil
        onReaderActivityChange?(nil)
    }

    private func showNotice(_ message: String, forMilliseconds duration: Int = 2_400) {
        showActivity(message)
        noticeTask = Task { [weak self] in
            try? await Task.sleep(for: .milliseconds(duration))
            guard !Task.isCancelled else { return }
            self?.hideActivity(message)
        }
    }

    // MARK: Translation

    /// Shows `block` on the card: its lines highlighted on the page (2.2.3).
    /// Only a partial selection may carry context from its own block.
    private func present(_ block: MangaReadBlock, page: Int, context given: String? = nil) {
        presented = (page, block)
        locatedForRead = nil
        if let pageView = pageView(for: page) {
            pageView.overlay.preview = nil
            pageView.overlay.highlight = highlightShape(for: block, page: page)
            if let tap = tappedBalloon, tap.page == page {
                pageView.overlay.playTapEffect(at: tap.point, characters: block.text.count)
            }
        }
        let frame = frameInWindow(for: block, page: page)
        onSelectionFrameChange?(frame)
        let context = given.flatMap { $0.isEmpty || $0 == block.text ? nil : $0 }
        onSelectedText?(payload(for: block, page: page, context: context))
    }

    private func payload(for block: MangaReadBlock, page: Int, context: String?) -> ReaderSelectionPayload {
        let frame = frameInWindow(for: block, page: page)
        return ReaderSelectionPayload(
            text: block.text,
            contextText: context,
            locatorJSON: locator(for: page)?.readerJSONString,
            allowsAnnotation: false,
            frame: frame,
            trigger: .quickSentence
        )
    }

    /// Keep the highlight tight, but reserve the balloon or manual crop for comparison.
    private func frameInWindow(for block: MangaReadBlock, page: Int) -> CGRect? {
        let enclosures = manualEnclosures.flatMap { $0.page == page ? $0.bounds : nil } ?? []
        let area = block.comparisonBounds(enclosures: enclosures)
        return pageView(for: page)?.frameInWindow(unitRect: area)
    }

    private func reportPresentedFrame() {
        guard let presented else { return }
        onSelectionFrameChange?(frameInWindow(for: presented.block, page: presented.page))
    }

    private func clearPresented() {
        if let presented, let pageView = pageView(for: presented.page) {
            pageView.overlay.highlight = nil
            if pageView.textSelection != nil {
                pageView.clearTextSelection()
                setPageTurning(enabled: true)
            }
        }
        presented = nil
    }

    /// The card's block was read only in part (2.2.3 §5.1).
    var presentedIsPartial: Bool {
        presented?.block.isPartial ?? false
    }

    /// The reading on the card, for the card's own row.
    var presentedText: String? {
        presented?.block.text
    }

    /// Where the card's block is on its page, for the learning records (2.7.0).
    var presentedLearningPlace: ComicLearningPlace? {
        presented.map { ComicLearningPlace(pageIndex: $0.page, bounds: $0.block.bounds) }
    }

    /// The crop of a block's place for the learning records (2.7.0 §2.4): cut
    /// from the page's original image, never the erased one, off the main
    /// thread. Nil when the page cannot be read.
    func learningCropJPEG(for place: ComicLearningPlace) async -> Data? {
        let loaded: UIImage?
        if let cached = images[place.pageIndex] {
            loaded = cached
        } else {
            loaded = await pageImage(place.pageIndex)
        }
        guard let cgImage = loaded?.cgImage else { return nil }
        let bounds = place.bounds
        return await Task.detached(priority: .utility) {
            LearningMediaStore.cropJPEG(from: cgImage, blockBounds: bounds)
        }.value
    }

    var presentedIsSoundEffect: Bool {
        presented?.block.isSoundEffect ?? false
    }

    var presentedShouldTrySoundLookup: Bool {
        guard let presented else { return false }
        return MangaTextPolicy.prefersDictionaryLookup(
            presented.block.text,
            isSoundEffect: presented.block.isSoundEffect,
            language: presented.block.language
        )
    }

    /// The language the reading on the card was judged in, which its
    /// translation goes from: for a book without a language tag, and
    /// (2.9.0) for a block judged another CJK language than the book's, a
    /// Chinese balloon in a Japanese book. Nil for any other block of a
    /// tagged book, whose translations pick their source language as before.
    var presentedResolvedLanguage: MangaTextLanguage? {
        guard let block = presented?.block else { return nil }
        guard bookLanguageTag == nil || block.languageJudgement == .script else { return nil }
        return block.resolvedLanguage
    }

    /// How the language of the card's block was decided (2.9.0); `.book`
    /// with no card.
    var presentedLanguageJudgement: MangaLanguageJudgement {
        presented?.block.languageJudgement ?? .book
    }

    /// The page reader for a language tag. `judgesEachBlock` off reads every
    /// block in that language (a language chosen on the card, 2.9.0).
    private static func makePageTextReader(bookLanguage: String?, judgesEachBlock: Bool = true) -> MangaPageTextReader {
#if DEBUG
        // The 整页翻译 UI test (2.5.0) reads its drawn page with a scripted
        // recognizer, so what each balloon says does not depend on the
        // simulator's Live Text.
        if ComicPageTranslationUITest.isActive {
            return MangaPageTextReader(
                bookLanguage: bookLanguage,
                judgesEachBlock: judgesEachBlock,
                recognizer: ComicPageTranslationUITest.Recognizer()
            )
        }
#endif
        return MangaPageTextReader(bookLanguage: bookLanguage, judgesEachBlock: judgesEachBlock)
    }

    /// The language the card's block was read in, as the translation
    /// language it goes from (2.9.0: the card's 自动 label, and what later
    /// shows 已是中文). Nil with no card.
    var presentedRecognizedLanguage: LanguageCode? {
        presented?.block.language.translationLanguage
    }

    /// 本书都用这个源语言 (2.9.0): the book's language changes to `tag`, and
    /// the pages are read in it from the next tap on. What was read before
    /// stays as it was on the page.
    func setBookLanguage(_ tag: String?) {
        let cleaned = tag.flatMap { $0.isEmpty ? nil : $0 }
        guard cleaned != bookLanguageTag else { return }
        bookLanguageTag = cleaned
        // What setDirection compares a choice with is what the book opens
        // as by itself from now on.
        detectedDirection = ComicReadingDirection.opening(
            explicit: explicitDirection,
            language: cleaned ?? publication.metadata.languages.first
        )
        language = MangaTextLanguage(bookLanguage: cleaned)
        textReader = Self.makePageTextReader(bookLanguage: cleaned)
        rereaders = [:]
    }

    /// A comic with no direction of its own turns its pages by the book's
    /// language; the direction it has now is stored as the reader's choice
    /// before the language changes, so the pages keep turning the same way
    /// (also the next time the book opens).
    /// - Returns: false when the choice could not be stored; the language
    ///   then stays as it is (the card says why).
    func keepDirectionBeforeLanguageChange() -> Bool {
        let stored = stateStore.state(for: bookID).directionOverride
        guard let keep = ComicReadingDirection.overrideToKeep(
            explicit: explicitDirection,
            storedOverride: stored,
            current: direction
        ) else { return true }
        return stateEditor.setDirectionOverride(keep).isSaved
    }

    /// What reading the card's block again in another language came to.
    enum CardReread {
        /// The block read again; the card translates this.
        case read(ReaderSelectionPayload)
        /// The reading stays as it is: typed text, or one the reader
        /// corrected, which no recognition replaces.
        case kept
        /// The page holds no believable reading in that language.
        case nothingFound
    }

    /// The card's block read again in `language` (2.9.0 §3: the source
    /// language chosen in the card's 原文 section); nil reads it as the book
    /// does. The page is the same, the recognition follows the language
    /// (furigana, vertical columns, the recognizer's locale). The card moves
    /// to what is read; nothing is saved for the block.
    func rereadPresentedBlock(as language: MangaTextLanguage?) async -> CardReread {
        guard let current = presented else { return .kept }
        let page = current.page
        let old = current.block
        // The reader's own correction of the block is what it says.
        if stateStore.state(for: bookID).correction(page: page, bounds: old.bounds, recognized: old.text) != nil {
            return .kept
        }
        guard let image = await pageImage(page)?.cgImage else { return .nothingFound }
        let reader: MangaPageTextReader
        // A language chosen on the card is read as chosen, even the book's
        // own: the book's reader may judge a block another language (2.9.0),
        // which the choice is there to overrule.
        if let language {
            if let known = rereaders[language] {
                reader = known
            } else {
                reader = Self.makePageTextReader(bookLanguage: Self.languageTag(for: language), judgesEachBlock: false)
                rereaders[language] = reader
            }
        } else {
            reader = textReader
        }
        let isPrepared = await reader.isPrepared(page: page)
        if !isPrepared {
            await reader.prepare(page: page, image: image)
        }
        let outcome = await reader.read(page: page, in: old.bounds, original: image)
        guard let now = presented, now.page == page, now.block == old else { return .kept }
        guard case let .found(found) = outcome,
              !found.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        else { return .nothingFound }
        presented = (page, found)
        if let pageView = pageView(for: page) {
            pageView.overlay.highlight = highlightShape(for: found, page: page)
        }
        onSelectionFrameChange?(frameInWindow(for: found, page: page))
        return .read(payload(for: found, page: page, context: nil))
    }

    private static func languageTag(for language: MangaTextLanguage) -> String {
        switch language {
        case .japanese: return "ja"
        case .english: return "en"
        case .chinese: return "zh-Hans"
        }
    }

    /// The language a reading (or the reader's correction of one) goes by.
    private func readingLanguage(for text: String) -> MangaTextLanguage {
        MangaTextLanguage.resolved(bookLanguage: bookLanguageTag, recognized: text)
    }

    var hasLearnedChanges: Bool {
        stateStore.state(for: bookID).hasLearnedChanges
    }

    /// What an edit of the card's block did, for the card and the notice
    /// above the page (2.2.2).
    struct StateEditResult {
        let notice: ComicStateNotice?
        /// The corrected reading to translate, when the card shows its block.
        let payload: ReaderSelectionPayload?
        /// The card's block is now not text: the card closes.
        let closesCard: Bool

        static var none: StateEditResult {
            StateEditResult(notice: nil, payload: nil, closesCard: false)
        }
    }

    /// What to say as the comic opens when its record file could not be read.
    var stateOpeningNotice: ComicStateNotice? {
        stateEditor.openingNotice
    }

    @discardableResult
    func resetLearnedChanges() -> StateEditResult {
        correctionBlocks = [:]
        return applyStateEdits(stateEditor.resetLearned(), context: nil)
    }

    /// The reader says the box on the card is not text: once that is saved
    /// it is remembered for this book and never offered again.
    func markPresentedBlockNotText() -> StateEditResult {
        guard let presented else { return .none }
        return applyStateEdits(
            stateEditor.markNotText(page: presented.page, bounds: presented.block.bounds),
            context: nil
        )
    }

    /// 撤销 on 已记住：这里不是字: takes the last mark back.
    func undoLastNotText() -> StateEditResult {
        guard let outcome = stateEditor.undoLastNotText() else { return .none }
        return applyStateEdits(outcome, context: nil)
    }

    /// 重试 after a failed save.
    func retryStateEdits(context: String?) -> StateEditResult {
        applyStateEdits(stateEditor.retry(), context: context)
    }

    /// The reader corrected the reading on the card. Once that is saved the
    /// result carries the request to translate the corrected text with,
    /// beside the same balloons; until then the card stays as it was.
    func correctPresentedBlock(_ text: String, context: String?) -> StateEditResult {
        let corrected = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let presented, !corrected.isEmpty else { return .none }
        let page = presented.page
        let old = presented.block
        correctionBlocks[.correct(page: page, bounds: ComicUnitRect(old.bounds), text: corrected)] = old
        let outcome = stateEditor.correct(page: page, bounds: old.bounds, recognized: old.text, text: corrected)
        return applyStateEdits(outcome, context: context)
    }

    /// Acts on the page for edits now saved: forgets blocks that are not
    /// text, corrects readings, redraws the markers.
    private func applyStateEdits(_ outcome: ComicStateEditor.Outcome, context: String?) -> StateEditResult {
        var translation: ReaderSelectionPayload?
        var closesCard = false
        for action in outcome.applied {
            switch action {
            case let .markNotText(page, rect):
                let bounds = rect.rect
                Task { [weak self] in
                    await self?.textReader.forget(page: page, bounds: bounds)
                    await self?.refreshMarkers(page: page)
                }
                if let presented, presented.page == page, rect.matches(presented.block.bounds) {
                    clearSelection()
                    closesCard = true
                }
            case let .correct(page, rect, corrected):
                let old = correctionBlocks.removeValue(forKey: action)
                if let presented, presented.page == page, rect.matches(presented.block.bounds) {
                    let shown = presented.block
                    let block = MangaReadBlock(
                        text: corrected,
                        source: shown.source,
                        isSoundEffect: false,
                        bounds: shown.bounds,
                        textBounds: shown.textBounds,
                        isVertical: shown.isVertical,
                        language: readingLanguage(for: corrected),
                        lines: shown.lines,
                        furigana: shown.furigana
                    )
                    self.presented = (page, block)
                    translation = payload(for: block, page: page, context: context)
                }
                if let old {
                    Task { [weak self] in
                        await self?.textReader.correct(page: page, block: old, text: corrected)
                    }
                }
            case let .undoNotText(page, _):
                Task { [weak self] in
                    await self?.refreshMarkers(page: page)
                }
            case .reset:
                Task { [weak self] in
                    guard let self else { return }
                    await self.refreshMarkers(page: self.currentIndex)
                }
            case .direction:
                break
            }
        }
        pageTranslationEditsApplied(outcome.applied)
        return StateEditResult(notice: outcome.notice, payload: translation, closesCard: closesCard)
    }

    /// The picture of the block on the card, a little larger than the
    /// block, for 让 AI 看图. Only made when the reader asks.
    func presentedBlockImage() -> UIImage? {
        guard let presented, let cgImage = images[presented.page]?.cgImage else { return nil }
        let bounds = presented.block.bounds.insetBy(
            dx: -max(presented.block.bounds.width * 0.08, 0.01),
            dy: -max(presented.block.bounds.height * 0.08, 0.01)
        ).intersection(CGRect(x: 0, y: 0, width: 1, height: 1))
        let rect = CGRect(
            x: bounds.minX * CGFloat(cgImage.width),
            y: bounds.minY * CGFloat(cgImage.height),
            width: bounds.width * CGFloat(cgImage.width),
            height: bounds.height * CGFloat(cgImage.height)
        ).integral
        guard let cropped = cgImage.cropping(to: rect) else { return nil }
        return UIImage(cgImage: cropped)
    }

    /// `presentedBlockImage` as a JPEG of at most `maxSide` pixels a side,
    /// reloading the page image asynchronously if it was evicted from the cache.
    func loadPresentedBlockJPEG(maxSide: CGFloat = 1_024) async -> Data? {
        guard let presented else { return nil }
        let uiImage: UIImage?
        if let cached = images[presented.page] {
            uiImage = cached
        } else {
            uiImage = await pageImage(presented.page)
        }
        guard let cgImage = uiImage?.cgImage else { return nil }
        let bounds = presented.block.bounds.insetBy(
            dx: -max(presented.block.bounds.width * 0.08, 0.01),
            dy: -max(presented.block.bounds.height * 0.08, 0.01)
        ).intersection(CGRect(x: 0, y: 0, width: 1, height: 1))
        let rect = CGRect(
            x: bounds.minX * CGFloat(cgImage.width),
            y: bounds.minY * CGFloat(cgImage.height),
            width: bounds.width * CGFloat(cgImage.width),
            height: bounds.height * CGFloat(cgImage.height)
        ).integral
        guard let cropped = cgImage.cropping(to: rect) else { return nil }
        let image = UIImage(cgImage: cropped)
        guard image.size.width > 0, image.size.height > 0 else { return nil }
        let scale = min(1, maxSide / max(image.size.width, image.size.height))
        guard scale < 1 else { return image.jpegData(compressionQuality: 0.85) }
        let size = CGSize(width: floor(image.size.width * scale), height: floor(image.size.height * scale))
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let resized = UIGraphicsImageRenderer(size: size, format: format).image { _ in
            image.draw(in: CGRect(origin: .zero, size: size))
        }
        return resized.jpegData(compressionQuality: 0.85)
    }

    // MARK: Direction and switches

    /// Turns the pages the other way at once; the notice is for a choice
    /// that could not be saved, which 重试 saves.
    @discardableResult
    func setDirection(_ newDirection: ComicReadingDirection) -> ComicStateNotice? {
        guard newDirection != direction else { return nil }
        clearSelection()
        let wasWebtoon = isWebtoon
        direction = newDirection
        // 整页翻译 (2.5.0): the blocks' reading order, and so their numbers, change.
        pageTranslationEditsChanged(pages: Set(pageRecords.keys))
        let outcome = stateEditor.setDirectionOverride(newDirection == detectedDirection ? nil : newDirection)
        if wasWebtoon != isWebtoon {
            // 竖向条漫 (2.6.0) and the turned pages swap places, on the same page.
            if isWebtoon {
                removePageController()
                installStrip()
            } else {
                removeStrip()
                installPageController()
            }
        } else if !isWebtoon {
            // The neighbours the page controller holds were made for the old direction.
            pageController.dataSource = nil
            pageController.dataSource = self
            pageController.setViewControllers([makePage(currentIndex)], direction: .forward, animated: false)
        }
        pageDidSettle()
        return outcome.isSaved ? nil : outcome.notice
    }

    func balloonMarkersChanged() {
        Task { await refreshMarkers(page: currentIndex) }
    }

    // MARK: PublicationReaderController

    func navigateBackward() {
        turn(by: -1)
    }

    func navigateForward() {
        turn(by: 1)
    }

    func navigate(to link: ReadiumShared.Link) {
        if let index = publication.readingOrder.firstIndex(where: {
            $0.url().removingFragment().isEquivalentTo(link.url().removingFragment())
        }), !isPDF {
            show(index, animated: false)
        } else if isPDF, let page = Self.pdfPage(fromFragment: link.url().string) {
            show(page - 1, animated: false)
        }
    }

    func navigate(to locator: Locator) {
        guard let index = index(for: locator) else { return }
        show(index, animated: false)
    }

    func search(_ query: String) async throws -> [Locator] {
        // The pages are pictures; there is no text layer to search.
        throw ReaderSearchError.unavailable
    }

    func crossPageContext(for sourceText: String) async -> String? {
        nil
    }

    func clearSelection() {
        cancelRead()
        clearPresented()
        for pageView in livePageViews {
            pageView.overlay.preview = nil
            if pageView.textSelection != nil {
                pageView.clearTextSelection()
                setPageTurning(enabled: true)
            }
        }
        onSelectionFrameChange?(nil)
    }

    func updateSpeechHighlight(_ highlight: ReaderSpeechHighlight?) {}

    func applyAnnotations(_ annotations: [ReaderAnnotationPresentation]) {}

    func setQuickSentenceTranslationEnabled(_ enabled: Bool) {
        if !enabled { clearSelection() }
    }

    func setQuickTranslationUnit(_ unit: ReaderQuickTranslationUnit) {}

    func setQuickSentenceTapPageTurnsDisabled(_ disabled: Bool) {}

    func applyPreferences(
        fontSize: Double,
        theme: ReaderThemeChoice,
        fontChoice: ReaderFontChoice,
        lineHeight: Double,
        paragraphSpacing: Double,
        pageMargins: Double,
        textOrientation: ReaderTextOrientationChoice,
        readingMode: ReaderReadingMode,
        customBackgroundHex: String,
        customSelectionColorHex: String
    ) {
        // A comic's selection is worked out on the light theme (2.5.0): the
        // page is white paper whatever the reader's theme; a selection colour
        // the reader chose still counts.
        let updated = ComicSelectionColors.palette(customSelectionColorHex: customSelectionColorHex)
        guard updated.fill != palette.fill || updated.stroke != palette.stroke else { return }
        palette = updated
        for case let page as ComicPageViewController in pageController.viewControllers ?? [] {
            page.pageView.overlay.palette = updated
        }
        for pageView in strip?.livePageViews ?? [] {
            pageView.overlay.palette = updated
        }
    }

    // MARK: Locators

    func locator(for index: Int) -> Locator? {
        guard (0 ..< pageCount).contains(index) else { return nil }
        let total = ComicPageProgress.totalProgression(index: index, pageCount: pageCount)
        let pageSubtitle = "第 \(index + 1) / \(pageCount) 页"
        if isPDF {
            let link = publication.readingOrder[0]
            return Locator(
                href: link.url(),
                mediaType: link.mediaType ?? .pdf,
                title: pageSubtitle,
                locations: .init(
                    fragments: ["page=\(index + 1)"],
                    progression: 0,
                    totalProgression: total,
                    position: index + 1
                )
            )
        }
        let link = publication.readingOrder[index]
        return Locator(
            href: link.url(),
            mediaType: link.mediaType ?? .jpeg,
            title: pageSubtitle,
            locations: .init(progression: 0, totalProgression: total, position: index + 1)
        )
    }

    func index(for locator: Locator) -> Int? {
        if isPDF {
            if let position = locator.locations.position {
                return min(max(position - 1, 0), pageCount - 1)
            }
            for fragment in locator.locations.fragments {
                if let page = Self.pdfPage(fromFragment: fragment) {
                    return min(max(page - 1, 0), pageCount - 1)
                }
            }
            if let total = locator.locations.totalProgression {
                return min(max(Int((total * Double(pageCount - 1)).rounded()), 0), pageCount - 1)
            }
            return nil
        }
        let href = locator.href.removingFragment()
        if let index = publication.readingOrder.firstIndex(where: {
            $0.url().removingFragment().isEquivalentTo(href)
        }) {
            return index
        }
        if let position = locator.locations.position {
            return min(max(position - 1, 0), pageCount - 1)
        }
        if let total = locator.locations.totalProgression {
            return min(max(Int((total * Double(pageCount - 1)).rounded()), 0), pageCount - 1)
        }
        return nil
    }

    private static func pdfPage(fromFragment fragment: String) -> Int? {
        guard let range = fragment.range(of: "page=") else { return nil }
        let digits = fragment[range.upperBound...].prefix { $0.isNumber }
        return Int(digits)
    }
}

// MARK: - 整页翻译 (2.5.0)

/// The reader asks, is told what is sent and what it costs, and chooses
/// 只翻这一页 or 本次阅读一直开着 (while this comic stays open; never saved).
/// The page is then read in full (in the page scan's round, which gives way
/// to taps and stops with the page), its balloons and caption boxes go to the
/// service as text only, and each translated block is laid over the page in
/// place of its text. Translations are kept by page picture and block, so a
/// page seen again costs nothing (a page whose every block is kept is shown
/// without asking); a corrected block is the only one translated again, and
/// only on a page that was translated through. A block marked as not text
/// keeps its kept translation, hidden, so 撤销 brings it back for nothing.
/// Text still arriving is drawn but never kept: a stop, a turn or a failure
/// drops it, and the blocks finished before stay. As Android's
/// `ComicPageTranslationController`.
extension ComicReaderViewController {
    // MARK: Asking

    /// 整页翻译 on the top bar: the page on screen starts being read while
    /// the reader decides (nothing is sent). Returns the page asked about.
    func pageTranslationRequested() -> Int {
        let page = currentIndex
        guard pageTranslationTarget != page else { return page }
        if pageTranslationFailedPage == page {
            pageTranslationFailedPage = nil
        }
        if pageRecords[page] == nil {
            requirePageText(page)
        }
        publishPageTranslationStatus()
        return page
    }

    /// What tapping 整页翻译 on `page` finds once the page's kept translations
    /// have been read from the disk: a page whose every block is kept is
    /// shown without asking, and the plan counts only the blocks still to
    /// send. Asked again once the page has been read.
    func pageTranslationAsk(page: Int, provider: ComicPageTranslationProvider) async -> ComicPageTranslationAsk {
        if pageTranslationTarget == page { return .busy }
        guard let record = pageRecords[page] else {
            return pageTextWanted.contains(page) ? .reading : .unreadable
        }
        await loadKeptPageTranslations(record, identity: provider.identity)
        guard pageRecords[page] === record else { return .reading }
        if pageTranslationTarget == page { return .busy }
        guard !record.items.isEmpty else { return .nothing }
        let pending = ComicPageTranslationPolicy.pending(record.items, translated: Set(record.texts.keys))
        guard let batch = ComicPageTranslationPolicy.sendable(
            pending, fixedSource: provider.sourceLanguage, target: provider.targetLanguage
        ) else {
            let hasKept = record.items.contains { record.texts[$0.key] != nil }
            return hasKept ? .kept : .sameLanguage
        }
        guard provider.name != nil else { return .plan(nil) }
        let input = pageTranslationInput(items: batch.items, source: batch.source, provider: provider)
        return .plan(provider.service.pageTranslationPlan(for: input))
    }

    /// Every block of `page` was translated before: its kept translations
    /// are shown, with nothing asked or sent.
    func showKeptPageTranslation(page: Int) {
        pageTextWanted.remove(page)
        translatedPages.insert(page)
        completedPages.insert(page)
        if pageTranslationFailedPage == page {
            pageTranslationFailedPage = nil
        }
        if originalPages.remove(page) != nil {
            applyPageTiles(page)
        }
        drawPageTranslation(page)
        publishPageTranslationStatus()
    }

    /// 取消: nothing is sent; the reading started for it stops unless 一直开着 wants it.
    func pageTranslationCancelled(page: Int) {
        guard pageTranslationTarget != page, pageTextWanted.remove(page) != nil, page == currentIndex else { return }
        // The page scan goes on as before, without the black boxes.
        pageDidSettle(after: 0)
    }

    /// Nothing to ask about (`ComicPageTranslationAsk.nothing`, `.sameLanguage`): says why.
    func pageTranslationNotNeeded(page: Int, message: String) {
        pageTranslationCancelled(page: page)
        showNotice(message)
    }

    /// 只翻这一页 (`continuous` false) or 本次阅读一直开着 for `page`.
    func startPageTranslation(page: Int, provider: ComicPageTranslationProvider, continuous: Bool) {
        pageTranslationProvider = provider
        pageTranslationContinuous = continuous
        pageTranslationStopped = false
        pageTranslationStopTracker.reset()
        if page == currentIndex {
            startPageTranslation(page, kick: true)
        }
        publishPageTranslationStatus()
    }

    /// 整页翻译 tapped while 本次阅读一直开着: turned off at once, with no
    /// question; a page being translated finishes, the next pages are left alone.
    func endContinuousPageTranslation() {
        guard pageTranslationContinuous else { return }
        pageTranslationContinuous = false
        showNotice(ComicPageTranslationPolicy.continuousOffMessage)
        publishPageTranslationStatus()
    }

    /// 停止 on the progress pill: the page on screen stops. The blocks it
    /// finished stay (and are kept); what was still arriving goes.
    func stopPageTranslation() {
        guard let page = pageTranslationTarget else { return }
        cancelPageTranslationJob()
        pageTranslationTarget = nil
        pageTranslationProgress = nil
        pageTextWanted.remove(page)
        restoringPages.remove(page)
        completedPages.remove(page)
        let hasFinished = pageRecords[page].map { record in
            record.items.contains { record.texts[$0.key] != nil }
        } ?? false
        if !hasFinished {
            translatedPages.remove(page)
        }
        publishPageTranslationStatus()
    }

    /// 重试 on 这一页没翻成: only the blocks still in the original are sent.
    func retryPageTranslation() {
        guard let failed = pageTranslationFailedPage else { return }
        pageTranslationFailedPage = nil
        pageTranslationStopped = false
        if failed == currentIndex, pageTranslationProvider != nil {
            startPageTranslation(failed, kick: true)
        }
        publishPageTranslationStatus()
    }

    /// 原图／译文.
    func togglePageTranslationOriginal() {
        let page = currentIndex
        if originalPages.contains(page) {
            originalPages.remove(page)
        } else {
            originalPages.insert(page)
        }
        applyPageTiles(page)
        publishPageTranslationStatus()
    }

    /// The final translation the page gave the block on the card, for the
    /// card: nil when it has none, or when the reader's settings now name
    /// another service or target language than the page was translated with.
    func pageTranslationForPresentedBlock(
        identity: ComicPageTranslationIdentity?
    ) -> (text: String, providerIdentifier: String, providerVersion: String)? {
        guard let presented,
              let record = pageRecords[presented.page], let source = record.source,
              identity.map({ $0.matches(source) }) ?? true,
              let item = ComicPageTranslationPolicy.item(
                  in: record.items, matching: presented.block.bounds, text: presented.block.text
              ),
              let text = record.texts[item.key]
        else { return nil }
        return (text, record.answeredBy ?? "comic-page", source.providerVersion)
    }

    /// 重新翻译 on the card of a block of a translated page: the new
    /// translation replaces the page's, on the device and on the page.
    func pageTranslationReplacedForPresentedBlock(
        text: String,
        providerIdentifier: String,
        identity: ComicPageTranslationIdentity
    ) {
        let translated = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !translated.isEmpty, let presented, translatedPages.contains(presented.page),
              let record = pageRecords[presented.page],
              let item = ComicPageTranslationPolicy.item(
                  in: record.items, matching: presented.block.bounds, text: presented.block.text
              )
        else { return }
        let key = ComicPageTranslationKey(
            pageFingerprint: record.scan.fingerprint,
            targetLanguage: identity.targetLanguage,
            providerVersion: identity.providerVersion
        )
        if record.source == key {
            record.texts[item.key] = translated
            record.provisional[item.key] = nil
            drawPageTranslation(presented.page)
        }
        let bookID = self.bookID
        let blockKey = item.key
        Task.detached(priority: .utility) {
            ComicPageTranslationStore.shared.save([blockKey: translated], source: providerIdentifier, for: key, bookID: bookID)
        }
    }

    /// The reader's translation settings may have changed: the tiles of the
    /// pages round the one on screen are drawn again, hidden when they were
    /// made with another service or language (the page on screen loads what
    /// is kept for the new settings).
    func pageTranslationSettingsChanged() {
        for page in pageRecords.keys where abs(page - currentIndex) <= 1 && page != pageTranslationTarget {
            if page == currentIndex, translatedPages.contains(page),
               let source = pageRecords[page]?.source,
               let identity = currentPageTranslationIdentity, !identity.matches(source)
            {
                translatePage(page, sends: false)
            } else {
                drawPageTranslation(page)
            }
        }
        publishPageTranslationStatus()
    }

    // MARK: Pages

    /// Has `page` read in full even with 预扫 off.
    fileprivate func requirePageText(_ page: Int) {
        pageTextWanted.insert(page)
        if page == currentIndex {
            pageDidSettle(after: 0)
        }
    }

    /// The page settled on `page` (a turn, or the reader back on screen):
    /// another page's work stops and its unfinished tiles are dropped;
    /// 一直开着 starts this one with the service the settings name now; a
    /// page translated before gets its tiles back.
    fileprivate func pageTranslationPageSettled(_ page: Int) {
        if let target = pageTranslationTarget, target != page {
            cancelPageTranslationJob()
            pageTranslationTarget = nil
            pageTranslationProgress = nil
        }
        // Tiles still being made for the page left are not wanted any more.
        pageDrawTask?.cancel()
        pageDrawTask = nil
        pageTextWanted = pageTextWanted.filter { $0 == page }
        restoringPages = restoringPages.filter { $0 == page }
        if pageTranslationFailedPage != page {
            pageTranslationFailedPage = nil
        }
        // Only the pages round this one keep their tiles.
        for far in pageTiles.keys where abs(far - page) > 1 {
            pageTiles[far] = nil
            pageRecords[far]?.drawn = [:]
            pageRecords[far]?.erased = [:]
        }
        if pageTranslationContinuous, !pageTranslationStopped, pageTranslationTarget != page,
           refreshProviderForAutomaticSend()
        {
            startPageTranslation(page, kick: false)
        } else if translatedPages.contains(page), pageTranslationTarget != page {
            if let record = pageRecords[page] {
                if let source = record.source, let identity = currentPageTranslationIdentity, !identity.matches(source) {
                    // Settings changed since: what is kept for the new ones.
                    translatePage(page, sends: false)
                } else {
                    drawPageTranslation(page)
                }
            } else {
                restoringPages.insert(page)
                pageTextWanted.insert(page)
            }
        }
        publishPageTranslationStatus()
    }

    /// The reader goes off screen: what is under way stops. `viewDidAppear`
    /// takes 本次阅读一直开着 up again.
    fileprivate func closePageTranslation() {
        cancelPageTranslationJob()
        pageTranslationTarget = nil
        pageTranslationProgress = nil
        pageTextWanted = []
        restoringPages = []
        pageDrawTask?.cancel()
        pageDrawTask = nil
        publishPageTranslationStatus()
    }

    /// A long press selects on the picture as it is.
    fileprivate func pageTranslationShowOriginal(_ page: Int) {
        guard !(pageTiles[page] ?? []).isEmpty, !originalPages.contains(page) else { return }
        originalPages.insert(page)
        applyPageTiles(page)
        publishPageTranslationStatus()
    }

    /// The reading of `page` has done `done` of `total` boxes.
    fileprivate func pageTranslationScanProgress(page: Int, done: Int, total: Int) {
        guard pageTranslationTarget == page, pageRecords[page] == nil else { return }
        pageTranslationProgress = ComicPageTranslationPolicy.readingLabel(done: done, total: total)
        publishPageTranslationStatus()
    }

    /// `scan` is `page` read in full.
    fileprivate func pageTranslationScanned(page: Int, scan: MangaPageScan) async {
        let made = await Task.detached(priority: .userInitiated) {
            ComicPageScanRecord.make(page: page, scan: scan)
        }.value
        rememberBlockBounds(made.blocks.compactMap { $0.block?.bounds }, page: page)
        pageTextWanted.remove(page)
        let items = pageTranslationItems(made.blocks, page: page)
        if let record = pageRecords[page], record.scan.fingerprint == made.fingerprint {
            record.scan = made
            record.items = items
            record.erased = [:]
        } else {
            pageRecords[page] = PageTranslationRecord(scan: made, items: items)
        }
        pageRecordOrder.removeAll { $0 == page }
        pageRecordOrder.append(page)
        while pageRecordOrder.count > Self.keptPageRecords,
              let oldest = pageRecordOrder.first(where: { $0 != currentIndex && $0 != pageTranslationTarget })
        {
            pageRecordOrder.removeAll { $0 == oldest }
            pageRecords[oldest] = nil
            pageTiles[oldest] = nil
        }
        onPageTranslationScanned?(page)
        if pageTranslationTarget == page {
            translatePage(page, sends: true)
        } else if restoringPages.remove(page) != nil {
            translatePage(page, sends: false)
        }
    }

    /// `page` could not be read for 整页翻译 (no picture, or its analysis
    /// went before the reading was done): a page being translated shows
    /// 这一页没翻成 with 重试 instead of a progress that never ends.
    fileprivate func pageTranslationScanFailed(page: Int) {
        pageTextWanted.remove(page)
        restoringPages.remove(page)
        onPageTranslationScanFailed?(page)
        guard pageTranslationTarget == page else {
            publishPageTranslationStatus()
            return
        }
        cancelPageTranslationJob()
        pageTranslationTarget = nil
        pageTranslationProgress = nil
        completedPages.remove(page)
        pageTranslationFailedPage = page
        publishPageTranslationStatus()
    }

    fileprivate func pageTranslationItems(_ blocks: [ComicPageScanBlock], page: Int) -> [ComicPageTranslationItem] {
        let state = stateStore.state(for: bookID)
        return ComicPageTranslationPolicy.items(
            blocks,
            rightToLeft: readsBlocksRightToLeft,
            isNotText: { state.isNotText(page: page, bounds: $0) },
            correction: { state.correction(page: page, bounds: $0, recognized: $1) }
        )
    }

    /// 改字, 这不是字, their 撤销, 重置 or the direction changed what pages
    /// hold: a corrected block's translation is forgotten, a block marked as
    /// not text is only hidden; on the page on screen, if it was translated
    /// through, only the blocks that need it are translated again.
    fileprivate func pageTranslationEditsApplied(_ actions: [ComicStateEditor.Action]) {
        var pages = Set<Int>()
        var everyPage = false
        var reread = Set<Int>()
        for action in actions {
            switch action {
            case let .markNotText(page, _), let .correct(page, _, _):
                pages.insert(page)
            case let .undoNotText(page, rect):
                pages.insert(page)
                // A box the page was read without (it was marked before) is
                // read now; one the reading has comes back as it was.
                if let record = pageRecords[page],
                   !record.scan.blocks.contains(where: { $0.block != nil && rect.matches($0.bounds) })
                {
                    reread.insert(page)
                }
            case .reset:
                everyPage = true
                reread.insert(currentIndex)
            case .direction:
                everyPage = true
            }
        }
        pageTranslationEditsChanged(pages: everyPage ? Set(pageRecords.keys) : pages, reread: reread)
    }

    fileprivate func pageTranslationEditsChanged(pages: Set<Int>, reread: Set<Int> = []) {
        for changed in pages.sorted() {
            guard let record = pageRecords[changed] else { continue }
            let before = record.items
            let after = pageTranslationItems(record.scan.blocks, page: changed)
            record.items = after
            let stale = ComicPageTranslationPolicy.staleKeys(before: before, after: after)
            for key in stale {
                record.drawn[key] = nil
                record.provisional[key] = nil
            }
            // Only corrected blocks lose their translation; a block marked as
            // not text keeps it (in memory and on the device), hidden.
            let corrected = ComicPageTranslationPolicy.correctedKeys(before: before, after: after)
            if !corrected.isEmpty {
                for key in corrected {
                    record.texts[key] = nil
                }
                let fingerprint = record.scan.fingerprint
                let bookID = self.bookID
                Task.detached(priority: .utility) {
                    ComicPageTranslationStore.shared.invalidate(
                        blockKeys: corrected, pageFingerprint: fingerprint, bookID: bookID
                    )
                }
            }
            drawPageTranslation(changed)
            // Sent by itself only on the page on screen, translated through
            // (not one that failed or was stopped), and while 整页翻译 has
            // not been stopped by a failure.
            guard changed == currentIndex, pageTranslationTarget != changed, completedPages.contains(changed),
                  !pageTranslationStopped, pageTranslationProvider != nil
            else { continue }
            if reread.contains(changed) {
                guard refreshProviderForAutomaticSend() else { continue }
                // Read the page again; the tiles stay until the new ones are drawn.
                pageRecords[changed] = nil
                startPageTranslation(changed, kick: true)
            } else if !ComicPageTranslationPolicy.pending(after, translated: Set(record.texts.keys)).isEmpty {
                guard refreshProviderForAutomaticSend() else { continue }
                startPageTranslation(changed, kick: true)
            }
        }
    }

    /// Before a page is sent without being asked (本次阅读一直开着, or a
    /// block changed on a translated page): 一直开着 takes the service the
    /// settings name now; after 只翻这一页 only the service confirmed is
    /// used, so once the settings name another, nothing is sent.
    private func refreshProviderForAutomaticSend() -> Bool {
        guard let provider = pageTranslationProvider else { return false }
        if pageTranslationContinuous {
            if let fresh = makePageTranslationProvider?() {
                pageTranslationProvider = fresh
            }
            return true
        }
        guard let identity = currentPageTranslationIdentity else { return true }
        return identity == provider.identity
    }

    fileprivate var currentPageTranslationIdentity: ComicPageTranslationIdentity? {
        pageTranslationIdentity?()
    }

    // MARK: Translating

    fileprivate func startPageTranslation(_ page: Int, kick: Bool) {
        cancelPageTranslationJob()
        if pageTranslationFailedPage == page {
            pageTranslationFailedPage = nil
        }
        pageTranslationTarget = page
        translatedPages.insert(page)
        completedPages.remove(page)
        restoringPages.remove(page)
        if originalPages.remove(page) != nil {
            applyPageTiles(page)
        }
        if pageRecords[page] != nil {
            translatePage(page, sends: true)
        } else {
            pageTranslationProgress = ComicPageTranslationPolicy.readingLabel(done: 0, total: 0)
            pageTextWanted.insert(page)
            if kick {
                pageDidSettle(after: 0)
            }
        }
        publishPageTranslationStatus()
    }

    fileprivate func pageTranslationInput(
        items: [ComicPageTranslationItem],
        source: LanguageCode,
        provider: ComicPageTranslationProvider
    ) -> MangaPageTranslationInput {
        return MangaPageTranslationInput(
            blocks: items.map {
                MangaPageTextBlock(number: $0.number, text: $0.text, isVertical: $0.isVertical, isCaption: $0.isCaption)
            },
            sourceLanguage: source,
            targetLanguage: provider.targetLanguage
        )
    }

    /// Drops whatever was under way, then shows what is kept for `page`
    /// and (`sends`) sends the blocks with no translation yet.
    fileprivate func translatePage(_ page: Int, sends: Bool) {
        cancelPageTranslationJob()
        let run = pageTranslationRun
        pageTranslationJob = Task { [weak self] in
            await self?.runPageTranslation(page: page, run: run, sends: sends)
        }
    }

    /// Stops the run under way: its text still arriving is dropped and
    /// redrawn without; what it finished stays.
    fileprivate func cancelPageTranslationJob() {
        pageTranslationJob?.cancel()
        pageTranslationJob = nil
        pageTranslationRun += 1
        for (page, record) in pageRecords where !record.provisional.isEmpty {
            record.provisional = [:]
            drawPageTranslation(page)
        }
    }

    private func runPageTranslation(page: Int, run: Int, sends: Bool) async {
        guard let record = pageRecords[page] else { return }
        let sender = sends ? pageTranslationProvider : nil
        let wanted = sender?.identity ?? currentPageTranslationIdentity ?? record.source.map {
            ComicPageTranslationIdentity(providerVersion: $0.providerVersion, targetLanguage: $0.targetLanguage)
        }
        guard let identity = wanted else { return }
        await loadKeptPageTranslations(record, identity: identity)
        guard run == pageTranslationRun, pageRecords[page] === record else { return }
        drawPageTranslation(page)
        guard let provider = sender else { return }
        guard !record.items.isEmpty else {
            finishPageTranslation(page)
            completedPages.insert(page)
            if !pageTranslationContinuous {
                showNotice(ComicPageTranslationPolicy.nothingToTranslate)
            }
            return
        }
        // Blocks that come in while the page is sent (改字 during the run)
        // are sent after it, under the same confirmation; a block the
        // service left out, or one in the target language, is asked once.
        var considered = Set<String>()
        var sentAny = false
        while true {
            let pending = ComicPageTranslationPolicy.pending(record.items, translated: Set(record.texts.keys))
                .filter { !considered.contains($0.key) }
            guard !pending.isEmpty else { break }
            considered.formUnion(pending.map(\.key))
            guard let batch = ComicPageTranslationPolicy.sendable(
                pending, fixedSource: provider.sourceLanguage, target: provider.targetLanguage
            ) else { continue }
            sentAny = true
            switch await translateBatch(page: page, run: run, record: record, batch: batch, provider: provider) {
            case .cancelled:
                return
            case let .failed(error):
                pageTranslationFailed(page: page, error: error)
                return
            case .done:
                guard run == pageTranslationRun, pageRecords[page] === record else { return }
            }
        }
        finishPageTranslation(page)
        completedPages.insert(page)
        if sentAny {
            pageTranslationStopTracker.succeeded()
        } else if !record.items.contains(where: { record.texts[$0.key] != nil }), !pageTranslationContinuous {
            showNotice(ComicPageTranslationPolicy.sameLanguage)
        }
    }

    private enum PageBatchOutcome {
        case done
        case failed(any Error)
        case cancelled
    }

    /// Sends one set of blocks. What the service finished is final: kept on
    /// the device and drawn, even when it failed part way; the blocks it did
    /// not finish keep their original.
    private func translateBatch(
        page: Int,
        run: Int,
        record: PageTranslationRecord,
        batch: (source: LanguageCode, items: [ComicPageTranslationItem]),
        provider: ComicPageTranslationProvider
    ) async -> PageBatchOutcome {
        guard let key = record.source else { return .cancelled }
        let input = pageTranslationInput(items: batch.items, source: batch.source, provider: provider)
        pageTranslationProgress = ComicPageTranslationPolicy.translatingLabel
        publishPageTranslationStatus()
        var byNumber: [Int: String] = [:]
        for item in batch.items {
            byNumber[item.number] = item.key
        }
        let numbers = byNumber
        let result: MangaPageTranslationResult
        do {
            result = try await ComicPageTranslationRunner.translate(input, with: provider) { [weak self] blocks in
                await self?.applyPagePartial(page: page, run: run, byNumber: numbers, blocks: blocks)
            }
        } catch {
            guard run == pageTranslationRun, !Task.isCancelled, !(error is CancellationError) else { return .cancelled }
            dropProvisionalPageTexts(page)
            return .failed(error)
        }
        guard run == pageTranslationRun, !Task.isCancelled, pageRecords[page] === record else { return .cancelled }
        var finished: [String: String] = [:]
        for (number, text) in result.translations {
            guard let blockKey = numbers[number],
                  !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            else { continue }
            finished[blockKey] = text
        }
        // Only the final answer counts: provisional text of a block that did
        // not come back goes, and the block keeps its original.
        record.provisional = [:]
        record.texts.merge(finished) { _, new in new }
        if !finished.isEmpty {
            record.answeredBy = result.providerIdentifier
            let bookID = self.bookID
            let source = result.providerIdentifier
            for (blockKey, text) in finished {
                guard let item = batch.items.first(where: { $0.key == blockKey }) else { continue }
                onPageSentenceTranslated?(
                    page, item.text, LearningRegion(item.bounds).jsonString, text, source, batch.source
                )
            }
            Task.detached(priority: .utility) {
                ComicPageTranslationStore.shared.save(finished, source: source, for: key, bookID: bookID)
            }
        }
        drawPageTranslation(page)
        if let failure = result.failure {
            return .failed(failure)
        }
        return .done
    }

    /// A block's translation is arriving: drawn, but not kept until the
    /// service has finished.
    private func applyPagePartial(page: Int, run: Int, byNumber: [Int: String], blocks: [MangaPageBlockTranslation]) {
        guard run == pageTranslationRun, pageTranslationTarget == page, let record = pageRecords[page] else { return }
        var changed = false
        for block in blocks {
            guard let blockKey = byNumber[block.number], record.texts[blockKey] == nil,
                  !block.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
                  record.provisional[blockKey] != block.text
            else { continue }
            record.provisional[blockKey] = block.text
            changed = true
        }
        if changed {
            drawPageTranslation(page)
        }
    }

    private func dropProvisionalPageTexts(_ page: Int) {
        guard let record = pageRecords[page], !record.provisional.isEmpty else { return }
        record.provisional = [:]
        drawPageTranslation(page)
    }

    /// The page failed (all of it, or after some blocks): 这一页没翻成 with
    /// 重试, unless the failure stops 整页翻译 (`ComicPageTranslationStopTracker`).
    private func pageTranslationFailed(page: Int, error: any Error) {
        dropProvisionalPageTexts(page)
        finishPageTranslation(page)
        completedPages.remove(page)
        let lasting = MangaPageTranslationPolicy.stopsContinuousTranslation(error)
        let repeated = pageTranslationStopTracker.failed(page: page, error: error)
        if lasting || (repeated && pageTranslationContinuous) {
            pageTranslationContinuous = false
            pageTranslationStopped = true
            let reason = describePageTranslationError?(error)
                ?? (error as? LocalizedError)?.errorDescription
                ?? "翻译服务暂时不可用。"
            showNotice(ComicPageTranslationPolicy.stoppedMessage(reason), forMilliseconds: 5_000)
        }
        // Trying the page again helps unless the failure is a lasting one.
        if !lasting {
            pageTranslationFailedPage = page
        }
        publishPageTranslationStatus()
    }

    private func finishPageTranslation(_ page: Int) {
        guard pageTranslationTarget == page else { return }
        pageTranslationTarget = nil
        pageTranslationProgress = nil
        publishPageTranslationStatus()
    }

    /// Reads what the device keeps for the page under `identity` into its
    /// record; a record holding another service's or language's
    /// translations starts over.
    private func loadKeptPageTranslations(_ record: PageTranslationRecord, identity: ComicPageTranslationIdentity) async {
        let key = ComicPageTranslationKey(
            pageFingerprint: record.scan.fingerprint,
            targetLanguage: identity.targetLanguage,
            providerVersion: identity.providerVersion
        )
        if record.source != key {
            record.texts = [:]
            record.provisional = [:]
            record.drawn = [:]
            record.answeredBy = nil
            record.source = key
        }
        let bookID = self.bookID
        let saved = await Task.detached(priority: .userInitiated) {
            ComicPageTranslationStore.shared.translations(for: key, bookID: bookID)
        }.value
        guard record.source == key else { return }
        for (blockKey, entry) in saved where record.texts[blockKey] == nil {
            record.texts[blockKey] = entry.text
            if record.answeredBy == nil {
                record.answeredBy = entry.source
            }
        }
    }

    // MARK: Drawing

    /// What the page shows for a block: its final translation, or the one
    /// still arriving; nothing while the reader's settings name another
    /// service or language than the page was translated with.
    fileprivate func shownPageText(_ record: PageTranslationRecord, key: String) -> String? {
        guard let source = record.source else { return nil }
        if let identity = currentPageTranslationIdentity, !identity.matches(source) { return nil }
        return record.texts[key] ?? record.provisional[key]
    }

    /// Draws the tiles `page` lacks (new or changed text) and drops those of
    /// blocks gone; one page at a time, in order.
    fileprivate func drawPageTranslation(_ page: Int) {
        let previous = pageDrawTask
        pageDrawTask = Task { [weak self] in
            await previous?.value
            await self?.drawPageTiles(page)
        }
    }

    private func drawPageTiles(_ page: Int) async {
        guard let record = pageRecords[page] else { return }
        let keys = Set(record.items.map(\.key))
        record.drawn = record.drawn.filter { keys.contains($0.key) && shownPageText(record, key: $0.key) != nil }
        publishPageTiles(page, record)
        guard abs(page - currentIndex) <= 1, !Task.isCancelled,
              record.items.contains(where: { shownPageText(record, key: $0.key) != nil }),
              let image = await pageImage(page)?.cgImage
        else { return }
        let language = record.source?.targetLanguage ?? .simplifiedChinese
        for item in record.items {
            guard pageRecords[page] === record, !Task.isCancelled else { return }
            guard let text = shownPageText(record, key: item.key), record.drawn[item.key]?.text != text,
                  item.scanIndex < record.scan.blocks.count,
                  let source = record.scan.blocks[item.scanIndex].erase
            else { continue }
            let cached = record.erased[item.scanIndex]
            let number = item.number
            let drawn = await Task.detached(priority: .userInitiated) { () -> (ComicPageErasedBlock?, ComicPageTile?) in
                guard let erased = cached ?? ComicPageTileRenderer.erase(source, page: image) else { return (nil, nil) }
                return (erased, ComicPageTileRenderer.tile(erased, text: text, number: number, language: language))
            }.value
            guard pageRecords[page] === record else { return }
            if let erased = drawn.0 {
                record.erased[item.scanIndex] = erased
            }
            guard let tile = drawn.1, shownPageText(record, key: item.key) == text else { continue }
            record.drawn[item.key] = (text, tile)
            publishPageTiles(page, record)
        }
    }

    private func publishPageTiles(_ page: Int, _ record: PageTranslationRecord) {
        guard pageRecords[page] === record else { return }
        let tiles = record.items.compactMap { record.drawn[$0.key]?.tile }
        pageTiles[page] = tiles.isEmpty ? nil : tiles
        applyPageTiles(page)
        publishPageTranslationStatus()
    }

    fileprivate func applyPageTiles(_ page: Int) {
        guard let pageView = pageView(for: page) else { return }
        pageView.showTranslation(pageTiles[page] ?? [], visible: !originalPages.contains(page))
        // 原图／译文 or a redrawn tile changes how the block on the card is
        // outlined; a long-press selection keeps its own.
        if let presented, presented.page == page, pageView.textSelection == nil, pageView.overlay.highlight != nil {
            pageView.overlay.highlight = highlightShape(for: presented.block, page: page)
        }
    }

    /// How the page outlines `block` (2.5.0 review): while the page shows
    /// 译文 and the block has a tile there, a plain rounded box round the
    /// translation's glyphs (no furigana bumps, not the original's columns);
    /// otherwise its lines and furigana. Android outlines it the same way.
    fileprivate func highlightShape(for block: MangaReadBlock, page: Int) -> ComicSelectionShape {
        guard !originalPages.contains(page),
              let tiles = pageTiles[page], !tiles.isEmpty,
              let record = pageRecords[page],
              let item = record.items.first(where: { item in
                  ComicPageTranslationPolicy.sameBlock(item.bounds, block.bounds)
                      && tiles.contains { $0.number == item.number }
              }),
              let tile = tiles.first(where: { $0.number == item.number })
        else { return ComicSelectionShape(block: block) }
        return ComicSelectionShape(lines: [], isVertical: block.isVertical, box: tile.textFrame)
    }

    fileprivate func publishPageTranslationStatus() {
        let page = currentIndex
        let hasTranslation = !(pageTiles[page] ?? []).isEmpty
        onPageTranslationStatusChange?(ComicPageTranslationStatus(
            progress: pageTranslationTarget == page ? pageTranslationProgress : nil,
            hasTranslation: hasTranslation,
            showsTranslation: hasTranslation && !originalPages.contains(page),
            isContinuous: pageTranslationContinuous,
            failed: pageTranslationFailedPage == page
        ))
    }
}

/// How a comic's pages sit on the progress bar (2.2.0).
enum ComicPageProgress {
    /// A page's place on the bar: the first page 0, the last 1. A book of a
    /// single page is read through on it.
    static func totalProgression(index: Int, pageCount: Int) -> Double {
        pageCount > 1 ? Double(index) / Double(pageCount - 1) : 1
    }

    /// The page a seek to `progression` lands on. Readium puts page i at
    /// i / pageCount (`PerResourcePositionsService`, `PDFPositionsService`)
    /// and `locate(progression:)` takes the last page not past it; this
    /// compares the same doubles so the label under the finger matches.
    static func landingIndex(progression: Double, pageCount: Int) -> Int {
        guard pageCount > 1 else { return 0 }
        let target = progression.isFinite ? min(max(progression, 0), 1) : 0
        var index = min(max(Int(target * Double(pageCount)), 0), pageCount - 1)
        while index + 1 < pageCount, Double(index + 1) / Double(pageCount) <= target {
            index += 1
        }
        while index > 0, Double(index) / Double(pageCount) > target {
            index -= 1
        }
        return index
    }
}
