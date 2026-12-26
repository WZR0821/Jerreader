import SwiftUI
import UIKit
import XCTest
@testable import Jerreader

/// The card's paragraphs set by UIKit (2.8.0): Chinese and Japanese reach
/// both edges, Latin text keeps a ragged edge, furigana lines are equally
/// tall with room for the readings, and the text stays selectable. Each
/// check also keeps a picture of what it measured.
@MainActor
final class ParagraphTextLayoutTests: XCTestCase {
    private static let width: CGFloat = 300

    func testChineseReachesBothEdges() {
        let text = "这是一段用来检查两端对齐的中文译文，其中夹着 DeepSeek 这样的英文单词，"
            + "还有数字 2026 和各种标点符号。每一行都应该排到右边缘，只有段落的最后一行可以短一些。"
        let view = laidOut(text, language: .simplifiedChinese)
        let lines = lineRects(of: view)
        attachPicture(of: view, named: "paragraph-chinese")
        XCTAssertGreaterThanOrEqual(lines.count, 3, "the sample must wrap: \(lines)")
        for line in lines.dropLast() {
            XCTAssertGreaterThanOrEqual(line.maxX, Self.width - 1, "a line \(line) stops short of the edge")
        }
        XCTAssertTrue(view.isSelectable && !view.isEditable, "the translation is selectable and read-only")
        XCTAssertFalse(view.textDragInteraction?.isEnabled ?? false, "a long press selects; it does not drag")
    }

    /// The case the 2.7.0 card got wrong: two lines, the second one short,
    /// where the system's push-out gave the first line's end away.
    func testATwoLineParagraphKeepsItsFirstLineFull() {
        let text = "他静静地合上书，望向窗外，远处的山在晨雾里慢慢显出轮廓，一只鸟飞过。"
        let view = laidOut(text, language: .simplifiedChinese)
        let lines = lineRects(of: view)
        attachPicture(of: view, named: "paragraph-two-lines")
        XCTAssertGreaterThanOrEqual(lines.count, 2, "the sample must wrap: \(lines)")
        XCTAssertGreaterThanOrEqual(lines[0].maxX, Self.width - 1, "the first line \(lines[0]) is short")
    }

    func testWideningChineseTranslationReflowsWithoutChangingSelection() throws {
        let text = "译文，不出自任何书籍，只用来让浮窗里的文字多过一屏。"
        let view = laidOut(text, language: .simplifiedChinese, wrapChineseTranslation: true)
        let target = (text as NSString).range(of: "浮")
        view.selectedRange = target
        let range = try XCTUnwrap(view.selectedTextRange)
        func top(_ width: CGFloat) -> CGFloat {
            view.frame.size.width = width
            view.layoutIfNeeded()
            return view.firstRect(for: range).minY
        }
        let narrow = top(236)
        let wide = top(317)
        XCTAssertGreaterThan(narrow, wide, "浮 should move up when the card widens")
        XCTAssertEqual(view.selectedRange, target)
        XCTAssertEqual(view.attributedText.string, text)
        XCTAssertTrue(view.isSelectable && !view.isEditable)
    }

    func testLatinTextKeepsARaggedEdge() {
        let text = "The quick brown fox jumps over the lazy dog while the narrow card "
            + "holds a sentence long enough to wrap over several lines of text."
        XCTAssertFalse(JerreaderParagraphLayout.isMostlyCJK(text))
        XCTAssertTrue(JerreaderParagraphLayout.isMostlyCJK("日本語の文章に English が少し混ざる。"))
        XCTAssertTrue(JerreaderParagraphLayout.isMostlyCJK("DeepSeek 翻译的中文"))
        XCTAssertFalse(JerreaderParagraphLayout.isMostlyCJK("The word 猫 means cat."))
        XCTAssertFalse(JerreaderParagraphLayout.isMostlyCJK("2026 · 123"))
        let view = laidOut(text, language: .english)
        let style = view.attributedText.attribute(.paragraphStyle, at: 0, effectiveRange: nil) as? NSParagraphStyle
        XCTAssertEqual(style?.alignment, .natural, "Latin text is not justified")
        attachPicture(of: view, named: "paragraph-latin")
    }

    func testFuriganaOnlyAddsHeightWhenThereAreReadings() {
        let kana = "あいうえお。\nまたあした。"
        let mixed = "私は学生です。\n食べました。"
        for size in [DynamicTypeSize.small, .accessibility3] {
            let plain = laidOut(kana, language: .japanese, maximumPointSize: 19, dynamicTypeSize: size)
            let enabled = laidOut(kana, furigana: true, language: .japanese, maximumPointSize: 19, dynamicTypeSize: size)
            let base = laidOut(mixed, language: .japanese, maximumPointSize: 19, dynamicTypeSize: size)
            let annotated = laidOut(mixed, furigana: true, language: .japanese, maximumPointSize: 19, dynamicTypeSize: size)
            XCTAssertEqual(enabled.attributedText.string, kana)
            XCTAssertEqual(annotated.attributedText.string, mixed)
            XCTAssertGreaterThanOrEqual(lineRects(of: plain).count, 2)
            XCTAssertEqual(lineRects(of: enabled), lineRects(of: plain))
            XCTAssertEqual(enabled.bounds.height, plain.bounds.height)
            XCTAssertGreaterThan(annotated.bounds.height, base.bounds.height)
            let points = Int(JerreaderParagraphLayout.font(for: size, maximumPointSize: 19).pointSize)
            print("RUBY_HEIGHT points=\(points) plain=\(plain.bounds.height) kana=\(enabled.bounds.height) mixed=\(base.bounds.height) annotated=\(annotated.bounds.height)")
            attachPicture(of: enabled, named: "kana-on-\(points)")
            attachPicture(of: plain, named: "kana-off-\(points)")
            attachPicture(of: annotated, named: "mixed-on-\(points)")
        }
    }

