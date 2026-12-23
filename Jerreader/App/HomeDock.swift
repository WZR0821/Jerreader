import SwiftData
import SwiftUI
import UIKit

enum AppTab: String, Hashable, CaseIterable {
    case library = "书架", learning = "学习", settings = "设置", search = "搜索"

    var symbol: String {
        switch self {
        case .library: "books.vertical.fill"
        case .learning: "character.book.closed.fill"
        case .settings: "gearshape.fill"
        case .search: "magnifyingglass"
        }
    }
}

// The dock overlays the desk. Lists and the standard one-screen pages
// also need to be able to scroll their last control above it.
extension EnvironmentValues {
    @Entry var phoneDockInset: CGFloat = 0
}

struct HomeDock: View {
    @Binding var selected: AppTab
    let search: () -> Void
    @Environment(\.dynamicTypeSize) private var size
    @State private var large: AppTab?
    @State private var previewPress: AppTab?
    private var searchShape: RoundedRectangle {
        RoundedRectangle(cornerRadius: appearance.palette.radii.dock, style: .continuous)
    }
    var appearance = StoreAppearance()

    var body: some View {
        HStack(spacing: 12) {
            StoreDock(collapsed: false) {
                HStack(spacing: 0) {
                    ForEach(Array(AppTab.allCases.prefix(3).enumerated()), id: \.offset) { index, tab in
                        control(tab, index: index)
                    }
                }.padding(5)
            }
            .accessibilityElement(children: .contain)
            .accessibilityAddTraits(.isTabBar)
            .accessibilityIdentifier("home-tabs")
            control(.search, index: 3).frame(width: 62, height: 62)
                .background {
                    if appearance.palette.sign == .inlay && !appearance.solid {
                        searchShape.fill(appearance.palette.homePaper.storeColor.opacity(appearance.dark ? 0.58 : 0.86))
                    }
                }
                .jerreaderGlass(in: searchShape, interactive: true) { view in
                    if appearance.solid { view.background(appearance.palette.homePaper.storeColor, in: searchShape) }
                    else { view.background(.regularMaterial, in: searchShape) }
                }
        }
        .overlay(alignment: .bottom) {
            if let large {
                Label(large.rawValue, systemImage: large.symbol).font(.title3).padding()
                    .accessibilityElement(children: .combine)
                    .accessibilityIdentifier("home-tab-hint")
                    .background(.regularMaterial, in: RoundedRectangle(cornerRadius: appearance.palette.radii.panel, style: .continuous))
                    .fixedSize().offset(y: -76).allowsHitTesting(false)
            }
        }
        .task(id: large) {
            guard large != nil else { return }
            try? await Task.sleep(for: .milliseconds(1600))
            if !Task.isCancelled { large = nil }
        }
        .accessibilityElement(children: .contain)
    }

    private func control(_ tab: AppTab, index: Int) -> some View {
        let active = tab == selected
        return Button {
            // The lift ending a large-text preview is not a second selection.
            if previewPress == tab { previewPress = nil; return }
            large = nil
            if tab == .search { search() }
            else if tab != selected { selected = tab }
        } label: {
            VStack(spacing: 2) {
                Image(systemName: tab.symbol).font(.system(size: tab == .search ? 23 : 20, weight: .medium))
                if tab != .search {
                    Text(tab.rawValue).font(.system(size: 11, weight: .semibold))
                        .foregroundStyle(appearance.palette.text.storeColor)
                }
            }
            .foregroundStyle(active ? appearance.palette.accent.storeColor : appearance.palette.text.storeColor)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background { if active { StoreLens() } }
            .contentShape(Rectangle())
        }.buttonStyle(.plain)
            .accessibilityLabel(tab.rawValue)
            .accessibilityValue(tab == .search ? "搜索书籍" : "标签页，第 \(index + 1) 个，共 3 个")
            .accessibilityAddTraits(active ? .isSelected : [])
            .accessibilityIdentifier("dock-" + tab.rawValue)
            .focusable()
            .simultaneousGesture(LongPressGesture(minimumDuration: 0.45).onEnded { _ in
                if size.isAccessibilitySize {
                    previewPress = tab
                    large = tab
                }
            })
            .simultaneousGesture(DragGesture(minimumDistance: 0).onEnded { _ in
                // The button action may run after the gesture callback on the same lift.
                DispatchQueue.main.async { previewPress = nil }
            })
    }
}

