import ImageIO
import os
import SwiftUI
import UIKit

extension UInt32 {
    var storeColor: Color {
        Color(uiColor: UIColor(jerreaderHex: self, alpha: CGFloat(self >> 24) / 255))
    }
}

struct StoreAppearance: DynamicProperty {
    @AppStorage(JerreaderThemePreferences.storageKey) private var choice = "native"
    @AppStorage(JerreaderThemePreferences.backdropGlowKey) private var textured = true
    @Environment(\.colorScheme) private var scheme
    private var policy = JerreaderSurfacePolicy()

    var dark: Bool { scheme == .dark }
    var palette: StorePalette { StoreTheme.resolve(choice).palette(dark: dark) }
    var solid: Bool { policy.solid }
    /// 原生: a flat background and a system title. Shelves, cards and motion are the shared ones.
    var plain: Bool { palette.sign == .plain }
    var scenes: Bool { textured && !solid && !plain }
    /// The reader's backdrop choice, whichever theme is showing now.
    var artworkAllowed: Bool { textured && !solid }
}

struct StoreAsset: Hashable, Sendable {
    let name: String
    let pixels: Int
    let desk: Bool

    var url: URL? {
        Bundle.main.url(forResource: name, withExtension: "jpg", subdirectory: "Storefront")
    }
}

/// Decode once for all the pages and their lintels. No full-resolution decode
/// for a compact window. The previous appearance falls out on the next load.
actor StoreImages {
    static let shared = StoreImages()

    // SwiftUI needs a synchronous read for the first frame. The actor serializes
    // decoding, and these locks only protect publication of completed images.
    private nonisolated let current = OSAllocatedUnfairLock(initialState: [Bool: (StoreAsset, CGImage)]())
    private nonisolated let thumbnails = OSAllocatedUnfairLock(initialState: [StoreAsset: CGImage]())

    nonisolated func cachedThumbnail(_ key: StoreAsset) -> CGImage? {
        thumbnails.withLock { $0[key] }
    }

    nonisolated func cachedImage(_ key: StoreAsset) -> CGImage? {
        guard let (cached, image) = current.withLock({ $0[key.desk] }), cached == key else { return nil }
        return image
    }

    func thumbnail(_ key: StoreAsset) -> CGImage? {
        if let image = cachedThumbnail(key) { return image }
        guard let image = decode(key) else { return nil }
        thumbnails.withLock { $0[key] = image }
        return image
    }

    func warm(_ palette: StorePalette, dark: Bool, bounds: CGSize, scale: CGFloat) {
        for desk in [false, true] {
            if Task.isCancelled { return }
            let previous = current.withLock { $0[desk]?.0 }
            let tablet = previous?.name.contains("_tablet_") ?? (bounds.width >= 600)
            let key = StoreAsset(name: [palette.asset, desk ? "desk" : "scene", tablet ? "tablet" : "phone",
                dark ? "dark" : "light"].joined(separator: "_"),
                pixels: previous?.pixels ?? max(1, Int(ceil(max(bounds.width, bounds.height) * scale))), desk: desk)
            _ = image(key)
        }
    }

    func image(_ key: StoreAsset) -> CGImage? {
        if let image = cachedImage(key) { return image }
        guard let image = decode(key) else { return nil }
        current.withLock { $0[key.desk] = (key, image) }
        return image
    }

    private func decode(_ key: StoreAsset) -> CGImage? {
        guard !Task.isCancelled, let url = key.url,
              let source = CGImageSourceCreateWithURL(url as CFURL, nil) else { return nil }
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceThumbnailMaxPixelSize: key.pixels,
            kCGImageSourceShouldCacheImmediately: true,
            kCGImageSourceCreateThumbnailWithTransform: true
        ]
        guard let image = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary),
              !Task.isCancelled else { return nil }
        return image
    }
}

struct StoreThumbnail: View {
    let choice: JerreaderThemeColorChoice
    var cover = false
    @Environment(\.colorScheme) private var scheme
    @State private var loaded: (StoreAsset, CGImage)?

