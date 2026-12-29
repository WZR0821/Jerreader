import SwiftUI

private extension BookRecord {
    var readingLabel: String {
        if lastOpenedAt == nil { return "还没读" }
        if homeVolume.finished { return "已读完" }
        return "读到 \(Int((min(1, max(0, lastReadProgress)) * 100).rounded()))%"
    }
}

/// Location of a real, visible book in the home coordinate space.
struct ShelfOrigin {
    let slot: ShelfSlot
    let center: CGPoint
}

/// Where 删除 was chosen. Its confirmation hangs there, since iOS 26 points it
/// at the view it is attached to.
enum BookDeletionPlace: Equatable {
    case grid, shelf, desk(left: Bool)
}

struct BookDeletionDialog: ViewModifier {
    let title: String
    @Binding var isPresented: Bool
    let delete: () -> Void
    let cancel: () -> Void

    func body(content: Content) -> some View {
        content.confirmationDialog(title, isPresented: $isPresented, titleVisibility: .visible) {
            Button("删除本地副本", role: .destructive, action: delete)
            Button("取消", role: .cancel, action: cancel)
        } message: {
            Text("将删除这本书的本地副本、封面、阅读进度、书签和划线笔记。原文件不受影响。如需保留，请先到「设置 → 备份与恢复」备份书籍和阅读记录。")
        }
    }
}

@MainActor
struct HomeBookActions {
    let open: (BookRecord) -> Void
    let edit: (BookRecord) -> Void
    let cover: (BookRecord) -> Void
    let regenerate: (BookRecord) -> Void
    let delete: (BookRecord, BookDeletionPlace) -> Void
    let deletion: (BookRecord, BookDeletionPlace) -> BookDeletionDialog

    @ViewBuilder func commands(_ book: BookRecord, verified: String?, at place: BookDeletionPlace,
                               spoken: Bool = false) -> some View {
        Button(spoken ? "打开" : "开始阅读") { open(book) }
        Button("编辑书籍信息") { edit(book) }
        Button("更换封面") { cover(book) }
        if ComicRegenerationApplier.offersRegeneration(book, verified: verified) {
            Button("从原 EPUB 重新生成") { regenerate(book) }
        }
        Button("删除", role: .destructive) { delete(book, place) }
    }
}

#if DEBUG
/// No Observation or SwiftUI state. Counting must not invalidate the tree.
/// Bound the interval by recognizer contact and the end of inertial motion,
/// before a queued change of book thickness is allowed to update the model.
@MainActor private enum ShelfRenderProbe {
    static let enabled = ProcessInfo.processInfo.arguments.contains("--jerreader-check-viewport")
    private static var row = 0
    private static var viewport = 0
    private static var start: (Int, Int)?
    private(set) static var report = ""
    static func record(_ count: Int, outer: Bool) {
        guard enabled, count == 300 else { return }
        if outer { row += 1 } else { viewport += 1 }
    }
    static func begin(_ count: Int) {
        guard enabled, count == 300 else { return }
        start = (row, viewport)
        report = ""
    }
    static func finish(_ count: Int) {
        guard count == 300, let start else { return }
        report = "rows:\(start.0):\(row):viewport:\(start.1):\(viewport)"
        self.start = nil
    }
}
#endif

struct HomeShelfRow: View {
    let kind: LibraryShelfKind
    let books: [BookRecord]
    let height: CGFloat
    let enlarged: Bool
    let desk: UUID?
    let reveal: UUID?
    @Binding var position: CGFloat
    let transfer: HomeTransfer
    let choose: (BookRecord, ShelfOrigin) -> Void
    let open: (BookRecord) -> Void
    let menu: HomeBookActions
    let showAll: () -> Void
    let add: () -> Void
    @State private var art: [UUID: SpineArt] = [:]

    var body: some View {
        #if DEBUG
        let _ = ShelfRenderProbe.record(books.count, outer: true)
        #endif
        let inputs = books.map { ShelfInput(id: $0.id, source: SpineCache.Source($0)) }
        let slots = ShelfSlot.line(books, height: height, covers: enlarged || books.count < 8, art: art)
        return ShelfViewport(kind: kind, books: books, height: height, enlarged: enlarged,
                             desk: desk, reveal: reveal, position: $position, transfer: transfer,
                             choose: choose, open: open, menu: menu, showAll: showAll, add: add,
                             inputs: inputs, slots: slots, ends: slots.map(\.end),
                             active: inputs.firstIndex { $0.id == desk } ?? -2, art: $art)
    }
}

