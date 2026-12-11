#if canImport(Testing)
import Testing
import Mio

@Suite("Mio Swift Export Tests")
struct MioExportTests {
    @Test("Mio swift module imported cleanly")
    func testSwiftModuleLoads() throws {
        #expect(Bool(true), "Mio swift module imported cleanly")
    }
}
#elseif canImport(XCTest)
import XCTest
import Mio

final class MioExportTests: XCTestCase {
    func testSwiftModuleLoads() throws {
        XCTAssertTrue(true, "Mio swift module imported cleanly")
    }
}
#endif
