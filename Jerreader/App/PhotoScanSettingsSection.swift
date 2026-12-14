import SwiftUI

/// 设置 → 数据与隐私 → 拍照导入 (2.10.0)：两个开关，放在一个 Form 里。
/// 标识符：`photoScan.setting.localModel`、`photoScan.setting.cloudAssist`。
struct PhotoScanSettingsSection: View {
    @AppStorage(PhotoScanSettings.localModelFlattenKey) private var localModelFlatten = true
    @AppStorage(PhotoScanSettings.cloudAssistKey) private var cloudAssist = false
    @State private var asksDisclosure = false

    var body: some View {
        Section {
            Toggle("本机模型展平", isOn: $localModelFlatten)
                .accessibilityIdentifier("photoScan.setting.localModel")
        } header: {
            Text("拍照导入").settingsHeader()
        } footer: {
            Text(PhotoScanSettings.localModelFlattenFootnote)
        }
        Section {
            Toggle("云端看图辅助", isOn: Binding(
                get: { cloudAssist },
                set: { turnedOn in
                    if !turnedOn {
                        cloudAssist = false
                    } else if PhotoScanSettings.cloudAssistDisclosed() {
                        cloudAssist = true
                    } else {
                        // The first time: say what is sent, and turn it on only once confirmed.
                        asksDisclosure = true
                    }
                }
            ))
            .accessibilityIdentifier("photoScan.setting.cloudAssist")
            .alert(PhotoScanSettings.cloudAssistDisclosureTitle, isPresented: $asksDisclosure) {
                Button("取消", role: .cancel) {}
                Button("打开") {
                    PhotoScanSettings.turnCloudAssistOn(confirmedDisclosure: true)
                    cloudAssist = true
                }
            } message: {
                Text(PhotoScanSettings.cloudAssistDisclosureMessage)
            }
        } footer: {
            Text(PhotoScanSettings.cloudAssistFootnote)
        }
    }
}