    /// Every line of furigana text is as tall, with the band for its
    /// readings over it, the first line's too: a reading cannot reach the
    /// line above. The picture shows the readings.
    func testFuriganaLinesLeaveRoomForTheReadings() {
        let text = "彼は静かに本を閉じ、窓の外を見た。遠くの山が朝霧の中から少しずつ姿を現し、"
            + "一羽の鳥が空を横切って飛んでいった。"
        let view = laidOut(text, furigana: true, language: .japanese, maximumPointSize: 19)
        let lines = lineRects(of: view)
        attachPicture(of: view, named: "paragraph-furigana")
        let font = JerreaderParagraphLayout.font(for: .large, maximumPointSize: 19)
        let height = JerreaderParagraphLayout.furiganaLineHeight(for: font)
        XCTAssertGreaterThanOrEqual(lines.count, 3, "the sample must wrap: \(lines)")
        for (above, below) in zip(lines, lines.dropFirst()) {
            XCTAssertGreaterThanOrEqual(
                below.minY - above.minY, height - 0.5,
                "lines \(above) and \(below) are closer than a line and its readings"
            )
        }
        let pitches = zip(lines, lines.dropFirst()).map { $1.minY - $0.minY }
        if let first = pitches.first {
            for pitch in pitches {
                // Selection rects are rounded to points; a point either way.
                XCTAssertEqual(pitch, first, accuracy: 1, "furigana lines differ in height: \(pitches)")
            }
        }
        // The first line's text sits under the band, inside the view.
        let firstGlyphs = view.firstRect(for: view.textRange(
            from: view.beginningOfDocument,
            to: view.position(from: view.beginningOfDocument, offset: 1) ?? view.endOfDocument
        ) ?? UITextRange())
        print("FURIGANA lines \(lines) first glyph \(firstGlyphs) band \(JerreaderParagraphLayout.rubyBand(for: font))")
        for line in lines.dropLast() {
            XCTAssertGreaterThanOrEqual(line.maxX, Self.width - 1, "a furigana line \(line) stops short of the edge")
        }
    }

    func testTheStreamingDotFollowsTheText() {
        let text = "他静静地合上书，望向窗外"
        let view = laidOut(text, language: .simplifiedChinese, isStreaming: true)
        attachPicture(of: view, named: "paragraph-streaming")
        let dot = view.subviews.first { $0.layer.cornerRadius == JerreaderParagraphLayout.streamingDotSize / 2 }
        let lines = lineRects(of: view)
        XCTAssertNotNil(dot, "the streaming dot is missing")
        if let dot, let last = lines.last {
            XCTAssertFalse(dot.isHidden, "the streaming dot is hidden")
            XCTAssertGreaterThan(dot.frame.minX, last.minX, "the dot \(dot.frame) is not after the text \(last)")
            XCTAssertGreaterThan(dot.frame.midY, last.minY, "the dot \(dot.frame) is above the last line \(last)")
            XCTAssertLessThan(dot.frame.maxY, last.maxY + 1, "the dot \(dot.frame) is under the last line \(last)")
        }
    }

    // MARK: - Helpers

    private var windows: [UIWindow] = []

    private func laidOut(
        _ text: String,
        furigana: Bool = false,
        language: LanguageCode?,
        maximumPointSize: CGFloat? = nil,
        dynamicTypeSize: DynamicTypeSize = .large,
        isStreaming: Bool = false,
        wrapChineseTranslation: Bool = false
    ) -> JerreaderParagraphTextView {
        let font = JerreaderParagraphLayout.font(for: dynamicTypeSize, maximumPointSize: maximumPointSize)
        let view = JerreaderParagraphTextView()
        view.attributedText = JerreaderParagraphLayout.attributedText(
            text,
            font: font,
            furigana: furigana,
            language: language,
            lineSpacing: 5,
            reservesStreamingDot: isStreaming,
            wrapChineseTranslation: wrapChineseTranslation
        )
        view.dotFont = font
        view.showsStreamingDot = isStreaming
        let size = view.sizeThatFits(CGSize(width: Self.width, height: .greatestFiniteMagnitude))
        let window = UIWindow(frame: CGRect(x: 0, y: 0, width: Self.width + 40, height: size.height + 40))
        window.backgroundColor = .white
        window.overrideUserInterfaceStyle = .light
        view.frame = CGRect(x: 20, y: 20, width: Self.width, height: ceil(size.height))
        window.addSubview(view)
        window.isHidden = false
        windows.append(window)
        view.layoutIfNeeded()
        return view
    }

    /// One rect a line, as the selection would draw them, in the view.
    private func lineRects(of view: JerreaderParagraphTextView) -> [CGRect] {
        guard let range = view.textRange(from: view.beginningOfDocument, to: view.endOfDocument) else { return [] }
        return view.selectionRects(for: range)
            .map(\.rect)
            .filter { !$0.isEmpty && $0.width > 1 }
            .sorted { $0.minY < $1.minY }
    }

    private func attachPicture(of view: UIView, named name: String) {
        let renderer = UIGraphicsImageRenderer(bounds: view.bounds.insetBy(dx: -8, dy: -8))
        let image = renderer.image { context in
            UIColor.white.setFill()
            context.fill(view.bounds.insetBy(dx: -8, dy: -8))
            view.drawHierarchy(in: view.bounds, afterScreenUpdates: true)
            UIColor.red.withAlphaComponent(0.5).setStroke()
            context.stroke(view.bounds)
        }
        let attachment = XCTAttachment(image: image)
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    override func tearDown() async throws {
        windows.forEach { $0.isHidden = true }
        windows.removeAll()
        try await super.tearDown()
    }
}
