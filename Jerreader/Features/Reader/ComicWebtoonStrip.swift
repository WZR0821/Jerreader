import CoreGraphics
import Foundation
import UIKit

// 竖向条漫（2.6.0）：漫画的第三种阅读方式。所有页面按屏宽从上到下首尾相接，
// 竖着连续滚动；点字照常识字、出卡片，点空白切换栏，没有边缘翻页。阅读位置、
// 书签和整页翻译都按屏幕中部所在的那一页算。Android 的条漫阅读按同样的规则
// （`ComicWebtoonLayout` 的页号换算、`ComicWebtoonDetection` 的抽样）。

// MARK: - Layout (pure)

/// Where the pages of a vertical strip lie, in points at the strip's width:
/// page i from `tops[i]` to `tops[i + 1]`, the pages touching. A page whose
/// size is not known yet takes the median shape of those known (1.6 times as
/// tall as wide while none is).
struct ComicWebtoonLayout: Equatable, Sendable {
    /// Height over width of a page before any page's size is known: a
    /// typical page of a strip (`ScreenshotComicRules.pageTargetPercent`).
    static let fallbackAspect: CGFloat = 1.6

    /// Each page's height over its width; nil while not known.
    private(set) var aspects: [CGFloat?]

    init(pageCount: Int) {
        aspects = Array(repeating: nil, count: max(pageCount, 0))
    }

    var pageCount: Int { aspects.count }

    /// Records a page's size; true when its place changed.
    @discardableResult
    mutating func setSize(_ size: CGSize, at index: Int) -> Bool {
        guard aspects.indices.contains(index), size.width > 0, size.height > 0,
              size.width.isFinite, size.height.isFinite
        else { return false }
        let aspect = size.height / size.width
        if let known = aspects[index], abs(known - aspect) <= known * 0.002 { return false }
        aspects[index] = aspect
        return true
    }

    /// The shape a page is laid out with now.
    func aspect(at index: Int) -> CGFloat {
        if let known = aspects[index] { return known }
        return estimatedAspect
    }

    private var estimatedAspect: CGFloat {
        let known = aspects.compactMap { $0 }.sorted()
        guard !known.isEmpty else { return Self.fallbackAspect }
        return known[(known.count - 1) / 2]
    }

    /// Each page's top at `width`, and the strip's whole height last
    /// (`pageCount + 1` values).
    func tops(width: CGFloat) -> [CGFloat] {
        var tops: [CGFloat] = [0]
        tops.reserveCapacity(pageCount + 1)
        let estimate = estimatedAspect
        var y: CGFloat = 0
        for aspect in aspects {
            y += max(1, ((aspect ?? estimate) * width).rounded())
            tops.append(y)
        }
        return tops
    }

    /// The page holding the line `y` (clamped to the strip).
    static func page(containing y: CGFloat, tops: [CGFloat]) -> Int {
        let count = tops.count - 1
        guard count > 0 else { return 0 }
        if y <= tops[0] { return 0 }
        if y >= tops[count] { return count - 1 }
        var low = 0
        var high = count - 1
        while low < high {
            let mid = (low + high + 1) / 2
            if tops[mid] <= y {
                low = mid
            } else {
                high = mid - 1
            }
        }
        return low
    }

    /// The page read now, for a screen showing the strip from `top` down
    /// `viewport` points: the page at the middle of the screen; but the
    /// first page while the strip is at its very top and the last at its
    /// very bottom, so both ends are reached however short their pages
    /// (the top wins when the whole strip fits on the screen).
    static func currentPage(top: CGFloat, viewport: CGFloat, tops: [CGFloat]) -> Int {
        let count = tops.count - 1
        guard count > 0 else { return 0 }
        let total = tops[count]
        if top <= 0.5 { return 0 }
        if top + viewport >= total - 0.5 { return count - 1 }
        return page(containing: top + viewport / 2, tops: tops)
    }

    /// Where the screen's top goes to show page `index`: the page's top when
    /// it is at least half a screen tall, else the page centred, so the page
    /// is the one at the middle; never past either end of the strip.
    static func targetTop(page index: Int, viewport: CGFloat, tops: [CGFloat]) -> CGFloat {
        let count = tops.count - 1
        guard count > 0 else { return 0 }
        let page = min(max(index, 0), count - 1)
        let height = tops[page + 1] - tops[page]
        let wanted = height >= viewport / 2 ? tops[page] : tops[page] + height / 2 - viewport / 2
        return clampedTop(wanted, viewport: viewport, total: tops[count])
    }

