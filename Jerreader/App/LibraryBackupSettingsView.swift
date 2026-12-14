import SwiftData
import SwiftUI
import UniformTypeIdentifiers
import UIKit

extension UTType {
    static let jerreaderBackup = UTType(
        exportedAs: LibraryBackupService.typeIdentifier,
        conformingTo: .archive
    )
}

enum LibraryBackupImportPolicy {
    /// File Provider extensions do not always resolve a custom filename
    /// extension to its exported UTI before the iCloud item is materialized.
    /// Keep the precise type first, then allow ordinary archive/data items so
    /// an existing `.jerreader-backup` never appears disabled in Files. The
    /// archive service still validates the manifest and every entry before it
    /// writes anything.
    static var allowedContentTypes: [UTType] {
        // Some File Provider implementations expose a previously created
        // custom-extension file as a dynamic UTI which conforms only to
        // `public.item`. Without this final fallback the very same iCloud
        // backup can become grey after the provider refreshes its metadata.
        // Import remains safe because LibraryBackupService validates the ZIP,
        // manifest version, entry digests and payload before restoring.
        [.jerreaderBackup, .archive, .data, .item]
    }
}

/// A local backup center for side-loaded installations.
struct LibraryBackupSettingsView: View {
    @Environment(\.modelContext) private var modelContext

    @ObservedObject var translationSettings: TranslationSettingsStore
    /// Set by the empty-library entry point, so a fresh installation lands
    /// directly on the folder picker instead of having to find the restore row.
    var automaticallyPresentsImport = false

    @StateObject private var policy = LibraryBackupPolicyStore()
    @StateObject private var operationCoordinator =
        LibraryBackupOperationCoordinator.shared

    private enum FolderAction: Equatable { case configure, backup, restore }
    @State private var folderAction: FolderAction = .configure
    @State private var deferredFolderResult: Result<URL, Error>?
    @State private var pendingRestoreFolder: URL?
    @State private var restoreFolderAccess: LibraryBackupDirectoryAccess?
    @State private var showsAdvancedOptions = false
    @State private var manualScopes = LibraryBackupOptions.full.scopes
    @State private var backups: [LibraryBackupArchiveInfo] = []
    @State private var state: BackupUIState = .idle
    @State private var restoreImportRequest: BackupImportRequest?
    @State private var deferredBackupImportResult: Result<URL, Error>?
    @State private var isShowingFolderPicker = false
    @State private var folderPickerStart: URL?
    @State private var suggestedFolder: BackupFolderSuggestion?
    @State private var backupLocationName = LibraryBackupDirectoryStore().displayName
    @State private var hasCustomBackupLocation = LibraryBackupDirectoryStore()
        .hasCustomDirectory
    @State private var backupLocationError: String?
    @State private var sharedFile: BackupSharedFile?
    @State private var sharedDirectoryAccess: LibraryBackupDirectoryAccess?
    @State private var sharedTemporaryFileURL: URL?
    @State private var message: BackupMessage?
    @State private var pendingRestoreURL: URL?
    @State private var pendingDelete: LibraryBackupArchiveInfo?
    @State private var didPresentInitialImport = false

    private enum BackupUIState: Equatable {
        case idle
        case exporting
        case creatingManual
        case creatingLocal
        case importing
        case pruning

        var isBusy: Bool { self != .idle }
    }

    private struct BackupMessage: Identifiable {
        let id = UUID()
        let title: String
        let body: String
    }

    /// A folder an imported archive says it came from, which this installation
    /// has no grant for yet. Offered as a row rather than another alert: the
    /// restore result is already an alert, and stacking presentations here is
    /// exactly what broke the document picker before.
    private struct BackupFolderSuggestion: Equatable {
        let url: URL
        let name: String
    }

