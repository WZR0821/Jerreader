import Foundation

/// 拍照导入 (2.10.0) 的两个开关，两端同 key、同默认值（安卓 `PhotoScanSettings`）。
/// 放在 UserDefaults 里；读的地方每次现读，改了马上生效。
enum PhotoScanSettings {
    /// 本机模型展平：弯曲的书页用内置模型拉平，更慢但更平整。默认开。
    static let localModelFlattenKey = "photoScan.localModelFlatten"
    /// 云端看图辅助：自动找边拿不准时，把缩小的照片发给用户配置的看图模型。默认关。
    static let cloudAssistKey = "photoScan.cloudAssist"
    /// 用户已看过并确认“会把缩小的照片发出去”的说明。没确认过，开关不算开。
    static let cloudAssistDisclosedKey = "photoScan.cloudAssistDisclosed"

    static let localModelFlattenFootnote = "弯曲的书页用内置模型拉平，更慢但更平整。"
    static let cloudAssistFootnote =
        "自动找边拿不准时，把缩小的照片发给你配置的看图模型，给出建议边框，仍由你确认。计入 AI 用量（拍照辅助）。"
    static let cloudAssistDisclosureTitle = "把照片发给看图模型？"
    static let cloudAssistDisclosureMessage =
        "打开后，自动找边拿不准的页，会把这张照片缩小（长边不超过 1024 像素）后发给你在“AI 大模型”里配置的看图模型，请它给出建议边框。建议只显示在“调整边框”页里，由你确认；每次发送都计入 AI 用量（拍照辅助）。不打开就不会发送任何照片。"

    static func localModelFlatten(defaults: UserDefaults = .standard) -> Bool {
        defaults.object(forKey: localModelFlattenKey) as? Bool ?? true
    }

    static func setLocalModelFlatten(_ value: Bool, defaults: UserDefaults = .standard) {
        defaults.set(value, forKey: localModelFlattenKey)
    }

    /// 开关已开、且说明已确认过：这时才可以发照片。
    static func cloudAssistEnabled(defaults: UserDefaults = .standard) -> Bool {
        (defaults.object(forKey: cloudAssistKey) as? Bool ?? false)
            && (defaults.object(forKey: cloudAssistDisclosedKey) as? Bool ?? false)
    }

    static func cloudAssistIsOn(defaults: UserDefaults = .standard) -> Bool {
        defaults.object(forKey: cloudAssistKey) as? Bool ?? false
    }

    static func cloudAssistDisclosed(defaults: UserDefaults = .standard) -> Bool {
        defaults.object(forKey: cloudAssistDisclosedKey) as? Bool ?? false
    }

    /// 打开云端看图辅助。没确认过说明时不打开，返回 false，由界面先弹说明；
    /// `confirmedDisclosure` 为 true 表示用户刚在说明里点了确认。
    @discardableResult
    static func turnCloudAssistOn(confirmedDisclosure: Bool = false, defaults: UserDefaults = .standard) -> Bool {
        if confirmedDisclosure { defaults.set(true, forKey: cloudAssistDisclosedKey) }
        guard cloudAssistDisclosed(defaults: defaults) else { return false }
        defaults.set(true, forKey: cloudAssistKey)
        return true
    }

    static func turnCloudAssistOff(defaults: UserDefaults = .standard) {
        defaults.set(false, forKey: cloudAssistKey)
    }
}
