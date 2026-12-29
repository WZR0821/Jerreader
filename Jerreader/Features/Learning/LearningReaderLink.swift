import SwiftData
import SwiftUI
import UIKit

// 2.7.0: what the learning screens share to go back into a book ("回到原文",
// "继续读"), to show a comic crop, and to mark a word inside its sentence.

// MARK: - Environment

private struct LearningTranslationSettingsKey: EnvironmentKey {
    static var defaultValue: TranslationSettingsStore? { nil }
}

private struct LearningHidesOpenSourceKey: EnvironmentKey {
    static var defaultValue: Bool { false }
}

private struct LearningOpenLibraryKey: EnvironmentKey {
    static var defaultValue: (() -> Void)? { nil }
}

extension EnvironmentValues {
    /// The translation settings the reader opened from a learning screen needs.
    var learningTranslationSettings: TranslationSettingsStore? {
        get { self[LearningTranslationSettingsKey.self] }
        set { self[LearningTranslationSettingsKey.self] = newValue }
    }

    /// Set inside the reader's own sheets: 回到原文 would open a book over the book.
    var learningHidesOpenSource: Bool {
        get { self[LearningHidesOpenSourceKey.self] }
        set { self[LearningHidesOpenSourceKey.self] = newValue }
    }

    /// 去书架 on 今天's guide card.
    var learningOpenLibrary: (() -> Void)? {
        get { self[LearningOpenLibraryKey.self] }
        set { self[LearningOpenLibraryKey.self] = newValue }
    }
}

// MARK: - Going back into a book

/// Open a book from a learning screen: at a saved place (`locatorJSON`, a
/// comic's page locator), flashing a comic balloon's region, or where the
/// reader left off (all nil).
struct LearningReaderRequest: Identifiable, Equatable {
    let id = UUID()
    var bookID: UUID
    var locatorJSON: String?
    var pageIndex: Int?
    var region: LearningRegion?
}

enum LearningSourceAccess {
    /// 回到原文 shows only when the book is still on the shelf and the place
    /// is known (SPEC §1.3).
    static func canOpen(bookID: UUID?, locatorJSON: String?, pageIndex: Int? = nil, shelfIDs: Set<UUID>) -> Bool {
        guard let bookID, shelfIDs.contains(bookID) else { return false }
        return locatorJSON?.isEmpty == false || (pageIndex ?? -1) >= 0
    }
}

private struct LearningReaderCoverModifier: ViewModifier {
    @Binding var request: LearningReaderRequest?
    @Environment(\.modelContext) private var modelContext
    @Environment(\.learningTranslationSettings) private var settings

    func body(content: Content) -> some View {
        content.fullScreenCover(item: $request) { request in
            cover(request).environment(\.phoneDockInset, 0)
        }
    }

    @ViewBuilder
    private func cover(_ request: LearningReaderRequest) -> some View {
        let bookID = request.bookID
        let book = (try? modelContext.fetch(
            FetchDescriptor<BookRecord>(predicate: #Predicate { $0.id == bookID })
        ))?.first
        if let book {
#if DEBUG
            if ProcessInfo.processInfo.arguments.contains("--jerreader-learning-ui-fixture") &&
                !ProcessInfo.processInfo.arguments.contains("--jerreader-restore-test-source") &&
                !["book-direct", "book-reimport"].contains(ProcessInfo.processInfo.environment["JERREADER_QUIZ_REPLAY"] ?? "") {
                LearningReaderStub(book: book, request: request)
            } else {
                EPUBReaderScreen(
                    book: book, modelContext: modelContext,
                    translationSettings: settings ?? TranslationSettingsStore(),
                    initialLocatorJSON: request.locatorJSON, initialComicPage: request.pageIndex, flashRegion: request.region
                )
            }
#else
            EPUBReaderScreen(
                book: book, modelContext: modelContext,
                translationSettings: settings ?? TranslationSettingsStore(),
                initialLocatorJSON: request.locatorJSON, initialComicPage: request.pageIndex, flashRegion: request.region
            )
#endif
        } else {
            VStack {
                ContentUnavailableView("这本书已不在书架上", systemImage: "books.vertical")
                Button("返回") { self.request = nil }.padding()
            }
        }
    }
}

extension View {
    /// Presents the reader over a learning screen for `request`.
    func learningReaderCover(_ request: Binding<LearningReaderRequest?>) -> some View {
        modifier(LearningReaderCoverModifier(request: request))
    }
}

#if DEBUG
/// The UI-test fixture's books are not real publications: this stands in for
/// the reader and states where it was asked to open.
private struct LearningReaderStub: View {
    @Environment(\.dismiss) private var dismiss
    let book: BookRecord
    let request: LearningReaderRequest

