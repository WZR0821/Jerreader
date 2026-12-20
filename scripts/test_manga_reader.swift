import CoreGraphics
import Foundation

// Runs the comic reader (MangaPageTextReader, 2.2.3) on drawn pages with a
// scripted recognizer, so what it does with each reading is fixed: the
// fullest crop is kept, lines are read one by one when every crop read too
// little, a reading that stays short is marked partial, a tap on a page not
// analysed yet is read from the window around it, and a long press selects
// words. The real recognizers are measured on devices, not here.

/// The reader's own rect type lives with the comic state store, which this
/// harness does not build; the reader only needs its overlap test.
struct ComicUnitRect: Equatable, Sendable {
    let x: Double, y: Double, width: Double, height: Double

    init(_ rect: CGRect) {
        x = rect.minX
        y = rect.minY
        width = rect.width
        height = rect.height
    }

    func matches(_ other: CGRect) -> Bool {
        let a = CGRect(x: x, y: y, width: width, height: height)
        let inter = a.intersection(other)
        guard !inter.isNull else { return false }
        let i = inter.width * inter.height
        let u = a.width * a.height + other.width * other.height - i
        return u > 0 && i / u >= 0.5
    }
}

/// Answers crops in order with the transcripts it was given; nil after.
actor ScriptedRecognizer: MangaTextRecognizer {
    nonisolated let readsVerticalText = true
    private var answers: [String?]
    private(set) var calls = 0
    /// 2.9.0: how many crops it was asked to read as Chinese.
    private(set) var chineseCalls = 0

    init(_ answers: [String?]) {
        self.answers = answers
    }

    func transcript(of image: CGImage, language: MangaTextLanguage) async -> String? {
        calls += 1
        if language == .chinese { chineseCalls += 1 }
        return answers.isEmpty ? nil : answers.removeFirst()
    }
}

/// The outlines a quick read reported before reading.
actor LocatedBlocks {
    private(set) var blocks: [MangaReadBlock] = []

    func add(_ block: MangaReadBlock) {
        blocks.append(block)
    }
}

private var failures = 0
private var checks = 0

private func expect(_ condition: Bool, _ message: @autoclosure () -> String) {
    checks += 1
    if !condition {
        failures += 1
        print("FAIL: \(message())")
    }
}

// MARK: Drawing

private struct Canvas {
    var image: MangaGrayImage

    init(width: Int, height: Int) {
        image = MangaGrayImage(width: width, height: height, fill: 255)
    }

    mutating func set(_ x: Int, _ y: Int, _ value: UInt8) {
        guard x >= 0, y >= 0, x < image.width, y < image.height else { return }
        image.pixels[y * image.width + x] = value
    }

    /// A letter: a hollow box `thickness` wide.
    mutating func letter(_ x0: Int, _ y0: Int, width: Int = 18, height: Int = 24, thickness: Int = 3) {
        for y in y0 ..< y0 + height {
            for x in x0 ..< x0 + width
            where x < x0 + thickness || x >= x0 + width - thickness || y < y0 + thickness || y >= y0 + height - thickness {
                set(x, y, 0)
            }
        }
    }

    /// A balloon outline.
    mutating func ring(cx: Double, cy: Double, rx: Double, ry: Double, thickness: Double = 3) {
        for y in Int(cy - ry - 1) ... Int(cy + ry + 1) {
            for x in Int(cx - rx - 1) ... Int(cx + rx + 1) {
                let dx = Double(x) - cx
                let dy = Double(y) - cy
                let outer = (dx / rx) * (dx / rx) + (dy / ry) * (dy / ry)
                let inner = (dx / (rx - thickness)) * (dx / (rx - thickness)) + (dy / (ry - thickness)) * (dy / (ry - thickness))
                if outer <= 1, inner > 1 {
                    set(x, y, 0)
                }
            }
        }
    }

    /// A solid box: a dot or a bar.
    mutating func block(_ x0: Int, _ y0: Int, width: Int, height: Int) {
        for y in y0 ..< y0 + height {
            for x in x0 ..< x0 + width {
                set(x, y, 0)
            }
        }
    }

    /// Letters at `xs` on a row whose top is `y`.
    mutating func row(_ y: Int, _ xs: [Int]) {
        for x in xs {
            letter(x, y)
        }
    }
}

