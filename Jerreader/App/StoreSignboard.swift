import UIKit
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
        Group {
        if p.sign == .plain {
            Text(title.rawValue).font(.system(size: 34, weight: .bold))
                .foregroundStyle(p.text.storeColor).fixedSize()
        } else {
        HStack(spacing: spacing) {
            ForEach(Array(title.rawValue.enumerated()), id: \.offset) { i, letter in
                glyph(String(letter), size: size, palette: p)
                    .frame(width: size, height: size)
                    .frame(width: p.sign == .curtain ? size * 1.55 : size,
                           height: p.sign == .curtain ? size * 1.86 : size)
                    .background {
                        if p.sign == .curtain {
                            StoreCurtain(p: p, solid: appearance.solid, size: size)
                        }
                    }
                    .modifier(CurtainMovement(index: i, active: p.sign == .curtain && !reduceMotion && !appearance.solid))
            }
        }
        .padding(.horizontal, p.sign == .stand ? (small ? 13 : 15) : p.sign == .inlay ? (small ? 13 : 14) : 0)
        .frame(height: p.sign == .stand ? (small ? 38 : 43) : p.sign == .inlay ? (small ? 36 : 35) : nil)
        .background { backing(p, small: small) }
        }
        }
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
        case .curtain, .cutout, .plain: EmptyView()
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
/// Decorative layers have no hit target. The header's height includes the safe area.
struct StoreHeaderTrim: View {
    let height: CGFloat
    let primary: Bool
    var look = StoreAppearance()

    var body: some View {
        let p = look.palette
        let rail = CGFloat(p.railHeight)
        ZStack(alignment: .topLeading) {
            if p.sign == .inlay && primary {
                if look.solid {
                    p.frame.storeColor
                } else {
                    walnut.overlay(Color.black.opacity(look.dark ? 0.44 : 0))
                }
                if !look.dark { WalnutStatusStrip() }
            } else if p.sign != .inlay {
                Group {
                    if look.solid { p.frame.storeColor }
                    else { LinearGradient(colors: p.rail.map(\.storeColor), startPoint: .top, endPoint: .bottom) }
                }
                .frame(height: rail)
                .overlay {
                    if p.sign == .curtain && !look.solid {
                        Canvas { context, size in
                            for x in stride(from: CGFloat(92), to: size.width, by: 124) {
                                context.fill(Path(CGRect(x: x, y: 0, width: 1, height: size.height)),
                                             with: .color(UInt32(0x8C5C421A).storeColor))
                                context.fill(Path(CGRect(x: x + 1, y: 0, width: 1.4, height: size.height)),
                                             with: .color(UInt32(0xB3FFFAE2).storeColor))
                            }
                        }
                    }
                }
                .offset(y: height - (p.sign == .curtain ? 56 : rail))
            }
        }
        .frame(maxWidth: .infinity, minHeight: height, maxHeight: height, alignment: .topLeading)
        .allowsHitTesting(false).accessibilityHidden(true)
    }

    private var walnut: some View {
        ZStack(alignment: .bottom) {
            LinearGradient(stops: [
                .init(color: UInt32(0xFF5D3A20).storeColor, location: 0),
                .init(color: UInt32(0xFF87582F).storeColor, location: 0.6),
                .init(color: UInt32(0xFF7A4D29).storeColor, location: 1)
            ], startPoint: .top, endPoint: .bottom)
            StoreTexture(name: "wood").opacity(0.32)
            LinearGradient(stops: [
                .init(color: UInt32(0x80140800).storeColor, location: 0),
                .init(color: .clear, location: 0.34),
                .init(color: UInt32(0x21FFD696).storeColor, location: 0.7),
                .init(color: UInt32(0x2E140800).storeColor, location: 1)
            ], startPoint: .top, endPoint: .bottom)
            Canvas { context, size in
                let colors: [UInt32] = [0xFF3B2110, 0xFFC08A55, 0xFF8F5D35, 0xFF4C2C15,
                                        0xFFD6A269, 0xFF7E5030, 0xFF3A2110]
                let stops: [CGFloat] = [0, 1, 2.4, 6, 7, 8.2, 12.6, 14]
                for i in colors.indices {
                    let rect = CGRect(x: 0, y: stops[i], width: size.width, height: stops[i + 1] - stops[i])
                    context.fill(Path(rect), with: .color(colors[i].storeColor))
                }
            }.frame(height: 14)
        }.clipped()
    }
}

private struct StoreCurtain: View {
    let p: StorePalette
    let solid: Bool
    let size: CGFloat

