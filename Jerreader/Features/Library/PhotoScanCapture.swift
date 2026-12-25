import ImageIO
import PhotosUI
import SwiftUI
import UIKit
import UniformTypeIdentifiers

// 拍照扫描（2.10.0 R5）取照片的三条路：系统相机、系统相册选择器（多选，不要相册权限）、
// 调试钩子（DEBUG 构建，环境变量 JERREADER_PHOTO_IMPORT_DIR 指向一个放图片的目录）。
// 取回的都是文件 URL，校对页再交给 PhotoScanSession.addPhotos 拷进批次目录。

/// What opens the 校对照片 page, and how its first photos arrive.
enum PhotoScanStart {
    case camera
    case library([PhotosPickerItem])
    /// DEBUG hook: the pictures in a folder, by file name, as if picked from the library.
    case directory(URL)
}

struct PhotoScanRequest: Identifiable {
    let id = UUID()
    let start: PhotoScanStart
}

@MainActor
enum PhotoScanLimits {
    /// 最多 100 张 a batch (设计第 6 节).
    nonisolated static let maximumPhotos = 100
    static var cameraAvailable: Bool { UIImagePickerController.isSourceTypeAvailable(.camera) }
}

/// The folder the photo picker's and camera's copies are made in; the session
/// copies them again into its own batch folder, so these are removed at once.
enum PhotoScanIntake {
    static func makeFolder() throws -> URL {
        let url = FileManager.default.temporaryDirectory
            .appendingPathComponent("photo-scan-intake", isDirectory: true)
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
        return url
    }

    /// Pictures in `folder` (not deep), by file name.
    static func pictures(in folder: URL) -> [URL] {
        let names = (try? FileManager.default.contentsOfDirectory(atPath: folder.path)) ?? []
        let types: Set<String> = ["jpg", "jpeg", "png", "heic", "heif", "webp", "tif", "tiff", "bmp", "gif"]
        return names
            .filter { types.contains(($0 as NSString).pathExtension.lowercased()) && !$0.hasPrefix(".") }
            .sorted { $0.localizedStandardCompare($1) == .orderedAscending }
            .map { folder.appendingPathComponent($0) }
    }

    /// The photo picker's items, as files (in the order picked) with their own
    /// bytes and metadata (the shooting time and focal length stay in them).
    /// `failed` counts the items that could not be read (the review page says so).
    static func files(from items: [PhotosPickerItem]) async -> (urls: [URL], failed: Int) {
        var urls: [URL] = []
        var failed = 0
        for item in items {
            if Task.isCancelled { break }
            if let picked = try? await item.loadTransferable(type: PhotoScanPickedFile.self) {
                urls.append(picked.url)
            } else {
                failed += 1
            }
        }
        return (urls, failed)
    }

    static func remove(_ urls: [URL]) {
        for url in urls { try? FileManager.default.removeItem(at: url) }
    }
}

/// A picture from the photo picker received as a file, named as it was.
struct PhotoScanPickedFile: Transferable, Sendable {
    let url: URL

    static var transferRepresentation: some TransferRepresentation {
        FileRepresentation(importedContentType: .image) { received in
            let name = received.file.lastPathComponent
            let folder = try PhotoScanIntake.makeFolder()
            let target = folder.appendingPathComponent(name.isEmpty ? "photo" : name, isDirectory: false)
            try FileManager.default.copyItem(at: received.file, to: target)
            return PhotoScanPickedFile(url: target)
        }
    }
}

// MARK: - System camera

/// `UIImagePickerController` on the camera: one picture a time (the review
/// page offers 添加照片 again). The picture is written as a JPEG with its
/// orientation and the shooting time, so the session reads them as it does
/// those of a library photo. No custom viewfinder (R5 设计第 0 节).
struct PhotoScanCameraPicker: UIViewControllerRepresentable {
    /// The JPEG written for the picture, or nil when the camera was cancelled.
    let onFinish: (URL?) -> Void

    func makeUIViewController(context: Context) -> UIImagePickerController {
        let picker = UIImagePickerController()
        picker.sourceType = .camera
        picker.mediaTypes = [UTType.image.identifier]
        picker.cameraCaptureMode = .photo
        picker.allowsEditing = false
        picker.delegate = context.coordinator
        return picker
    }

    func updateUIViewController(_ uiViewController: UIImagePickerController, context: Context) {}

    func makeCoordinator() -> Coordinator { Coordinator(onFinish: onFinish) }

    final class Coordinator: NSObject, UIImagePickerControllerDelegate, UINavigationControllerDelegate {
        let onFinish: (URL?) -> Void
        init(onFinish: @escaping (URL?) -> Void) { self.onFinish = onFinish }

        func imagePickerController(
            _ picker: UIImagePickerController,
            didFinishPickingMediaWithInfo info: [UIImagePickerController.InfoKey: Any]
        ) {
            guard let image = info[.originalImage] as? UIImage else {
                onFinish(nil)
                return
            }
            let metadata = info[.mediaMetadata] as? [String: Any]
            onFinish(Self.write(image, metadata: metadata))
        }

