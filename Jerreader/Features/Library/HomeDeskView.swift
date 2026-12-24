import SwiftData
import SwiftUI

extension BookRecord {
    var homeVolume: HomeDesk.Volume {
        HomeDesk.Volume(id: id.uuidString, opened: Int64((lastOpenedAt?.timeIntervalSince1970 ?? 0) * 1000),
                        progress: lastReadProgress, imported: Int64(importedAt.timeIntervalSince1970 * 1000))
    }

    @MainActor var homeLayout: ReaderPublicationLayout {
        let japanese = language?.lowercased().hasPrefix("ja") == true
        if format == .comic {
            let reading = ComicBookStateStore.shared.state(for: id).directionOverride
                ?? ComicReadingDirection(rawValue: readerDetectedPublicationLayout)
                ?? ComicReadingDirection.fallback(language: language)
            return reading == .rightToLeft ? .verticalRTL : .horizontalLTR
        }
        if readerTextOrientation == ReaderTextOrientationChoice.horizontal.rawValue { return .horizontalLTR }
        return ReaderPublicationLayout(rawValue: readerDetectedPublicationLayout)
            ?? (japanese ? .verticalRTL : .horizontalLTR)
    }

    var homeChapter: String? {
        guard let value = lastReadLocatorJSON, let data = value.data(using: .utf8),
              let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else { return nil }
        return json["title"] as? String
    }

    var homeEstimate: String? {
        guard format != .pdf,
              let end = UserDefaults.standard.object(forKey: ChapterTimeEstimatePolicy.chapterEndKey(bookID: id))
                as? Double else { return nil }
        return ChapterTimeEstimatePolicy.text(readingSeconds: totalReadingSeconds,
                                              progression: lastReadProgress, chapterEnd: end)
    }
}

struct HomeDeskView: View {
    let book: BookRecord?
    let loading: Bool
    let page: CGFloat
    let visible: CGFloat
    let pad: Bool
    let namespace: Namespace.ID
    let transfer: HomeTransfer
    @Binding var destination: CGRect
    @State private var across: CGFloat = 0
    @State private var pagesShown = true
    @State private var reducedOpacity = 1.0
    @State private var tagShown = true
    let open: () -> Void
    let menu: HomeBookActions
    let revision: UInt64
    @State private var menuPage: Bool?
    @State private var verified: String?
    let add: () -> Void
    let restore: () -> Void
    let swap: (Int) -> Void

    @Environment(\.modelContext) private var context
    @Environment(\.storeReducedMotion) private var reduced
    @AppStorage("learning.disableHistory") private var hidden = false
    @State private var line: ReadSentenceRecord?
    @State private var crop: UIImage?
    @State private var filled = 0.0
    var appearance = StoreAppearance()
    private var p: StorePalette { appearance.palette }
    private var layout: ReaderPublicationLayout { book?.homeLayout ?? .horizontalLTR }
    private var rtl: Bool { layout.rightToLeft }
    private var entry: ReadSentenceRecord? {
        guard !hidden, let book, book.lastOpenedAt != nil, line?.bookID == book.id else { return nil }
        return line
    }
    private var progress: Double {
        guard let book, book.lastOpenedAt != nil else { return 0 }
        return min(1, max(0, book.lastReadProgress))
    }
    private var h: CGFloat { page * 1.42 }
    private var inset: CGFloat { pad ? 19 : 23 }

