#if DEBUG
import SwiftUI
import UIKit

/// 2.10.0 R2: a debug-only page that draws every symbol the app uses in a grid,
/// so the Android grid (A7) can be laid beside it cell by cell. Opened with
/// `--jerreader-icon-gallery`; `--jerreader-icon-gallery-page=<n>` picks the page
/// (30 symbols a page, 1-based). Each cell: the name, a source tag (共用 = the
/// shared drawing of JerreaderIcons.swift, SF = the system symbol), then the
/// symbol at 24 pt regular, 17 pt regular and 17 pt semibold. The order is the one
/// of the icon list in notes R2-c1-icons (A: real SF where Android draws its own,
/// B: shared drawings, C: concepts that differ).
enum IconGalleryList {
    static let groupA: [String] = [
        "arrow.clockwise", "arrow.counterclockwise", "arrow.left.arrow.right", "doc.on.doc", "gearshape",
        "star", "star.fill", "star.slash", "speaker.wave.2", "stop.fill", "sparkle.magnifyingglass",
        "highlighter", "pencil.line", "pencil", "character.book.closed", "quote.opening",
        "circle.lefthalf.filled", "photo", "crop", "eye", "eye.slash", "xmark.circle", "xmark.circle.fill",
        "textformat.size.smaller", "books.vertical", "arrow.right", "arrow.up", "arrow.up.right",
        "chevron.up", "chevron.right", "chevron.left", "chevron.down", "checkmark", "checkmark.circle.fill",
        "circle", "checklist", "list.bullet.rectangle", "list.bullet", "magnifyingglass", "text.magnifyingglass",
        "bookmark", "note.text", "trash", "ellipsis", "ellipsis.circle", "square.and.arrow.up", "sparkles",
        "person.crop.circle.badge.checkmark", "questionmark.circle", "exclamationmark.triangle",
        "externaldrive.badge.exclamationmark", "character.bubble",
    ]
    static let groupB: [String] = [
        "books.vertical.fill", "character.book.closed.fill", "gearshape.fill", "clock", "clock.arrow.circlepath",
        "chart.line.uptrend.xyaxis", "square.grid.2x2.fill", "folder", "folder.fill", "arrow.up.arrow.down",
        "plus", "xmark", "slider.horizontal.3", "paintpalette.fill", "PALETTE_FILLED", "textformat", "textformat.size",
        "doc.richtext", "doc.text.fill", "text.document.fill", "book.closed", "lock", "checkmark.shield",
        "externaldrive", "EXTERNAL_DRIVE_FILLED", "hand.raised", "HAND_FILLED", "SPARKLES", "info.circle",
        "arrow.down.to.line", "square.and.arrow.down", "rectangle.on.rectangle", "text.quote", "chart.bar",
        "photo.fill", "character.bubble.fill", "bubble.left.fill", "bookmark.fill", "chevron.forward",
        "chevron.up.chevron.down", "chevron.backward.2", "chevron.forward.2", "checkmark.circle",
    ]
    static let groupC: [String] = [
        "sun.max", "timer", "arrow.forward.circle", "apple.logo", "network", "textformat.abc", "text.alignleft",
        "line.3.horizontal.decrease.circle", "bolt.horizontal.circle", "arrow.clockwise.circle", "play.fill",
        "book.pages.fill", "lock.shield", "photo.on.rectangle.angled", "rectangle.split.2x1",
        "laptopcomputer.and.iphone", "text.line.magnify", "folder.badge.plus", "waveform", "wifi.slash", "cpu",
        "keyboard", "selection.pin.in.out", "rectangle.stack", "rectangle.portrait.on.rectangle.portrait",
        "rectangle.inset.filled.and.person.filled", "externaldrive.badge.timemachine",
        "exclamationmark.book.closed.fill", "lock.doc.fill", "text.book.closed.fill", "square.and.arrow.down.fill",
    ]

    struct Entry: Identifiable {
        let name: String
        let group: String
        var id: String { name }
    }

    static var all: [Entry] {
        var seen = Set<String>()
        var result: [Entry] = []
        for (group, names) in [("A", groupA), ("B", groupB), ("C", groupC)] {
            for name in names where seen.insert(name).inserted {
                result.append(Entry(name: name, group: group))
            }
        }
        return result
    }

    static let pageSize = 30

    static var pageCount: Int { (all.count + pageSize - 1) / pageSize }

    static func page(_ number: Int) -> [Entry] {
        let entries = all
        let start = max(0, (number - 1) * pageSize)
        guard start < entries.count else { return [] }
        return Array(entries[start ..< min(entries.count, start + pageSize)])
    }

    static var requestedPage: Int? {
        let arguments = ProcessInfo.processInfo.arguments
        guard arguments.contains("--jerreader-icon-gallery") else { return nil }
        for argument in arguments where argument.hasPrefix("--jerreader-icon-gallery-page=") {
            return Int(argument.dropFirst("--jerreader-icon-gallery-page=".count)) ?? 1
        }
        return 1
    }
}

struct IconGalleryView: View {
    let page: Int

    private let columns = Array(repeating: GridItem(.flexible(), spacing: 6), count: 3)

    var body: some View {
        VStack(spacing: 6) {
            HStack {
                Text("图标画廊 \(page)/\(IconGalleryList.pageCount)")
                    .font(.system(size: 13, weight: .semibold))
                Spacer()
                Text("24 常规｜17 常规｜17 半粗")
                    .font(.system(size: 10))
                    .foregroundStyle(.secondary)
            }
            .padding(.horizontal, 12)
            LazyVGrid(columns: columns, spacing: 6) {
                ForEach(IconGalleryList.page(page)) { entry in
                    IconGalleryCell(entry: entry)
                }
            }
            .padding(.horizontal, 10)
            Spacer(minLength: 0)
        }
        .padding(.top, 54)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
        .background(Color(.systemBackground))
        .accessibilityIdentifier("icon-gallery")
    }
}

private struct IconGalleryCell: View {
    let entry: IconGalleryList.Entry

    /// SF when the app falls through to the system symbol; 共用 when it draws its own.
    private var isShared: Bool {
        let drawn = JerreaderIconImage.image(entry.name)
        guard let system = UIImage(systemName: entry.name) else { return true }
        return drawn.pngData() != system.pngData()
    }

    private var exists: Bool { UIImage(systemName: entry.name) != nil || isShared }

    var body: some View {
        VStack(spacing: 4) {
            Text(entry.name)
                .font(.system(size: 8, design: .monospaced))
                .lineLimit(1)
                .minimumScaleFactor(0.6)
            Text("\(entry.group)·\(isShared ? "共用" : "SF")")
                .font(.system(size: 8))
                .foregroundStyle(.secondary)
            HStack(spacing: 10) {
                glyph(size: 24, weight: .regular)
                glyph(size: 17, weight: .regular)
                glyph(size: 17, weight: .semibold)
            }
            .frame(height: 28)
        }
        .padding(.vertical, 5)
        .padding(.horizontal, 3)
        .frame(maxWidth: .infinity)
        .background(RoundedRectangle(cornerRadius: 8).fill(Color(.secondarySystemBackground)))
    }

    @ViewBuilder
    private func glyph(size: CGFloat, weight: Font.Weight) -> some View {
        if !exists {
            Text("?").font(.system(size: size * 0.7)).foregroundStyle(.red)
        } else if isShared {
            JerreaderSymbol(name: entry.name, size: size)
        } else {
            Image(systemName: entry.name).font(.system(size: size, weight: weight))
        }
    }
}
#endif
