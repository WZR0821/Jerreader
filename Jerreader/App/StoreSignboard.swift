import SwiftUI

private enum StoreGlyphs {
    static let paths: [String: [String: Path]] = {
        guard let url = Bundle.main.url(forResource: "titles", withExtension: "json", subdirectory: "Storefront"),
              let data = try? Data(contentsOf: url),
              let file = try? JSONDecoder().decode(StoreTitlePaths.self, from: data) else { return [:] }
        return file.outlines().mapValues { $0.mapValues(path) }
    }()

    private static func path(_ commands: [StoreTitlePaths.Command]) -> Path {
        var path = Path()
        for command in commands {
            switch command {
            case .move(let p): path.move(to: p)
            case .line(let p): path.addLine(to: p)
            case .quad(let a, let b): path.addQuadCurve(to: b, control: a)
            case .cubic(let a, let b, let c): path.addCurve(to: c, control1: a, control2: b)
            case .close: path.closeSubpath()
            }
        }
        return path
    }
}

enum StoreTitle: String {
    case shelf = "书架", learning = "学习", settings = "设置"
    case review = "今天复习", allNovels = "全部小说", allComics = "全部漫画"

    var secondary: Bool { self == .review || self == .allNovels || self == .allComics }
}

struct StoreSignboard: View {
    let title: StoreTitle
    var appearance = StoreAppearance()
    @State private var magnified = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let p = appearance.palette
        let small = title.secondary
        let size = small ? (title == .review ? p.reviewSize : p.allSize) : p.letterSize
        let spacing = small ? p.smallGap : p.gap
        HStack(spacing: spacing) {
            ForEach(Array(title.rawValue.enumerated()), id: \.offset) { i, letter in
                glyph(String(letter), size: size, palette: p)
                    .frame(width: size, height: size)
                    .frame(width: p.sign == .curtain ? size * 1.55 : size,
                           height: p.sign == .curtain ? size * 1.86 : size)
                    .background {
                        if p.sign == .curtain {
                            StoreSignFill(p: p, solid: appearance.solid)
                                .overlay { if !appearance.solid { StoreTexture(name: "cloth") } }
                                .clipShape(RoundedRectangle(cornerRadius: 2))
                        }
                    }
                    .modifier(CurtainMovement(index: i, active: p.sign == .curtain && !reduceMotion && !appearance.solid))
            }
        }
        .padding(.horizontal, p.sign == .stand ? (small ? 13 : 15) : p.sign == .inlay ? (small ? 13 : 14) : 0)
        .frame(height: p.sign == .stand ? (small ? 38 : 43) : p.sign == .inlay ? (small ? 36 : 35) : nil)
        .background { backing(p, small: small) }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text(title.rawValue))
        .accessibilityAddTraits(.isHeader)
        .contentShape(Rectangle())
        .onLongPressGesture(minimumDuration: 0.45) { magnified = true }
        .popover(isPresented: $magnified) {
            Text(title.rawValue).font(.largeTitle).padding().presentationCompactAdaptation(.popover)
        }
    }

    @ViewBuilder private func glyph(_ letter: String, size: CGFloat, palette p: StorePalette) -> some View {
        if let unit = StoreGlyphs.paths[p.asset]?[letter] {
            let path = unit.applying(.init(scaleX: size, y: size))
            ZStack {
                if p.sign == .cutout && !appearance.solid {
                    path.fill(p.shadow.storeColor).offset(x: title.secondary ? 2 : 4, y: title.secondary ? 3 : 6)
                }
                if appearance.solid {
                    path.fill(p.sign == .cutout ? p.text.storeColor : p.letters[0].storeColor)
                } else {
                    path.fill(LinearGradient(colors: p.letters.map(\.storeColor), startPoint: .top, endPoint: .bottom))
                }
                if p.strokeEm > 0 {
                    path.stroke(p.letters[0].storeColor, style: StrokeStyle(lineWidth: size * p.strokeEm / 1000, lineJoin: .round))
                }
            }
        } else {
            Text(letter).font(.system(size: size, weight: .semibold)).foregroundStyle(p.letters[0].storeColor)
        }
    }

    @ViewBuilder private func backing(_ p: StorePalette, small: Bool) -> some View {
        switch p.sign {
        case .stand:
            let shape = UnevenRoundedRectangle(topLeadingRadius: 7, bottomLeadingRadius: small ? 7 : 2,
                                                bottomTrailingRadius: small ? 7 : 2, topTrailingRadius: 7)
            StoreSignFill(p: p, solid: appearance.solid)
                .overlay {
                    if !appearance.solid {
                        LinearGradient(stops: [.init(color: .white.opacity(0.22), location: 0.2),
                                               .init(color: .clear, location: 0.21),
                                               .init(color: .clear, location: 0.31),
                                               .init(color: .white.opacity(0.1), location: 0.32)],
                                       startPoint: .topLeading, endPoint: .bottomTrailing)
                    }
                }
                .clipShape(shape)
                .overlay { shape.strokeBorder(p.edge.storeColor, lineWidth: 1) }
                .overlay(alignment: .bottom) {
                    if !small {
                        HStack {
                            ForEach(0..<2, id: \.self) { i in
                                if i == 1 { Spacer() }
                                RoundedRectangle(cornerRadius: 1.5)
                                    .fill(appearance.solid ? AnyShapeStyle(p.frame.storeColor) :
                                            AnyShapeStyle(LinearGradient(colors: p.rail.map(\.storeColor), startPoint: .top, endPoint: .bottom)))
                                    .frame(width: 11, height: 8)
                            }
                        }.padding(.horizontal, 9).offset(y: 3)
                    }
                }
        case .inlay:
            let shape = RoundedRectangle(cornerRadius: 3)
            StoreSignFill(p: p, solid: appearance.solid)
                .overlay { if !appearance.solid { StoreTexture(name: "wood") } }
                .clipShape(shape)
                .overlay { shape.stroke(p.edge.storeColor, lineWidth: 2.8) }
                .overlay { shape.inset(by: -1.6).stroke(p.label[1].storeColor, lineWidth: 0.5) }
        case .curtain, .cutout: EmptyView()
        }
    }
}

