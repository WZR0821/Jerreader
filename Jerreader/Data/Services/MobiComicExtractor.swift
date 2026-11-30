import Foundation

/// Reads the page images out of a MOBI or AZW3 comic (2.2.0). Only the
/// images: the text records are decompressed just far enough to learn the
/// order the pages reference their images in. Files with any DRM are
/// refused, never decrypted. The Android twin is `MobiComicExtractor.kt`;
/// both are checked against `shared/parity/mobi_comic.json`.
///
/// Layout (MobileRead wiki, MOBI and KF8 pages): a PalmDB file whose record 0
/// holds the PalmDOC header (16 bytes), the MOBI header and an EXTH block;
/// text records follow, then image records from "first image index". A
/// combined MOBI7 + KF8 file has a `BOUNDARY` record, the KF8 part's own
/// record 0 right after it.
enum MobiComicExtractor {
    enum Failure: Error, Equatable {
        case notMobi
        case drmProtected
        /// A text book: Jerreader only brings MOBI/AZW3 comics in.
        case notComic
        case noImages
    }

    enum ImageType: String, Equatable, Sendable {
        case jpeg, png, gif, bmp

        var fileExtension: String {
            switch self {
            case .jpeg: return "jpg"
            case .png: return "png"
            case .gif: return "gif"
            case .bmp: return "bmp"
            }
        }
    }

    struct Page: Equatable, Sendable {
        /// The PalmDB record the image is stored in.
        let record: Int
        let type: ImageType
        /// Where its bytes are in the file.
        let range: Range<Int>
    }

    struct Comic: Equatable, Sendable {
        let title: String?
        let author: String?
        let language: String?
        /// nil when the file does not say.
        let rightToLeft: Bool?
        /// Pages in reading order.
        let pages: [Page]
        /// Whether the order came from the pages' own references (true)
        /// or from the order the images are stored in (false).
        let orderFromText: Bool
    }

    // MARK: - Reading

