import SwiftData
import SwiftUI

/// 学习 › 今天 (SPEC §7.2): one filled button, 在读, 最近收下 and a row to 词句本;
/// it fits one screen of a 932 pt phone.
struct LearningTodayView: View {
    /// 词句本 › (the hub switches its page).
    var openNotebook: () -> Void

    @Environment(\.modelContext) private var modelContext
    @Environment(\.learningOpenLibrary) private var openLibrary
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var overview = LearningOverview()
    @State private var loaded = false
    @State private var reader: LearningReaderRequest?

    var body: some View {
        // Its own page rather than `LearningPage`: tighter spacing, so the main
        // elements stay on one screen of a 932 pt phone.
        ScrollView {
            VStack(alignment: .leading, spacing: 10) {
                if loaded, overview.isEmpty {
                    guideCard
                } else {
                    reviewCard
                    readingSection
                    recentSection
                    notebookRow
                }
            }
            .padding(.horizontal, JerreaderTheme.pagePadding)
            .padding(.top, 8)
            .padding(.bottom, 12)
            .frame(maxWidth: 720)
            .frame(maxWidth: .infinity)
        }
        .background(JerreaderCanvasBackground())
        .buttonStyle(LearningActionStyle())
#if DEBUG
        .safeAreaInset(edge: .bottom, spacing: 0) { Color.clear.frame(height: Self.fixtureShorter) }
#endif
        .accessibilityIdentifier("learning-today")
        .learningReaderCover($reader)
        .task { refresh() }
        .onAppear { refresh() }
        .onReceive(NotificationCenter.default.publisher(for: .learningDataChanged)) { _ in refresh() }
        .onChange(of: reader == nil) { _, closed in if closed { refresh() } }
    }

#if DEBUG
    /// `--jerreader-fixture-shorter=<points>` takes that much off the bottom
    /// of the page, to stand in for a shorter phone (as the one-screen pages do).
    private static var fixtureShorter: CGFloat {
        let prefix = "--jerreader-fixture-shorter="
        guard let argument = ProcessInfo.processInfo.arguments.first(where: { $0.hasPrefix(prefix) }),
              let points = Double(argument.dropFirst(prefix.count)) else { return 0 }
        return CGFloat(points)
    }
#endif

    private func refresh() {
        overview = LearningOverviewBuilder.build(in: modelContext)
        loaded = true
    }

    // MARK: 复习

