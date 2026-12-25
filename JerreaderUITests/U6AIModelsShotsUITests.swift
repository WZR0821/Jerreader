import XCTest

/// 3.0.0 U6, 设置 → AI 大模型 (checklist M). Android's twin is parity/U6AIModelsShotsTest.kt: the same ids,
/// names and states. Every launch sets JERREADER_U6_AI, so the app answers its own requests (U6CannedAI).
@MainActor
final class U6AIModelsShotsUITests: U6ShotsCase {
    private let demo = "provider-custom-u6"
    private let deepSeek = "provider-deepSeek"
    private let plan = "provider-chatGPTPlan"

    /// The settings tab, then AI 大模型. `variant` adds providers or a ChatGPT plan beside the seed's one.
    private func open(_ variant: String? = nil, status: Int = 200, pins: [String: String] = [:],
                      environment: [String: String] = [:]) {
        var values = ["JERREADER_U6_AI": String(status)]
        if let variant { values["JERREADER_U6_AI_SET"] = variant }
        values.merge(environment) { _, new in new }
        launch(["--jerreader-store-settings"], pins: pins, environment: values)
        wait(element("themeSettingsLink"), "settings home", timeout: 30)
        tap(element("aiModelsSettingsLink"), "aiModelsSettingsLink")
        wait(element("activeModelCard"), "AI models page")
    }

    private func row(_ identifier: String) { tap(element(identifier), identifier) }

    private func saying(_ part: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@", part)).firstMatch
    }

    private func bottom() {
        for _ in 0..<8 {
            if !scroll() { break }
        }
    }

    private func pages(_ id: String, _ name: String) {
        for page in 2...6 {
            if !scroll() { break }
            shot(id, name, "scroll-\(page)")
        }
    }