    static func extract(_ data: Data) throws -> Comic {
        // A Data that starts at 0, so offsets index it directly; a mapped
        // file is read in place rather than copied into an array.
        let bytes = data.startIndex == 0 ? data : Data(data)
        let records = try recordRanges(bytes)
        guard let first = records.first, first.count >= 16 + 24 else { throw Failure.notMobi }
        let header = try Header(bytes: bytes, record: first)
        if header.isEncrypted { throw Failure.drmProtected }

        // The KF8 part of a combined file, or the whole of an AZW3.
        var kf8: (start: Int, header: Header)?
        if let boundary = records.firstIndex(where: { range in
            range.count == 8 && Array(bytes[range]) == Array("BOUNDARY".utf8)
        }), boundary + 1 < records.count,
           let kf8Header = try? Header(bytes: bytes, record: records[boundary + 1]) {
            if kf8Header.isEncrypted { throw Failure.drmProtected }
            kf8 = (boundary + 1, kf8Header)
        } else if header.fileVersion >= 8 {
            kf8 = (0, header)
        }

        let exth = header.exth.merging(kf8?.header.exth ?? [:]) { first, _ in first }
        let firstImage = header.firstImageIndex
        guard firstImage > 0, firstImage < records.count else { throw Failure.noImages }

        var images: [Int: ImageType] = [:]
        for index in firstImage ..< records.count {
            if let type = imageType(bytes, records[index]) {
                images[index] = type
            }
        }
        if let kf8, kf8.header.firstImageIndex > 0 {
            let start = kf8.start + kf8.header.firstImageIndex
            if start < records.count {
                for index in start ..< records.count where images[index] == nil {
                    if let type = imageType(bytes, records[index]) { images[index] = type }
                }
            }
        }
        guard !images.isEmpty else { throw Failure.noImages }

        let thumbnail = exth[202].flatMap(Self.integer).map { firstImage + $0 }
        let cover = exth[201].flatMap(Self.integer).map { firstImage + $0 }

        let fixedLayout = exth[122].map { String(decoding: $0, as: UTF8.self).lowercased() == "true" } ?? false
        let comicType = exth[123].map { String(decoding: $0, as: UTF8.self).lowercased() == "comic" } ?? false
        let textPerImage = Double(header.textLength) / Double(max(images.count, 1))
        let looksLikeComic = fixedLayout || comicType || (images.count >= 8 && textPerImage < 3_000)
        guard looksLikeComic else { throw Failure.notComic }

        // The order the pages reference their images in. A combined file's
        // KF8 part may count its resources from its own first resource or
        // share the MOBI7 images; the base that lands on images wins.
        var ordered: [Int] = []
        var seen = Set<Int>()
        var candidates: [(references: [Int], bases: [Int])] = []
        if let kf8 {
            let text = decodedText(bytes, records: records, start: kf8.start, header: kf8.header)
            candidates.append((
                embedReferences(in: text),
                [kf8.start + kf8.header.firstImageIndex - 1, firstImage - 1]
            ))
        }
        if kf8 == nil || kf8?.start != 0 {
            let text = decodedText(bytes, records: records, start: 0, header: header)
            candidates.append((recindexReferences(in: text), [firstImage - 1]))
        }
        var references: [Int] = []
        var bestHits = 0
        for candidate in candidates {
            for base in candidate.bases {
                let mapped = candidate.references.map { base + $0 }
                let hits = Set(mapped.filter { images[$0] != nil }).count
                if hits > bestHits {
                    bestHits = hits
                    references = mapped
                }
            }
        }
        for record in references where images[record] != nil && record != thumbnail && seen.insert(record).inserted {
            ordered.append(record)
        }
        let orderFromText = !ordered.isEmpty
        if orderFromText {
            if let cover, images[cover] != nil, !seen.contains(cover) {
                ordered.insert(cover, at: 0)
            }
        } else {
            ordered = images.keys.sorted().filter { $0 != thumbnail }
            if let cover, let index = ordered.firstIndex(of: cover), index != 0 {
                ordered.remove(at: index)
                ordered.insert(cover, at: 0)
            }
        }
        // The same picture stored twice (a cover repeated as page one).
        var digests = Set<Data>()
        ordered = ordered.filter { record in
            let range = records[record]
            let sample = Data(bytes[range.lowerBound ..< min(range.upperBound, range.lowerBound + 4_096)])
                + withUnsafeBytes(of: range.count) { Data($0) }
            return digests.insert(sample).inserted
        }
        guard !ordered.isEmpty else { throw Failure.noImages }

        let direction: Bool?
        if let progression = exth[527].map({ String(decoding: $0, as: UTF8.self).lowercased() }),
           progression == "rtl" || progression == "ltr" {
            direction = progression == "rtl"
        } else if let mode = exth[525].map({ String(decoding: $0, as: UTF8.self).lowercased() }),
                  mode.hasSuffix("-rl") || mode.hasSuffix("-lr") {
            direction = mode.hasSuffix("-rl")
        } else {
            direction = nil
        }

        let title = exth[503].map(header.string) ?? header.fullName
        let author = exth[100].map(header.string)
        let language = exth[524].map(header.string)
        return Comic(
            title: title?.trimmingCharacters(in: .whitespacesAndNewlines).nilIfEmpty,
            author: author?.trimmingCharacters(in: .whitespacesAndNewlines).nilIfEmpty,
            language: language?.trimmingCharacters(in: .whitespacesAndNewlines).nilIfEmpty,
            rightToLeft: direction,
            pages: ordered.map { Page(record: $0, type: images[$0]!, range: records[$0]) },
            orderFromText: orderFromText
        )
    }

    /// The bytes of one page's image.
    static func imageData(_ data: Data, page: Page) throws -> Data {
        let base = data.startIndex
        guard page.range.lowerBound >= 0, base + page.range.upperBound <= data.endIndex else {
            throw Failure.noImages
        }
        return data.subdata(in: base + page.range.lowerBound ..< base + page.range.upperBound)
    }

    // MARK: - PalmDB

    static func recordRanges(_ bytes: Data) throws -> [Range<Int>] {
        guard bytes.count >= 78,
              Array(bytes[60 ..< 68]) == Array("BOOKMOBI".utf8) || Array(bytes[60 ..< 64]) == Array("BOOK".utf8)
        else { throw Failure.notMobi }
        let count = Int(u16(bytes, 76))
        guard count > 0, bytes.count >= 78 + count * 8 else { throw Failure.notMobi }
        var offsets: [Int] = []
        for index in 0 ..< count {
            offsets.append(Int(u32(bytes, 78 + index * 8)))
        }
        var ranges: [Range<Int>] = []
        for index in 0 ..< count {
            let start = offsets[index]
            let end = index + 1 < count ? offsets[index + 1] : bytes.count
            guard start <= end, end <= bytes.count else { throw Failure.notMobi }
            ranges.append(start ..< end)
        }
        return ranges
    }

    struct Header {
        let compression: Int
        let textLength: Int
        let textRecordCount: Int
        let isEncrypted: Bool
        let encoding: Int
        let fileVersion: Int
        let firstImageIndex: Int
        let extraFlags: Int
        let fullName: String?
        let exth: [Int: [UInt8]]