        func imagePickerControllerDidCancel(_ picker: UIImagePickerController) {
            onFinish(nil)
        }

        /// JPEG 0.95; `UIImage.jpegData` carries the orientation, the shooting
        /// time and the 35 mm focal length are added to its Exif.
        private static func write(_ image: UIImage, metadata: [String: Any]?) -> URL? {
            guard let plain = image.jpegData(compressionQuality: 0.95),
                  let folder = try? PhotoScanIntake.makeFolder()
            else { return nil }
            let target = folder.appendingPathComponent("camera-\(Int(Date().timeIntervalSince1970 * 1000)).jpg")

            var exif: [String: Any] = [:]
            let formatter = DateFormatter()
            formatter.locale = Locale(identifier: "en_US_POSIX")
            formatter.dateFormat = "yyyy:MM:dd HH:mm:ss"
            exif[kCGImagePropertyExifDateTimeOriginal as String] = formatter.string(from: Date())
            if let given = metadata?[kCGImagePropertyExifDictionary as String] as? [String: Any] {
                if let focal = given[kCGImagePropertyExifFocalLenIn35mmFilm as String] {
                    exif[kCGImagePropertyExifFocalLenIn35mmFilm as String] = focal
                }
            }
            if let source = CGImageSourceCreateWithData(plain as CFData, nil),
               let type = CGImageSourceGetType(source),
               let destination = CGImageDestinationCreateWithURL(target as CFURL, type, 1, nil) {
                let properties: [String: Any] = [
                    kCGImagePropertyExifDictionary as String: exif,
                    kCGImageDestinationLossyCompressionQuality as String: 0.95,
                ]
                CGImageDestinationAddImageFromSource(destination, source, 0, properties as CFDictionary)
                if CGImageDestinationFinalize(destination) { return target }
            }
            // The Exif is only a nicety: the plain JPEG still has its orientation.
            do {
                try plain.write(to: target)
                return target
            } catch {
                return nil
            }
        }
    }
}

// MARK: - 添加照片: where from

/// The two sources, as a small sheet over the review page (添加照片).
struct PhotoScanSourceSheet: View {
    let remaining: Int
    let onCamera: () -> Void
    let onPhotos: ([PhotosPickerItem]) -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var items: [PhotosPickerItem] = []

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: JerreaderSpacing.sm) {
                    if PhotoScanLimits.cameraAvailable {
                        Button {
                            dismiss()
                            onCamera()
                        } label: {
                            PhotoScanSourceRow(title: "拍照", detail: "用系统相机拍一张，回到这一页后可以继续拍。", icon: "camera")
                        }
                        .buttonStyle(JerreaderPressButtonStyle(pressedScale: 0.985))
                        .accessibilityIdentifier("photoScan.source.camera")
                    }
                    PhotosPicker(
                        selection: $items,
                        maxSelectionCount: max(remaining, 1),
                        selectionBehavior: .ordered,
                        matching: .images,
                        preferredItemEncoding: .current
                    ) {
                        PhotoScanSourceRow(title: "从相册选择", detail: "一次选多张，不需要相册权限。", icon: "photo.on.rectangle")
                    }
                    .buttonStyle(JerreaderPressButtonStyle(pressedScale: 0.985))
                    .accessibilityIdentifier("photoScan.source.library")
                }
                .padding(JerreaderTheme.pagePadding)
            }
            .scrollBounceBehavior(.basedOnSize)
            .background(JerreaderTheme.canvas)
            .navigationTitle("添加照片")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消") { dismiss() }
                }
            }
        }
        .tint(JerreaderTheme.accent)
        .onChange(of: items) { _, picked in
            guard !picked.isEmpty else { return }
            items = []
            dismiss()
            onPhotos(picked)
        }
    }
}

/// One row of a source list: the same look as the import sheet's method cards.
struct PhotoScanSourceRow: View {
    let title: String
    let detail: String
    let icon: String

    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: icon)
                .font(.system(size: 20, weight: .semibold))
                .foregroundStyle(JerreaderTheme.accent)
                .frame(width: 36, height: 36)
                .background(JerreaderTheme.accentFill, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
            VStack(alignment: .leading, spacing: 3) {
                Text(title)
                    .font(.headline)
                    .foregroundStyle(.primary)
                Text(detail)
                    .font(.footnote)
                    .foregroundStyle(JerreaderTheme.secondaryText)
                    .multilineTextAlignment(.leading)
                    .fixedSize(horizontal: false, vertical: true)
            }
            Spacer(minLength: 0)
            Image(systemName: "chevron.right")
                .font(.footnote.weight(.semibold))
                .foregroundStyle(.tertiary)
        }
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(JerreaderTheme.accentFill.opacity(0.35), in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        .contentShape(Rectangle())
    }
}