/// A balloon of three English lines, "HEY / YOU THERE / FRIEND", centred
/// on (cx, cy) of a page `width` x `height`.
private func threeLinePage(width: Int, height: Int, cx: Int, cy: Int) -> CGImage {
    var canvas = Canvas(width: width, height: height)
    canvas.ring(cx: Double(cx), cy: Double(cy), rx: 170, ry: 110)
    canvas.row(cy - 60, [-70, -48, -26].map { cx + $0 })
    canvas.row(cy - 15, [-100, -78, -56, -16, 6, 28, 50, 72].map { cx + $0 })
    canvas.row(cy + 30, [-64, -42, -20, 2, 24, 46].map { cx + $0 })
    return MangaPageTextReader.cgImage(from: canvas.image)!
}

/// A balloon of two vertical Japanese columns (2.5.0 §2): on the right
/// two letters, a long-vowel bar, a letter and a vertical ellipsis; on the
/// left three letters, to be read すごーい…ちがう.
private func verticalMarksPage() -> CGImage {
    var canvas = Canvas(width: 600, height: 420)
    canvas.ring(cx: 300, cy: 200, rx: 80, ry: 150)
    canvas.letter(310, 100, width: 24, height: 24)
    canvas.letter(310, 134, width: 24, height: 24)
    canvas.block(320, 168, width: 4, height: 24)
    canvas.letter(310, 202, width: 24, height: 24)
    for y in [236, 244, 252] {
        canvas.block(320, y, width: 4, height: 4)
    }
    canvas.letter(266, 100, width: 24, height: 24)
    canvas.letter(266, 134, width: 24, height: 24)
    canvas.letter(266, 168, width: 24, height: 24)
    return MangaPageTextReader.cgImage(from: canvas.image)!
}

/// One vertical column of `letters` letters in a balloon, optionally
/// followed by a vertical ellipsis (2.9.0: a block's own language, and a
/// short balloon's one letter and marks).
private func columnPage(letters: Int, ellipsis: Bool = false) -> CGImage {
    var canvas = Canvas(width: 600, height: 420)
    canvas.ring(cx: 300, cy: 200, rx: 60, ry: 150)
    for index in 0 ..< letters {
        canvas.letter(288, 90 + index * 32, width: 24, height: 24)
    }
    if ellipsis {
        let top = 90 + letters * 32
        for y in [top, top + 8, top + 16] {
            canvas.block(298, y, width: 4, height: 4)
        }
    }
    return MangaPageTextReader.cgImage(from: canvas.image)!
}

// MARK: Cases