        init(bytes: Data, record: Range<Int>) throws {
            let base = record.lowerBound
            guard record.count >= 16 + 8, Array(bytes[base + 16 ..< base + 20]) == Array("MOBI".utf8) else {
                throw Failure.notMobi
            }
            let u16 = MobiComicExtractor.u16
            let u32 = MobiComicExtractor.u32
            compression = Int(u16(bytes, base))
            textLength = Int(u32(bytes, base + 4))
            textRecordCount = Int(u16(bytes, base + 8))
            let encryption = Int(u16(bytes, base + 12))
            let headerLength = Int(u32(bytes, base + 20))
            func field(_ offset: Int) -> Int? {
                guard offset + 4 <= 16 + headerLength, base + offset + 4 <= record.upperBound else { return nil }
                return Int(u32(bytes, base + offset))
            }
            encoding = field(0x1C) ?? 1252
            fileVersion = field(0x24) ?? 0
            firstImageIndex = field(0x6C).map { $0 == 0xFFFF_FFFF ? 0 : $0 } ?? 0
            let drmOffset = field(0xA8) ?? 0xFFFF_FFFF
            let drmCount = field(0xAC) ?? 0
            isEncrypted = encryption != 0 || (drmOffset != 0xFFFF_FFFF && drmCount > 0 && drmCount != 0xFFFF_FFFF)
            if 16 + headerLength >= 0xF4, base + 0xF4 <= record.upperBound {
                extraFlags = Int(u16(bytes, base + 0xF2))
            } else {
                extraFlags = 0
            }
            let utf8 = encoding == 65001
            if let offset = field(0x54), let length = field(0x58), length > 0,
               base + offset + length <= record.upperBound {
                let raw = Array(bytes[base + offset ..< base + offset + length])
                fullName = utf8 ? String(decoding: raw, as: UTF8.self) : String(bytes: raw, encoding: .windowsCP1252)
            } else {
                fullName = nil
            }
            var exth: [Int: [UInt8]] = [:]
            let exthFlags = field(0x80) ?? 0
            let exthStart = base + 16 + headerLength
            if exthFlags & 0x40 != 0, exthStart + 12 <= record.upperBound,
               Array(bytes[exthStart ..< exthStart + 4]) == Array("EXTH".utf8) {
                let count = Int(u32(bytes, exthStart + 8))
                var position = exthStart + 12
                for _ in 0 ..< count {
                    guard position + 8 <= record.upperBound else { break }
                    let type = Int(u32(bytes, position))
                    let length = Int(u32(bytes, position + 4))
                    guard length >= 8, position + length <= record.upperBound else { break }
                    // The first of a repeated type wins (several authors: the first).
                    if exth[type] == nil {
                        exth[type] = Array(bytes[position + 8 ..< position + length])
                    }
                    position += length
                }
            }
            self.exth = exth
        }

        func string(_ raw: [UInt8]) -> String {
            encoding == 65001
                ? String(decoding: raw, as: UTF8.self)
                : (String(bytes: raw, encoding: .windowsCP1252) ?? String(decoding: raw, as: UTF8.self))
        }
    }

    static func imageType(_ bytes: Data, _ range: Range<Int>) -> ImageType? {
        guard range.count >= 8 else { return nil }
        let start = range.lowerBound
        if bytes[start] == 0xFF, bytes[start + 1] == 0xD8, bytes[start + 2] == 0xFF { return .jpeg }
        if Array(bytes[start ..< start + 8]) == [0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A] { return .png }
        if Array(bytes[start ..< start + 4]) == Array("GIF8".utf8) { return .gif }
        if bytes[start] == 0x42, bytes[start + 1] == 0x4D, range.count >= 26 { return .bmp }
        return nil
    }

    static func integer(_ raw: [UInt8]) -> Int? {
        guard raw.count == 4 else { return nil }
        let value = Int(raw[0]) << 24 | Int(raw[1]) << 16 | Int(raw[2]) << 8 | Int(raw[3])
        return value == 0xFFFF_FFFF ? nil : value
    }

    // MARK: - Text

    /// The text of a part, as far as it can be decompressed: PalmDOC and
    /// none; HUFF/CDIC gives nothing, and the record order is used instead.
    static func decodedText(_ bytes: Data, records: [Range<Int>], start: Int, header: Header) -> [UInt8] {
        guard header.compression == 1 || header.compression == 2 else { return [] }
        var text: [UInt8] = []
        let limit = 32 * 1_024 * 1_024
        for offset in 1 ... max(header.textRecordCount, 1) {
            let index = start + offset
            guard header.textRecordCount > 0, records.indices.contains(index) else { break }
            let range = records[index]
            let record = Array(bytes[range])
            let trailing = trailingEntriesSize(record, flags: header.extraFlags)
            let body = Array(record[0 ..< max(record.count - trailing, 0)])
            text += header.compression == 2 ? palmDOCDecompress(body) : body
            if text.count > limit { break }
        }
        return text
    }

