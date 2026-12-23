#if DEBUG
import XCTest
import SwiftUI
import QuartzCore
@preconcurrency import Metal
@testable import Jerreader

/// A separate surface encodes the display-link index in three base-4 digits.
/// Simulator has no MTLDrawable.presentedTime. Command completion is recorded
/// separately from the movie frame carrying the visible marker.
@MainActor
private final class CompanionProbe {
    let surface = CAMetalLayer()
    let queue: MTLCommandQueue
    var inFlight = 0
    var frames = [[Double]]()
    var unavailable = 0
    var name: String { queue.device.name }

    init?(_ window: UIWindow) {
        guard let device = MTLCreateSystemDefaultDevice(),
              let queue = device.makeCommandQueue() else { return nil }
        self.queue = queue
        surface.device = device
        surface.pixelFormat = .bgra8Unorm
        surface.frame = CGRect(x: 16, y: 110, width: 8, height: 8)
        surface.drawableSize = CGSize(width: 24, height: 24)
        surface.zPosition = 9000
        window.layer.addSublayer(surface)
    }

    func submit(_ tick: Int) {
        guard inFlight < 2, let drawable = surface.nextDrawable(),
              let buffer = queue.makeCommandBuffer() else {
            unavailable += 1
            return
        }
        let pass = MTLRenderPassDescriptor()
        pass.colorAttachments[0].texture = drawable.texture
        pass.colorAttachments[0].loadAction = .clear
        pass.colorAttachments[0].storeAction = .store
        let code = max(0, tick) % 64
        pass.colorAttachments[0].clearColor = MTLClearColorMake(
            Double(code / 16) / 3, Double(code / 4 % 4) / 3, Double(code % 4) / 3, 1
        )
        guard let encoder = buffer.makeRenderCommandEncoder(descriptor: pass) else { return }
        encoder.endEncoding()
        inFlight += 1
        let requested = CACurrentMediaTime()
        buffer.addCompletedHandler { [weak self] command in
            let stamp = command.gpuEndTime
            let wall = CACurrentMediaTime()
            Task { @MainActor in
                guard let self else { return }
                self.frames.append([Double(tick), requested, stamp, wall])
                self.inFlight -= 1
            }
        }
        buffer.present(drawable)
        buffer.commit()
    }
}

@MainActor
final class U0IrisTests: XCTestCase {
    private struct Trial: Codable {
        let label: String
        let device: String
        let epoch, trigger, captureEnd, finished: Double
        let ticks: [[Double]]
        let marker: [[Double]]
        let unavailable: Int
    }

    private func save(_ window: UIWindow, _ label: String) {
        let image = UIGraphicsImageRenderer(bounds: window.bounds).image { _ in
            window.drawHierarchy(in: window.bounds, afterScreenUpdates: true)
        }
        let shot = XCTAttachment(image: image)
        shot.name = label
        shot.lifetime = .keepAlways
        add(shot)
    }

    func testSameSchemeCompositor() async throws {
        let env = ProcessInfo.processInfo.environment
        guard let first = env["JERREADER_U0_SCENE"], let session = env["JERREADER_U0_PASS"] else {
            throw XCTSkip("Run the dedicated, local U0 scene comparison")
        }
        let directory = URL(fileURLWithPath: first).deletingLastPathComponent()
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let window = UIWindow(windowScene: scene)
        window.windowLevel = .alert + 1
        defer { window.isHidden = true; window.rootViewController = nil }
        let iris = ProbeIris()
        defer { iris.stop() }
        var results: [Trial] = []
        XCTAssertTrue(JerreaderGlass.isActive)
        // Reverse the order of the glass control for the other brightness.
        // For a given scheme the only scene changes are the two decoded images,
        // their tints and the shop book. No dark/light appearance change.
        for dark in [false, true] {
            let scheme = dark ? "dark" : "light"
            let style: UIUserInterfaceStyle = dark ? .dark : .light
            window.overrideUserInterfaceStyle = style
            let images = try ["glass", "library"].map { theme in
                let url = directory.appendingPathComponent("\(theme)_scene_phone_\(scheme).jpg")
                let source = try XCTUnwrap(UIImage(contentsOfFile: url.path))
                return source.preparingForDisplay() ?? source
            }
            for glass in (dark ? [false, true] : [true, false]) {
                var point = CGPoint.zero
                let kind = glass ? "live" : "flat"
                func view(_ i: Int) -> U0HomeLab {
                    U0HomeLab(comparison: .init(image: images[i], dark: dark, liveGlass: glass,
                                                 library: i == 1, bookPosition: { point = $0 }))
                }
                let host = UIHostingController(rootView: view(0))
                host.overrideUserInterfaceStyle = style
                window.rootViewController = host
                window.makeKeyAndVisible()
                try await Task.sleep(for: .milliseconds(950))
                XCTAssertGreaterThan(point.y, window.bounds.height / 2)
                XCTAssertTrue(window.bounds.contains(point))
                let prefix = "\(session)-\(scheme)-\(kind)"
                save(window, prefix + "-glass")
                // No in-flight screen capture. First pair has no extra layer.
                // The second pair encodes a tick for comparison to movie PTS.
                for n in 0..<4 {
                    let label = prefix + "-\(n)"
                    let marker = n >= 2 ? CompanionProbe(window) : nil
                    if let marker {
                        marker.submit(-1)
                        try await Task.sleep(for: .milliseconds(220))
                    }
                    var samples = [[Double]]()
                    samples.reserveCapacity(120)
                    iris.observeFrame = { stamp, wall, transform in
                        samples.append([stamp, wall, Double(transform ?? -1)])
                        marker?.submit(samples.count)
                    }
                    let epoch = Date().timeIntervalSince1970
                    let trigger = CACurrentMediaTime()
                    iris.capture(window, point: point)
                    let captured = CACurrentMediaTime()
                    host.rootView = view(n.isMultiple(of: 2) ? 1 : 0)
                    var ended: Double?
                    iris.start(duration: 0.88) { _ in ended = CACurrentMediaTime() }
                    for _ in 0..<80 {
                        try await Task.sleep(for: .milliseconds(50))
                        if ended != nil { break }
                    }
                    let finish = try XCTUnwrap(ended)
                    try await Task.sleep(for: .milliseconds(350))
                    iris.observeFrame = nil
                    marker?.surface.removeFromSuperlayer()
                    XCTAssertEqual(host.traitCollection.userInterfaceStyle, style)
                    XCTAssertGreaterThan(samples.count, 2)
                    let entry = Trial(label: label, device: marker?.name ?? "off", epoch: epoch, trigger: trigger,
                                      captureEnd: captured, finished: finish, ticks: samples,
                                      marker: marker?.frames ?? [], unavailable: marker?.unavailable ?? 0)
                    results.append(entry)
                    print("IRIS \(label) ticks=\(samples.count) commands=\(entry.marker.count) blocked=\(entry.unavailable)")
                    if n == 0 { save(window, prefix + "-library") }
                }
                window.rootViewController = nil
            }
        }
        let data = try JSONEncoder().encode(results)
        let attachment = XCTAttachment(data: data, uniformTypeIdentifier: "public.json")
        attachment.name = "iris-" + session
        attachment.lifetime = .keepAlways
        add(attachment)
        XCTAssertEqual(results.count, 16)
    }
}
#endif
