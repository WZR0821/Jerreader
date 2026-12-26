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
        let view = laidOut(text, language: .simplifiedChinese)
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

    /// Same samples as the macOS comparison, laid out by the actual selectable iOS text view.
    func testChineseTranslationBreaksKeepPunctuationWordsAndNumbersTogether() throws {
        let samples = [
            "译文，不出自任何书籍，只用来让浮窗里的文字多过一屏。译文，不出自任何书籍，只用来让浮窗里的文字多过一屏。",
            "他说：“你好，Elizabeth Bennet。”然后离开了图书馆，走进雨里；没有人知道他去了哪里，连Mr. Darcy也不知道……",
            "第一章里提到的《早晨的图书馆》，是1998年出版的（初版印了3,000册），后来在Amazon上卖得很好。"
        ]
        let forbiddenHead = Set("，。、；：？！”’）》」』】…%")
        let forbiddenTail = Set("“‘（《「『【")
        let tokens = try NSRegularExpression(pattern: #"[A-Za-z]+|[0-9]+(?:,[0-9]{3})*"#)
        let fonts = [
            UIFont(name: "PingFangSC-Regular", size: 16.5) ?? UIFont.systemFont(ofSize: 16.5),
            JerreaderParagraphLayout.font(for: .large, maximumPointSize: nil)
        ]
        for font in fonts {
            for text in samples {
                let view = laidOut(text, language: .simplifiedChinese, fontOverride: font)
                let style = try XCTUnwrap(view.textStorage.attribute(.paragraphStyle, at: 0, effectiveRange: nil) as? NSParagraphStyle)
                XCTAssertEqual(style.lineBreakMode, .byWordWrapping)
                XCTAssertEqual(style.alignment, .justified)
                let full = NSRange(location: 0, length: view.textStorage.length)
                let protected = tokens.matches(in: text, range: full).map(\.range)
                for width in 200...340 {
                    let lines = try paragraphLines(view, width: CGFloat(width))
                    let context = "\(font.fontName) \(font.pointSize)pt width=\(width)"
                    XCTAssertEqual(lines.joined(), text, context)
                    XCTAssertGreaterThan(lines.count, 1, context)
                    var boundary = 0
                    for (previous, next) in zip(lines, lines.dropFirst()) {
                        boundary += previous.utf16.count
                        let detail = "\(context) \(previous)｜\(next)"
                        let head = try XCTUnwrap(next.first(where: { !$0.isWhitespace }), detail)
                        let tail = try XCTUnwrap(previous.last(where: { !$0.isWhitespace }), detail)
                        XCTAssertFalse(forbiddenHead.contains(head), "行首标点 \(detail)")
                        XCTAssertFalse(forbiddenTail.contains(tail), "行尾开括号 \(detail)")
                        XCTAssertFalse(protected.contains { $0.location < boundary && boundary < NSMaxRange($0) },
                                       "英文或数字断开 \(detail)")
                    }
                }
            }
        }
    }

    /// Hold the string, font and language fixed while changing only the width history.
    /// Also log the isolated suffix, as it lacks the preceding Mock and the earlier lines.
    func testD26TranslationLayoutBeforeAndAfterWidening() throws {
        let sentence = "这是一段为了检查窗口滚动而写的很长的 Mock 译文，不出自任何书籍，只用来让浮窗里的文字多过一屏。"
        let text = "这是 Mock 翻译结果，用于离线开发与界面测试。" + String(repeating: sentence, count: 7)
        let view = laidOut(text, language: .simplifiedChinese, initialWidth: 288)
        func report(_ label: String, _ view: JerreaderParagraphTextView, _ width: CGFloat) throws -> [String] {
            let lines = try paragraphLines(view, width: width)
            print("E4 \(label) bounds=\(view.bounds.width) container=\(view.textContainer.size.width) "
                  + "insets=\(view.textContainerInset) padding=\(view.textContainer.lineFragmentPadding) "
                  + "dot=\(view.showsStreamingDot) selected=\(view.selectedRange) lines=\(lines)")
            return lines
        }
        _ = try report("initial", view, 288)
        _ = try report("drag", view, 312)
        let widened = try report("released", view, 317)
        let fresh = try report("fresh", laidOut(text, language: .simplifiedChinese, initialWidth: 317), 317)
        XCTAssertEqual(widened, fresh, "Same width must give the same lines after resizing")
        let short = "译文，不出自任何书籍，只用来让浮窗里的文字多过一屏。"
        let isolated = laidOut(String(repeating: short, count: 2), language: .simplifiedChinese, initialWidth: 317)
        _ = try report("isolated", isolated, 317)
        _ = try report("no language attribute", laidOut(text, language: nil, initialWidth: 317), 317)
        let streaming = laidOut(text, language: .simplifiedChinese, isStreaming: true, initialWidth: 317)
        _ = try report("dot", streaming, 317)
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
        fontOverride: UIFont? = nil,
        initialWidth: CGFloat? = nil
    ) -> JerreaderParagraphTextView {
        let width = initialWidth ?? Self.width
        let font = fontOverride ?? JerreaderParagraphLayout.font(for: dynamicTypeSize, maximumPointSize: maximumPointSize)
        let view = JerreaderParagraphTextView()
        view.attributedText = JerreaderParagraphLayout.attributedText(
            text,
            font: font,
            furigana: furigana,
            language: language,
            lineSpacing: 5,
            reservesStreamingDot: isStreaming
        )
        view.dotFont = font
        view.showsStreamingDot = isStreaming
        let size = view.sizeThatFits(CGSize(width: width, height: .greatestFiniteMagnitude))
        let window = UIWindow(frame: CGRect(x: 0, y: 0, width: width + 40, height: size.height + 40))
        window.backgroundColor = .white
        window.overrideUserInterfaceStyle = .light
        view.frame = CGRect(x: 20, y: 20, width: width, height: ceil(size.height))
        window.addSubview(view)
        window.isHidden = false
        windows.append(window)
        view.layoutIfNeeded()
        return view
    }

    /// All fixtures here are single paragraphs. Reading layoutManager on a TextKit 2
    /// view would change its engine, so consult the active engine's own line ranges.
    private func paragraphLines(_ view: JerreaderParagraphTextView, width: CGFloat) throws -> [String] {
        let size = view.sizeThatFits(CGSize(width: width, height: .greatestFiniteMagnitude))
        view.frame.size = CGSize(width: width, height: ceil(size.height))
        view.layoutIfNeeded()
        XCTAssertEqual(view.textContainer.size.width, width, accuracy: 0.5)
        var ranges: [NSRange] = []
        if let manager = view.textLayoutManager {
            _ = manager.enumerateTextLayoutFragments(from: nil, options: [.ensuresLayout]) { fragment in
                ranges.append(contentsOf: fragment.textLineFragments.map(\.characterRange))
                return true
            }
        } else {
            let manager = view.layoutManager
            let glyphs = manager.glyphRange(for: view.textContainer)
            manager.enumerateLineFragments(forGlyphRange: glyphs) { _, _, _, glyphs, _ in
                ranges.append(manager.characterRange(forGlyphRange: glyphs, actualGlyphRange: nil))
            }
        }
        let text = view.textStorage.string
        let lines = try ranges.filter { $0.length > 0 }.map { range in
            let indices = try XCTUnwrap(Range(range, in: text))
            return String(text[indices])
        }
        XCTAssertEqual(lines.joined(), text, "Incomplete line ranges at \(width) pt")
        return lines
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