private struct ShelfInput: Equatable {
    let id: UUID
    let source: SpineCache.Source
}

/// The scroll binding is read only here. Moving the viewport never walks the
/// model array, and visible bounds are two binary searches over prepared ends.
private struct ShelfViewport: View {
    let kind: LibraryShelfKind
    let books: [BookRecord]
    let height: CGFloat
    let enlarged: Bool
    let desk: UUID?
    let reveal: UUID?
    @Binding var position: CGFloat
    let transfer: HomeTransfer
    let choose: (BookRecord, ShelfOrigin) -> Void
    let open: (BookRecord) -> Void
    let menu: HomeBookActions
    let showAll: () -> Void
    let add: () -> Void
    let inputs: [ShelfInput]
    let slots: [ShelfSlot]
    let ends: [CGFloat]
    let active: Int
    @Binding var art: [UUID: SpineArt]
    @State private var menuID: UUID?
    @State private var verified: [UUID: String] = [:]
    @Environment(\.storeReducedMotion) private var reduced
    @State private var pending: [UUID: SpineArt] = [:]
    @State private var viewport: CGFloat = 0
    @State private var moving = false
    @State private var glide = ShelfGlide()
    @State private var raised: Int?
    @State private var hover: UUID?
    @State private var tilt = 0.0
    @State private var flash = false
    var appearance = StoreAppearance()
    private var covers: Bool { enlarged || books.count < 8 }
    @ScaledMetric(relativeTo: .caption) private var captionLine: CGFloat = 18
    private var titleSpace: CGFloat { enlarged ? ceil(captionLine) * 2 + 6 : 0 }

    @ViewBuilder private var importCardFill: some View {
        if appearance.dark {
            let p = appearance.palette
            let shape = RoundedRectangle(cornerRadius: p.radii.shelfLabel, style: .continuous)
            shape.fill(p.homePaper.storeColor)
                .overlay { shape.strokeBorder(p.separator.storeColor, lineWidth: 1) }
        } else {
            StorePanel(kind: .label)
        }
    }

