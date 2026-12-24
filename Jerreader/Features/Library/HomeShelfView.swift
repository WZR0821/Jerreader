import SwiftData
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
    let neighbor: (Int) -> BookRecord?
    @Environment(\.storeReducedMotion) private var reduced
    @State private var transfer = HomeTransfer()
    @State private var destination = CGRect.zero
    @ViewBuilder let actions: () -> Actions

    @Environment(\.dynamicTypeSize) private var type
    @State private var bookScroll: CGFloat = 0
    @State private var comicScroll: CGFloat = 0
    @State private var compactKind: LibraryShelfKind = .books
    var appearance = StoreAppearance()

    var body: some View {
        Group {
            if appearance.plain { plainHome } else { shelves }
        }
        .toolbar(.hidden, for: .navigationBar)
        .toolbarColorScheme(appearance.palette.sign == .inlay ? .dark : nil, for: .navigationBar)
        .onChange(of: reveal) { _, id in
            guard let id else { return }
            compactKind = comics.contains(where: { $0.id == id }) ? .comics : .books
        }
    }

    private var shelves: some View {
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
                heading(pad: pad, top: top, clearOfWindowControls: top >= 60 || geo.frame(in: .global).minX >= 64)
                    .frame(height: header)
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
            .overlay(alignment: .topLeading) {
                if let trip = transfer.trip, !destination.isEmpty {
                    TransferOverlay(trip: trip, destination: destination, rtl: book?.homeLayout.rightToLeft ?? false)
                }
            }
            .coordinateSpace(name: "home")
            .onChange(of: geo.size) { _, _ in transfer.finish() }
            .onChange(of: reduced) { _, _ in transfer.finish() }
            .onDisappear { transfer.finish() }
            .storeTopTabScheme(pad && appearance.palette.sign == .inlay)
            .foregroundStyle(appearance.palette.text.storeColor)
            .background(JerreaderCanvasBackground(home: true))
        }
    }

    // MARK: 原生 (3.0.0)

    /// One card for the book on the desk and a row of covers per section. No
    /// spines, desk, ribbon or pull gestures; covers open the book directly.
    private var plainHome: some View {
        GeometryReader { geo in
            let w = geo.size.width
            let top = max(0, geo.frame(in: .global).minY)
            let pad = w >= 600 && !(w > geo.size.height && geo.size.height < 540)
            VStack(spacing: 0) {
                heading(pad: pad, top: top, clearOfWindowControls: top >= 60 || geo.frame(in: .global).minX >= 64)
                    .frame(height: pad ? 66 : 61)
                ScrollView {
                    VStack(alignment: .leading, spacing: 22) {
                        if let book {
                            HomeContinueCard(book: book, revision: revision, menu: menu)
                        } else if !loading {
                            HomeEmptyCard(add: { add(nil) }, restore: restore)
                        }
                        ForEach(LibraryShelfKind.allCases) { kind in
                            HomeCoverRow(kind: kind, books: kind == .books ? novels : comics, reveal: reveal,
                                         menu: menu, showAll: { showAll(kind) }, add: { add(kind) })
                        }
                    }
                    .padding(.top, 14)
                    .padding(.bottom, pad ? 25 : 108)
                    .frame(width: w, alignment: .leading)
                }
            }
            .frame(width: w, height: geo.size.height, alignment: .top)
            .foregroundStyle(appearance.palette.text.storeColor)
            .background(JerreaderCanvasBackground(home: true))
        }
    }

    private func heading(pad: Bool, top: CGFloat, clearOfWindowControls: Bool) -> some View {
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
                        let shape = RoundedRectangle(cornerRadius: p.radii.topCapsule, style: .continuous)
                        shape.fill(p.homePaper.storeColor)
                            .overlay {
                                shape.strokeBorder((appearance.plain ? p.separator : p.edge).storeColor,
                                                   lineWidth: appearance.plain ? 0.5 : 1)
                            }
                    }
            }.padding(.leading, pad ? (clearOfWindowControls ? 22 : 64) : 20).padding(.trailing, 18).padding(.bottom, 8)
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
                     transfer: transfer, choose: { volume, source in
                         transfer.start(at: source, replacing: book?.id, reduce: reduced)
                         choose(volume, source)
                     }, open: enter, menu: menu, showAll: { showAll(kind) }, add: { add(kind) })
    }

    private func enter(_ volume: BookRecord) {
        transfer.finish()
        open(volume)
    }

    private func turn(_ step: Int) {
        guard let next = neighbor(step), next.id != book?.id else { return }
        compactKind = next.format == .comic ? .comics : .books
        transfer.pending = next.id
    }

    private func desk(page: CGFloat, visible: CGFloat, pad: Bool) -> some View {
        HomeDeskView(book: book, loading: loading, page: page, visible: visible, pad: pad,
                     namespace: namespace, transfer: transfer, destination: $destination, open: { if let book { enter(book) } }, menu: menu, revision: revision,
                     add: { add(nil) }, restore: restore, swap: turn)
    }
}