    var body: some View {
        ZStack(alignment: .top) {
            StoreDesk().ignoresSafeArea(.container, edges: [.trailing, .bottom])
            VStack(spacing: 0) {
                Capsule().fill(p.separator.storeColor)
                    .overlay(alignment: rtl ? .trailing : .leading) {
                        Capsule().fill(p.ribbon.storeColor).frame(width: 2 * page * filled)
                    }.frame(width: 2 * page, height: p.sign == .cutout ? 3 : 4)
                    .padding(.bottom, p.sign == .cutout ? 15 : 14)
                HStack(spacing: 0) {
                    leaf(left: true)
                    leaf(left: false)
                }
                .onGeometryChange(for: CGRect.self) { $0.frame(in: .named("home")) } action: { destination = $0 }
                .overlay(alignment: .top) {
                    if book?.lastOpenedAt != nil && progress < 0.995 {
                        DeskRibbon(progress: progress, pad: pad, visible: visible, ink: p.ribbon.storeColor, open: open)
                            .offset(x: rtl ? 7 : -7, y: -6)
                    }
                }
                .opacity(reduced ? reducedOpacity : (pagesShown ? 1 : 0.001))
                .scaleEffect(reduced ? 1 : 1 + 1.23 * transfer.push, anchor: .top)
                .offset(x: across, y: reduced ? 0 : -transfer.push * visible)
                .contentShape(Rectangle())
                .simultaneousGesture(pageDrag)
                .onChange(of: draggingPage) { _, active in
                    if !active && (across != 0 || transfer.push != 0) { resetPageDrag() }
                }
                .onChange(of: pagePhase) { _, phase in if phase != .active { resetPageDrag() } }
                .onDisappear { resetPageDrag() }
            }
        }
        .frame(maxWidth: .infinity, alignment: .top)
        .foregroundStyle(p.paperText.storeColor)
        .task(id: book?.localFileName, priority: .utility) {
            guard let book else { verified = nil; return }
            let result = await ComicRegenerationApplier.verifiedCopy(book)
            if !Task.isCancelled { verified = result }
        }
        .onChange(of: book?.id) { from, to in
            guard reduced, from != nil, to != nil else { return }
            reducedOpacity = 0.06
            withAnimation(.easeOut(duration: 0.18)) { reducedOpacity = 1 }
        }
        .task(id: transfer.trip?.start) {
            guard let trip = transfer.trip else { pagesShown = true; tagShown = true; return }
            pagesShown = false
            tagShown = false
            do {
                try await Task.sleep(for: .milliseconds(Int(trip.delay) + 445))
                withAnimation(.easeOut(duration: 0.19)) { pagesShown = true }
                try await Task.sleep(for: .milliseconds(565))
                withAnimation(.timingCurve(0.22, 1, 0.36, 1, duration: 0.32)) { tagShown = true }
            } catch {}
        }
        .onChange(of: progress, initial: true) { _, updated in
            withAnimation(reduced ? nil : .interpolatingSpring(stiffness: 224, damping: 25.1)) { filled = updated }
        }
        .task(id: "\(book?.id.uuidString ?? "")-\(book?.lastOpenedAt?.timeIntervalSince1970 ?? 0)-\(hidden)-\(revision)") {
            await fetchLine()
        }
    }

    @GestureState private var draggingPage = false
    @Environment(\.scenePhase) private var pagePhase

    private func resetPageDrag() {
        across = 0
        transfer.push = 0
    }

    private var pageDrag: some Gesture {
        DragGesture(minimumDistance: 10)
            .updating($draggingPage) { _, live, _ in live = true }
            .onChanged { value in
                guard book != nil else { return }
                let delta = value.translation
                if abs(delta.width) > abs(delta.height) {
                    across = reduced ? 0 : delta.width * 0.6
                    transfer.push = 0
                } else {
                    across = 0
                    transfer.push = min(1, max(0, -delta.height / max(1, h)))
                }
            }
            .onEnded { value in
                let delta = value.translation
                let horizontal = abs(delta.width) > abs(delta.height)
                let enter = !horizontal && (transfer.push > 0.15 || value.velocity.height < -650)
                withAnimation(reduced ? nil : .interpolatingSpring(stiffness: 439, damping: 31.4)) {
                    resetPageDrag()
                }
                if book != nil && enter { open() }
                else if horizontal && (abs(delta.width) > 87 || abs(value.velocity.width) > 650) {
                    swap(delta.width < 0 ? 1 : -1)
                }
            }
    }

    @ViewBuilder private func leaf(left: Bool) -> some View {
        let original = left != rtl
        let share = original ? progress : 1 - progress
        let layers = 2 + Int((5 * share).rounded())
        let edge: CGFloat = left ? -1 : 1
        ZStack(alignment: .top) {
            ForEach((1...layers).reversed(), id: \.self) { index in
                RoundedRectangle(cornerRadius: JerreaderRadius.leaf, style: .continuous)
                    .fill(p.pageEdges[(index - 1) % p.pageEdges.count].storeColor)
                    .offset(x: edge * 1.15 * CGFloat(index), y: CGFloat(index) * 1.15)
            }
            RoundedRectangle(cornerRadius: JerreaderRadius.leaf, style: .continuous).fill(p.homePaper.storeColor)
                .overlay {
                    LinearGradient(stops: [.init(color: .black.opacity(0.17), location: 0),
                        .init(color: .black.opacity(0.04), location: 0.035),
                        .init(color: .clear, location: 0.13)], startPoint: left ? .trailing : .leading,
                                   endPoint: left ? .leading : .trailing)
                }
            // Keep full-leaf hit testing separate from the spoken text frame.
            // A gesture on the parent extends its only accessible child to the whole leaf.
            Color.clear.contentShape(Rectangle())
                .onTapGesture { if book != nil { open() } else if original && !loading { add() } }
                .onLongPressGesture { if book != nil { menuPage = left } }
                .accessibilityHidden(true)
            if original {
                source.frame(width: page - 30, height: visible).padding(.top, inset)
                    .allowsHitTesting(false)
            } else {
                detail.frame(width: page - 30, height: visible, alignment: .top).padding(.top, inset)
            }
        }
        .frame(width: page, height: h)
        .accessibilityElement(children: .contain)
        .confirmationDialog(book?.title ?? "", isPresented: Binding(
            get: { menuPage == left }, set: { if !$0 && menuPage == left { menuPage = nil } }),
            titleVisibility: .visible, presenting: book) { item in
                menu.commands(item, verified: verified, at: .desk(left: left))
            }
        .background { if let book { Color.clear.modifier(menu.deletion(book, .desk(left: left))) } }
        .overlay(alignment: .bottom) {
            if let number = entry?.pageIndex {
                Text(String(number + (original ? 1 : 2))).font(.caption2).padding(12)
            }
        }
        .background {
            if original, let book {
                Color.clear.matchedTransitionSource(
                    id: LibraryCoverTransitionID(bookID: book.id, place: .continueReading), in: namespace)
            }
        }
    }