struct HomeBookSearch: View {
    @Query(sort: \BookRecord.lastOpenedAt, order: .reverse) private var books: [BookRecord]
    @FocusState private var focused: Bool
    @State private var text = ""
    let dismiss: () -> Void
    let open: (UUID) -> Void
    var appearance = StoreAppearance()
    private var query: String { text.trimmingCharacters(in: .whitespacesAndNewlines) }

    var body: some View {
        VStack(spacing: 0) {
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 6) {
                    if query.isEmpty {
                        let rows = books.filter { $0.lastOpenedAt != nil && !$0.homeVolume.finished }
                        section("在读", books: rows)
                        if rows.isEmpty { Text("还没有在读的书").padding() }
                    } else {
                        let matches = books.filter { $0.matchesShelfSearch(query) }
                        ForEach(LibraryShelfKind.allCases) { kind in
                            let group = matches.filter { LibraryShelfKind(sourceFormat: $0.sourceFormat) == kind }
                            if !group.isEmpty { section(kind.title, books: group) }
                        }
                        if matches.isEmpty { Text("没有匹配的书籍").padding() }
                    }
                }.padding(.horizontal, 16)
            }.scrollDismissesKeyboard(.interactively)
            HStack {
                HStack {
                    Image(systemName: "magnifyingglass")
                    TextField("搜索书名、作者、系列、文件夹或标签", text: $text)
                        .focused($focused).submitLabel(.search).autocorrectionDisabled()
                        .accessibilityIdentifier("home-search")
                    if !text.isEmpty {
                        Button { text = "" } label: { Image(systemName: "xmark.circle.fill") }.accessibilityLabel("清除搜索")
                    }
                }.padding(.horizontal, 14).frame(minHeight: 46).background(StorePanel(radius: appearance.palette.radii.searchField))
                Button("取消", action: dismiss).frame(minWidth: 44, minHeight: 44)
            }.padding(.horizontal, 14).padding(.vertical, 8)
        }.frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(JerreaderCanvasBackground()).foregroundStyle(appearance.palette.text.storeColor)
            .defaultFocus($focused, true)
            .background {
                SearchPresentationFocus { focused = true }
                    .frame(width: 0, height: 0)
                    .allowsHitTesting(false)
                    .accessibilityHidden(true)
            }
            .accessibilityAction(.escape, dismiss)
    }

    @ViewBuilder private func section(_ title: String, books: [BookRecord]) -> some View {
        Text(title).font(.headline).padding(.vertical, 4)
        let p = appearance.palette
        let row = RoundedRectangle(cornerRadius: p.radii.searchRow, style: .continuous)
        let cover = JerreaderRadius.inner(outer: p.radii.searchRow, gap: 5, floor: p.theme)
        ForEach(books) { book in
            Button { open(book.id) } label: {
                HStack {
                    LibraryBookCoverView(book: book).frame(width: 31, height: 44)
                        .clipShape(RoundedRectangle(cornerRadius: cover, style: .continuous))
                    VStack(alignment: .leading, spacing: 2) {
                        Text(book.title).font(.subheadline.bold()).lineLimit(1)
                        Text(book.author).font(.caption).foregroundStyle(appearance.palette.text.storeColor.opacity(0.88)).lineLimit(1)
                    }
                    Spacer()
                    Image(systemName: "chevron.right")
                }.padding(.vertical, 5).padding(.horizontal, 5)
                    .contentShape(row).background(StorePanel(radius: p.radii.searchRow))
            }.buttonStyle(.plain)
        }
    }
}

extension BookRecord {
    func matchesShelfSearch(_ query: String) -> Bool {
        query.isEmpty || title.localizedCaseInsensitiveContains(query) || author.localizedCaseInsensitiveContains(query)
            || category.localizedCaseInsensitiveContains(query) || series.localizedCaseInsensitiveContains(query)
            || tags.contains { $0.localizedCaseInsensitiveContains(query) }
    }
}

/// A system search tab can attach its field before the old tab resigns
/// keyboard focus. Request it once when presentation has actually completed.
private struct SearchPresentationFocus: UIViewControllerRepresentable {
    let request: @MainActor () -> Void

    final class Controller: UIViewController {
        var request: (@MainActor () -> Void)?

        override func viewDidAppear(_ animated: Bool) {
            super.viewDidAppear(animated)
            request?()
        }
    }

    func makeUIViewController(context: Context) -> Controller {
        let controller = Controller()
        controller.request = request
        return controller
    }

    func updateUIViewController(_ controller: Controller, context: Context) {
        controller.request = request
    }
}
