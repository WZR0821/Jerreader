import SwiftUI
import UIKit
import XCTest
@testable import Jerreader

/// 2.10.0 R2 (SPEC 3.1): the design tokens both ends share
/// (`shared/parity/design_tokens.json`) against what the iOS code draws.
/// iOS is the model, so a value the table has wrong is a mistake of the
/// table, to be corrected there; the code is not bent to the table.
///
/// The table is read from the repository this file is compiled from (the
/// simulator reads the Mac's files); the test fails, not skips, if it cannot.
final class DesignTokenTests: XCTestCase {
    private nonisolated(unsafe) static let tokens: [String: Any] = {
        let root = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent().deletingLastPathComponent()
        let url = root.appendingPathComponent("shared/parity/design_tokens.json")
        guard let data = try? Data(contentsOf: url),
              let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any]
        else { return [:] }
        return object
    }()

    private func need(_ path: String...) -> [String: Any] {
        var current: Any = Self.tokens
        for key in path {
            guard let next = (current as? [String: Any])?[key] else {
                XCTFail("design_tokens.json has no \(path.joined(separator: "."))")
                return [:]
            }
            current = next
        }
        return current as? [String: Any] ?? [:]
    }

    // MARK: Colours

    private struct RGBA: CustomStringConvertible {
        var red: Double, green: Double, blue: Double, alpha: Double
        var description: String {
            String(format: "(%.3f %.3f %.3f %.3f)", red, green, blue, alpha)
        }
    }

    private func rgba(_ color: Color, dark: Bool, highContrast: Bool = false) -> RGBA {
        let traits = UITraitCollection(traitsFrom: [
            UITraitCollection(userInterfaceStyle: dark ? .dark : .light),
            UITraitCollection(accessibilityContrast: highContrast ? .high : .normal)
        ])
        let ui = UIColor(color).resolvedColor(with: traits)
        var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
        ui.getRed(&r, green: &g, blue: &b, alpha: &a)
        return RGBA(red: r, green: g, blue: b, alpha: a)
    }

    private func token(_ value: Any?) -> RGBA? {
        guard let object = value as? [String: Any] else { return nil }
        if let hex = object["hex"] as? String, hex.hasPrefix("#"), let number = UInt32(hex.dropFirst(), radix: 16) {
            return RGBA(
                red: Double((number >> 16) & 0xFF) / 255,
                green: Double((number >> 8) & 0xFF) / 255,
                blue: Double(number & 0xFF) / 255,
                alpha: (object["a"] as? NSNumber)?.doubleValue ?? 1
            )
        }
        guard let r = (object["r"] as? NSNumber)?.doubleValue,
              let g = (object["g"] as? NSNumber)?.doubleValue,
              let b = (object["b"] as? NSNumber)?.doubleValue
        else { return nil }
        return RGBA(red: r, green: g, blue: b, alpha: (object["a"] as? NSNumber)?.doubleValue ?? 1)
    }

    /// Within one 8-bit step (the table keeps hex for the colours, three
    /// decimals for the rest).
    private func assertColor(
        _ actual: RGBA, _ expected: Any?, _ label: String,
        file: StaticString = #filePath, line: UInt = #line
    ) {
        guard let want = token(expected) else {
            XCTFail("\(label): no colour in the table", file: file, line: line)
            return
        }
        let tolerance = 1.5 / 255
        let close = abs(actual.red - want.red) <= tolerance
            && abs(actual.green - want.green) <= tolerance
            && abs(actual.blue - want.blue) <= tolerance
            && abs(actual.alpha - want.alpha) <= 0.005
        XCTAssertTrue(close, "\(label): code draws \(actual), table says \(want)", file: file, line: line)
    }

    func testTheTableIsReadable() {
        XCTAssertEqual((Self.tokens["version"] as? NSNumber)?.intValue, 2)
        XCTAssertFalse(need("accents").isEmpty)
    }

    func testAccentColoursOfBothAppearances() {
        let accents = need("accents")
        for choice in JerreaderThemeColorChoice.allCases {
            let entry = accents[choice.rawValue] as? [String: Any]
            XCTAssertNotNil(entry, "the table has no accent \(choice.rawValue)")
            assertColor(rgba(JerreaderTheme.accent(for: choice), dark: false), entry?["light"], "\(choice.rawValue) light")
            assertColor(rgba(JerreaderTheme.accent(for: choice), dark: true), entry?["dark"], "\(choice.rawValue) dark")
            // accentDeep is the light value in both appearances.
            assertColor(rgba(JerreaderTheme.accentDeep(for: choice), dark: true), entry?["light"], "\(choice.rawValue) deep")
        }
        XCTAssertEqual(
            accents.keys.filter { !$0.hasPrefix("_") }.count, JerreaderThemeColorChoice.allCases.count,
            "the table lists the same number of accents as the app"
        )
    }

    func testStorefrontChoicesAndPalettes() {
        XCTAssertEqual(JerreaderThemeColorChoice.visible, [.ocean, .amber, .wisteria, .graphite, .native])
        XCTAssertEqual(JerreaderThemeColorChoice.allCases.map(\.canonical),
                       [.ocean, .amber, .wisteria, .amber, .wisteria, .ocean, .amber, .graphite, .native])
        XCTAssertEqual(StoreTheme.resolve("a-newer-theme"), .native)
        for choice in JerreaderThemeColorChoice.visible {
            let name = choice.storefront.rawValue
            let entry = need("themes", name)
            XCTAssertEqual(choice.rawValue, entry["storedAs"] as? String)
            XCTAssertEqual(choice.title, entry["title"] as? String)
            for dark in [false, true] {
                let mode = dark ? "dark" : "light"
                let palette = choice.storefront.palette(dark: dark)
                let colors = need("themes", name, mode)
                let keys: [String: KeyPath<StorePalette, UInt32>] = [
                    "text": \.text, "secondaryText": \.secondaryText, "accent": \.accent, "canvas": \.canvas,
                    "homePaper": \.homePaper, "paperText": \.paperText, "paperSecondary": \.paperSecondary,
                    "ribbon": \.ribbon, "danger": \.danger, "gold": \.gold, "success": \.success
                ]
                for (key, path) in keys {
                    assertColor(rgba(JerreaderTheme.color(path, for: choice), dark: dark), colors[key], "\(name) \(mode) \(key)")
                }
                let panel = need("themes", name, "radii")["panel"] as? NSNumber
                XCTAssertEqual(Double(palette.radii.panel), panel?.doubleValue ?? -1, accuracy: 0.001)
                let stops = need("themes", name, mode, "primaryButton")["stops"] as? [[String: Any]] ?? []
                XCTAssertEqual(stops.count, palette.button.count)
                for (stop, value) in zip(stops, palette.button) {
                    assertColor(rgba(value.storeColor, dark: dark), stop["color"], "\(name) button")
                }
            }
        }
    }

    func testIncreasedContrastUsesBodyTextAndDoublesSeparatorOpacity() {
        XCTAssertFalse(JerreaderSurfacePolicy.needsOpaqueSurfaces(false, .standard))
        XCTAssertTrue(JerreaderSurfacePolicy.needsOpaqueSurfaces(true, .standard))
        XCTAssertTrue(JerreaderSurfacePolicy.needsOpaqueSurfaces(false, .increased))
        XCTAssertTrue(JerreaderSurfacePolicy.needsOpaqueSurfaces(true, .increased))
        for choice in JerreaderThemeColorChoice.visible {
            let detail = JerreaderTheme.color(\.secondaryText, for: choice)
            let rule = JerreaderTheme.color(\.separator, for: choice)
            for dark in [false, true] {
                let mode = dark ? "dark" : "light"
                let colors = need("themes", choice.storefront.rawValue, mode)
                assertColor(rgba(detail, dark: dark, highContrast: true), colors["text"], "\(choice) \(mode)")
                let alpha = Double(choice.storefront.palette(dark: dark).separator >> 24) / 255
                XCTAssertEqual(rgba(rule, dark: dark).alpha, alpha, accuracy: 0.005)
                XCTAssertEqual(rgba(rule, dark: dark, highContrast: true).alpha, min(1, 2 * alpha), accuracy: 0.005)
            }
        }
    }

    @MainActor
    func testFirstFrameCanReadCachedSceneDeskAndThumbnailIndependently() async throws {
        let images = StoreImages()
        let scene = StoreAsset(name: "glass_scene_phone_light", pixels: 128, desk: false)
        let desk = StoreAsset(name: "glass_desk_phone_light", pixels: 128, desk: true)
        let thumb = StoreAsset(name: scene.name, pixels: 64, desk: false)
        XCTAssertNil(images.cachedImage(scene))
        let page = await images.image(scene)
        let table = await images.image(desk)
        let preview = await images.thumbnail(thumb)
        let first = try XCTUnwrap(page)
        let second = try XCTUnwrap(table)
        let small = try XCTUnwrap(preview)
        XCTAssertTrue(images.cachedImage(scene) === first)
        XCTAssertTrue(images.cachedImage(desk) === second)
        XCTAssertTrue(images.cachedThumbnail(thumb) === small)
        XCTAssertNil(images.cachedImage(thumb))
        XCTAssertNil(images.cachedImage(StoreAsset(name: "glass_scene_phone_dark", pixels: 128, desk: false)))
    }

    func testTheAppSurfacesOfBothAppearances() {
        let app = need("appColors")
        for (mode, dark) in [("light", false), ("dark", true)] {
            let colors = app[mode] as? [String: Any] ?? [:]
            assertColor(rgba(JerreaderTheme.canvas(for: .ocean), dark: dark), colors["canvas"], "canvas \(mode)")
            assertColor(rgba(JerreaderTheme.color(\.homePaper, for: .ocean), dark: dark), colors["card"], "card \(mode)")
            assertColor(rgba(JerreaderTheme.color(\.homePaper, for: .ocean), dark: dark), colors["raisedCard"], "raisedCard \(mode)")
            assertColor(rgba(JerreaderTheme.color(\.canvas, for: .ocean), dark: dark), colors["mutedSurface"], "mutedSurface \(mode)")
            assertColor(rgba(JerreaderTheme.color(\.separator, for: .ocean), dark: dark), colors["line"], "line \(mode)")
            assertColor(rgba(JerreaderTheme.shadowTint, dark: dark), colors["shadowTint"], "shadowTint \(mode)")
            assertColor(rgba(JerreaderTheme.mutedSurface(for: .native), dark: dark),
                        ["hex": dark ? "#2C2C2E" : "#E9E9EE"], "native fill")
            assertColor(rgba(JerreaderTheme.onPrimaryAction(for: .native), dark: dark),
                        ["hex": dark ? "#06203F" : "#FFFFFF"], "native button")
            assertColor(rgba(JerreaderTheme.onPrimaryAction(for: .ocean), dark: dark), colors["onAccent"], "onAccent \(mode)")
        }
        let alpha = app["accentFillAlpha"] as? [String: Any] ?? [:]
        XCTAssertEqual(rgba(JerreaderTheme.accentFill(for: .ocean), dark: false).alpha,
                       (alpha["light"] as? NSNumber)?.doubleValue ?? -1, accuracy: 0.005)
        XCTAssertEqual(rgba(JerreaderTheme.accentFill(for: .ocean), dark: true).alpha,
                       (alpha["dark"] as? NSNumber)?.doubleValue ?? -1, accuracy: 0.005)
    }

    /// The reader's four papers: the page, the bar tint and the colour of the
    /// round swatch in 阅读设置 are one colour (the selection fill keeps its
    /// own, older values, `selectionBackground`, which this test leaves alone).
    func testTheReaderPapers() {
        let papers = need("papers")
        let names: [(ReaderThemeChoice, String)] = [
            (.light, "light"), (.sepia, "sepia"), (.coolGray, "coolGray"), (.dark, "dark"),
        ]
        for (theme, name) in names {
            let paper = papers[name] as? [String: Any] ?? [:]
            let bar = paper["bar"] as? [String: Any]
            let code = RGBA(
                red: theme.paperRGB.red, green: theme.paperRGB.green, blue: theme.paperRGB.blue, alpha: 1
            )
            assertColor(code, paper["page"], "\(name) page")
            assertColor(code, bar?["tint"], "\(name) bar tint")
            assertColor(code, paper["swatch"], "\(name) swatch")
        }
    }

    // MARK: Spacing, radii, elevation, header

    private func number(_ any: Any?) -> Double { (any as? NSNumber)?.doubleValue ?? .nan }

    func testSpacingAndRadii() {
        let spacing = need("spacing")
        XCTAssertEqual(number(spacing["xxs"]), Double(JerreaderSpacing.xxs))
        XCTAssertEqual(number(spacing["xs"]), Double(JerreaderSpacing.xs))
        XCTAssertEqual(number(spacing["sm"]), Double(JerreaderSpacing.sm))
        XCTAssertEqual(number(spacing["md"]), Double(JerreaderSpacing.md))
        XCTAssertEqual(number(spacing["lg"]), Double(JerreaderSpacing.lg))
        XCTAssertEqual(number(spacing["xl"]), Double(JerreaderSpacing.xl))
        XCTAssertEqual(number(spacing["xxl"]), Double(JerreaderSpacing.xxl))
        XCTAssertEqual(number(spacing["pagePadding"]), Double(JerreaderTheme.pagePadding))
        let radii = need("radii")
        XCTAssertEqual(number(radii["cover"]), Double(JerreaderRadius.cover))
        XCTAssertEqual(number(radii["small"]), Double(JerreaderRadius.small))
        XCTAssertEqual(number(radii["control"]), Double(JerreaderRadius.control))
        XCTAssertEqual(number(radii["card"]), Double(JerreaderRadius.card))
        XCTAssertEqual(number(radii["hero"]), Double(JerreaderRadius.hero))
        XCTAssertEqual(number(radii["sheet"]), Double(JerreaderRadius.sheet))
    }

    func testElevationsAndTheWindowHeader() {
        let card = need("components", "card")
        XCTAssertEqual(number(card["radius"]), Double(JerreaderRadius.card))
        XCTAssertEqual(number((card["shadowCard"] as? [String: Any])?["opacity"]), JerreaderElevation.card.opacity, accuracy: 1e-9)
        XCTAssertEqual(number((card["shadowRaised"] as? [String: Any])?["opacity"]), JerreaderElevation.raised.opacity, accuracy: 1e-9)
        XCTAssertEqual(number((card["shadowFloating"] as? [String: Any])?["opacity"]), JerreaderElevation.floating.opacity, accuracy: 1e-9)
        XCTAssertEqual(number((card["shadowFloating"] as? [String: Any])?["radius"]), Double(JerreaderElevation.floating.radius))
        XCTAssertEqual(number((card["shadowFloating"] as? [String: Any])?["y"]), Double(JerreaderElevation.floating.y))

        let header = need("components", "windowHeader")
        XCTAssertEqual(number(header["horizontalPadding"]), Double(ReaderCardHeaderMetrics.horizontalPadding))
        XCTAssertEqual(number(header["buttonHit"]), Double(ReaderCardHeaderMetrics.buttonHitSize))
        XCTAssertEqual(number(header["grabberWidth"]), Double(ReaderCardHeaderMetrics.grabberWidth))
        XCTAssertEqual(number(header["sourceToggleVisualInset"]), Double(ReaderCardHeaderMetrics.sourceToggleVisualInset))
        XCTAssertEqual(number(header["sourceToggleLeastCardWidth"]), Double(ReaderCardHeaderMetrics.sourceToggleLeastCardWidth))
    }

    // MARK: Motion

    /// Spring, snappy and ease curves compare as the `Animation` values they
    /// are built from.
    func testMotionLevels() {
        let motion = need("motion")
        func ios(_ name: String) -> (duration: Double, bounce: Double?) {
            let entry = (motion[name] as? [String: Any])?["ios"] as? [String: Any] ?? [:]
            let bounce = entry["bounce"] as? NSNumber
            return (number(entry["duration"]), bounce?.doubleValue)
        }
        func spring(_ name: String, _ actual: Animation) {
            let level = ios(name)
            XCTAssertEqual(actual, Animation.spring(duration: level.duration, bounce: level.bounce ?? .nan), name)
        }
        XCTAssertEqual(JerreaderMotion.quick, Animation.easeOut(duration: ios("quick").duration), "quick")
        spring("press", JerreaderMotion.press)
        spring("release", JerreaderMotion.release)
        spring("stateChange", JerreaderMotion.stateChange)
        spring("reveal", JerreaderMotion.reveal)
        spring("hero", JerreaderMotion.hero)
        // selection is `.snappy`, whose own bounce is 0.15: the table keeps the sum.
        let selection = ios("selection")
        let extra = ((selection.bounce ?? 0) * 100).rounded() / 100 - 0.15
        XCTAssertEqual(
            JerreaderMotion.selection,
            Animation.snappy(duration: selection.duration, extraBounce: (extra * 100).rounded() / 100), "selection"
        )
        XCTAssertEqual(JerreaderMotion.chrome, Animation.easeOut(duration: ios("chrome").duration), "chrome")
        XCTAssertEqual(JerreaderMotion.reduced, Animation.easeInOut(duration: ios("reduced").duration), "reduced")
        let step = need("motion", "_revealDelayStep")
        XCTAssertEqual(JerreaderMotion.revealDelay(1), number(step["seconds"]), accuracy: 1e-9)
        XCTAssertEqual(JerreaderMotion.revealDelay(100), number(step["cap"]), accuracy: 1e-9)
    }
}

