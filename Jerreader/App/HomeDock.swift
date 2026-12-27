import SwiftData
import SwiftUI
import UIKit
import GameController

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

// Lists receive the system inset, but a pushed page does not inherit
// the presenting list's margins. Apply this once at each list itself.
private struct PhoneDockListMargins: ViewModifier {
    @Environment(\.phoneDockInset) private var dockInset
    func body(content: Content) -> some View {
        content.contentMargins(.bottom, dockInset > 0 ? dockInset + 25 : nil, for: .scrollContent)
    }
}

extension View {
    func phoneDockListMargins() -> some View { modifier(PhoneDockListMargins()) }
}

extension EnvironmentValues {
    var storeReducedMotion: Bool {
        #if DEBUG
        let args = ProcessInfo.processInfo.arguments
        if args.contains("--jerreader-learning-ui-fixture") && args.contains("--jerreader-store-reduced") { return true }
        #endif
        return accessibilityReduceMotion
    }

    @Entry var dockSession: DockSession? = nil
}

@MainActor @Observable final class DockSession {
    var collapsed = false
    var reading = false
    var reviewing = false
    var tracking = false
    var allowed = false
    @ObservationIgnored var touched = false
    var reduced = false
    @ObservationIgnored private var timer: Task<Void, Never>?

    static var hardwareKeyboard: Bool {
        #if DEBUG && targetEnvironment(simulator)
        // UI automation can expose the host keyboard as a GCKeyboard even
        // while the system software keyboard is visible. This fixture asks
        // for touch-only input and leaves all other accessibility gates on.
        if ProcessInfo.processInfo.arguments.contains("--jerreader-touch-only") { return false }
        #endif
        return GCKeyboard.coalesced != nil
    }

    func idle() {
        timer?.cancel()
        guard allowed, !reading, !reviewing, !touched, !tracking, !collapsed else { return }
        timer = Task { @MainActor [weak self] in
            try? await Task.sleep(for: .milliseconds(4200))
            if !Task.isCancelled { self?.set(true) }
        }
    }

    func set(_ value: Bool) {
        if value && (!allowed || reading || reviewing || tracking || Self.hardwareKeyboard) { return }
        withAnimation(reduced ? nil : .interpolatingSpring(stiffness: 250, damping: 24)) {
            collapsed = value
        }
        idle()
    }
}

struct HomeDock: View {
    @Binding var selected: AppTab
    let session: DockSession
    @State private var over: AppTab?
    @GestureState private var trackingBead = false
    @Environment(\.scenePhase) private var dockPhase
    @Environment(\.storeReducedMotion) private var reduced
    let search: () -> Void
    @Environment(\.dynamicTypeSize) private var size
    @State private var large: AppTab?
    @State private var previewPress: AppTab?
    @Environment(\.modelContext) private var modelContext
    @State private var due = 0

    private func refreshBadge() {
        let counts = LearningStore.todayCounts(in: modelContext)
        due = counts.dueWords + counts.dueSentences
    }
    private var searchShape: RoundedRectangle {
        RoundedRectangle(cornerRadius: appearance.palette.radii.dock, style: .continuous)
    }
    var appearance = StoreAppearance()

    var body: some View {
        let small = session.collapsed && over == nil
        HStack(alignment: .bottom, spacing: small ? 0 : 12) {
            StoreDock(collapsed: small) {
                if small || over != nil {
                    ZStack {
                        if let over {
                            HStack(spacing: 0) {
                                ForEach(Array(AppTab.allCases.prefix(3)), id: \.self) { tab in
                                    Image(systemName: tab.symbol)
                                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                                        .background { if tab == over { StoreLens() } }
                                }
                            }.padding(5)
                        } else {
                            Image(systemName: selected.symbol).font(.system(size: 21, weight: .medium))
                                .id(selected).transition(.opacity)
                                .animation(reduced ? nil : .easeOut(duration: 0.22), value: selected)
                        }
                    }
                    .frame(width: small ? 50 : 272, height: small ? 50 : 62)
                    .foregroundStyle(appearance.palette.accent.storeColor)
                    .contentShape(Rectangle())
                    .accessibilityElement(children: .ignore).accessibilityLabel("展开底栏")
                    .accessibilityAddTraits(.isButton).accessibilityIdentifier("home-bead")
                    .accessibilityAction { session.set(false) }
                    .gesture(beadGesture)
                } else {
                HStack(spacing: 0) {
                    ForEach(Array(AppTab.allCases.prefix(3).enumerated()), id: \.offset) { index, tab in
                        control(tab, index: index)
                    }
                }.padding(5)
                }
            }
            .accessibilityElement(children: .contain)
            .accessibilityAddTraits(.isTabBar)
            .accessibilityIdentifier("home-tabs")
            #if DEBUG
            .accessibilityValue(Text("hardware=\(GCKeyboard.coalesced != nil ? 1 : 0) allowed=\(session.allowed ? 1 : 0)"),
                                isEnabled: ProcessInfo.processInfo.arguments.contains("--jerreader-touch-only"))
            #endif
            control(.search, index: 3).frame(width: small ? 0 : 62, height: small ? 0 : 62)
                .opacity(small ? 0 : 1).allowsHitTesting(!small).accessibilityHidden(small)
                .background {
                    if appearance.palette.sign == .inlay && !appearance.solid {
                        searchShape.fill(appearance.palette.homePaper.storeColor.opacity(appearance.dark ? 0.58 : 0.86))
                    }
                }
                .jerreaderGlass(in: searchShape, interactive: true) { view in
                    if appearance.solid { view.background(appearance.palette.homePaper.storeColor, in: searchShape) }
                    else {
                        view.background(appearance.palette.homePaper.storeColor.opacity(0.97), in: searchShape)
                            .background(.regularMaterial, in: searchShape)
                    }
                }
        }
        .frame(width: 346, height: 62, alignment: .bottomLeading)
        .coordinateSpace(name: "dock")
        .onChange(of: trackingBead) { _, active in if !active { cancelBead() } }
        .onChange(of: dockPhase) { _, phase in if phase != .active { cancelBead() } }
        .onDisappear { cancelBead() }
        .overlay(alignment: .bottom) {
            if let large {
                Label(large.rawValue, systemImage: large.symbol).font(.title3).padding()
                    .accessibilityElement(children: .combine)
                    .accessibilityIdentifier("home-tab-hint")
                    .background(.regularMaterial, in: RoundedRectangle(cornerRadius: appearance.palette.radii.panel, style: .continuous))
                    .fixedSize().offset(y: -76).allowsHitTesting(false)
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: .learningDataChanged)) { _ in refreshBadge() }
        .task(id: dockPhase) {
            while dockPhase == .active && !Task.isCancelled {
                refreshBadge()
                try? await Task.sleep(for: .seconds(30))
            }
        }
        .task(id: large) {
            guard large != nil else { return }
            try? await Task.sleep(for: .milliseconds(1600))
            if !Task.isCancelled { large = nil }
        }
        .accessibilityElement(children: .contain)
    }