    private var reviewCard: some View {
        let summary = overview.summary
        return VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: JerreaderSpacing.md) {
                ring(summary)
                VStack(alignment: .leading, spacing: 3) {
                    Text("今天复习").font(.headline)
                    Text(summary.detail)
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                        .accessibilityIdentifier("today-due-new")
                    if summary.reviewed > 0 {
                        Text("已复习 \(summary.reviewed) 张")
                            .font(.caption)
                            .foregroundStyle(.tertiary)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            NavigationLink {
                ReviewSessionView(mode: .mixed, bookID: nil, bookTitle: nil, showsIntro: false)
            } label: {
                Text(summary.buttonTitle).frame(maxWidth: .infinity)
            }
            .buttonStyle(LearningActionStyle(kind: .filled))
            .disabled(!summary.hasWork)
            .accessibilityIdentifier("today-start-review")
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .jerreaderPaperCard(padding: 12, radius: JerreaderRadius.card)
    }

    private func ring(_ summary: LearningTodaySummary) -> some View {
        ZStack {
            JerreaderProgressRing(progress: summary.fraction, tint: JerreaderTheme.accent, lineWidth: 6)
            VStack(spacing: 0) {
                Text("\(summary.reviewed)")
                    .font(.system(.title3, design: .rounded, weight: .bold))
                    .monospacedDigit()
                Text("/ \(summary.total)")
                    .font(.system(.caption2, design: .rounded, weight: .semibold))
                    .monospacedDigit()
                    .foregroundStyle(.secondary)
            }
            .lineLimit(1)
            .minimumScaleFactor(0.6)
            .padding(10)
        }
        .frame(width: 64, height: 64)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("今天已复习 \(summary.reviewed) 张，共 \(summary.total) 张")
        .accessibilityIdentifier("today-ring")
    }

    private func smallHeading(_ title: String) -> some View {
        Text(title)
            .font(.subheadline.weight(.semibold))
            .foregroundStyle(.secondary)
            .padding(.horizontal, 4)
            .padding(.top, 2)
            .accessibilityAddTraits(.isHeader)
    }

    // MARK: 在读

    @ViewBuilder
    private var readingSection: some View {
        if !overview.books.isEmpty {
            smallHeading("在读")
            VStack(spacing: 0) {
                ForEach(Array(overview.books.enumerated()), id: \.element.id) { index, row in
                    if index > 0 {
                        Rectangle().fill(JerreaderTheme.line).frame(height: 0.5)
                            .padding(.leading, 58)
                            .accessibilityHidden(true)
                    }
                    bookRow(row)
                }
            }
            .frame(maxWidth: .infinity)
            .jerreaderPaperCard(padding: 0, radius: JerreaderRadius.card)
        }
    }

    private func bookRow(_ row: ReadingBookRow) -> some View {
        let book = row.book
        return HStack(spacing: 10) {
            LibraryBookCoverView(book: book)
                .frame(width: 34, height: 48)
                .clipShape(RoundedRectangle(cornerRadius: 5, style: .continuous))
            VStack(alignment: .leading, spacing: 3) {
                Text(book.title)
                    .font(.subheadline.weight(.semibold))
                    .lineLimit(1)
                HStack(spacing: 6) {
                    LearningChip(text: book.format == .comic ? "漫画" : "书", tint: .secondary)
                    Text("\(Int((book.lastReadProgress * 100).rounded()))%")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
                Text("待复习 \(row.due) · 词句 \(row.total)")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
                    .minimumScaleFactor(0.85)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            Button("继续读") { reader = LearningReaderRequest(bookID: book.id) }
                .buttonStyle(LearningOutlineButtonStyle(compact: true))
                .accessibilityIdentifier("continue-\(book.title)")
            NavigationLink {
                ReviewSessionView(mode: .mixed, bookID: book.id, bookTitle: book.title, showsIntro: false)
            } label: {
                Text("练这本")
            }
            .buttonStyle(LearningOutlineButtonStyle(compact: true))
            .disabled(!row.canPractice)
            .accessibilityIdentifier("practice-\(book.title)")
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 6)
        .accessibilityElement(children: .contain)
    }

    // MARK: 最近收下

    private var recentSection: some View {
        VStack(alignment: .leading, spacing: 4) {
            smallHeading("最近收下")
            VStack(alignment: .leading, spacing: 8) {
                Text("新收 \(overview.newlyCollectedCount)")
                    .font(.subheadline.weight(.semibold))
                    .accessibilityIdentifier("today-new-count")
                if overview.newTags.isEmpty {
                    Text("上次复习之后收下的词会出现在这里。")
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                } else {
                    LearningFlowLayout(spacing: 6) {
                        ForEach(overview.newTags) { tag in
                            NavigationLink {
                                LearningWordDetailLoader(lookupKey: tag.lookupKey)
                            } label: {
                                LearningTagLabel(text: tag.text)
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }
                if overview.repeatedCount > 0 {
                    Rectangle().fill(JerreaderTheme.line).frame(height: 0.5).accessibilityHidden(true)
                    Text("查过多次、还没收 \(overview.repeatedCount)")
                        .font(.subheadline.weight(.semibold))
                        .accessibilityIdentifier("today-repeated-count")
                    LearningFlowLayout(spacing: 6) {
                        ForEach(overview.repeatedTags) { tag in
                            Button {
                                collect(tag)
                            } label: {
                                LearningTagLabel(text: tag.text, plus: true)
                            }
                            .buttonStyle(.plain)
                            .accessibilityLabel("收下 \(tag.text)")
                        }
                    }
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .jerreaderPaperCard(padding: 12, radius: JerreaderRadius.card)
        }
    }

    private func collect(_ tag: LearningWordTag) {
        do {
            try WordLookupStore.setFavorite(true, forKey: tag.lookupKey, in: modelContext)
        } catch {
            modelContext.rollback()
        }
        LearningChange.post()
    }

    // MARK: 词句本

    private var notebookRow: some View {
        let total = overview.notebookWordCount + overview.notebookSentenceCount
        return Button(action: openNotebook) {
            HStack {
                Text("词句本 \(total) · 已掌握 \(overview.knownWordCount)")
                    .font(.body.weight(.semibold))
                    .foregroundStyle(.primary)
                Spacer(minLength: 8)
                JerreaderSymbol(name: "chevron.forward", size: 13).foregroundStyle(.tertiary)
            }
            .padding(.horizontal, JerreaderSpacing.md)
            .frame(maxWidth: .infinity, minHeight: 48)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .jerreaderPaperCard(padding: 0, radius: JerreaderRadius.card)
        .accessibilityIdentifier("today-open-notebook")
    }

    // MARK: 空状态

    private var guideCard: some View {
        VStack(alignment: .leading, spacing: JerreaderSpacing.sm) {
            Text("在书或漫画里点一句话，在卡片上加入生词本或收藏，这里就会有今天要复习的内容。")
                .font(.body)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityIdentifier("today-empty-guide")
            Button {
                openLibrary?()
            } label: {
                Text("去书架").frame(maxWidth: .infinity)
            }
            .buttonStyle(LearningActionStyle(kind: .filled))
            .accessibilityIdentifier("today-go-library")
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .jerreaderPaperCard(padding: JerreaderSpacing.md, radius: JerreaderRadius.card)
    }
}

/// A word as a small tag; `plus` marks one a tap collects.
struct LearningTagLabel: View {
    let text: String
    var plus = false

    var body: some View {
        HStack(spacing: 4) {
            Text(text).font(.subheadline.weight(.medium)).lineLimit(1)
            if plus {
                Text("＋").font(.subheadline.weight(.bold)).foregroundStyle(JerreaderTheme.accent)
            }
        }
        .foregroundStyle(.primary)
        .padding(.horizontal, 10)
        .frame(minHeight: 32)
        .background(JerreaderTheme.accent.opacity(0.10), in: Capsule())
        .contentShape(Capsule())
    }
}

/// Wraps its children onto lines.
struct LearningFlowLayout: Layout {
    var spacing: CGFloat = 6

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        arrange(width: proposal.width ?? .infinity, subviews: subviews).size
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        let result = arrange(width: bounds.width, subviews: subviews)
        for (index, origin) in result.origins.enumerated() {
            subviews[index].place(
                at: CGPoint(x: bounds.minX + origin.x, y: bounds.minY + origin.y),
                proposal: ProposedViewSize(result.sizes[index])
            )
        }
    }

    private func arrange(width: CGFloat, subviews: Subviews) -> (size: CGSize, origins: [CGPoint], sizes: [CGSize]) {
        var origins: [CGPoint] = []
        var sizes: [CGSize] = []
        var x: CGFloat = 0, y: CGFloat = 0, lineHeight: CGFloat = 0, widest: CGFloat = 0
        for subview in subviews {
            let size = subview.sizeThatFits(ProposedViewSize(width: width.isFinite ? width : nil, height: nil))
            if x > 0, x + size.width > width {
                x = 0
                y += lineHeight + spacing
                lineHeight = 0
            }
            origins.append(CGPoint(x: x, y: y))
            sizes.append(size)
            x += size.width + spacing
            lineHeight = max(lineHeight, size.height)
            widest = max(widest, x - spacing)
        }
        return (CGSize(width: widest, height: y + lineHeight), origins, sizes)
    }
}
