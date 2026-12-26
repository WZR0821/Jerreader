import PhotosUI
import SwiftUI
import UIKit

// 拍照扫描（2.10.0 R5）的校对页（页 id library-photo-review，标题“校对照片”）：
// 一批照片处理完的页面排成两列卡片，可转向、调框、删除、继续添加；“继续”把
// 排好顺序的页面文件交给现有的截图成册流程（来源 = 拍照）。
// 规则和文案出自 notes/R5-design.md 第 6 节，安卓同名同文案。

struct PhotoScanReviewView: View {
    let request: PhotoScanRequest
    /// The shelf's screenshot and photo comics, the ones pages may be added to.
    let screenshotBooks: [BookRecord]
    let onFinish: (ScreenshotImportOutcome) -> Void

    @Environment(\.dismiss) private var dismiss
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @StateObject private var model = PhotoScanReviewModel()
    @State private var showingSources = false
    @State private var showingCamera = false
    @State private var pendingCamera = false
    @State private var showingLeaveAsk = false
    @State private var frame: PhotoScanFrameInput?
    @State private var comicImport: ScreenshotImportRequest?
    @State private var didStart = false
    /// The camera was opened first and given up with nothing taken.
    @State private var startedWithCamera = false

    @Environment(\.dynamicTypeSize) private var typeSize
    @State private var gridWidth: CGFloat = 360

    private var columns: [GridItem] {
        let single = typeSize.isAccessibilitySize || gridWidth < 2 * 3 * 44 + 12
        return Array(repeating: GridItem(.flexible(), spacing: 12, alignment: .top), count: single ? 1 : 2)
    }