// MARK: - Build stamp (brief-r2-stamp.md)

/// The unit-test bundle's principal class (Info-stamp.plist, NSPrincipalClass),
/// made once when the bundle is loaded: it says which build the bundle is and
/// which build of the app it runs in, and when its binary was written. The
/// safe entry reads the line back from the log and fails the run if the stamp
/// is not the one it has just built. (No XCTestObservation: the line is all
/// it has to say, and a bare initializer needs no concurrency isolation.)
@objc(JerreaderUnitStampObserver)
final class JerreaderUnitStampObserver: NSObject {
    override init() {
        super.init()
        let key = "JerreaderBuildStamp"
        let bundle = Bundle(for: JerreaderUnitStampObserver.self)
        let own = bundle.object(forInfoDictionaryKey: key) as? String ?? ""
        let app = Bundle.main.object(forInfoDictionaryKey: key) as? String ?? ""
        let written = (try? bundle.executableURL?.resourceValues(forKeys: [.contentModificationDateKey])
            .contentModificationDate)?.timeIntervalSince1970 ?? 0
        let line = "JERREADER_TEST_STAMP=\(own.isEmpty ? "none" : own) APP=\(app.isEmpty ? "none" : app) XCTEST_MTIME=\(Int(written))"
        print(line)
        // Unbuffered, so the line is in the log even if the process is stopped early.
        FileHandle.standardError.write(Data((line + "\n").utf8))
    }
}
