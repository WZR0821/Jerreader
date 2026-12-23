import CoreText
import os

import SwiftUI

struct ShelfSlot: Identifiable {
    let book: BookRecord
    let art: SpineArt
    let x, width, height: CGFloat
    let face: Bool
    var id: UUID { book.id }
    var center: CGFloat { x + width / 2 }
    var end: CGFloat { x + width + (face ? 12 : 1.5) }

    static func line(_ books: [BookRecord], height: CGFloat, covers: Bool,
                     art: [UUID: SpineArt]) -> [Self] {
        var cursor: CGFloat = 0
        return books.map { book in
            let value = art[book.id] ?? SpineArt(fingerprint: book.fileFingerprint)
            let size = SpineArt.size(book.sourceFormat, pages: value.pages, shelf: height)
            let slot = Self(book: book, art: value, x: cursor,
                            width: covers ? size.height * 0.705 : size.width,
                            height: size.height, face: covers)
            cursor = slot.end
            return slot
        }
    }
}

/// Both the shelf and the moving book draw these same two faces. The
/// orthographic projection is about their common edge, as in U0.
nonisolated struct BookBinding: View, Animatable {
    let slot: ShelfSlot
    var angle: Double
    var animatableData: Double {
        get { angle }
        set { angle = newValue }
    }

    @MainActor var body: some View {
        let radians = min(.pi / 2, max(0, angle))
        let spine = slot.width * cos(radians)
        let face = slot.height * 0.705
        let cover = face * sin(radians)
        ZStack(alignment: .leading) {
            if radians < .pi / 2 {
                SpineFace(slot: slot)
                    .frame(width: slot.width, height: slot.height)
                    .scaleEffect(x: cos(radians), y: 1, anchor: .leading)
            }
            if radians > 0 {
                LibraryBookCoverView(book: slot.book)
                    .frame(width: face, height: slot.height)
                    .jerreaderBookCover(cornerRadius: JerreaderRadius.binding, elevated: false)
                    .scaleEffect(x: sin(radians), y: 1, anchor: .leading)
                    .offset(x: max(0, spine - 0.35))
            }
        }.frame(width: spine + cover, height: slot.height, alignment: .leading)
    }
}

// Only immutable values leave the SwiftData context. A moving binding and
// its resting slot look up the identical, already typeset image.
struct SpinePlateKey: Hashable, Sendable {
    let id: UUID
    let title: String
    let base, band, ink, finish: Int
    let width, height: Int
    let scale: CGFloat
    let theme: StoreTheme
    let dark: Bool

    func draw() -> CGImage? {
        guard let ctx = CGContext(data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: 0,
            space: CGColorSpace(name: CGColorSpace.sRGB) ?? CGColorSpaceCreateDeviceRGB(),
            bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue | CGBitmapInfo.byteOrder32Big.rawValue) else { return nil }
        let w = CGFloat(width) / scale, h = CGFloat(height) / scale
        ctx.scaleBy(x: scale, y: scale)
        func color(_ rgb: Int) -> CGColor {
            CGColor(srgbRed: CGFloat(rgb >> 16 & 255) / 255, green: CGFloat(rgb >> 8 & 255) / 255,
                    blue: CGFloat(rgb & 255) / 255, alpha: 1)
        }
        ctx.setFillColor(color(base))
        ctx.fill(CGRect(x: 0, y: 0, width: w, height: h))
        let stops = [CGColor(gray: 0, alpha: 0.38), CGColor(gray: 1, alpha: finish == 2 ? 0.28 : 0.11),
                     CGColor(gray: 1, alpha: 0), CGColor(gray: 0, alpha: 0), CGColor(gray: 0, alpha: 0.35)]
        if let gradient = CGGradient(colorsSpace: CGColorSpaceCreateDeviceGray(),
                                     colors: stops as CFArray, locations: [0, 0.13, 0.27, 0.73, 1]) {
            ctx.drawLinearGradient(gradient, start: .zero, end: CGPoint(x: w, y: 0), options: [])
        }
        if finish != 2 {
            ctx.setStrokeColor(CGColor(gray: 1, alpha: 0.08))
            ctx.setLineWidth(0.45)
            for y in stride(from: h, through: 0, by: finish == 0 ? -2 : -4) {
                ctx.move(to: CGPoint(x: 0, y: y))
                ctx.addLine(to: CGPoint(x: w, y: y - (finish == 0 ? 0 : 3)))
            }
            ctx.strokePath()
        }
        ctx.setFillColor(color(band))
        for (y, depth) in [(18, 2), (10, 6), (7, 1)] {
            ctx.fill(CGRect(x: 0, y: CGFloat(y), width: w, height: CGFloat(depth)))
        }
        let latin = !title.unicodeScalars.contains { $0.value >= 0x2e80 }
        let size: CGFloat = w < 20 ? 10 : 11.5
        let space = max(10, h - 45)
        let fitted = min(size, max(0.8 * size, space / (CGFloat(max(1, title.count)) * (latin ? 0.58 : 1))))
        let font: CTFont
        if latin {
            let system = UIFont.systemFont(ofSize: fitted)
            let descriptor = system.fontDescriptor.withDesign(.serif) ?? system.fontDescriptor
            font = UIFont(descriptor: descriptor, size: fitted) as CTFont
        } else {
            font = CTFontCreateWithName("HiraMinProN-W3" as CFString, fitted, nil)
        }
        let attributes: [NSAttributedString.Key: Any] = [
            .init(kCTFontAttributeName as String): font, .init(kCTForegroundColorAttributeName as String): color(ink),
            .init(kCTVerticalFormsAttributeName as String): !latin, .init(kCTLanguageAttributeName as String): "ja"
        ]
        ctx.textMatrix = .identity
        if latin {
            let line = CTLineCreateWithAttributedString(NSAttributedString(string: title, attributes: attributes))
            let dots = CTLineCreateWithAttributedString(NSAttributedString(string: "…", attributes: attributes))
            ctx.translateBy(x: w / 2, y: h - 15)
            ctx.rotate(by: -.pi / 2)
            ctx.textPosition = CGPoint(x: 0, y: (CTFontGetDescent(font) - CTFontGetAscent(font)) / 2)
            CTLineDraw(CTLineCreateTruncatedLine(line, Double(space), .end, dots) ?? line, ctx)
        } else {
            let n = max(1, Int(space / fitted))
            let label = title.count > n ? String(title.prefix(n - 1)) + "…" : title
            let source = NSAttributedString(string: label, attributes: attributes)
            let setter = CTFramesetterCreateWithAttributedString(source)
            let settings = [kCTFrameProgressionAttributeName: CTFrameProgression.rightToLeft.rawValue] as CFDictionary
            let rect = CGRect(x: (w - fitted * 1.4) / 2, y: 30, width: fitted * 1.4, height: space)
            let frame = CTFramesetterCreateFrame(setter, CFRangeMake(0, 0), CGPath(rect: rect, transform: nil), settings)
            CTFrameDraw(frame, ctx)
        }
        return ctx.makeImage()
    }
}

