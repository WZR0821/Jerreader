#if DEBUG
import CryptoKit
import UIKit
@preconcurrency import ReadiumShared
@preconcurrency import ReadiumNavigator
@preconcurrency import WebKit
import XCTest
@testable import Jerreader

/// Instrument a real, isolated Readium controller. No library or production reader hook.
@MainActor
final class U0ReadingTests: XCTestCase {
    func testColdBook() async throws { try await run("large") }
    func testJapaneseCurl() async throws { try await run("ja") }
    func testEnglishCurl() async throws { try await run("en") }

    private func fingerprint(_ url: URL) throws -> String {
        let stat = try url.resourceValues(forKeys: [.contentModificationDateKey])
        let hash = SHA256.hash(data: try Data(contentsOf: url, options: .mappedIfSafe))
        return "\(hash):\(try XCTUnwrap(stat.contentModificationDate).timeIntervalSince1970)"
    }

    private func resident() -> UInt64 {
        var info = mach_task_basic_info()
        var count = mach_msg_type_number_t(MemoryLayout.size(ofValue: info) / MemoryLayout<integer_t>.size)
        let status = withUnsafeMutablePointer(to: &info) {
            $0.withMemoryRebound(to: integer_t.self, capacity: Int(count)) {
                task_info(mach_task_self_, task_flavor_t(MACH_TASK_BASIC_INFO), $0, &count)
            }
        }
        XCTAssertEqual(status, KERN_SUCCESS)
        return info.resident_size
    }

    private func capture(_ name: String, view: UIView) {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let image = UIGraphicsImageRenderer(bounds: view.bounds, format: format).image { _ in
            view.drawHierarchy(in: view.bounds, afterScreenUpdates: false)
        }
        let shot = XCTAttachment(image: image)
        shot.name = name
        shot.lifetime = .keepAlways
        add(shot)
    }

    private func webPage(in root: UIView) async throws -> WKWebView {
        func webs(_ parent: UIView) -> [WKWebView] {
            if let web = parent as? WKWebView { return [web] }
            return parent.subviews.flatMap { webs($0) }
        }
        for _ in 0..<200 {
            for web in webs(root) where !web.isHidden && web.alpha > 0.01 {
                let rect = web.convert(web.bounds, to: root).intersection(root.bounds)
                guard rect.width > root.bounds.width * 0.5, rect.height > 100 else { continue }
                if (try? await web.evaluateJavaScript("""
                    (() => {
                      // Readium fixed-layout spreads put the actual resource in an iframe.
                      const loaded = d => d && d.readyState === 'complete' && !!d.body &&
                        !d.querySelector('parsererror') && (d.body.innerText.trim().length > 0 ||
                        [...d.images].some(i => i.naturalWidth > 0) || !!d.querySelector('svg image'));
                      return !!(loaded(document) || [...document.querySelectorAll('iframe')].some(f=>loaded(f.contentDocument)));
                    })()
                    """) as? Bool) == true { return web }
            }
            try await Task.sleep(for: .milliseconds(100))
        }
        throw NSError(domain: "U0.Readium.pageNotReady", code: 1)
    }

