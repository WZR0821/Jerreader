import SwiftUI

private extension BookRecord {
    var homePercent: Int { Int((min(1, max(0, lastReadProgress)) * 100).rounded()) }
}

/// Location of a real, visible book in the home coordinate space.
struct ShelfOrigin {
    let slot: ShelfSlot
    let center: CGPoint
}

@MainActor
struct HomeBookActions {
    let open: (BookRecord) -> Void
    let edit: (BookRecord) -> Void
    let cover: (BookRecord) -> Void
    let regenerate: (BookRecord) -> Void
    let delete: (BookRecord) -> Void

    @ViewBuilder func commands(_ book: BookRecord, spoken: Bool = false) -> some View {
        Button(spoken ? "打开" : "开始阅读") { open(book) }
        Button("编辑书籍信息") { edit(book) }
        Button("更换封面") { cover(book) }
        if ComicRegenerationApplier.canRegenerate(book) {
            Button("从原 EPUB 重新生成") { regenerate(book) }
        }
        Button("删除", role: .destructive) { delete(book) }
    }
}

struct HomeShelfRow: View {
    let kind: LibraryShelfKind
    let books: [BookRecord]
    let height: CGFloat
    let enlarged: Bool
    let desk: UUID?
    let reveal: UUID?
    @Binding var position: CGFloat
    let choose: (BookRecord, ShelfOrigin) -> Void
    let open: (BookRecord) -> Void
    let menu: HomeBookActions
    @State private var menuID: UUID?
    let showAll: () -> Void
    let add: () -> Void
    @Environment(\.accessibilityReduceMotion) private var reduced
    @State private var art: [UUID: SpineArt] = [:]
    @State private var raised: Int?
    @State private var hover: UUID?
    @State private var tilt = 0.0
    @State private var flash = false
    var appearance = StoreAppearance()
    private var covers: Bool { enlarged || books.count < 8 }
    private var titleSpace: CGFloat { enlarged ? 52 : 0 }

