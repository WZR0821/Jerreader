import Foundation

// Host test for the tag field of 批量整理 and the single-book editor (BookTagInput.swift).
// The separators are the same on both platforms: , and ，and 、 and a line break.
// Android's batch organizer splits on the same four. Run from the repository root
// (safe_ios_validation.py host-test does).

@main
struct BookTagTests {
    static var checks = 0
    static var failures = 0

    static func expect(_ got: [String], _ want: [String], _ label: String) {
        checks += 1
        if got != want {
            failures += 1
            print("FAIL \(label): got \(got), expected \(want)")
        }
    }

    static func main() {
        expect(BookTagInput.pieces(from: "a,b"), ["a", "b"], "ascii comma")
        expect(BookTagInput.pieces(from: "小说，推理"), ["小说", "推理"], "full-width comma")
        expect(BookTagInput.pieces(from: "小说、推理、日本"), ["小说", "推理", "日本"], "enumeration comma")
        expect(BookTagInput.pieces(from: "一\n二"), ["一", "二"], "line break")
        expect(BookTagInput.pieces(from: "小说,推理，日本、昭和\n名作"),
               ["小说", "推理", "日本", "昭和", "名作"], "all four in one line")
        expect(BookTagInput.pieces(from: " 小说 ,, ，、 推理 "), ["小说", "推理"], "blanks and spaces dropped")
        expect(BookTagInput.pieces(from: ""), [], "empty")
        expect(BookTagInput.pieces(from: "，、,"), [], "only separators")
        expect(BookTagInput.pieces(from: "a b,c d"), ["a b", "c d"], "inner spaces kept")
        print("book-tags: \(checks - failures) of \(checks) checks passed")
        exit(failures == 0 ? 0 : 1)
    }
}
