import SwiftUI

struct OfflineDictionaryView: View {
    @State private var installed = false
    @State private var busy = false
    @State private var removing = false
    @State private var status: String?
    @State private var task: Task<Void, Never>?

    var body: some View {
        LearningPage {
            LearningHint(text: "基础词典已内置，无需下载。句段翻译语言包由 iOS 在首次使用时管理。")
            bundledDictionaries
            LearningCard {
                HStack(alignment: .center, spacing: JerreaderSpacing.sm) {
                    JerreaderIconTile(systemImage: "externaldrive", size: 40)
                    Text("完整英汉词库（可选下载）").font(.headline)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    LearningChip(
                        text: installed ? "已下载" : "未下载",
                        tint: installed ? JerreaderTheme.jade : JerreaderTheme.secondaryText
                    )
                }
                LearningHint(text: "下载 65.9 MB，安装需预留 300 MB，用于离线查词。")
                if busy { ProgressView(removing ? "正在卸载…" : "正在下载并建立索引…").font(.subheadline) }
                if let status { Text(status).font(.caption).foregroundStyle(JerreaderTheme.secondaryText) }
                HStack(spacing: JerreaderSpacing.sm) {
                    Button(busy && !removing ? "取消下载" : "下载") {
                        if busy { task?.cancel(); return }
                        busy = true
                        status = nil
                        task = Task {
                            do { try await OfflineDictionaryPackageStore.shared.install(); status = nil }
                            catch is CancellationError { status = "已取消，原有词典保留。" }
                            catch { status = error.localizedDescription }
                            installed = await OfflineDictionaryPackageStore.shared.installed()
                            busy = false
                        }
                    }
                    .buttonStyle(LearningActionStyle(kind: .filled))
                    .disabled(removing || (installed && !busy))
                    Button("卸载", role: .destructive) {
                        busy = true
                        removing = true
                        task = Task {
                            do { try await OfflineDictionaryPackageStore.shared.remove(); installed = false; status = nil }
                            catch { status = error.localizedDescription }
                            busy = false
                            removing = false
                        }
                    }
                    .buttonStyle(LearningActionStyle(kind: .tinted))
                    .disabled(busy || !installed)
                }
            }
            HStack(spacing: 16) {
                Link("中日词典 · CC BY-SA 4.0", destination: JapaneseChineseLexicon.licenseURL)
                Link("ECDICT · MIT", destination: OfflineDictionaryManifest.license)
            }.font(.caption).frame(minHeight: 44)
        }
        .navigationTitle("离线资源")
        .task { installed = await OfflineDictionaryPackageStore.shared.installed() }
        .onDisappear { task?.cancel() }
    }

    /// 内置词典 (2.2.3): the two dictionaries inside the app. The ECDICT row
    /// opens the project page, the JMdict row its licence; the texts match
    /// Android word for word.
    private var bundledDictionaries: some View {
        LearningCard {
            HStack(alignment: .center, spacing: JerreaderSpacing.sm) {
                JerreaderIconTile(systemImage: "character.book.closed", size: 40)
                Text(BundledDictionaryInfo.groupTitle).font(.headline)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            Link(destination: BundledDictionaryInfo.englishProjectURL) {
                bundledRow {
                    Text(BundledDictionaryInfo.englishTitle).font(.subheadline.weight(.semibold))
                }
            }
            .buttonStyle(JerreaderPressButtonStyle(pressedScale: 0.98))
            Link(destination: BundledDictionaryInfo.japaneseLicenseURL) {
                bundledRow {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(BundledDictionaryInfo.japaneseTitle).font(.subheadline.weight(.semibold))
                        Text(BundledDictionaryInfo.japaneseAttribution).font(.caption)
                            .foregroundStyle(JerreaderTheme.secondaryText)
                    }
                }
            }
            .buttonStyle(JerreaderPressButtonStyle(pressedScale: 0.98))
            Link(destination: BundledDictionaryInfo.japaneseLicenseURL) {
                bundledRow {
                    Text(BundledDictionaryInfo.jlptCredit).font(.caption).foregroundStyle(JerreaderTheme.secondaryText)
                }
            }
            .buttonStyle(JerreaderPressButtonStyle(pressedScale: 0.98))
            .accessibilityIdentifier("credit-jlpt")
            bundledRow {
                Text(BundledDictionaryInfo.tapWordCredit).font(.caption).foregroundStyle(JerreaderTheme.secondaryText)
            }
            .accessibilityIdentifier("credit-tapword")
        }
    }

    private func bundledRow<RowLabel: View>(@ViewBuilder _ label: () -> RowLabel) -> some View {
        HStack(alignment: .center, spacing: JerreaderSpacing.sm) {
            label()
                .foregroundStyle(JerreaderTheme.text)
                .multilineTextAlignment(.leading)
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity, alignment: .leading)
            JerreaderSymbol(name: "chevron.forward", size: 13)
                .foregroundStyle(.tertiary)
        }
        .padding(JerreaderSpacing.sm)
        .frame(minHeight: 44)
        .background(
            JerreaderTheme.mutedSurface,
            in: RoundedRectangle(cornerRadius: JerreaderRadius.control, style: .continuous)
        )
        .contentShape(RoundedRectangle(cornerRadius: JerreaderRadius.control, style: .continuous))
    }
}
