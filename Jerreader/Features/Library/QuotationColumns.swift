/// Kinsoku for the short quotation on the desk, measured in character cells.
/// The final column may be short only if no other size makes a balanced fit.
struct QuotationColumns {
    let size: Double
    let lines: [String]
    private static let noStart = Set("、。，．・：；？！」』）】》〉…‥ー々ゝゞぁぃぅぇぉっゃゅょゎァィゥェォッャュョヮヵヶ")
    private static let noEnd = Set("「『（【《〈")

    static func fit(_ text: String, width: Double, height: Double, pad: Bool) -> Self {
        let letters = text.map { $0 == "\n" || $0 == "\r\n" ? Character(" ") : $0 }
        var joined = Set<Int>()
        for i in letters.indices.dropFirst() where letters[i] == letters[i - 1] &&
            (letters[i] == "…" || letters[i] == "—") && !joined.contains(i - 1) {
            joined.insert(i)
        }

        func split(_ start: Int, _ cells: Int) -> Int {
            let limit = min(letters.count, start + cells)
            if limit == letters.count { return limit }
            for end in stride(from: limit, through: max(start + 1, limit - 3), by: -1) {
                if !joined.contains(end) && !noEnd.contains(letters[end - 1]) && !noStart.contains(letters[end]) {
                    return end
                }
            }
            if joined.contains(limit) { return limit - start > 1 ? limit - 1 : limit + 1 }
            return limit
        }

        var fallback: Self?
        for factor in [1.25, 1.12, 1.0, 0.88, 0.8] {
            let size = factor * (pad ? 22 : 16)
            let cells = Int(height / size), capacity = Int(width / (size * 1.75))
            guard cells > 0 && capacity > 0 else { continue }
            var start = 0, lines: [String] = []
            while start < letters.count && lines.count < capacity {
                let end = split(start, cells)
                if factor == 0.8 && lines.count + 1 == capacity && (end < letters.count || end - start > cells) {
                    var cut = min(end, start + cells - 1)
                    while cut > start && (joined.contains(cut) || noEnd.contains(letters[cut - 1])) { cut -= 1 }
                    lines.append(String(letters[start..<cut]) + "…")
                    return fallback ?? Self(size: size, lines: lines)
                }
                if end - start > cells { break }
                lines.append(String(letters[start..<end]))
                start = end
            }
            guard start == letters.count else { continue }
            let fit = Self(size: size, lines: lines)
            if lines.count <= 1 || (lines.last?.count ?? 0) >= 3 { return fit }
            if fallback == nil { fallback = fit }
        }
        return fallback ?? Self(size: (pad ? 22 : 16) * 0.8, lines: letters.isEmpty ? [] : ["…"])
    }
}
