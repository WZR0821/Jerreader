import CoreGraphics
import ImageIO
import OSLog
import UIKit
@preconcurrency import ReadiumShared

// 漫画阅读页（2.2.0）：一页一张图，可左右翻页（日漫从右往左）、双指或双击放大。
// 点一下气泡就在本机找出这块字、识别、交给现有的译文卡片；长按拖出一个框可以
// 手动框选。原图不动，译文只在卡片里。

// MARK: - Page images

/// Decodes page images at most `maxPixelSide` on their long side.
enum ComicImageDecoding {
    static let displayPixelSide = 2_400

    static func decode(_ data: Data, maxPixelSide: Int = displayPixelSide) -> CGImage? {
        guard let source = CGImageSourceCreateWithData(data as CFData, [kCGImageSourceShouldCache: false] as CFDictionary) else {
            return nil
        }
        return CGImageSourceCreateThumbnailAtIndex(source, 0, [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: maxPixelSide,
            kCGImageSourceShouldCacheImmediately: true,
        ] as CFDictionary)
    }
}

/// Where a comic's pages come from. Pages are read and decoded off the
/// main actor.
protocol ComicPageSource: AnyObject, Sendable {
    var pageCount: Int { get }
    func image(at index: Int) async -> CGImage?
}

/// A CBZ (or any image publication): one reading-order resource a page.
/// The publication is only read, as the importer reads it off the main actor.
final class ComicPublicationImageSource: ComicPageSource, @unchecked Sendable {
    private let publication: Publication
    private let links: [Link]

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
        await renderer.render(index: index, maxPixelSide: ComicImageDecoding.displayPixelSide)
    }
}

// MARK: - One page

/// Draws the block being translated, the balloons the scan found and the
/// box being dragged, in unit coordinates of the page. Never takes touches.
final class ComicOverlayView: UIView {
    /// The text on the card: each of its lines, or its glyph box (2.2.3:
    /// the lines, not the whole balloon, so the drawing beside stays clear).
    var highlights: [CGRect] = [] { didSet { setNeedsLayout() } }
    /// Where a tap is being read, before there is any text (2.2.3 §4).
    var preview: [CGRect] = [] { didSet { setNeedsLayout() } }
    var markers: [CGRect] = [] { didSet { setNeedsLayout() } }
    var selection: CGRect? { didSet { setNeedsLayout() } }
    var zoomScale: CGFloat = 1 { didSet { setNeedsLayout() } }
    var palette: ReaderSelectionVisualPalette = .light { didSet { applyColors() } }

    private let highlightLayer = CAShapeLayer()
    private let previewLayer = CAShapeLayer()
    private let markerLayer = CAShapeLayer()
    private let selectionLayer = CAShapeLayer()

