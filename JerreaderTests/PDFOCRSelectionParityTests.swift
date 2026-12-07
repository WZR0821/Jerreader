import CoreGraphics
import Foundation
import XCTest
@testable import Jerreader

// 2.7.0 §3.1: the cases of shared/parity/pdf_ocr_selection.json against
// PDFOCRTextSelector; Android's ParityFixturesTest runs the same file
// against the shared Kotlin PdfOcrTextSelector. The fixture's boxes and
// taps are unit page coordinates with a top-left origin; the selector takes
// Vision's lower-left ones. (A unit test, not a host-test suite: the
// selector needs TranslationCacheStore and the reader models, which only
// build inside the app.)
final class PDFOCRSelectionParityTests: XCTestCase {
    private struct Fixture: Decodable {
        struct Line: Decodable {
            let text: String
            let box: [Double]
        }

        struct Expect: Decodable, Equatable {
            let text: String
            let lines: [Int]
        }

        struct Case: Decodable {
            let name: String
            let language: String?
            let paperMode: Bool
            let mode: String
            let tap: [Double]
            let lines: [Line]
            let expect: Expect?
        }

        let cases: [Case]
    }

    func testSelectorMatchesSharedFixture() throws {
        let url = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .appendingPathComponent("shared/parity/pdf_ocr_selection.json")
        let fixture = try JSONDecoder().decode(Fixture.self, from: Data(contentsOf: url))
        XCTAssertGreaterThanOrEqual(fixture.cases.count, 10)

        for item in fixture.cases {
            let observations = item.lines.map {
                PDFOCRTextObservation(
                    text: $0.text,
                    boundingBox: CGRect(
                        x: $0.box[0],
                        y: 1 - $0.box[1] - $0.box[3],
                        width: $0.box[2],
                        height: $0.box[3]
                    )
                )
            }
            let point = CGPoint(x: item.tap[0], y: 1 - item.tap[1])
            let language = item.language.flatMap(LanguageCode.init(rawValue:))
            let selection = item.mode == "paragraph"
                ? PDFOCRTextSelector.paragraph(
                    at: point,
                    observations: observations,
                    preferredLanguage: language,
                    paperMode: item.paperMode
                )
                : PDFOCRTextSelector.sentence(
                    at: point,
                    observations: observations,
                    preferredLanguage: language,
                    paperMode: item.paperMode
                )
            let got = selection.map { Fixture.Expect(text: $0.text, lines: $0.lineIndices) }
            XCTAssertEqual(got, item.expect, item.name)
        }
    }
}