    var body: some View {
        VStack(spacing: 12) {
            Text("阅读器").font(.headline)
            Text(book.title).accessibilityIdentifier("learning-reader-stub-title")
            Text("位置 \(request.locatorJSON ?? "上次位置")")
                .accessibilityIdentifier("learning-reader-stub-locator")
            Text("页 \(request.pageIndex.map { String($0 + 1) } ?? "-") 区域 \(request.region?.jsonString ?? "-")")
                .accessibilityIdentifier("learning-reader-stub-region")
            Button("关闭") { dismiss() }
                .accessibilityIdentifier("learning-reader-stub-close")
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(JerreaderCanvasBackground())
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("learning-reader-stub")
    }
}
#endif

// MARK: - Crops

@MainActor
private enum LearningCropCache {
    static let images = NSCache<NSString, UIImage>()
}

/// A comic crop from `LearningMedia`, loaded off the main thread.
private struct LearningCropLoader: ViewModifier {
    let fileName: String
    @Binding var image: UIImage?

    func body(content: Content) -> some View {
        content.task(id: fileName) {
            if let cached = LearningCropCache.images.object(forKey: fileName as NSString) {
                image = cached
                return
            }
            let url = LearningStore.cropURL(forFileName: fileName)
            let data = await Task.detached(priority: .utility) { try? Data(contentsOf: url) }.value
            guard !Task.isCancelled, let data, let loaded = UIImage(data: data) else { image = nil; return }
            LearningCropCache.images.setObject(loaded, forKey: fileName as NSString)
            image = loaded
        }
    }
}

/// The whole crop, full width and at most `maxHeight` tall.
struct LearningCropImage: View {
    let fileName: String
    var maxHeight: CGFloat = 180
    var identifier = "learning-crop"
    @State private var image: UIImage?

    var body: some View {
        Group {
            if let image {
                Image(uiImage: image)
                    .resizable()
                    .scaledToFit()
                    .frame(maxWidth: .infinity, maxHeight: maxHeight)
                    .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
                    .overlay {
                        RoundedRectangle(cornerRadius: 10, style: .continuous)
                            .strokeBorder(JerreaderTheme.line, lineWidth: 0.5)
                    }
            } else {
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .fill(JerreaderTheme.mutedSurface)
                    .frame(maxWidth: .infinity)
                    .frame(height: min(maxHeight, 90))
            }
        }
        .modifier(LearningCropLoader(fileName: fileName, image: $image))
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("漫画裁图")
        .accessibilityIdentifier(identifier)
    }
}

/// The 44×44 thumbnail on a row, rounded.
struct LearningCropThumbnail: View {
    let fileName: String
    var side: CGFloat = 44
    @State private var image: UIImage?

    var body: some View {
        Group {
            if let image {
                Image(uiImage: image).resizable().scaledToFill()
            } else {
                JerreaderTheme.mutedSurface
            }
        }
        .frame(width: side, height: side)
        .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
        .overlay {
            RoundedRectangle(cornerRadius: 8, style: .continuous)
                .strokeBorder(JerreaderTheme.line, lineWidth: 0.5)
        }
        .modifier(LearningCropLoader(fileName: fileName, image: $image))
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("裁图")
        .accessibilityIdentifier("learning-crop-thumbnail")
    }
}

// MARK: - A word inside its sentence

enum LearningSentenceMarkup {
    /// The sentence with the word as written there (`surface`) on a tinted
    /// ground; with no surface, the word's own form in bold wherever it occurs.
    static func attributed(_ sentence: String, surface: String?, word: String) -> AttributedString {
        var text = AttributedString(sentence)
        if let surface = surface?.trimmingCharacters(in: .whitespacesAndNewlines), !surface.isEmpty,
           let range = text.range(of: surface)
        {
            text[range].backgroundColor = JerreaderTheme.accent.opacity(0.22)
            return text
        }
        let needle = word.trimmingCharacters(in: .whitespacesAndNewlines)
        if !needle.isEmpty {
            // Ranges of the plain string first; the attributes go on after.
            var ranges: [Range<AttributedString.Index>] = []
            var from = sentence.startIndex
            while from < sentence.endIndex,
                  let found = sentence.range(of: needle, range: from ..< sentence.endIndex)
            {
                if let lower = AttributedString.Index(found.lowerBound, within: text),
                   let upper = AttributedString.Index(found.upperBound, within: text)
                {
                    ranges.append(lower ..< upper)
                }
                from = found.upperBound
            }
            for range in ranges {
                text[range].font = .system(.body, design: .serif, weight: .bold)
            }
        }
        return text
    }
}

struct LearningSentenceText: View {
    let sentence: String
    var surface: String?
    var word: String

