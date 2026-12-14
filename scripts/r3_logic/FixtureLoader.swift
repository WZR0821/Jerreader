import Foundation

/// Reads the shared parity fixtures. Directory: env JERREADER_PARITY_DIR, else shared/parity under the repository root (host-test runs there).
enum Fixtures {
    static var dir: String {
        ProcessInfo.processInfo.environment["JERREADER_PARITY_DIR"]
            ?? "shared/parity"
    }
    static func load(_ name: String) throws -> [String: Any] {
        let data = try Data(contentsOf: URL(fileURLWithPath: dir + "/" + name))
        guard let obj = try JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            throw NSError(domain: "Fixtures", code: 1, userInfo: [NSLocalizedDescriptionKey: "not an object: \(name)"])
        }
        return obj
    }
}

func dbl(_ v: Any?) -> Double? { (v as? NSNumber)?.doubleValue }
func int(_ v: Any?) -> Int? { (v as? NSNumber)?.intValue }
func isNull(_ v: Any?) -> Bool { v == nil || v is NSNull }
