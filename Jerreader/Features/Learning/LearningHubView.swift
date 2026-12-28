import SwiftUI
import UIKit
import SwiftData

struct LearningHubView: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @ObservedObject var translationSettings: TranslationSettingsStore
    @State private var section: LearningSection = .today
    @State private var translationDraft: TranslationToolDraft
    /// Open the current queue without pushing through a child navigation destination (e.g. settings).
    @Binding private var reminderReview: Bool

    init(translationSettings: TranslationSettingsStore, reminderReview: Binding<Bool>) {
        _reminderReview = reminderReview
        self.translationSettings = translationSettings
        _translationDraft = State(initialValue: TranslationToolDraft(settings: translationSettings))
#if DEBUG
        if ProcessInfo.processInfo.arguments
            .contains("--jerreader-standalone-translator-ui-test")
        {
            _section = State(initialValue: .translate)
        }
#endif
    }

    var body: some View {
        NavigationStack {
            page
                .storePage(.learning)
        }
        .fullScreenCover(isPresented: $reminderReview) {
            NavigationStack {
                ReviewSessionView(mode: .mixed, bookID: nil, bookTitle: nil, showsIntro: false)
                    .toolbar {
                        ToolbarItem(placement: .cancellationAction) {
                            Button("返回") { reminderReview = false }
                                .accessibilityIdentifier("reminder-review-back")
                        }
                    }
            }
            .environment(\.phoneDockInset, 0)
        }
        .tint(JerreaderTheme.accent)
        .environment(\.learningTranslationSettings, translationSettings)
        // Each time the page appears; the automation keeps to one run a day itself.
        .task { LearningServices.shared.automation?.onLearningPageOpened() }
        .onChange(of: reminderReview, initial: true) { _, requested in
            if requested { section = .today }
        }
    }

    /// The section picker stands above the section. Before iOS 26 a hairline
    /// runs under it; from iOS 26 (2.8.0) its track is glass and there is no
    /// hairline. It does not float over the section as a safe-area bar: the
    /// section would then run under it, and the one-screen pages (翻译) are
    /// measured from the space below it (run 20261207-223838: 52 points short
    /// and scrolling).
    private var page: some View {
        VStack(spacing: 0) {
            pickerBar(glass: JerreaderGlass.isActive)
                .overlay(alignment: .bottom) {
                    if !JerreaderGlass.isActive {
                        Rectangle()
                            .fill(JerreaderTheme.line)
                            .frame(height: 0.5)
                    }
                }
#if DEBUG
            if ProcessInfo.processInfo.arguments.contains("--jerreader-store-scroll-room") {
                // Restrict only the scrolling content. A short root TabView also
                // resizes UIKit's navigation and tab controllers during a drag.
                sections.frame(height: 262).frame(maxHeight: .infinity, alignment: .top)
            } else {
                sections
            }
#else
            sections
#endif
        }
    }

    private func pickerBar(glass: Bool) -> some View {
        sectionPicker(glass: glass)
            .padding(.horizontal, JerreaderTheme.pagePadding)
            .padding(.top, 8)
            .padding(.bottom, 12)
            .frame(maxWidth: 680)
            .frame(maxWidth: .infinity)
    }

    private var sections: some View {
        ZStack(alignment: .top) {
            sectionContent
                .id(section)
                .transition(sectionTransition)
        }
        .animation(
            JerreaderMotion.choose(JerreaderMotion.stateChange, reduceMotion: reduceMotion),
            value: section
        )
    }

    /// The new section fades in and settles from a hair smaller; with Reduce
    /// Motion it only cross-fades.
    private var sectionTransition: AnyTransition {
        reduceMotion
            ? AnyTransition.opacity
            : AnyTransition.opacity.combined(with: .scale(scale: 0.988, anchor: .top))
    }

    /// The picker sets the section through here, so the keyboard is
    /// dismissed before the section changes.
    private var sectionSelection: Binding<LearningSection> {
        Binding(
            get: { section },
            set: { candidate in
                guard candidate != section else { return }
                // Dismiss before the animated replacement can retain the old responder.
                UIApplication.shared.sendAction(#selector(UIResponder.resignFirstResponder), to: nil, from: nil, for: nil)
                section = candidate
            }
        )
    }

    /// The pill picker slides its capsule with the selection curve, ticks and
    /// bounces the new icon; it already gives the selection haptic.
    private func sectionPicker(glass: Bool) -> some View {
        JerreaderPillPicker(
            options: LearningSection.allCases.map { candidate in
                JerreaderPillPicker<LearningSection>.Option(
                    value: candidate,
                    title: candidate.title,
                    systemImage: candidate.systemImage
                )
            },
            selection: sectionSelection,
            layout: .inline,
            minHeight: 36,
            glassTrack: glass,
            tracksTapsWithControl: true
        )
        .accessibilityElement(children: .contain)
        .accessibilityLabel("切换今天、词句本、练习或翻译")
    }

    @ViewBuilder
    private var sectionContent: some View {
        switch section {
        case .today:
            LearningTodayView(openNotebook: { section = .notebook }, openPractice: { section = .practice })
        case .notebook:
            VocabularyView(translationSettings: translationSettings)
        case .practice:
            LearningPracticeView()
        case .translate:
            TranslateToolView(translationSettings: translationSettings, draft: $translationDraft)
        }
    }
}