    var body: some View {
        let p = choice.storefront.palette(dark: scheme == .dark)
        let key = StoreAsset(name: p.asset + "_scene_phone_" + (scheme == .dark ? "dark" : "light"), pixels: 288, desk: false)
        let ready = loaded?.0 == key ? loaded?.1 : StoreImages.shared.cachedThumbnail(key)
        ZStack {
            if choice.storefront == .native {
                p.canvas.storeColor
                // The title and both shelves. Leave the top corner clear for the
                // overlaid selection checkmark.
                Canvas { context, size in
                    let w = size.width / 78, h = size.height / 125
                    func tile(_ x: CGFloat, _ y: CGFloat, _ width: CGFloat, _ height: CGFloat,
                              _ color: UInt32, _ radius: CGFloat = 1.5) {
                        let area = CGRect(x: x * w, y: y * h, width: width * w, height: height * h)
                        context.fill(Path(roundedRect: area, cornerRadius: radius * min(w, h)),
                                     with: .color(color.storeColor))
                    }
                    tile(8, 13, 24, 6, p.text, 2)
                    let inks = [p.accent, p.gold, p.success, p.danger]
                    let heights: [CGFloat] = [33, 28, 36, 30]
                    for row in 0..<2 {
                        let board = CGFloat(68 + row * 46)
                        for index in 0..<4 {
                            let tall = heights[(index + row) % 4]
                            tile(CGFloat(10 + index * 13), board - tall, 11, tall, inks[(index + row * 2) % 4])
                        }
                        tile(0, board, 78, 3, p.shelf[0], 0)
                    }
                }
            } else {
                p.accent.storeColor
                if let ready {
                    Image(decorative: ready, scale: 3).resizable().scaledToFill()
                }
            }
        }
        .frame(width: cover ? 78 : 44, height: cover ? 125 : 44)
        .clipShape(RoundedRectangle(cornerRadius: cover ? 3 : 22, style: .continuous))
        .task(id: key) {
            guard choice.storefront != .native else { return }
            let image = await StoreImages.shared.thumbnail(key)
            if !Task.isCancelled { loaded = image.map { (key, $0) } }
        }
        .accessibilityHidden(true)
    }
}

struct JerreaderCanvasBackground: View {
    var home = false
    var desk = false
    var appearance = StoreAppearance()
    @Environment(\.displayScale) private var scale
    @State private var loaded: (StoreAsset, CGImage)?

    var body: some View {
        GeometryReader { proxy in
            let p = appearance.palette
            let size = proxy.size
            let device = size.width >= 600 ? "tablet" : "phone"
            let key = StoreAsset(
                name: [p.asset, desk ? "desk" : "scene", device, appearance.dark ? "dark" : "light"].joined(separator: "_"),
                pixels: max(1, Int(ceil(max(size.width, size.height) * scale))), desk: desk
            )
            let request = appearance.scenes ? key : nil
            let ready = loaded?.0 == request ? loaded?.1 : request.flatMap { StoreImages.shared.cachedImage($0) }
            ZStack {
                p.canvas.storeColor
                if let ready {
                    Image(decorative: ready, scale: scale)
                        .resizable().scaledToFill().frame(width: size.width, height: size.height).clipped()
                    if !home && !desk {
                        LinearGradient(colors: p.veil.map(\.storeColor), startPoint: .top, endPoint: .bottom)
                    }
                }
            }
            .task(id: request) {
                guard let request else { loaded = nil; return }
                let image = await StoreImages.shared.image(request)
                if !Task.isCancelled { loaded = image.map { (request, $0) } }
            }
        }
        .ignoresSafeArea(edges: desk ? [] : .all)
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }
}

struct StoreTexture: View {
    let name: String
    // A plain glass card needs no texture. Decode only the tiles requested.
    private static let cloth = tile("cloth")
    private static let paper = tile("paper")
    private static let wood = tile("wood")
    private static let fibres = tile("fibres")

    private static func tile(_ name: String) -> UIImage? {
        guard let url = Bundle.main.url(forResource: name, withExtension: "png", subdirectory: "Storefront"),
              let data = try? Data(contentsOf: url) else { return nil }
        return UIImage(data: data, scale: 3)
    }