    var body: some View {
        Form {
            backupLocationSection
            automaticStatusSection
            // The page's one primary action, as a full-width capsule on the canvas.
            Section {
                Button("立即备份") { Task { await saveManualBackupToCurrentFolder() } }
                    .buttonStyle(JerreaderPrimaryButtonStyle())
                    .disabled(isBusy || manualScopes.isEmpty)
                    .listRowInsets(EdgeInsets(top: 4, leading: 0, bottom: 4, trailing: 0))
                    .listRowBackground(Color.clear)
            }
            Section {
                DisclosureGroup("更多备份选项", isExpanded: $showsAdvancedOptions) {
                    Text("按需调整备份范围、保留策略或导出单独副本。")
                        .font(.footnote).foregroundStyle(.secondary)
                }
            }
            if showsAdvancedOptions {
                automaticPolicySection.disabled(!policy.automaticEnabled)
                automaticScopeSection.disabled(!policy.automaticEnabled)
                manualBackupSection
            }
            restoreSection
            managedBackupsSection
            TranslationCacheSettingsSection()
            safetySection
        }
        .scrollContentBackground(.hidden)
        .background(JerreaderCanvasBackground())
        .navigationTitle("备份中心")
        .navigationBarTitleDisplayMode(.inline)
        .task { await refreshBackups() }
        .task { await presentInitialImportIfNeeded() }
        .onReceive(
            NotificationCenter.default.publisher(for: .libraryBackupDidChange)
        ) { _ in
            Task { await refreshBackups() }
        }
        .onChange(of: policy.automaticEnabled) { _, enabled in
            guard enabled else { return }
            Task {
                await LibraryBackupAutomation.shared.performIfDue(
                    context: modelContext
                )
                await refreshBackups()
            }
        }
        .onChange(of: policy.retentionDays) { _, _ in
            Task { await pruneAndRefresh() }
        }
        .onChange(of: policy.maximumBackupCount) { _, _ in
            Task { await pruneAndRefresh() }
        }
        .onChange(of: policy.maximumTotalBytes) { _, _ in
            Task { await pruneAndRefresh() }
        }
        .sheet(
            item: $restoreImportRequest,
            onDismiss: finishBackupImportPresentation
        ) { request in
            BackupImportPicker { result in
                deferredBackupImportResult = result
                restoreImportRequest = nil
            }
            // Force a fresh UIDocumentPicker and coordinator for every tap.
            // Reusing a provider session can retain an obsolete allowed-type
            // snapshot and grey out a backup which was selectable initially.
            .id(request.id)
            .ignoresSafeArea()
        }
        .sheet(isPresented: $isShowingFolderPicker, onDismiss: finishFolderPickerPresentation) {
            BackupFolderPicker(startDirectory: folderPickerStart) { result in
                deferredFolderResult = result
                isShowingFolderPicker = false
            }.ignoresSafeArea()
        }
        .sheet(item: $sharedFile, onDismiss: discardSharedTemporaryFile) {
            BackupShareSheet(fileURL: $0.url)
        }
        .alert(item: $message) { message in
            Alert(
                title: Text(message.title),
                message: Text(message.body),
                dismissButton: .default(Text("好"))
            )
        }
        .confirmationDialog(
            "从这份备份恢复？",
            isPresented: Binding(
                get: { pendingRestoreURL != nil },
                set: { if !$0 { pendingRestoreURL = nil } }
            ),
            titleVisibility: .visible
        ) {
            Button("开始恢复") {
                guard let url = pendingRestoreURL else { return }
                pendingRestoreURL = nil
                let folder = pendingRestoreFolder
                pendingRestoreFolder = nil
                Task { await restoreBackup(from: url, folder: folder) }
            }
            Button("取消", role: .cancel) {
                pendingRestoreURL = nil
                pendingRestoreFolder = nil
                restoreFolderAccess = nil
            }
        } message: {
            Text((pendingRestoreFolder == nil ? "将恢复所选备份文件。" : "将恢复所选文件夹中最新的有效备份，并继续备份到同一目录。") + "恢复会校验文件并补齐缺少的数据；较新的本机阅读进度不会被较旧备份覆盖。")
        }
        .confirmationDialog(
            "删除这份备份？",
            isPresented: Binding(
                get: { pendingDelete != nil },
                set: { if !$0 { pendingDelete = nil } }
            ),
            titleVisibility: .visible
        ) {
            Button("删除", role: .destructive) {
                guard let backup = pendingDelete else { return }
                pendingDelete = nil
                Task { await deleteBackup(backup) }
            }
            Button("取消", role: .cancel) {
                pendingDelete = nil
            }
        } message: {
            Text("只删除这一个备份文件，不会删除书架或阅读数据。")
        }
    }