    private func run(_ kind: String) async throws {
        guard let path = ProcessInfo.processInfo.environment["JERREADER_LAYOUT_EPUB_PATH"] else {
            throw XCTSkip("Provide a local probe book folder via the layout EPUB path")
        }
        let source = URL(fileURLWithPath: path).deletingLastPathComponent().appendingPathComponent(kind + ".epub")
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        let url = try LibraryPaths.prepareDirectories(rootDirectoryURL: root).books.appendingPathComponent(kind + ".epub")
        defer { try? FileManager.default.removeItem(at: root) }
        try FileManager.default.copyItem(at: source, to: url)
        let before = try fingerprint(url)
        let sourceBefore = try fingerprint(source)
        defer {
            XCTAssertEqual(try? fingerprint(source), sourceBefore)
            XCTAssertEqual(try? fingerprint(url), before)
        }
        let book = BookRecord(title: "U0", author: "", language: kind == "en" ? "en" : "ja",
                              localFileName: url.lastPathComponent, fileFingerprint: before)
        let service = EPUBPublicationService(rootDirectoryURL: root)
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let window = UIWindow(windowScene: scene)
        let host = UIViewController()
        window.rootViewController = host
        window.windowLevel = .alert + 1
        window.makeKeyAndVisible()
        host.view.backgroundColor = UIColor(red: 0.90, green: 0.86, blue: 0.76, alpha: 1)
        defer { window.isHidden = true; window.rootViewController = nil }
        let cold = kind == "large"
        let paper = UIView(frame: window.bounds)
        paper.backgroundColor = UIColor(red: 0.992, green: 0.988, blue: 0.973, alpha: 1)
        let page = UILabel(frame: paper.bounds.insetBy(dx: 32, dy: 48))
        page.numberOfLines = 0
        page.textAlignment = .center
        page.font = .systemFont(ofSize: 30)
        page.textColor = .darkGray
        page.text = "「ちょっと待って！」\n\n東京駅で12分待つ。"
        let spinner = UIActivityIndicatorView(style: .medium)
        spinner.center = paper.center
        paper.addSubview(page)
        paper.addSubview(spinner)
        host.view.addSubview(paper)
        paper.transform = CGAffineTransform(translationX: 60, y: 145).scaledBy(x: 0.37, y: 0.37)
        try await Task.sleep(for: .milliseconds(120))
        let start = CACurrentMediaTime()
        let timer = Task { @MainActor [weak self] in
            guard cold else { return }
            for ms in [0, 92, 200, 320, 460, 700, 900, 1100, 1500, 2000, 3000] {
                let wait = Double(ms) / 1000 - (CACurrentMediaTime() - start)
                if wait > 0 { try? await Task.sleep(for: .seconds(wait)) }
                if Task.isCancelled { return }
                if ms == 900, paper.superview != nil { spinner.startAnimating() }
                self?.capture("zoom-\(Int((CACurrentMediaTime() - start) * 1000))", view: window)
            }
        }
        defer { timer.cancel() }
        UIView.animate(withDuration: 0.46) {
            paper.transform = .identity
            paper.backgroundColor = UIColor(red: 0.977, green: 0.963, blue: 0.921, alpha: 1)
            page.alpha = 0
        }
        let pub = try await service.open(book: book)
        defer { pub.close() }
        let layout = await JapanesePublicationLayoutDetector.detect(in: pub, fallbackLanguage: book.language)
        let chapter = kind == "ja" ? 4 : (kind == "en" ? 2 : 0)
        let link = pub.readingOrder[chapter]
        let locator = Locator(href: try XCTUnwrap(AnyURL(string: link.href)), mediaType: link.mediaType ?? .xhtml,
                              title: link.title, locations: .init(progression: 0))
        let reader = try EPUBReaderViewController(
            publication: pub, initialLocation: locator, fontSize: 1, theme: .light,
            fontChoice: .serif, lineHeight: 1.4, paragraphSpacing: 0, pageMargins: 1,
            textOrientation: .publication, publicationLayout: layout, readingMode: .paginated,
            customBackgroundHex: "", bookLanguage: book.language
        )
        host.addChild(reader)
        reader.view.frame = host.view.bounds
        host.view.insertSubview(reader.view, at: 0)
        reader.didMove(toParent: host)
        reader.view.layoutIfNeeded()
        defer {
            reader.willMove(toParent: nil)
            reader.view.removeFromSuperview()
            reader.removeFromParent()
        }
        let web = try await webPage(in: reader.navigator.view)
        let ready = CACurrentMediaTime() - start
        print("U0 \(kind) ready ms=\(Int(ready * 1000))")
        try await Task.sleep(for: .seconds(max(0.12, 0.46 - ready)))
        timer.cancel()
        if cold { capture("zoom-loaded", view: window) }
        UIView.animate(withDuration: 0.22, animations: { paper.alpha = 0 })
        try await Task.sleep(for: .milliseconds(110))
        if cold { capture("zoom-blend", view: window) }
        try await Task.sleep(for: .milliseconds(400))
        paper.removeFromSuperview()
        if cold {
            capture("zoom-complete", view: window)
            return
        }
        let mode = try await web.evaluateJavaScript("getComputedStyle(document.documentElement).writingMode") as? String
        XCTAssertEqual(mode, kind == "ja" ? "vertical-rl" : "horizontal-tb")
        try await turnPages(reader: reader, host: host, kind: kind)
    }

    @MainActor private final class Clock: NSObject {
        var arrival: CFTimeInterval?
        @objc func tick(_ sender: CADisplayLink) {
            arrival = CACurrentMediaTime()
            sender.invalidate()
        }
    }

