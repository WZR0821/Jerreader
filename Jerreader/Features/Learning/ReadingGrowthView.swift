import SwiftData
import SwiftUI
import UIKit

struct ReadingGrowthView: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Query private var books: [BookRecord]
    @Query private var words: [WordLookupRecord]
    @Query private var favorites: [TranslationFavoriteRecord]
    @Query(filter: #Predicate<LearningLink> { $0.key.starts(with: "paused") }) private var suspended: [LearningLink]
    private var reviewHistory: [Data?] {
        let retired = LearningStore.retiredReviews(suspended, words: words, favorites: favorites)
        return words.filter { !$0.lookupKey.hasPrefix("demo|") }.map(\.reviewData) +
            favorites.filter { !$0.favoriteKey.hasPrefix("demo|") }.map(\.reviewData) +
            (retired.words + retired.sentences).map { Optional($0) }
    }
    @Query private var questions: [QuizQuestionRecord]
    @Query private var answers: [QuizAnswerRecord]
    @Query private var sets: [QuizSetRecord]
    @Query private var sources: [ReadSentenceRecord]
    @Query private var encounters: [WordEncounterRecord]

    private var attempts: [ReadingGrowthSnapshot.Attempt] {
        let groups = Set(sets.filter { $0.scopeJson != DemoLearningSeed.demoScopeJson }.map(\.id))
        let valid = Dictionary(uniqueKeysWithValues: questions.filter {
            groups.contains($0.setId) && $0.status == "answered"
        }.map { ($0.id, $0) })
        var books: [String: UUID] = [:]
        for row in sources { books[row.sentenceKey] = row.bookID }
        for row in encounters { books["encounter:" + row.id.uuidString] = row.bookID }
        for row in favorites { books["favorite:" + row.favoriteKey] = row.bookID }
        var seen = Set<UUID>()
        return answers.sorted { $0.answeredAt < $1.answeredAt }.compactMap { a in
            guard let q = valid[a.questionId], q.setId == a.setId, seen.insert(q.id).inserted else { return nil }
            return .init(at: a.answeredAt, correct: q.type == "recall" ? nil : a.correct,
                         bookID: q.sentenceKey.flatMap { books[$0] })
        }
    }
    @AppStorage(ReadingActivity.enabledKey) private var enabled = true
    @State private var selectedBook: UUID?
    @State private var weeksAgo = 0
    @State private var prepared: (request: ReadingGrowthSnapshot.Request, pages: [Int: ReadingGrowthSnapshot])?

    private var calendar: Calendar { var value = Calendar(identifier: .iso8601); value.timeZone = .current; return value }
    private var start: Date {
        calendar.dateInterval(of: .weekOfYear, for: Date())!.start
    }

    private var stateAnimation: Animation {
        JerreaderMotion.choose(JerreaderMotion.stateChange, reduceMotion: reduceMotion)
    }

    var body: some View {
        let request = ReadingGrowthSnapshot.Request(
            activities: books.filter { selectedBook == nil || $0.id == selectedBook }.map(\.activityData),
            reviews: reviewHistory,
            start: start, bookID: selectedBook, calendar: calendar, enabled: enabled,
            attempts: enabled ? attempts : [], today: calendar.startOfDay(for: Date()))
        let pages = prepared?.request == request ? prepared?.pages ?? [:] : [:]
        LearningPage {
            LibraryReadingStatsCard(summary: LibraryReadingStatsSummary(books: books), rollsIn: false)
            LearningCard {
                Toggle("记录并显示成长报告", isOn: $enabled)
                    .font(.body.weight(.semibold))
                    .tint(JerreaderTheme.accent)
                    .frame(minHeight: 44)
                Text("按本机日期记录。关闭后暂停采集并隐藏报告，既有记录保留。历史只从新版开始累计。")
                    .font(.caption).foregroundStyle(JerreaderTheme.secondaryText)
                    .fixedSize(horizontal: false, vertical: true)
            }
            if enabled {
                WeekCarousel(week: $weeksAgo, request: request, pages: pages) {
                    HStack(spacing: JerreaderSpacing.sm) {
                        JerreaderIconTile(systemImage: "books.vertical", tint: JerreaderTheme.jade, size: 32)
                        Text("书籍")
                            .font(.subheadline.weight(.semibold))
                            .accessibilityHidden(true)
                        Spacer(minLength: JerreaderSpacing.xs)
                        Picker("书籍", selection: $selectedBook) {
                            Text("全部书籍").tag(UUID?.none)
                            ForEach(books) { Text($0.title).tag(Optional($0.id)) }
                        }
                        .tint(JerreaderTheme.accent)
                    }
                    Rectangle()
                        .fill(JerreaderTheme.line)
                        .frame(height: 0.5)
                        .accessibilityHidden(true)
                }
                .transition(.opacity)
            }
        }
        // Scoped to the report being switched on or off.
        .animation(stateAnimation, value: enabled)
        .background {
            if #available(iOS 26.0, *), enabled {
                LearningHorizontalNavigation().allowsHitTesting(false).accessibilityHidden(true)
            }
        }
        .navigationTitle("阅读成长报告")
        .onChange(of: selectedBook) { _, _ in weeksAgo = 0 }
        .task(id: WeekTask(request: request, index: weeksAgo)) {
            guard request.enabled else { return }
            let cached = pages
            let index = weeksAgo
            let worker = Task.detached(priority: .userInitiated) { () throws -> (Int, [Int: ReadingGrowthSnapshot]) in
                func snapshot(_ ago: Int) throws -> ReadingGrowthSnapshot {
                    if let page = cached[ago] { return page }
                    var part = request
                    part.start = request.calendar.date(byAdding: .weekOfYear, value: -ago, to: request.start)!
                    return try ReadingGrowthSnapshot(request: part, checkpoint: { try Task.checkCancellation() })
                }
                let current = try snapshot(index)
                let oldest = current.oldestWeek
                let here = LearningLoop.week(index, delta: 0, oldest: oldest)
                var output: [Int: ReadingGrowthSnapshot] = [:]
                for ago in max(0, here - 1)...min(oldest, here + 1) {
                    if ago == index { output[ago] = current }
                    else { output[ago] = try snapshot(ago) }
                }
                return (here, output)
            }
            let result = try? await withTaskCancellationHandler {
                try await worker.value
            } onCancel: { worker.cancel() }
            guard !Task.isCancelled, let (here, output) = result else { return }
            weeksAgo = here
            prepared = (request, output)
        }
    }

    private struct WeekTask: Equatable {
        let request: ReadingGrowthSnapshot.Request
        let index: Int
    }
}