private actor SpinePlates {
    static let shared = SpinePlates()
    private struct Entry { let image: CGImage; var used: UInt64 }
    private struct Storage {
        var items = [SpinePlateKey: Entry]()
        var bytes = 0
        var time: UInt64 = 0
    }
    private nonisolated let storage = OSAllocatedUnfairLock(initialState: Storage())
    nonisolated func hit(_ key: SpinePlateKey) -> CGImage? {
        storage.withLock { cache in
            guard let image = cache.items[key]?.image else { return nil }
            cache.time &+= 1
            cache.items[key]?.used = cache.time
            return image
        }
    }
    func render(_ key: SpinePlateKey) -> CGImage? {
        if let image = hit(key) { return image }
        guard !Task.isCancelled, let image = key.draw() else { return nil }
        let cost = image.bytesPerRow * image.height
        let limit = 24 * 1_024 * 1_024
        guard cost <= limit else { return image }
        storage.withLock { cache in
            while cache.bytes + cost > limit,
                  let oldest = cache.items.min(by: { $0.value.used < $1.value.used }) {
                cache.items.removeValue(forKey: oldest.key)
                cache.bytes -= oldest.value.image.bytesPerRow * oldest.value.image.height
            }
            cache.time &+= 1
            cache.items[key] = Entry(image: image, used: cache.time)
            cache.bytes += cost
        }
        return image
    }
}

private struct SpineFace: View {
    let slot: ShelfSlot
    @Environment(\.displayScale) private var scale
    private var appearance = StoreAppearance()
    @State private var painted: (SpinePlateKey, CGImage)?

    init(slot: ShelfSlot) { self.slot = slot }

    var body: some View {
        let art = slot.art
        let key = SpinePlateKey(id: slot.id, title: slot.book.title, base: art.base, band: art.band,
            ink: art.ink, finish: art.pages % 3, width: max(1, Int((slot.width * scale).rounded())),
            height: max(1, Int((slot.height * scale).rounded())), scale: scale,
            theme: appearance.palette.theme, dark: appearance.dark)
        let cached = painted?.0 == key ? painted?.1 : SpinePlates.shared.hit(key)
        ZStack {
            if let cached {
                Image(decorative: cached, scale: scale).resizable()
            } else {
                Color(uiColor: UIColor(jerreaderHex: UInt32(art.base), alpha: 1))
            }
        }.clipShape(RoundedRectangle(cornerRadius: JerreaderRadius.spine, style: .continuous))
            .task(id: key) {
                if let cached { painted = (key, cached) }
                else if let image = await SpinePlates.shared.render(key), !Task.isCancelled { painted = (key, image) }
            }
    }
}
