#if DEBUG
import XCTest
import SwiftUI
@testable import Jerreader

@MainActor
final class U0ScrollTests: XCTestCase {
    @MainActor private final class ScrollRun: NSObject {
        let scroll: UIScrollView
        var frames = [Double]()
        var last = 0.0
        init(_ scroll: UIScrollView) { self.scroll = scroll }
        @objc func tick(_ display: CADisplayLink) {
            if last > 0 { frames.append((display.timestamp - last) * 1000) }
            last = display.timestamp
            scroll.contentOffset.y += 16
            if frames.count == 144 { display.invalidate() }
        }
    }

    func testLearningPageFrameIntervals() async throws {
        guard let path = ProcessInfo.processInfo.environment["JERREADER_U0_SCENE"] else {
            throw XCTSkip("Provide the approved glass scene for this comparison")
        }
        let photo = try XCTUnwrap(UIImage(contentsOfFile: path))
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let window = UIWindow(windowScene: scene)
        window.windowLevel = .alert + 1
        defer { window.isHidden = true; window.rootViewController = nil }
        func scrollView(_ view: UIView) -> UIScrollView? {
            if let scroll = view as? UIScrollView { return scroll }
            for child in view.subviews {
                if let scroll = scrollView(child) { return scroll }
            }
            return nil
        }
        var report = [String]()
        for (index, board) in [false, true, true, false].enumerated() {
            let host = UIHostingController(rootView: U0LearningList(scene: board ? photo : nil))
            window.rootViewController = host
            window.makeKeyAndVisible()
            try await Task.sleep(for: .milliseconds(800))
            let scroll = try XCTUnwrap(scrollView(host.view))
            let run = ScrollRun(scroll)
            let display = CADisplayLink(target: run, selector: #selector(ScrollRun.tick(_:)))
            display.add(to: .main, forMode: .common)
            defer { display.invalidate() }
            while run.frames.count < 144 { try await Task.sleep(for: .milliseconds(50)) }
            let samples = run.frames.dropFirst(24)
            let slow = samples.filter { $0 > 33 }.count
            let style = board ? "board" : "95"
            report.append("\(style) >33ms=\(slow) ms=" + samples.map { String(format: "%.3f", $0) }.joined(separator: ","))
            XCTAssertGreaterThan(scroll.contentOffset.y, 2000)
            if index < 2 {
                let image = UIGraphicsImageRenderer(bounds: window.bounds).image { _ in
                    window.drawHierarchy(in: window.bounds, afterScreenUpdates: true)
                }
                let shot = XCTAttachment(image: image)
                shot.name = "ios-scroll-\(style)"
                shot.lifetime = .keepAlways
                add(shot)
            }
        }
        let output = XCTAttachment(string: report.joined(separator: "\n"))
        output.name = "scroll-intervals"
        output.lifetime = .keepAlways
        add(output)
        report.forEach { print("U0 " + $0) }
    }
}

/// This is the 95 learning page layout. Both runs use the same row text and
/// metrics. The scene and glass card are the only differences between runs.
private struct U0LearningList: View {
    let scene: UIImage?
    @ViewBuilder private func labels(_ n: Int) -> some View {
        Text("練習  ·  第 \(n + 1) 组")
        Text("東京駅でコーヒーを飲みながら、本を読む。")
        Text("在东京站边喝咖啡边看书。")
    }
    var body: some View {
        if let scene {
            ScrollView {
                LazyVStack(alignment: .leading, spacing: JerreaderSpacing.md) {
                    ForEach(0..<150, id: \.self) { n in
                        VStack(alignment: .leading, spacing: JerreaderSpacing.sm) { labels(n) }
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .padding(JerreaderSpacing.md)
                            .background {
                                let shape = RoundedRectangle(cornerRadius: 22)
                                shape.fill(LinearGradient(stops: [
                                    .init(color: .white.opacity(0.72), location: 0),
                                    .init(color: .white.opacity(0.42), location: 0.48),
                                    .init(color: .white.opacity(0.58), location: 1)
                                ], startPoint: .topLeading, endPoint: .bottomTrailing))
                                .overlay(shape.strokeBorder(.white.opacity(0.95), lineWidth: 0.5))
                                .shadow(color: .black.opacity(0.10), radius: 2, y: 1)
                                .shadow(color: .black.opacity(0.13), radius: 8, y: 6)
                            }
                    }
                }
                .padding(.horizontal, JerreaderTheme.pagePadding)
                .padding(.top, JerreaderSpacing.md)
                .padding(.bottom, JerreaderSpacing.xl)
                .frame(maxWidth: 720)
                .frame(maxWidth: .infinity)
            }
            .background {
                GeometryReader { geo in
                    Image(uiImage: scene).resizable().scaledToFill()
                        .frame(width: geo.size.width, height: geo.size.height).clipped()
                        .overlay(LinearGradient(colors: [
                            Color(red: 0.969, green: 0.98, blue: 0.98).opacity(0.42),
                            Color(red: 0.953, green: 0.973, blue: 0.969).opacity(0.52)
                        ], startPoint: .top, endPoint: .bottom))
                }.ignoresSafeArea()
            }
            .scrollDismissesKeyboard(.interactively)
            .navigationBarTitleDisplayMode(.inline)
            .buttonStyle(LearningActionStyle())
        } else {
            LearningPage {
                ForEach(0..<150, id: \.self) { n in
                    LearningCard { labels(n) }
                }
            }
        }
    }
}
#endif