    private var image: UIImage? {
        switch name {
        case "cloth": Self.cloth
        case "paper": Self.paper
        case "wood": Self.wood
        case "fibres": Self.fibres
        default: nil
        }
    }

    var body: some View {
        if let image {
            Image(uiImage: image).resizable(resizingMode: .tile).allowsHitTesting(false).accessibilityHidden(true)
        }
    }
}

struct StorePanel: View {
    enum Kind { case panel, hero, tile, label, mat, secondary }
    var kind: Kind = .panel
    var raised = false
    var radius: CGFloat?
    var appearance = StoreAppearance()

    private func corners(_ p: StorePalette) -> CGFloat {
        if let radius { return radius }
        switch kind {
        case .panel: return p.radii.panel
        case .hero: return p.radii.heroPanel
        case .tile: return p.radii.settingsTile
        case .label: return p.radii.shelfLabel
        case .mat: return p.radii.bookMat
        case .secondary: return p.radii.secondaryButton
        }
    }

    var body: some View {
        let p = appearance.palette
        let shape = RoundedRectangle(cornerRadius: corners(p), style: .continuous)
        let colors = kind == .label ? p.label : (kind == .mat ? p.mat : p.board)
        let frame = kind == .hero || kind == .mat
        ZStack {
            if appearance.solid {
                shape.fill(kind == .label ? p.label[0].storeColor : p.homePaper.storeColor)
                shape.strokeBorder(p.separator.storeColor, lineWidth: 2)
            } else {
                // A fixed gradient under the bottom edge, never a live shadow.
                if kind != .tile && kind != .secondary {
                    LinearGradient(colors: [p.shadow.storeColor, .clear], startPoint: .top, endPoint: .bottom)
                        .frame(height: raised || frame ? 12 : 7)
                        .mask(LinearGradient(stops: [
                            .init(color: .clear, location: 0), .init(color: .black, location: 0.065),
                            .init(color: .black, location: 0.935), .init(color: .clear, location: 1)
                        ], startPoint: .leading, endPoint: .trailing))
                        .padding(.horizontal, min(5, corners(p)))
                        .frame(maxHeight: .infinity, alignment: .bottom)
                        .offset(y: raised || frame ? 11 : 6)
                }
                shape.fill(LinearGradient(colors: colors.map(\.storeColor), startPoint: .top, endPoint: .bottom))
                if kind == .panel || kind == .hero {
                    StoreTexture(name: p.texture).clipShape(shape)
                }
                shape.strokeBorder((frame ? p.frame : p.edge).storeColor, lineWidth: frame ? 2 : 0.8)
                if p.sign == .inlay && kind != .tile {
                    shape.inset(by: 3.5).strokeBorder(p.edge.storeColor.opacity(0.75), lineWidth: 0.7)
                }
            }
        }
        .allowsHitTesting(false).accessibilityHidden(true)
    }
}

/// 遮罩卡 (导入中、正在生成): an opaque sheet of the theme's paper under the
/// board, so nothing behind the card reads through it.
struct StorePaperBacking: View {
    var appearance = StoreAppearance()
    var body: some View {
        RoundedRectangle(cornerRadius: appearance.palette.radii.panel, style: .continuous)
            .fill(appearance.palette.homePaper.storeColor)
            .allowsHitTesting(false).accessibilityHidden(true)
    }
}

struct StoreGroupLabel: View {
    let text: String
    var appearance = StoreAppearance()

    var body: some View {
        Text(text).font(.system(size: 13, weight: .semibold))
            .foregroundStyle(appearance.palette.shelfLabelText.storeColor)
            .padding(.horizontal, 9)
            .frame(minHeight: appearance.palette.radii.shelfLabel == 0 ? 20 : 22)
            .background(StorePanel(kind: .label))
    }
}

