import Foundation

/// Each glyph occupies one top-down, 1000-unit cell. The same data ships in
/// both apps. The outlines can overlap, so render them with non-zero winding.
struct StoreTitlePaths: Decodable {
    private struct Font: Decodable { let glyphs: [String: Glyph] }
    private struct Glyph: Decodable { let d: String }
    private let themes: [String: Font]

    enum Command {
        case move(CGPoint)
        case line(CGPoint)
        case quad(CGPoint, CGPoint)
        case cubic(CGPoint, CGPoint, CGPoint)
        case close
    }

    func outlines() -> [String: [String: [Command]]] {
        themes.mapValues { font in font.glyphs.compactMapValues { Self.parse($0.d) } }
    }

    static func parse(_ commands: String) -> [Command]? {
        var words = commands.split(separator: " ").makeIterator()
        func point() -> CGPoint? {
            guard let x = words.next().flatMap({ Double($0) }), x.isFinite,
                  let y = words.next().flatMap({ Double($0) }), y.isFinite else { return nil }
            return CGPoint(x: x / 1000, y: y / 1000)
        }
        var result = [Command]()
        while let op = words.next() {
            if op == "Z" { result.append(.close); continue }
            guard let a = point() else { return nil }
            switch op {
            case "M": result.append(.move(a))
            case "L": result.append(.line(a))
            case "Q":
                guard let b = point() else { return nil }
                result.append(.quad(a, b))
            case "C":
                guard let b = point(), let c = point() else { return nil }
                result.append(.cubic(a, b, c))
            default: return nil
            }
        }
        return result.isEmpty ? nil : result
    }
}
