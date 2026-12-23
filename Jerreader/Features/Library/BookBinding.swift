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

private struct SpineFace: View {
    let slot: ShelfSlot
    private var base: Color { Color(uiColor: UIColor(jerreaderHex: UInt32(slot.art.base), alpha: 1)) }
    private var label: Color { Color(uiColor: UIColor(jerreaderHex: UInt32(slot.art.ink), alpha: 1)) }
    private var band: Color { Color(uiColor: UIColor(jerreaderHex: UInt32(slot.art.band), alpha: 1)) }
    private var latin: Bool { !slot.book.title.unicodeScalars.contains { $0.value >= 0x2e80 } }

    var body: some View {
        let size: CGFloat = slot.width < 20 ? 10 : 11.5
        let space = max(10, slot.height - 45)
        let finish = slot.art.pages % 3
        ZStack(alignment: .top) {
            base
            LinearGradient(stops: [
                .init(color: .black.opacity(0.38), location: 0),
                .init(color: .white.opacity(finish == 2 ? 0.28 : 0.11), location: 0.13),
                .init(color: .clear, location: 0.27), .init(color: .clear, location: 0.73),
                .init(color: .black.opacity(0.35), location: 1)
            ], startPoint: .leading, endPoint: .trailing)
            if finish != 2 {
                Canvas { context, canvas in
                    var path = Path()
                    for y in stride(from: 0.0, to: canvas.height, by: finish == 0 ? 2 : 4) {
                        path.move(to: CGPoint(x: 0, y: y))
                        path.addLine(to: CGPoint(x: canvas.width, y: y + (finish == 0 ? 0 : 3)))
                    }
                    context.stroke(path, with: .color(.white.opacity(0.08)), lineWidth: 0.45)
                }
            }
            Group {
                if latin {
                    Text(slot.book.title).font(.system(size: size, design: .serif)).foregroundStyle(label)
                        .lineLimit(1).minimumScaleFactor(0.8).truncationMode(.tail)
                        .frame(width: space, height: slot.width, alignment: .leading)
                        .rotationEffect(.degrees(90))
                } else {
                    let f = max(size * 0.8, min(size, space / CGFloat(max(1, slot.book.title.count))))
                    let n = max(1, Int(space / f))
                    let name = slot.book.title
                    let short = name.count > n ? String(name.prefix(n - 1)) + "…" : name
                    VerticalText(text: short, size: f, ink: UIColor(label))
                }
            }.frame(width: slot.width, height: space).padding(.top, 15)
            VStack(spacing: 2) {
                Spacer()
                band.frame(height: 2)
                band.frame(height: 6)
                band.frame(height: 1)
            }.padding(.bottom, 7)
        }.clipShape(RoundedRectangle(cornerRadius: JerreaderRadius.spine, style: .continuous))
    }
}
