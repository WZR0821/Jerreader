import Foundation

/// iOS counterpart of yumirong11-web's Jerreader PR #4. ReadiumCSS inserts
/// its own style attribute at the start of <html>. XHTML cannot have two.
/// Move the book's declarations to a rule in the served page, without
/// serializing the rest of the document or modifying the EPUB.
enum EPUBRootStyleNormalizer {
    private static let attribute = try! NSRegularExpression(
        pattern: #"\s+([^\s=/>]+)(?:\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+)))?"#
    )

    static func normalize(_ data: Data) -> Data {
        if data.starts(with: [0xFF, 0xFE]) || data.starts(with: [0xFE, 0xFF]) {
            let encoding: String.Encoding = data.first == 0xFF ? .utf16LittleEndian : .utf16BigEndian
            guard let text = String(data: data.dropFirst(2), encoding: encoding) else { return data }
            let utf8 = Data(text.utf8)
            let normalized = normalize(utf8)
            guard normalized != utf8,
                  let encoded = String(decoding: normalized, as: UTF8.self).data(using: encoding) else { return data }
            return data.prefix(2) + encoded
        }
        guard let root = nextTag(in: data, from: data.startIndex),
              isTag("html", in: data, at: root),
              let tag = String(data: data[root], encoding: .utf8),
              tag.localizedCaseInsensitiveContains("style")
        else { return data }

        let text = tag as NSString
        var cursor = 5 // <html
        var kept = 0
        var clean = ""
        var declarations = [String]()
        while cursor < text.length - 1 {
            let range = NSRange(location: cursor, length: text.length - cursor)
            guard let match = attribute.firstMatch(in: tag, options: .anchored, range: range) else { break }
            cursor = NSMaxRange(match.range)
            guard text.substring(with: match.range(at: 1)).lowercased() == "style" else { continue }
            clean += text.substring(with: NSRange(location: kept, length: match.range.location - kept))
            kept = cursor
            for group in 2...4 where match.range(at: group).location != NSNotFound {
                let value = text.substring(with: match.range(at: group))
                if !value.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { declarations.append(value) }
            }
        }
        guard kept != 0 else { return data }
        clean += text.substring(from: kept)

        var at = root.upperBound
        var expandHead = false
        if let head = nextTag(in: data, from: at), isTag("head", in: data, at: head) {
            at = head.upperBound
            expandHead = data[at - 2] == 0x2F
        }
        var result = Data()
        result.reserveCapacity(data.count + 64)
        result.append(data[..<root.lowerBound])
        result.append(contentsOf: clean.utf8)
        if expandHead {
            result.append(data[root.upperBound..<(at - 2)])
            result.append(0x3E)
        } else { result.append(data[root.upperBound..<at]) }
        if !declarations.isEmpty {
            // Keep XML references intact and never emit a literal closing tag from an attribute.
            let css = declarations.joined(separator: ";")
                .replacingOccurrences(of: "<", with: "\\3c ")
                .replacingOccurrences(of: "]]>", with: "]]\\3e ")
            result.append(contentsOf: "<style type=\"text/css\">:root { \(css) }</style>".utf8)
        }
        if expandHead { result.append(contentsOf: "</head>".utf8) }
        result.append(data[at...])
        return result
    }

    private static func isTag(_ name: String, in data: Data, at range: Range<Int>) -> Bool {
        let start = range.lowerBound + 1
        let end = start + name.utf8.count
        guard end < range.upperBound, " \t\n\r/>".utf8.contains(data[end]) else { return false }
        return String(decoding: data[start..<end], as: UTF8.self).lowercased() == name
    }

    /// Only scan the opening tags. Skip the prolog, comments and DOCTYPE
    /// (including an internal subset) and respect quoted > characters.
    private static func nextTag(in data: Data, from offset: Int) -> Range<Int>? {
        var cursor = offset
        while let start = data[cursor...].firstIndex(of: 0x3C) {
            let tail = data[start...]
            if tail.starts(with: "<!--".utf8) || tail.starts(with: "<?".utf8) {
                let end = tail.starts(with: "<?".utf8) ? "?>" : "-->"
                guard let range = tail.range(of: Data(end.utf8)) else { return nil }
                cursor = range.upperBound
                continue
            }
            let declaration = tail.starts(with: "<!".utf8)
            var quote: UInt8?
            var brackets = 0
            cursor = start + 1
            scan: while cursor < data.endIndex {
                let byte = data[cursor]
                cursor += 1
                if let delimiter = quote {
                    if delimiter == byte { quote = nil }
                    continue
                }
                switch byte {
                case 0x22, 0x27: quote = byte
                case 0x5B where declaration: brackets += 1
                case 0x5D where brackets > 0: brackets -= 1
                case 0x3E where brackets == 0:
                    if !declaration { return start..<cursor }
                    break scan
                default: continue
                }
            }
        }
        return nil
    }
}