private struct StoreSignFill: View {
    let p: StorePalette
    let solid: Bool
    var body: some View {
        if solid { (p.signFill[0] | 0xFF000000).storeColor }
        else { LinearGradient(colors: p.signFill.map(\.storeColor), startPoint: .top, endPoint: .bottom) }
    }
}

private struct CurtainMovement: ViewModifier {
    let index: Int
    let active: Bool
    @State private var settled = false

    func body(content: Content) -> some View {
        content.rotation3DEffect(.degrees(active && !settled ? 11 : 0), axis: (1, 0, 0), anchor: .top)
            .onAppear {
                guard active else { return }
                withAnimation(.spring(duration: StoreMotion.curtainMs / 1000, bounce: 0.4)
                    .delay(index % 2 == 0 ? 0 : StoreMotion.curtainAlternateDelayMs / 1000)) { settled = true }
            }
    }
}

/// Repeat precisely the full-window crop behind the lintel, then fade its last
/// twenty points. A crop recomputed at header height would move the scenery.
private struct StorefrontPage: ViewModifier {
    @Environment(\.isSearching) private var isSearching
    let title: StoreTitle
    var appearance = StoreAppearance()
    let home: Bool

    func body(content: Content) -> some View {
        GeometryReader { geo in
            let pad = geo.size.width >= 600
            let height: CGFloat = pad ? 84 : 108
            let p = appearance.palette
            let top = isSearching ? 0 : max(0, height - geo.frame(in: .global).minY)
            content
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .foregroundStyle(p.text.storeColor)
                .safeAreaInset(edge: .top, spacing: 0) {
                    Color.clear.frame(height: top).allowsHitTesting(false)
                }
                .background(JerreaderCanvasBackground(home: home))
                .overlay(alignment: .topLeading) {
                    ZStack(alignment: .topLeading) {
                        JerreaderCanvasBackground(home: home)
                            .mask(alignment: .top) {
                                VStack(spacing: 0) {
                                    Color.black.frame(height: height)
                                    LinearGradient(colors: [.black, .clear], startPoint: .top, endPoint: .bottom).frame(height: 20)
                                }
                            }
                        if p.sign == .inlay {
                            p.frame.storeColor.frame(height: height - 10)
                                .overlay { if !appearance.solid { StoreTexture(name: "wood") } }
                        }
                        Group {
                            if appearance.solid { p.frame.storeColor }
                            else { LinearGradient(colors: p.rail.map(\.storeColor), startPoint: .top, endPoint: .bottom) }
                        }
                        .frame(height: p.railHeight)
                        .offset(y: height - (p.sign == .curtain ? 56 : p.railHeight))
                    }.ignoresSafeArea().opacity(isSearching ? 0 : 1).allowsHitTesting(false).accessibilityHidden(true)
                }
                .overlay(alignment: .topLeading) {
                    StoreSignboard(title: title)
                        .opacity(isSearching ? 0 : 1)
                        .accessibilityHidden(isSearching)
                        .padding(.leading, pad ? 64 : 20)
                        .padding(.top, height - (p.sign == .curtain ? 54 : p.sign == .inlay ? 53 : p.sign == .stand ? 48 : 43))
                        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                        .ignoresSafeArea()
                }
        }
        .navigationTitle(title.rawValue)
        .navigationBarTitleDisplayMode(.inline)
        .toolbarBackground(.hidden, for: .navigationBar)
        .toolbar { ToolbarItem(placement: .principal) { Color.clear.frame(width: 1, height: 1).accessibilityHidden(true) } }
    }
}

extension View {
    func storePage(_ title: StoreTitle, home: Bool = false) -> some View {
        modifier(StorefrontPage(title: title, home: home))
    }
}