    /// A touch above the menu closes it and nothing else.
    private func dismissMenu() {
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.07)).tap()
        Thread.sleep(forTimeInterval: 0.6)
    }

    private func hideKeyboard() {
        let done = button("完成")
        if done.waitForExistence(timeout: 1) && done.isHittable { done.tap() }
        Thread.sleep(forTimeInterval: 0.6)
    }

    /// Types into the field, replacing what it holds; the keyboard stays up.
    @discardableResult
    private func fill(_ identifier: String, _ value: String, replacing: Bool = false) -> Bool {
        let field = element(identifier)
        guard reveal(field, identifier) else { return false }
        // Its right end, so that the cursor is behind what is there.
        field.coordinate(withNormalizedOffset: CGVector(dx: replacing ? 0.97 : 0.5, dy: 0.5)).tap()
        Thread.sleep(forTimeInterval: 0.6)
        let clear = replacing ? String(repeating: XCUIKeyboardKey.delete.rawValue, count: 60) : ""
        app.typeText(clear + value)
        Thread.sleep(forTimeInterval: 0.4)
        return true
    }

    // MARK: M01

    func testHome() {
        if !needsShot("M01", "ai-models") {
            if needsShot("M01", "ai-models", "switched-service") {
                open()
                if tap(element("useAIModelsButton"), "use it") {
                    wait(element("settingsNotice"), "switched notice")
                    shot("M01", "ai-models", "switched-service")
                }
            }
            if needsShot("M01", "ai-models", "balance") {
                open("extra-active")
                wait(saying("¥23.45"), "balance")
                shot("M01", "ai-models", "balance")
            }
            return
        }
        eachAppearance {
            open()
            shot("M01", "ai-models")
            if !dark && tap(element("useAIModelsButton"), "use it") {
                wait(element("settingsNotice"), "switched notice")
                shot("M01", "ai-models", "switched-service")
            }
            if !dark {
                open(pins: ["translation.provider": "directAPI"])
                shot("M01", "ai-models", "in-use")
            }
            open(environment: ["JERREADER_U6_NO_KEY": "1"])
            wait(saying("还没有填 API Key"), "missing key hint")
            shot("M01", "ai-models", "missing-key", darkToo: true)
            if !dark {
                open("extra")
                wait(element(deepSeek), "more providers")
                shot("M01", "ai-models", "providers")
                open("extra-active")
                wait(saying("¥23.45"), "balance")
                shot("M01", "ai-models", "balance")
            }
        }
    }

    // MARK: M02, M03

    func testSwitcherAndHelp() {
        eachAppearance {
            open()
            if tap(element("switchModelButton"), "switch model"), wait(element("closeModelSwitcher"), "switcher") {
                shot("M02", "model-switcher")
            }
            if !dark {
                open(environment: ["JERREADER_U6_NO_KEY": "1"])
                if tap(element("switchModelButton"), "switch model"), wait(element("closeModelSwitcher"), "switcher") {
                    shot("M02", "model-switcher", "no-key")
                }
                open("extra")
                if tap(element("switchModelButton"), "switch model"), wait(element("closeModelSwitcher"), "switcher") {
                    shot("M02", "model-switcher", "multi")
                    bottom()
                    shot("M02", "model-switcher", "multi-bottom")
                }
                open()
                if tap(element("switchModelButton"), "switch model"),
                   tap(element("switch-custom-u6-demo-pro"), "switch to demo-pro"),
                   wait(element("settingsNotice"), "switched notice") {
                    shot("M01", "ai-models", "switched-model")
                }
            }
        }
    }

    func testHelp() {
        eachAppearance {
            open()
            if tap(element("aiHelpButton"), "help"), wait(element("closeAIHelp"), "help sheet") {
                shot("M03", "ai-help")
                if !dark {
                    bottom()
                    shot("M03", "ai-help", "bottom")
                }
            }
        }
    }

    // MARK: M04

    private func openAdd(_ variant: String? = nil, status: Int = 200) {
        open(variant, status: status)
        row("addProviderButton")
        wait(element("preset-deepSeek"), "add provider")
    }

    private func openPreset(status: Int = 200) {
        openAdd(status: status)
        row("preset-deepSeek")
        wait(element("apiKeyField"), "DeepSeek form")
    }

    func testAddPreset() {
        eachAppearance {
            if needsShot("M04", "add-provider") || (!dark && needsShot("M04", "add-provider", "bottom")) {
                openAdd()
                shot("M04", "add-provider")
                if !dark {
                    bottom()
                    shot("M04", "add-provider", "bottom")
                }
            }
            openPreset()
            shot("M04", "add-provider", "preset-form", darkToo: true)
            if !dark {
                if fill("apiKeyField", "sk-u6-fake-key") {
                    shot("M04", "add-provider", "preset-keyboard")
                    hideKeyboard()
                }
                if tap(element("disclosure-高级"), "advanced") {
                    bottom()
                    shot("M04", "add-provider", "preset-advanced")
                    if tap(element("apiStylePicker"), "format menu") {
                        shot("M04", "add-provider", "preset-menu")
                        dismissMenu()
                    }
                }
                if tap(element("testConnectionButton"), "test"), wait(element("settingsNotice"), "test passed") {
                    shot("M04", "add-provider", "preset-passed")
                }
            }
        }
    }

    func testPresetRejection() {
        openPreset(status: 401)
        if fill("apiKeyField", "sk-u6-fake-key") {
            hideKeyboard()
            if tap(element("testConnectionButton"), "test"), wait(element("errorBanner"), "test refused") {
                shot("M04", "add-provider", "preset-error")
            }
        }
        openAdd("extra")
        shot("M04", "add-provider", "added")
    }

    private func openCustom(status: Int = 200) {
        openAdd(status: status)
        tap(button("自定义"), "custom tab")
        wait(element("providerNameField"), "custom form")
    }

    private func fillCustom(_ address: String) {
        if fill("apiURLField", address) { hideKeyboard() }
        if fill("apiKeyField", "sk-u6-fake-key") { hideKeyboard() }
    }

    func testAddCustom() {
        eachAppearance {
            if !dark && !needsShot("M04", "add-provider", "custom-error") { return }
            openCustom()
            shot("M04", "add-provider", "custom", darkToo: true)
            if !dark {
                bottom()
                shot("M04", "add-provider", "custom-bottom")
                openCustom()
                if tap(element("apiStylePicker"), "format menu") {
                    shot("M04", "add-provider", "custom-menu")
                    dismissMenu()
                }
                fillCustom("http://fixture.invalid/v1")
                if fill("modelField", "demo-mini") {
                    shot("M04", "add-provider", "custom-keyboard")
                    hideKeyboard()
                }
                if tap(element("testConnectionButton"), "test"), wait(element("errorBanner"), "address refused") {
                    shot("M04", "add-provider", "custom-error")
                }
            }
        }
    }

    func testCustomCatalog() {
        openCustom()
        fillCustom("https://fixture.invalid/v1")
        if tap(element("fetchModelsButton"), "fetch"), wait(element("model-demo-lite"), "model list") {
            shot("M04", "add-provider", "custom-fetched")
        }
        openCustom(status: 401)
        fillCustom("https://fixture.invalid/v1")
        if tap(element("fetchModelsButton"), "fetch"), wait(element("errorBanner"), "list refused") {
            shot("M04", "add-provider", "custom-fetch-error")
        }
    }

    // MARK: M05, M06

    private func openProvider(_ identifier: String, _ variant: String? = nil, status: Int = 200) {
        open(variant, status: status)
        row(identifier)
        wait(element("editCredentialsButton"), "provider page")
    }

    /// Stress the same provider list without changing its normal screenshot fixture.
    func testLongModelList() throws {
        let path = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("shared/parity/u6-shots-seed.json")
        var seed = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: path)) as? [String: Any])
        var provider = try XCTUnwrap(seed["provider"] as? [String: Any])
        provider["models"] = (1...320).map { String(format: "fixture-model-%03d", $0) }
        seed["provider"] = provider
        let text = String(decoding: try JSONSerialization.data(withJSONObject: seed), as: UTF8.self)
        open(environment: ["JERREADER_U6_SEED": text])
        row(demo)
        guard wait(element("editCredentialsButton"), "provider page"),
              reveal(element("model-fixture-model-001"), "first of 320 models") else { return }
        let options = XCTMeasureOptions()
        options.iterationCount = 2
        measure(metrics: [XCTOSSignpostMetric.scrollingAndDecelerationMetric], options: options) {
            app.swipeUp(velocity: .fast)
        }
        XCTAssertFalse(element("model-fixture-model-001").isHittable)
        attachFrame("M05", "provider-detail", "long-scroll")
        app.swipeDown(velocity: .fast)
        XCTAssertEqual(app.state, .runningForeground)
    }

    func testProviderDetail() {
        eachAppearance {
            openProvider(demo)
            shot("M05", "provider-detail")
            if !dark {
                if section("模型") { shot("M05", "provider-detail", "models") }
                bottom()
                shot("M05", "provider-detail", "bottom")
            }
            openProvider(deepSeek, "extra")
            // The balance is asked for when the 全部用量 row is first drawn, which may be below the fold.
            if !saying("¥23.45").waitForExistence(timeout: 4) {
                scroll()
                scroll(down: false)
            }
            wait(saying("¥23.45"), "balance")
            shot("M05", "provider-detail", "balance", darkToo: true)
            if !dark {
                bottom()
                shot("M05", "provider-detail", "balance-bottom")
            }
        }
    }

    private func openCredentials(_ identifier: String, _ variant: String? = nil) {
        openProvider(identifier, variant)
        row("editCredentialsButton")
        wait(element("saveCredentialsButton"), "key and address")
    }

    func testCredentials() {
        eachAppearance {
            openCredentials(demo)
            shot("M06", "provider-credentials")
            if !dark {
                if tap(button("显示密钥"), "show key") { shot("M06", "provider-credentials", "revealed") }
                if fill("apiURLField", "http://fixture.invalid/v1", replacing: true) {
                    shot("M06", "provider-credentials", "keyboard")
                    hideKeyboard()
                    if tap(element("saveCredentialsButton"), "save"), wait(element("errorBanner"), "address refused") {
                        shot("M06", "provider-credentials", "error")
                    }
                }
            }
        }
    }

    func testPresetCredentials() {
        openCredentials(deepSeek, "extra")
        shot("M06", "provider-credentials", "preset")
        if fill("apiURLField", "https://api.deepseek.com/v1", replacing: true) {
            hideKeyboard()
            if wait(button("恢复官方地址"), "official address") {
                shot("M06", "provider-credentials", "preset-reset")
            }
        }
    }

    // MARK: M07

    private func openAddModel(_ identifier: String, _ variant: String? = nil, status: Int = 200) {
        openProvider(identifier, variant, status: status)
        tap(element("addModelButton"), "add model")
        wait(element("cancelAddModel"), "add model sheet")
    }

    func testAddModel() {
        eachAppearance {
            if !needsShot("M07", "add-model") &&
                (dark || (!needsShot("M07", "add-model", "keyboard") && !needsShot("M05", "provider-detail", "added"))) { return }
            openAddModel(demo)
            shot("M07", "add-model")
            if !dark {
                if needsShot("M07", "add-model", "exists"), fill("modelField", "demo-mini") {
                    shot("M07", "add-model", "exists")
                    hideKeyboard()
                    openAddModel(demo)
                }
                if fill("modelField", "demo-lite") {
                    shot("M07", "add-model", "keyboard")
                    hideKeyboard()
                    if tap(element("addTypedModelButton"), "add it"), wait(element("settingsNotice"), "added notice") {
                        shot("M05", "provider-detail", "added")
                    }
                }
            }
        }
    }

    func testModelCatalog() {
        if needsShot("M07", "add-model", "fetched") || needsShot("M07", "add-model", "error") {
            openAddModel(demo)
            if tap(element("fetchModelsButton"), "fetch"), wait(element("model-demo-lite"), "model list") {
                shot("M07", "add-model", "fetched")
            }
            openAddModel(demo, status: 401)
            if tap(element("fetchModelsButton"), "fetch"), wait(element("errorBanner"), "list refused") {
                shot("M07", "add-model", "error")
            }
        }
        openAddModel(deepSeek, "extra")
        shot("M07", "add-model", "presets")
    }

    // MARK: M08, M09

    private func openModel(_ model: String, status: Int = 200) {
        openProvider(demo, status: status)
        row("model-" + model)
        wait(element("apiStylePicker"), "model page")
    }

    private func connect(_ state: String, _ result: String) {
        if tap(element("testConnectionButton"), "test"), wait(saying(result), "test result " + state) {
            shot("M08", "model-detail", state)
        }
    }

    func testModelDetail() {
        eachAppearance {
            openModel("demo-mini")
            shot("M08", "model-detail")
            if !dark {
                bottom()
                shot("M08", "model-detail", "bottom")
                openModel("demo-mini")
                if tap(element("apiStylePicker"), "format menu") {
                    shot("M08", "model-detail", "style-menu")
                    dismissMenu()
                }
                if tap(element("reasoningPicker"), "reasoning menu") {
                    shot("M08", "model-detail", "reasoning-menu")
                    dismissMenu()
                }
                if tap(element("disclosure-高级"), "advanced") { shot("M08", "model-detail", "collapsed") }
                connect("passed", "连接正常")
            }
        }
    }

    func testModelAlternatives() {
        openModel("demo-mini", status: 401)
        if tap(element("testConnectionButton"), "test") {
            Thread.sleep(forTimeInterval: 1.5)
            if element("connectionResult").label.contains("还没有测试") { miss("M08 failed", "no result") }
            else { shot("M08", "model-detail", "failed") }
        }
        openModel("demo-pro")
        shot("M08", "model-detail", "other")
    }

    func testDeleteConfirms() {
        eachAppearance {
            openProvider(deepSeek, "extra")
            if tap(element("deleteProviderButton"), "delete provider"), wait(text("删除 DeepSeek？"), "delete dialog") {
                shot("M09", "delete-confirm")
                cancel()
            }
            if !dark {
                openModel("demo-pro")
                if tap(element("deleteModelButton"), "delete model"), wait(text("删除 demo-pro？"), "delete dialog") {
                    shot("M09", "delete-confirm", "model")
                    cancel()
                }
            }
        }
    }

    // MARK: M10

    private func openUsage(environment: [String: String] = [:]) {
        open(environment: environment)
        row("usageSummaryRow")
        wait(element("usageTotalTokens"), "usage page")
    }

    func testUsage() {
        eachAppearance {
            openUsage()
            shot("M10", "ai-usage")
            if !dark {
                pages("M10", "ai-usage")
                bottom()
                if tap(element("clearUsageButton"), "clear"), wait(text("清空用量记录？"), "clear dialog") {
                    shot("M10", "ai-usage", "confirm")
                    cancel()
                }
                openUsage()
                for (title, state) in [("7 天", "week"), ("30 天", "month"), ("全部", "all")] {
                    if tap(button(title), title) { shot("M10", "ai-usage", state) }
                }
                openUsage(environment: ["JERREADER_U6_NO_USAGE": "1"])
                wait(saying("这段时间还没有用量记录"), "empty usage")
                shot("M10", "ai-usage", "empty")
                openProvider(demo)
                if tap(element("providerUsageDetailLink"), "provider usage"),
                   wait(element("usageTotalTokens"), "usage page") {
                    shot("M10", "ai-usage", "provider")
                }
            }
        }
    }

    // MARK: M11, M12

    private func openPlans(_ variant: String? = nil, pins: [String: String] = [:]) {
        open(variant, pins: pins)
        row("addProviderButton")
        tap(button("套餐"), "plan tab")
        wait(element("planChatGPTCard"), "plans")
    }

    func testPlanPage() {
        eachAppearance {
            openPlans()
            shot("M11", "ai-plans")
            if !dark { pages("M11", "ai-plans") }
            if !dark {
                openPlans("plan")
                wait(element("planAccountLink"), "signed in")
                shot("M11", "ai-plans", "signed-in")
                openPlans("extra")
                if reveal(element("planClaudeAdded"), "Claude added") { shot("M11", "ai-plans", "claude-added") }
            }
        }
    }

    private func welcome(_ state: String, service: String) {
        openPlans(pins: ["translation.chatgptPlan.welcomeShown": "<false/>", "translation.provider": service])
        if tap(element("continueWithChatGPTButton"), "sign in"), wait(element("planWelcomeDone"), "welcome") {
            Thread.sleep(forTimeInterval: 1.5)
            shot("M12", "plan-welcome", state)
        }
    }

    func testWelcome() {
        eachAppearance {
            welcome("default", service: "directAPI")
            if !dark { welcome("other-service", service: "apple") }
        }
    }

    // MARK: M13, M14

    private func openPlanDetail(_ variant: String = "plan", status: Int = 200) {
        open(variant, status: status)
        row(plan)
        wait(app.navigationBars["ChatGPT 套餐"], "plan page")
    }

    func testPlanDetail() {
        eachAppearance {
            openPlanDetail()
            shot("M13", "plan-detail")
            if !dark {
                if section("模型") { shot("M13", "plan-detail", "models") }
                bottom()
                shot("M13", "plan-detail", "bottom")
                openPlanDetail()
                if tap(element("model-gpt-6.1-sol"), "plan model"), wait(element("setActiveModelButton"), "model page") {
                    shot("M08", "model-detail", "plan")
                }
            }
        }
    }

    func testPlanVariants() {
        if !needsShot("M13", "plan-detail", "in-use"),
           !needsShot("M13", "plan-detail", "refreshed"),
           !needsShot("M13", "plan-detail", "error") {
            if needsShot("M13", "plan-detail", "signed-out") {
                openPlanDetail("plan-out")
                shot("M13", "plan-detail", "signed-out")
            }
            return
        }
        openPlanDetail("plan-active")
        bottom()
        shot("M13", "plan-detail", "in-use")
        openPlanDetail("plan-out")
        shot("M13", "plan-detail", "signed-out")
        openPlanDetail()
        if tap(element("planRefreshModels"), "refresh"), wait(element("settingsNotice"), "refreshed") {
            shot("M13", "plan-detail", "refreshed")
        }
        openPlanDetail(status: 500)
        if tap(element("planRefreshModels"), "refresh"), wait(element("errorBanner"), "refresh refused") {
            shot("M13", "plan-detail", "error")
        }
    }

    func testPlanConfirms() {
        eachAppearance {
            openPlanDetail()
            if tap(element("planSignOut"), "sign out"), wait(text("退出 ChatGPT 登录？"), "sign out dialog") {
                shot("M14", "plan-confirm")
                cancel()
            }
            if !dark {
                openPlanDetail()
                if tap(element("deleteProviderButton"), "delete plan"), wait(text("删除 ChatGPT 套餐？"), "delete dialog") {
                    shot("M14", "plan-confirm", "delete")
                    cancel()
                }
            }
        }
    }
}
