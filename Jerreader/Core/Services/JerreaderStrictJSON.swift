import Foundation

/// A parsed JSON value. Integers and fractions are kept apart (`1` is .int, `1.0` is .double).
public enum JerreaderJSONValue: Equatable, Sendable {
    case null
    case bool(Bool)
    case int(Int)
    case double(Double)
    case string(String)
    case array([JerreaderJSONValue])
    case object([String: JerreaderJSONValue])

    public subscript(key: String) -> JerreaderJSONValue? {
        if case .object(let o) = self { return o[key] }
        return nil
    }
    public subscript(index: Int) -> JerreaderJSONValue? {
        if case .array(let a) = self, index >= 0, index < a.count { return a[index] }
        return nil
    }
    public var stringValue: String? { if case .string(let s) = self { return s }; return nil }
    public var arrayValue: [JerreaderJSONValue]? { if case .array(let a) = self { return a }; return nil }
    public var objectValue: [String: JerreaderJSONValue]? { if case .object(let o) = self { return o }; return nil }
    public var isTrue: Bool { if case .bool(true) = self { return true }; return false }

    /// Compact JSON text (keys sorted so the output is stable).
    public func serialized() -> String {
        var out = ""
        write(into: &out)
        return out
    }

    private func write(into out: inout String) {
        switch self {
        case .null: out += "null"
        case .bool(let b): out += b ? "true" : "false"
        case .int(let i): out += String(i)
        case .double(let d): out += d.isFinite ? "\(d)" : "null"
        case .string(let s): Self.writeString(s, into: &out)
        case .array(let a):
            out += "["
            for (i, v) in a.enumerated() { if i > 0 { out += "," }; v.write(into: &out) }
            out += "]"
        case .object(let o):
            out += "{"
            for (i, k) in o.keys.sorted().enumerated() {
                if i > 0 { out += "," }
                Self.writeString(k, into: &out)
                out += ":"
                o[k]!.write(into: &out)
            }
            out += "}"
        }
    }

    private static func writeString(_ s: String, into out: inout String) {
        out += "\""
        for u in s.unicodeScalars {
            switch u {
            case "\"": out += "\\\""
            case "\\": out += "\\\\"
            case "\n": out += "\\n"
            case "\r": out += "\\r"
            case "\t": out += "\\t"
            default:
                if u.value < 0x20 { out += String(format: "\\u%04x", u.value) } else { out.unicodeScalars.append(u) }
            }
        }
        out += "\""
    }
}

/// Strict RFC 8259 parser (the same acceptance as Python's `json.loads` with NaN/Infinity refused):
/// no single quotes, comments, trailing commas, unquoted keys, leading zeros, bare `.5`, control
/// characters inside strings, or text after the value. Any value type is accepted at top level;
/// callers check for an object. Duplicate keys: the last one wins. Nesting deeper than 256 fails.
public enum JerreaderStrictJSON {
    public static func parse(_ text: String) -> JerreaderJSONValue? {
        var p = Parser(Array(text.unicodeScalars))
        guard let v = p.parseValue(depth: 0) else { return nil }
        p.skipWhitespace()
        return p.pos == p.s.count ? v : nil
    }

    public static func parse(_ data: Data) -> JerreaderJSONValue? {
        guard let s = String(data: data, encoding: .utf8) else { return nil }
        return parse(s)
    }

    private struct Parser {
        let s: [Unicode.Scalar]
        var pos = 0
        init(_ s: [Unicode.Scalar]) { self.s = s }

        mutating func skipWhitespace() {
            while pos < s.count, s[pos] == " " || s[pos] == "\t" || s[pos] == "\n" || s[pos] == "\r" { pos += 1 }
        }

        mutating func parseValue(depth: Int) -> JerreaderJSONValue? {
            if depth >= 256 { return nil }  // the top-level value is level 1; level 257 fails
            skipWhitespace()
            guard pos < s.count else { return nil }
            switch s[pos] {
            case "{": return parseObject(depth: depth)
            case "[": return parseArray(depth: depth)
            case "\"": return parseString().map { .string($0) }
            case "t": return literal("true", .bool(true))
            case "f": return literal("false", .bool(false))
            case "n": return literal("null", .null)
            default: return parseNumber()
            }
        }

        mutating func literal(_ word: String, _ v: JerreaderJSONValue) -> JerreaderJSONValue? {
            let w = Array(word.unicodeScalars)
            guard pos + w.count <= s.count, Array(s[pos..<pos + w.count]) == w else { return nil }
            pos += w.count
            return v
        }

