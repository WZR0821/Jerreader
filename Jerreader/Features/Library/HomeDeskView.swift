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
    let open: () -> Void
    let menu: HomeBookActions
    let revision: UInt64
    @State private var menuPage: Bool?
    let add: () -> Void
    let restore: () -> Void
    let swap: (Int) -> Void

    @Environment(\.modelContext) private var context
    @Environment(\.accessibilityReduceMotion) private var reduced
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
                }.overlay(alignment: .top) {
                    if book?.lastOpenedAt != nil && progress < 0.995 {
                        p.ribbon.storeColor.frame(width: 10, height: min(visible * 0.42, 72))
                            .offset(x: rtl ? 6 : -6, y: -6).accessibilityLabel("书签")
                    }
                }
                .contentShape(Rectangle())
                .simultaneousGesture(DragGesture(minimumDistance: 12).onEnded { value in
                    let delta = value.translation
                    if abs(delta.width) > max(32, abs(delta.height)) { swap(delta.width < 0 ? 1 : -1) }
                })
            }
        }
        .frame(maxWidth: .infinity, alignment: .top)
        .foregroundStyle(p.paperText.storeColor)
        .onChange(of: progress, initial: true) { _, updated in
            withAnimation(reduced ? nil : .easeOut(duration: 0.42)) { filled = updated }
        }
        .task(id: "\(book?.id.uuidString ?? "")-\(book?.lastOpenedAt?.timeIntervalSince1970 ?? 0)-\(hidden)-\(revision)") {
            await fetchLine()
        }
    }

    @ViewBuilder private func leaf(left: Bool) -> some View {
        let original = left != rtl
        let share = original ? progress : 1 - progress
        let layers = 2 + Int((5 * share).rounded())
        let edge = left ? -1.0 : 1.0
        ZStack(alignment: .top) {
            ForEach((1...layers).reversed(), id: \.self) { index in
                RoundedRectangle(cornerRadius: JerreaderRadius.leaf, style: .continuous)
                    .fill(p.pageEdges[(index - 1) % p.pageEdges.count].storeColor)
                    .offset(x: edge * 1.15 * Double(index), y: Double(index) * 1.15)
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
            titleVisibility: .visible, presenting: book) { item in menu.commands(item) }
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
                        Text("\(Int((progress * 100).rounded()))%").font(.system(size: 13).monospacedDigit())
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
        .accessibilityActions {
            if let book {
                Button("上一本") { swap(-1) }
                Button("下一本") { swap(1) }
                menu.commands(book, spoken: true)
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