    static func clampedTop(_ top: CGFloat, viewport: CGFloat, total: CGFloat) -> CGFloat {
        min(max(top, 0), max(total - viewport, 0))
    }

    /// A place on the strip that survives a new layout: a page and how far
    /// down it (0 its top, 1 its bottom).
    struct Anchor: Equatable, Sendable {
        let page: Int
        let fraction: CGFloat
    }

    static func anchor(at y: CGFloat, tops: [CGFloat]) -> Anchor {
        let page = page(containing: y, tops: tops)
        guard tops.count > page + 1 else { return Anchor(page: 0, fraction: 0) }
        let height = max(tops[page + 1] - tops[page], 1)
        return Anchor(page: page, fraction: min(max((y - tops[page]) / height, 0), 1))
    }

    static func y(of anchor: Anchor, tops: [CGFloat]) -> CGFloat {
        guard tops.count > anchor.page + 1 else { return 0 }
        return tops[anchor.page] + anchor.fraction * (tops[anchor.page + 1] - tops[anchor.page])
    }

    /// The order to read page sizes in: from `start` down to the end, then
    /// back up from just above it.
    static func loadingOrder(pageCount: Int, from start: Int) -> [Int] {
        guard pageCount > 0 else { return [] }
        let first = min(max(start, 0), pageCount - 1)
        return Array(first ..< pageCount) + Array((0 ..< first).reversed())
    }
}

// MARK: - Which comics open as strips

/// Whether a comic that does not say opens as 竖向条漫 (2.6.0): most of its
/// pages taller than 2.5 times their width (`ScreenshotComicRules.defaultToWebtoon`),
/// judged on up to `sampleLimit` pages spread evenly over the book (the first
/// and the last among them). Android samples the same pages.
enum ComicWebtoonDetection {
    static let sampleLimit = 30
    private static let keyPrefix = "comic.webtoonByShape."

    /// `limit` page numbers spread over `pageCount`, in order, the first and
    /// last included: page i * (pageCount - 1) / (limit - 1) for i in 0 ..< limit.
    static func sampleIndices(pageCount: Int, limit: Int = sampleLimit) -> [Int] {
        guard pageCount > 0, limit > 0 else { return [] }
        if pageCount <= limit { return Array(0 ..< pageCount) }
        if limit == 1 { return [0] }
        var indices: [Int] = []
        for i in 0 ..< limit {
            let index = i * (pageCount - 1) / (limit - 1)
            if indices.last != index { indices.append(index) }
        }
        return indices
    }

    static func isWebtoon(_ sizes: [CGSize]) -> Bool {
        ScreenshotComicRules.defaultToWebtoon(sizes.map { (width: Int($0.width.rounded()), height: Int($0.height.rounded())) })
    }

    /// The answer kept for this library copy; a new copy (a rebuild, pages
    /// added) is judged again.
    static func cached(bookID: UUID, localFileName: String, defaults: UserDefaults = .standard) -> Bool? {
        guard let kept = defaults.string(forKey: keyPrefix + bookID.uuidString.lowercased()) else { return nil }
        let parts = kept.split(separator: "|", maxSplits: 1).map(String.init)
        guard parts.count == 2, parts[1] == localFileName else { return nil }
        return parts[0] == "1"
    }

    static func remember(_ webtoon: Bool, bookID: UUID, localFileName: String, defaults: UserDefaults = .standard) {
        defaults.set((webtoon ? "1|" : "0|") + localFileName, forKey: keyPrefix + bookID.uuidString.lowercased())
    }

    static func forget(bookID: UUID, defaults: UserDefaults = .standard) {
        defaults.removeObject(forKey: keyPrefix + bookID.uuidString.lowercased())
    }
}

// MARK: - The strip

/// The pages of a comic one under the other, as wide as the screen,
/// scrolled up and down (not zoomed in 2.6.0, as on Android). Only the pages
/// on screen and a screen above and below have views; each is a
/// `ComicPageView` in strip mode, so taps, long presses, boxes, highlights
/// and 整页翻译's tiles work on it as on a turned page, in its own unit
/// coordinates.
@MainActor
final class ComicWebtoonStripView: UIScrollView, UIScrollViewDelegate {
    /// Holds the page views; the strip zooms it.
    let contentView = UIView()

    /// Sets up a new page view (the reader's callbacks, colours, tiles).
    var configurePage: ((ComicPageView, Int) -> Void)?
    /// A page's picture.
    var loadImage: ((Int) async -> UIImage?)?
    /// The page at the middle of the screen changed.
    var onCurrentPageChange: ((Int) -> Void)?
    /// The reader started dragging the strip.
    var onUserScrollBegan: (() -> Void)?
    /// The pages moved on the screen (a scroll, a zoom, a new layout).
    var onGeometryChange: (() -> Void)?