/// Decide the axis before the vertical report scroll can cancel the drag.
/// A tap still goes to the date buttons. A cancelled drag settles in place.
private struct WeekPan: UIGestureRecognizerRepresentable {
    let changed: (CGFloat) -> Void
    let ended: (CGFloat, CGFloat) -> Void

    final class Coordinator: NSObject, UIGestureRecognizerDelegate {
        func gestureRecognizerShouldBegin(_ gestureRecognizer: UIGestureRecognizer) -> Bool {
            guard let pan = gestureRecognizer as? UIPanGestureRecognizer else { return false }
            let direction = pan.velocity(in: pan.view)
            return abs(direction.x) > abs(direction.y)
        }
    }

    func makeCoordinator(converter: CoordinateSpaceConverter) -> Coordinator { Coordinator() }

    func makeUIGestureRecognizer(context: Context) -> UIPanGestureRecognizer {
        let pan = UIPanGestureRecognizer()
        pan.maximumNumberOfTouches = 1
        pan.delegate = context.coordinator
        return pan
    }

    func handleUIGestureRecognizerAction(_ pan: UIPanGestureRecognizer, context: Context) {
        let x = pan.translation(in: pan.view).x
        switch pan.state {
        case .began, .changed: changed(x)
        case .ended: ended(x, pan.velocity(in: pan.view).x)
        case .cancelled, .failed: ended(0, 0)
        default: break
        }
    }
}

/// The range strip and the report share a fractional position. Only the current
/// page and the adjacent reports are retained or exposed to gestures.
private struct WeekCarousel<Header: View>: View {
    @Binding var week: Int
    let request: ReadingGrowthSnapshot.Request
    let pages: [Int: ReadingGrowthSnapshot]
    @ViewBuilder var header: Header
    @Environment(\.accessibilityReduceMotion) private var reduced
    @State private var width: CGFloat = 0
    @State private var shift: CGFloat = 0
    private var oldest: Int { pages[week]?.oldestWeek ?? week }
    private var indexes: [Int] { pages.keys.sorted() }
    private var travel: CGFloat { max(1, width - 88) }
    private var position: CGFloat { CGFloat(week) + (reduced ? 0 : shift) }

    private func dateRange(_ ago: Int) -> String {
        let calendar = request.calendar
        let first = calendar.date(byAdding: .weekOfYear, value: -ago, to: request.start)!
        let last = calendar.date(byAdding: .day, value: 6, to: first)!
        let left = ReadingActivity.key(first, calendar: calendar)
        let right = ReadingActivity.key(last, calendar: calendar)
        return left + " – " + (left.prefix(4) == right.prefix(4) ? String(right.suffix(5)) : right)
    }