    var body: some View {
        StoreSignFill(p: p, solid: solid)
            .overlay {
                if !solid {
                    StoreTexture(name: "cloth").opacity(0.44)
                    LinearGradient(stops: [
                        .init(color: .white.opacity(0.13), location: 0),
                        .init(color: .clear, location: 0.18),
                        .init(color: UInt32(0x33140A32).storeColor, location: 0.44),
                        .init(color: .white.opacity(0.12), location: 0.62),
                        .init(color: UInt32(0x1A140A32).storeColor, location: 0.82),
                        .init(color: .white.opacity(0.08), location: 1)
                    ], startPoint: .leading, endPoint: .trailing)
                    LinearGradient(colors: [UInt32(0x6B140A32).storeColor, .clear],
                                   startPoint: .top, endPoint: UnitPoint(x: 0.5, y: 0.16))
                }
            }
            .clipShape(UnevenRoundedRectangle(bottomLeadingRadius: 2, bottomTrailingRadius: 2))
            .overlay(alignment: .top) {
                HStack(spacing: 0) {
                    RoundedRectangle(cornerRadius: 2).frame(width: 5, height: 9)
                    Spacer()
                    RoundedRectangle(cornerRadius: 2).frame(width: 5, height: 9)
                }.foregroundStyle(UInt32(0xFF75609F).storeColor).padding(.horizontal, size * 0.18).offset(y: -6)
            }
    }
}

private struct StorefrontPage: ViewModifier {
    @Environment(\.isSearching) private var isSearching
    @Environment(\.horizontalSizeClass) private var sizeClass
    let title: StoreTitle
    var appearance = StoreAppearance()
    let home: Bool
    private var walnut: Bool { !title.secondary && !isSearching && appearance.palette.sign == .inlay }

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
                        StoreHeaderTrim(height: height, primary: !title.secondary)
                    }.ignoresSafeArea().opacity(isSearching ? 0 : 1).allowsHitTesting(false).accessibilityHidden(true)
                }
                .overlay(alignment: .topLeading) {
                    StoreSignboard(title: title)
                        .opacity(isSearching ? 0 : 1)
                        .accessibilityHidden(isSearching)
                        .padding(.leading, title == .allNovels || title == .allComics
                                 ? (pad ? 116 : 72) : (pad ? 64 : 20))
                        .padding(.top, height - (p.sign == .curtain ? 54 : p.sign == .inlay ? 53 : p.sign == .stand ? 48 : 43))
                        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                        .ignoresSafeArea(.container, edges: .top)
                }
        }
        .navigationTitle(title.rawValue)
        .navigationBarTitleDisplayMode(.inline)
        // UIKit honors the bar color scheme only while the bar background is visible.
        // A clear bar lets the walnut underlay show through the navigation and status bars.
        .toolbarBackground(Color.clear, for: .navigationBar)
        .toolbarBackground(walnut ? .visible : .hidden, for: .navigationBar)
        .toolbarColorScheme(walnut ? .dark : nil, for: .navigationBar)
        .storeTopTabScheme(walnut && sizeClass == .regular && UIDevice.current.userInterfaceIdiom == .pad)
        .toolbar { ToolbarItem(placement: .principal) { Color.clear.frame(width: 1, height: 1).accessibilityHidden(true) } }
    }
}

extension View {
    func storeTopTabScheme(_ woodenHeader: Bool) -> some View {
        toolbarColorScheme(woodenHeader ? .dark : nil, for: .tabBar)
            .toolbarBackground(woodenHeader ? .visible : .automatic, for: .tabBar)
    }

    func storePage(_ title: StoreTitle, home: Bool = false) -> some View {
        modifier(StorefrontPage(title: title, home: home))
    }
}

/// UINavigationBar can use light bar items while UIKit retains dark status
/// text. Paint a local highlight only under those system glyphs. The reader
/// and all non-storefront presentations keep their own appearance.
private struct WalnutStatusStrip: UIViewRepresentable {
    final class Strip: UIView {
        private let highlight = CAGradientLayer()

        override init(frame: CGRect) {
            super.init(frame: frame)
            isUserInteractionEnabled = false
            isAccessibilityElement = false
            let paper = UIColor(red: 251 / 255, green: 236 / 255, blue: 205 / 255, alpha: 1)
            highlight.colors = [paper.withAlphaComponent(0.66).cgColor, paper.withAlphaComponent(0.63).cgColor,
                                paper.withAlphaComponent(0).cgColor]
            highlight.locations = [0, 0.81, 1]
            layer.addSublayer(highlight)
        }

        required init?(coder: NSCoder) { return nil }

        override func didMoveToWindow() {
            super.didMoveToWindow()
            setNeedsLayout()
        }

        override func layoutSubviews() {
            super.layoutSubviews()
            guard let bar = window?.windowScene?.statusBarManager, !bar.isStatusBarHidden,
                  bar.statusBarStyle != .lightContent, bar.statusBarFrame.height > 0 else {
                highlight.isHidden = true
                return
            }
            CATransaction.begin()
            CATransaction.setDisableActions(true)
            highlight.isHidden = false
            let h = min(bounds.height, bar.statusBarFrame.height + 5)
            highlight.frame = CGRect(x: 0, y: 0, width: bounds.width, height: h)
            CATransaction.commit()
        }
    }

    func makeUIView(context: Context) -> Strip { Strip(frame: .zero) }
    func updateUIView(_ view: Strip, context: Context) { view.setNeedsLayout() }
}