    private func cancelBead() {
        guard session.tracking || over != nil else { return }
        over = nil
        session.tracking = false
        session.idle()
    }

    private var beadGesture: some Gesture {
        DragGesture(minimumDistance: 0, coordinateSpace: .named("dock"))
            .updating($trackingBead) { _, live, _ in live = true }
            .onChanged { value in
                session.tracking = true
                guard abs(value.translation.width) > 6 || over != nil else { return }
                let index = min(2, max(0, Int((value.location.x - 5) / (262 / 3))))
                let next = AppTab.allCases[index]
                if over != next {
                    UIImpactFeedbackGenerator(style: .light).impactOccurred()
                    withAnimation(reduced ? nil : .interpolatingSpring(stiffness: 260, damping: 26)) { over = next }
                }
            }
            .onEnded { _ in
                if let over, selected != over { selected = over }
                over = nil
                session.tracking = false
                session.set(false)
            }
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
                    .overlay(alignment: .topTrailing) {
                        if tab == .learning, due > 0 {
                            Text(due > 99 ? "99+" : String(due))
                                .font(.system(size: 10, weight: .bold)).monospacedDigit()
                                .foregroundStyle(appearance.palette.homePaper.storeColor)
                                .padding(.horizontal, 4).frame(minWidth: 16, minHeight: 16)
                                .background(appearance.palette.paperText.storeColor, in: Capsule())
                                .fixedSize().offset(x: 14, y: -4).accessibilityHidden(true)
                        }
                    }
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
            .accessibilityValue(tab == .search ? "搜索书籍" : "标签页，第 \(index + 1) 个，共 3 个" + (tab == .learning && due > 0 ? "，到期 \(due) 张" : ""))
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
                        if matches.isEmpty {
                            LibraryNoMatchView(title: "没有匹配的书籍", message: "请清除搜索文字，或换一个词。")
                                .padding(.horizontal, JerreaderSpacing.md)
                                .background(StorePanel())
                                .padding(.top, JerreaderSpacing.xl)
                        }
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

/// Observe this window without recognizing a gesture or publishing touch
/// events to the tab view. Scrolling and tap arbitration belong to its content.
struct DockTouchMonitor: UIViewRepresentable {
    let session: DockSession
    let scrollable: Bool

    func makeUIView(context: Context) -> Anchor {
        let view = Anchor()
        view.isUserInteractionEnabled = false
        view.accessibilityElementsHidden = true
        return view
    }

    func updateUIView(_ view: Anchor, context: Context) {
        view.monitor.session = session
        view.monitor.scrollable = scrollable
    }

    static func dismantleUIView(_ view: Anchor, coordinator: Void) {
        view.detach()
    }

    final class Anchor: UIView {
        let monitor = Observer(target: nil, action: nil)

        override func didMoveToWindow() {
            super.didMoveToWindow()
            guard monitor.view !== window else { return }
            detach()
            monitor.cancelsTouchesInView = false
            monitor.delaysTouchesBegan = false
            monitor.delaysTouchesEnded = false
            window?.addGestureRecognizer(monitor)
        }

        func detach() {
            monitor.view?.removeGestureRecognizer(monitor)
            monitor.releaseTouches()
        }
    }

    final class Observer: UIGestureRecognizer {
        weak var session: DockSession?
        var scrollable = false
        private var fingers = Set<UITouch>()
        private var origin = CGPoint.zero
        private var crossed = false

        override func canPrevent(_ other: UIGestureRecognizer) -> Bool { false }
        override func canBePrevented(by other: UIGestureRecognizer) -> Bool { false }

        override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent) {
            if fingers.isEmpty, let touch = touches.first {
                origin = touch.location(in: view)
                crossed = false
                session?.touched = true
                session?.idle()
            }
            fingers.formUnion(touches)
        }

        override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent) {
            guard scrollable, !crossed, fingers.count == 1, let touch = touches.first else { return }
            let point = touch.location(in: view)
            if origin.y - point.y > max(26, abs(point.x - origin.x)) {
                crossed = true
                session?.set(true)
            }
        }

        override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent) {
            fingers.subtract(touches)
            if fingers.isEmpty { releaseTouches(); state = .failed }
        }

        override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent) {
            releaseTouches()
            state = .failed
        }

        override func reset() {
            releaseTouches()
            super.reset()
        }

        func releaseTouches() {
            fingers.removeAll()
            if session?.touched == true {
                session?.touched = false
                session?.idle()
            }
        }
    }
}