    override init(frame: CGRect) {
        super.init(frame: frame)
        isUserInteractionEnabled = false
        backgroundColor = .clear
        for shape in [markerLayer, previewLayer, highlightLayer, selectionLayer] {
            layer.addSublayer(shape)
        }
        markerLayer.fillColor = UIColor.clear.cgColor
        markerLayer.lineDashPattern = [5, 4]
        previewLayer.lineDashPattern = [4, 3]
        selectionLayer.lineDashPattern = [6, 4]
        applyColors()
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    private func applyColors() {
        highlightLayer.fillColor = palette.fill.cgColor
        highlightLayer.strokeColor = palette.stroke.cgColor
        previewLayer.fillColor = palette.fill.withAlphaComponent(0.12).cgColor
        previewLayer.strokeColor = palette.stroke.withAlphaComponent(0.8).cgColor
        markerLayer.strokeColor = palette.stroke.withAlphaComponent(0.55).cgColor
        selectionLayer.fillColor = palette.fill.withAlphaComponent(0.18).cgColor
        selectionLayer.strokeColor = palette.stroke.cgColor
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        let size = bounds.size
        let scale = max(zoomScale, 1)
        func path(_ unit: CGRect, radius: CGFloat) -> CGPath {
            let rect = CGRect(
                x: unit.minX * size.width,
                y: unit.minY * size.height,
                width: unit.width * size.width,
                height: unit.height * size.height
            ).insetBy(dx: -3 / scale, dy: -3 / scale)
            return UIBezierPath(roundedRect: rect, cornerRadius: radius / scale).cgPath
        }
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        for shape in [markerLayer, previewLayer, highlightLayer, selectionLayer] {
            shape.frame = bounds
        }
        highlightLayer.lineWidth = 2 / scale
        previewLayer.lineWidth = 1.5 / scale
        markerLayer.lineWidth = 1.5 / scale
        selectionLayer.lineWidth = 2 / scale
        func joined(_ rects: [CGRect], radius: CGFloat) -> CGPath? {
            guard !rects.isEmpty else { return nil }
            let joined = CGMutablePath()
            for rect in rects {
                joined.addPath(path(rect, radius: radius))
            }
            return joined
        }
        highlightLayer.path = joined(highlights, radius: 5)
        previewLayer.path = joined(preview, radius: 5)
        let markerPath = CGMutablePath()
        for marker in markers {
            markerPath.addPath(path(marker, radius: 8))
        }
        markerLayer.path = markers.isEmpty ? nil : markerPath
        selectionLayer.path = selection.map { path($0, radius: 2) }
        CATransaction.commit()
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

    private var fittedForSize: CGSize = .zero
    private var dragStart: CGPoint?
    private let tapArbiter = ComicTapArbiter()
    /// 框选 (2.2.3 §4): the next drag on the page draws a box, without a long press.
    private let boxPan = UIPanGestureRecognizer()
    var isBoxModeArmed = false {
        didSet {
            boxPan.isEnabled = isBoxModeArmed
            panGestureRecognizer.isEnabled = !isBoxModeArmed
        }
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
        overlay.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        imageView.addSubview(overlay)

        let doubleTap = UITapGestureRecognizer(target: self, action: #selector(handleDoubleTap(_:)))
        doubleTap.numberOfTapsRequired = 2
        tapArbiter.pageView = self
        doubleTap.delegate = tapArbiter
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
        accessibilityHint = "轻点对白翻译；长按文字选一个词或一行，拖动两端调整；长按空白处后拖动可以框选文字"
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
        overlay.highlights = []
        startHandle.isHidden = true
        endHandle.isHidden = true
    }

    private func showSelection() {
        guard let selection = textSelection else { return }
        overlay.highlights = Array(selection.target.segments[selection.range])
        overlay.preview = []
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
        dragBox(gesture.state, at: gesture.location(in: imageView))
        if gesture.state == .ended || gesture.state == .cancelled || gesture.state == .failed {
            isBoxModeArmed = false
        }
    }

    @objc private func handleDoubleTap(_ gesture: UITapGestureRecognizer) {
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
                panGestureRecognizer.isEnabled = !isBoxModeArmed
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
            panGestureRecognizer.isEnabled = true
            onBoxDragActive?(false)
            defer { dragStart = nil }
            guard let box = overlay.selection, box.width * size.width >= 12, box.height * size.height >= 12 else {
                overlay.selection = nil
                return
            }
            onBoxSelected?(box)
        default:
            panGestureRecognizer.isEnabled = true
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
        label.textColor = .secondaryLabel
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
    UIPageViewControllerDataSource, UIPageViewControllerDelegate
{
    var onLocationChange: ((Locator) -> Void)?
    var onSelectedText: ((ReaderSelectionPayload) -> Void)?
    var onSelectionFrameChange: ((CGRect?) -> Void)?
    var onContentTap: (() -> Void)?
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
    let language: MangaTextLanguage
    /// The book's language tag; nil when it has none, and then each reading
    /// goes by the language it points to (`MangaTextLanguage.resolved`).
    private let bookLanguageTag: String?
    private let publication: Publication
    private let source: any ComicPageSource
    private let isPDF: Bool
    private let detectedDirection: ComicReadingDirection
    private let textReader: MangaPageTextReader
    private let stateStore: ComicBookStateStore
    /// The reader's 改字, 这不是字 and direction, each saved before the page
    /// acts on it (2.2.2).
    let stateEditor: ComicStateEditor
    /// The block each 改字 still waiting to be saved was made on, so the
    /// page's reading is corrected once it is.
    private var correctionBlocks: [ComicStateEditor.Action: MangaReadBlock] = [:]
    private let pageController: UIPageViewController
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
    private var activeNotice: String?
    /// The block whose translation is on the card.
    private(set) var presented: (page: Int, block: MangaReadBlock)?
    /// The blocks read so far on the pages near the one on screen (the
    /// page scan's and the taps'), so an edge tap can tell at once whether
    /// it is on text or turns the page.
    private var knownBlockBounds: [Int: [CGRect]] = [:]
    /// Where taps during a running animated turn have taken the reader; it
    /// is shown when that turn lands.
    private var queuedTurn: Int?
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
    private var activityRead: ReadRequest?
    /// The block the read under way located, for 手输.
    private var locatedForRead: (page: Int, block: MangaReadBlock)?
    /// 正在识字… with 取消, 框选 and 手输 is shown (true) or gone (2.2.3 §4).
    var onComicReadActivityChange: ((Bool) -> Void)?
    private static let tapLog = Logger(subsystem: "com.jerreader.app", category: "ComicTap")
    private static let cachedImageCount = 5

    /// - Parameter bookFileURL: the library copy; a PDF comic's pages are
    ///   drawn from it.
    init(
        publication: Publication,
        bookFileURL: URL,
        initialLocation: Locator?,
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
        self.detectedDirection = detectedDirection ?? declared
            ?? .fallback(language: bookLanguage ?? publication.metadata.languages.first)
        direction = stateStore.state(for: bookID).directionOverride ?? self.detectedDirection
        textReader = MangaPageTextReader(bookLanguage: languageTag)
        palette = ReaderSelectionVisualStyle.palette(
            theme: theme,
            customBackgroundHex: customBackgroundHex,
            customSelectionColorHex: customSelectionColorHex
        )
        pageController = UIPageViewController(
            transitionStyle: .scroll,
            navigationOrientation: .horizontal,
            options: [.interPageSpacing: 12]
        )
        currentIndex = 0
        super.init(nibName: nil, bundle: nil)
        currentIndex = initialLocation.flatMap(index(for:)) ?? 0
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
    }

    var pageCount: Int { source.pageCount }

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .clear
        view.clipsToBounds = true
        pageController.dataSource = self
        pageController.delegate = self
        pageController.view.semanticContentAttribute = .forceLeftToRight
        pageController.view.backgroundColor = .clear
        addChild(pageController)
        pageController.view.frame = view.bounds
        pageController.view.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        view.addSubview(pageController.view)
        pageController.didMove(toParent: self)
        pageController.setViewControllers([makePage(currentIndex)], direction: .forward, animated: false)
        view.accessibilityLabel = "漫画页面"
    }

    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        onPaginationModeChange?(true)
        if let locator = locator(for: currentIndex) {
            onLocationChange?(locator)
        }
        pageDidSettle()
    }

    override func viewWillDisappear(_ animated: Bool) {
        super.viewWillDisappear(animated)
        cancelRead()
        scanTask?.cancel()
    }

    // MARK: Pages

    private func makePage(_ index: Int) -> ComicPageViewController {
        let page = ComicPageViewController(index: index) { [weak self] index in
            await self?.pageImage(index)
        }
        page.pageView.overlay.palette = palette
        page.pageView.onTap = { [weak self, weak page] unit, point in
            guard let self, let page else { return }
            self.handleTap(page: page.index, unitPoint: unit, pointInPage: point)
        }
        page.pageView.onBoxSelected = { [weak self, weak page] box in
            guard let self, let page else { return }
            self.handleBox(page: page.index, unitRect: box)
        }
        page.pageView.onGeometryChange = { [weak self, weak page] in
            guard let self, let page, self.presented?.page == page.index else { return }
            self.reportPresentedFrame()
        }
        page.pageView.onBoxDragActive = { [weak self, weak page] active in
            if active { self?.flashTask?.cancel() }
            // A text selection keeps the pages still until it is put away.
            self?.setPageTurning(enabled: !active && page?.pageView.textSelection == nil)
        }
        page.pageView.onLongPressBegan = { [weak self, weak page] unit in
            guard let self, let page else { return }
            self.offerTextSelection(page: page.index, at: unit)
        }
        page.pageView.onTextSelectionEnded = { [weak self, weak page] target, anchor, range in
            guard let self, let page else { return }
            self.readSelection(page: page.index, target: target, anchor: anchor, range: range)
        }
        page.pageView.isPageTurnZone = { [weak self] point in
            guard let self else { return false }
            return self.tapZone(at: point) != .middle
        }
        return page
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

    private func pageView(for index: Int) -> ComicPageView? {
        guard let page = currentPage, page.index == index else { return nil }
        return page.pageView
    }

    private func setPageTurning(enabled: Bool) {
        for case let scrollView as UIScrollView in pageController.view.subviews {
            scrollView.isScrollEnabled = enabled
        }
    }

    func pageViewController(
        _ pageViewController: UIPageViewController,
        viewControllerBefore viewController: UIViewController
    ) -> UIViewController? {
        guard let page = viewController as? ComicPageViewController else { return nil }
        // The page that comes from the left: the next one in a right-to-left book.
        let target = direction == .rightToLeft ? page.index + 1 : page.index - 1
        return (0 ..< pageCount).contains(target) ? makePage(target) : nil
    }

    func pageViewController(
        _ pageViewController: UIPageViewController,
        viewControllerAfter viewController: UIViewController
    ) -> UIViewController? {
        guard let page = viewController as? ComicPageViewController else { return nil }
        let target = direction == .rightToLeft ? page.index - 1 : page.index + 1
        return (0 ..< pageCount).contains(target) ? makePage(target) : nil
    }

    func pageViewController(
        _ pageViewController: UIPageViewController,
        didFinishAnimating finished: Bool,
        previousViewControllers: [UIViewController],
        transitionCompleted completed: Bool
    ) {
        guard completed, let page = currentPage, page.index != currentIndex else { return }
        for case let previous as ComicPageViewController in previousViewControllers {
            previous.pageView.resetZoom()
        }
        currentIndex = page.index
        pageDidChange()
    }

    private func show(_ index: Int, animated: Bool) {
        guard (0 ..< pageCount).contains(index), index != currentIndex || currentPage == nil else { return }
        let forward = index > currentIndex
        let navigation: UIPageViewController.NavigationDirection
        switch (forward, direction) {
        case (true, .leftToRight), (false, .rightToLeft): navigation = .forward
        default: navigation = .reverse
        }
        currentIndex = index
        if animated {
            turnAnimationDeadline = Date().addingTimeInterval(1)
            pageController.setViewControllers([makePage(index)], direction: navigation, animated: true) { [weak self] _ in
                MainActor.assumeIsolated {
                    self?.turnDidLand()
                }
            }
        } else {
            queuedTurn = nil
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
        let target = min(max((queuedTurn ?? currentIndex) + delta, 0), pageCount - 1)
        if isTurnAnimating {
            queuedTurn = target == currentIndex ? nil : target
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
        pageDidSettle()
    }

    /// Labels the page and, if allowed, reads its balloons in the background.
    /// A tap pauses this (2.2.3 §4) and starts it again at once when its
    /// own read is done; what was read before is kept, so nothing is read twice.
    private func pageDidSettle(after delay: Int = 450) {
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
    private func tapZone(at pointInPage: CGPoint) -> TapZone {
        let width = max(view.bounds.width, 1)
        let edge = max(44, width * 0.12)
        return pointInPage.x <= edge ? .left : pointInPage.x >= width - edge ? .right : .middle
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

    private func handleTap(page: Int, unitPoint: CGPoint?, pointInPage: CGPoint) {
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
        if zone != .middle, pageView(for: page)?.isZoomedIn != true,
           !isOnKnownBlock(page: page, unitPoint: unitPoint)
        {
            turnOrToggle(zone, page: page)
            return
        }
        let request = beginRead(page: page)
        let touched = Date()
        readTask = Task { [weak self] in
            guard let self else { return }
            let outcome = await self.readTap(request, at: unitPoint, touched: touched)
            guard !Task.isCancelled, self.isCurrent(request) else { return }
            self.finishRead(request)
            self.handle(outcome, page: page, zone: zone, manual: false)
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
        pageView(for: request.page)?.overlay.preview = located.highlightRects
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
                self.pageView(for: page)?.overlay.preview = located.highlightRects
            }
            let outcome = await self.textReader.read(page: page, in: unitRect)
            self.pageView(for: page)?.overlay.selection = nil
            guard !Task.isCancelled, self.isCurrent(request) else { return }
            self.finishRead(request)
            self.handle(outcome, page: page, zone: .middle, manual: true)
            self.logStage(request, "box shown", since: touched)
        }
    }

    // MARK: Text selection (2.2.3 §7)

    /// A long press: on located text its word or line is selected; anywhere
    /// else the press goes on dragging a free box.
    private func offerTextSelection(page: Int, at point: CGPoint) {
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
                self.pageView(for: page)?.overlay.highlights = block.highlightRects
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
        pageView(for: page)?.overlay.preview = []
        // The page scan waits while the reader waits (2.2.3 §4).
        scanTask?.cancel()
        return request
    }

    private func isCurrent(_ request: ReadRequest) -> Bool {
        currentRead == request && request.page == currentIndex
    }

    private func finishRead(_ request: ReadRequest) {
        guard currentRead == request else { return }
        currentRead = nil
        endActivity(request)
        pageView(for: request.page)?.overlay.preview = []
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
        pageView(for: request.page)?.overlay.preview = []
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
        guard let pageView = pageView(for: currentIndex) else { return }
        pageView.clearTextSelection()
        pageView.isBoxModeArmed = true
        setPageTurning(enabled: false)
        showNotice("拖出一个框，只框住要翻的字。", forMilliseconds: 6_000)
    }

    /// 手输 (2.2.3 §4): the read under way stops; the block it had located,
    /// if any, is the one the typed text will belong to.
    func beginTypedEntry() {
        cancelRead()
    }

    /// Whether what 手输 takes will be remembered for a located block.
    var typedEntryRemembers: Bool {
        guard let located = locatedForRead else { return false }
        return located.page == currentIndex
    }

    /// The text the reader typed for 手输: translated, and saved as the
    /// block's 改字 when the read had located one (so the next tap there
    /// uses it); otherwise only translated.
    func translateTypedText(_ text: String) -> StateEditResult {
        let typed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !typed.isEmpty else { return .none }
        if let located = locatedForRead, located.page == currentIndex {
            presented = (located.page, located.block)
            pageView(for: located.page)?.overlay.highlights = located.block.highlightRects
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
                    lines: found.lines
                )
            }
            present(block, page: page)
        case let .unreadable(bounds, _):
            if !manual, state.isNotText(page: page, bounds: bounds) {
                turnOrToggle(zone, page: page)
                return
            }
            flash(bounds, page: page)
            showNotice(manual
                ? "框里没认出字。框得紧一点、只框住字再试一次。"
                : "这里没认出字。可以长按后拖出一个框，只框住字再试。")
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
    /// `context` is given for a selection (its block's reading); a block's
    /// own context is its neighbours in reading order.
    private func present(_ block: MangaReadBlock, page: Int, context given: String? = nil) {
        presented = (page, block)
        locatedForRead = nil
        if let pageView = pageView(for: page) {
            pageView.overlay.preview = []
            pageView.overlay.highlights = block.highlightRects
        }
        let frame = frameInWindow(for: block, page: page)
        onSelectionFrameChange?(frame)
        let rightToLeft = direction == .rightToLeft
        let bookState = stateStore.state(for: bookID)
        Task { [weak self] in
            guard let self else { return }
            let context: String?
            if let given {
                context = given
            } else {
                context = await self.textReader.context(
                    page: page,
                    for: block,
                    rightToLeft: rightToLeft
                ) { bounds in
                    bookState.isNotText(page: page, bounds: bounds)
                }
            }
            guard let current = self.presented, current.page == page, current.block == block else { return }
            self.onSelectedText?(self.payload(for: block, page: page, context: context))
        }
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

    /// Where the card keeps clear of: the text's own lines (2.2.3), not
    /// the whole balloon.
    private func frameInWindow(for block: MangaReadBlock, page: Int) -> CGRect? {
        pageView(for: page)?.frameInWindow(unitRect: block.highlightBounds)
    }

    private func reportPresentedFrame() {
        guard let presented else { return }
        onSelectionFrameChange?(frameInWindow(for: presented.block, page: presented.page))
    }

    private func clearPresented() {
        if let presented, let pageView = pageView(for: presented.page) {
            pageView.overlay.highlights = []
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

    /// For a book without a language tag, the language the reading on the
    /// card was judged in, which its translation goes from; nil for a tagged
    /// book, whose translations pick their source language as before.
    var presentedResolvedLanguage: MangaTextLanguage? {
        guard bookLanguageTag == nil else { return nil }
        return presented?.block.language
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
                        lines: shown.lines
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
        direction = newDirection
        let outcome = stateEditor.setDirectionOverride(newDirection == detectedDirection ? nil : newDirection)
        // The neighbours the page controller holds were made for the old direction.
        pageController.dataSource = nil
        pageController.dataSource = self
        pageController.setViewControllers([makePage(currentIndex)], direction: .forward, animated: false)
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
        if let pageView = pageView(for: currentIndex) {
            pageView.overlay.preview = []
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
        palette = ReaderSelectionVisualStyle.palette(
            theme: theme,
            customBackgroundHex: customBackgroundHex,
            customSelectionColorHex: customSelectionColorHex
        )
        currentPage?.pageView.overlay.palette = palette
        for controller in pageController.viewControllers ?? [] {
            (controller as? ComicPageViewController)?.pageView.overlay.palette = palette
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