/// A cover that opens its book on a tap and shows the home menu on a long press.
private struct HomePlainCover: View {
    let book: BookRecord
    let width: CGFloat
    let height: CGFloat
    let label: String
    let identifier: String
    let menu: HomeBookActions
    @State private var verified: String?

    var body: some View {
        // Without a transition source: 原生 does not zoom the cover into the reader.
        Button { menu.open(book) } label: {
            LibraryBookCoverView(book: book)
                .frame(width: width, height: height)
                .jerreaderBookCover(cornerRadius: JerreaderRadius.cover, elevated: false)
        }
        .buttonStyle(JerreaderPressButtonStyle())
        .contextMenu { menu.commands(book, verified: verified) }
        .accessibilityLabel(label)
        .accessibilityIdentifier(identifier)
        .task(id: book.localFileName, priority: .utility) {
            guard ComicRegenerationApplier.canRegenerate(book) else { return }
            let result = await ComicRegenerationApplier.verifiedCopy(book)
            if !Task.isCancelled { verified = result }
        }
    }
}

/// 接着读: the same book, sentence and progress the desk shows.
private struct HomeContinueCard: View {
    let book: BookRecord
    let revision: UInt64
    let menu: HomeBookActions
    @Environment(\.modelContext) private var context
    @AppStorage("learning.disableHistory") private var hidden = false
    @State private var line: ReadSentenceRecord?
    var appearance = StoreAppearance()

    private var sentence: String? {
        guard !hidden, book.lastOpenedAt != nil, line?.bookID == book.id else { return nil }
        return line?.sourceText
    }

    var body: some View {
        let p = appearance.palette
        let progress = book.lastOpenedAt == nil ? 0 : min(1, max(0, book.lastReadProgress))
        HStack(alignment: .top, spacing: 16) {
            HomePlainCover(book: book, width: 92, height: 132, label: book.homeVolume.button,
                           identifier: "home-primary", menu: menu)
            VStack(alignment: .leading, spacing: 0) {
                Text(book.title).font(.system(size: 18, weight: .semibold)).lineLimit(2)
                    .accessibilityIdentifier("home-title")
                Text(book.homeChapter ?? book.author).font(.system(size: 14)).lineLimit(1)
                    .foregroundStyle(p.secondaryText.storeColor).padding(.top, 2)
                if let sentence {
                    Text(sentence).font(.system(size: 14, design: .serif)).lineSpacing(5).lineLimit(2)
                        .padding(.top, 6).accessibilityIdentifier("home-quote")
                }
                Spacer(minLength: 8)
                if book.lastOpenedAt == nil || book.homeVolume.finished {
                    Text(book.lastOpenedAt == nil ? "还没开始" : "已读完")
                        .font(.system(size: 13)).foregroundStyle(p.secondaryText.storeColor)
                } else {
                    HStack(spacing: 10) {
                        JerreaderProgressBar(progress: progress, tint: p.accent.storeColor, track: p.label[0].storeColor)
                        Text("\(Int((progress * 100).rounded()))%").font(.system(size: 13).monospacedDigit())
                            .foregroundStyle(p.secondaryText.storeColor)
                    }
                }
            }
            .frame(maxWidth: .infinity, minHeight: 132, alignment: .topLeading)
            .contentShape(Rectangle())
            .onTapGesture { menu.open(book) }
        }
        .padding(14)
        .background(StorePanel(kind: .hero))
        .padding(.horizontal, 20)
        .task(id: "\(book.id.uuidString)-\(book.lastOpenedAt?.timeIntervalSince1970 ?? 0)-\(hidden)-\(revision)") {
            line = nil
            guard !hidden, book.lastOpenedAt != nil else { return }
            line = latestHomeLine(for: book.id, in: context)
        }
    }
}

private struct HomeEmptyCard: View {
    let add: () -> Void
    let restore: () -> Void
    var appearance = StoreAppearance()