        mutating func parseObject(depth: Int) -> JerreaderJSONValue? {
            pos += 1
            var obj: [String: JerreaderJSONValue] = [:]
            skipWhitespace()
            if pos < s.count, s[pos] == "}" { pos += 1; return .object(obj) }
            while true {
                skipWhitespace()
                guard pos < s.count, s[pos] == "\"", let key = parseString() else { return nil }
                skipWhitespace()
                guard pos < s.count, s[pos] == ":" else { return nil }
                pos += 1
                guard let v = parseValue(depth: depth + 1) else { return nil }
                obj[key] = v
                skipWhitespace()
                guard pos < s.count else { return nil }
                if s[pos] == "," { pos += 1; continue }
                if s[pos] == "}" { pos += 1; return .object(obj) }
                return nil
            }
        }

        mutating func parseArray(depth: Int) -> JerreaderJSONValue? {
            pos += 1
            var arr: [JerreaderJSONValue] = []
            skipWhitespace()
            if pos < s.count, s[pos] == "]" { pos += 1; return .array(arr) }
            while true {
                guard let v = parseValue(depth: depth + 1) else { return nil }
                arr.append(v)
                skipWhitespace()
                guard pos < s.count else { return nil }
                if s[pos] == "," { pos += 1; continue }
                if s[pos] == "]" { pos += 1; return .array(arr) }
                return nil
            }
        }

        func hex4(at i: Int) -> UInt32? {
            guard i + 4 <= s.count else { return nil }
            var v: UInt32 = 0
            for k in 0..<4 {
                guard let d = Character(s[i + k]).hexDigitValue else { return nil }
                v = v * 16 + UInt32(d)
            }
            return v
        }

        mutating func parseString() -> String? {
            pos += 1 // opening quote
            var out = String.UnicodeScalarView()
            while pos < s.count {
                let c = s[pos]
                if c == "\"" { pos += 1; return String(out) }
                if c.value < 0x20 { return nil }
                if c != "\\" { out.append(c); pos += 1; continue }
                pos += 1
                guard pos < s.count else { return nil }
                let e = s[pos]
                pos += 1
                switch e {
                case "\"": out.append("\"")
                case "\\": out.append("\\")
                case "/": out.append("/")
                case "b": out.append(Unicode.Scalar(8))
                case "f": out.append(Unicode.Scalar(12))
                case "n": out.append("\n")
                case "r": out.append("\r")
                case "t": out.append("\t")
                case "u":
                    guard var cp = hex4(at: pos) else { return nil }
                    pos += 4
                    if cp >= 0xD800 && cp < 0xDC00, pos + 6 <= s.count, s[pos] == "\\", s[pos + 1] == "u",
                       let lo = hex4(at: pos + 2), lo >= 0xDC00 && lo < 0xE000 {
                        cp = 0x10000 + ((cp - 0xD800) << 10) + (lo - 0xDC00)
                        pos += 6
                    }
                    // a lone surrogate cannot live in a Swift String: U+FFFD
                    out.append(Unicode.Scalar(cp) ?? "\u{FFFD}")
                default: return nil
                }
            }
            return nil
        }

        mutating func parseNumber() -> JerreaderJSONValue? {
            let start = pos
            if pos < s.count, s[pos] == "-" { pos += 1 }
            guard pos < s.count else { return nil }
            if s[pos] == "0" {
                pos += 1
            } else if s[pos].value >= 0x31 && s[pos].value <= 0x39 {
                while pos < s.count, isDigit(s[pos]) { pos += 1 }
            } else { return nil }
            var isFloat = false
            if pos < s.count, s[pos] == "." {
                let save = pos
                pos += 1
                if pos < s.count, isDigit(s[pos]) {
                    while pos < s.count, isDigit(s[pos]) { pos += 1 }
                    isFloat = true
                } else { pos = save; return nil }
            }
            if pos < s.count, s[pos] == "e" || s[pos] == "E" {
                var q = pos + 1
                if q < s.count, s[q] == "+" || s[q] == "-" { q += 1 }
                if q < s.count, isDigit(s[q]) {
                    while q < s.count, isDigit(s[q]) { q += 1 }
                    pos = q
                    isFloat = true
                } else { return nil }
            }
            var str = String.UnicodeScalarView()
            str.append(contentsOf: s[start..<pos])
            let text = String(str)
            if isFloat { return Double(text).map { .double($0) } }
            if let i = Int(text) { return .int(i) }
            // beyond Int range: keep it an integer, saturated
            return .int(text.hasPrefix("-") ? Int.min : Int.max)
        }

        func isDigit(_ c: Unicode.Scalar) -> Bool { c.value >= 0x30 && c.value <= 0x39 }
    }
}