    var body: some View {
        Text(LearningSentenceMarkup.attributed(sentence, surface: surface, word: word))
            .font(.system(.body, design: .serif))
            .fixedSize(horizontal: false, vertical: true)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.leading, 12)
            .overlay(alignment: .leading) {
                Capsule()
                    .fill(JerreaderTheme.accent.opacity(0.35))
                    .frame(width: 3)
                    .accessibilityHidden(true)
            }
    }
}

// MARK: - Buttons and rows

/// An outlined capsule: 继续读, 练这本, 回到原文.
struct LearningOutlineButtonStyle: ButtonStyle {
    @Environment(\.isEnabled) private var enabled
    var compact = false

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(compact ? .footnote.weight(.semibold) : .subheadline.weight(.semibold))
            .foregroundStyle(JerreaderTheme.text)
            .lineLimit(1)
            .minimumScaleFactor(0.85)
            .padding(.horizontal, compact ? 11 : 14)
            .frame(minHeight: compact ? 34 : 40)
            .background {
                Capsule().strokeBorder(JerreaderTheme.accent.opacity(0.55), lineWidth: 1)
            }
            .contentShape(Capsule())
            .scaleEffect(configuration.isPressed ? 0.97 : 1)
            .opacity(enabled ? (configuration.isPressed ? 0.75 : 1) : 0.4)
    }
}

/// A row that slides left to show 删除, for lists inside a scroll view (where
/// `swipeActions` does not exist). VoiceOver gets 删除 as an action.
private struct LearningSwipeDeleteModifier: ViewModifier {
    let label: String
    let action: () -> Void
    @State private var offset: CGFloat = 0
    private let reveal: CGFloat = 84

    func body(content: Content) -> some View {
        ZStack(alignment: .trailing) {
            content
                .offset(x: offset)
                .simultaneousGesture(
                    DragGesture(minimumDistance: 16)
                        .onChanged { value in
                            guard abs(value.translation.width) > abs(value.translation.height) * 1.4 else { return }
                            offset = min(0, max(-reveal, (offset == -reveal ? -reveal : 0) + value.translation.width))
                        }
                        .onEnded { value in
                            let horizontal = abs(value.translation.width) > abs(value.translation.height) * 1.4
                            withAnimation(JerreaderMotion.quick) {
                                if horizontal, value.translation.width < -36 {
                                    offset = -reveal
                                } else if horizontal, value.translation.width > 20 {
                                    offset = 0
                                } else if offset > -reveal / 2 {
                                    offset = 0
                                } else {
                                    offset = -reveal
                                }
                            }
                        }
                )

            // On top of the row, and only in the tree while the row is slid open: a
            // closed row has no invisible 删除 for VoiceOver or a UI test to find.
            if offset < -8 {
                Button(role: .destructive) {
                    withAnimation(JerreaderMotion.quick) { offset = 0 }
                    action()
                } label: {
                    Text(label)
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(Color.white)
                        .frame(width: reveal - 10, height: 40)
                        .background(JerreaderTheme.vermilion, in: Capsule())
                        .contentShape(Capsule())
                }
                .buttonStyle(.plain)
                .frame(width: reveal)
                .zIndex(1)
            }
        }
        .accessibilityAction(named: Text(label), action)
    }
}

extension View {
    func learningSwipeDelete(_ label: String = "删除", perform action: @escaping () -> Void) -> some View {
        modifier(LearningSwipeDeleteModifier(label: label, action: action))
    }
}