    var body: some View {
        let p = appearance.palette
        VStack(alignment: .leading, spacing: 8) {
            Text("把第一本书放进来").font(.system(size: 18, weight: .semibold))
            Text("EPUB、PDF、TXT、DOCX、漫画").font(.system(size: 14))
            Text("本机保存，不会上传").font(.system(size: 14)).foregroundStyle(p.secondaryText.storeColor)
            Button(action: add) {
                Text("导入书籍").font(.system(size: 17, weight: .semibold)).foregroundStyle(p.buttonText.storeColor)
                    .frame(maxWidth: .infinity, minHeight: 46).background(StoreButtonFill())
            }.buttonStyle(JerreaderPressButtonStyle()).accessibilityIdentifier("home-primary").padding(.top, 8)
            Button("从备份恢复", action: restore).buttonStyle(.plain).font(.system(size: 15))
                .foregroundStyle(p.accent.storeColor).frame(maxWidth: .infinity, minHeight: 44)
                .accessibilityIdentifier("library-restore-backup")
                .accessibilityValue("装过 Jerreader 的话，选择以前的备份文件夹即可恢复书架、进度和备份计划。")
        }
        .padding(18)
        .background(StorePanel(kind: .hero))
        .padding(.horizontal, 20)
    }
}

/// One section: its count, 全部, and every cover in a sideways row.
private struct HomeCoverRow: View {
    let kind: LibraryShelfKind
    let books: [BookRecord]
    let reveal: UUID?
    let menu: HomeBookActions
    let showAll: () -> Void
    let add: () -> Void
    var appearance = StoreAppearance()

    var body: some View {
        let p = appearance.palette
        VStack(alignment: .leading, spacing: 10) {
            HStack(alignment: .firstTextBaseline, spacing: 6) {
                Text(kind.title).font(.system(size: 20, weight: .bold)).accessibilityAddTraits(.isHeader)
                Text("\(books.count)").font(.system(size: 15)).foregroundStyle(p.secondaryText.storeColor)
                Spacer()
                Button(action: showAll) {
                    Text("全部").font(.system(size: 15)).foregroundStyle(p.accent.storeColor)
                        .frame(minWidth: 44, minHeight: 32, alignment: .trailing).contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("\(kind.title)，\(books.count) 本")
                .accessibilityIdentifier(kind.allItemsTitle)
            }.padding(.horizontal, 20)
            if books.isEmpty {
                Button(action: add) {
                    VStack(spacing: 8) {
                        Image(systemName: "plus.circle").font(.title2)
                        Text(kind.importTitle).font(.caption)
                    }.frame(width: 112, height: 160).background(StorePanel())
                }.buttonStyle(.plain).padding(.horizontal, 20)
            } else {
                ScrollViewReader { proxy in
                    ScrollView(.horizontal, showsIndicators: false) {
                        LazyHStack(alignment: .top, spacing: 14) {
                            ForEach(books) { book in
                                VStack(alignment: .leading, spacing: 7) {
                                    HomePlainCover(book: book, width: 112, height: 160,
                                                   label: "\(book.title)，\(book.readingLabel)",
                                                   identifier: "home-book-" + book.id.uuidString, menu: menu)
                                    Text(book.title).font(.system(size: 13)).lineLimit(1)
                                        .accessibilityHidden(true)
                                }.frame(width: 112).id(book.id)
                            }
                        }.padding(.horizontal, 20)
                    }
                    // A new import scrolls into view, as on the shelf.
                    .task(id: reveal) {
                        guard let reveal, books.contains(where: { $0.id == reveal }) else { return }
                        proxy.scrollTo(reveal, anchor: .center)
                    }
                }
            }
        }
    }
}

/// Phase boundaries from A.5. Only the incoming and outgoing volumes can
/// own an overlay, even when a second selection interrupts a landing.
@MainActor @Observable
final class HomeTransfer {
    struct Trip {
        let start: Date
        let incoming: ShelfOrigin
        let returning: ShelfOrigin?
        let delay: Double
    }
    var trip: Trip?
    var hidden: UUID?
    var pending: UUID?
    var push: CGFloat = 0
    @ObservationIgnored var parked: [LibraryShelfKind: ShelfOrigin] = [:]
    @ObservationIgnored private var landing: Task<Void, Never>?

    func start(at source: ShelfOrigin, replacing id: UUID?, reduce: Bool) {
        let interrupted = trip != nil
        finish()
        guard !reduce else { return }
        let old = interrupted ? nil : parked.values.first { $0.slot.id == id }
        let flight = Trip(start: Date(), incoming: source, returning: old, delay: interrupted ? 20 : 110)
        hidden = old?.slot.id
        trip = flight
        landing = Task { @MainActor [weak self] in
            do {
                try await Task.sleep(for: .milliseconds(min(550, Int(flight.delay) + 460)))
                self?.hidden = nil
                if flight.delay > 90 { try await Task.sleep(for: .milliseconds(20)) }
                UIImpactFeedbackGenerator(style: .light).impactOccurred()
                try await Task.sleep(for: .milliseconds(930))
                self?.trip = nil
            } catch {}
        }
    }

