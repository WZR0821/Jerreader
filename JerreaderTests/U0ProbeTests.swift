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

    func testRenderedSpineKeepsTheSampledSRGBColor() throws {
        for (i, rgb) in SpineArt.palette.enumerated() {
            let art = SpineArt(fingerprint: "sample", pixels: [rgb], pages: 200 + i)
            let key = SpinePlateKey(id: UUID(), title: i.isMultiple(of: 2) ? "山" : "A",
                                    base: art.base, band: art.band, ink: art.ink, finish: art.pages % 3,
                                    width: 72, height: 468, scale: 3, theme: .glass, dark: false)
            let image = try XCTUnwrap(key.draw())
            let data = try XCTUnwrap(image.dataProvider?.data)
            let pixels = try XCTUnwrap(CFDataGetBytePtr(data))
            // At the exact midpoint a horizontal cloth thread overlays the base.
            // Sample the gap 1 pt away, inside the flat part of all three finishes.
            let center = image.bytesPerRow * (image.height / 2 + Int(key.scale)) + 4 * (image.width / 2)
            for (channel, shift) in [16, 8, 0].enumerated() {
                let expected = art.base >> shift & 255
                XCTAssertLessThanOrEqual(abs(Int(pixels[center + channel]) - expected), 6,
                                         "Spine \(i), channel \(channel)")
            }
        }
    }

    func testProductionShelfInterruptionsAndDifferentWidths() async throws {
        let books = (0..<300).map { i in
            BookRecord(title: "合成 \(i)", author: "Jerreader", language: "ja",
                       localFileName: "\(i).epub", fileFingerprint: "synthetic-\(i)")
        }
        let art = Dictionary(uniqueKeysWithValues: books.enumerated().map { index, book in
            (book.id, SpineArt(fingerprint: book.fileFingerprint, pages: 50 + index * 2))
        })
        let slots = ShelfSlot.line(books, height: 176, covers: false, art: art)
        let ends = slots.map(\.end)
        XCTAssertEqual(slots.count, 300)
        XCTAssertGreaterThan(slots[299].width, slots[0].width)
        for i in [0, 2, 14, 57, 298, 299] {
            for time in [150, 250, 350, 500] {
                for repetition in 0..<20 {
                    let x = slots[i].center + CGFloat(repetition) / 30
                    var touch = ShelfContact(x: x, pitch: 36, longPress: 500, ends: ends)
                    touch.update(ms: time, x: x)
                    XCTAssertEqual(touch.end(inside: true, desk: -1), (time == 500 ? "menu:" : "draw:") + String(i))
                }
            }
        }
        let state = HomeTransfer()
        for i in 0..<6 {
            let slot = slots[i]
            let origin = ShelfOrigin(slot: slot, center: CGPoint(x: slot.center, y: 140))
            state.start(at: origin, replacing: i == 0 ? nil : slots[i - 1].id, reduce: false)
            XCTAssertEqual(state.trip?.incoming.slot.id, slot.id)
            XCTAssertEqual(state.trip?.delay, i == 0 ? 110 : 20)
            XCTAssertNil(state.hidden)
        }
        let trip = try XCTUnwrap(state.trip)
        XCTAssertEqual(trip.incoming.slot.id, books[5].id)
        XCTAssertEqual(ExchangeClock(trip, trip.start.addingTimeInterval(0.481)).travel, 1)
        XCTAssertEqual(ExchangeClock(trip, trip.start.addingTimeInterval(1.05)).unfold, 1)
        try await Task.sleep(for: .milliseconds(250))
        state.finish()
        XCTAssertNil(state.trip)
        XCTAssertNil(state.pending)
        state.start(at: trip.incoming, replacing: books[4].id, reduce: true)
        XCTAssertNil(state.trip)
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