    var body: some View {
        NavigationStack {
            ZStack {
                JerreaderTheme.canvas.ignoresSafeArea()
                content
            }
            .navigationTitle("校对照片")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button {
                        leave()
                    } label: {
                        Text("返回")
                    }
                    .accessibilityIdentifier("photoScan.back")
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("继续") { goOn() }
                        .fontWeight(.semibold)
                        .disabled(!model.session.canContinue)
                        .accessibilityIdentifier("photoScan.continue")
                }
            }
            .safeAreaInset(edge: .bottom) { addMoreBar }
            // Each kind of presentation hangs on its own view, so none of them is dropped.
            .sheet(isPresented: $showingSources, onDismiss: {
                // The camera opens once this sheet has gone.
                if pendingCamera {
                    pendingCamera = false
                    showingCamera = true
                }
            }) {
                PhotoScanSourceSheet(
                    remaining: PhotoScanLimits.maximumPhotos - model.photoCount,
                    onCamera: { pendingCamera = true },
                    onPhotos: { items in Task { await add(items: items) } }
                )
                .jerreaderShortSheet(height: PhotoScanLimits.cameraAvailable ? 270 : 200)
            }
            .fullScreenCover(isPresented: $showingCamera) {
                PhotoScanCameraPicker { url in
                    showingCamera = false
                    if let url {
                        Task {
                            await model.add(urls: [url])
                            PhotoScanIntake.remove([url])
                        }
                    } else if startedWithCamera, model.photoCount == 0 {
                        giveUp()
                    }
                    startedWithCamera = false
                }
                .ignoresSafeArea()
            }
        }
        .tint(JerreaderTheme.accent)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("library-photo-review")
        .accessibilityValue("\(model.cards.count) 页")
        .task {
            guard !didStart else { return }
            didStart = true
            await start()
        }
        .alert("放弃这批照片？", isPresented: $showingLeaveAsk) {
            Button("放弃", role: .destructive) { giveUp() }
            Button("继续编辑", role: .cancel) {}
        } message: {
            Text("已处理的页面会丢掉，原照片不受影响。")
        }
        .fullScreenCover(item: $frame) { input in
            PhotoScanFrameEditor(
                image: input.image,
                initialQuad: input.initialQuad,
                autoQuad: input.autoQuad,
                aiQuad: input.aiQuad,
                alternateQuad: input.alternateQuad,
                hint: input.hint,
                onCancel: { frame = nil },
                onDone: { quad in
                    frame = nil
                    model.applyFrame(pageID: input.pageID, displayQuad: quad)
                }
            )
#if DEBUG
            // Match the 248 pt Android test pane. ViewThatFits still chooses the real controls.
            .frame(width: ProcessInfo.processInfo.arguments.contains("--jerreader-frame-narrow") ? 248 : nil)
#endif
        }
        .sheet(item: $comicImport) { request in
            ScreenshotComicImportView(
                request: request,
                screenshotBooks: screenshotBooks,
                onFinish: { outcome in
                    onFinish(outcome)
                    dismiss()
                }
            )
            .jerreaderPageSheet()
        }
    }

    // MARK: Flow

    private func start() async {
        switch request.start {
        case .camera:
            if PhotoScanLimits.cameraAvailable {
                startedWithCamera = true
                // This page is still sliding in; a cover opened now would be dropped.
                try? await Task.sleep(for: .milliseconds(600))
                showingCamera = true
            } else {
                showingSources = true
            }
        case let .library(items):
            await add(items: items)
        case let .directory(folder):
            let urls = PhotoScanIntake.pictures(in: folder)
            await model.add(urls: Array(urls.prefix(PhotoScanLimits.maximumPhotos)))
        }
    }

    private func add(items: [PhotosPickerItem]) async {
        await model.add(items: items)
    }

    private func leave() {
        if model.photoCount > 0 {
            showingLeaveAsk = true
        } else {
            giveUp()
        }
    }

    private func giveUp() {
        model.discard()
        dismiss()
    }

    private func goOn() {
        let files = model.orderedOutputFiles()
        guard !files.isEmpty else { return }
        comicImport = ScreenshotImportRequest(source: .photoPages(files, onWritten: { [model] in
            model.discard()
        }))
    }

    private func openFrame(_ card: PhotoScanReviewModel.Card) {
        Task {
            if let input = await model.frameInput(pageID: card.id) {
                frame = input
            }
        }
    }

    // MARK: Content

    @ViewBuilder
    private var content: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: JerreaderSpacing.md) {
                if let progress = model.progress {
                    progressBlock(progress)
                }
                if model.isReadingPhotos {
                    readingBlock
                }
                if model.skippedNotice != nil || model.notice != nil {
                    VStack(alignment: .leading, spacing: 6) {
                        // The pictures that could not be opened come first, above the “建议调整” bar.
                        if let skipped = model.skippedNotice {
                            noticeLine(skipped)
                        }
                        if let notice = model.notice {
                            noticeLine(notice)
                        }
                    }
                    .accessibilityElement(children: .combine)
                    .accessibilityIdentifier("photoScan.notice")
                }
                if model.attentionCount > 0 {
                    banner
                }
                if model.cards.isEmpty, let preview = model.analysisPreview {
                    VStack(spacing: 8) {
                        Image(uiImage: preview)
                            .resizable()
                            .scaledToFit()
                            .frame(maxHeight: 240)
                            .accessibilityHidden(true)
                        Text("原图预览 · 正在查找边框")
                            .font(.footnote)
                            .foregroundStyle(JerreaderTheme.secondaryText)
                    }
                    .frame(maxWidth: .infinity)
                    .accessibilityElement(children: .combine)
                    .accessibilityIdentifier("photoScan.preview")
                } else if model.cards.isEmpty, !model.isProcessing, !model.isReadingPhotos {
                    emptyState
                } else {
                    LazyVGrid(columns: columns, alignment: .leading, spacing: 12) {
                        ForEach(model.cards) { card in
                            cardView(card)
                                .onAppear { model.setVisible(card.id, true) }
                                .onDisappear { model.setVisible(card.id, false) }
                        }
                    }
                }
            }
            .frame(maxWidth: 720)
            .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { gridWidth = $0 }
            .frame(maxWidth: .infinity)
            .padding(.horizontal, JerreaderTheme.pagePadding)
            .padding(.top, JerreaderSpacing.sm)
            .padding(.bottom, JerreaderSpacing.xl)
        }
    }

    private func progressBlock(_ progress: PhotoScanProgress) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            if progress.phase == .scanning || progress.phase == .analyzing {
                let completed = progress.phase == .scanning ? progress.processed : min(progress.total, progress.unitsDone)
                Text(progress.text).font(.subheadline.weight(.semibold))
                if completed == 0 {
                    ProgressView().progressViewStyle(.linear)
                } else {
                    ProgressView(value: Double(completed), total: Double(max(1, progress.total)))
                        .progressViewStyle(.linear)
                }
            } else {
                ProgressView(progress.text)
            }
        }
        .jerreaderPaperCard(padding: 14)
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("photoScan.progress")
    }

    private func noticeLine(_ text: String) -> some View {
        JerreaderLabel(title: text, icon: "INFO", size: 14)
            .font(.footnote)
            .foregroundStyle(JerreaderTheme.secondaryText)
            .fixedSize(horizontal: false, vertical: true)
    }

    /// While the picked pictures are copied out of the library (nothing is processed yet).
    private var readingBlock: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("正在读取照片…")
                .font(.subheadline.weight(.semibold))
            ProgressView()
                .progressViewStyle(.linear)
        }
        .jerreaderPaperCard(padding: 14)
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("photoScan.reading")
    }

    private var banner: some View {
        HStack(spacing: 8) {
            JerreaderSymbol(name: "WARNING", size: 16)
            Text("有 \(model.attentionCount) 页建议调整边框或重拍")
                .font(.subheadline.weight(.semibold))
            Spacer(minLength: 0)
        }
        .foregroundStyle(JerreaderTheme.vermilion)
        .padding(12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(JerreaderTheme.vermilion.opacity(0.12), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("photoScan.attentionBanner")
    }

    private var emptyState: some View {
        VStack(spacing: 8) {
            Text("还没有照片")
                .font(.headline)
            Text("点下面的“添加照片”，拍照或从相册选书页。")
                .font(.subheadline)
                .foregroundStyle(JerreaderTheme.secondaryText)
                .multilineTextAlignment(.center)
        }
        .frame(maxWidth: .infinity)
        .padding(.top, 80)
    }

    private var addMoreBar: some View {
        Button {
            showingSources = true
        } label: {
            Label("添加照片", systemImage: "plus")
                .font(.headline)
                .frame(maxWidth: .infinity)
                .frame(minHeight: 48)
        }
        .buttonStyle(.borderedProminent)
        .disabled(model.photoCount >= PhotoScanLimits.maximumPhotos)
        .padding(.horizontal, JerreaderTheme.pagePadding)
        .padding(.vertical, 8)
        .background(.bar)
        .accessibilityIdentifier("photoScan.addMore")
    }

    // MARK: Card

    private func cardView(_ card: PhotoScanReviewModel.Card) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            ZStack {
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .fill(Color.secondary.opacity(0.12))
                if let thumbnail = card.thumbnail {
                    Image(uiImage: thumbnail)
                        .resizable()
                        .scaledToFit()
                        .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
                        .padding(4)
                        .opacity(card.isProcessing ? 0.45 : 1)
                }
                if card.isProcessing || card.thumbnail == nil {
                    ProgressView()
                }
            }
            .frame(height: 190)
            .overlay(alignment: .topLeading) {
                Text("\(card.number)")
                    .font(.caption2.weight(.bold).monospacedDigit())
                    .foregroundStyle(JerreaderTheme.onPrimaryAction)
                    .padding(.horizontal, 6)
                    .padding(.vertical, 2)
                    .background(JerreaderTheme.accent, in: Capsule())
                    .padding(6)
            }
            .overlay(alignment: .topTrailing) {
                if card.needsAttention {
                    JerreaderSymbol(name: "WARNING", size: 18)
                        .foregroundStyle(JerreaderTheme.vermilion)
                        .padding(6)
                        .background(Circle().fill(Color(uiColor: .systemBackground).opacity(0.85)))
                        .padding(5)
                }
            }

            Text(card.hint)
                .font(.caption2)
                .foregroundStyle(card.needsAttention ? JerreaderTheme.vermilion : JerreaderTheme.secondaryText)
                .lineLimit(typeSize.isAccessibilitySize ? nil : 2)
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity, minHeight: 28, alignment: .topLeading)

            HStack(spacing: 0) {
                iconButton("rotate.right", label: "转 90 度", id: "photoScan.rotate.\(card.number)", disabled: card.isProcessing) {
                    model.rotate(pageID: card.id)
                }
                iconButton("crop", label: "调整边框", id: "photoScan.frame.\(card.number)", disabled: card.isProcessing) {
                    openFrame(card)
                }
                iconButton("trash", label: "删除", id: "photoScan.delete.\(card.number)", disabled: card.isProcessing, destructive: true) {
                    withAnimation(JerreaderMotion.choose(JerreaderMotion.stateChange, reduceMotion: reduceMotion)) {
                        model.delete(pageID: card.id)
                    }
                }
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityLabel("第 \(card.number) 页，\(card.hint)")
        .accessibilityIdentifier("photoScan.page.\(card.number)")
    }

    private func iconButton(
        _ symbol: String,
        label: String,
        id: String,
        disabled: Bool,
        destructive: Bool = false,
        action: @escaping () -> Void
    ) -> some View {
        Button(action: action) {
            JerreaderSymbol(name: symbol, size: 20)
                .foregroundStyle(destructive ? JerreaderTheme.vermilion : JerreaderTheme.accent)
                .frame(maxWidth: .infinity, minHeight: 44)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(disabled)
        .opacity(disabled ? 0.4 : 1)
        .accessibilityLabel(label)
        .accessibilityIdentifier(id)
    }
}

#if DEBUG
/// UI hook (debug builds only): the folder of pictures a test hands the app
/// in JERREADER_PHOTO_IMPORT_DIR, which the shelf opens 校对照片 on at launch.
enum PhotoScanDebugHook {
    static var folder: URL? {
        guard let path = ProcessInfo.processInfo.environment["JERREADER_PHOTO_IMPORT_DIR"], !path.isEmpty else {
            return nil
        }
        var isFolder: ObjCBool = false
        guard FileManager.default.fileExists(atPath: path, isDirectory: &isFolder), isFolder.boolValue else { return nil }
        return URL(fileURLWithPath: path, isDirectory: true)
    }
}
#endif
