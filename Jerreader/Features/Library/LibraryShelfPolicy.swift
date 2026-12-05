import Foundation

/// The shelf's two sections (2.5.0): 书籍 and 漫画. A book's section follows
/// its `sourceFormat` alone, so nothing in SwiftData or on disk moves when a
/// PDF switches 按漫画阅读. Android `LibraryShelfKind`; both sides run the
/// cases in shared/parity/library_shelf.json.
enum LibraryShelfKind: String, CaseIterable, Identifiable, Hashable, Sendable {
    case books
    case comics

    /// Where the shelf remembers the section it showed last.
    static let storageKey = "library.shelfKind"

    var id: Self { self }

    init(sourceFormat: String) {
        let normalized = sourceFormat.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        self = normalized == BookFormat.comic.rawValue ? .comics : .books
    }

    init(storageValue: String?) {
        self = storageValue.flatMap(LibraryShelfKind.init(rawValue:)) ?? .books
    }

    var other: LibraryShelfKind { self == .books ? .comics : .books }

    /// The shelf switch: 书籍 / 漫画.
    var title: String { self == .books ? "书籍" : "漫画" }

    /// The grid's section title.
    var allItemsTitle: String { self == .books ? "所有书籍" : "所有漫画" }

    /// The first folder chip and the menu's "no folder" entry.
    var allFolderTitle: String { self == .books ? "全部书籍" : "全部漫画" }

    var noMatchTitle: String { self == .books ? "没有匹配的书籍" : "没有匹配的漫画" }

    /// The empty shelf's button and the import sheet's title.
    var importTitle: String { self == .books ? "导入书籍" : "导入漫画" }

    var batchTitle: String { self == .books ? "批量整理书籍" : "批量整理漫画" }

    var batchSelectionTitle: String { self == .books ? "选择书籍" : "选择漫画" }

    var emptyTitle: String { self == .books ? "把下一本书放进来" : "把下一本漫画放进来" }

    var emptyMessage: String {
        switch self {
        case .books:
            return "导入 EPUB、PDF、DOCX 或 TXT。"
        case .comics:
            return "导入 AZW3、MOBI、CBZ，或一页一张图的 EPUB、PDF。"
        }
    }

    /// The shared icon key of the shelf switch.
    var icon: String { self == .books ? "BOOKS" : "PHOTO_FILLED" }

    /// The shelf switch's accessibility identifiers.
    var identifier: String { "library.shelfKind.\(rawValue)" }
}

/// A format button of the import sheet (2.5.0). Android `LibraryImportChoice`.
enum LibraryImportChoice: String, CaseIterable, Identifiable, Sendable {
    case all
    case epub
    case pdf
    case docx
    case txt
    case azw3
    case mobi
    case cbz
    /// 截图成册 (2.6.0): pictures (several at a time, from the photos or
    /// Files) made into a comic or added to one. Not a file format, so 全部
    /// leaves it out.
    case screenshots

    var id: Self { self }

    /// Whether 全部 takes this format's files.
    var isInAll: Bool { self != .all && self != .screenshots }

    var title: String {
        switch self {
        case .all: return "全部"
        case .epub: return "EPUB"
        case .pdf: return "PDF"
        case .docx: return "DOCX"
        case .txt: return "TXT"
        case .azw3: return "AZW3"
        case .mobi: return "MOBI"
        case .cbz: return "CBZ"
        case .screenshots: return "截图／图片"
        }
    }
}

/// The shelf and import rules of 2.5.0 that both apps must agree on, kept
/// free of UI so shared/parity/library_shelf.json can run them on both sides.
enum LibraryShelfPolicy {
    /// The 格式 key of a comic whose library copy is the PDF itself.
    static let comicPDFKey = "comic-pdf"
    /// The 格式 key of a comic made into pictures (from AZW3, MOBI, CBZ or EPUB).
    static let comicImagesKey = "comic-images"

    private static let formatOrder = ["epub", "pdf", "docx", "txt", comicImagesKey, comicPDFKey]

    /// The import sheet's buttons on `shelf`, in order.
    static func importChoices(for shelf: LibraryShelfKind) -> [LibraryImportChoice] {
        switch shelf {
        case .books: return [.all, .epub, .pdf, .docx, .txt]
        case .comics: return [.all, .epub, .pdf, .azw3, .mobi, .cbz, .screenshots]
        }
    }

    /// The file name extensions `choice` takes on `shelf`, lower case.
    static func acceptedExtensions(_ choice: LibraryImportChoice, on shelf: LibraryShelfKind) -> [String] {
        switch choice {
        case .all:
            return importChoices(for: shelf)
                .filter(\.isInAll)
                .flatMap { acceptedExtensions($0, on: shelf) }
        case .epub: return ["epub"]
        case .pdf: return ["pdf"]
        case .docx: return ["docx"]
        case .txt: return ["txt", "text"]
        case .azw3: return ["azw3"]
        case .mobi: return ["mobi"]
        case .cbz: return ["cbz"]
        case .screenshots: return ["png", "jpg", "jpeg", "webp", "heic", "heif", "gif", "bmp"]
        }
    }