    private(set) var layout: ComicWebtoonLayout
    private(set) var currentPage: Int
    private var tops: [CGFloat] = [0]
    private var laidOutWidth: CGFloat = 0
    private var lastBoundsSize: CGSize = .zero
    /// The page to show once the strip has a width.
    private var pendingPage: Int?
    private var pageViews: [Int: ComicPageView] = [:]
    private var loads: [Int: Task<Void, Never>] = [:]

    init(pageCount: Int, initialPage: Int) {
        layout = ComicWebtoonLayout(pageCount: pageCount)
        currentPage = min(max(initialPage, 0), max(pageCount - 1, 0))
        pendingPage = currentPage
        super.init(frame: .zero)
        delegate = self
        backgroundColor = .clear
        contentInsetAdjustmentBehavior = .never
        alwaysBounceVertical = true
        showsHorizontalScrollIndicator = false
        showsVerticalScrollIndicator = true
        // Not zoomed, as on Android (2.6.0); the zoom arithmetic stays for a
        // later version.
        minimumZoomScale = 1
        maximumZoomScale = 1
        bouncesZoom = false
        scrollsToTop = false
        contentView.backgroundColor = .clear
        addSubview(contentView)
        isAccessibilityElement = false
        accessibilityIdentifier = "comic-webtoon-strip"
        accessibilityLabel = "竖向条漫"
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    deinit {
        for load in loads.values {
            load.cancel()
        }
    }

    // MARK: Pages

    func pageView(at index: Int) -> ComicPageView? {
        pageViews[index]
    }

    /// Every page view the strip holds: those on screen and a screen round them.
    var livePageViews: [ComicPageView] {
        pageViews.keys.sorted().compactMap { pageViews[$0] }
    }

    /// The page views at least partly on screen, top first.
    var visiblePageViews: [ComicPageView] {
        visiblePages().compactMap { pageViews[$0] }
    }

    func isPageVisible(_ index: Int) -> Bool {
        visiblePages().contains(index)
    }

    /// Takes the sizes read from the pages' headers; the place on screen stays.
    func setPageSizes(_ sizes: [Int: CGSize]) {
        var changed = false
        for (index, size) in sizes where layout.setSize(size, at: index) {
            changed = true
        }
        if changed { relayout() }
    }

    /// Shows page `index` as `ComicWebtoonLayout.targetTop` places it.
    func scroll(toPage index: Int, animated: Bool) {
        guard layout.pageCount > 0 else { return }
        guard laidOutWidth > 0 else {
            pendingPage = index
            return
        }
        let zoom = zoomScale
        let top = ComicWebtoonLayout.targetTop(page: index, viewport: bounds.height / zoom, tops: tops) * zoom
        setContentOffset(CGPoint(x: contentOffset.x, y: top), animated: animated)
        if !animated { scrollViewDidScroll(self) }
    }

    // MARK: Layout

    override func layoutSubviews() {
        super.layoutSubviews()
        guard bounds.width > 0, bounds.height > 0 else { return }
        if bounds.width != laidOutWidth {
            relayout()
        } else if bounds.size != lastBoundsSize {
            lastBoundsSize = bounds.size
            updatePages()
        }
    }

    /// Places every page again at the strip's width, keeping the line at
    /// the top of the screen where it was (or showing the page asked for).
    private func relayout() {
        let width = bounds.width
        guard width > 0 else { return }
        let zoom = zoomScale
        let anchor = laidOutWidth > 0 && pendingPage == nil
            ? ComicWebtoonLayout.anchor(at: contentOffset.y / zoom, tops: tops)
            : nil
        tops = layout.tops(width: width)
        let total = tops.last ?? 0
        contentView.bounds = CGRect(x: 0, y: 0, width: width, height: total)
        contentView.center = CGPoint(x: width * zoom / 2, y: total * zoom / 2)
        contentSize = CGSize(width: width * zoom, height: total * zoom)
        for (index, view) in pageViews {
            view.frame = frame(of: index)
        }
        laidOutWidth = width
        lastBoundsSize = bounds.size
        let viewport = bounds.height / zoom
        let top: CGFloat
        if let pendingPage {
            top = ComicWebtoonLayout.targetTop(page: pendingPage, viewport: viewport, tops: tops)
            self.pendingPage = nil
        } else if let anchor {
            top = ComicWebtoonLayout.clampedTop(
                ComicWebtoonLayout.y(of: anchor, tops: tops),
                viewport: viewport,
                total: total
            )
        } else {
            top = ComicWebtoonLayout.clampedTop(contentOffset.y / zoom, viewport: viewport, total: total)
        }
        let offset = CGPoint(x: min(contentOffset.x, max(contentSize.width - bounds.width, 0)), y: top * zoom)
        if offset != contentOffset {
            contentOffset = offset
        }
        updatePages()
        updateCurrentPage()
        onGeometryChange?()
    }

    private func frame(of index: Int) -> CGRect {
        guard tops.count > index + 1 else { return .zero }
        return CGRect(x: 0, y: tops[index], width: laidOutWidth, height: tops[index + 1] - tops[index])
    }

    /// The pages showing, in content coordinates of the unzoomed strip.
    private func visiblePages(margin: CGFloat = 0) -> [Int] {
        guard laidOutWidth > 0, layout.pageCount > 0 else { return [] }
        let zoom = zoomScale
        let top = contentOffset.y / zoom - margin
        let bottom = (contentOffset.y + bounds.height) / zoom + margin
        let first = ComicWebtoonLayout.page(containing: top, tops: tops)
        let last = ComicWebtoonLayout.page(containing: max(bottom - 0.5, top), tops: tops)
        return first <= last ? Array(first ... last) : []
    }

    /// Makes views for the pages on screen and a screen round them; lets go
    /// of the others.
    private func updatePages() {
        let wanted = Set(visiblePages(margin: bounds.height / zoomScale))
        for (index, view) in pageViews where !wanted.contains(index) {
            loads[index]?.cancel()
            loads[index] = nil
            view.removeFromSuperview()
            pageViews[index] = nil
        }
        for index in wanted.sorted() where pageViews[index] == nil {
            let view = ComicPageView()
            view.isInStrip = true
            view.frame = frame(of: index)
            view.overlay.zoomScale = zoomScale
            view.accessibilityLabel = "第 \(index + 1) 页"
            view.onStripDoubleTap = { [weak self] gesture in
                self?.toggleZoom(gesture)
            }
            configurePage?(view, index)
            contentView.addSubview(view)
            pageViews[index] = view
            load(index, into: view)
        }
    }

    private func load(_ index: Int, into view: ComicPageView) {
        loads[index]?.cancel()
        loads[index] = Task { [weak self, weak view] in
            let image = await self?.loadImage?(index)
            guard !Task.isCancelled, let self, let view, self.pageViews[index] === view else { return }
            self.loads[index] = nil
            guard let image else {
                view.accessibilityValue = "这一页图片无法读取"
                return
            }
            view.image = image
            // The picture's own shape wins over the header's (or the guess).
            let pixels = image.cgImage.map { CGSize(width: $0.width, height: $0.height) } ?? image.size
            if self.layout.setSize(pixels, at: index) {
                self.relayout()
            }
        }
    }

    private func updateCurrentPage() {
        guard laidOutWidth > 0, layout.pageCount > 0 else { return }
        let zoom = zoomScale
        let page = ComicWebtoonLayout.currentPage(
            top: contentOffset.y / zoom,
            viewport: bounds.height / zoom,
            tops: tops
        )
        accessibilityValue = "第 \(page + 1) / \(layout.pageCount) 页"
        guard page != currentPage else { return }
        currentPage = page
        onCurrentPageChange?(page)
    }

    // MARK: Zoom

    private func toggleZoom(_ gesture: UITapGestureRecognizer) {
        guard maximumZoomScale > 1 else { return }
        if zoomScale > 1.01 {
            setZoomScale(1, animated: true)
            return
        }
        let point = gesture.location(in: contentView)
        let scale: CGFloat = 2.5
        let size = CGSize(width: bounds.width / scale, height: bounds.height / scale)
        zoom(
            to: CGRect(x: point.x - size.width / 2, y: point.y - size.height / 2, width: size.width, height: size.height),
            animated: true
        )
    }

    // MARK: UIScrollViewDelegate

    func viewForZooming(in scrollView: UIScrollView) -> UIView? {
        contentView
    }

    func scrollViewDidZoom(_ scrollView: UIScrollView) {
        for view in pageViews.values {
            view.overlay.zoomScale = zoomScale
        }
        updatePages()
        updateCurrentPage()
        onGeometryChange?()
    }

    func scrollViewDidScroll(_ scrollView: UIScrollView) {
        guard laidOutWidth > 0 else { return }
        updatePages()
        updateCurrentPage()
        onGeometryChange?()
    }

    func scrollViewWillBeginDragging(_ scrollView: UIScrollView) {
        onUserScrollBegan?()
    }
}