    private func move(_ by: Int) {
        let next = LearningLoop.week(week, delta: by, oldest: oldest)
        withAnimation(reduced ? nil : .easeOut(duration: 0.24)) {
            if pages[next] != nil { week = next }
            shift = 0
        }
    }

    private func drag(_ x: CGFloat) {
        guard !reduced else { return }
        let blocked = x > 0 ? week >= oldest : week == 0
        let t = x / travel
        shift = blocked ? t / (3 + 4 * abs(t)) : min(1, max(-1, t))
    }

    private func settle(_ x: CGFloat, _ velocity: CGFloat) {
        let flick = abs(x) > 14 && abs(velocity) > 520 && x * velocity > 0
        let turn = abs(x) > travel * 0.25 || flick
        move(turn ? (x > 0 ? 1 : -1) : 0)
    }

    var body: some View {
        VStack(spacing: JerreaderSpacing.md) {
            LearningCard {
                header
                strip
            }
            LearningCard {
                if pages[week] == nil {
                    Text("正在汇总阅读记录…").foregroundStyle(JerreaderTheme.secondaryText)
                } else {
                    WeekFigures(position: position, week: week, width: width, pages: pages)
                }
            }
        }
        .contentShape(Rectangle())
        .gesture(WeekPan(changed: drag, ended: settle))
    }

    private var strip: some View {
        ZStack {
            ForEach(indexes, id: \.self) { ago in
                Button { move(ago - week) } label: {
                    Text(dateRange(ago)).font(.subheadline.weight(.semibold)).monospacedDigit()
                        .multilineTextAlignment(.center).fixedSize(horizontal: false, vertical: true)
                        .padding(.vertical, 8).frame(width: max(1, travel - 8)).frame(minHeight: 44)
                        .foregroundStyle(ago == week ? JerreaderTheme.accent : JerreaderTheme.secondaryText)
                        .background(JerreaderTheme.accent.opacity(ago == week ? 0.13 : 0.06),
                                    in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                }
                .buttonStyle(.plain)
                .offset(x: (position - CGFloat(ago)) * travel)
            }
        }
        .frame(maxWidth: .infinity).clipped().contentShape(Rectangle())
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(dateRange(week))
        .accessibilityIdentifier("growth-week")
        .accessibilityActions {
            if week < oldest { Button("上一周") { move(1) } }
            if week > 0 { Button("下一周") { move(-1) } }
        }
        .accessibilityAdjustableAction { direction in move(direction == .increment ? -1 : 1) }
        .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width = $0 }
    }
}

/// Keep the adjacent data ready, but mount a report only while it intersects
/// the viewport. A clipped LazyVGrid otherwise exposes off-screen statistics
/// to accessibility even when its containing stack is hidden.
private nonisolated struct WeekFigures: View, Animatable {
    var position: CGFloat
    let week: Int
    let width: CGFloat
    let pages: [Int: ReadingGrowthSnapshot]

    var animatableData: CGFloat {
        get { position }
        set { position = newValue }
    }

    var body: some View {
        ZStack(alignment: .top) {
            ForEach(pages.keys.sorted(), id: \.self) { ago in
                let x = (position - CGFloat(ago)) * (width + 12)
                if abs(x) < max(1, width), let report = pages[ago] {
                    ReadingGrowthReport(report: report)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .accessibilityHidden(ago != week)
                        .offset(x: x)
                        .transition(.identity)
                }
            }
        }.frame(maxWidth: .infinity).clipped()
    }
}