    /// The size of the entries some files append to each text record.
    static func trailingEntriesSize(_ record: [UInt8], flags: Int) -> Int {
        var total = 0
        var bits = flags >> 1
        while bits != 0 {
            if bits & 1 != 0 {
                // A backward varint: 7 bits a byte, the byte with the top
                // bit set is where the number begins.
                var value = 0
                var shift = 0
                var position = record.count - total
                while position > 0 {
                    let byte = record[position - 1]
                    value |= Int(byte & 0x7F) << shift
                    shift += 7
                    position -= 1
                    if byte & 0x80 != 0 || shift >= 28 { break }
                }
                total += value
            }
            bits >>= 1
        }
        if flags & 1 != 0, record.count - total - 1 >= 0 {
            total += Int(record[record.count - total - 1] & 0x3) + 1
        }
        return min(total, record.count)
    }

    static func palmDOCDecompress(_ data: [UInt8]) -> [UInt8] {
        var out: [UInt8] = []
        out.reserveCapacity(data.count * 2)
        var index = 0
        while index < data.count {
            let byte = data[index]
            index += 1
            switch byte {
            case 0x01 ... 0x08:
                let end = min(index + Int(byte), data.count)
                out.append(contentsOf: data[index ..< end])
                index = end
            case 0x00, 0x09 ... 0x7F:
                out.append(byte)
            case 0xC0 ... 0xFF:
                out.append(0x20)
                out.append(byte ^ 0x80)
            default:
                guard index < data.count else { return out }
                let pair = Int(byte) << 8 | Int(data[index])
                index += 1
                let distance = (pair >> 3) & 0x07FF
                let length = (pair & 0x07) + 3
                guard distance > 0, distance <= out.count else { continue }
                let start = out.count - distance
                for step in 0 ..< length {
                    out.append(out[start + step])
                }
            }
        }
        return out
    }

    /// `recindex="00012"` in MOBI7 markup: 1-based, from the first image.
    static func recindexReferences(in text: [UInt8]) -> [Int] {
        references(in: text, marker: Array("recindex=".utf8), radix: 10, digits: 5, skipsQuote: true)
    }

    /// `kindle:embed:000C` in KF8 markup: base 32, 1-based, from the first resource.
    static func embedReferences(in text: [UInt8]) -> [Int] {
        references(in: text, marker: Array("kindle:embed:".utf8), radix: 32, digits: 4, skipsQuote: false)
    }

    private static func references(
        in text: [UInt8],
        marker: [UInt8],
        radix: Int,
        digits: Int,
        skipsQuote: Bool
    ) -> [Int] {
        guard text.count >= marker.count else { return [] }
        var found: [Int] = []
        var index = 0
        let first = marker[0]
        while index <= text.count - marker.count {
            if text[index] == first, Array(text[index ..< index + marker.count]) == marker {
                var position = index + marker.count
                if skipsQuote, position < text.count, text[position] == 0x22 || text[position] == 0x27 {
                    position += 1
                }
                var value = 0
                var count = 0
                while position < text.count, count < digits, let digit = digitValue(text[position], radix: radix) {
                    value = value * radix + digit
                    position += 1
                    count += 1
                }
                if count > 0, value > 0 { found.append(value) }
                index = position
            } else {
                index += 1
            }
        }
        return found
    }

    private static func digitValue(_ byte: UInt8, radix: Int) -> Int? {
        let value: Int
        switch byte {
        case 0x30 ... 0x39: value = Int(byte) - 0x30
        case 0x41 ... 0x5A: value = Int(byte) - 0x41 + 10
        case 0x61 ... 0x7A: value = Int(byte) - 0x61 + 10
        default: return nil
        }
        return value < radix ? value : nil
    }

    fileprivate static func u16(_ bytes: Data, _ offset: Int) -> UInt16 {
        guard offset + 2 <= bytes.count else { return 0 }
        return UInt16(bytes[offset]) << 8 | UInt16(bytes[offset + 1])
    }

    fileprivate static func u32(_ bytes: Data, _ offset: Int) -> UInt32 {
        guard offset + 4 <= bytes.count else { return 0 }
        return UInt32(bytes[offset]) << 24 | UInt32(bytes[offset + 1]) << 16
            | UInt32(bytes[offset + 2]) << 8 | UInt32(bytes[offset + 3])
    }
}

private extension String {
    var nilIfEmpty: String? { isEmpty ? nil : self }
}