    @ViewBuilder private var source: some View {
        if let book {
            if let entry {
                let showImage = book.format == .comic && crop != nil
                VStack(spacing: 5) {
                    if showImage, let crop {
                        Image(uiImage: crop).resizable().scaledToFit().frame(height: visible * 0.46)
                    }
                    HomeQuotation(text: entry.sourceText, vertical: layout.verticalText && !showImage,
                                  pad: pad, highlight: p.highlight.storeColor, ink: p.paperText.storeColor)
                }
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(entry.sourceText)
                .accessibilityIdentifier("home-quote")
                .accessibilityAddTraits(.isButton)
                .accessibilityAction { open() }
                .accessibilityAction(named: "上一本") { swap(-1) }
                .accessibilityAction(named: "下一本") { swap(1) }
            } else {
                Text(book.title).font(.system(size: pad ? 25 : 18, design: .serif)).multilineTextAlignment(.center)
                    .lineLimit(5).minimumScaleFactor(0.8)
            }
        } else if !loading {
            Text("读到哪一句，这里就停在哪一句。").font(.system(size: pad ? 23 : 17, design: .serif))
                .multilineTextAlignment(.center).lineSpacing(6)
        }
    }

    @ViewBuilder private var detail: some View {
        if let book {
            VStack(alignment: .leading, spacing: visible < 150 ? 3 : 6) {
                if let entry {
                    Text(entry.translatedText).font(.system(size: pad ? 16 : 13)).lineSpacing(pad ? 5 : 4)
                        .lineLimit(visible < 150 ? 2 : max(2, Int((visible - 96) / (pad ? 24 : 19.5))))
                        .frame(maxWidth: .infinity, alignment: .leading).padding(6)
                        .background(p.highlight.storeColor, in: RoundedRectangle(cornerRadius: p.radii.homeTranslation, style: .continuous))
                        .offset(y: tagShown ? 0 : 8).opacity(tagShown ? 1 : 0)
                } else {
                    Text(book.author).font(.system(size: pad ? 16 : 13)).lineLimit(2)
                        .foregroundStyle(p.paperSecondary.storeColor)
                }
                Text(book.title).font(.system(size: 13, weight: .semibold)).lineLimit(2)
                    .frame(maxWidth: .infinity, alignment: .leading).accessibilityIdentifier("home-title")
                if book.lastOpenedAt == nil || book.homeVolume.finished {
                    Text(book.lastOpenedAt == nil ? "还没开始" : "已读完").font(.system(size: 12))
                } else if visible >= 150 {
                    HStack(spacing: 3) {
                        if let chapter = book.homeChapter { Text(chapter).truncationMode(.tail) }
                        if let time = book.homeEstimate { Text(time).layoutPriority(1) }
                    }.lineLimit(1).font(.system(size: 12)).foregroundStyle(p.paperSecondary.storeColor)
                }
                Spacer(minLength: 0)
                HStack {
                    action(book.homeVolume.button, open)
                    Spacer(minLength: 1)
                    if book.lastOpenedAt != nil {
                        Text("\(Int((filled * 100).rounded()))%").font(.system(size: 13).monospacedDigit())
                            .contentTransition(.numericText(value: filled))
                    }
                }.layoutPriority(2)
            }
        } else if !loading {
            VStack(alignment: .leading, spacing: 3) {
                Text("把第一本书放进来").font(.system(size: 15, weight: .semibold))
                Text("EPUB、PDF、TXT、DOCX、漫画").font(.system(size: 11)).lineLimit(2)
                Text("本机保存，不会上传").font(.system(size: 11))
                Spacer(minLength: 0)
                action("导入书籍", add)
                Button("从备份恢复", action: restore).buttonStyle(.plain).font(.system(size: 12))
                    .accessibilityIdentifier("library-restore-backup")
                    .accessibilityValue("装过 Jerreader 的话，选择以前的备份文件夹即可恢复书架、进度和备份计划。")
            }.minimumScaleFactor(0.8)
        }
    }

