import Foundation

// A stand-in for the few XCTest calls the R3 parity tests use, so the tests
// of prework/r3-swift run unchanged as a host suite (no XCTest, no simulator).
// Failures are printed and counted; `R3Shim.report` is read by the harness.

enum R3Shim {
    static var checks = 0
    static var failures = 0
    static func fail(_ message: String, _ file: StaticString, _ line: UInt) {
        failures += 1
        print("FAIL \(file):\(line) \(message)")
    }
}

struct R3ShimError: Error, CustomStringConvertible {
    var description: String
}

open class XCTestCase {
    public required init() {}
    open func setUpWithError() throws {}
}

func XCTFail(_ message: String = "", file: StaticString = #file, line: UInt = #line) {
    R3Shim.checks += 1
    R3Shim.fail(message, file, line)
}

func XCTAssertEqual<T: Equatable>(
    _ a: @autoclosure () throws -> T, _ b: @autoclosure () throws -> T, _ message: @autoclosure () -> String = "",
    file: StaticString = #file, line: UInt = #line
) {
    R3Shim.checks += 1
    do {
        let (x, y) = (try a(), try b())
        if x != y { R3Shim.fail("\(message()): \(x) != \(y)", file, line) }
    } catch { R3Shim.fail("\(message()): threw \(error)", file, line) }
}

func XCTAssertEqual<T: FloatingPoint>(
    _ a: @autoclosure () throws -> T, _ b: @autoclosure () throws -> T, accuracy: T, _ message: @autoclosure () -> String = "",
    file: StaticString = #file, line: UInt = #line
) {
    R3Shim.checks += 1
    do {
        let (x, y) = (try a(), try b())
        if !(abs(x - y) <= accuracy) { R3Shim.fail("\(message()): \(x) vs \(y)", file, line) }
    } catch { R3Shim.fail("\(message()): threw \(error)", file, line) }
}

func XCTAssertTrue(_ a: @autoclosure () throws -> Bool, _ message: @autoclosure () -> String = "", file: StaticString = #file, line: UInt = #line) {
    R3Shim.checks += 1
    if (try? a()) != true { R3Shim.fail(message(), file, line) }
}

func XCTAssertFalse(_ a: @autoclosure () throws -> Bool, _ message: @autoclosure () -> String = "", file: StaticString = #file, line: UInt = #line) {
    R3Shim.checks += 1
    if (try? a()) != false { R3Shim.fail(message(), file, line) }
}

func XCTAssertNil<T>(_ a: @autoclosure () throws -> T?, _ message: @autoclosure () -> String = "", file: StaticString = #file, line: UInt = #line) {
    R3Shim.checks += 1
    do {
        if try a() != nil { R3Shim.fail("\(message()): not nil", file, line) }
    } catch { R3Shim.fail("\(message()): threw \(error)", file, line) }
}

func XCTAssertGreaterThanOrEqual<T: Comparable>(
    _ a: @autoclosure () throws -> T, _ b: @autoclosure () throws -> T, _ message: @autoclosure () -> String = "",
    file: StaticString = #file, line: UInt = #line
) {
    R3Shim.checks += 1
    do {
        let (x, y) = (try a(), try b())
        if !(x >= y) { R3Shim.fail("\(message()): \(x) < \(y)", file, line) }
    } catch { R3Shim.fail("\(message()): threw \(error)", file, line) }
}

func XCTUnwrap<T>(_ a: @autoclosure () throws -> T?, _ message: @autoclosure () -> String = "", file: StaticString = #file, line: UInt = #line) throws -> T {
    R3Shim.checks += 1
    if let value = try a() { return value }
    R3Shim.fail("XCTUnwrap: nil \(message())", file, line)
    throw R3ShimError(description: "unwrap failed")
}
