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

    func testBindingProjectionAtDisplayIntervals() throws {
        let renderer = ImageRenderer(content: ProbeBinding(angle: 0).frame(width: 128, height: 160))
        renderer.scale = 3
        for i in 0...28 {
            renderer.content = ProbeBinding(angle: .pi * Double(i) / 56).frame(width: 128, height: 160)
            let frame = try XCTUnwrap(renderer.uiImage)
            let attachment = XCTAttachment(image: frame)
            attachment.name = String(format: "binding-%02d", i)
            attachment.lifetime = .keepAlways
            add(attachment)
        }
    }
}
#endif