/// A week's figures and its daily bars. When a week's report appears its
/// numbers roll up from zero and its bars grow from zero, each bar 0.03 s
/// after the one above; with Reduce Motion they appear at their values.
private struct ReadingGrowthReport: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @State private var counted = false

    let report: ReadingGrowthSnapshot

    var body: some View {
        // Zero until the numbers have rolled in; the real figures after.
        let factor = counted || reduceMotion ? 1 : 0
        let seconds = report.seconds
        let queries = report.queries * factor
        let columns = Array(
            repeating: GridItem(.flexible(), spacing: JerreaderSpacing.sm, alignment: .topLeading),
            count: dynamicTypeSize.isAccessibilitySize ? 1 : 2
        )
        VStack(alignment: .leading, spacing: JerreaderSpacing.sm) {
            LazyVGrid(columns: columns, alignment: .leading, spacing: JerreaderSpacing.sm) {
                statTile("阅读天数", value: "\(report.readingDays * factor) / 7",
                    icon: "book.closed", tint: JerreaderTheme.gold)
                    .accessibilityIdentifier("growth-reading-days")
                statTile("阅读时长", value: String(format: "%.1f 分钟", seconds * Double(factor) / 60),
                    icon: "clock", tint: JerreaderTheme.accent)
                statTile("书内查询", value: "\(queries) 次",
                    icon: "magnifyingglass", tint: JerreaderTheme.vermilion)
                statTile("每 10 分钟查询",
                    value: seconds > 0 ? String(format: "%.1f 次", Double(queries) * 600 / seconds) : "暂无阅读时长",
                    icon: "chart.line.uptrend.xyaxis", tint: JerreaderTheme.vermilion)
            }
            statTile("自评认识率", value: report.answerCount == 0 ? "本周未评分" :
                "\(report.knownAnswers * factor * 100 / report.answerCount)%（\(report.knownAnswers)/\(report.answerCount)）",
                icon: "checkmark.circle", tint: JerreaderTheme.jade)
            statTile("客观题正确率", value: report.objectiveCount == 0 ? "本周未答题" :
                "\(report.correctCount * 100 / report.objectiveCount)%（\(report.correctCount)/\(report.objectiveCount)）",
                icon: "questionmark.circle", tint: JerreaderTheme.accent)
            Text("本周重学 \(report.repetitions) 次 · 连续学习 \(report.learningStreak) 天")
            Text("自评按每张卡当天首次正式评级计算。客观题只统计已作答的有效题目。")
                .font(.caption).foregroundStyle(JerreaderTheme.secondaryText)
                .fixedSize(horizontal: false, vertical: true)
            Rectangle()
                .fill(JerreaderTheme.line)
                .frame(height: 0.5)
                .padding(.vertical, JerreaderSpacing.xxs)
                .accessibilityHidden(true)
            ForEach(Array(report.rows.enumerated()), id: \.element.id) { index, row in
                VStack(alignment: .leading, spacing: 6) {
                    Text("\(row.id) · \(Int(row.value.seconds / 60)) 分钟")
                        .font(.caption)
                        .monospacedDigit()
                    ReadingGrowthBar(
                        fraction: report.maxSeconds > 0 ? row.value.seconds / report.maxSeconds : 0,
                        order: index
                    )
                }
                .accessibilityElement(children: .combine)
            }
        }
        .onAppear {
            guard !counted else { return }
            if reduceMotion {
                counted = true
            } else {
                withAnimation(JerreaderMotion.stateChange.delay(0.05)) { counted = true }
            }
        }
    }

    /// A figure on a tinted tile: icon and label over a rounded number that
    /// rolls when it changes.
    private func statTile(_ title: String, value: String, icon: String, tint: Color) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 6) {
                JerreaderSymbol(name: icon, size: 14)
                    .foregroundStyle(tint)
                Text(title)
                    .font(.caption)
                    .foregroundStyle(JerreaderTheme.secondaryText)
                    .lineLimit(1)
                    .minimumScaleFactor(0.8)
            }
            Text(value)
                .font(.system(.title3, design: .rounded, weight: .bold))
                .monospacedDigit()
                .lineLimit(1)
                .minimumScaleFactor(0.6)
                .contentTransition(.numericText())
                .animation(JerreaderMotion.choose(JerreaderMotion.stateChange, reduceMotion: reduceMotion), value: value)
        }
        .padding(JerreaderSpacing.sm)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(tint.opacity(0.08), in: RoundedRectangle(cornerRadius: JerreaderRadius.control, style: .continuous))
        .accessibilityElement(children: .combine)
    }
}

/// One day's bar: grows from zero when it appears, `order` × 0.03 s after
/// the first (at most 0.3 s), and slides to a new length when it changes.
private struct ReadingGrowthBar: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var shown: Double = 0

    let fraction: Double
    let order: Int

    private var target: Double { fraction.isFinite ? min(max(fraction, 0), 1) : 0 }

    var body: some View {
        GeometryReader { proxy in
            ZStack(alignment: .leading) {
                Capsule().fill(JerreaderTheme.accentFill)
                Capsule()
                    .fill(JerreaderTheme.accent)
                    .frame(width: max(proxy.size.width * CGFloat(shown), shown > 0 ? CGFloat(8) : CGFloat(0)))
            }
        }
        .frame(height: 8)
        .onAppear { grow(delay: min(Double(order) * 0.03, 0.3)) }
        .onChange(of: target) { _, _ in grow(delay: 0) }
        .accessibilityHidden(true)
    }

    private func grow(delay: Double) {
        withAnimation(reduceMotion ? JerreaderMotion.reduced : JerreaderMotion.stateChange.delay(delay)) {
            shown = target
        }
    }
}