    private var backupLocationSection: some View {
        Section {
            LabeledContent("当前文件夹") {
                Text(hasCustomBackupLocation ? backupLocationName : "尚未选择外部文件夹")
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.trailing)
            }

            if let backupLocationError {
                Label {
                    Text(backupLocationError)
                } icon: {
                    JerreaderSymbol(name: "exclamationmark.triangle", size: 16)
                }
                .font(.footnote)
                .foregroundStyle(.orange)
            }

            if let suggestedFolder {
                VStack(alignment: .leading, spacing: 6) {
                    Label {
                        Text("刚恢复的备份来自「\(suggestedFolder.name)」")
                    } icon: {
                        JerreaderSymbol(name: "arrow.counterclockwise", size: 16)
                    }
                    .font(.footnote)
                    .foregroundStyle(.secondary)

                    Button {
                        folderPickerStart = suggestedFolder.url
                        folderAction = .configure
                        isShowingFolderPicker = true
                    } label: {
                        JerreaderLabel(title: "继续备份到这个文件夹", icon: "folder", size: 20)
                    }
                    .disabled(isBusy)
                }
            }

            Button {
                folderAction = .configure
                folderPickerStart = try? LibraryBackupDirectoryStore().selectedDirectoryAccess()?.url
                isShowingFolderPicker = true
            } label: {
                JerreaderLabel(title: "选择备份文件夹", icon: "folder", size: 20)
            }
            .disabled(isBusy)

            if hasCustomBackupLocation {
                Button {
                    useDefaultBackupFolder()
                } label: {
                    JerreaderLabel(title: "停止使用此文件夹", icon: "folder", size: 20)
                }
                .disabled(isBusy)
            }
        } header: {
            Text("备份位置").settingsHeader()
        } footer: {
            Text("选择你自己的文件夹，备份直接保存在那里。重装或重签后点‘从备份文件夹恢复’，选择同一文件夹即可恢复并继续使用。")
        }
    }

    private var automaticStatusSection: some View {
        Section {
            Toggle("自动备份", isOn: $policy.automaticEnabled)

            if policy.automaticEnabled {
                LabeledContent("上次完成") {
                    Text(
                        policy.lastAutomaticBackupAt.map {
                            $0.formatted(date: .abbreviated, time: .shortened)
                        } ?? "尚未备份"
                    )
                    .foregroundStyle(.secondary)
                }
                LabeledContent("下次到期") {
                    Text(
                        policy.policy.nextDate()?.formatted(
                            date: .abbreviated,
                            time: .shortened
                        ) ?? "—"
                    )
                    .foregroundStyle(.secondary)
                }
                if let error = policy.lastAutomaticError {
                    Label {
                        Text(error)
                    } icon: {
                        JerreaderSymbol(name: "exclamationmark.triangle", size: 16)
                    }
                    .font(.footnote)
                    .foregroundStyle(.orange)
                }


            }
        } header: {
            Text("自动备份").settingsHeader()
        } footer: {
            Text("在 App 运行时检查是否到期并补做；系统不保证 App 未运行时准点执行。")
        }
    }

    private var automaticPolicySection: some View {
        Section {
            Picker("备份间隔", selection: $policy.intervalDays) {
                ForEach(LibraryBackupPolicyStore.intervalChoices, id: \.self) {
                    Text($0 == 1 ? "每天" : "每 \($0) 天").tag($0)
                }
            }
            .accessibilityIdentifier("backup-interval-picker")

            Picker("保存时间", selection: $policy.retentionDays) {
                ForEach(LibraryBackupPolicyStore.retentionChoices, id: \.self) {
                    Text($0 == 0 ? "不按时间删除" : "保留 \($0) 天").tag($0)
                }
            }
            .accessibilityIdentifier("backup-retention-picker")

            Picker("最多保留", selection: $policy.maximumBackupCount) {
                ForEach(LibraryBackupPolicyStore.countChoices, id: \.self) {
                    Text("\($0) 份").tag($0)
                }
            }
            .accessibilityIdentifier("backup-count-picker")

            Picker("总容量上限", selection: $policy.maximumTotalBytes) {
                ForEach(LibraryBackupPolicyStore.sizeChoices, id: \.self) {
                    Text($0 == 0 ? "不限容量" : byteCount($0)).tag($0)
                }
            }
            .accessibilityIdentifier("backup-capacity-picker")
        } header: {
            Text("自动策略").settingsHeader()
        }
    }

    private var automaticScopeSection: some View {
        Section {
            BackupScopePicker(scopes: Binding(
                get: { policy.automaticScopes },
                set: { updated in
                    if !updated.isEmpty {
                        policy.automaticScopes = updated
                    }
                }
            ))
        } header: {
            Text("自动备份范围").settingsHeader()
        } footer: {
            Text("包含书籍文件会让备份明显变大，但它也是重装后无需重新找书的完整方案。")
        }
    }

    private var manualBackupSection: some View {
        Section {
            BackupScopePicker(scopes: $manualScopes)

            Button {
                Task { await saveManualBackupToCurrentFolder() }
            } label: {
                HStack {
                    JerreaderLabel(title: "保存到当前文件夹", icon: "square.and.arrow.down", size: 20)
                    Spacer()
                    if state == .creatingManual {
                        ProgressView()
                    }
                }
            }
            .disabled(isBusy || manualScopes.isEmpty)

            Button {
                Task { await exportManualBackup() }
            } label: {
                HStack {
                    JerreaderLabel(title: "导出到其他位置", icon: "square.and.arrow.up", size: 20)
                    Spacer()
                    if state == .exporting {
                        ProgressView()
                    }
                }
            }
            .disabled(isBusy || manualScopes.isEmpty)
        } header: {
            Text("手动备份").settingsHeader()
        } footer: {
            Text("“保存到当前文件夹”会直接生成一份可在下方恢复的备份；“导出到其他位置”适合临时另存一份。")
        }
    }

    private var restoreSection: some View {
        Section {
            Button("从备份文件夹恢复") {
                folderAction = .restore
                folderPickerStart = try? LibraryBackupDirectoryStore().selectedDirectoryAccess()?.url
                isShowingFolderPicker = true
            }.disabled(isBusy)
            if showsAdvancedOptions {
                Button("选择单个备份文件") {
                    deferredBackupImportResult = nil
                    restoreImportRequest = BackupImportRequest()
                }.disabled(isBusy)
            }
        } header: {
            Text("恢复").settingsHeader()
        }
    }

    private var managedBackupsSection: some View {
        Section {
            if backups.isEmpty {
                Text(hasCustomBackupLocation ? "当前文件夹还没有备份。" : "先选择一个备份文件夹。")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
            } else {
                ForEach(backups) { backup in
                    ManagedBackupRow(backup: backup) {
                        restoreFolderAccess = try? LibraryBackupDirectoryStore().selectedDirectoryAccess()
                        pendingRestoreFolder = restoreFolderAccess?.url
                        pendingRestoreURL = backup.url
                    } onShare: {
                        shareBackup(backup)
                    } onDelete: {
                        pendingDelete = backup
                    }
                }
            }
        } header: {
            HStack {
                Text(hasCustomBackupLocation || backups.isEmpty ? "当前文件夹中的备份" : "本机旧备份（可导出）")
                    .settingsHeader()
                Spacer()
                if state == .pruning {
                    ProgressView()
                } else if !backups.isEmpty {
                    Text("\(backups.count) 份 · \(byteCount(totalBackupBytes))")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
            }
        } footer: {
            Text("列表直接读取当前文件夹。到期、超出份数或容量时会从最旧的开始清理，并尽量保留最新一份。")
        }
    }

    private var safetySection: some View {
        Section {
            JerreaderLabel(title: "API Key 和代理访问凭据不进入任何备份；重装后需要重新填写。", icon: "lock")
            JerreaderLabel(
                title: "App 本地文件夹会随卸载删除；iCloud Drive 等外部文件夹中的备份不会随 App 卸载删除。重装后需要再次选择该文件夹。",
                icon: "exclamationmark.triangle"
            )
        } header: {
            Text("重要说明").settingsHeader()
        }
        .font(.footnote)
    }

    private var totalBackupBytes: Int64 {
        backups.reduce(0) { $0 + $1.fileSize }
    }

    private var isBusy: Bool {
        state.isBusy || operationCoordinator.isRunning
    }

    @MainActor
    private func exportManualBackup() async {
        state = .exporting
        LibraryBackupActivity.begin()
        defer { state = .idle; LibraryBackupActivity.end() }
        let destination = FileManager.default.temporaryDirectory
            .appendingPathComponent(
                "Jerreader备份-\(backupFileStamp(for: Date()))-\(UUID().uuidString.prefix(6))."
                    + LibraryBackupService.fileExtension,
                isDirectory: false
        )
        do {
            _ = try await operationCoordinator.perform(.exporting) {
                try await LibraryBackupService().exportArchive(
                    context: modelContext,
                    to: destination,
                    options: LibraryBackupOptions(scopes: manualScopes)
                )
            }
            sharedFile = BackupSharedFile(
                url: destination
            )
            sharedTemporaryFileURL = destination
        } catch {
            message = BackupMessage(
                title: "导出没有完成",
                body: backupErrorMessage(error)
            )
        }
    }

    @MainActor
    private func saveManualBackupToCurrentFolder() async {
        guard LibraryBackupDirectoryStore().hasCustomDirectory else {
            folderAction = .backup
            folderPickerStart = nil
            isShowingFolderPicker = true
            return
        }
        state = .creatingManual
        LibraryBackupActivity.begin()
        defer { state = .idle; LibraryBackupActivity.end() }
        do {
            let output = try await operationCoordinator.perform(.creatingManual) {
                let vault = LibraryBackupVault()
                let info = try await vault.createBackup(
                    context: modelContext,
                    options: LibraryBackupOptions(scopes: manualScopes),
                    kind: .manual
                )
                let result = try await vault.prune(using: policy.policy)
                return (info, result)
            }
            await refreshBackups()
            var body = "已保存 \(output.0.url.lastPathComponent)，文件大小 \(byteCount(output.0.fileSize))。"
            if output.1.removedCount > 0 {
                body += " 同时按保留规则清理了 \(output.1.removedCount) 份旧备份。"
            }
            message = BackupMessage(title: "手动备份完成", body: body)
        } catch {
            message = BackupMessage(
                title: "手动备份没有完成",
                body: backupErrorMessage(error)
            )
        }
    }

    @MainActor
    private func restoreBackup(from url: URL, folder: URL? = nil) async {
        state = .importing
        LibraryBackupActivity.begin()
        defer { state = .idle; restoreFolderAccess = nil; LibraryBackupActivity.end() }
        do {
            let directoryAccess = folder != nil ? restoreFolderAccess : try LibraryBackupDirectoryStore()
                .accessIfNeeded(for: url)
            let result = try await operationCoordinator.perform(.restoring) { [directoryAccess] in
                defer { withExtendedLifetime(directoryAccess) {} }
                return try await LibraryBackupService().importArchive(
                    from: url,
                    context: modelContext
                )
            }
            if result.didRestoreSettings {
                translationSettings.reloadNonSensitivePreferences()
            }
            // The regimen travels in the manifest whether or not the settings
            // scope was included, so the store is reloaded either way.
            policy.reloadPreferences()
            let folderText: String
            if let folder {
                if LibraryBackupDirectoryStore().adoptDirectory(folder) {
                    suggestedFolder = nil
                    folderText = " 后续备份将继续保存到所选文件夹。"
                } else {
                    folderText = " 数据已恢复，但此文件夹无法继续写入，请重新选择备份位置。"
                }
            } else {
                folderText = inheritBackupFolder(from: result.inheritedProfile)
            }
            await refreshBackups()
            let restoredText = result.restored.isEmpty
                ? "备份中的数据已存在，没有产生重复记录。"
                : "已恢复 \(result.restored.description)。"
            let settingsText = result.didRestoreSettings
                ? " 阅读与翻译偏好也已恢复；API Key 未包含在备份中。"
                : ""
            let policyText = result.inheritedProfile == nil
                ? ""
                : " 备份计划（频率、保留、范围）已按这份备份继续。"
            var comicText = result.comicStates.summary.map { " " + $0 } ?? ""
            if result.screenshotFailures > 0 { comicText += " \(result.screenshotFailures) 份成册记录未恢复，请检查储存空间或备份后重新恢复。" }
            message = BackupMessage(
                title: "恢复完成",
                body: restoredText + settingsText + policyText + comicText + folderText
            )
        } catch {
            message = BackupMessage(
                title: "恢复没有完成",
                body: backupErrorMessage(error)
            )
        }
    }

    /// Opens the document picker for the empty-library entry point.
    ///
    /// The wait is not cosmetic: this screen is itself being presented as a
    /// sheet, and a second presentation started inside that transition is
    /// silently dropped by UIKit.
    @MainActor
    private func presentInitialImportIfNeeded() async {
        guard automaticallyPresentsImport, !didPresentInitialImport else { return }
        didPresentInitialImport = true
        try? await Task.sleep(for: .milliseconds(400))
        guard restoreImportRequest == nil, !isBusy else { return }
        folderAction = .restore
        folderPickerStart = nil
        isShowingFolderPicker = true
    }

    /// Tries to continue backing up where the archive came from, and returns
    /// the sentence describing what happened.
    ///
    /// Silent adoption only ever works when this installation can already
    /// reach that folder — the app's own container, or a folder still granted
    /// from before. iOS hands out per-item authorization, so a folder from a
    /// previous installation needs the user to confirm it once; the suggestion
    /// row turns that into a single tap on the right folder.
    @MainActor
    @discardableResult
    private func inheritBackupFolder(
        from profile: LibraryBackupProfile?
    ) -> String {
        guard let profile, let folder = profile.folderURL else { return "" }
        let name = profile.folderDisplayName ?? folder.lastPathComponent
        let store = LibraryBackupDirectoryStore()
        if store.isSelectedDirectory(folder) {
            suggestedFolder = nil
            return ""
        }
        if store.adoptDirectory(folder) {
            suggestedFolder = nil
            reloadBackupLocationDescription()
            return " 备份文件夹已继续使用「\(name)」。"
        }
        suggestedFolder = BackupFolderSuggestion(url: folder, name: name)
        return " 这份备份原本存放在「\(name)」，可在上方“备份位置”里一键继续用它。"
    }

    private func finishFolderPickerPresentation() {
        guard let result = deferredFolderResult else { return }
        deferredFolderResult = nil
        switch result {
        case let .success(url):
            let action = folderAction
            Task {
                if action == .restore {
                    do {
                        restoreFolderAccess = LibraryBackupDirectoryAccess(url: url, startsSecurityScopedAccess: true)
                        let candidates = try await LibraryBackupVault(backupDirectoryURL: url).listBackups()
                        guard let newest = candidates.first else {
                            restoreFolderAccess = nil
                            message = BackupMessage(title: "没有找到备份", body: "请选择实际保存 Jerreader 备份的文件夹。")
                            return
                        }
                        pendingRestoreFolder = url
                        pendingRestoreURL = newest.url
                    } catch {
                        restoreFolderAccess = nil
                        message = BackupMessage(title: "无法读取备份文件夹", body: backupErrorMessage(error))
                    }
                } else {
                    await selectBackupFolder(url, notify: action != .backup)
                    if action == .backup && backupLocationError == nil {
                        message = nil
                        await saveManualBackupToCurrentFolder()
                    }
                }
            }
        case .failure(let error) where error is CancellationError: break
        case .failure(let error):
            message = BackupMessage(title: "没有选择文件夹", body: error.localizedDescription)
        }
    }

    private func finishBackupImportPresentation() {
        guard let result = deferredBackupImportResult else { return }
        deferredBackupImportResult = nil
        switch result {
        case let .success(url):
            pendingRestoreFolder = nil
            restoreFolderAccess = nil
            // A confirmation dialog cannot be presented while the document
            // picker sheet is still dismissing. Promote the selection only
            // from `onDismiss`, after UIKit has released that presentation.
            pendingRestoreURL = url
        case let .failure(error) where error is CancellationError:
            break
        case let .failure(error):
            message = BackupMessage(
                title: "没有选择备份",
                body: error.localizedDescription
            )
        }
    }

    @MainActor
    private func deleteBackup(_ backup: LibraryBackupArchiveInfo) async {
        do {
            try await operationCoordinator.perform(.deleting) {
                try LibraryBackupVault().delete(backup)
            }
            await refreshBackups()
        } catch {
            message = BackupMessage(
                title: "删除没有完成",
                body: backupErrorMessage(error)
            )
        }
    }

    @MainActor
    private func refreshBackups() async {
        do {
            backups = try await LibraryBackupVault().listBackups()
            backupLocationError = nil
        } catch {
            backups = []
            backupLocationError = backupErrorMessage(error)
        }
        reloadBackupLocationDescription()
        policy.reloadStatus()
    }

    @MainActor
    private func pruneAndRefresh() async {
        guard state == .idle, !operationCoordinator.isRunning else { return }
        state = .pruning
        let result = await operationCoordinator.performIfAvailable(.pruning) {
            try await LibraryBackupVault().prune(using: policy.policy)
        }
        if case let .failure(error)? = result {
            backupLocationError = backupErrorMessage(error)
        }
        do {
            backups = try await LibraryBackupVault().listBackups()
            backupLocationError = nil
        } catch {
            backups = []
            backupLocationError = backupErrorMessage(error)
        }
        state = .idle
    }

    @MainActor
    private func selectBackupFolder(_ url: URL, notify: Bool = true) async {
        folderPickerStart = nil
        do {
            guard LibraryBackupDirectoryStore().adoptDirectory(url) else {
                throw LibraryBackupError.backupFolderUnavailable
            }
            suggestedFolder = nil
            reloadBackupLocationDescription()
            await refreshBackups()
            guard backupLocationError == nil, notify else { return }
            message = BackupMessage(
                title: "备份位置已更改",
                body: "以后自动备份和保存到当前文件夹都会写入 \(backupLocationName)。"
            )
        } catch {
            backupLocationError = backupErrorMessage(error)
            message = BackupMessage(
                title: "无法使用这个文件夹",
                body: backupErrorMessage(error)
            )
        }
    }

    private func useDefaultBackupFolder() {
        LibraryBackupDirectoryStore().useDefaultDirectory()
        reloadBackupLocationDescription()
        Task { await refreshBackups() }
    }

    private func reloadBackupLocationDescription() {
        let store = LibraryBackupDirectoryStore()
        backupLocationName = store.displayName
        hasCustomBackupLocation = store.hasCustomDirectory
    }

    private func shareBackup(_ backup: LibraryBackupArchiveInfo) {
        do {
            sharedDirectoryAccess = try LibraryBackupDirectoryStore()
                .accessIfNeeded(for: backup.url)
            sharedFile = BackupSharedFile(url: backup.url)
        } catch {
            message = BackupMessage(
                title: "无法导出备份",
                body: backupErrorMessage(error)
            )
        }
    }

    private func discardSharedTemporaryFile() {
        sharedDirectoryAccess = nil
        guard let sharedTemporaryFileURL else { return }
        try? FileManager.default.removeItem(at: sharedTemporaryFileURL)
        self.sharedTemporaryFileURL = nil
    }

    private func backupErrorMessage(_ error: Error) -> String {
        (error as? LocalizedError)?.errorDescription
            ?? "请稍后重试，并确认本机有足够的可用空间。"
    }
}