private enum LearningSection: String, CaseIterable, Identifiable {
    case today
    case notebook
    case practice
    case translate

    var id: Self { self }

    var title: String {
        switch self {
        case .today: return "今天"
        case .notebook: return "词句本"
        case .practice: return "练习"
        case .translate: return "翻译"
        }
    }

    var systemImage: String {
        switch self {
        case .today: return "sun.max"
        case .notebook: return "bookmark.fill"
        case .practice: return "rectangle.on.rectangle"
        case .translate: return "character.bubble"
        }
    }
}

/// 练习 (SPEC §7.2): the single-kind reviews with a scope, then the cloze
/// cards, the growth report and the confusion map.
private struct LearningPracticeView: View {
    @Environment(\.modelContext) private var modelContext
    /// Every lookup, not just favourites: repeated lookups are what the map reads.
    @Query private var lookups: [WordLookupRecord]
    @State private var confusion: ReadingConfusionMap?
    @State private var counts = LearningStore.TodayCounts()

    var body: some View {
        // At most three sections. Keep them mounted together: in a short
        // viewport the top panel can otherwise repeatedly leave and re-enter
        // the lazy stack as its task refreshes during the first drag.
        LearningPage(embedded: true, lazyRows: false) {
            VStack(alignment: .leading, spacing: 8) {
                Text(LearningLoop.local).font(.headline).frame(maxWidth: .infinity, alignment: .leading)
                RecentPracticePanel()
            }
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 158, maximum: 330), spacing: 10)], spacing: 10) {
                NavigationLink { QuizSetupView() } label: {
                    tool("AI 出题", detail: "会用你的密钥，联网可能产生费用", icon: "questionmark.bubble", tint: JerreaderTheme.accent)
                }
                .accessibilityIdentifier("practice-quiz")
                NavigationLink { SentencePracticeView() } label: {
                    tool("原句挖空", detail: "本机练习，用收藏的原句回忆词语与表达", icon: "note.text", tint: JerreaderTheme.vermilion)
                }
                .accessibilityIdentifier("practice-cloze")
                NavigationLink { QuizHistoryView() } label: {
                    tool("练习记录", detail: "继续答题、查看答卷和讲解", icon: "clock.arrow.circlepath", tint: JerreaderTheme.accent)
                }
                .accessibilityIdentifier("practice-history")
                NavigationLink { ReviewSessionView(mode: .words, showsIntro: true) } label: {
                    tool("词语复习", detail: "到期 \(counts.dueWords) · 新 \(counts.newWords)，范围可选全部或某本书",
                         icon: "rectangle.on.rectangle", tint: JerreaderTheme.accent)
                }
                .accessibilityIdentifier("practice-words")
                NavigationLink { ReviewSessionView(mode: .sentences, showsIntro: true) } label: {
                    tool("句子与台词复习", detail: "到期 \(counts.dueSentences) · 新 \(counts.newSentences)，原句或漫画那一格",
                         icon: "text.quote", tint: JerreaderTheme.jade)
                }
                .accessibilityIdentifier("practice-sentences")
                NavigationLink { ReadingGrowthView() } label: {
                    tool("阅读成长报告", detail: "回顾本周阅读与复习记录", icon: "chart.bar", tint: JerreaderTheme.gold)
                }
                .accessibilityIdentifier("practice-growth")
            }
            .buttonStyle(LearningToolRowStyle())
            if let confusion {
                LearningConfusionMapCard(confusion: confusion)
            }
        }
        // Rebuilt each time the page appears, so a review just finished shows up.
        .task { refresh() }
        .onReceive(NotificationCenter.default.publisher(for: .learningDataChanged)) { _ in refresh() }
    }

    private func refresh() {
        counts = LearningStore.todayCounts(in: modelContext)
        confusion = ReadingConfusionMapPolicy.build(ReadingCompanionSignals.from(lookups))
    }

    private var toolDivider: some View {
        Rectangle()
            .fill(JerreaderTheme.line)
            .frame(height: 0.5)
            .padding(.leading, 68)
            .accessibilityHidden(true)
    }

    private func tool(_ title: String, detail: String, icon: String, tint: Color) -> some View {
        VStack(alignment: .leading, spacing: 5) {
            HStack(spacing: 6) {
                JerreaderSymbol(name: icon, size: 17).foregroundStyle(tint)
                Text(title).font(.subheadline.weight(.semibold)).foregroundStyle(JerreaderTheme.text)
            }
            Text(detail).font(.caption).foregroundStyle(JerreaderTheme.secondaryText)
                .fixedSize(horizontal: false, vertical: true)
        }
        .padding(12).frame(maxWidth: .infinity, minHeight: 92, alignment: .topLeading)
        .background(StorePanel()).contentShape(Rectangle())
    }
}

/// A tool row inside its card: a muted wash while pressed, no scaling.
private struct LearningToolRowStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .background(configuration.isPressed ? JerreaderTheme.mutedSurface.opacity(0.7) : Color.clear)
            .animation(JerreaderMotion.quick, value: configuration.isPressed)
    }
}