    /// Whether a picked file's name fits `choice`. Android's picker can only
    /// let AZW3 and MOBI through as unknown binary data, so the name decides
    /// there; iOS asks the same of a file its picker already filtered.
    static func accepts(fileName: String, choice: LibraryImportChoice, on shelf: LibraryShelfKind) -> Bool {
        let extensionText = fileExtension(of: fileName)
        return !extensionText.isEmpty && acceptedExtensions(choice, on: shelf).contains(extensionText)
    }

    /// "这不是 AZW3 文件，请重新选择。"
    static func wrongFileMessage(_ choice: LibraryImportChoice, on shelf: LibraryShelfKind) -> String {
        if choice == .screenshots { return "这不是图片文件，请重新选择。" }
        let names: String
        if choice == .all {
            let titles = importChoices(for: shelf).filter(\.isInAll).map(\.title)
            names = titles.dropLast().joined(separator: "、") + " 或 " + (titles.last ?? "")
        } else {
            names = choice.title
        }
        return "这不是 \(names) 文件，请重新选择。"
    }

    /// An EPUB or PDF picked on 漫画 is read as a comic.
    static func importsAsComic(on shelf: LibraryShelfKind) -> Bool {
        shelf == .comics
    }

    /// The key of the ⋯ menu's 格式 filter for a book.
    static func formatKey(sourceFormat: String, libraryFileName: String) -> String {
        let format = sourceFormat.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if format == BookFormat.comic.rawValue {
            return libraryFileName.lowercased().hasSuffix(".pdf") ? comicPDFKey : comicImagesKey
        }
        return format == "text" ? "txt" : format
    }

    static func formatLabel(_ key: String) -> String {
        switch key {
        case "epub": return "EPUB"
        case "pdf", comicPDFKey: return "PDF"
        case "docx": return "DOCX"
        case "txt": return "TXT"
        case comicImagesKey: return "AZW3、MOBI、CBZ、EPUB"
        default: return key.uppercased()
        }
    }

    /// The 格式 group of the ⋯ menu: the keys this section holds, in a fixed
    /// order, and none at all when there are fewer than two to choose between.
    static func formatOptions(_ keys: [String]) -> [String] {
        let distinct = Set(keys)
        guard distinct.count >= 2 else { return [] }
        func rank(_ key: String) -> Int { formatOrder.firstIndex(of: key) ?? Int.max }
        return distinct.sorted { lhs, rhs in
            let left = rank(lhs)
            let right = rank(rhs)
            return left != right ? left < right : lhs < rhs
        }
    }

    /// 漫画里有 N 个结果: shown only when this section found nothing and the
    /// other did. Both counts are of books matching the search words alone,
    /// with neither section's folder or format filter applied.
    static func searchHint(on shelf: LibraryShelfKind, currentCount: Int, otherCount: Int) -> String? {
        guard currentCount == 0, otherCount > 0 else { return nil }
        return "\(shelf.other.title)里有 \(otherCount) 个结果"
    }

    /// 这本是图片版，已放进漫画: an EPUB imported on 书籍, not chosen as a
    /// comic, that the importer found to be one page per picture.
    static func importNotice(
        shelfAtImport: LibraryShelfKind,
        chosenAsComic: Bool,
        sourceFileName: String,
        importedSourceFormat: String
    ) -> String? {
        guard shelfAtImport == .books,
              !chosenAsComic,
              fileExtension(of: sourceFileName) == "epub",
              LibraryShelfKind(sourceFormat: importedSourceFormat) == .comics
        else { return nil }
        return "这本是图片版，已放进漫画"
    }

    /// 已移到漫画 / 已移到书籍, once 按漫画阅读 moved a PDF to the other section.
    static func moveNotice(from oldSourceFormat: String, to newSourceFormat: String) -> String? {
        let destination = LibraryShelfKind(sourceFormat: newSourceFormat)
        guard LibraryShelfKind(sourceFormat: oldSourceFormat) != destination else { return nil }
        return "已移到\(destination.title)"
    }

    /// The text after the last dot, lower case; empty without one. Plain
    /// string rules, as Kotlin's `substringAfterLast`, rather than
    /// `URL.pathExtension`.
    private static func fileExtension(of fileName: String) -> String {
        guard let dot = fileName.lastIndex(of: ".") else { return "" }
        return String(fileName[fileName.index(after: dot)...]).lowercased()
    }
}
