import Foundation

enum ReaderError: LocalizedError {
    case missingBookFile
    case invalidEPUB
    case invalidPDF
    case invalidComic
    case unsupportedFormat
    case protectedPublication
    case navigatorUnavailable
    case openInterrupted
    case openTimedOut

    static let restoreHint = "请保留书架记录，到「设置 → 备份与恢复」选择含这本书的完好备份。"

    var errorDescription: String? {
        switch self {
        case .missingBookFile:
            return "找不到这本书的本地副本。" + Self.restoreHint
        case .invalidEPUB:
            return "这本 EPUB 无法解析，文件可能已经损坏或不符合 EPUB 标准。" + Self.restoreHint
        case .invalidPDF:
            return "这本 PDF 无法解析，文件可能已经损坏。" + Self.restoreHint
        case .invalidComic:
            return "这本漫画无法打开，文件可能已经损坏。" + Self.restoreHint
        case .unsupportedFormat:
            return "当前阅读器无法打开这种文档格式。"
        case .protectedPublication:
            return "这本书受 DRM 保护，Jerreader不会尝试绕过保护。"
        case .navigatorUnavailable:
            return "阅读器没有成功启动，请关闭后重试。"
        case .openInterrupted:
            return "打开过程被系统中断，请点“重新打开”。"
        case .openTimedOut:
            return "打开时间过长，Jerreader已停止本次等待。请点“重新打开”。如果仍然失败，" + Self.restoreHint
        }
    }
}