    func finish() {
        landing?.cancel()
        landing = nil
        trip = nil
        hidden = nil
        pending = nil
        push = 0
    }
}

struct ExchangeClock {
    let trip: HomeTransfer.Trip
    let ms: Double
    init(_ trip: HomeTransfer.Trip, _ now: Date) {
        self.trip = trip
        ms = max(0, now.timeIntervalSince(trip.start) * 1000)
    }
    func curve(_ start: Double, _ duration: Double, _ a: Double, _ b: Double, _ c: Double, _ d: Double) -> CGFloat {
        let x = max(0, min(1, (ms - start) / duration))
        if x == 0 || x == 1 { return x }
        func bezier(_ t: Double, _ p: Double, _ q: Double) -> Double {
            3 * (1 - t) * (1 - t) * t * p + 3 * (1 - t) * t * t * q + t * t * t
        }
        var lo = 0.0, hi = 1.0
        for _ in 0..<12 {
            let t = (lo + hi) / 2
            if bezier(t, a, c) < x { lo = t } else { hi = t }
        }
        return bezier((lo + hi) / 2, b, d)
    }
    var takeoff: CGFloat { curve(trip.delay, 92, 0.32, 0.72, 0, 1) }
    var travel: CGFloat { curve(trip.delay + 92, 368, 0.32, 0.72, 0, 1) }
    var unfold: CGFloat { curve(trip.delay + 460, 480, 0.22, 1, 0.36, 1) }
    var close: CGFloat { curve(0, 210, 0.45, 0, 0.8, 0.7) }
    var withdraw: CGFloat { curve(210, 340, 0.32, 0.72, 0, 1) }
    var sweep: CGFloat { curve(trip.delay + 650, 560, 0.4, 0, 0.4, 1) }
    var translation: CGFloat { curve(trip.delay + 1010, 320, 0.22, 1, 0.36, 1) }
}

private struct TransferOverlay: View {
    let trip: HomeTransfer.Trip
    let destination: CGRect
    let rtl: Bool
    var appearance = StoreAppearance()

    var body: some View {
        TimelineView(.animation) { clock in
            let f = ExchangeClock(trip, clock.date)
            ZStack(alignment: .topLeading) {
                if let old = trip.returning {
                    if f.ms < 550 {
                        binding(old, amount: 1 - f.withdraw, lift: 0,
                                unfold: 1 - f.close, rtl: old.slot.book.homeLayout.rightToLeft)
                    }
                    glow(old, elapsed: f.ms - 260)
                }
                glow(trip.incoming, elapsed: f.ms)
                if f.unfold < 1 {
                    binding(trip.incoming, amount: f.travel, lift: f.takeoff, unfold: f.unfold, rtl: rtl)
                }
                if f.sweep > 0 && f.sweep < 1 {
                    let length = destination.width / 2
                    LinearGradient(colors: [.clear, .white.opacity(0.38), .clear], startPoint: .leading, endPoint: .trailing)
                        .frame(width: length * 0.48, height: destination.height)
                        .offset(x: length * (f.sweep - 0.5) * (rtl ? -1.5 : 1.5))
                        .frame(width: length, height: destination.height).clipped()
                        .position(x: destination.midX + (rtl ? 1 : -1) * length / 2, y: destination.midY)
                }
            }.frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        }.allowsHitTesting(false).accessibilityHidden(true)
    }

    private func binding(_ origin: ShelfOrigin, amount: CGFloat, lift: CGFloat,
                         unfold: CGFloat, rtl: Bool) -> some View {
        let slot = origin.slot
        let face = slot.height * 0.705
        let turn = slot.face ? 1 : min(1, amount * 1.35)
        let scale = 1 + (destination.width / 2 / face - 1) * amount
        let side: CGFloat = rtl ? -1 : 1
        let target = destination.midX + side * destination.width / 4
        return BookBinding(slot: slot, angle: Double(turn) * Double.pi / 2)
            .scaleEffect(scale)
            .frame(width: face * scale, height: slot.height * scale)
            .rotation3DEffect(.degrees(-Double(side) * 178 * Double(unfold)), axis: (x: 0, y: 1, z: 0),
                              anchor: rtl ? .trailing : .leading, perspective: 0.38)
            .opacity(max(0, min(1, (0.65 - Double(unfold)) * 6)))
            .position(x: origin.center.x + (target - origin.center.x) * amount,
                      y: origin.center.y + (destination.midY - origin.center.y) * amount - 22 * lift * (1 - amount))
    }

    @ViewBuilder private func glow(_ origin: ShelfOrigin, elapsed: Double) -> some View {
        if elapsed >= 0 && elapsed < 760 {
            LinearGradient(colors: [.clear, appearance.palette.ribbon.storeColor, .clear],
                           startPoint: .leading, endPoint: .trailing)
                .opacity(0.62 * sin(elapsed * .pi / 760)).frame(width: 132, height: 6)
                .position(x: origin.center.x, y: origin.center.y + origin.slot.height / 2 + 2)
        }
    }
}