    private func action(_ text: String, _ perform: @escaping () -> Void) -> some View {
        Button(action: perform) {
            Text(text).font(.system(size: 13, weight: .semibold)).foregroundStyle(p.buttonText.storeColor)
                .padding(.horizontal, 14).frame(height: 32).background(StoreButtonFill())
        }.buttonStyle(.plain).accessibilityIdentifier("home-primary")
#if DEBUG
            .accessibilityValue(ProcessInfo.processInfo.arguments.contains("--jerreader-interrupt-entry")
                ? "closed-\(revision)" : "")
#endif
        .accessibilityActions {
            if let book {
                Button("上一本") { swap(-1) }
                Button("下一本") { swap(1) }
                // This button sits on the detail leaf.
                menu.commands(book, verified: verified, at: .desk(left: rtl), spoken: true)
            }
        }
    }

    private func fetchLine() async {
        line = nil
        crop = nil
        guard !hidden, let book, book.lastOpenedAt != nil else { return }
        let id = book.id
        var query = FetchDescriptor<ReadSentenceRecord>(predicate: #Predicate {
            $0.bookID == id && $0.origin != "page" && $0.providerIdentifier != "demo" &&
                $0.sourceText != "" && $0.translatedText != ""
        }, sortBy: [SortDescriptor(\.lastReadAt, order: .reverse), SortDescriptor(\.sentenceKey)])
        query.fetchLimit = 1
        guard let item = try? context.fetch(query).first else { return }
        line = item
        if book.format == .comic, let file = item.cropFileName {
            let url = LearningStore.cropURL(forFileName: file)
            let data = await Task.detached(priority: .utility) { try? Data(contentsOf: url) }.value
            guard !Task.isCancelled, let data else { return }
            crop = UIImage(data: data)
        }
    }
}
private struct DeskRibbon: View {
    let progress: Double
    let pad: Bool
    let visible: CGFloat
    let ink: Color
    let open: () -> Void
    @Environment(\.storeReducedMotion) private var reduced
    @GestureState private var drag = CGSize.zero
    @Environment(\.scenePhase) private var ribbonPhase
    @State private var crossed = false
    @State private var released: Date?
    @State private var impulse = CGSize.zero

    var body: some View {
        let width: CGFloat = pad ? 14 : 9
        let length = visible * (0.26 + 0.6 * CGFloat(progress))
        ZStack(alignment: .top) {
            if let start = released, !reduced {
                TimelineView(.animation) { tick in
                    let steps = max(0, min(120, Int(tick.date.timeIntervalSince(start) * 120)))
                    ribbon(width, length, settled(steps))
                }
            } else {
                ribbon(width, length, reduced ? .zero : drag)
            }
        }.frame(width: 44, height: max(44, length), alignment: .top)
        .contentShape(Rectangle())
        .accessibilityHidden(true)
        .highPriorityGesture(DragGesture(minimumDistance: 4)
            .updating($drag) { event, offset, _ in offset = event.translation }
            .onChanged { event in
            released = nil
            if event.translation.height >= 48 && !crossed {
                crossed = true
                UIImpactFeedbackGenerator(style: .light).impactOccurred()
            }
        }.onEnded { event in
            impulse = event.translation
            let enter = crossed
            crossed = false
            if enter { open() }
            else if !reduced { released = Date() }
        })
        .onChange(of: drag) { _, offset in if offset == .zero { crossed = false } }
        .onChange(of: ribbonPhase) { _, phase in
            if phase != .active { crossed = false; released = nil; impulse = .zero }
        }
        .task(id: released) {
            guard released != nil else { return }
            try? await Task.sleep(for: .milliseconds(920))
            if !Task.isCancelled { released = nil }
        }
    }

    private func settled(_ steps: Int) -> CGSize {
        var v = CGSize.zero, tip = impulse
        for _ in 0..<steps {
            v.width -= (tip.width * 260 + v.width * 16) / 120
            v.height -= (tip.height * 260 + v.height * 16) / 120
            tip.width += v.width / 120
            tip.height += v.height / 120
        }
        return tip
    }

    private func ribbon(_ width: CGFloat, _ length: CGFloat, _ delta: CGSize) -> some View {
        Path { path in
            let center: CGFloat = 22
            var left = [CGPoint](), right = [CGPoint]()
            for i in 0...11 {
                let f = CGFloat(i) / 11
                let x = center + min(52, max(-52, delta.width)) * f * f
                let y = (length + min(74, max(-12, delta.height))) * f
                left.append(CGPoint(x: x - width / 2, y: y))
                right.append(CGPoint(x: x + width / 2, y: y))
            }
            path.addLines(left)
            if let tip = left.last { path.addLine(to: CGPoint(x: tip.x + width / 2, y: tip.y - width * 0.55)) }
            for point in right.reversed() { path.addLine(to: point) }
            path.closeSubpath()
        }.fill(ink)
    }
}
