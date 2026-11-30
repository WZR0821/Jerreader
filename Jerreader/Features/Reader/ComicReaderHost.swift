import CoreGraphics
import ImageIO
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
    var highlight: CGRect? { didSet { setNeedsLayout() } }
    var markers: [CGRect] = [] { didSet { setNeedsLayout() } }
    var selection: CGRect? { didSet { setNeedsLayout() } }
    var zoomScale: CGFloat = 1 { didSet { setNeedsLayout() } }
    var palette: ReaderSelectionVisualPalette = .light { didSet { applyColors() } }

    private let highlightLayer = CAShapeLayer()
    private let markerLayer = CAShapeLayer()
    private let selectionLayer = CAShapeLayer()

    override init(frame: CGRect) {
        super.init(frame: frame)
        isUserInteractionEnabled = false
        backgroundColor = .clear
        for shape in [markerLayer, highlightLayer, selectionLayer] {
            layer.addSublayer(shape)
        }
        markerLayer.fillColor = UIColor.clear.cgColor
        markerLayer.lineDashPattern = [5, 4]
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
        for shape in [markerLayer, highlightLayer, selectionLayer] {
            shape.frame = bounds
        }
        highlightLayer.lineWidth = 2 / scale
        markerLayer.lineWidth = 1.5 / scale
        selectionLayer.lineWidth = 2 / scale
        highlightLayer.path = highlight.map { path($0, radius: 8) }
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
        guard let pageView, !pageView.isZoomedIn else { return true }
        return !pageView.isInPageTurnZone(touch.location(in: pageView))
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

    private var fittedForSize: CGSize = .zero
    private var dragStart: CGPoint?
    private let tapArbiter = ComicTapArbiter()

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
        addGestureRecognizer(press)

        isAccessibilityElement = true
        accessibilityTraits = .image
        accessibilityHint = "轻点对白翻译；长按后拖动可以框选文字"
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
        onGeometryChange?()
    }

    func scrollViewDidScroll(_ scrollView: UIScrollView) {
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
        onTap?(unitPoint(at: point), convert(point, to: superview))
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
        let point = gesture.location(in: imageView)
        let size = imageView.bounds.size
        guard size.width > 0, size.height > 0 else { return }
        func unit(_ p: CGPoint) -> CGPoint {
            CGPoint(x: min(max(p.x / size.width, 0), 1), y: min(max(p.y / size.height, 0), 1))
        }
        switch gesture.state {
        case .began:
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
        NSLayoutConstraint.activate([
            spinner.centerXAnchor.constraint(equalTo: view.centerXAnchor),
            spinner.centerYAnchor.constraint(equalTo: view.centerYAnchor),
        ])
        pageView.accessibilityLabel = "第 \(index + 1) 页"
        load()
    }

    private func load() {
        guard pageView.image == nil, loadTask == nil else { return }
        spinner.startAnimating()
        loadTask = Task { [weak self] in
            guard let self else { return }
            let image = await loader(index)
            spinner.stopAnimating()
            pageView.image = image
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
        readTask?.cancel()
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
        page.pageView.onBoxDragActive = { [weak self] active in
            if active { self?.flashTask?.cancel() }
            self?.setPageTurning(enabled: !active)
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
        readTask?.cancel()
        knownBlockBounds = knownBlockBounds.filter { abs($0.key - currentIndex) <= 2 }
        clearPresented()
        if let locator = locator(for: currentIndex) {
            onLocationChange?(locator)
        }
        pageDidSettle()
    }

    /// Labels the page and, if allowed, reads its balloons in the background.
    private func pageDidSettle() {
        scanTask?.cancel()
        let index = currentIndex
        scanTask = Task { [weak self] in
            try? await Task.sleep(for: .milliseconds(450))
            guard let self, !Task.isCancelled, index == self.currentIndex else { return }
            await self.prepare(index)
            // The balloons by geometry first: from here an edge tap knows at
            // once whether it is on one, before anything has been read.
            if !Task.isCancelled, let balloons = await self.textReader.enclosedBounds(page: index) {
                self.rememberBlockBounds(balloons, page: index)
            }
            guard !Task.isCancelled, ComicReaderDefaults.prescansBalloons else { return }
            let blocks = await self.textReader.scanEnclosedText(page: index)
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
        guard ComicReaderDefaults.showsBalloonMarkers else {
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
        let edge = max(64, width * 0.18)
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
        readTask?.cancel()
        readTask = Task { [weak self] in
            guard let self else { return }
            let outcome = await self.readWithActivity(page: page) {
                await self.textReader.read(page: page, at: unitPoint)
            }
            guard !Task.isCancelled, page == self.currentIndex else { return }
            self.handle(outcome, page: page, zone: zone, manual: false)
        }
    }

    private func handleBox(page: Int, unitRect: CGRect) {
        readTask?.cancel()
        readTask = Task { [weak self] in
            guard let self else { return }
            let outcome = await self.readWithActivity(page: page) {
                await self.textReader.read(page: page, in: unitRect)
            }
            self.pageView(for: page)?.overlay.selection = nil
            guard !Task.isCancelled, page == self.currentIndex else { return }
            self.handle(outcome, page: page, zone: .middle, manual: true)
        }
    }

    /// Prepares the page, reads, and shows 正在识字… if it takes a moment.
    private func readWithActivity(
        page: Int,
        _ read: @escaping @MainActor () async -> MangaReadOutcome
    ) async -> MangaReadOutcome {
        let activity = Task { [weak self] in
            try? await Task.sleep(for: .milliseconds(350))
            guard !Task.isCancelled else { return }
            self?.showActivity("正在识别这里的字…")
        }
        await prepare(page)
        let outcome = await read()
        activity.cancel()
        hideActivity("正在识别这里的字…")
        return outcome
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
            if let corrected = state.correction(page: page, bounds: found.bounds) {
                block = MangaReadBlock(
                    text: corrected,
                    source: found.source,
                    isSoundEffect: false,
                    bounds: found.bounds,
                    textBounds: found.textBounds,
                    isVertical: found.isVertical,
                    language: readingLanguage(for: corrected)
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

    private func showNotice(_ message: String) {
        showActivity(message)
        noticeTask = Task { [weak self] in
            try? await Task.sleep(for: .milliseconds(2_400))
            guard !Task.isCancelled else { return }
            self?.hideActivity(message)
        }
    }

    // MARK: Translation

    private func present(_ block: MangaReadBlock, page: Int) {
        presented = (page, block)
        pageView(for: page)?.overlay.highlight = block.bounds
        let frame = frameInWindow(for: block, page: page)
        onSelectionFrameChange?(frame)
        let rightToLeft = direction == .rightToLeft
        Task { [weak self] in
            guard let self else { return }
            let context = await self.textReader.context(page: page, for: block, rightToLeft: rightToLeft)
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

    private func frameInWindow(for block: MangaReadBlock, page: Int) -> CGRect? {
        pageView(for: page)?.frameInWindow(unitRect: block.bounds)
    }

    private func reportPresentedFrame() {
        guard let presented else { return }
        onSelectionFrameChange?(frameInWindow(for: presented.block, page: presented.page))
    }

    private func clearPresented() {
        if let presented {
            pageView(for: presented.page)?.overlay.highlight = nil
        }
        presented = nil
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

    func resetLearnedChanges() {
        stateStore.update(bookID) { state in
            state.notText = [:]
            state.corrections = [:]
        }
        Task { [weak self] in
            guard let self else { return }
            await self.refreshMarkers(page: self.currentIndex)
        }
    }

    /// The reader says the box on the card is not text: it is remembered for
    /// this book and never offered again.
    func markPresentedBlockNotText() {
        guard let presented else { return }
        let bounds = presented.block.bounds
        let page = presented.page
        stateStore.update(bookID) { state in
            state.notText[String(page), default: []].append(ComicUnitRect(bounds))
        }
        Task { [weak self] in
            await self?.textReader.forget(page: page, bounds: bounds)
            await self?.refreshMarkers(page: page)
        }
        clearSelection()
    }

    /// The reader corrected the reading on the card. Returns the request to
    /// translate the corrected text with, beside the same balloons.
    func correctPresentedBlock(_ text: String, context: String?) -> ReaderSelectionPayload? {
        let corrected = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let presented, !corrected.isEmpty else { return nil }
        let page = presented.page
        let old = presented.block
        let block = MangaReadBlock(
            text: corrected,
            source: old.source,
            isSoundEffect: false,
            bounds: old.bounds,
            textBounds: old.textBounds,
            isVertical: old.isVertical,
            language: readingLanguage(for: corrected)
        )
        stateStore.update(bookID) { state in
            state.corrections[String(page), default: []].removeAll { $0.bounds.matches(old.bounds) }
            state.corrections[String(page), default: []].append(
                ComicBookState.Correction(bounds: ComicUnitRect(old.bounds), text: corrected)
            )
        }
        self.presented = (page, block)
        Task { [weak self] in
            await self?.textReader.correct(page: page, block: old, text: corrected)
        }
        return payload(for: block, page: page, context: context)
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

    func setDirection(_ newDirection: ComicReadingDirection) {
        guard newDirection != direction else { return }
        clearSelection()
        direction = newDirection
        stateStore.update(bookID) { state in
            state.directionOverride = newDirection == detectedDirection ? nil : newDirection
        }
        // The neighbours the page controller holds were made for the old direction.
        pageController.dataSource = nil
        pageController.dataSource = self
        pageController.setViewControllers([makePage(currentIndex)], direction: .forward, animated: false)
        pageDidSettle()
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
        readTask?.cancel()
        clearPresented()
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