    private func turnPages(reader: EPUBReaderViewController, host: UIViewController, kind: String) async throws {
        var history = [UIImage]()
        var metrics = [String]()
        let rtl = kind == "ja"
        var previous: SHA256.Digest?
        let baseline = resident()
        var peak = baseline
        for index in 0...20 {
            let web = try await webPage(in: reader.navigator.view)
            try await Task.sleep(for: .milliseconds(200))
            let snapshotStart = CACurrentMediaTime()
            let shot = try await web.takeSnapshot(configuration: nil)
            let snapshotTime = CACurrentMediaTime() - snapshotStart
            let hash = try autoreleasepool { SHA256.hash(data: try XCTUnwrap(shot.jpegData(compressionQuality: 0.65))) }
            XCTAssertNotEqual(previous, hash, "Page \(index) did not change")
            previous = hash
            if index == 20 { break }
            let controller = UIPageViewController(transitionStyle: .pageCurl, navigationOrientation: .horizontal, options: [
                .spineLocation: (rtl ? UIPageViewController.SpineLocation.max : .min).rawValue
            ])
            controller.view.backgroundColor = .clear
            controller.view.isOpaque = false
            let front = UIViewController()
            front.view = UIImageView(image: shot)
            let back = UIViewController()
            back.view.backgroundColor = .clear
            controller.setViewControllers([front], direction: .forward, animated: false)
            host.addChild(controller)
            host.view.addSubview(controller.view)
            controller.view.frame = web.convert(web.bounds, to: host.view)
            controller.didMove(toParent: host)
            controller.view.layoutIfNeeded()
            try await Task.sleep(for: .milliseconds(75))
            // A video marker on the test host, never in the reader or its
            // snapshots. The media timestamps show any delay between the
            // requested turn (magenta) and actual motion of the paper edge.
            let marker = UIView(frame: CGRect(x: 30, y: 90, width: 24, height: 24))
            marker.backgroundColor = .magenta
            marker.isUserInteractionEnabled = false
            marker.isHidden = true
            host.view.addSubview(marker)
            let clock = Clock()
            let display = CADisplayLink(target: clock, selector: #selector(Clock.tick(_:)))
            var finished = false
            let start = CACurrentMediaTime()
            marker.isHidden = false
            controller.setViewControllers([back], direction: rtl ? .reverse : .forward, animated: true) { _ in
                finished = true
            }
            display.add(to: .main, forMode: .common)
            // In a vertical spread Readium uses scroll mode. Its goForward goes
            // to the next spine resource. Use the same one-viewport step as the
            // reader's stepVerticalPage, without a second animation under the curl.
            let advance = Task { @MainActor in
                if rtl {
                    let scroll = web.scrollView
                    let width = scroll.bounds.width
                    let maximum = max(0, scroll.contentSize.width - width)
                    let from = scroll.contentOffset.x
                    let page = floor((maximum - from) / width + 0.001)
                    let to = max(0, maximum - (page + 1) * width)
                    if width > 1, from - to > 0.5 {
                        scroll.setContentOffset(CGPoint(x: to, y: scroll.contentOffset.y), animated: false)
                        return true
                    }
                }
                return await reader.navigator.goForward(options: .none)
            }
            for step in 0..<120 {
                try await Task.sleep(for: .milliseconds(16))
                if index == 0 && [2, 5, 9, 15, 22].contains(step) {
                    capture("curl-\(kind)-\(Int((CACurrentMediaTime() - start) * 1000))", view: host.view)
                }
                if finished { break }
            }
            display.invalidate()
            let first = try XCTUnwrap(clock.arrival)
            XCTAssertTrue(finished)
            let moved = await advance.value
            XCTAssertTrue(moved, "No next page for turn \(index)")
            marker.removeFromSuperview()
            controller.willMove(toParent: nil)
            controller.view.removeFromSuperview()
            controller.removeFromParent()
            if history.count == 2 { history.removeFirst() }
            history.append(shot)
            let memory = resident()
            peak = max(peak, memory)
            metrics.append("\(index + 1),\((first - start) * 1000),\(snapshotTime * 1000),\(memory)")
        }
        history.removeAll()
        try await Task.sleep(for: .seconds(2))
        let after = resident()
        print("U0 curl \(kind) turns=\(metrics.count) before=\(baseline) peak=\(peak) after=\(after)")
        metrics.forEach { print("U0 curl \(kind) " + $0) }
        let attachment = XCTAttachment(string: (["turn,firstRefreshMs,webSnapshotMs,residentBytes"] + metrics +
            ["before=\(baseline) peak=\(peak) after=\(after)"]).joined(separator: "\n"))
        attachment.name = "curl-\(kind)-metrics"
        attachment.lifetime = .keepAlways
        add(attachment)
    }
}
#endif
