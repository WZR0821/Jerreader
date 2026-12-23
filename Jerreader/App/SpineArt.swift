import Foundation

struct SpineArt: Codable, Equatable, Sendable {
    let base, band, ink: Int
    let pages: Int

    static let palette = [0x35605b, 0x894d40, 0x354867, 0x61507b, 0xbda46c, 0x405849,
                          0x9c5661, 0x536779, 0xb16847, 0x536356, 0x543d44, 0x587c7e]

    static func epubPages(_ byteCount: Int64) -> Int {
        Int(max(1, byteCount / 2400 + (byteCount % 2400 > 0 ? 1 : 0)))
    }

    static func size(_ kind: String, pages: Int, shelf: Double) -> (width: Double, height: Double) {
        let h = kind == "pdf" ? 156 : kind == "comic" ? 152 : 141 + 3 * (pages % 6)
        return (min(46, max(22, 13 + 0.056 * Double(pages))) * shelf / 156, Double(h) * shelf / 156)
    }

    static func contrast(_ first: Int, _ second: Int) -> Double {
        func luma(_ rgb: Int) -> Double {
            func linear(_ shift: Int) -> Double {
                let v = Double(rgb >> shift & 255) / 255
                return v <= 0.04045 ? v / 12.92 : pow((v + 0.055) / 1.055, 2.4)
            }
            return 0.2126 * linear(16) + 0.7152 * linear(8) + 0.0722 * linear(0) + 0.05
        }
        let a = luma(first), b = luma(second)
        return max(a, b) / min(a, b)
    }

    private struct Bucket {
        var n = 0, r = 0, g = 0, b = 0
        var mean: Int { (r / n) << 16 | (g / n) << 8 | (b / n) }
    }

    init(fingerprint: String, pixels: [Int] = [], pages: Int = 200) {
        self.pages = max(1, pages)
        var bins: [Int: Bucket] = [:]
        for pixel in pixels {
            let r = pixel >> 16 & 255, g = pixel >> 8 & 255, b = pixel & 255
            guard max(r, g, b) > 24, min(r, g, b) < 232 else { continue }
            let key = ((r >> 5) << 6) | ((g >> 5) << 3) | (b >> 5)
            var bin = bins[key, default: Bucket()]
            bin.n += 1
            bin.r += r
            bin.g += g
            bin.b += b
            bins[key] = bin
        }
        let colors = bins.sorted {
            $0.value.n == $1.value.n ? $0.key < $1.key : $0.value.n > $1.value.n
        }.prefix(2).map { $0.value.mean }
        let index = fingerprint.utf8.reduce(0) { (31 * $0 + Int($1)) % Self.palette.count }
        var tone = colors.first ?? Self.palette[index]
        let ivory = 0xfff8e6, inkBlack = 0x14161a
        let label = Self.contrast(tone, ivory) >= Self.contrast(tone, inkBlack) ? ivory : inkBlack
        let step = label == ivory ? -1 : 1
        while Self.contrast(tone, label) < 4.5 {
            func adjusted(_ shift: Int) -> Int { min(255, max(0, (tone >> shift & 255) + step)) << shift }
            tone = adjusted(16) | adjusted(8) | adjusted(0)
        }
        base = tone
        band = colors.dropFirst().first ?? tone
        ink = label
    }
}