    var body: some View {
        #if DEBUG
        let _ = ShelfRenderProbe.record(books.count, outer: false)
        #endif
        let floor = 34 + height
        ZStack(alignment: .topLeading) {
            StoreShelf().overlay { if flash { appearance.palette.ribbon.storeColor.opacity(0.32) } }
                .offset(y: floor + titleSpace)
            if books.isEmpty || (books.count == 1 && books.first?.id == desk) {
                Button(action: add) {
                    VStack(spacing: 8) {
                        Image(systemName: "plus.circle").font(.title2)
                        Text(kind.importTitle).font(.caption)
                    }.frame(width: 94, height: height * 0.84)
                        // Dark: the label board stays pale in most themes, so the card is dark paper.
                        // Light: the board can be dark (清水展厅), so the words take the board's own colour.
                        .foregroundStyle((appearance.dark ? appearance.palette.paperText : appearance.palette.shelfLabelText).storeColor)
                        .background { importCardFill }
                }.buttonStyle(.plain).padding(.leading, 22).padding(.top, 34 + height * 0.16)
            } else {
                GeometryReader { g in
                    let w = g.size.width
                    let end = slots.last?.end ?? 0
                    let left = min(0, w - 44 - end)
                    let x = 22 + (moving ? position : min(0, max(left, position)))
                    let origin = g.frame(in: .named("home")).origin
                    let parked = slots.indices.contains(active) ? slots[active] : nil
                    let rect = parked.map { s in
                        CGRect(x: origin.x + s.x + x, y: origin.y + floor - s.height, width: s.width, height: s.height)
                    } ?? .zero
                    ZStack(alignment: .topLeading) {
                        ForEach(visibleRange(ends: ends, x: x, width: w), id: \.self) { i in
                            let s = slots[i]
                            if s.x + x < w * 1.5 && s.end + x > -w * 0.5 {
                                // Keep the gap as a focusable slot even when its artwork is absent.
                                Color.clear.frame(width: s.width, height: s.height)
                                    .overlay { item(s, index: i, active: active, last: i == slots.count - 1) }
                                    .contentShape(Rectangle())
                                    .task(id: s.book.localFileName, priority: .utility) {
                                        guard ComicRegenerationApplier.canRegenerate(s.book) else { return }
                                        let result = await ComicRegenerationApplier.verifiedCopy(s.book)
                                        if !Task.isCancelled { verified[s.id] = result }
                                    }
                                    .background { Color.clear.modifier(menu.deletion(s.book, .shelf)) }
                                    .confirmationDialog(s.book.title, isPresented: Binding(
                                        get: { menuID == s.id },
                                        set: { if !$0 && menuID == s.id { menuID = nil } }),
                                        titleVisibility: .visible) { menu.commands(s.book, verified: verified[s.id], at: .shelf) }
                                    .accessibilityElement(children: .ignore)
                                    .accessibilityLabel("\(s.book.title)，\(s.book.readingLabel)")
                                    .accessibilityValue(i == active ? "已放到桌上" : "")
                                    .accessibilityAddTraits(.isButton)
                                    .accessibilityActivationPoint(.center)
                                    .accessibilityIdentifier("home-book-" + s.id.uuidString)
                                    .accessibilityAction {
                                        select(s, x: x, y: floor, origin: origin)
                                    }
                                    .accessibilityActions {
                                        menu.commands(s.book, verified: verified[s.id], at: .shelf, spoken: true)
                                    }
                                    .position(x: x + s.center, y: floor - s.height / 2)
                            }
                        }
                    }.frame(width: w, height: floor + titleSpace, alignment: .topLeading)
                    .contentShape(Rectangle())
                    .gesture(ShelfRecognizerBridge(desk: active, position: x,
                        size: CGSize(width: w, height: floor + titleSpace), ends: ends,
                        beginDrag: {
                            #if DEBUG
                            ShelfRenderProbe.begin(books.count)
                            #endif
                            transfer.pending = nil
                            moving = true
                            let caught = glide.stop()
                            if caught { setTilt(0) }
                            return caught
                        }, coast: { speed in
                            settle(speed, lower: left)
                        }) { lifted, delta, action in
                        if raised != lifted && lifted != nil { UISelectionFeedbackGenerator().selectionChanged() }
                        raised = lifted
                        if delta != 0 {
                            let outside = position > 0 && delta > 0 || position < left && delta < 0
                            let amount = outside ? delta * 0.3 : delta
                            position = min(72, max(left - 72, position + amount))
                            setTilt(-Double(amount) * 0.32)
                        }
                        if let action {
                            guard action != "scroll" else { return }
                            if position < left || position > 0 { settle(0, lower: left) }
                            else { moving = false; setTilt(0) }
                            guard let i = Int(action.split(separator: ":").last ?? ""), slots.indices.contains(i) else { return }
                            if action.hasPrefix("menu") { menuID = slots[i].id }
                            else { select(slots[i], x: x, y: floor, origin: origin) }
                        }
                    })
                    .onChange(of: rect, initial: true) { _, value in
                        if let parked, value.maxX > origin.x, value.minX < origin.x + w {
                            transfer.parked[kind] = ShelfOrigin(slot: parked, center: CGPoint(x: value.midX, y: value.midY))
                        } else { transfer.parked[kind] = nil }
                    }
                    .onChange(of: parked?.id) { _, _ in
                        if let parked, rect.maxX > origin.x, rect.minX < origin.x + w {
                            transfer.parked[kind] = ShelfOrigin(slot: parked, center: CGPoint(x: rect.midX, y: rect.midY))
                        } else { transfer.parked[kind] = nil }
                    }
                    .onDisappear { transfer.parked[kind] = nil }
                    .task(id: transfer.pending) {
                        guard let id = transfer.pending, let s = slots.first(where: { $0.id == id }) else { return }
                        glide.stop()
                        moving = false
                        setTilt(0)
                        var offset = min(0, max(left, position))
                        if s.x + x < 0 || s.end + x > w {
                            offset = min(0, max(left, w / 2 - s.center - 22))
                            withAnimation(reduced ? nil : .easeOut(duration: 0.22)) { position = offset }
                            if !reduced { try? await Task.sleep(for: .milliseconds(220)) }
                        }
                        guard !Task.isCancelled, transfer.pending == id else { return }
                        select(s, x: 22 + offset, y: floor, origin: origin)
                    }
                    .accessibilityScrollAction { edge in
                        glide.stop()
                        moving = false
                        setTilt(0)
                        let dx = edge == .trailing ? -w * 0.8 : w * 0.8
                        position = min(0, max(left, position + dx))
                    }
                    .task(id: reveal) {
                        guard let reveal, let s = slots.first(where: { $0.id == reveal }) else { return }
                        glide.stop()
                        moving = false
                        setTilt(0)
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
                #if DEBUG
                .accessibilityValue(Text(books.count == 300 ? ShelfRenderProbe.report : ""))
                #endif
                .padding(.leading, 22).offset(y: floor + titleSpace - 5)
        }.frame(height: height + 64 + titleSpace, alignment: .topLeading)
        .opacity(reduced ? 1 : 1 - min(1, Double(transfer.push)) * 0.64)
        .scaleEffect(reduced ? 1 : 1 - min(1, transfer.push) * 0.08)
        .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width in
            viewport = width
            glide.stop()
            moving = false
            setTilt(0)
            flush()
        }
        .onChange(of: moving) { _, busy in if !busy { flush() } }
        .onChange(of: position) { _, _ in if !moving && !pending.isEmpty { flush() } }
        .onDisappear { glide.stop(); moving = false; tilt = 0 }
        .task(id: inputs) {
            let ids = Set(inputs.map(\.id))
            if !art.keys.allSatisfy(ids.contains) { art = art.filter { ids.contains($0.key) } }
            pending = [:]
            var batch: [UUID: SpineArt] = [:]
            for (offset, input) in inputs.enumerated() {
                guard !Task.isCancelled else { return }
                batch[input.id] = await SpineCache.shared.art(input.source)
                if (offset == 7 || batch.count == 48) && !Task.isCancelled {
                    if offset == 7 && !moving { art.merge(batch) { _, new in new } }
                    else { pending.merge(batch) { _, new in new }; flush() }
                    batch.removeAll(keepingCapacity: true)
                }
            }
            if !Task.isCancelled {
                if books.count < 8 && !moving { art.merge(batch) { _, new in new } }
                else { pending.merge(batch) { _, new in new }; flush() }
            }
        }
    }

    private func visibleRange(ends: [CGFloat], x: CGFloat, width: CGFloat) -> Range<Int> {
        func first(after edge: CGFloat) -> Int {
            var low = 0, high = ends.count
            while low < high {
                let mid = (low + high) / 2
                if ends[mid] + x <= edge { low = mid + 1 } else { high = mid }
            }
            return low
        }
        return first(after: -0.5 * width)..<min(ends.count, first(after: 1.5 * width) + 1)
    }

    // A late batch before the viewport changes the scrollable width. Keep
    // the leading visible book fixed, including the part already clipped.
    private func flush() {
        guard !moving, viewport > 0, !pending.isEmpty else { return }
        let old = ShelfSlot.line(books, height: height, covers: covers, art: art)
        let shift = max(min(0, viewport - 44 - (old.last?.end ?? 0)), min(0, position))
        let anchor = old.firstIndex { $0.end + shift + 22 > 0 }
        let visible = old.filter { $0.end + shift + 22 > 0 && $0.x + shift + 22 < viewport }
        let held = Set(visible.map(\.id))
        let ready = pending.filter { !held.contains($0.key) }
        guard !ready.isEmpty else { return }
        pending = pending.filter { held.contains($0.key) }
        art.merge(ready) { _, new in new }
        if let anchor {
            let line = ShelfSlot.line(books, height: height, covers: covers, art: art)
            position = min(0, max(viewport - 44 - (line.last?.end ?? 0), shift + old[anchor].x - line[anchor].x))
        }
    }

    private func setTilt(_ amount: Double) {
        if reduced || enlarged { tilt = 0; return }
        withAnimation(.interpolatingSpring(stiffness: 150, damping: 13.5)) {
            tilt = min(5, max(-5, amount))
        }
    }

    private func settle(_ velocity: CGFloat, lower: CGFloat) {
        moving = true
        glide.start(position, speed: lower < 0 ? velocity : 0, lower: lower) { x, speed, done in
            position = x
            setTilt(done ? 0 : -Double(speed) / 190)
            if done {
                #if DEBUG
                ShelfRenderProbe.finish(books.count)
                #endif
                moving = false
            }
        }
    }

    private func select(_ slot: ShelfSlot, x: CGFloat, y: CGFloat, origin: CGPoint) {
        if slot.id == desk { open(slot.book) }
        else {
            choose(slot.book, ShelfOrigin(slot: slot, center: CGPoint(
                x: origin.x + x + slot.center, y: origin.y + y - slot.height / 2)))
        }
    }

    private func item(_ s: ShelfSlot, index: Int, active: Int, last: Bool) -> some View {
        let lift: CGFloat = raised.map { 15 * cos(CGFloat(min(4, abs(index - $0))) * .pi / 8) } ?? 0
        let angle: Double = reduced || s.face || enlarged ? 0 : tilt * (0.85 + Double(index * 7 % 13) * 0.025) + (index == active + 1 ? -6 : last ? 5 : 0)
        let progress = s.book.lastReadProgress
        return BookBinding(slot: s, angle: s.face ? .pi / 2 : 0)
            .overlay(alignment: .bottom) {
                if !enlarged, s.book.lastOpenedAt != nil, progress < 0.995 {
                    let length = 6 + 12 * CGFloat(max(0, progress))
                    appearance.palette.ribbon.storeColor.frame(width: 6, height: length)
                        .offset(y: length - 1)
                }
            }
            .overlay(alignment: .top) {
                if enlarged {
                    Text(s.book.title).font(.caption).lineLimit(2)
                        .frame(width: s.width, height: titleSpace, alignment: .top).offset(y: s.height)
                }
            }
            .opacity(index == active || transfer.hidden == s.id ? 0 : 1)
            .rotationEffect(.degrees(angle), anchor: .bottom)
            .offset(y: -(hover == s.id ? 6 : lift))
            .animation(reduced ? nil : .easeOut(duration: 0.16), value: raised)
            .onHover { inside in hover = inside ? s.id : nil }
    }
}

// The recognizer still arbitrates all shelf contacts. This driver is alive
// only between release and rest, using the system scroll decay per ms.
@MainActor
private final class ShelfGlide: NSObject {
    private var link: CADisplayLink?
    private var update: ((CGFloat, CGFloat, Bool) -> Void)?
    private var velocity: CGFloat = 0
    private var lower: CGFloat = 0
    private var offset: CGFloat = 0
    private var time: CFTimeInterval = 0
    @discardableResult func stop() -> Bool {
        let running = link != nil
        link?.invalidate()
        link = nil
        update = nil
        return running
    }
    func start(_ x: CGFloat, speed: CGFloat, lower: CGFloat,
               update: @escaping (CGFloat, CGFloat, Bool) -> Void) {
        stop()
        self.offset = x
        self.lower = lower
        self.velocity = min(6500, max(-6500, speed))
        self.update = update
        time = CACurrentMediaTime()
        let link = CADisplayLink(target: self, selector: #selector(step))
        link.preferredFrameRateRange = CAFrameRateRange(minimum: 30, maximum: 120, preferred: 120)
        link.add(to: .main, forMode: .common)
        self.link = link
    }
    @objc private func step(_ sender: CADisplayLink) {
        var remaining = CGFloat(max(0, min(0.06, sender.targetTimestamp - time)))
        time = sender.targetTimestamp
        let rate = UIScrollView.DecelerationRate.normal.rawValue
        while remaining > 0 {
            let dt = min(remaining, CGFloat(1) / 120)
            remaining -= dt
            let edge = min(0, max(lower, offset))
            if offset != edge {
                velocity += ((edge - offset) * 340 - velocity * 34) * dt
                velocity = min(1400, max(-1400, velocity))
                let before = offset - edge
                offset += velocity * dt
                if (offset - edge) * before <= 0 {
                    offset = edge
                    velocity = 0
                }
            } else {
                velocity *= pow(rate, dt * 1000)
                offset += velocity * dt
            }
        }
        let bounded = min(0, max(lower, offset))
        let done = abs(velocity) < 5 && abs(bounded - offset) < 0.5
        update?(done ? bounded : offset, velocity, done)
        if done { stop() }
    }
}
