import Foundation

enum BookFormat: String, CaseIterable, Codable, Identifiable, Sendable {
    case epub
    case pdf
    case docx
    case text
    /// A comic (2.2.0): the library copy is a CBZ of the page images, or the
    /// PDF itself for a PDF comic; read by `ComicReaderViewController`.
    case comic

    var id: Self { self }

    init?(fileURL: URL) {
        switch fileURL.pathExtension.lowercased() {
        case "epub": self = .epub
        case "pdf": self = .pdf
        case "docx": self = .docx
        case "txt", "text": self = .text
        case "azw3", "mobi", "cbz": self = .comic
        default: return nil
        }
    }

    var displayName: String {
        switch self {
        case .epub: return "EPUB"
        case .pdf: return "PDF"
        case .docx: return "DOCX"
        case .text: return "TXT"
        case .comic: return "漫画"
        }
    }

    var systemImage: String {
        switch self {
        case .epub: return "books.vertical.fill"
        case .pdf: return "doc.richtext.fill"
        case .docx: return "doc.text.fill"
        case .text: return "text.document.fill"
        case .comic: return "photo.on.rectangle.angled"
        }
    }

    var usesReflowableReader: Bool {
        self != .pdf && self != .comic
    }

    var storedFileExtension: String {
        switch self {
        case .pdf: return "pdf"
        case .epub, .docx, .text: return "epub"
        case .comic: return "cbz"
        }
    }
}

extension BookRecord {
    var format: BookFormat {
        get { BookFormat(rawValue: sourceFormat) ?? .epub }
        set { sourceFormat = newValue.rawValue }
    }
}