private struct BackupScopePicker: View {
    @Binding var scopes: Set<LibraryBackupScope>

    var body: some View {
        ForEach(LibraryBackupScope.allCases) { scope in
            Toggle(isOn: binding(for: scope)) {
                VStack(alignment: .leading, spacing: 3) {
                    Text(scope.title)
                    Text(scope.detail)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
            }
        }
    }

    private func binding(for scope: LibraryBackupScope) -> Binding<Bool> {
        Binding(
            get: { scopes.contains(scope) },
            set: { included in
                if included {
                    scopes.insert(scope)
                } else if scopes.count > 1 {
                    scopes.remove(scope)
                }
            }
        )
    }
}

private struct ManagedBackupRow: View {
    let backup: LibraryBackupArchiveInfo
    let onRestore: () -> Void
    let onShare: () -> Void
    let onDelete: () -> Void

    var body: some View {
        HStack(spacing: 12) {
            JerreaderIconTile(systemImage: "EXTERNAL_DRIVE_FILLED", tint: SettingsTint.backup, size: 36)

            VStack(alignment: .leading, spacing: 4) {
                Text(
                    backup.createdAt.formatted(
                        date: .abbreviated,
                        time: .shortened
                    )
                )
                .font(.body.weight(.medium))
                Text(backup.url.lastPathComponent)
                    .font(.caption.monospaced())
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
                Text("\(backup.summary.description) · \(byteCount(backup.fileSize))")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .lineLimit(2)
                Text(
                    backup.scopes
                        .sorted { $0.rawValue < $1.rawValue }
                        .map(\.title)
                        .joined(separator: "、")
                )
                .font(.caption2)
                .foregroundStyle(.tertiary)
                .lineLimit(2)
            }
            Spacer(minLength: 8)

            Button("恢复", action: onRestore)
                .buttonStyle(JerreaderTintedButtonStyle(height: 30))
                .accessibilityHint("直接恢复当前文件夹中的这份备份")

            Menu {
                Button("导出副本", systemImage: "square.and.arrow.up", action: onShare)
                Button(
                    "删除",
                    systemImage: "trash",
                    role: .destructive,
                    action: onDelete
                )
            } label: {
                Image(systemName: "ellipsis.circle")
                    .font(.title3)
            }
        }
        .padding(.vertical, 2)
    }
}

private struct BackupSharedFile: Identifiable {
    let id = UUID()
    let url: URL
}

private struct BackupImportRequest: Identifiable {
    let id = UUID()
}

private struct BackupShareSheet: UIViewControllerRepresentable {
    let fileURL: URL

    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(
            activityItems: [fileURL],
            applicationActivities: nil
        )
    }