@main
enum MangaReaderHarness {
    static func main() async {
        let page = threeLinePage(width: 600, height: 420, cx: 300, cy: 200)
        let tap = CGPoint(x: 300.0 / 600, y: 120.0 / 420) // the balloon's white above the first row

        // Three lines found, the first crop reads one word: the next crop is
        // tried and the fuller reading kept (2.2.3 §5.1, manual §8.1).
        do {
            let recognizer = ScriptedRecognizer(["HEY", "HEY YOU THERE FRIEND"])
            let reader = MangaPageTextReader(bookLanguage: "en", recognizer: recognizer)
            await reader.prepare(page: 0, image: page)
            let outcome = await reader.read(page: 0, at: tap)
            if case let .found(block) = outcome {
                expect(block.text == "HEY YOU THERE FRIEND", "fuller crop: text \(block.text)")
                expect(!block.isPartial, "fuller crop: not partial")
                expect(block.lines.count == 3, "fuller crop: \(block.lines.count) lines, expected 3")
                expect(block.source == .enclosed, "fuller crop: source \(block.source)")
            } else {
                expect(false, "fuller crop: \(outcome)")
            }
            let calls = await recognizer.calls
            expect(calls == 2, "fuller crop: \(calls) crops read, expected 2")
        }

        // Every crop reads one word: the lines are read one by one and joined.
        do {
            let recognizer = ScriptedRecognizer(["HEY", "HEY", "HEY", "YOU THERE", "FRIEND"])
            let reader = MangaPageTextReader(bookLanguage: "en", recognizer: recognizer)
            await reader.prepare(page: 0, image: page)
            let outcome = await reader.read(page: 0, at: tap)
            if case let .found(block) = outcome {
                let words = block.text.split(whereSeparator: \.isWhitespace).map(String.init)
                expect(words == ["HEY", "YOU", "THERE", "FRIEND"], "line by line: text \(block.text)")
                expect(!block.isPartial, "line by line: not partial")
            } else {
                expect(false, "line by line: \(outcome)")
            }
            let calls = await recognizer.calls
            expect(calls == 5, "line by line: \(calls) crops read, expected 5")
        }

        // Nothing better comes: the one word is kept and the card says it is part.
        do {
            let recognizer = ScriptedRecognizer(["HEY", "HEY", nil, nil, nil])
            let reader = MangaPageTextReader(bookLanguage: "en", recognizer: recognizer)
            await reader.prepare(page: 0, image: page)
            let outcome = await reader.read(page: 0, at: tap)
            if case let .found(block) = outcome {
                expect(block.text == "HEY", "partial: text \(block.text)")
                expect(block.isPartial, "partial: marked partial")
                expect(block.highlightRects.count == 3, "partial: highlights the 3 lines found")
            } else {
                expect(false, "partial: \(outcome)")
            }
            // A second tap answers from what was read, without reading again.
            let again = await reader.read(page: 0, at: tap)
            let calls = await recognizer.calls
            expect(calls == 5, "partial: the second tap read \(calls - 5) more crops")
            if case let .found(block) = again {
                expect(block.isPartial, "partial: still partial from the cache")
            }
        }

        // A dragged box over the same lines reading one word is partial
        // below the box's own bar (0.6, not the tap's 0.4).
        do {
            let recognizer = ScriptedRecognizer(["HEY YOU", "HEY YOU", nil, nil, nil])
            let reader = MangaPageTextReader(bookLanguage: "en", recognizer: recognizer)
            await reader.prepare(page: 0, image: page)
            let box = CGRect(x: 180.0 / 600, y: 120.0 / 420, width: 240.0 / 600, height: 145.0 / 420)
            let outcome = await reader.read(page: 0, in: box)
            if case let .found(block) = outcome {
                expect(block.source == .manual, "box: source \(block.source)")
                expect(block.isPartial, "box: two words of the lines is partial")
                let originalBlock = block
                let clipped = box.standardized.intersection(CGRect(x: 0, y: 0, width: 1, height: 1))
                expect(block.bounds == clipped, "box: reading uses the clipped selection")
                let ink = block.highlightBounds
                let outline = ink.insetBy(dx: -0.07, dy: -0.15)
                let panel = outline.insetBy(dx: -0.04, dy: -0.04)
                let other = outline.offsetBy(dx: 0, dy: -outline.height)
                let manual = block.bounds.union(ink)
                expect(block.comparisonBounds(enclosures: [panel, other, outline]) == manual.union(outline),
                       "box: avoid the smallest surrounding balloon, not the panel or its neighbour")
                expect(block.comparisonBounds(enclosures: [other]) == manual,
                       "box: no enclosing balloon keeps the original crop")
                expect(block == originalBlock && block.highlightBounds == ink, "box: geometry does not change the selection")
            } else {
                expect(false, "box: \(outcome)")
            }
        }

        // A tap on a page not analysed yet: the balloon is found in the
        // window around the finger, read, and kept for the page once it is
        // analysed; it is where the whole page finds it.
        do {
            let large = threeLinePage(width: 1_000, height: 1_500, cx: 500, cy: 750)
            let point = CGPoint(x: 500.0 / 1_000, y: 670.0 / 1_500)
            let quick = MangaPageTextReader(bookLanguage: "en", recognizer: ScriptedRecognizer(["HEY YOU THERE FRIEND"]))
            let outcome = await quick.quickRead(page: 3, image: large, at: point)
            let whole = MangaPageTextReader(bookLanguage: "en", recognizer: ScriptedRecognizer(["HEY YOU THERE FRIEND"]))
            await whole.prepare(page: 3, image: large)
            let reference = await whole.read(page: 3, at: point)
            if case let .found(block)? = outcome, case let .found(expected) = reference {
                expect(block.text == "HEY YOU THERE FRIEND", "quick: text \(block.text)")
                expect(abs(block.bounds.minX - expected.bounds.minX) < 0.002
                    && abs(block.bounds.maxY - expected.bounds.maxY) < 0.002,
                    "quick: bounds \(block.bounds), whole page \(expected.bounds)")
                expect(block.lines.count == 3, "quick: \(block.lines.count) lines")
            } else {
                expect(false, "quick: \(String(describing: outcome)) vs \(reference)")
            }
            // The balloon is outlined before it is read, where it is read.
            let outlined = MangaPageTextReader(bookLanguage: "en", recognizer: ScriptedRecognizer(["HEY YOU THERE FRIEND"]))
            let located = LocatedBlocks()
            let outlinedOutcome = await outlined.quickRead(page: 3, image: large, at: point) { block in
                await located.add(block)
            }
            let shown = await located.blocks
            expect(shown.count == 1, "quick: \(shown.count) outlines before the reading, expected 1")
            if let first = shown.first, case let .found(block)? = outlinedOutcome {
                expect(first.text.isEmpty, "quick: the outline is not read yet")
                expect(abs(first.bounds.minX - block.bounds.minX) < 0.002 && abs(first.bounds.maxY - block.bounds.maxY) < 0.002,
                       "quick: outline \(first.bounds), reading \(block.bounds)")
                expect(first.lines.count == 3, "quick: the outline has \(first.lines.count) lines")
            } else {
                expect(false, "quick: outlined \(shown.count), outcome \(String(describing: outlinedOutcome))")
            }
            await quick.prepare(page: 3, image: large)
            let known = await quick.knownBlocks(page: 3)
            expect(known.count == 1 && known.first?.text == "HEY YOU THERE FRIEND", "quick: kept for the page: \(known.map(\.text))")
            // Already analysed: no window.
            let none = await quick.quickRead(page: 3, image: large, at: point)
            expect(none == nil, "quick: an analysed page is read as usual")
        }

        // A long press selects the word under it; a handle extends by whole
        // words; only the chosen words are read.
        do {
            let recognizer = ScriptedRecognizer(["THERE FRIEND"])
            let reader = MangaPageTextReader(bookLanguage: "en", recognizer: recognizer)
            await reader.prepare(page: 0, image: page)
            // Just above THERE, on the balloon's white.
            let press = CGPoint(x: 330.0 / 600, y: 180.0 / 420)
            let target = await reader.selectionTarget(page: 0, at: press)
            expect(target?.granularity == .word, "selection: by word")
            expect(target?.segments.count == 4, "selection: \(target?.segments.count ?? 0) words, expected 4")
            expect(target?.index == 2, "selection: word \(target?.index ?? -1) under the finger, expected 2")
            if let target, target.segments.count == 4 {
                let last = target.segments[3]
                expect(target.nearestSegment(to: CGPoint(x: last.midX, y: last.maxY + 0.01)) == 3, "selection: a handle below FRIEND snaps to it")
                let outcome = await reader.readSelection(page: 0, anchor: press, range: 2 ... 3)
                if case let .found(block) = outcome {
                    expect(block.text == "THERE FRIEND", "selection: text \(block.text)")
                    expect(block.lines.count == 2, "selection: \(block.lines.count) pieces highlighted")
                    expect(block.source == .manual, "selection: source \(block.source)")
                } else {
                    expect(false, "selection: \(outcome)")
                }
                let kept = await reader.knownBlocks(page: 0)
                expect(kept.isEmpty, "selection: not kept as a block of the page")
            }
            let blank = await reader.selectionTarget(page: 0, at: CGPoint(x: 0.05, y: 0.05))
            expect(blank == nil, "selection: nothing to select in the margin")
        }

        // Vertical Japanese: the bar read as 1 and the ellipsis read as a
        // colon are put back from the shapes of their cells (2.5.0 §2); a
        // reading that is right already is kept as it is.
        do {
            let marks = verticalMarksPage()
            let inside = CGPoint(x: 300.0 / 600, y: 290.0 / 420)
            // し and 。 are put back only by the shapes, 1 and ： by either.
            for (answer, expected) in [
                ("すご1い：ちがう", "すごーい…ちがう"),
                ("すごしい。ちがう", "すごーい…ちがう"),
                ("すごーい…ちがう", "すごーい…ちがう"),
            ] {
                let recognizer = ScriptedRecognizer([answer])
                let reader = MangaPageTextReader(bookLanguage: "ja", recognizer: recognizer)
                await reader.prepare(page: 0, image: marks)
                let outcome = await reader.read(page: 0, at: inside)
                if case let .found(block) = outcome {
                    expect(block.text == expected, "marks: \(answer) read as \(block.text), expected \(expected)")
                    expect(block.isVertical, "marks: vertical")
                } else {
                    expect(false, "marks: \(answer) → \(outcome)")
                }
            }
            // English is never repaired.
            expect(
                MangaPageTextReader.cleaned("WAIT: 1 SEC", language: .english, vertical: true, shapes: [.bar, .dots]) == "WAIT: 1 SEC",
                "marks: English untouched"
            )
        }

        // 2.9.0: a balloon the Japanese model reads as kanji and few kana, in
        // a Japanese or untagged book, is read again in Chinese and judged
        // Chinese when that reading is clearly Chinese (past the Shift_JIS
        // check); a Japanese block with one simplified form in it (单 for 単)
        // is not; kana in a Chinese book are read again in Japanese; a
        // Japanese reading is read once and stays as it was.
        do {
            let column = columnPage(letters: 4)
            let inside = CGPoint(x: 300.0 / 600, y: 140.0 / 420)
            for (book, answers, text, language, judged, calls) in [
                ("ja", ["清向", "说什么呢"], "说什么呢", MangaTextLanguage.chinese, MangaLanguageJudgement.script, 2),
                ("", ["说什么呢", "说什么呢"], "说什么呢", .chinese, .script, 2),
                ("ja", ["血小板単位", "血小板单位"], "血小板単位", .japanese, .book, 2),
                ("zh", ["あのねえ", "あのねえ"], "あのねえ", .japanese, .script, 2),
                ("ja", ["すごいね"], "すごいね", .japanese, .book, 1),
            ] as [(String, [String?], String, MangaTextLanguage, MangaLanguageJudgement, Int)] {
                let recognizer = ScriptedRecognizer(answers)
                let reader = MangaPageTextReader(bookLanguage: book, recognizer: recognizer)
                await reader.prepare(page: 0, image: column)
                let outcome = await reader.read(page: 0, at: inside)
                let label = "language (\(book.isEmpty ? "untagged" : book), \(answers))"
                if case let .found(block) = outcome {
                    expect(block.text == text, "\(label): text \(block.text), expected \(text)")
                    expect(block.language == language, "\(label): language \(block.language), expected \(language)")
                    expect(block.resolvedLanguage == language, "\(label): resolved language \(block.resolvedLanguage)")
                    expect(block.languageJudgement == judged, "\(label): judged \(block.languageJudgement), expected \(judged)")
                } else {
                    expect(false, "\(label): \(outcome)")
                }
                let made = await recognizer.calls
                expect(made == calls, "\(label): \(made) readings, expected \(calls)")
            }
            // Read off a face: 台吧 in Chinese is not clearly Chinese, so
            // the block is not judged Chinese (whatever the Japanese reading
            // makes of it), and it is read again in Chinese once only.
            let recognizer = ScriptedRecognizer(["台", "台吧"])
            let reader = MangaPageTextReader(bookLanguage: "ja", recognizer: recognizer)
            await reader.prepare(page: 0, image: column)
            let outcome = await reader.read(page: 0, at: inside)
            if case let .found(block) = outcome {
                expect(block.text != "台吧" && block.language == .japanese && block.languageJudgement == .book,
                       "face: found \(block.text) (\(block.language), \(block.languageJudgement))")
            }
            let chinese = await recognizer.chineseCalls
            expect(chinese == 1, "face: read in Chinese \(chinese) times, expected 1")

            // A reader made for a language chosen on the card reads every
            // block in it: 清向 is not read again in Chinese, nor judged so.
            let chosenRecognizer = ScriptedRecognizer(["清向", "说什么呢"])
            let chosen = MangaPageTextReader(bookLanguage: "ja", judgesEachBlock: false, recognizer: chosenRecognizer)
            await chosen.prepare(page: 0, image: column)
            if case let .found(block) = await chosen.read(page: 0, at: inside) {
                expect(block.language == .japanese && block.languageJudgement == .book,
                       "chosen ja: found \(block.text) (\(block.language), \(block.languageJudgement))")
            }
            let chosenChinese = await chosenRecognizer.chineseCalls
            expect(chosenChinese == 0, "chosen ja: read in Chinese \(chosenChinese) times, expected 0")
        }

        // 2.9.0: in a short balloon (one letter and an ellipsis) the page
        // scan believes あ…; the same reading over three lines it does not.
        do {
            let short = columnPage(letters: 1, ellipsis: true)
            let reader = MangaPageTextReader(bookLanguage: "ja", recognizer: ScriptedRecognizer(["あ…"]))
            await reader.prepare(page: 0, image: short)
            let scan = await reader.scanForPageTranslation(page: 0)
            let items = scan?.items ?? []
            expect(items.count == 1, "short balloon: \(items.count) blocks, expected 1")
            if let item = items.first {
                expect(item.block.text == "あ…", "short balloon: text \(item.block.text)")
                expect(item.block.isShortBalloon, "short balloon: is short")
                expect(item.block.isPlausiblePageText, "short balloon: あ… believed")
            }
            let long = MangaPageTextReader(bookLanguage: "ja", recognizer: ScriptedRecognizer(["あ…", nil, nil, nil, nil, nil]))
            await long.prepare(page: 0, image: page)
            let longScan = await long.scanForPageTranslation(page: 0)
            if let item = longScan?.items.first {
                expect(!item.block.isShortBalloon, "three lines: not short")
                expect(!item.block.isPlausiblePageText, "three lines: あ… not believed")
            } else {
                expect(false, "three lines: no block")
            }
        }

        if failures > 0 {
            print("manga-reader: \(failures) of \(checks) checks failed")
            exit(1)
        }
        print("manga-reader: all \(checks) checks passed")
    }
}