struct StoreButtonFill: View {
    var appearance = StoreAppearance()
    var body: some View {
        let p = appearance.palette
        let shape = RoundedRectangle(cornerRadius: p.radii.primaryButton, style: .continuous)
        if appearance.solid || p.button.count == 1 {
            shape.fill(p.button[p.button.count / 2].storeColor)
                .overlay(alignment: .top) {
                    if !appearance.solid {
                        Capsule().fill(p.buttonEdge.storeColor).frame(height: 1).padding(.horizontal, 16)
                    }
                }
        } else {
            let stops = p.button.enumerated().map { index, color in
                Gradient.Stop(color: color.storeColor, location: index == 0 ? 0 : index == p.button.count - 1 ? 1 : p.buttonMiddle)
            }
            shape.fill(LinearGradient(stops: stops, startPoint: p.diagonal ? .topLeading : .top,
                                      endPoint: p.diagonal ? .bottomTrailing : .bottom))
                .overlay { shape.strokeBorder(p.buttonEdge.storeColor, lineWidth: p.diagonal || p.button.count > 2 ? 1 : 0.6) }
        }
    }
}

struct StoreShelf: View {
    var appearance = StoreAppearance()
    var body: some View {
        let p = appearance.palette
        return ZStack(alignment: .top) {
            if appearance.solid {
                p.frame.storeColor
            } else {
                LinearGradient(colors: p.shelf.map(\.storeColor), startPoint: .top, endPoint: .bottom)
                if p.sign == .inlay || p.sign == .curtain { StoreTexture(name: "wood") }
                if p.sign != .cutout && p.sign != .plain {
                    HStack {
                        ForEach(0..<2, id: \.self) { index in
                            if index == 1 { Spacer() }
                            Capsule().fill(p.frame.storeColor).frame(width: p.sign == .inlay ? 9 : 3, height: 26)
                                .offset(y: -9)
                        }
                    }.padding(.horizontal, 12)
                }
            }
        }
        .frame(height: p.shelfHeight)
        .frame(height: 18, alignment: .top)
        .accessibilityHidden(true)
    }
}

struct StoreDesk: View {
    var appearance = StoreAppearance()
    var body: some View {
        JerreaderCanvasBackground(home: true, desk: true)
            .overlay(alignment: .top) { appearance.palette.edge.storeColor.frame(height: 2) }
    }
}

/// Shared by the section picker and the collapsible dock. The fill is behind
/// the buttons so the native selected state, hit targets and labels survive.
struct StoreLens: View {
    var appearance = StoreAppearance()
    var body: some View {
        let p = appearance.palette
        let shape = RoundedRectangle(cornerRadius: p.radii.segmentLens, style: .continuous)
        Group {
            if appearance.solid {
                shape.fill(p.homePaper.storeColor).overlay { shape.strokeBorder(p.accent.storeColor, lineWidth: 2) }
            } else if #available(iOS 26, *), JerreaderGlass.isActive {
                Color.clear.glassEffect(.regular.tint(p.lens.storeColor).interactive(), in: shape)
            } else {
                shape.fill(.regularMaterial).overlay { shape.fill(p.lens.storeColor) }
                    .overlay { shape.strokeBorder(p.edge.storeColor, lineWidth: 0.8) }
            }
        }
        .overlay(alignment: .bottom) {
            if p.sign == .cutout { p.ribbon.storeColor.frame(height: 2) }
        }
        .allowsHitTesting(false).accessibilityHidden(true)
    }
}

struct StoreDock<Content: View>: View {
    let collapsed: Bool
    @ViewBuilder let content: () -> Content
    @Environment(\.storeReducedMotion) private var reduce
    var appearance = StoreAppearance()

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: collapsed ? 25 : appearance.palette.radii.dock, style: .continuous)
        content().frame(width: collapsed ? 50 : 272, height: collapsed ? 50 : 62)
            .background {
                if appearance.palette.sign == .inlay && !appearance.solid {
                    shape.fill(appearance.palette.homePaper.storeColor.opacity(appearance.dark ? 0.58 : 0.86))
                }
            }
            .jerreaderGlass(in: shape, interactive: true) { view in
                if appearance.solid { view.background(appearance.palette.homePaper.storeColor, in: shape) }
                else {
                    view.background(appearance.palette.homePaper.storeColor.opacity(0.97), in: shape)
                        .background(.regularMaterial, in: shape)
                }
            }
            .animation(reduce ? nil : .interpolatingSpring(stiffness: StoreMotion.dockStiffness,
                                                         damping: StoreMotion.dockDamping), value: collapsed)
    }
}