    func updateUIViewController(
        _ uiViewController: UIActivityViewController,
        context: Context
    ) {}
}

private struct BackupImportPicker: UIViewControllerRepresentable {
    let onResult: (Result<URL, Error>) -> Void

    func makeCoordinator() -> Coordinator {
        Coordinator(onResult: onResult)
    }

    func makeUIViewController(context: Context) -> UIDocumentPickerViewController {
        let picker = UIDocumentPickerViewController(
            forOpeningContentTypes: LibraryBackupImportPolicy.allowedContentTypes,
            asCopy: true
        )
        picker.allowsMultipleSelection = false
        picker.shouldShowFileExtensions = true
        picker.delegate = context.coordinator

        // Reopen the folder the user already selected for automatic/manual
        // backups. Retaining its access object for the picker's lifetime also
        // gives iCloud/File Provider enough time to materialize a placeholder
        // before `asCopy` returns the local restoration copy.
        if let access = try? LibraryBackupDirectoryStore()
            .selectedDirectoryAccess()
        {
            context.coordinator.directoryAccess = access
            picker.directoryURL = access.url
        }
        return picker
    }

    func updateUIViewController(
        _ uiViewController: UIDocumentPickerViewController,
        context: Context
    ) {}

    final class Coordinator: NSObject, UIDocumentPickerDelegate {
        let onResult: (Result<URL, Error>) -> Void
        var directoryAccess: LibraryBackupDirectoryAccess?

