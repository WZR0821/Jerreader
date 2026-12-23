import SwiftUI

struct HomeShelfView<Actions: View>: View {
    let novels: [BookRecord]
    let comics: [BookRecord]
    let book: BookRecord?
    let loading: Bool
    let reveal: UUID?
    let namespace: Namespace.ID
    let choose: (BookRecord, ShelfOrigin) -> Void
    let open: (BookRecord) -> Void
    let menu: HomeBookActions
    let revision: UInt64
    let showAll: (LibraryShelfKind) -> Void
    let add: (LibraryShelfKind?) -> Void
    let restore: () -> Void
    let swap: (Int) -> Void
    @ViewBuilder let actions: () -> Actions

    @Environment(\.dynamicTypeSize) private var type
    @State private var bookScroll: CGFloat = 0
    @State private var comicScroll: CGFloat = 0
    @State private var compactKind: LibraryShelfKind = .books
    var appearance = StoreAppearance()

    var body: some View {
        GeometryReader { geo in
            let w = geo.size.width
            let h = geo.size.height
            let top = max(0, geo.frame(in: .global).minY)
            let bottom = geo.safeAreaInsets.bottom
            let sideways = w > h && h < 540
            let pad = w >= 600 && !sideways
            let page: CGFloat = pad ? 300.0 : (sideways ? w * 0.28 - 12 : (w - 40) / 2)
            let layout = StoreLayout(height: Int((h + top + bottom).rounded()), safeTop: Int(top.rounded()),
                                     bottom: pad ? 25 : 83, pageWidth: Double(page), isPad: pad)
            let scrolls = type.isAccessibilitySize || (!sideways && layout.scrolls)
            let shelf = CGFloat(layout.shelf)
            let visible = max(132, CGFloat(layout.desk))
            let header: CGFloat = pad ? 66 : 61
            let deskHeight = max(18 + page * 1.42, h + bottom - header - 2 * shelf - 132)
            VStack(spacing: 0) {
                heading(pad: pad, top: top).frame(height: header)
                if sideways && !scrolls {
                    HStack(spacing: 0) {
                        VStack(spacing: 0) {
                            Picker("书架", selection: $compactKind) {
                                Text("小说").tag(LibraryShelfKind.books)
                                Text("漫画").tag(LibraryShelfKind.comics)
                            }.pickerStyle(.segmented).padding(.horizontal, 20)
                            row(compactKind, height: min(176, max(100, h - 213)), enlarged: false)
                            Spacer(minLength: 0)
                        }.frame(width: w * 0.44)
                        desk(page: page, visible: min(page * 1.42 - 24, max(123, h - 196)), pad: false)
                            .frame(width: w * 0.56, height: h - header, alignment: .top)
                    }
                } else if scrolls {
                    ScrollView {
                        VStack(spacing: 0) {
                            rows(height: shelf, enlarged: type.isAccessibilitySize)
                            desk(page: page, visible: max(visible, page * 1.42 - 40), pad: pad)
                                .frame(height: page * 1.42 + 32)
                        }.padding(.bottom, 108)
                    }
                } else {
                    rows(height: shelf, enlarged: false)
                    desk(page: page, visible: CGFloat(layout.desk), pad: pad)
                        .frame(height: deskHeight, alignment: .top)
                }
            }
            .frame(width: w, height: h, alignment: .top)
            .coordinateSpace(name: "home")
            .storeTopTabScheme(pad && appearance.palette.sign == .inlay)
            .foregroundStyle(appearance.palette.text.storeColor)
            .background(JerreaderCanvasBackground(home: true))
        }
        .toolbar(.hidden, for: .navigationBar)
        .toolbarColorScheme(appearance.palette.sign == .inlay ? .dark : nil, for: .navigationBar)
        .onChange(of: reveal) { _, id in
            guard let id else { return }
            compactKind = comics.contains(where: { $0.id == id }) ? .comics : .books
        }
    }

    private func heading(pad: Bool, top: CGFloat) -> some View {
        let height: CGFloat = pad ? 66 : 61
        return ZStack(alignment: .bottomLeading) {
            StoreHeaderTrim(height: top + height, primary: true)
                .frame(height: height, alignment: .bottom)
            HStack {
                StoreSignboard(title: .shelf)
                Spacer()
                HStack(spacing: 0) { actions() }
                    .buttonStyle(.plain)
                    .background {
                        let p = appearance.palette
                        if p.sign == .inlay {
                            let shape = RoundedRectangle(cornerRadius: p.radii.topCapsule, style: .continuous)
                            shape.fill(p.homePaper.storeColor)
                                .overlay { shape.strokeBorder(p.edge.storeColor, lineWidth: 1) }
                        } else {
                            StorePanel(kind: .label, radius: p.radii.topCapsule)
                        }
                    }
            }.padding(.leading, pad ? 64 : 20).padding(.trailing, 18).padding(.bottom, 8)
        }
    }

    @ViewBuilder private func rows(height: CGFloat, enlarged: Bool) -> some View {
        row(.books, height: height, enlarged: enlarged)
        Color.clear.frame(height: 4)
        row(.comics, height: height, enlarged: enlarged)
    }

    private func row(_ kind: LibraryShelfKind, height: CGFloat, enlarged: Bool) -> some View {
        HomeShelfRow(kind: kind, books: kind == .books ? novels : comics, height: height, enlarged: enlarged,
                     desk: book?.id, reveal: reveal, position: kind == .books ? $bookScroll : $comicScroll,
                     choose: choose, open: open, menu: menu, showAll: { showAll(kind) }, add: { add(kind) })
    }

    private func desk(page: CGFloat, visible: CGFloat, pad: Bool) -> some View {
        HomeDeskView(book: book, loading: loading, page: page, visible: visible, pad: pad,
                     namespace: namespace, open: { if let book { open(book) } }, menu: menu, revision: revision,
                     add: { add(nil) }, restore: restore, swap: swap)
    }
}