    var body: some View {
        let floor = 34 + height
        let slots = ShelfSlot.line(books, height: height, covers: covers, art: art)
        ZStack(alignment: .topLeading) {
            StoreShelf().overlay { if flash { appearance.palette.ribbon.storeColor.opacity(0.32) } }
                .offset(y: floor + titleSpace)
            if books.isEmpty || (books.count == 1 && books.first?.id == desk) {
                Button(action: add) {
                    VStack(spacing: 8) {
                        Image(systemName: "plus.circle").font(.title2)
                        Text(kind.importTitle).font(.caption)
                    }.frame(width: 94, height: height * 0.84).background(StorePanel(kind: .label))
                }.buttonStyle(.plain).padding(.leading, 22).padding(.top, 34 + height * 0.16)
            } else {
                GeometryReader { g in
                    let w = g.size.width
                    let end = slots.last?.end ?? 0
                    let left = min(0, w - 44 - end)
                    let x = 22 + min(0, max(left, position))
                    let active = slots.firstIndex { $0.id == desk } ?? -2
                    let ends = slots.map(\.end)
                    let origin = g.frame(in: .named("home")).origin
                    ZStack(alignment: .topLeading) {
                        ForEach(slots.indices, id: \.self) { i in
                            let s = slots[i]
                            if s.x + x < w + 120 && s.end + x > -120 {
                                // Keep the gap as a focusable slot even when its artwork is absent.
                                Color.clear.frame(width: s.width, height: s.height)
                                    .overlay { item(s, index: i, active: active, last: i == slots.count - 1) }
                                    .contentShape(Rectangle())
                                    .confirmationDialog(s.book.title, isPresented: Binding(
                                        get: { menuID == s.id },
                                        set: { if !$0 && menuID == s.id { menuID = nil } }),
                                        titleVisibility: .visible) { menu.commands(s.book) }
                                    .accessibilityElement(children: .ignore)
                                    .accessibilityLabel("\(s.book.title)，读到 \(s.book.homePercent)%")
                                    .accessibilityValue(i == active ? "已放到桌上" : "")
                                    .accessibilityAddTraits(.isButton)
                                    .accessibilityActivationPoint(.center)
                                    .accessibilityIdentifier("home-book-" + s.id.uuidString)
                                    .accessibilityAction {
                                        select(s, x: x, y: floor, origin: origin)
                                    }
                                    .accessibilityActions { menu.commands(s.book, spoken: true) }
                                    .position(x: x + s.center, y: floor - s.height / 2)
                            }
                        }
                    }.frame(width: w, height: floor + titleSpace, alignment: .topLeading)
                    .contentShape(Rectangle())
                    .gesture(ShelfRecognizerBridge(desk: active, position: x,
                        size: CGSize(width: w, height: floor + titleSpace), ends: ends) { lifted, delta, action in
                        if raised != lifted && lifted != nil { UISelectionFeedbackGenerator().selectionChanged() }
                        raised = lifted
                        if delta != 0 {
                            position = min(0, max(left, position + delta))
                            if !reduced { tilt = min(5, max(-5, -delta * 0.3)) }
                        }
                        if let action {
                            withAnimation(reduced ? nil : .easeOut(duration: 0.18)) { tilt = 0 }
                            guard let i = Int(action.split(separator: ":").last ?? ""), slots.indices.contains(i) else { return }
                            if action.hasPrefix("menu") { menuID = slots[i].id }
                            else { select(slots[i], x: x, y: floor, origin: origin) }
                        }
                    })
                    .accessibilityScrollAction { edge in
                        let dx = edge == .trailing ? -w * 0.8 : w * 0.8
                        position = min(0, max(left, position + dx))
                    }
                    .task(id: reveal) {
                        guard let reveal, let s = slots.first(where: { $0.id == reveal }) else { return }
                        withAnimation(reduced ? nil : .easeOut(duration: 0.24)) {
                            position = min(0, max(left, w / 2 - s.center - 22))
                            flash = true
                        }
                        try? await Task.sleep(for: .milliseconds(380))
                        withAnimation(reduced ? nil : .easeOut(duration: 0.28)) { flash = false }
                    }
                }
            }
            Button(action: showAll) {
                StoreGroupLabel(text: "\(kind.title)  \(books.count)  ›").frame(height: 44)
                    .contentShape(Rectangle())
            }.buttonStyle(.plain).accessibilityLabel("\(kind.title)，\(books.count) 本")
                .accessibilityIdentifier(kind.allItemsTitle)
                .padding(.leading, 22).offset(y: floor + titleSpace - 5)
        }.frame(height: height + 64 + titleSpace, alignment: .topLeading)
        .task(id: books.map { ShelfInput(id: $0.id, source: SpineCache.Source($0)) }) {
            let ids = Set(books.map(\.id))
            if !art.keys.allSatisfy(ids.contains) { art = art.filter { ids.contains($0.key) } }
            var batch: [UUID: SpineArt] = [:]
            for (offset, book) in books.enumerated() {
                guard !Task.isCancelled else { return }
                let id = book.id
                batch[id] = await SpineCache.shared.art(SpineCache.Source(book))
                if (offset == 7 || batch.count == 48) && !Task.isCancelled {
                    art.merge(batch) { _, new in new }
                    batch.removeAll(keepingCapacity: true)
                }
            }
            if !Task.isCancelled { art.merge(batch) { _, new in new } }
        }
    }

    private struct ShelfInput: Equatable {
        let id: UUID
        let source: SpineCache.Source
    }

    private func select(_ slot: ShelfSlot, x: CGFloat, y: CGFloat, origin: CGPoint) {
        if slot.id == desk { open(slot.book) }
        else {
            choose(slot.book, ShelfOrigin(slot: slot, center: CGPoint(
                x: origin.x + x + slot.center, y: origin.y + y - slot.height / 2)))
        }
    }

    private func item(_ s: ShelfSlot, index: Int, active: Int, last: Bool) -> some View {
        let lift = raised.map { 15 * cos(CGFloat(min(4, abs(index - $0))) * .pi / 8) } ?? 0
        let angle: Double = reduced || s.face || enlarged ? 0 : tilt + (index == active + 1 ? -6 : last ? 5 : 0)
        let progress = s.book.lastReadProgress
        return BookBinding(slot: s, angle: s.face ? .pi / 2 : 0)
            .overlay(alignment: .bottom) {
                if !enlarged, s.book.lastOpenedAt != nil, progress < 0.995 {
                    let length = 6 + 12 * max(0, progress)
                    appearance.palette.ribbon.storeColor.frame(width: 6, height: length)
                        .offset(y: length - 1)
                }
            }
            .overlay(alignment: .top) {
                if enlarged {
                    Text(s.book.title).font(.caption).lineLimit(2)
                        .frame(width: s.width, height: 52, alignment: .top).offset(y: s.height)
                }
            }
            .opacity(index == active ? 0 : 1)
            .rotationEffect(.degrees(angle), anchor: .bottom)
            .offset(y: -(hover == s.id ? 6 : lift))
            .animation(reduced ? nil : .easeOut(duration: 0.16), value: raised)
            .onHover { inside in hover = inside ? s.id : nil }
    }
}