        init(onResult: @escaping (Result<URL, Error>) -> Void) {
            self.onResult = onResult
        }

        func documentPicker(
            _ controller: UIDocumentPickerViewController,
            didPickDocumentsAt urls: [URL]
        ) {
            guard let url = urls.first else { return }
            directoryAccess = nil
            onResult(.success(url))
        }

        func documentPickerWasCancelled(
            _ controller: UIDocumentPickerViewController
        ) {
            directoryAccess = nil
            onResult(.failure(CancellationError()))
        }
    }
}

private struct BackupFolderPicker: UIViewControllerRepresentable {
    var startDirectory: URL?
    let onResult: (Result<URL, Error>) -> Void

    func makeCoordinator() -> Coordinator {
        Coordinator(onResult: onResult)
    }

    func makeUIViewController(context: Context) -> UIDocumentPickerViewController {
        let picker = UIDocumentPickerViewController(
            forOpeningContentTypes: [.folder]
        )
        picker.allowsMultipleSelection = false
        picker.delegate = context.coordinator
        // Opening on the folder an imported archive names turns "find that
        // folder again" into a single confirmation. The picker runs out of
        // process, so it can start there without this app holding a grant.
        if let startDirectory {
            picker.directoryURL = startDirectory
        }
        return picker
    }

