#if DEBUG
import SwiftUI
import XCTest
@testable import Jerreader

@MainActor
final class U0ProbeTests: XCTestCase {
    private struct Table: Decodable {
        struct Trace: Decodable {
            let name, expect: String
            let start, raised: Int?
            let checkpoints: [[Int]]?
            let samples: [[Int]]
        }
        let columns: [String]
        let repetitions: Int
        let traces: [Trace]
    }

    func testShelfAndColumns() throws {
        let url = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("shared/parity/home_probes.json")
        let table = try JSONDecoder().decode(Table.self, from: Data(contentsOf: url))
        XCTAssertEqual(table.columns, U0HomeLab.columns)
        XCTAssertEqual(table.columns.joined().count, 40)
        XCTAssertEqual(table.repetitions, 20)
        for trace in table.traces {
            for iteration in 0..<table.repetitions {
                let dx = CGFloat(iteration) / 21
                var contact = ProbeShelfContact(x: CGFloat(trace.start ?? 54) + dx, pitch: 36, longPress: 500)
                for sample in trace.samples.dropLast() {
                    contact.update(ms: sample[0], x: CGFloat(sample[1]) + dx)
                    for check in trace.checkpoints ?? [] where check[0] == sample[0] {
                        XCTAssertEqual(contact.slot, check[1], trace.name)
                        XCTAssertEqual(contact.phase, .choosing)
                    }
                    if sample[0] == 200 { XCTAssertEqual(contact.phase, .lifting) }
                }
                if let raised = trace.raised { XCTAssertEqual(contact.slot, raised, trace.name) }
                let up = try XCTUnwrap(trace.samples.last)
                contact.update(ms: up[0], x: CGFloat(up[1]) + dx)
                let end = contact.end(inside: (0..<360).contains(up[1]) && (0..<160).contains(up[2]), desk: 5)
                XCTAssertEqual(end, trace.expect, "\(trace.name) #\(iteration)")
            }
            print("U0 shelf \(trace.name) x\(table.repetitions) -> \(trace.expect)")
        }
    }

    func testBindingProjectionAtDisplayIntervals() async throws {
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let window = UIWindow(windowScene: scene)
        window.windowLevel = .alert + 1
        let host = UIHostingController(rootView: ProbeBinding(angle: 0))
        host.safeAreaRegions = []
        window.rootViewController = host
        window.makeKeyAndVisible()
        defer { window.rootViewController = nil; window.isHidden = true }
        let bounds = window.bounds
        let region = CGRect(x: bounds.midX - 64, y: bounds.midY - 80, width: 128, height: 160)
        let renderer = UIGraphicsImageRenderer(bounds: region)
        for i in 0...28 {
            host.rootView = ProbeBinding(angle: .pi * Double(i) / 56)
            host.view.setNeedsLayout()
            host.view.layoutIfNeeded()
            try await Task.sleep(for: .milliseconds(45))
            let frame = renderer.image { _ in window.drawHierarchy(in: bounds, afterScreenUpdates: true) }
            let attachment = XCTAttachment(image: frame)
            attachment.name = String(format: "binding-%02d", i)
            attachment.lifetime = .keepAlways
            add(attachment)
        }
    }
}
#endif