    func updateUIViewController(
        _ uiViewController: UIDocumentPickerViewController,
        context: Context
    ) {}

    final class Coordinator: NSObject, UIDocumentPickerDelegate {
        let onResult: (Result<URL, Error>) -> Void

        init(onResult: @escaping (Result<URL, Error>) -> Void) {
            self.onResult = onResult
        }

        func documentPicker(
            _ controller: UIDocumentPickerViewController,
            didPickDocumentsAt urls: [URL]
        ) {
            guard let url = urls.first else { return }
            onResult(.success(url))
        }

        func documentPickerWasCancelled(
            _ controller: UIDocumentPickerViewController
        ) {
            onResult(.failure(CancellationError()))
        }
    }
}

private func backupFileStamp(for date: Date) -> String {
    let components = Calendar(identifier: .gregorian).dateComponents(
        [.year, .month, .day, .hour, .minute, .second],
        from: date
    )
    return String(
        format: "%04d%02d%02d-%02d%02d%02d",
        components.year ?? 0,
        components.month ?? 0,
        components.day ?? 0,
        components.hour ?? 0,
        components.minute ?? 0,
        components.second ?? 0
    )
}

private func byteCount(_ bytes: Int64) -> String {
    ByteCountFormatter.string(
        fromByteCount: max(bytes, 0),
        countStyle: .file
    )
}

/// Counts the backup and restore runs this page has in progress.
///
/// Leaving 设置 rebuilds that tab so it opens on its home page again
/// (`ContentView.settingsVisit`). While a run is in progress the page is kept
/// instead: it is the one that reports how the run ended, and a rebuilt page
/// would never show that.
@MainActor
enum LibraryBackupActivity {
    private static var runs = 0

    static var isBusy: Bool { runs > 0 }

    static func begin() { runs += 1 }

    static func end() { runs = max(0, runs - 1) }
}
